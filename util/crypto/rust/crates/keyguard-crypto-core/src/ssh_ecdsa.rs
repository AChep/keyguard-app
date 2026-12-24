//! OpenSSH ECDSA keys on NIST P-256, P-384 and P-521 (RFC 5656):
//! `ecdsa-sha2-nistp256`, `ecdsa-sha2-nistp384` and `ecdsa-sha2-nistp521`.
//!
//! - Public key: the curve identifier and the uncompressed SEC1 point. A
//!   compressed point, the identity and off-curve points are rejected, as
//!   OpenSSH rejects them.
//! - Private key: the scalar. Keyguard stores it in an unencrypted
//!   openssh-key-v1 record, and also reads SEC1 `ECPrivateKey` and PKCS#8
//!   documents. Their curve is named, or given as explicit parameters equal to
//!   one of the three curves, as the macOS `ssh-keygen` writes them. Other
//!   curves are refused, and so are scalars outside OpenSSH's bounds: OpenSSH
//!   must load every key Keyguard stores.
//! - Signature: `mpint(r) || mpint(s)`, hashed with the curve's hash
//!   (SHA-256, SHA-384 or SHA-512).
//!
//! AWS-LC derives the public point, generates keys and signs. RustCrypto only
//! validates public points.

use aws_lc_rs::{
    encoding::{AsBigEndian as _, EcPrivateKeyBin},
    rand::SystemRandom,
    signature::{
        ECDSA_P256_SHA256_FIXED_SIGNING, ECDSA_P384_SHA384_FIXED_SIGNING,
        ECDSA_P521_SHA512_FIXED_SIGNING, EcdsaKeyPair, EcdsaSigningAlgorithm, KeyPair as _,
    },
};
use pkcs8::{
    AlgorithmIdentifierRef, ObjectIdentifier, PrivateKeyInfo,
    der::{
        Decode, Encode as _, Reader, SliceReader, Tag, TagNumber, Tagged as _,
        asn1::{AnyRef, BitStringRef, ContextSpecific, OctetStringRef, UintRef},
    },
};
use sec1::{EcParameters, EcPrivateKey};
use ssh_key::{EcdsaCurve, PrivateKey, private::EcdsaKeypair, public::KeyData};
use zeroize::Zeroizing;

use crate::{
    pem::public_key::{NamedCurve, OID_EC_PUBLIC_KEY, OID_SECP256R1, OID_SECP384R1, OID_SECP521R1},
    primitives::PrimitiveError,
    protocol::{SshKeyMaterial, SshKeyType},
    ssh_keys::{self, OPENSSH_AUTH_MAGIC, strip_leading_zeroes},
};

/// `prime-field` (X9.62), the field type of explicit parameters.
const PRIME_FIELD_OID: ObjectIdentifier = ObjectIdentifier::new_unwrap("1.2.840.10045.1.1");
/// The block size of an unencrypted openssh-key-v1 record.
const OPENSSH_BLOCK_SIZE: usize = 8;

/// A supported curve.
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub(crate) enum Curve {
    P256,
    P384,
    P521,
}

impl Curve {
    pub(crate) const ALL: [Self; 3] = [Self::P256, Self::P384, Self::P521];

    /// The SSH name of the key and of its signatures.
    pub(crate) const fn algorithm(self) -> &'static str {
        match self {
            Self::P256 => "ecdsa-sha2-nistp256",
            Self::P384 => "ecdsa-sha2-nistp384",
            Self::P521 => "ecdsa-sha2-nistp521",
        }
    }

    /// The curve identifier inside SSH key blobs.
    pub(crate) const fn identifier(self) -> &'static str {
        match self {
            Self::P256 => "nistp256",
            Self::P384 => "nistp384",
            Self::P521 => "nistp521",
        }
    }

    /// Length of a scalar, and of each half of a fixed-width signature.
    pub(crate) const fn scalar_len(self) -> usize {
        match self {
            Self::P256 => 32,
            Self::P384 => 48,
            Self::P521 => 66,
        }
    }

    /// Bit length of the group order `n`.
    const fn order_bits(self) -> usize {
        match self {
            Self::P256 => 256,
            Self::P384 => 384,
            Self::P521 => 521,
        }
    }

    pub(crate) const fn key_type(self) -> SshKeyType {
        match self {
            Self::P256 => SshKeyType::EcdsaP256,
            Self::P384 => SshKeyType::EcdsaP384,
            Self::P521 => SshKeyType::EcdsaP521,
        }
    }

    pub(crate) const fn from_key_type(key_type: SshKeyType) -> Option<Self> {
        match key_type {
            SshKeyType::EcdsaP256 => Some(Self::P256),
            SshKeyType::EcdsaP384 => Some(Self::P384),
            SshKeyType::EcdsaP521 => Some(Self::P521),
            SshKeyType::Unspecified
            | SshKeyType::Rsa
            | SshKeyType::Ed25519
            | SshKeyType::Mldsa44Ed25519 => None,
        }
    }

    pub(crate) fn from_algorithm(algorithm: &str) -> Option<Self> {
        Self::ALL
            .into_iter()
            .find(|curve| curve.algorithm() == algorithm)
    }

    pub(crate) const fn from_ssh(curve: EcdsaCurve) -> Self {
        match curve {
            EcdsaCurve::NistP256 => Self::P256,
            EcdsaCurve::NistP384 => Self::P384,
            EcdsaCurve::NistP521 => Self::P521,
        }
    }

    const fn oid(self) -> ObjectIdentifier {
        match self {
            Self::P256 => OID_SECP256R1,
            Self::P384 => OID_SECP384R1,
            Self::P521 => OID_SECP521R1,
        }
    }

    fn from_oid(oid: ObjectIdentifier) -> Option<Self> {
        Self::ALL.into_iter().find(|curve| curve.oid() == oid)
    }

    /// The prime `p`, the coefficients `a` and `b`, and the order `n`, in hex
    /// as `openssl ecparam -param_enc explicit -text` prints them. The
    /// cofactor is 1.
    const fn domain(self) -> [&'static str; 4] {
        match self {
            Self::P256 => [
                "ffffffff00000001000000000000000000000000ffffffffffffffffffffffff",
                "ffffffff00000001000000000000000000000000fffffffffffffffffffffffc",
                "5ac635d8aa3a93e7b3ebbd55769886bc651d06b0cc53b0f63bce3c3e27d2604b",
                "ffffffff00000000ffffffffffffffffbce6faada7179e84f3b9cac2fc632551",
            ],
            Self::P384 => [
                "fffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffe\
                 ffffffff0000000000000000ffffffff",
                "fffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffe\
                 ffffffff0000000000000000fffffffc",
                "b3312fa7e23ee7e4988e056be3f82d19181d9c6efe8141120314088f5013875a\
                 c656398d8a2ed19d2a85c8edd3ec2aef",
                "ffffffffffffffffffffffffffffffffffffffffffffffffc7634d81f4372ddf\
                 581a0db248b0a77aecec196accc52973",
            ],
            Self::P521 => [
                "01ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff\
                 ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff\
                 ffff",
                "01ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff\
                 ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff\
                 fffc",
                "0051953eb9618e1c9a1f929a21a0b68540eea2da725b99b315f3b8b489918ef1\
                 09e156193951ec7e937b1652c0bd3bb1bf073573df883d2c34f1ef451fd46b50\
                 3f00",
                "01ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff\
                 fffa51868783bf2f966b7fcc0148f709a5d03bb5c9b8899c47aebb6fb71e9138\
                 6409",
            ],
        }
    }

    /// Whether a full-width scalar is within OpenSSH's bounds
    /// (`sshkey_ec_validate_private`): more bits than half the order's, and
    /// below `n - 1`. OpenSSH refuses to load a key with another scalar.
    fn is_openssh_scalar(self, fixed: &[u8]) -> bool {
        let length = self.scalar_len();
        let half = self.order_bits() / 2;
        // 2^half, the least scalar with more bits than half the order's.
        let mut lowest = vec![0_u8; length];
        lowest[length - 1 - half / 8] = 1 << (half % 8);
        let Some(mut highest) = decode_hex(self.domain()[3]) else {
            return false;
        };
        // The order is odd: `n - 1` clears its lowest bit.
        if let Some(last) = highest.last_mut() {
            *last &= !1;
        }
        // Big-endian values of one width compare as their bytes do.
        fixed.len() == length
            && highest.len() == length
            && lowest.as_slice() <= fixed
            && fixed < highest.as_slice()
    }

    fn signing(self) -> &'static EcdsaSigningAlgorithm {
        match self {
            Self::P256 => &ECDSA_P256_SHA256_FIXED_SIGNING,
            Self::P384 => &ECDSA_P384_SHA384_FIXED_SIGNING,
            Self::P521 => &ECDSA_P521_SHA512_FIXED_SIGNING,
        }
    }

    const fn named(self) -> NamedCurve {
        match self {
            Self::P256 => NamedCurve::P256,
            Self::P384 => NamedCurve::P384,
            Self::P521 => NamedCurve::P521,
        }
    }

    /// Whether `point` is an uncompressed point on the curve other than the
    /// identity: the only public key encoding OpenSSH accepts.
    pub(crate) fn is_valid_ssh_point(self, point: &[u8]) -> bool {
        self.named()
            .canonical_point(point)
            .is_some_and(|canonical| canonical == point)
    }
}

/// A key pair whose public point AWS-LC derived from its scalar.
pub(crate) struct Keypair {
    curve: Curve,
    key: EcdsaKeyPair,
}

impl Keypair {
    pub(crate) fn generate(curve: Curve) -> Result<Self, PrimitiveError> {
        let key =
            EcdsaKeyPair::generate(curve.signing()).map_err(|_| PrimitiveError::CryptoFailure)?;
        Ok(Self { curve, key })
    }

    /// A key pair of a big-endian scalar from a key file. Leading zeros are
    /// ignored. The scalar must be within OpenSSH's bounds, so that OpenSSH
    /// loads the record Keyguard stores: at least `2^(b / 2)`, where `b` is
    /// the bit length of the order `n`, and at most `n - 2`. Every supplied
    /// SEC1 public point, compressed, uncompressed or hybrid, must be the
    /// derived one.
    ///
    /// Other scalars and mismatched points are `InvalidArgument`.
    pub(crate) fn from_scalar(
        curve: Curve,
        scalar: &[u8],
        supplied: &[Option<&[u8]>],
    ) -> Result<Self, PrimitiveError> {
        let fixed = fixed_scalar(curve, scalar)?;
        if !curve.is_openssh_scalar(&fixed) {
            return Err(PrimitiveError::InvalidArgument);
        }
        let keypair = Self::from_fixed_scalar(curve, &fixed)?;
        if !supplied
            .iter()
            .flatten()
            .all(|point| keypair.is_supplied_point(point))
        {
            return Err(PrimitiveError::InvalidArgument);
        }
        Ok(keypair)
    }

    /// A key pair of any big-endian scalar in [1, n - 1], without OpenSSH's
    /// bounds: for Keyguard's own derivations, never for a key file.
    fn from_any_scalar(curve: Curve, scalar: &[u8]) -> Result<Self, PrimitiveError> {
        Self::from_fixed_scalar(curve, &fixed_scalar(curve, scalar)?)
    }

    fn from_fixed_scalar(curve: Curve, fixed: &[u8]) -> Result<Self, PrimitiveError> {
        // RFC 5915 without the public key: AWS-LC derives it, and rejects a
        // scalar outside [1, n - 1].
        let der = Zeroizing::new(
            EcPrivateKey {
                private_key: fixed,
                parameters: Some(EcParameters::NamedCurve(curve.oid())),
                public_key: None,
            }
            .to_der()
            .map_err(|_| PrimitiveError::Internal)?,
        );
        let key = EcdsaKeyPair::from_private_key_der(curve.signing(), &der)
            .map_err(|_| PrimitiveError::InvalidArgument)?;
        Ok(Self { curve, key })
    }

    /// Whether a SEC1 point from a key file is the derived one: compressed,
    /// uncompressed or hybrid. A hybrid point (X9.62: `0x06` or `0x07`, then
    /// `x || y`), as `openssl ec -conv_form hybrid` writes it, is not decoded:
    /// its `x || y` must be the derived point's, and the low bit of its tag
    /// the parity of the derived `y`. Other forms are refused, such as the
    /// identity and the compact `0x05 || x`, which OpenSSL refuses too.
    fn is_supplied_point(&self, point: &[u8]) -> bool {
        // `0x04`, then `x || y`.
        let derived = self.public_point();
        match point.split_first() {
            Some((0x02..=0x04, _)) => {
                self.curve.named().canonical_point(point).as_deref() == Some(derived)
            }
            Some((tag @ (0x06 | 0x07), coordinates)) => {
                derived.get(1..) == Some(coordinates)
                    && derived.last().is_some_and(|y| tag & 1 == y & 1)
            }
            _ => false,
        }
    }

