//! Public key PEM block inspection (SPKI and PKCS#1 RSA).
//!
//! All X.509-family public key fingerprints are computed as SHA-256 over the
//! canonical SubjectPublicKeyInfo (SPKI) DER encoding so keys match across
//! `PUBLIC KEY`, `RSA PUBLIC KEY`, and unencrypted private key blocks.

use p256::elliptic_curve::{
    AffinePoint, CurveArithmetic, FieldBytesSize, PublicKey, SecretKey,
    sec1::{FromEncodedPoint, ModulusSize, ToEncodedPoint},
};
use pkcs1::RsaPublicKey;
use pkcs8::{
    AlgorithmIdentifierRef, ObjectIdentifier, SubjectPublicKeyInfoRef,
    der::{
        Decode as _, Encode as _,
        asn1::{AnyRef, BitStringRef, Null},
    },
};

use crate::protocol::{PemKeyFormat, PemPublicKey, pem_block};

use super::sha256;

pub(super) const OID_RSA_ENCRYPTION: ObjectIdentifier =
    ObjectIdentifier::new_unwrap("1.2.840.113549.1.1.1");
pub(crate) const OID_EC_PUBLIC_KEY: ObjectIdentifier =
    ObjectIdentifier::new_unwrap("1.2.840.10045.2.1");
pub(super) const OID_DSA: ObjectIdentifier = ObjectIdentifier::new_unwrap("1.2.840.10040.4.1");
pub(super) const OID_ED25519: ObjectIdentifier = ObjectIdentifier::new_unwrap("1.3.101.112");
pub(super) const OID_ED448: ObjectIdentifier = ObjectIdentifier::new_unwrap("1.3.101.113");
pub(super) const OID_X25519: ObjectIdentifier = ObjectIdentifier::new_unwrap("1.3.101.110");
pub(super) const OID_X448: ObjectIdentifier = ObjectIdentifier::new_unwrap("1.3.101.111");

pub(crate) const OID_SECP256R1: ObjectIdentifier =
    ObjectIdentifier::new_unwrap("1.2.840.10045.3.1.7");
pub(crate) const OID_SECP384R1: ObjectIdentifier = ObjectIdentifier::new_unwrap("1.3.132.0.34");
pub(crate) const OID_SECP521R1: ObjectIdentifier = ObjectIdentifier::new_unwrap("1.3.132.0.35");
pub(crate) const OID_SECP256K1: ObjectIdentifier = ObjectIdentifier::new_unwrap("1.3.132.0.10");

/// Parameter-less raw keys: algorithm name and raw public/private key length.
const RAW_KEY_ALGORITHMS: &[(ObjectIdentifier, (&str, usize))] = &[
    (OID_ED25519, ("Ed25519", 32)),
    (OID_ED448, ("Ed448", 57)),
    (OID_X25519, ("X25519", 32)),
    (OID_X448, ("X448", 56)),
];

/// Looks up `oid` in a static OID table.
pub(super) fn lookup_oid<T: Copy>(
    table: &[(ObjectIdentifier, T)],
    oid: ObjectIdentifier,
) -> Option<T> {
    table
        .iter()
        .find(|(key, _)| *key == oid)
        .map(|&(_, value)| value)
}

/// Returns the name and raw key length of a parameter-less key algorithm.
pub(super) fn raw_key_algorithm(oid: ObjectIdentifier) -> Option<(&'static str, usize)> {
    lookup_oid(RAW_KEY_ALGORITHMS, oid)
}

/// Named curves whose points are validated, canonicalized, and derived.
///
/// SSH ECDSA keys reuse the public-point validation; their private-key
/// operations stay in AWS-LC.
#[derive(Clone, Copy)]
pub(crate) enum NamedCurve {
    P256,
    P384,
    P521,
    Secp256k1,
}

impl NamedCurve {
    fn from_oid(oid: ObjectIdentifier) -> Option<Self> {
        lookup_oid(
            &[
                (OID_SECP256R1, Self::P256),
                (OID_SECP384R1, Self::P384),
                (OID_SECP521R1, Self::P521),
                (OID_SECP256K1, Self::Secp256k1),
            ],
            oid,
        )
    }

    /// Validates a SEC1 point and returns its uncompressed encoding. The
    /// identity and off-curve points are rejected.
    pub(crate) fn canonical_point(self, point: &[u8]) -> Option<Vec<u8>> {
        match self {
            Self::P256 => canonical_point::<p256::NistP256>(point),
            Self::P384 => canonical_point::<p384::NistP384>(point),
            Self::P521 => canonical_point::<p521::NistP521>(point),
            Self::Secp256k1 => canonical_point::<k256::Secp256k1>(point),
        }
    }