    /// The key pair of an OpenSSH record.
    pub(crate) fn from_openssh(keypair: &EcdsaKeypair) -> Result<Self, PrimitiveError> {
        Self::from_ssh(
            Curve::from_ssh(keypair.curve()),
            keypair.private_key_bytes(),
            keypair.public_key_bytes(),
        )
    }

    /// The key pair of an SSH scalar and wire point. The point must be the
    /// derived one byte for byte: uncompressed, and so valid.
    pub(crate) fn from_ssh(
        curve: Curve,
        scalar: &[u8],
        point: &[u8],
    ) -> Result<Self, PrimitiveError> {
        let keypair = Self::from_scalar(curve, scalar, &[])?;
        if keypair.public_point() != point {
            return Err(PrimitiveError::InvalidArgument);
        }
        Ok(keypair)
    }

    /// The key pair of a SEC1 or PKCS#8 document.
    pub(crate) fn from_parts(parts: &PrivateKeyParts<'_>) -> Result<Self, PrimitiveError> {
        Self::from_scalar(parts.curve, parts.scalar, &parts.public_keys)
    }

    pub(crate) const fn curve(&self) -> Curve {
        self.curve
    }

    /// The uncompressed SEC1 point.
    pub(crate) fn public_point(&self) -> &[u8] {
        self.key.public_key().as_ref()
    }

    /// The fixed-width big-endian scalar, wiped on drop.
    fn scalar(&self) -> Result<EcPrivateKeyBin<'static>, PrimitiveError> {
        let scalar = self
            .key
            .private_key()
            .as_be_bytes()
            .map_err(|_| PrimitiveError::CryptoFailure)?;
        if scalar.as_ref().len() == self.curve.scalar_len() {
            Ok(scalar)
        } else {
            Err(PrimitiveError::CryptoFailure)
        }
    }

    /// Whether an SSH public key is this key pair's, on the same curve.
    pub(crate) fn matches(&self, public_key: &KeyData) -> bool {
        matches!(
            public_key,
            KeyData::Ecdsa(supplied)
                if Curve::from_ssh(supplied.curve()) == self.curve
                    && supplied.as_sec1_bytes() == self.public_point()
        )
    }

    /// Signs `data` with the curve's hash. The result is RFC 5656's
    /// `mpint(r) || mpint(s)`, without the outer SSH string.
    pub(crate) fn sign(&self, data: &[u8]) -> Result<Vec<u8>, PrimitiveError> {
        let signature = self
            .key
            .sign(&SystemRandom::new(), data)
            .map_err(|_| PrimitiveError::CryptoFailure)?;
        ssh_signature_from_fixed(signature.as_ref(), self.curve.scalar_len())
    }
}

/// A big-endian scalar left-padded to the curve's width. Zero and longer
/// values are `InvalidArgument`.
fn fixed_scalar(curve: Curve, scalar: &[u8]) -> Result<Zeroizing<Vec<u8>>, PrimitiveError> {
    let scalar = strip_leading_zeroes(scalar);
    let length = curve.scalar_len();
    if scalar.is_empty() || scalar.len() > length {
        return Err(PrimitiveError::InvalidArgument);
    }
    let mut fixed = Zeroizing::new(vec![0_u8; length]);
    fixed[length - scalar.len()..].copy_from_slice(scalar);
    Ok(fixed)
}

/// Converts a fixed-width `r || s` signature into `mpint(r) || mpint(s)`.
///
/// Each mpint is canonical: no superfluous leading zero, and a `0x00` prefix
/// exactly when the high bit is set. A zero `r` or `s` is refused.
fn ssh_signature_from_fixed(fixed: &[u8], scalar_len: usize) -> Result<Vec<u8>, PrimitiveError> {
    if fixed.len() != scalar_len * 2 {
        return Err(PrimitiveError::CryptoFailure);
    }
    let (r, s) = fixed.split_at(scalar_len);
    let mut signature = Vec::with_capacity(2 * (4 + 1 + scalar_len));
    for component in [r, s] {
        let component = strip_leading_zeroes(component);
        if component.is_empty() {
            return Err(PrimitiveError::CryptoFailure);
        }
        write_positive_mpint(&mut signature, component)?;
    }
    Ok(signature)
}

/// Writes a non-empty, leading-zero-free magnitude as an SSH mpint.
fn write_positive_mpint(out: &mut Vec<u8>, magnitude: &[u8]) -> Result<(), PrimitiveError> {
    let sign = magnitude.first().is_some_and(|byte| byte & 0x80 != 0);
    let length = magnitude.len() + usize::from(sign);
    out.extend_from_slice(
        &u32::try_from(length)
            .map_err(|_| PrimitiveError::Internal)?
            .to_be_bytes(),
    );
    if sign {
        out.push(0);
    }
    out.extend_from_slice(magnitude);
    Ok(())
}

/// Stores a key pair in an unencrypted openssh-key-v1 record, as Keyguard
/// stores every ECDSA key.
///
/// The scalar is a minimal mpint, as OpenSSH and the vendored `ssh-key` write
/// it: no leading zeros, and a `0x00` sign byte only in front of a set high
/// bit. PuTTY refuses superfluous zeros.
pub(crate) fn encode_material(
    keypair: &Keypair,
    checkint: u32,
) -> Result<SshKeyMaterial, PrimitiveError> {
    let curve = keypair.curve;
    let algorithm = curve.algorithm().as_bytes();
    let identifier = curve.identifier().as_bytes();
    let point = keypair.public_point();
    let scalar = keypair.scalar()?;
    let magnitude = strip_leading_zeroes(scalar.as_ref());
    // AWS-LC holds a scalar in [1, n - 1].
    let first = *magnitude.first().ok_or(PrimitiveError::CryptoFailure)?;
    let scalar_mpint = usize::from(first & 0x80 != 0) + magnitude.len();

    let public_blob = 4 + algorithm.len() + 4 + identifier.len() + 4 + point.len();
    // checkint × 2, the key, its scalar and an empty comment.
    let unpadded = 8 + public_blob + 4 + scalar_mpint + 4;
    let padding = (OPENSSH_BLOCK_SIZE - unpadded % OPENSSH_BLOCK_SIZE) % OPENSSH_BLOCK_SIZE;
    let private_section = unpadded + padding;
    let total = OPENSSH_AUTH_MAGIC.len()
        + (4 + 4)  // cipher "none"
        + (4 + 4)  // KDF "none"
        + 4        // empty KDF options
        + 4        // one key
        + 4 + public_blob
        + 4 + private_section;

    // One allocation of the exact size: no reallocation leaves the scalar
    // behind.
    let mut record = Zeroizing::new(Vec::with_capacity(total));
    record.extend_from_slice(OPENSSH_AUTH_MAGIC);
    for field in [b"none".as_slice(), b"none", b""] {
        write_string(&mut record, field)?;
    }
    record.extend_from_slice(&1_u32.to_be_bytes());
    write_length(&mut record, public_blob)?;
    write_public_blob(&mut record, algorithm, identifier, point)?;
    write_length(&mut record, private_section)?;
    record.extend_from_slice(&checkint.to_be_bytes());
    record.extend_from_slice(&checkint.to_be_bytes());
    write_public_blob(&mut record, algorithm, identifier, point)?;
    write_positive_mpint(&mut record, magnitude)?;
    write_string(&mut record, b"")?;
    record.extend(1..=u8::try_from(padding).map_err(|_| PrimitiveError::Internal)?);
    if record.len() != total || record.capacity() != total {
        return Err(PrimitiveError::Internal);
    }

    // `ssh-key` reads the record back and must write the same bytes.
    let private = PrivateKey::from_bytes(&record).map_err(|_| PrimitiveError::CryptoFailure)?;
    let mut private_key = private
        .to_bytes()
        .map_err(|_| PrimitiveError::CryptoFailure)?;
    if *private_key != *record {
        return Err(PrimitiveError::Internal);
    }
    let public_key = private
        .public_key()
        .to_bytes()
        .map_err(|_| PrimitiveError::CryptoFailure)?;
    Ok(SshKeyMaterial {
        r#type: curve.key_type() as i32,
        private_key: std::mem::take(&mut *private_key),
        public_key,
    })
}

fn write_public_blob(
    out: &mut Vec<u8>,
    algorithm: &[u8],
    identifier: &[u8],
    point: &[u8],
) -> Result<(), PrimitiveError> {
    for field in [algorithm, identifier, point] {
        write_string(out, field)?;
    }
    Ok(())
}

fn write_string(out: &mut Vec<u8>, value: &[u8]) -> Result<(), PrimitiveError> {
    write_length(out, value.len())?;
    out.extend_from_slice(value);
    Ok(())
}

fn write_length(out: &mut Vec<u8>, length: usize) -> Result<(), PrimitiveError> {
    out.extend_from_slice(
        &u32::try_from(length)
            .map_err(|_| PrimitiveError::Internal)?
            .to_be_bytes(),
    );
    Ok(())
}

/// Encodes a key pair as an unencrypted PKCS#8 v1 `PrivateKeyInfo`, the form
/// CXF exports.
///
/// The algorithm is `id-ecPublicKey` with the named-curve OID. The wrapped
/// RFC 5915 `ECPrivateKey` holds the full-width scalar and the uncompressed
/// public key, and omits its own copy of the curve. This is byte for byte what
/// `openssl pkcs8 -topk8 -nocrypt` writes for a named-curve key.
pub(crate) fn encode_pkcs8(keypair: &Keypair) -> Result<Vec<u8>, PrimitiveError> {
    let scalar = keypair.scalar()?;
    let inner = Zeroizing::new(
        EcPrivateKey {
            private_key: scalar.as_ref(),
            parameters: None,
            public_key: Some(keypair.public_point()),
        }
        .to_der()
        .map_err(|_| PrimitiveError::CryptoFailure)?,
    );
    let curve = keypair.curve.oid();
    PrivateKeyInfo::new(
        AlgorithmIdentifierRef {
            oid: OID_EC_PUBLIC_KEY,
            parameters: Some(AnyRef::from(&curve)),
        },
        &inner,
    )
    .to_der()
    .map_err(|_| PrimitiveError::CryptoFailure)
}

/// Encodes an SSH public point as an RFC 5480 `SubjectPublicKeyInfo`:
/// `id-ecPublicKey`, the named-curve OID and the uncompressed point. This is
/// the shape JDK `KeyFactory("EC")` and `openssl ec -pubout` emit.
pub(crate) fn encode_spki(curve: Curve, point: &[u8]) -> Result<Vec<u8>, PrimitiveError> {
    if !curve.is_valid_ssh_point(point) {
        return Err(PrimitiveError::InvalidArgument);
    }
    let oid = curve.oid();
    ssh_keys::encode_spki(
        AlgorithmIdentifierRef {
            oid: OID_EC_PUBLIC_KEY,
            parameters: Some(AnyRef::from(&oid)),
        },
        point,
    )
}

/// Why a SEC1 or PKCS#8 EC private key was refused.
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub(crate) enum ParseError {
    /// Another named curve, explicit parameters of another curve, or
    /// implicit parameters.
    UnsupportedCurve,
    Malformed,
}

/// The fields of a SEC1 or PKCS#8 EC private key. The scalar and the points
/// are not validated yet.
pub(crate) struct PrivateKeyParts<'a> {
    curve: Curve,
    scalar: &'a [u8],
    /// The SEC1 public key, and the PKCS#8 v2 one.
    public_keys: [Option<&'a [u8]>; 2],
}

/// Parses a PKCS#8 `PrivateKeyInfo` with `id-ecPublicKey`, or else a SEC1
/// `ECPrivateKey`.
pub(crate) fn parse_private_key_der(der: &[u8]) -> Result<PrivateKeyParts<'_>, ParseError> {
    match PrivateKeyInfo::from_der(der) {
        Ok(info) if info.algorithm.oid == OID_EC_PUBLIC_KEY => parse_pkcs8(&info),
        Ok(_) => Err(ParseError::Malformed),
        Err(_) => parse_sec1(der),
    }
}

/// Parses a PKCS#8 `PrivateKeyInfo` whose algorithm the caller found to be
/// `id-ecPublicKey`. The curve comes from the algorithm parameters or the
/// inner `ECPrivateKey`; when both name one, they must agree.
pub(crate) fn parse_pkcs8<'a>(
    info: &PrivateKeyInfo<'a>,
) -> Result<PrivateKeyParts<'a>, ParseError> {
    let inner = decode_sec1(info.private_key)?;
    let curve = resolve_curve(info.algorithm.parameters, inner.parameters)?;
    Ok(PrivateKeyParts {
        curve,
        scalar: inner.scalar,
        public_keys: [inner.public_key, info.public_key],
    })
}

/// Parses a SEC1 (RFC 5915) `ECPrivateKey`, which must give its curve.
pub(crate) fn parse_sec1(der: &[u8]) -> Result<PrivateKeyParts<'_>, ParseError> {
    let key = decode_sec1(der)?;
    let curve = resolve_curve(None, key.parameters)?;
    Ok(PrivateKeyParts {
        curve,
        scalar: key.scalar,
        public_keys: [key.public_key, None],
    })
}