    /// Derives the uncompressed public point from `private_key` and verifies
    /// every supplied public key matches it.
    pub(super) fn derive_verified_point(
        self,
        private_key: &[u8],
        supplied: &[Option<&[u8]>],
    ) -> Option<Vec<u8>> {
        match self {
            Self::P256 => derive_verified_point::<p256::NistP256>(private_key, supplied),
            Self::P384 => derive_verified_point::<p384::NistP384>(private_key, supplied),
            Self::P521 => derive_verified_point::<p521::NistP521>(private_key, supplied),
            Self::Secp256k1 => derive_verified_point::<k256::Secp256k1>(private_key, supplied),
        }
    }
}

fn canonical_point<C>(point: &[u8]) -> Option<Vec<u8>>
where
    C: CurveArithmetic,
    FieldBytesSize<C>: ModulusSize,
    AffinePoint<C>: FromEncodedPoint<C> + ToEncodedPoint<C>,
{
    let key = PublicKey::<C>::from_sec1_bytes(point).ok()?;
    Some(key.to_encoded_point(false).as_bytes().to_vec())
}

fn derive_verified_point<C>(private_key: &[u8], supplied: &[Option<&[u8]>]) -> Option<Vec<u8>>
where
    C: CurveArithmetic,
    FieldBytesSize<C>: ModulusSize,
    AffinePoint<C>: FromEncodedPoint<C> + ToEncodedPoint<C>,
{
    let derived = SecretKey::<C>::from_slice(private_key).ok()?.public_key();
    for supplied in supplied.iter().flatten() {
        if PublicKey::<C>::from_sec1_bytes(supplied).ok()? != derived {
            return None;
        }
    }
    Some(derived.to_encoded_point(false).as_bytes().to_vec())
}

pub(super) fn inspect_spki(der: &[u8]) -> Option<pem_block::Payload> {
    let spki = SubjectPublicKeyInfoRef::from_der(der).ok()?;
    let key_bytes = spki.subject_public_key.as_bytes()?;
    let (key_type, sha256_fingerprint) = validate_and_fingerprint_spki(
        der,
        spki.algorithm.oid,
        spki.algorithm.parameters,
        key_bytes,
    )?;
    Some(pem_block::Payload::PublicKey(PemPublicKey {
        format: PemKeyFormat::Spki as i32,
        key_type,
        sha256_fingerprint,
    }))
}

pub(super) fn inspect_pkcs1_rsa(der: &[u8]) -> Option<pem_block::Payload> {
    let (key_type, sha256_fingerprint) = rsa_public_key_info(der)?;
    Some(pem_block::Payload::PublicKey(PemPublicKey {
        format: PemKeyFormat::Pkcs1 as i32,
        key_type,
        sha256_fingerprint,
    }))
}

/// Returns true when algorithm parameters are absent or ASN.1 `NULL`.
pub(super) fn is_null_or_absent(parameters: Option<AnyRef<'_>>) -> bool {
    parameters.is_none_or(|any| any.decode_as::<Null>().is_ok())
}

/// Returns the `RSA <bits>` key type, or `None` if the modulus or the public
/// exponent is zero.
pub(super) fn rsa_key_type(rsa: &RsaPublicKey<'_>) -> Option<String> {
    let bits = rsa_modulus_bits(rsa.modulus.as_bytes());
    if bits == 0 || rsa_modulus_bits(rsa.public_exponent.as_bytes()) == 0 {
        return None;
    }
    Some(format_rsa_bits(bits))
}

/// Computes SHA-256 over the canonical SPKI DER wrapping an RSA public key.
pub(super) fn rsa_spki_sha256(rsa: &RsaPublicKey<'_>) -> Option<Vec<u8>> {
    let pkcs1_der = rsa.to_der().ok()?;
    spki_sha256(OID_RSA_ENCRYPTION, Some(AnyRef::from(Null)), &pkcs1_der)
}

/// Computes SHA-256 over the canonical SPKI DER for a named-curve EC public key,
/// so compressed and uncompressed points produce identical fingerprints.
pub(super) fn ec_spki_sha256(curve_oid: ObjectIdentifier, point_bytes: &[u8]) -> Option<Vec<u8>> {
    let canonical_point = match NamedCurve::from_oid(curve_oid) {
        Some(curve) => curve.canonical_point(point_bytes)?,
        None if is_valid_ec_point(point_bytes) => point_bytes.to_vec(),
        None => return None,
    };
    let curve_der = curve_oid.to_der().ok()?;
    spki_sha256(
        OID_EC_PUBLIC_KEY,
        Some(AnyRef::from_der(&curve_der).ok()?),
        &canonical_point,
    )
}

/// Computes SHA-256 over the canonical SPKI DER for a parameter-less key (Ed25519/Ed448/X25519/X448).
pub(super) fn raw_spki_sha256(oid: ObjectIdentifier, public_bytes: &[u8]) -> Option<Vec<u8>> {
    spki_sha256(oid, None, public_bytes)
}

fn spki_sha256(
    oid: ObjectIdentifier,
    parameters: Option<AnyRef<'_>>,
    public_bytes: &[u8],
) -> Option<Vec<u8>> {
    let spki = SubjectPublicKeyInfoRef {
        algorithm: AlgorithmIdentifierRef { oid, parameters },
        subject_public_key: BitStringRef::from_bytes(public_bytes).ok()?,
    };
    sha256(&spki.to_der().ok()?)
}

/// Describes an EC key by its curve, e.g. `EC P-256` or `EC (1.2.3)`.
pub(super) fn ec_key_type(curve_oid: ObjectIdentifier) -> String {
    match NamedCurve::from_oid(curve_oid) {
        Some(NamedCurve::P256) => "EC P-256".to_owned(),
        Some(NamedCurve::P384) => "EC P-384".to_owned(),
        Some(NamedCurve::P521) => "EC P-521".to_owned(),
        Some(NamedCurve::Secp256k1) => "EC secp256k1".to_owned(),
        None => format!("EC ({curve_oid})"),
    }
}

/// Derives and verifies the public key of an EC private scalar, and returns
/// its SPKI fingerprint. Unknown curves cannot be derived and yield an empty
/// fingerprint; `None` means the scalar or a supplied public key is invalid
/// or mismatched.
pub(super) fn ec_private_spki_sha256(
    curve_oid: ObjectIdentifier,
    private_key: &[u8],
    supplied_public_keys: &[Option<&[u8]>],
) -> Option<Vec<u8>> {
    let Some(curve) = NamedCurve::from_oid(curve_oid) else {
        return Some(Vec::new());
    };
    let point = curve.derive_verified_point(private_key, supplied_public_keys)?;
    Some(ec_spki_sha256(curve_oid, &point).unwrap_or_default())
}

pub(super) fn ec_curve_oid(params: Option<AnyRef<'_>>) -> Option<ObjectIdentifier> {
    params?.decode_as().ok()
}

pub(super) fn rsa_modulus_bits(modulus_bytes: &[u8]) -> usize {
    let trimmed = modulus_bytes
        .iter()
        .position(|&b| b != 0)
        .map_or(&[][..], |idx| &modulus_bytes[idx..]);
    let Some(&first) = trimmed.first() else {
        return 0;
    };
    let leading_bits = 8 - first.leading_zeros() as usize;
    (trimmed.len() - 1) * 8 + leading_bits
}

pub(super) fn format_rsa_bits(bits: usize) -> String {
    if bits > 0 {
        format!("RSA {bits}")
    } else {
        "RSA".to_owned()
    }
}

fn rsa_public_key_info(pkcs1_der: &[u8]) -> Option<(String, Vec<u8>)> {
    let rsa = RsaPublicKey::from_der(pkcs1_der).ok()?;
    Some((rsa_key_type(&rsa)?, rsa_spki_sha256(&rsa)?))
}

fn is_valid_ec_point(point: &[u8]) -> bool {
    matches!(point.first(), Some(0x02..=0x04)) && point.len() > 1
}

fn validate_and_fingerprint_spki(
    raw_spki_der: &[u8],
    oid: ObjectIdentifier,
    parameters: Option<AnyRef<'_>>,
    key_bytes: &[u8],
) -> Option<(String, Vec<u8>)> {
    if oid == OID_RSA_ENCRYPTION {
        if !is_null_or_absent(parameters) {
            return None;
        }
        rsa_public_key_info(key_bytes)
    } else if oid == OID_EC_PUBLIC_KEY {
        let curve_oid = ec_curve_oid(parameters)?;
        let fp = ec_spki_sha256(curve_oid, key_bytes)?;
        Some((ec_key_type(curve_oid), fp))
    } else if let Some((name, len)) = raw_key_algorithm(oid) {
        if parameters.is_some() || key_bytes.len() != len {
            return None;
        }
        Some((name.to_owned(), raw_spki_sha256(oid, key_bytes)?))
    } else {
        if key_bytes.is_empty() {
            return None;
        }
        let key_type = if oid == OID_DSA { "DSA" } else { "" };
        Some((key_type.to_owned(), sha256(raw_spki_der)?))
    }
}