struct Sec1<'a> {
    scalar: &'a [u8],
    parameters: Option<AnyRef<'a>>,
    public_key: Option<&'a [u8]>,
}

/// Decodes `ECPrivateKey`. The `sec1` crate cannot tell explicit curve
/// parameters from a malformed document, so the fields are read here. The
/// optional `[0]` and `[1]` fields come in that order, each at most once.
fn decode_sec1(der: &[u8]) -> Result<Sec1<'_>, ParseError> {
    let mut reader = SliceReader::new(der).map_err(|_| ParseError::Malformed)?;
    // `sequence` refuses any field left unread.
    let (version, scalar, parameters, public_key) = reader
        .sequence(|sequence| {
            let version = u8::decode(sequence)?;
            let scalar = OctetStringRef::decode(sequence)?;
            let parameters = next_explicit::<AnyRef<'_>>(sequence, TagNumber::N0)?;
            let public_key = next_explicit::<BitStringRef<'_>>(sequence, TagNumber::N1)?;
            Ok((version, scalar, parameters, public_key))
        })
        .map_err(|_| ParseError::Malformed)?;
    if !reader.is_finished() || version != 1 || scalar.is_empty() {
        return Err(ParseError::Malformed);
    }
    let public_key = public_key
        .map(|key| key.as_bytes().ok_or(ParseError::Malformed))
        .transpose()?;
    Ok(Sec1 {
        scalar: scalar.as_bytes(),
        parameters,
        public_key,
    })
}

/// The EXPLICIT field `[number]` when it comes next.
/// `ContextSpecific::decode_explicit` would skip lower-numbered fields while
/// looking for it, such as a second `[0]`; here they stay unread.
fn next_explicit<'a, T: Decode<'a>>(
    reader: &mut impl Reader<'a>,
    number: TagNumber,
) -> pkcs8::der::Result<Option<T>> {
    if reader.peek_tag().ok()
        != Some(Tag::ContextSpecific {
            constructed: true,
            number,
        })
    {
        return Ok(None);
    }
    Ok(ContextSpecific::<T>::decode_explicit(reader, number)?.map(|field| field.value))
}

fn resolve_curve(
    outer: Option<AnyRef<'_>>,
    inner: Option<AnyRef<'_>>,
) -> Result<Curve, ParseError> {
    let outer = outer.map(parameters_curve).transpose()?;
    let inner = inner.map(parameters_curve).transpose()?;
    match (outer, inner) {
        (Some(outer), Some(inner)) if outer != inner => Err(ParseError::Malformed),
        (Some(curve), _) | (None, Some(curve)) => Ok(curve),
        (None, None) => Err(ParseError::Malformed),
    }
}

/// The curve of `ECParameters` (RFC 5480): a `namedCurve` OID, or a
/// `specifiedCurve` equal to a supported curve. `implicitCurve` is
/// unsupported.
fn parameters_curve(parameters: AnyRef<'_>) -> Result<Curve, ParseError> {
    match parameters.tag() {
        Tag::ObjectIdentifier => {
            let oid = parameters.decode_as().map_err(|_| ParseError::Malformed)?;
            Curve::from_oid(oid).ok_or(ParseError::UnsupportedCurve)
        }
        Tag::Sequence => explicit_curve(parameters).ok_or(ParseError::UnsupportedCurve),
        Tag::Null => Err(ParseError::UnsupportedCurve),
        _ => Err(ParseError::Malformed),
    }
}

/// The supported curve whose explicit parameters, SEC 1 `SpecifiedECDomain`
/// version 1 over a prime field, these are. Every field must match. The base
/// point is compared as an embedded public key is: uncompressed, compressed,
/// or hybrid as `openssl ec -param_enc explicit -conv_form hybrid` writes it.
/// The seed and the cofactor may be absent.
/// Leading zeros of the field elements are ignored: OpenSSL and LibreSSL write
/// the P-521 `b` without its leading zero byte.
fn explicit_curve(parameters: AnyRef<'_>) -> Option<Curve> {
    let (version, field_type, p, a, b, base, order, cofactor) = parameters
        .sequence(|domain| {
            let version = UintRef::decode(domain)?;
            let (field_type, p) = domain.sequence(|field| {
                Ok((ObjectIdentifier::decode(field)?, UintRef::decode(field)?))
            })?;
            let (a, b) = domain.sequence(|curve| {
                let a = OctetStringRef::decode(curve)?;
                let b = OctetStringRef::decode(curve)?;
                let _seed = Option::<BitStringRef<'_>>::decode(curve)?;
                Ok((a, b))
            })?;
            let base = OctetStringRef::decode(domain)?;
            let order = UintRef::decode(domain)?;
            let cofactor = Option::<UintRef<'_>>::decode(domain)?;
            Ok((version, field_type, p, a, b, base, order, cofactor))
        })
        .ok()?;
    if version.as_bytes() != [1]
        || field_type != PRIME_FIELD_OID
        || cofactor.is_some_and(|cofactor| cofactor.as_bytes() != [1])
    {
        return None;
    }
    let curve = Curve::ALL.into_iter().find(|curve| {
        let [domain_p, domain_a, domain_b, domain_n] = curve.domain();
        [
            (p.as_bytes(), domain_p),
            (a.as_bytes(), domain_a),
            (b.as_bytes(), domain_b),
            (order.as_bytes(), domain_n),
        ]
        .into_iter()
        .all(|(value, expected)| equals_hex(value, expected))
    })?;
    // `G` is the public point of the scalar 1.
    Keypair::from_any_scalar(curve, &[1])
        .ok()?
        .is_supplied_point(base.as_bytes())
        .then_some(curve)
}

/// Whether a big-endian value is the hex number, ignoring leading zeros.
fn equals_hex(value: &[u8], hex: &str) -> bool {
    decode_hex(hex)
        .is_some_and(|expected| strip_leading_zeroes(&expected) == strip_leading_zeroes(value))
}

fn decode_hex(hex: &str) -> Option<Vec<u8>> {
    hex.as_bytes()
        .chunks(2)
        .map(|pair| {
            std::str::from_utf8(pair)
                .ok()
                .and_then(|pair| u8::from_str_radix(pair, 16).ok())
        })
        .collect()
}

/// The text after one leading `EC PARAMETERS` block when another PEM block
/// follows it, or else all of it.
///
/// `openssl ecparam -genkey` writes the curve in such a block before the
/// `EC PRIVATE KEY` one, which names the curve too. OpenSSH skips it. A file
/// of the parameters alone holds no key, and stays as it is.
pub(crate) fn skip_ec_parameters(text: &str) -> &str {
    let trimmed = text.trim_start();
    let mut consumed = 0;
    for (index, line) in trimmed.split_inclusive('\n').enumerate() {
        consumed += line.len();
        let line = line.trim();
        if index == 0 && line != "-----BEGIN EC PARAMETERS-----" {
            break;
        }
        if line == "-----END EC PARAMETERS-----" {
            let rest = trimmed[consumed..].trim_start();
            return if rest.starts_with("-----BEGIN ") {
                rest
            } else {
                text
            };
        }
    }
    text
}

/// Interoperability with OpenSSH, OpenSSL and PuTTY. The fixtures, and the
/// commands that made them, are listed in `tests/fixtures/ssh-ecdsa/README.md`.
#[cfg(test)]
mod tests {
    use std::process::Command;

    use aws_lc_rs::signature::{
        ECDSA_P256_SHA256_FIXED, ECDSA_P384_SHA384_FIXED, ECDSA_P521_SHA512_FIXED,
        EcdsaVerificationAlgorithm, UnparsedPublicKey,
    };
    use base64ct::{Base64, Encoding as _};
    use prost::Message as _;
    use ssh_key::{Algorithm, HashAlg, LineEnding, PublicKey, Signature, SshSig};

    use super::*;
    use crate::{
        pem::public_key::OID_SECP256K1,
        protocol::{
            SshCertificateDescription, SshCertificateType, SshKeyDescription,
            SshKeyExportCxfResult, SshPrivateKeyImportErrorReason, SshPrivateKeyImportResult,
            SshPublicKeyDecodeResult, SshSignature, ssh_private_key_import_result,
        },
        ssh_certificates, ssh_import, ssh_keys,
        test_support::hex,
    };

    const FIXTURES: &str = concat!(env!("CARGO_MANIFEST_DIR"), "/tests/fixtures/ssh-ecdsa");
    /// The passphrase of every encrypted fixture.
    const PASSPHRASE: &[u8] = b"keyguard-test";
    const WRONG_PASSPHRASE: &[u8] = b"keyguard-wrong";
    /// `ssh-keygen -l -E sha256` of `ca.pub`.
    const CA_FINGERPRINT: &str = "SHA256:iquM2JH8Ea31rYkc7/2bpMjgV7iP+CAYC7X+9wGomUg";

    const fn bits(curve: Curve) -> u16 {
        match curve {
            Curve::P256 => 256,
            Curve::P384 => 384,
            Curve::P521 => 521,
        }
    }

    /// `ssh-keygen -l -E sha256` of `id_ecdsa_pNNN.pub`.
    const fn fingerprint(curve: Curve) -> &'static str {
        match curve {
            Curve::P256 => "SHA256:RWyb9/2Gn8keUA/CVnL4vQiCRsZ8+QiVL4e/oW9OpsU",
            Curve::P384 => "SHA256:99vzRqzN/uyVxQYShRL/8mHkV0PvNmZXCFUW8HNrcfI",
            Curve::P521 => "SHA256:U2aTj9QuQRKK1AD2EDqwXUmEForR3zkNwvv8WBfNuY4",
        }
    }

    /// The group order, as `openssl ecparam -param_enc explicit -text` prints it.
    fn order(curve: Curve) -> Vec<u8> {
        hex(match curve {
            Curve::P256 => "ffffffff00000000ffffffffffffffffbce6faada7179e84f3b9cac2fc632551",
            Curve::P384 => {
                "ffffffffffffffffffffffffffffffffffffffffffffffffc7634d81f4372ddf\
                 581a0db248b0a77aecec196accc52973"
            }
            Curve::P521 => {
                "01ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff\
                 fffa51868783bf2f966b7fcc0148f709a5d03bb5c9b8899c47aebb6fb71e9138\
                 6409"
            }
        })
    }

    /// OpenSSH's bounds for a private scalar (`sshkey_ec_validate_private`),
    /// full width: the least and greatest scalars it loads, `2^(b / 2)` and
    /// `n - 2`, where `b` is the bit length of the order `n`; then the
    /// scalars just outside them.
    fn openssh_bounds(curve: Curve) -> ([Vec<u8>; 2], [Vec<u8>; 2]) {
        // Rounded down: 128, 192 and 260.
        let half = usize::from(bits(curve) / 2);
        let length = curve.scalar_len();
        let mut lowest = vec![0_u8; length];
        lowest[length - 1 - half / 8] = 1 << (half % 8);
        let mut below_lowest = vec![0_u8; length];
        for bit in 0..half {
            below_lowest[length - 1 - bit / 8] |= 1 << (bit % 8);
        }
        // The orders end with `0x51`, `0x73` and `0x09`: no borrow.
        let mut highest = order(curve);
        *highest.last_mut().expect("order") -= 2;
        let mut above_highest = order(curve);
        *above_highest.last_mut().expect("order") -= 1;
        ([lowest, highest], [below_lowest, above_highest])
    }

    const fn ssh_curve(curve: Curve) -> EcdsaCurve {
        match curve {
            Curve::P256 => EcdsaCurve::NistP256,
            Curve::P384 => EcdsaCurve::NistP384,
            Curve::P521 => EcdsaCurve::NistP521,
        }
    }

    /// The longest RFC 5656 signature: each mpint may need a sign byte,
    /// except on P-521, whose values stay below 2^521.
    fn max_signature_len(curve: Curve) -> usize {
        2 * (4 + curve.scalar_len() + usize::from(curve != Curve::P521))
    }

    fn fixture(name: &str) -> String {
        std::fs::read_to_string(format!("{FIXTURES}/{name}")).expect("fixture file")
    }

    fn fixture_bytes(name: &str) -> Vec<u8> {
        std::fs::read(format!("{FIXTURES}/{name}")).expect("fixture file")
    }

    /// The public key line without its comment, as Keyguard stores it.
    fn public_line(curve: Curve) -> String {
        public_line_of(&format!("id_ecdsa_p{}.pub", bits(curve)))
    }

    fn public_line_of(name: &str) -> String {
        let text = fixture(name);
        let mut fields = text.split_whitespace();
        format!(
            "{} {}",
            fields.next().expect("algorithm"),
            fields.next().expect("key")
        )
    }

    fn public_blob(line: &str) -> Vec<u8> {
        PublicKey::from_openssh(line)
            .expect("public key")
            .to_bytes()
            .expect("public blob")
    }

    fn public_point(line: &str) -> Vec<u8> {
        PublicKey::from_openssh(line)
            .expect("public key")
            .key_data()
            .ecdsa()
            .expect("ECDSA key")
            .as_sec1_bytes()
            .to_vec()
    }

    /// A public key line of any point, valid or not.
    fn ssh_public_line(curve: Curve, point: &[u8]) -> String {
        let mut blob = Vec::new();
        write_public_blob(
            &mut blob,
            curve.algorithm().as_bytes(),
            curve.identifier().as_bytes(),
            point,
        )
        .expect("public blob");
        format!("{} {}", curve.algorithm(), Base64::encode_string(&blob))
    }

    /// The point with the low bit of `y` flipped: off the curve.
    fn off_curve(point: &[u8]) -> Vec<u8> {
        let mut point = point.to_vec();
        *point.last_mut().expect("point") ^= 1;
        assert!(
            Curve::ALL
                .iter()
                .all(|curve| !curve.is_valid_ssh_point(&point))
        );
        point
    }

    fn compressed(point: &[u8]) -> Vec<u8> {
        let length = (point.len() - 1) / 2;
        let mut compressed = vec![0x02 | (point[point.len() - 1] & 1)];
        compressed.extend_from_slice(&point[1..=length]);
        compressed
    }

    /// The X9.62 hybrid form of an uncompressed point: `0x06` or `0x07` with
    /// the parity of `y`, then `x || y`.
    fn hybrid(point: &[u8]) -> Vec<u8> {
        let mut hybrid = point.to_vec();
        hybrid[0] = 0x06 | (point[point.len() - 1] & 1);
        hybrid
    }

    /// The non-standard compact form of an uncompressed point: `0x05`, then
    /// `x`. OpenSSL and OpenSSH refuse it.
    fn compact(point: &[u8]) -> Vec<u8> {
        let length = (point.len() - 1) / 2;
        let mut compact = vec![0x05];
        compact.extend_from_slice(&point[1..=length]);
        compact
    }

    /// The base point `G`, uncompressed: the public point of the scalar 1.
    fn generator(curve: Curve) -> Vec<u8> {
        Keypair::from_any_scalar(curve, &[1])
            .expect("G")
            .public_point()
            .to_vec()
    }

    fn replace_all(haystack: &[u8], needle: &[u8], replacement: &[u8]) -> Vec<u8> {
        let mut output = Vec::with_capacity(haystack.len());
        let mut count = 0;
        let mut rest = haystack;
        while !rest.is_empty() {
            if let Some(after) = rest.strip_prefix(needle) {
                output.extend_from_slice(replacement);
                count += 1;
                rest = after;
            } else {
                output.push(rest[0]);
                rest = &rest[1..];
            }
        }
        assert!(count > 0, "the needle must occur");
        output
    }

    /// An SSH string: its length, then its value.
    fn ssh_string(value: &[u8]) -> Vec<u8> {
        let length = u32::try_from(value.len()).expect("length");
        [length.to_be_bytes().as_slice(), value].concat()
    }

    /// Reads an SSH string.
    fn read_string<'a>(input: &mut &'a [u8]) -> &'a [u8] {
        let (length, rest) = input.split_first_chunk::<4>().expect("string length");
        let length = usize::try_from(u32::from_be_bytes(*length)).expect("length");
        let (value, rest) = rest.split_at(length);
        *input = rest;
        value
    }

    /// The scalar mpint of an unencrypted openssh-key-v1 record, as written.
    fn scalar_mpint(record: &[u8]) -> Vec<u8> {
        let mut input = record.strip_prefix(OPENSSH_AUTH_MAGIC).expect("record");
        // The cipher, the KDF, its options, the key count and the public key.
        for _ in 0..3 {
            read_string(&mut input);
        }
        input = &input[4..];
        read_string(&mut input);
        // The checkints, the algorithm, the curve and the point.
        let mut private = &read_string(&mut input)[8..];
        for _ in 0..3 {
            read_string(&mut private);
        }
        read_string(&mut private).to_vec()
    }

    /// A positive RFC 4251 mpint without a superfluous zero.
    fn assert_minimal_mpint(value: &[u8]) {
        match value {
            [] => panic!("zero"),
            [0x80..=0xff, ..] => panic!("a negative mpint"),
            [0] | [0, 0..=0x7f, ..] => panic!("a superfluous zero: {value:02x?}"),
            _ => {}
        }
    }

    /// The DER body of a PEM document without encryption headers.
    fn pem_body(text: &str) -> Vec<u8> {
        let encoded: String = text
            .lines()
            .map(str::trim)
            .filter(|line| !line.is_empty() && !line.starts_with("-----"))
            .collect();
        Base64::decode_vec(&encoded).expect("PEM body")
    }

    fn pem(label: &str, der: &[u8]) -> String {
        let encoded = Base64::encode_string(der);
        let mut output = format!("-----BEGIN {label}-----\n");
        for line in encoded.as_bytes().chunks(64) {
            output.push_str(std::str::from_utf8(line).expect("Base64 is ASCII"));
            output.push('\n');
        }
        output.push_str(&format!("-----END {label}-----\n"));
        output
    }

    /// A DER TLV with a definite length.
    fn der(tag: u8, content: &[u8]) -> Vec<u8> {
        let mut output = vec![tag];
        match u8::try_from(content.len()) {
            Ok(length) if length < 0x80 => output.push(length),
            Ok(length) => output.extend_from_slice(&[0x81, length]),
            Err(_) => {
                let length = u16::try_from(content.len()).expect("test DER is short");
                output.push(0x82);
                output.extend_from_slice(&length.to_be_bytes());
            }
        }
        output.extend_from_slice(content);
        output
    }

    /// A DER INTEGER of a big-endian magnitude.
    fn integer(magnitude: &[u8]) -> Vec<u8> {
        let magnitude = strip_leading_zeroes(magnitude);
        let mut content = Vec::new();
        if magnitude.first().is_none_or(|byte| byte & 0x80 != 0) {
            content.push(0);
        }
        content.extend_from_slice(magnitude);
        der(0x02, &content)
    }

    /// The fields of explicit curve parameters, each a complete DER TLV.
    #[derive(Clone)]
    struct Explicit {
        version: Vec<u8>,
        field: Vec<u8>,
        a: Vec<u8>,
        b: Vec<u8>,
        seed: Option<Vec<u8>>,
        base: Vec<u8>,
        order: Vec<u8>,
        cofactor: Option<Vec<u8>>,
    }

    impl Explicit {
        /// The parameters of `curve` as OpenSSL writes them: full-width field
        /// elements, a seed and an uncompressed base point.
        fn of(curve: Curve) -> Self {
            let [p, a, b, n] = curve.domain().map(hex);
            Self {
                version: integer(&[1]),
                field: der(
                    0x30,
                    &[PRIME_FIELD_OID.to_der().expect("OID"), integer(&p)].concat(),
                ),
                a: der(0x04, &a),
                b: der(0x04, &b),
                seed: Some(der(0x03, &[[0].as_slice(), &[0x5a; 20]].concat())),
                base: der(0x04, &generator(curve)),
                order: integer(&n),
                cofactor: Some(integer(&[1])),
            }
        }

        fn encode(&self) -> Vec<u8> {
            let curve = [self.a.clone(), self.b.clone()]
                .into_iter()
                .chain(self.seed.clone())
                .collect::<Vec<_>>()
                .concat();
            let fields = [
                self.version.clone(),
                self.field.clone(),
                der(0x30, &curve),
                self.base.clone(),
                self.order.clone(),
            ]
            .into_iter()
            .chain(self.cofactor.clone())
            .collect::<Vec<_>>()
            .concat();
            der(0x30, &fields)
        }

        fn curve(&self) -> Option<Curve> {
            let encoded = self.encode();
            explicit_curve(AnyRef::from_der(&encoded).expect("parameters"))
        }
    }

    fn sec1(scalar: &[u8], curve: Option<ObjectIdentifier>, point: Option<&[u8]>) -> Vec<u8> {
        EcPrivateKey {
            private_key: scalar,
            parameters: curve.map(EcParameters::NamedCurve),
            public_key: point,
        }
        .to_der()
        .expect("SEC1 DER")
    }

    fn pkcs8(curve: ObjectIdentifier, inner: &[u8], point: Option<&[u8]>) -> Vec<u8> {
        let mut info = PrivateKeyInfo::new(
            AlgorithmIdentifierRef {
                oid: OID_EC_PUBLIC_KEY,
                parameters: Some(AnyRef::from(&curve)),
            },
            inner,
        );
        info.public_key = point;
        info.to_der().expect("PKCS#8 DER")
    }

    /// An unencrypted PPK v3 file of a key pair's SSH blobs. Its MAC key is
    /// empty.
    fn ppk_v3(curve: Curve, point: &[u8], scalar: &[u8]) -> String {
        let algorithm = curve.algorithm();
        let comment = "keyguard-test";
        let mut public = Vec::new();
        write_public_blob(
            &mut public,
            algorithm.as_bytes(),
            curve.identifier().as_bytes(),
            point,
        )
        .expect("public blob");
        let mut private = Vec::new();
        write_positive_mpint(&mut private, strip_leading_zeroes(scalar)).expect("scalar");
        let covered = [
            algorithm.as_bytes(),
            b"none".as_slice(),
            comment.as_bytes(),
            public.as_slice(),
            private.as_slice(),
        ]
        .map(ssh_string)
        .concat();
        let mac = aws_lc_rs::hmac::sign(
            &aws_lc_rs::hmac::Key::new(aws_lc_rs::hmac::HMAC_SHA256, b""),
            &covered,
        );
        let lines = |blob: &[u8]| {
            let encoded = Base64::encode_string(blob);
            let lines = encoded
                .as_bytes()
                .chunks(64)
                .map(|line| std::str::from_utf8(line).expect("Base64 is ASCII"))
                .collect::<Vec<_>>();
            format!("{}\n{}", lines.len(), lines.join("\n"))
        };
        let mac = mac
            .as_ref()
            .iter()
            .map(|byte| format!("{byte:02x}"))
            .collect::<String>();
        format!(
            "PuTTY-User-Key-File-3: {algorithm}\nEncryption: none\nComment: {comment}\n\
             Public-Lines: {}\nPrivate-Lines: {}\nPrivate-MAC: {mac}\n",
            lines(&public),
            lines(&private),
        )
    }

    fn material(payload: Vec<u8>) -> SshKeyMaterial {
        SshKeyMaterial::decode(payload.as_slice()).expect("SSH key material")
    }

    fn describe(mut material: SshKeyMaterial) -> SshKeyDescription {
        let payload = ssh_keys::describe(
            SshKeyType::try_from(material.r#type).expect("SSH key type"),
            std::mem::take(&mut material.private_key),
            std::mem::take(&mut material.public_key),
        )
        .expect("SSH key description");
        SshKeyDescription::decode(payload.as_slice()).expect("description payload")
    }

    fn import(document: &[u8], passphrase: Option<&[u8]>) -> ssh_private_key_import_result::Result {
        let payload = ssh_import::import(document.to_vec(), passphrase.map(<[u8]>::to_vec))
            .expect("import result");
        SshPrivateKeyImportResult::decode(payload.as_slice())
            .expect("import payload")
            .result
            .expect("import outcome")
    }

    fn imported(document: &[u8], passphrase: Option<&[u8]>) -> SshKeyMaterial {
        match import(document, passphrase) {
            ssh_private_key_import_result::Result::Success(success) => {
                success.key_material.expect("key material")
            }
            other => panic!("expected an imported key, got {other:?}"),
        }
    }

    fn import_error(document: &[u8], passphrase: Option<&[u8]>) -> SshPrivateKeyImportErrorReason {
        match import(document, passphrase) {
            ssh_private_key_import_result::Result::Error(error) => {
                SshPrivateKeyImportErrorReason::try_from(error.reason).expect("error reason")
            }
            other => panic!("expected an import error, got {other:?}"),
        }
    }

    fn passphrase_prompt(document: &[u8]) -> String {
        match import(document, None) {
            ssh_private_key_import_result::Result::NeedsPassphrase(prompt) => prompt.format_label,
            other => panic!("expected a passphrase prompt, got {other:?}"),
        }
    }

    fn agent_sign(
        private_key_pem: &str,
        public_key: Option<&str>,
        data: &[u8],
        flags: u32,
    ) -> Result<SshSignature, PrimitiveError> {
        let payload = ssh_keys::sign(
            private_key_pem.to_owned(),
            public_key.map(str::to_owned),
            data.to_vec(),
            flags,
        )?;
        Ok(SshSignature::decode(payload.as_slice()).expect("signature payload"))
    }

    fn export_cxf(private_key_pem: &str, public_key: &str) -> SshKeyExportCxfResult {
        let payload = ssh_keys::export_cxf(private_key_pem.to_owned(), public_key.to_owned())
            .expect("CXF export");
        SshKeyExportCxfResult::decode(payload.as_slice()).expect("CXF payload")
    }

    /// The fixed-width `r || s` of an RFC 5656 signature. Both mpints must be
    /// canonical, positive and nonzero.
    fn fixed_signature(curve: Curve, signature: &[u8]) -> Vec<u8> {
        let mut input = signature;
        let mut fixed = Vec::with_capacity(2 * curve.scalar_len());
        for _ in 0..2 {
            let value = read_string(&mut input);
            assert_minimal_mpint(value);
            let magnitude = strip_leading_zeroes(value);
            assert!(magnitude.len() <= curve.scalar_len());
            fixed.resize(fixed.len() + curve.scalar_len() - magnitude.len(), 0);
            fixed.extend_from_slice(magnitude);
        }
        assert!(input.is_empty(), "trailing signature bytes");
        fixed
    }

    fn verify(curve: Curve, point: &[u8], data: &[u8], signature: &[u8]) -> bool {
        let algorithm: &'static EcdsaVerificationAlgorithm = match curve {
            Curve::P256 => &ECDSA_P256_SHA256_FIXED,
            Curve::P384 => &ECDSA_P384_SHA384_FIXED,
            Curve::P521 => &ECDSA_P521_SHA512_FIXED,
        };
        UnparsedPublicKey::new(algorithm, point)
            .verify(data, &fixed_signature(curve, signature))
            .is_ok()
    }

    #[test]
    fn a_generated_key_describes_parses_and_signs() {
        for curve in Curve::ALL {
            let generated = material(ssh_keys::generate(curve.key_type(), 0).expect("generated"));
            assert_eq!(generated.r#type, curve.key_type() as i32);
            assert!(generated.private_key.starts_with(OPENSSH_AUTH_MAGIC));
            assert_minimal_mpint(&scalar_mpint(&generated.private_key));
            let blob = generated.public_key.clone();
            let description = describe(generated);
            let public = description.public_key_openssh.as_str();
            assert!(public.starts_with(&format!("{} ", curve.algorithm())));
            assert_eq!(public_blob(public), blob);
            assert!(
                description
                    .private_key_pem
                    .starts_with("-----BEGIN OPENSSH PRIVATE KEY-----\n")
            );

            let parsed = material(
                ssh_keys::parse(description.private_key_pem.clone(), public.to_owned())
                    .expect("parsed"),
            );
            assert_eq!(parsed.r#type, curve.key_type() as i32);
            assert_eq!(parsed.public_key, blob);
            assert_eq!(
                ssh_keys::private_key_rsa_bits(parsed.private_key.clone()),
                0
            );

            // The curve fixes the hash: the RSA SHA-2 flags change nothing.
            let point = public_point(public);
            for flags in [0, 2, 4] {
                for supplied in [None, Some(public)] {
                    let signature =
                        agent_sign(&description.private_key_pem, supplied, b"agent data", flags)
                            .expect("signature");
                    assert_eq!(signature.algorithm, curve.algorithm());
                    assert!((10..=max_signature_len(curve)).contains(&signature.signature.len()));
                    assert!(verify(curve, &point, b"agent data", &signature.signature));
                    assert!(!verify(curve, &point, b"other data", &signature.signature));
                    Signature::new(
                        Algorithm::Ecdsa {
                            curve: ssh_curve(curve),
                        },
                        signature.signature,
                    )
                    .expect("ssh-key accepts the signature");
                }
            }

            assert_eq!(
                ssh_keys::generate(curve.key_type(), 2048).err(),
                Some(PrimitiveError::InvalidArgument),
            );
        }
    }

    #[test]
    fn signatures_use_canonical_mpints() {
        // High bit set: a sign byte. Low value: the minimal length.
        let mut fixed = vec![0_u8; 64];
        fixed[0] = 0x80;
        fixed[63] = 1;
        let mut expected = vec![0, 0, 0, 33, 0, 0x80];
        expected.extend_from_slice(&[0; 31]);
        expected.extend_from_slice(&[0, 0, 0, 1, 1]);
        assert_eq!(ssh_signature_from_fixed(&fixed, 32), Ok(expected));

        // Leading zeros are dropped, before a sign byte is added.
        let mut fixed = vec![0_u8; 64];
        fixed[2] = 0xff;
        fixed[33] = 0x7f;
        let signature = ssh_signature_from_fixed(&fixed, 32).expect("signature");
        assert_eq!(signature[..6], [0, 0, 0, 31, 0, 0xff]);
        assert_eq!(signature[4 + 31..4 + 31 + 5], [0, 0, 0, 31, 0x7f]);
        assert_eq!(signature.len(), 2 * (4 + 31));

        // Zero components and other lengths are refused.
        let mut fixed = vec![0_u8; 64];
        fixed[0] = 1;
        assert_eq!(
            ssh_signature_from_fixed(&fixed, 32),
            Err(PrimitiveError::CryptoFailure)
        );
        assert_eq!(
            ssh_signature_from_fixed(&[1; 63], 32),
            Err(PrimitiveError::CryptoFailure)
        );

        // About half of real signatures need a sign byte.
        for curve in Curve::ALL {
            let keypair = Keypair::generate(curve).expect("key pair");
            for index in 0_u8..32 {
                let signature = keypair.sign(&[index]).expect("signature");
                assert!(signature.len() <= max_signature_len(curve));
                assert!(verify(curve, keypair.public_point(), &[index], &signature));
            }
        }
    }

    #[test]
    fn every_import_container_yields_the_same_key() {
        for curve in Curve::ALL {
            let bits = bits(curve);
            let public = public_line(curve);
            let blob = public_blob(&public);
            let point = public_point(&public);
            let canonical_pkcs8 = pem_body(&fixture(&format!("pkcs8-p{bits}-none.pem")));

            let mut documents = [
                format!("id_ecdsa_p{bits}"),
                format!("sec1-p{bits}-none.pem"),
                format!("pkcs8-p{bits}-none.pem"),
                format!("sec1-p{bits}-explicit-none.pem"),
                format!("pkcs8-p{bits}-explicit-none.pem"),
                format!("sec1-p{bits}-hybrid.pem"),
                format!("pkcs8-p{bits}-hybrid.pem"),
                format!("sec1-p{bits}-explicit-hybrid.pem"),
                format!("pkcs8-p{bits}-explicit-hybrid.pem"),
                format!("ppk-v2-p{bits}-none.ppk"),
                format!("ppk-v3-p{bits}-none.ppk"),
            ]
            .map(|name| (name, None))
            .to_vec();
            for (name, label) in [
                (format!("id_ecdsa_p{bits}.aes256-ctr.enc"), "OpenSSH"),
                (format!("sec1-p{bits}-aes128-cbc.pem"), "PEM"),
                (format!("pkcs8-p{bits}-pbes2-aes256-cbc.pem"), "PEM"),
                (format!("ppk-v2-p{bits}-aes256-cbc.ppk"), "PuTTY"),
                (format!("ppk-v3-p{bits}-argon2id-aes256-cbc.ppk"), "PuTTY"),
            ] {
                let document = fixture_bytes(&name);
                assert_eq!(passphrase_prompt(&document), label, "{name}");
                assert_eq!(
                    import_error(&document, Some(WRONG_PASSPHRASE)),
                    SshPrivateKeyImportErrorReason::InvalidPassphrase,
                    "{name}",
                );
                documents.push((name, Some(PASSPHRASE)));
            }

            for (name, passphrase) in documents {
                let material = imported(&fixture_bytes(&name), passphrase);
                assert_eq!(material.r#type, curve.key_type() as i32, "{name}");
                assert_eq!(material.public_key, blob, "{name}");
                // Every container is stored as openssh-key-v1.
                assert!(
                    material.private_key.starts_with(OPENSSH_AUTH_MAGIC),
                    "{name}"
                );
                let description = describe(material);
                assert_eq!(description.public_key_openssh, public, "{name}");
                assert_eq!(description.public_fingerprint, fingerprint(curve), "{name}");
                // The same scalar: the CXF export is OpenSSL's PKCS#8.
                assert_eq!(
                    export_cxf(&description.private_key_pem, &public).private_key_pkcs8,
                    canonical_pkcs8,
                    "{name}",
                );
                let signature = agent_sign(&description.private_key_pem, Some(&public), b"data", 0)
                    .expect("signature");
                assert!(
                    verify(curve, &point, b"data", &signature.signature),
                    "{name}"
                );
            }
        }
    }

    #[test]
    fn explicit_parameters_must_equal_a_supported_curve() {
        for curve in Curve::ALL {
            let [p, a, b, n] = curve.domain().map(hex);
            assert_eq!(n, order(curve));
            let other = Curve::ALL
                .into_iter()
                .find(|candidate| *candidate != curve)
                .expect("another curve");
            let base = generator(curve);
            assert!(curve.is_valid_ssh_point(&base));

            let mut accepted = Vec::new();
            let mut refused = Vec::new();
            let mut edit = |accept: bool, change: &dyn Fn(&mut Explicit)| {
                let mut parameters = Explicit::of(curve);
                change(&mut parameters);
                if accept {
                    accepted.push(parameters);
                } else {
                    refused.push(parameters);
                }
            };
            edit(true, &|_| {});
            // The optional fields, a compressed or hybrid base point, and
            // field elements without their leading zeros.
            edit(true, &|parameters| parameters.seed = None);
            edit(true, &|parameters| parameters.cofactor = None);
            edit(true, &|parameters| {
                parameters.base = der(0x04, &compressed(&base));
            });
            edit(true, &|parameters| {
                parameters.base = der(0x04, &hybrid(&base));
            });
            edit(true, &|parameters| {
                parameters.a = der(0x04, strip_leading_zeroes(&a));
                parameters.b = der(0x04, strip_leading_zeroes(&b));
            });
            // Any other value.
            let mut changed_b = b.clone();
            *changed_b.last_mut().expect("b") ^= 1;
            let mut changed_n = n.clone();
            *changed_n.last_mut().expect("n") ^= 2;
            let mut changed_p = p.clone();
            *changed_p.last_mut().expect("p") ^= 2;
            let doubled = Keypair::from_any_scalar(curve, &[2]).expect("2G");
            let mut wrong_parity = hybrid(&base);
            wrong_parity[0] ^= 1;
            edit(false, &|parameters| parameters.version = integer(&[2]));
            edit(false, &|parameters| {
                parameters.field = der(
                    0x30,
                    &[
                        ObjectIdentifier::new_unwrap("1.2.840.10045.1.2")
                            .to_der()
                            .expect("OID"),
                        integer(&p),
                    ]
                    .concat(),
                );
            });
            edit(false, &|parameters| {
                parameters.field = der(
                    0x30,
                    &[PRIME_FIELD_OID.to_der().expect("OID"), integer(&changed_p)].concat(),
                );
            });
            edit(false, &|parameters| parameters.a = der(0x04, &b));
            edit(false, &|parameters| parameters.b = der(0x04, &changed_b));
            edit(false, &|parameters| {
                parameters.base = der(0x04, doubled.public_point());
            });
            edit(false, &|parameters| {
                parameters.base = der(0x04, &off_curve(&base));
            });
            edit(false, &|parameters| {
                parameters.base = der(0x04, &wrong_parity);
            });
            // The compact form, whose decoder picks `G` itself on P-256 and
            // P-384, and the identity.
            edit(false, &|parameters| {
                parameters.base = der(0x04, &compact(&base));
            });
            edit(false, &|parameters| parameters.base = der(0x04, &[0]));
            edit(false, &|parameters| {
                parameters.base = der(0x04, &generator(other));
            });
            edit(false, &|parameters| parameters.order = integer(&changed_n));
            edit(false, &|parameters| {
                parameters.cofactor = Some(integer(&[2]))
            });
            edit(false, &|parameters| {
                parameters.cofactor = Some(integer(&[1]));
                parameters.order = integer(&[1]);
            });
            edit(false, &|parameters| {
                parameters.a = der(0x04, &Explicit::of(other).a[2..]);
            });

            for parameters in accepted {
                assert_eq!(parameters.curve(), Some(curve));
            }
            for parameters in refused {
                assert_eq!(parameters.curve(), None);
                assert_eq!(
                    parameters_curve(AnyRef::from_der(&parameters.encode()).expect("DER")),
                    Err(ParseError::UnsupportedCurve),
                );
            }
        }
    }

    #[test]
    fn explicit_parameter_fixtures_import_and_tampered_ones_do_not() {
        let directory = tempfile::tempdir().expect("temporary directory");
        for curve in Curve::ALL {
            let bits = bits(curve);
            let public = public_line(curve);
            // `openssl ec -param_enc explicit -conv_form hybrid` writes `G`
            // and the public key in the hybrid form.
            let base = hybrid(&generator(curve));
            for name in [
                format!("sec1-p{bits}-explicit-hybrid.pem"),
                format!("pkcs8-p{bits}-explicit-hybrid.pem"),
            ] {
                let der = pem_body(&fixture(&name));
                assert!(
                    der.windows(base.len()).any(|window| window == base),
                    "{name}"
                );
                let parts = parse_private_key_der(&der)
                    .map_err(|_| ())
                    .expect("explicit hybrid fixture");
                let point = hybrid(&public_point(&public));
                assert_eq!(parts.public_keys, [Some(point.as_slice()), None], "{name}");
            }
            for name in [
                format!("sec1-p{bits}-explicit-none.pem"),
                format!("pkcs8-p{bits}-explicit-none.pem"),
                format!("sec1-p{bits}-explicit-hybrid.pem"),
                format!("pkcs8-p{bits}-explicit-hybrid.pem"),
            ] {
                let material = imported(&fixture_bytes(&name), None);
                assert_eq!(material.public_key, public_blob(&public), "{name}");
                // OpenSSH loads the file, and what Keyguard stores of it.
                if openssh_supports(curve.algorithm()) {
                    for text in [fixture(&name), describe(material).private_key_pem.clone()] {
                        assert_eq!(
                            ssh_keygen_public(directory.path(), &text).as_deref(),
                            Some(public.as_str()),
                            "{name}",
                        );
                    }
                }
            }
        }
        // P-256 parameters whose `b` lost a bit.
        let tampered = "sec1-p256-explicit-tampered-b.pem";
        assert_eq!(
            import_error(&fixture_bytes(tampered), None),
            SshPrivateKeyImportErrorReason::UnsupportedAlgorithm,
        );
        assert_eq!(
            ssh_keys::parse(fixture(tampered), public_line(Curve::P256)).err(),
            Some(PrimitiveError::InvalidArgument),
        );
        assert_eq!(
            agent_sign(&fixture(tampered), None, b"data", 0).err(),
            Some(PrimitiveError::InvalidArgument),
        );
    }

    #[test]
    fn short_openssh_scalars_import_parse_and_sign() {
        for (curve, shape) in Curve::ALL
            .into_iter()
            .flat_map(|curve| [(curve, "short"), (curve, "signshort")])
        {
            let name = format!("id_ecdsa_p{}-{shape}", bits(curve));
            let text = fixture(&name);
            let public = public_line_of(&format!("{name}.pub"));
            let point = public_point(&public);
            // Shorter than the curve's width; the `-signshort` scalars start
            // with a sign byte.
            let original = scalar_mpint(&pem_body(&text));
            assert!(original.len() < curve.scalar_len(), "{name}");
            assert_eq!(original[0] == 0, shape == "signshort", "{name}");

            // Keyguard stores the scalar as OpenSSH wrote it.
            let imported = imported(text.as_bytes(), None);
            assert_eq!(imported.public_key, public_blob(&public), "{name}");
            assert_eq!(scalar_mpint(&imported.private_key), original, "{name}");
            let stored = PrivateKey::from_bytes(&imported.private_key).expect("record");
            let scalar = stored
                .key_data()
                .ecdsa()
                .expect("ECDSA")
                .private_key_bytes();
            assert_eq!(scalar.len(), curve.scalar_len(), "{name}");
            assert_eq!(scalar[0], 0, "{name}");

            // The OpenSSH text works as a stored key as well.
            let parsed = material(ssh_keys::parse(text.clone(), public.clone()).expect("parsed"));
            assert_eq!(parsed.r#type, curve.key_type() as i32, "{name}");
            let description = describe(parsed);
            assert_eq!(description.private_key_pem, text, "{name}");
            assert_eq!(description.public_key_openssh, public, "{name}");
            for private_key in [text.as_str(), &describe(imported).private_key_pem] {
                let signature =
                    agent_sign(private_key, Some(&public), b"data", 0).expect("signature");
                assert!(
                    verify(curve, &point, b"data", &signature.signature),
                    "{name}"
                );
            }
            assert_eq!(
                export_cxf(&text, &public).private_key_pkcs8,
                export_cxf(&description.private_key_pem, &public).private_key_pkcs8,
            );
        }

        let encrypted = fixture_bytes("id_ecdsa_p521-short.aes256-ctr.enc");
        assert_eq!(passphrase_prompt(&encrypted), "OpenSSH");
        assert_eq!(
            import_error(&encrypted, Some(WRONG_PASSPHRASE)),
            SshPrivateKeyImportErrorReason::InvalidPassphrase,
        );
        assert_eq!(
            imported(&encrypted, Some(PASSPHRASE)).public_key,
            public_blob(&public_line_of("id_ecdsa_p521-short.pub")),
        );
    }

    #[test]
    fn stored_scalars_are_minimal_mpints() {
        for curve in Curve::ALL {
            // Full width, and on P-384 with a sign byte: as OpenSSH wrote it.
            let name = format!("id_ecdsa_p{}", bits(curve));
            let text = fixture(&name);
            assert_eq!(
                scalar_mpint(&imported(text.as_bytes(), None).private_key),
                scalar_mpint(&pem_body(&text)),
                "{name}",
            );

            let [lowest, highest] = openssh_bounds(curve).0;
            // The order of P-521 starts with `0x01`, the others with `0xff`.
            let highest_mpint = if curve == Curve::P521 {
                highest.clone()
            } else {
                [&[0], highest.as_slice()].concat()
            };
            // Short scalars within OpenSSH's bounds: more than half as long
            // as the curve's width.
            let zeros = vec![0; curve.scalar_len() / 2 + 1];
            let short = |first: &[u8]| [first, &zeros].concat();
            for (scalar, mpint) in [
                (lowest.clone(), strip_leading_zeroes(&lowest).to_vec()),
                (short(&[0, 0, 0x7f]), short(&[0x7f])),
                (short(&[0x80]), short(&[0, 0x80])),
                (short(&[0, 0xff, 1]), short(&[0, 0xff, 1])),
                (highest, highest_mpint),
            ] {
                let keypair = Keypair::from_scalar(curve, &scalar, &[]).expect("scalar");
                let material = encode_material(&keypair, 7).expect("record");
                assert_eq!(scalar_mpint(&material.private_key), mpint, "{curve:?}");
            }
        }
    }

    #[test]
    fn other_curves_and_malformed_documents_are_refused() {
        let scalar = [1_u8; 32];
        let null_parameters = der(
            0x30,
            &[
                der(0x02, &[1]),
                der(0x04, &scalar),
                der(0xa0, &der(0x05, &[])),
            ]
            .concat(),
        );
        // The optional SEC1 fields: `[0]` parameters and `[1]` public key.
        let p256 = der(0xa0, &OID_SECP256R1.to_der().expect("OID"));
        let secp256k1 = der(0xa0, &OID_SECP256K1.to_der().expect("OID"));
        let point = der(
            0xa1,
            &der(
                0x03,
                &[
                    [0].as_slice(),
                    Keypair::from_scalar(Curve::P256, &scalar, &[])
                        .expect("key pair")
                        .public_point(),
                ]
                .concat(),
            ),
        );
        // An `ECPrivateKey` of `scalar` with these optional fields.
        let with_fields = |fields: &[&Vec<u8>]| {
            let mut content = [der(0x02, &[1]), der(0x04, &scalar)].concat();
            for field in fields {
                content.extend_from_slice(field);
            }
            der(0x30, &content)
        };
        for fields in [&[&p256][..], &[&p256, &point]] {
            let document = pem("EC PRIVATE KEY", &with_fields(fields));
            assert_eq!(
                imported(document.as_bytes(), None).r#type,
                SshKeyType::EcdsaP256 as i32
            );
        }
        // A second `[0]`, here naming another curve, or `[0]` after `[1]`.
        let duplicate_parameters = with_fields(&[&p256, &secp256k1]);
        let out_of_order = with_fields(&[&point, &p256]);
        for document in [&duplicate_parameters, &out_of_order] {
            assert!(matches!(
                parse_private_key_der(document),
                Err(ParseError::Malformed)
            ));
        }
        for (document, expected) in [
            // secp256k1, as SEC1 and PKCS#8.
            (
                pem("EC PRIVATE KEY", &sec1(&scalar, Some(OID_SECP256K1), None)),
                SshPrivateKeyImportErrorReason::UnsupportedAlgorithm,
            ),
            (
                pem(
                    "PRIVATE KEY",
                    &pkcs8(OID_SECP256K1, &sec1(&scalar, None, None), None),
                ),
                SshPrivateKeyImportErrorReason::UnsupportedAlgorithm,
            ),
            // implicitCA.
            (
                pem("EC PRIVATE KEY", &null_parameters),
                SshPrivateKeyImportErrorReason::UnsupportedAlgorithm,
            ),
            // No curve at all.
            (
                pem("EC PRIVATE KEY", &sec1(&scalar, None, None)),
                SshPrivateKeyImportErrorReason::MalformedKey,
            ),
            // PKCS#8 and its ECPrivateKey name different curves.
            (
                pem(
                    "PRIVATE KEY",
                    &pkcs8(
                        OID_SECP256R1,
                        &sec1(&scalar, Some(OID_SECP384R1), None),
                        None,
                    ),
                ),
                SshPrivateKeyImportErrorReason::MalformedKey,
            ),
            // ECPrivateKey version 2.
            (
                pem(
                    "EC PRIVATE KEY",
                    &der(
                        0x30,
                        &[
                            der(0x02, &[2]),
                            der(0x04, &scalar),
                            der(0xa0, &der(0x06, &hex("2a8648ce3d030107"))),
                        ]
                        .concat(),
                    ),
                ),
                SshPrivateKeyImportErrorReason::MalformedKey,
            ),
            (
                pem("EC PRIVATE KEY", b"\x30\x00"),
                SshPrivateKeyImportErrorReason::MalformedKey,
            ),
            (
                pem("EC PRIVATE KEY", &duplicate_parameters),
                SshPrivateKeyImportErrorReason::MalformedKey,
            ),
            (
                pem(
                    "PRIVATE KEY",
                    &pkcs8(OID_SECP256R1, &duplicate_parameters, None),
                ),
                SshPrivateKeyImportErrorReason::MalformedKey,
            ),
            (
                pem("EC PRIVATE KEY", &out_of_order),
                SshPrivateKeyImportErrorReason::MalformedKey,
            ),
        ] {
            assert_eq!(
                import_error(document.as_bytes(), None),
                expected,
                "{document}"
            );
        }
        assert!(matches!(
            parse_private_key_der(&null_parameters),
            Err(ParseError::UnsupportedCurve)
        ));
    }

    #[test]
    fn mismatched_keys_and_invalid_points_are_refused() {
        for curve in Curve::ALL {
            let bits = bits(curve);
            let public = public_line(curve);
            let point = public_point(&public);
            let openssh = fixture(&format!("id_ecdsa_p{bits}"));
            let other = Keypair::generate(curve).expect("other key");
            let other_public = ssh_public_line(curve, other.public_point());
            let off_curve_point = off_curve(&point);
            let off_curve_public = ssh_public_line(curve, &off_curve_point);

            // Another key of the same curve, a key of another curve, and a
            // point off the curve.
            let wrong_curve = Curve::ALL
                .into_iter()
                .find(|candidate| *candidate != curve)
                .expect("another curve");
            for supplied in [
                other_public.clone(),
                public_line(wrong_curve),
                off_curve_public.clone(),
            ] {
                assert_eq!(
                    ssh_keys::parse(openssh.clone(), supplied.clone()).err(),
                    Some(PrimitiveError::InvalidArgument),
                );
                assert_eq!(
                    agent_sign(&openssh, Some(&supplied), b"data", 0).err(),
                    Some(PrimitiveError::InvalidArgument),
                );
                assert_eq!(
                    ssh_keys::export_cxf(openssh.clone(), supplied).err(),
                    Some(PrimitiveError::InvalidArgument),
                );
            }
            assert_eq!(
                ssh_keys::public_key_decode(off_curve_public.clone()).err(),
                Some(PrimitiveError::InvalidArgument),
            );
            assert_eq!(
                ssh_keys::public_key_decode(ssh_public_line(curve, &compressed(&point))).err(),
                Some(PrimitiveError::InvalidArgument),
            );

            // An OpenSSH record whose point is off the curve, or another key's.
            let record = pem_body(&openssh);
            for (replacement, replacement_public) in [
                (off_curve_point.as_slice(), off_curve_public.as_str()),
                (other.public_point(), other_public.as_str()),
            ] {
                let tampered = pem(
                    "OPENSSH PRIVATE KEY",
                    &replace_all(&record, &point, replacement),
                );
                assert_eq!(
                    import_error(tampered.as_bytes(), None),
                    SshPrivateKeyImportErrorReason::MalformedKey,
                );
                assert_eq!(
                    ssh_keys::parse(tampered, replacement_public.to_owned()).err(),
                    Some(PrimitiveError::InvalidArgument),
                );
            }

            // SEC1 and PKCS#8 v2 documents with another key's public key.
            let fixture_der = pem_body(&fixture(&format!("pkcs8-p{bits}-none.pem")));
            let parts = parse_private_key_der(&fixture_der)
                .map_err(|_| ())
                .expect("PKCS#8 fixture");
            let scalar = parts.scalar;
            let mismatched_sec1 = sec1(scalar, Some(curve.oid()), Some(other.public_point()));
            let mismatched_pkcs8 = pkcs8(
                curve.oid(),
                &sec1(scalar, None, None),
                Some(other.public_point()),
            );
            for (label, document) in [
                ("EC PRIVATE KEY", &mismatched_sec1),
                ("PRIVATE KEY", &mismatched_pkcs8),
            ] {
                let document = pem(label, document);
                assert_eq!(
                    import_error(document.as_bytes(), None),
                    SshPrivateKeyImportErrorReason::MalformedKey,
                );
                assert_eq!(
                    ssh_keys::parse(document, public.clone()).err(),
                    Some(PrimitiveError::InvalidArgument),
                );
            }

            // A compressed embedded point is accepted when it is the right one.
            let compressed_sec1 = pem(
                "EC PRIVATE KEY",
                &sec1(scalar, Some(curve.oid()), Some(&compressed(&point))),
            );
            assert_eq!(
                imported(compressed_sec1.as_bytes(), None).public_key,
                public_blob(&public)
            );
        }
    }

    #[test]
    fn scalars_outside_the_group_are_refused() {
        for curve in Curve::ALL {
            let order = order(curve);
            assert_eq!(order.len(), curve.scalar_len());
            let mut above_order = order.clone();
            *above_order.last_mut().expect("order") += 1;
            let mut too_long = vec![1];
            too_long.extend_from_slice(&[0; 66]);

            for scalar in [
                vec![0; curve.scalar_len()],
                Vec::new(),
                order.clone(),
                above_order,
                vec![0xff; curve.scalar_len()],
                too_long,
            ] {
                assert!(
                    Keypair::from_scalar(curve, &scalar, &[]).is_err(),
                    "{curve:?} {scalar:02x?}"
                );
                assert!(
                    Keypair::from_any_scalar(curve, &scalar).is_err(),
                    "{curve:?} {scalar:02x?}"
                );
            }
            let [lowest, highest] = openssh_bounds(curve).0;
            for scalar in [[&[0, 0], lowest.as_slice()].concat(), lowest, highest] {
                let keypair = Keypair::from_scalar(curve, &scalar, &[]).expect("valid scalar");
                assert!(curve.is_valid_ssh_point(keypair.public_point()));
                let signature = keypair.sign(b"data").expect("signature");
                assert!(verify(curve, keypair.public_point(), b"data", &signature));
            }

            // Through import: SEC1 with the order as its scalar.
            let document = pem("EC PRIVATE KEY", &sec1(&order, Some(curve.oid()), None));
            assert_eq!(
                import_error(document.as_bytes(), None),
                SshPrivateKeyImportErrorReason::MalformedKey,
            );
        }
    }

    #[test]
    fn scalars_outside_openssh_bounds_are_refused() {
        let directory = tempfile::tempdir().expect("temporary directory");
        for curve in Curve::ALL {
            let (accepted, refused) = openssh_bounds(curve);
            let mut one = vec![0; curve.scalar_len()];
            *one.last_mut().expect("scalar") = 1;
            let scalars = accepted.into_iter().map(|scalar| (scalar, true)).chain(
                refused
                    .into_iter()
                    .chain([one])
                    .map(|scalar| (scalar, false)),
            );
            for (scalar, accept) in scalars {
                let name = format!("{curve:?} {scalar:02x?}");
                // Keyguard's own derivations take any scalar of the group.
                let keypair = Keypair::from_any_scalar(curve, &scalar).expect("scalar");
                let point = keypair.public_point();
                let public = ssh_public_line(curve, point);
                assert_eq!(
                    Keypair::from_scalar(curve, &scalar, &[]).is_ok(),
                    accept,
                    "{name}"
                );

                let openssh = pem(
                    "OPENSSH PRIVATE KEY",
                    &encode_material(&keypair, 7).expect("record").private_key,
                );
                let documents = [
                    openssh.clone(),
                    pem(
                        "EC PRIVATE KEY",
                        &sec1(&scalar, Some(curve.oid()), Some(point)),
                    ),
                    pem(
                        "PRIVATE KEY",
                        &pkcs8(curve.oid(), &sec1(&scalar, None, None), Some(point)),
                    ),
                    ppk_v3(curve, point, &scalar),
                ];
                for document in documents {
                    if !accept {
                        assert_eq!(
                            import_error(document.as_bytes(), None),
                            SshPrivateKeyImportErrorReason::MalformedKey,
                            "{name}",
                        );
                        if !document.starts_with("PuTTY") {
                            assert_eq!(
                                ssh_keys::parse(document.clone(), public.clone()).err(),
                                Some(PrimitiveError::InvalidArgument),
                                "{name}",
                            );
                            assert_eq!(
                                agent_sign(&document, None, b"data", 0).err(),
                                Some(PrimitiveError::InvalidArgument),
                                "{name}",
                            );
                        }
                        continue;
                    }
                    let imported = imported(document.as_bytes(), None);
                    assert_eq!(imported.public_key, public_blob(&public), "{name}");
                    let stored = describe(imported).private_key_pem.clone();
                    let signature =
                        agent_sign(&stored, Some(&public), b"data", 0).expect("signature");
                    assert!(
                        verify(curve, point, b"data", &signature.signature),
                        "{name}"
                    );
                    // OpenSSH loads what Keyguard stores.
                    if openssh_supports(curve.algorithm()) {
                        assert_eq!(
                            ssh_keygen_public(directory.path(), &stored).as_deref(),
                            Some(public.as_str()),
                            "{name}",
                        );
                    }
                }
                // OpenSSH loads a record exactly when Keyguard does.
                if openssh_supports(curve.algorithm()) {
                    assert_eq!(
                        ssh_keygen_public(directory.path(), &openssh),
                        accept.then_some(public),
                        "{name}",
                    );
                }
            }
        }
    }

    #[test]
    fn hybrid_embedded_points_must_be_the_derived_one() {
        for curve in Curve::ALL {
            let bits = bits(curve);
            let public = public_line(curve);
            let point = public_point(&public);
            // `openssl ec -conv_form hybrid` output, as SEC1 and PKCS#8.
            for name in [
                format!("sec1-p{bits}-hybrid.pem"),
                format!("pkcs8-p{bits}-hybrid.pem"),
            ] {
                let der = pem_body(&fixture(&name));
                let parts = parse_private_key_der(&der)
                    .map_err(|_| ())
                    .expect("hybrid fixture");
                assert_eq!(parts.public_keys, [Some(hybrid(&point).as_slice()), None]);
            }

            // The right point, and others: the parity tag flipped, another
            // `x` or `y` (keeping the tag right), another key's point, and a
            // truncated one.
            let other = Keypair::generate(curve).expect("other key");
            let mut wrong_parity = hybrid(&point);
            wrong_parity[0] ^= 1;
            let mut other_x = hybrid(&point);
            other_x[1] ^= 1;
            let mut other_y = hybrid(&point);
            *other_y.last_mut().expect("y") ^= 2;
            let truncated = hybrid(&point)[..point.len() - 1].to_vec();
            let scalar =
                parse_private_key_der(&pem_body(&fixture(&format!("pkcs8-p{bits}-none.pem"))))
                    .map_err(|_| ())
                    .expect("PKCS#8 fixture")
                    .scalar
                    .to_vec();
            for (embedded, accept) in [
                (hybrid(&point), true),
                (wrong_parity, false),
                (other_x, false),
                (other_y, false),
                (hybrid(other.public_point()), false),
                (truncated, false),
            ] {
                let documents = [
                    pem(
                        "EC PRIVATE KEY",
                        &sec1(&scalar, Some(curve.oid()), Some(&embedded)),
                    ),
                    pem(
                        "PRIVATE KEY",
                        &pkcs8(curve.oid(), &sec1(&scalar, None, None), Some(&embedded)),
                    ),
                ];
                for document in documents {
                    if accept {
                        assert_eq!(
                            imported(document.as_bytes(), None).public_key,
                            public_blob(&public)
                        );
                        ssh_keys::parse(document, public.clone()).expect("parsed");
                    } else {
                        assert_eq!(
                            import_error(document.as_bytes(), None),
                            SshPrivateKeyImportErrorReason::MalformedKey,
                            "{embedded:02x?}",
                        );
                        assert_eq!(
                            ssh_keys::parse(document, public.clone()).err(),
                            Some(PrimitiveError::InvalidArgument),
                        );
                    }
                }
            }

            // The SSH wire point must stay uncompressed.
            assert_eq!(
                ssh_keys::public_key_decode(ssh_public_line(curve, &hybrid(&point))).err(),
                Some(PrimitiveError::InvalidArgument),
            );
        }
    }

    #[test]
    fn compact_and_identity_embedded_points_are_refused() {
        for curve in Curve::ALL {
            // A key whose `y` is the root the compact decoder picks, so that
            // its `0x05 || x` decodes to the derived point.
            let [lowest, _] = openssh_bounds(curve).0;
            let (scalar, keypair) = (0_u8..64)
                .map(|offset| {
                    let mut scalar = lowest.clone();
                    *scalar.last_mut().expect("scalar") = offset;
                    let keypair = Keypair::from_scalar(curve, &scalar, &[]).expect("key pair");
                    (scalar, keypair)
                })
                .find(|(_, keypair)| {
                    let point = keypair.public_point();
                    curve.named().canonical_point(&compact(point)).as_deref() == Some(point)
                })
                .expect("a key whose compact point decodes to it");
            let point = keypair.public_point();
            let public = ssh_public_line(curve, point);

            for embedded in [compact(point), vec![0]] {
                assert!(
                    Keypair::from_scalar(curve, &scalar, &[Some(&embedded)]).is_err(),
                    "{embedded:02x?}"
                );
                let documents = [
                    pem(
                        "EC PRIVATE KEY",
                        &sec1(&scalar, Some(curve.oid()), Some(&embedded)),
                    ),
                    pem(
                        "PRIVATE KEY",
                        &pkcs8(curve.oid(), &sec1(&scalar, None, None), Some(&embedded)),
                    ),
                ];
                for document in documents {
                    assert_eq!(
                        import_error(document.as_bytes(), None),
                        SshPrivateKeyImportErrorReason::MalformedKey,
                        "{embedded:02x?}",
                    );
                    assert_eq!(
                        ssh_keys::parse(document.clone(), public.clone()).err(),
                        Some(PrimitiveError::InvalidArgument),
                    );
                    assert_eq!(
                        agent_sign(&document, None, b"data", 0).err(),
                        Some(PrimitiveError::InvalidArgument),
                    );
                }
            }
        }
    }

    #[test]
    fn stored_sec1_and_pkcs8_keys_parse_describe_sign_and_export() {
        for curve in Curve::ALL {
            let bits = bits(curve);
            let public = public_line(curve);
            let point = public_point(&public);
            let canonical_pkcs8 = pem_body(&fixture(&format!("pkcs8-p{bits}-none.pem")));
            for (name, label) in [
                (format!("id_ecdsa_p{bits}"), "OPENSSH PRIVATE KEY"),
                (format!("sec1-p{bits}-none.pem"), "EC PRIVATE KEY"),
                (format!("pkcs8-p{bits}-none.pem"), "PRIVATE KEY"),
                (format!("sec1-p{bits}-explicit-none.pem"), "EC PRIVATE KEY"),
                (format!("pkcs8-p{bits}-explicit-none.pem"), "PRIVATE KEY"),
                (format!("sec1-p{bits}-hybrid.pem"), "EC PRIVATE KEY"),
                (format!("pkcs8-p{bits}-hybrid.pem"), "PRIVATE KEY"),
                (
                    format!("sec1-p{bits}-explicit-hybrid.pem"),
                    "EC PRIVATE KEY",
                ),
                (format!("pkcs8-p{bits}-explicit-hybrid.pem"), "PRIVATE KEY"),
            ] {
                let text = fixture(&name);
                let parsed =
                    material(ssh_keys::parse(text.clone(), public.clone()).expect("parsed"));
                assert_eq!(parsed.r#type, curve.key_type() as i32, "{name}");
                assert_eq!(parsed.public_key, public_blob(&public), "{name}");
                let description = describe(parsed);
                // The stored form is kept as the tool wrote it.
                assert_eq!(description.private_key_pem, text, "{name}");
                assert!(
                    description
                        .private_key_pem
                        .starts_with(&format!("-----BEGIN {label}-----\n")),
                    "{name}"
                );
                assert_eq!(description.public_key_openssh, public, "{name}");
                assert_eq!(description.public_fingerprint, fingerprint(curve), "{name}");

                let signature = agent_sign(&text, Some(&public), b"data", 0).expect("signature");
                assert_eq!(signature.algorithm, curve.algorithm(), "{name}");
                assert!(
                    verify(curve, &point, b"data", &signature.signature),
                    "{name}"
                );

                let exported = export_cxf(&text, &public);
                assert_eq!(exported.r#type, curve.key_type() as i32, "{name}");
                assert_eq!(exported.private_key_pkcs8, canonical_pkcs8, "{name}");
            }

            // The CXF export imports back as the same key.
            let reimported = imported(pem("PRIVATE KEY", &canonical_pkcs8).as_bytes(), None);
            assert_eq!(reimported.public_key, public_blob(&public));
            let description = describe(reimported);
            assert_eq!(
                export_cxf(&description.private_key_pem, &public).private_key_pkcs8,
                canonical_pkcs8,
            );
        }
    }

    #[test]
    fn public_keys_decode_to_the_openssl_spki() {
        for curve in Curve::ALL {
            let bits = bits(curve);
            let expected = fixture_bytes(&format!("spki-p{bits}.der"));
            for line in [
                public_line(curve),
                fixture(&format!("id_ecdsa_p{bits}.pub")).trim().to_owned(),
            ] {
                let payload = ssh_keys::public_key_decode(line).expect("SPKI");
                let result = SshPublicKeyDecodeResult::decode(payload.as_slice()).expect("result");
                assert_eq!(result.r#type, curve.key_type() as i32);
                assert_eq!(result.spki_der, expected);
            }
        }
    }

    #[test]
    fn certificates_describe_and_match_their_keys() {
        for curve in Curve::ALL {
            let bits = bits(curve);
            let certificate = fixture(&format!("id_ecdsa_p{bits}-cert.pub"));
            let describe_certificate = |certificate: String, public_key: Option<String>| {
                let payload =
                    ssh_certificates::describe(certificate, public_key).expect("description");
                SshCertificateDescription::decode(payload.as_slice()).expect("payload")
            };

            let description = describe_certificate(
                certificate.clone(),
                Some(fixture(&format!("id_ecdsa_p{bits}.pub"))),
            );
            assert_eq!(description.r#type, SshCertificateType::User as i32);
            assert_eq!(description.key_id, format!("keyguard-ecdsa-p{bits}-user"));
            assert_eq!(description.principals, ["test-user"]);
            assert_eq!(description.ca_fingerprint, CA_FINGERPRINT);
            assert!(description.public_key_matches);

            let wrong_curve = Curve::ALL
                .into_iter()
                .find(|candidate| *candidate != curve)
                .expect("another curve");
            assert!(
                !describe_certificate(certificate.clone(), Some(public_line(wrong_curve)))
                    .public_key_matches
            );

            // A certified point off the curve never matches, even itself.
            let point = public_point(&public_line(curve));
            let mut fields = certificate.split_whitespace();
            let algorithm = fields.next().expect("certificate algorithm");
            let blob = Base64::decode_vec(fields.next().expect("certificate blob")).expect("blob");
            let tampered = format!(
                "{algorithm} {}",
                Base64::encode_string(&replace_all(&blob, &point, &off_curve(&point)))
            );
            let description =
                describe_certificate(tampered, Some(ssh_public_line(curve, &off_curve(&point))));
            assert!(!description.public_key_matches);

            // Nor does a compressed one.
            let compressed_point = compressed(&point);
            let tampered = format!(
                "{algorithm} {}",
                Base64::encode_string(&replace_all(
                    &blob,
                    &ssh_string(&point),
                    &ssh_string(&compressed_point),
                ))
            );
            let description =
                describe_certificate(tampered, Some(ssh_public_line(curve, &compressed_point)));
            assert!(!description.public_key_matches);
        }
    }

    #[test]
    fn openssl_ecparam_output_imports_and_works_as_stored_text() {
        // `openssl ecparam -genkey`: `EC PARAMETERS`, then `EC PRIVATE KEY`.
        let text = fixture("ecparam-p256-genkey.pem");
        let key_start = text.find("-----BEGIN EC PRIVATE KEY-----").expect("key");
        let (parameters, key) = text.split_at(key_start);
        assert!(parameters.starts_with("-----BEGIN EC PARAMETERS-----\n"));
        let public = public_line_of("ecparam-p256-genkey.pub");
        let point = public_point(&public);

        for text in [text.clone(), text.replace('\n', "\r\n")] {
            let imported = imported(text.as_bytes(), None);
            assert_eq!(imported.r#type, SshKeyType::EcdsaP256 as i32);
            assert_eq!(imported.public_key, public_blob(&public));

            let parsed = material(ssh_keys::parse(text.clone(), public.clone()).expect("parsed"));
            assert_eq!(parsed.public_key, public_blob(&public));
            // Keyguard keeps the key block only.
            assert_eq!(describe(parsed).private_key_pem, key);
            let signature = agent_sign(&text, Some(&public), b"data", 0).expect("signature");
            assert!(verify(Curve::P256, &point, b"data", &signature.signature));
            assert_eq!(
                export_cxf(&text, &public).private_key_pkcs8,
                export_cxf(key, &public).private_key_pkcs8,
            );
        }

        // The parameters alone hold no key, as `openssl ecparam -name
        // prime256v1` writes them: refused as before Keyguard skipped them.
        assert_eq!(skip_ec_parameters(parameters), parameters);
        assert_eq!(
            import_error(parameters.as_bytes(), None),
            SshPrivateKeyImportErrorReason::UnsupportedFormat,
        );
        assert_eq!(
            ssh_keys::parse(parameters.to_owned(), public.clone()).err(),
            Some(PrimitiveError::InvalidArgument),
        );
        assert_eq!(
            agent_sign(parameters, None, b"data", 0).err(),
            Some(PrimitiveError::InvalidArgument),
        );

        // Only one leading `EC PARAMETERS` block is skipped, and only a
        // complete one.
        let certificate = "-----BEGIN CERTIFICATE-----\nMA==\n-----END CERTIFICATE-----\n";
        for (document, reason) in [
            (
                format!("{parameters}{text}"),
                SshPrivateKeyImportErrorReason::UnsupportedFormat,
            ),
            (
                format!("{certificate}{key}"),
                SshPrivateKeyImportErrorReason::UnsupportedFormat,
            ),
            (
                text.replace("-----END EC PARAMETERS-----\n", ""),
                SshPrivateKeyImportErrorReason::MalformedKey,
            ),
        ] {
            assert_eq!(
                import_error(document.as_bytes(), None),
                reason,
                "{document}"
            );
            assert_eq!(
                ssh_keys::parse(document.clone(), public.clone()).err(),
                Some(PrimitiveError::InvalidArgument),
            );
            assert_eq!(
                agent_sign(&document, None, b"data", 0).err(),
                Some(PrimitiveError::InvalidArgument),
            );
        }
    }

    /// Whether the local OpenSSH knows the algorithm and has `ssh-keygen`;
    /// other machines skip the cross-checks.
    fn openssh_supports(algorithm: &str) -> bool {
        // `-?` only prints the usage; starting it proves `ssh-keygen` exists.
        let has_ssh_keygen = Command::new("ssh-keygen").arg("-?").output().is_ok();
        has_ssh_keygen
            && Command::new("ssh")
                .args(["-Q", "key"])
                .output()
                .is_ok_and(|output| {
                    output.status.success()
                        && String::from_utf8_lossy(&output.stdout)
                            .lines()
                            .any(|line| line.trim() == algorithm)
                })
    }

    fn write_private_file(path: &std::path::Path, contents: &str) {
        std::fs::write(path, contents).expect("key file");
        #[cfg(unix)]
        {
            use std::os::unix::fs::PermissionsExt as _;
            std::fs::set_permissions(path, std::fs::Permissions::from_mode(0o600))
                .expect("key permissions");
        }
    }

    /// The public key line `ssh-keygen -y` derives from a private key text,
    /// or `None` when it refuses to load it.
    fn ssh_keygen_public(directory: &std::path::Path, private_key: &str) -> Option<String> {
        let key_path = directory.join("id");
        write_private_file(&key_path, private_key);
        let derived = Command::new("ssh-keygen")
            .arg("-y")
            .arg("-f")
            .arg(&key_path)
            .output()
            .expect("ssh-keygen -y");
        derived.status.success().then(|| {
            String::from_utf8(derived.stdout)
                .expect("UTF-8")
                .trim()
                .to_owned()
        })
    }

    fn ssh_keygen_verifies(
        directory: &std::path::Path,
        public_key: &str,
        sshsig: &str,
        message: &[u8],
    ) -> bool {
        let signature_path = directory.join("message.sig");
        let signers_path = directory.join("allowed_signers");
        std::fs::write(&signature_path, sshsig).expect("signature file");
        std::fs::write(&signers_path, format!("signer {public_key}\n")).expect("signers");
        let mut child = Command::new("ssh-keygen")
            .args(["-Y", "verify", "-I", "signer", "-n", "file", "-f"])
            .arg(&signers_path)
            .arg("-s")
            .arg(&signature_path)
            .stdin(std::process::Stdio::piped())
            .stdout(std::process::Stdio::null())
            .stderr(std::process::Stdio::null())
            .spawn()
            .expect("ssh-keygen -Y verify");
        std::io::Write::write_all(&mut child.stdin.take().expect("stdin"), message)
            .expect("message");
        child.wait().expect("ssh-keygen exit").success()
    }

    #[test]
    fn ssh_keygen_accepts_generated_keys_and_signatures() {
        let directory = tempfile::tempdir().expect("temporary directory");
        let message = b"keyguard ECDSA signed message\n";
        for curve in Curve::ALL {
            if !openssh_supports(curve.algorithm()) {
                eprintln!("OpenSSH without {}; skipping", curve.algorithm());
                continue;
            }
            // Both stored scalar shapes: with a `0x00` sign byte and without.
            let mut seen = [false; 2];
            for _ in 0..64 {
                if seen == [true; 2] {
                    break;
                }
                let generated =
                    material(ssh_keys::generate(curve.key_type(), 0).expect("generated"));
                let signed = scalar_mpint(&generated.private_key)[0] == 0;
                if std::mem::replace(&mut seen[usize::from(signed)], true) {
                    continue;
                }
                let description = describe(generated);

                // OpenSSH reads the stored key and derives the same public key.
                let key_path = directory.path().join("id");
                write_private_file(&key_path, &description.private_key_pem);
                let derived = Command::new("ssh-keygen")
                    .arg("-y")
                    .arg("-f")
                    .arg(&key_path)
                    .output()
                    .expect("ssh-keygen -y");
                assert!(derived.status.success(), "{derived:?}");
                assert_eq!(
                    String::from_utf8(derived.stdout).expect("UTF-8").trim(),
                    description.public_key_openssh,
                );

                // OpenSSH verifies an SSHSIG made of an agent signature.
                let signed_data =
                    SshSig::signed_data("file", HashAlg::Sha512, message).expect("signed data");
                let signature = agent_sign(&description.private_key_pem, None, &signed_data, 0)
                    .expect("signature");
                let public =
                    PublicKey::from_openssh(&description.public_key_openssh).expect("public key");
                let sshsig = SshSig::new(
                    public.key_data().clone(),
                    "file",
                    HashAlg::Sha512,
                    Signature::new(
                        Algorithm::Ecdsa {
                            curve: ssh_curve(curve),
                        },
                        signature.signature,
                    )
                    .expect("signature"),
                )
                .expect("SSHSIG")
                .to_pem(LineEnding::LF)
                .expect("SSHSIG PEM");
                let public_key = description.public_key_openssh.as_str();
                assert!(ssh_keygen_verifies(
                    directory.path(),
                    public_key,
                    &sshsig,
                    message
                ));
                assert!(!ssh_keygen_verifies(
                    directory.path(),
                    public_key,
                    &sshsig,
                    b"another message\n"
                ));
            }
            assert_eq!(seen, [true; 2], "{curve:?}");

            // Keyguard verifies what OpenSSH signs with the fixture key.
            let key_path = directory.path().join("fixture");
            write_private_file(&key_path, &fixture(&format!("id_ecdsa_p{}", bits(curve))));
            let message_path = directory.path().join("fixture.message");
            std::fs::write(&message_path, message).expect("message file");
            let signed = Command::new("ssh-keygen")
                .args(["-Y", "sign", "-n", "file", "-f"])
                .arg(&key_path)
                .arg(&message_path)
                .output()
                .expect("ssh-keygen -Y sign");
            assert!(signed.status.success(), "{signed:?}");
            let sshsig = SshSig::from_pem(
                std::fs::read_to_string(directory.path().join("fixture.message.sig"))
                    .expect("SSHSIG file"),
            )
            .expect("SSHSIG");
            assert_eq!(sshsig.algorithm().as_str(), curve.algorithm());
            let signed_data = SshSig::signed_data(sshsig.namespace(), sshsig.hash_alg(), message)
                .expect("signed data");
            let point = public_point(&public_line(curve));
            assert!(verify(
                curve,
                &point,
                &signed_data,
                sshsig.signature_bytes()
            ));
            std::fs::remove_file(directory.path().join("fixture.message.sig")).expect("cleanup");
        }
    }
}
