//! WebAuthn passkey key generation, PKCS#8 validation, and signing.

use aws_lc_rs::{
    constant_time,
    encoding::{AsDer, AsRawBytes as _, Pkcs8V1Der, PublicKeyX509Der},
    rand::{SecureRandom, SystemRandom},
    rsa::KeySize,
    signature::{
        ECDSA_P521_SHA512_ASN1_SIGNING, EcdsaKeyPair, Ed25519KeyPair, KeyPair, ML_DSA_44_SIGNING,
        ML_DSA_65_SIGNING, ML_DSA_87_SIGNING, PqdsaKeyPair, PqdsaSigningAlgorithm,
        RSA_PKCS1_SHA256, RsaKeyPair,
    },
};
use p256::{
    NistP256,
    ecdsa::signature::Signer as _,
    elliptic_curve::{
        AffinePoint, CurveArithmetic, FieldBytes, FieldBytesEncoding as _, FieldBytesSize,
        PublicKey, SecretKey,
        generic_array::typenum::Unsigned as _,
        sec1::{FromEncodedPoint, ModulusSize, ToEncodedPoint},
    },
    pkcs8::{AssociatedOid, EncodePrivateKey as _, EncodePublicKey as _},
};
use p384::NistP384;
use p521::NistP521;
use pkcs1::{RsaPrivateKey, RsaPublicKey};
use pkcs8::{
    ObjectIdentifier, PrivateKeyInfo,
    der::{
        Decode as _,
        asn1::{ObjectIdentifier as DerObjectIdentifier, OctetStringRef},
    },
};
use prost::Message;
use sec1::{EcParameters, EcPrivateKey};
use zeroize::Zeroizing;

use crate::{
    pem::public_key::{OID_ED25519, OID_RSA_ENCRYPTION, is_null_or_absent, rsa_modulus_bits},
    primitives::PrimitiveError,
    protocol::{
        PasskeyAlgorithm, PasskeyKeyError, PasskeyKeyInspection, PasskeyKeyMaterial,
        PasskeyKeyProfile, PasskeySignResult, PasskeySignature,
    },
};

pub(crate) const MAX_PRIVATE_KEY_BYTES: usize = 8 * 1024;
pub(crate) const MAX_SIGN_DATA_BYTES: usize = 64 * 1024;

const EC_PUBLIC_KEY_OID: ObjectIdentifier = ObjectIdentifier::new_unwrap("1.2.840.10045.2.1");

const ML_DSA_44_OID: ObjectIdentifier = ObjectIdentifier::new_unwrap("2.16.840.1.101.3.4.3.17");
const ML_DSA_65_OID: ObjectIdentifier = ObjectIdentifier::new_unwrap("2.16.840.1.101.3.4.3.18");
const ML_DSA_87_OID: ObjectIdentifier = ObjectIdentifier::new_unwrap("2.16.840.1.101.3.4.3.19");
// FIPS 204 table 2 expanded private key sizes; AWS-LC exposes no accessor.
const ML_DSA_44_EXPANDED_KEY_LEN: usize = 2560;
const ML_DSA_65_EXPANDED_KEY_LEN: usize = 4032;
const ML_DSA_87_EXPANDED_KEY_LEN: usize = 4896;

#[derive(Debug)]
enum PasskeySecret {
    P256(SecretKey<NistP256>),
    P384(SecretKey<NistP384>),
    P521(SecretKey<NistP521>),
    MlDsa44(PqdsaKeyPair),
    MlDsa65(PqdsaKeyPair),
    MlDsa87(PqdsaKeyPair),
    Ed25519(Ed25519KeyPair),
    Rsa(RsaKeyPair),
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
enum KeyIssue {
    Malformed,
    Unsupported,
    ResourceLimit,
    CryptoFailure,
}

pub(crate) fn generate(algorithm: i32) -> Result<Vec<u8>, PrimitiveError> {
    let key = match PasskeyAlgorithm::try_from(algorithm) {
        Ok(PasskeyAlgorithm::Es256) => PasskeySecret::P256(random_secret_key()?),
        Ok(PasskeyAlgorithm::Es384) => PasskeySecret::P384(random_secret_key()?),
        Ok(PasskeyAlgorithm::Es512) => PasskeySecret::P521(random_secret_key()?),
        Ok(PasskeyAlgorithm::MlDsa44) => PasskeySecret::MlDsa44(random_ml_dsa(&ML_DSA_44_SIGNING)?),
        Ok(PasskeyAlgorithm::MlDsa65) => PasskeySecret::MlDsa65(random_ml_dsa(&ML_DSA_65_SIGNING)?),
        Ok(PasskeyAlgorithm::MlDsa87) => PasskeySecret::MlDsa87(random_ml_dsa(&ML_DSA_87_SIGNING)?),
        Ok(PasskeyAlgorithm::Eddsa) => PasskeySecret::Ed25519(
            Ed25519KeyPair::generate().map_err(|_| PrimitiveError::CryptoFailure)?,
        ),
        Ok(PasskeyAlgorithm::Rs256) => PasskeySecret::Rsa(
            RsaKeyPair::generate(KeySize::Rsa2048).map_err(|_| PrimitiveError::CryptoFailure)?,
        ),
        Ok(PasskeyAlgorithm::Unspecified) | Err(_) => return Err(PrimitiveError::InvalidArgument),
    };
    Ok(encode_material(&key)?.encode_to_vec())
}

/// A uniformly random P-256 private key; out-of-range scalars are redrawn.
pub(crate) fn random_p256_secret_key() -> Result<p256::SecretKey, PrimitiveError> {
    random_secret_key()
}

/// The bits of a scalar's first byte that the order of the curve uses. P-521
/// uses one: drawing the other seven would have 127 of 128 scalars redrawn.
fn first_byte_mask<C: CurveArithmetic>() -> u8 {
    u8::MAX >> C::ORDER.encode_field_bytes()[0].leading_zeros()
}

/// A uniformly random private key; out-of-range scalars are redrawn.
fn random_secret_key<C: CurveArithmetic>() -> Result<SecretKey<C>, PrimitiveError> {
    let rng = SystemRandom::new();
    let mask = first_byte_mask::<C>();
    let mut scalar = Zeroizing::new(FieldBytes::<C>::default());
    loop {
        rng.fill(&mut scalar)
            .map_err(|_| PrimitiveError::CryptoFailure)?;
        scalar[0] &= mask;
        if let Ok(secret_key) = SecretKey::from_bytes(&scalar) {
            return Ok(secret_key);
        }
    }
}

fn random_ml_dsa(
    algorithm: &'static PqdsaSigningAlgorithm,
) -> Result<PqdsaKeyPair, PrimitiveError> {
    PqdsaKeyPair::generate(algorithm).map_err(|_| PrimitiveError::CryptoFailure)
}

pub(crate) fn inspect(private_key_pkcs8: Vec<u8>) -> Result<Vec<u8>, PrimitiveError> {
    let private_key_pkcs8 = Zeroizing::new(private_key_pkcs8);
    let result = match parse_private_key(&private_key_pkcs8) {
        Ok(secret_key) => PasskeyKeyInspection {
            key_material: Some(encode_material(&secret_key)?),
            error: PasskeyKeyError::Unspecified as i32,
        },
        Err(issue) => PasskeyKeyInspection {
            key_material: None,
            error: issue.to_proto()? as i32,
        },
    };
    Ok(result.encode_to_vec())
}

pub(crate) fn sign(
    algorithm: i32,
    private_key_pkcs8: Vec<u8>,
    data: Vec<u8>,
) -> Result<Vec<u8>, PrimitiveError> {
    // The dispatcher transfers ownership of both secrets out of the protobuf
    // request, so the local copies must retain zeroizing ownership on every
    // early-return path.
    let private_key_pkcs8 = Zeroizing::new(private_key_pkcs8);
    let data = Zeroizing::new(data);
    let algorithm = match PasskeyAlgorithm::try_from(algorithm) {
        Ok(alg) if alg != PasskeyAlgorithm::Unspecified => alg,
        _ => return Err(PrimitiveError::InvalidArgument),
    };
    if data.len() > MAX_SIGN_DATA_BYTES {
        return Err(PrimitiveError::ResourceLimit);
    }

    let signature = match (algorithm, parse_private_key(&private_key_pkcs8)) {
        (PasskeyAlgorithm::Es256, Ok(PasskeySecret::P256(key))) => {
            let signature: p256::ecdsa::Signature = p256::ecdsa::SigningKey::from(key).sign(&data);
            Ok(signature.to_der().as_bytes().to_vec())
        }
        (PasskeyAlgorithm::Es384, Ok(PasskeySecret::P384(key))) => {
            let signature: p384::ecdsa::Signature = p384::ecdsa::SigningKey::from(key).sign(&data);
            Ok(signature.to_der().as_bytes().to_vec())
        }
        (PasskeyAlgorithm::Es512, Ok(PasskeySecret::P521(key))) => {
            // AWS-LC signs, as it does for P-521 SSH keys: the p521 crate has no
            // deterministic signer.
            let key = EcdsaKeyPair::from_private_key_and_public_key(
                &ECDSA_P521_SHA512_ASN1_SIGNING,
                &Zeroizing::new(key.to_bytes()),
                key.public_key().to_encoded_point(false).as_bytes(),
            )
            .map_err(|_| PrimitiveError::CryptoFailure)?;
            let signature = key
                .sign(&SystemRandom::new(), &data)
                .map_err(|_| PrimitiveError::CryptoFailure)?;
            Ok(signature.as_ref().to_vec())
        }
        (PasskeyAlgorithm::MlDsa44, Ok(PasskeySecret::MlDsa44(key)))
        | (PasskeyAlgorithm::MlDsa65, Ok(PasskeySecret::MlDsa65(key)))
        | (PasskeyAlgorithm::MlDsa87, Ok(PasskeySecret::MlDsa87(key))) => {
            // Pure ML-DSA, empty context, over the complete WebAuthn signed data.
            let mut signature = vec![0; key.algorithm().signature_len()];
            let size = key
                .sign(&data, &mut signature)
                .map_err(|_| PrimitiveError::CryptoFailure)?;
            if size != signature.len() {
                return Err(PrimitiveError::CryptoFailure);
            }
            Ok(signature)
        }
        (PasskeyAlgorithm::Eddsa, Ok(PasskeySecret::Ed25519(key))) => {
            let signature = key
                .try_sign(&data)
                .map_err(|_| PrimitiveError::CryptoFailure)?;
            Ok(signature.as_ref().to_vec())
        }
        (PasskeyAlgorithm::Rs256, Ok(PasskeySecret::Rsa(key))) => {
            let mut signature = vec![0; key.public_modulus_len()];
            key.sign(
                &RSA_PKCS1_SHA256,
                &SystemRandom::new(),
                &data,
                &mut signature,
            )
            .map_err(|_| PrimitiveError::CryptoFailure)?;
            Ok(signature)
        }
        (_, Err(issue)) => Err(issue),
        _ => Err(KeyIssue::Unsupported),
    };
    let result = match signature {
        Ok(signature) => PasskeySignResult {
            signature: Some(PasskeySignature {
                algorithm: algorithm as i32,
                signature,
            }),
            error: PasskeyKeyError::Unspecified as i32,
        },
        Err(issue) => PasskeySignResult {
            signature: None,
            error: issue.to_proto()? as i32,
        },
    };
    Ok(result.encode_to_vec())
}

fn parse_private_key(input: &[u8]) -> Result<PasskeySecret, KeyIssue> {
    if input.len() > MAX_PRIVATE_KEY_BYTES {
        return Err(KeyIssue::ResourceLimit);
    }

    let info = PrivateKeyInfo::from_der(input).map_err(|_| KeyIssue::Malformed)?;
    match info.algorithm.oid {
        ML_DSA_44_OID => {
            return parse_ml_dsa(&info, &ML_DSA_44_SIGNING, ML_DSA_44_EXPANDED_KEY_LEN)
                .map(PasskeySecret::MlDsa44);
        }
        ML_DSA_65_OID => {
            return parse_ml_dsa(&info, &ML_DSA_65_SIGNING, ML_DSA_65_EXPANDED_KEY_LEN)
                .map(PasskeySecret::MlDsa65);
        }
        ML_DSA_87_OID => {
            return parse_ml_dsa(&info, &ML_DSA_87_SIGNING, ML_DSA_87_EXPANDED_KEY_LEN)
                .map(PasskeySecret::MlDsa87);
        }
        OID_ED25519 => {
            // AWS-LC also checks a public key in the document against the seed.
            return Ed25519KeyPair::from_pkcs8(input)
                .map(PasskeySecret::Ed25519)
                .map_err(|_| KeyIssue::Malformed);
        }
        OID_RSA_ENCRYPTION => return parse_rsa(&info).map(PasskeySecret::Rsa),
        EC_PUBLIC_KEY_OID => (),
        _ => return Err(KeyIssue::Unsupported),
    }

    let parameters = info.algorithm.parameters.ok_or(KeyIssue::Unsupported)?;
    let curve_oid = parameters
        .decode_as::<DerObjectIdentifier>()
        .map_err(|_| KeyIssue::Unsupported)?;
    match curve_oid {
        NistP256::OID => parse_ec(&info).map(PasskeySecret::P256),
        NistP384::OID => parse_ec(&info).map(PasskeySecret::P384),
        NistP521::OID => parse_ec(&info).map(PasskeySecret::P521),
        _ => Err(KeyIssue::Unsupported),
    }
}

/// RFC 9881 §6. Accept a seed alone or with a matching expanded key.
/// Inspection always emits Bitwarden's seed-only encoding.
fn parse_ml_dsa(
    info: &PrivateKeyInfo<'_>,
    algorithm: &'static PqdsaSigningAlgorithm,
    expanded_len: usize,
) -> Result<PqdsaKeyPair, KeyIssue> {
    if info.algorithm.parameters.is_some() {
        return Err(KeyIssue::Malformed);
    }
    let (seed, expanded) = match info.private_key {
        [0x80, 32, seed @ ..] => (seed, None),
        [0x30, ..] => {
            let [seed, expanded] = <[OctetStringRef; 2]>::from_der(info.private_key)
                .map_err(|_| KeyIssue::Malformed)?;
            (seed.as_bytes(), Some(expanded.as_bytes()))
        }
        // An expanded key alone cannot be converted back to a seed.
        [0x04, ..]
            if OctetStringRef::from_der(info.private_key)
                .is_ok_and(|key| key.as_bytes().len() == expanded_len) =>
        {
            return Err(KeyIssue::Unsupported);
        }
        _ => return Err(KeyIssue::Malformed),
    };
    if seed.len() != algorithm.seed_len() || expanded.is_some_and(|key| key.len() != expanded_len) {
        return Err(KeyIssue::Malformed);
    }
    let key = PqdsaKeyPair::from_seed(algorithm, seed).map_err(|_| KeyIssue::CryptoFailure)?;
    if let Some(expanded) = expanded {
        let derived = key
            .private_key()
            .as_raw_bytes()
            .map_err(|_| KeyIssue::CryptoFailure)?;
        constant_time::verify_slices_are_equal(derived.as_ref(), expanded)
            .map_err(|_| KeyIssue::Malformed)?;
    }
    if info
        .public_key
        .is_some_and(|public| public != key.public_key().as_ref())
    {
        return Err(KeyIssue::Malformed);
    }
    Ok(key)
}

/// RFC 8017 appendix A: a two-prime key with every CRT value. The NULL
/// parameters may be missing on input; inspection always emits them.
fn parse_rsa(info: &PrivateKeyInfo<'_>) -> Result<RsaKeyPair, KeyIssue> {
    if !is_null_or_absent(info.algorithm.parameters) {
        return Err(KeyIssue::Malformed);
    }
    // AWS-LC ignores bytes after the key, which this parser refuses.
    let modulus = RsaPrivateKey::from_der(info.private_key)
        .map_err(|_| KeyIssue::Malformed)?
        .modulus;
    if !matches!(rsa_modulus_bits(modulus.as_bytes()), 2048 | 3072) {
        return Err(KeyIssue::Unsupported);
    }
    let key = RsaKeyPair::from_der(info.private_key).map_err(|_| KeyIssue::Malformed)?;
    if info
        .public_key
        .is_some_and(|public| public != key.public_key().as_ref())
    {
        return Err(KeyIssue::Malformed);
    }
    Ok(key)
}

/// Parses an RFC 5915 key with a fixed-width scalar and checks that every
/// embedded SEC1 public key, compressed or not, matches it.
fn parse_ec<C>(info: &PrivateKeyInfo<'_>) -> Result<SecretKey<C>, KeyIssue>
where
    C: CurveArithmetic + AssociatedOid,
    FieldBytesSize<C>: ModulusSize,
    AffinePoint<C>: FromEncodedPoint<C> + ToEncodedPoint<C>,
{
    let key = EcPrivateKey::from_der(info.private_key).map_err(|_| KeyIssue::Malformed)?;
    if key
        .parameters
        .is_some_and(|parameters| parameters != EcParameters::NamedCurve(C::OID))
    {
        return Err(KeyIssue::Unsupported);
    }
    if key.private_key.len() != FieldBytesSize::<C>::USIZE {
        return Err(KeyIssue::Malformed);
    }
    let secret_key =
        SecretKey::<C>::from_slice(key.private_key).map_err(|_| KeyIssue::Malformed)?;
    for encoded in [key.public_key, info.public_key].into_iter().flatten() {
        let public_key =
            PublicKey::<C>::from_sec1_bytes(encoded).map_err(|_| KeyIssue::Malformed)?;
        if public_key != secret_key.public_key() {
            return Err(KeyIssue::Malformed);
        }
    }
    Ok(secret_key)
}

fn encode_material(key: &PasskeySecret) -> Result<PasskeyKeyMaterial, PrimitiveError> {
    match key {
        PasskeySecret::P256(key) => encode_ec(key, PasskeyKeyProfile::EcP256),
        PasskeySecret::P384(key) => encode_ec(key, PasskeyKeyProfile::EcP384),
        PasskeySecret::P521(key) => encode_ec(key, PasskeyKeyProfile::EcP521),
        PasskeySecret::MlDsa44(key) => encode_ml_dsa(key, PasskeyKeyProfile::MlDsa44),
        PasskeySecret::MlDsa65(key) => encode_ml_dsa(key, PasskeyKeyProfile::MlDsa65),
        PasskeySecret::MlDsa87(key) => encode_ml_dsa(key, PasskeyKeyProfile::MlDsa87),
        PasskeySecret::Ed25519(key) => {
            encode_raw(key, key.public_key(), PasskeyKeyProfile::Ed25519)
        }
        PasskeySecret::Rsa(key) => encode_rsa(key),
    }
}

fn encode_ml_dsa(
    key: &PqdsaKeyPair,
    profile: PasskeyKeyProfile,
) -> Result<PasskeyKeyMaterial, PrimitiveError> {
    encode_raw(&key.private_key(), key.public_key(), profile)
}

fn encode_raw(
    private_key: &impl AsDer<Pkcs8V1Der<'static>>,
    public_key: &(impl AsDer<PublicKeyX509Der<'static>> + AsRef<[u8]>),
    profile: PasskeyKeyProfile,
) -> Result<PasskeyKeyMaterial, PrimitiveError> {
    let mut material = encode_documents(private_key, public_key, profile)?;
    material.public_key_raw = public_key.as_ref().to_vec();
    Ok(material)
}

fn encode_rsa(key: &RsaKeyPair) -> Result<PasskeyKeyMaterial, PrimitiveError> {
    let mut material = encode_documents(key, key.public_key(), PasskeyKeyProfile::Rsa)?;
    let public_key = RsaPublicKey::from_der(key.public_key().as_ref())
        .map_err(|_| PrimitiveError::CryptoFailure)?;
    material.public_key_n = public_key.modulus.as_bytes().to_vec();
    material.public_key_e = public_key.public_exponent.as_bytes().to_vec();
    Ok(material)
}

/// The v1 private key is the one most apps read.
fn encode_documents(
    private_key: &impl AsDer<Pkcs8V1Der<'static>>,
    public_key: &impl AsDer<PublicKeyX509Der<'static>>,
    profile: PasskeyKeyProfile,
) -> Result<PasskeyKeyMaterial, PrimitiveError> {
    let pkcs8 = private_key
        .as_der()
        .map_err(|_| PrimitiveError::CryptoFailure)?;
    let spki = public_key
        .as_der()
        .map_err(|_| PrimitiveError::CryptoFailure)?;
    Ok(documents(profile, pkcs8.as_ref(), spki.as_ref()))
}

fn encode_ec<C>(
    secret_key: &SecretKey<C>,
    profile: PasskeyKeyProfile,
) -> Result<PasskeyKeyMaterial, PrimitiveError>
where
    C: AssociatedOid + CurveArithmetic,
    FieldBytesSize<C>: ModulusSize,
    AffinePoint<C>: FromEncodedPoint<C> + ToEncodedPoint<C>,
{
    let private_key = secret_key
        .to_pkcs8_der()
        .map_err(|_| PrimitiveError::CryptoFailure)?;
    let public_key = secret_key.public_key();
    let spki = public_key
        .to_public_key_der()
        .map_err(|_| PrimitiveError::CryptoFailure)?;
    let point = public_key.to_encoded_point(false);
    let mut material = documents(profile, private_key.as_bytes(), spki.as_bytes());
    material.public_key_x = point.x().ok_or(PrimitiveError::CryptoFailure)?.to_vec();
    material.public_key_y = point.y().ok_or(PrimitiveError::CryptoFailure)?.to_vec();
    Ok(material)
}

/// Key material without the form of the public key that its COSE key needs.
fn documents(profile: PasskeyKeyProfile, pkcs8: &[u8], spki: &[u8]) -> PasskeyKeyMaterial {
    PasskeyKeyMaterial {
        profile: profile as i32,
        private_key_pkcs8: pkcs8.to_vec(),
        public_key_spki: spki.to_vec(),
        public_key_raw: Vec::new(),
        public_key_x: Vec::new(),
        public_key_y: Vec::new(),
        public_key_n: Vec::new(),
        public_key_e: Vec::new(),
    }
}

impl KeyIssue {
    fn to_proto(self) -> Result<PasskeyKeyError, PrimitiveError> {
        match self {
            Self::Malformed => Ok(PasskeyKeyError::Malformed),
            Self::Unsupported => Ok(PasskeyKeyError::Unsupported),
            Self::ResourceLimit => Ok(PasskeyKeyError::ResourceLimit),
            Self::CryptoFailure => Err(PrimitiveError::CryptoFailure),
        }
    }
}

#[cfg(test)]
mod tests {
    use base64ct::{Base64UrlUnpadded, Encoding as _};
    use p256::ecdsa::{Signature, VerifyingKey, signature::Verifier as _};
    use pkcs8::der::asn1::AnyRef;

    use super::*;

    const CXF_P256_KEY: &str = "MIGHAgEAMBMGByqGSM49AgEGCCqGSM49AwEHBG0wawIBAQQgARu_0sCt20EpgVxb4Puq3Ga5VVLpuTY75ngvZlyq3X6hRANCAASmdk1xLsK0oOlhxIPp0d1ZuS0sT9nf6BZtSelhqvLBW0fOL33l_bXgsr_STUHjCLn8l6gcRJwe7OQvbQubZ1dY";

    #[test]
    fn inspects_and_canonicalizes_cxf_p256_key() {
        let input = Base64UrlUnpadded::decode_vec(CXF_P256_KEY).expect("fixture");
        let secret_key = parse_private_key(&input).expect("valid P-256 key");
        let material = encode_material(&secret_key).expect("material");

        assert_eq!(material.profile, PasskeyKeyProfile::EcP256 as i32);
        // The fixture ends with its uncompressed public point.
        let (x, y) = input[input.len() - 64..].split_at(32);
        assert_eq!(material.public_key_x, x);
        assert_eq!(material.public_key_y, y);
        let canonical = parse_private_key(&material.private_key_pkcs8).expect("canonical key");
        assert_eq!(
            encode_material(&canonical).expect("canonical material"),
            material
        );
    }

    #[test]
    fn rejects_garbage_trailing_der_and_oversized_inputs() {
        let mut trailing = Base64UrlUnpadded::decode_vec(CXF_P256_KEY).expect("fixture");
        trailing.push(0);

        for invalid in [&[0, 1, 2, 3, 4, 5][..], &trailing] {
            assert_eq!(
                parse_private_key(invalid).expect_err("invalid key"),
                KeyIssue::Malformed
            );
        }
        assert_eq!(
            parse_private_key(&vec![0; MAX_PRIVATE_KEY_BYTES + 1]).expect_err("invalid key"),
            KeyIssue::ResourceLimit,
        );
    }

    #[test]
    fn rejects_invalid_private_scalar() {
        let mut input = Base64UrlUnpadded::decode_vec(CXF_P256_KEY).expect("fixture");
        let private_key_info = PrivateKeyInfo::from_der(&input).expect("PKCS#8");
        let ec_private_key =
            EcPrivateKey::from_der(private_key_info.private_key).expect("EC private key");
        let private_scalar = ec_private_key.private_key.to_vec();
        let offset = input
            .windows(private_scalar.len())
            .position(|window| window == private_scalar)
            .expect("private scalar");
        input[offset..offset + private_scalar.len()].fill(0);

        assert_eq!(
            parse_private_key(&input).expect_err("invalid key"),
            KeyIssue::Malformed
        );
    }

    #[test]
    fn rejects_an_unsupported_named_curve() {
        let mut input = Base64UrlUnpadded::decode_vec(CXF_P256_KEY).expect("fixture");
        let curve_oid = [0x06, 0x08, 0x2a, 0x86, 0x48, 0xce, 0x3d, 0x03, 0x01, 0x07];
        let offset = input
            .windows(curve_oid.len())
            .position(|window| window == curve_oid)
            .expect("curve OID");
        input[offset + curve_oid.len() - 1] = 0x22;

        assert_eq!(
            parse_private_key(&input).expect_err("invalid key"),
            KeyIssue::Unsupported
        );
    }

    #[test]
    fn rejects_a_mismatched_embedded_public_key() {
        let mut input = Base64UrlUnpadded::decode_vec(CXF_P256_KEY).expect("fixture");
        let other_payload = generate(PasskeyAlgorithm::Es256 as i32).expect("generate");
        let other = PasskeyKeyMaterial::decode(other_payload.as_slice()).expect("material");
        let other_public_key = [
            &[0x04],
            other.public_key_x.as_slice(),
            other.public_key_y.as_slice(),
        ]
        .concat();
        let public_key_offset = input.len() - other_public_key.len();
        input[public_key_offset..].copy_from_slice(&other_public_key);

        assert_eq!(
            parse_private_key(&input).expect_err("invalid key"),
            KeyIssue::Malformed
        );
    }

    #[test]
    fn generated_key_signs_der_encoded_es256() {
        let payload = generate(PasskeyAlgorithm::Es256 as i32).expect("generate");
        let material = PasskeyKeyMaterial::decode(payload.as_slice()).expect("material");
        let message = b"authenticator data and client data hash".to_vec();
        let signed = sign(
            PasskeyAlgorithm::Es256 as i32,
            material.private_key_pkcs8.clone(),
            message.clone(),
        )
        .expect("sign");
        let result = PasskeySignResult::decode(signed.as_slice()).expect("sign result");
        let signature = result.signature.expect("signature");

        let point = [
            &[0x04],
            material.public_key_x.as_slice(),
            material.public_key_y.as_slice(),
        ]
        .concat();
        let verifying_key = VerifyingKey::from_sec1_bytes(&point).expect("public key");
        let signature = Signature::from_der(&signature.signature).expect("DER signature");
        verifying_key
            .verify(&message, &signature)
            .expect("valid signature");
    }

    #[test]
    fn ml_dsa_seed_only_keys_match_openssl_and_sign_raw() {
        use aws_lc_rs::{
            digest,
            signature::{ML_DSA_44, ML_DSA_65, ML_DSA_87, UnparsedPublicKey},
        };
        // SHA-256 of OpenSSL's SPKI for seed 00..1f, independently of AWS-LC.
        for (alg, profile, oid, verifier, public_size, sig_size, hash) in [
            (
                PasskeyAlgorithm::MlDsa44,
                PasskeyKeyProfile::MlDsa44,
                17,
                &ML_DSA_44,
                1312,
                2420,
                "837832708c5236d951581f1fddf2b79991b3424a0486d16da1ddad0fd69701be",
            ),
            (
                PasskeyAlgorithm::MlDsa65,
                PasskeyKeyProfile::MlDsa65,
                18,
                &ML_DSA_65,
                1952,
                3309,
                "b8b62131bfbe84433efb2273d7f5b87f7a22854a2cfd366fc2aead86d837c52d",
            ),
            (
                PasskeyAlgorithm::MlDsa87,
                PasskeyKeyProfile::MlDsa87,
                19,
                &ML_DSA_87,
                2592,
                4627,
                "07e57c4f14dbad1267f621ec3777b4e2e6c4fbc4c22fbb87510ff8e0b3c6a642",
            ),
        ] {
            let mut der = crate::test_support::hex("3034020100300b06096086480165030403");
            der.extend([oid, 4, 34, 0x80, 32]);
            der.extend(0..32);
            let key = encode_material(&parse_private_key(&der).unwrap()).unwrap();
            assert_eq!(key.private_key_pkcs8, der);
            assert_eq!(key.profile, profile as i32);
            assert!(key.public_key_x.is_empty() && key.public_key_y.is_empty());
            assert_eq!(key.public_key_raw.len(), public_size);
            assert_eq!(
                digest::digest(&digest::SHA256, &key.public_key_spki).as_ref(),
                crate::test_support::hex(hash)
            );
            let signed = sign(alg as i32, der.clone(), b"assertion".to_vec()).unwrap();
            let signature = PasskeySignResult::decode(signed.as_slice())
                .unwrap()
                .signature
                .unwrap();
            assert_eq!(signature.signature.len(), sig_size);
            UnparsedPublicKey::new(verifier, &key.public_key_raw)
                .verify(b"assertion", &signature.signature)
                .unwrap();
            let generated = generate(alg as i32).unwrap();
            let random = PasskeyKeyMaterial::decode(generated.as_slice()).unwrap();
            assert_eq!(random.private_key_pkcs8[..22], der[..22]);
            assert_eq!(
                encode_material(&parse_private_key(&random.private_key_pkcs8).unwrap()).unwrap(),
                random
            );
        }
    }

    #[test]
    fn ml_dsa_validates_combined_keys_and_canonicalizes_to_seed_only() {
        use pkcs8::der::Encode as _;

        let seed = [1; 32];
        for algorithm in [&ML_DSA_44_SIGNING, &ML_DSA_65_SIGNING, &ML_DSA_87_SIGNING] {
            let pair = PqdsaKeyPair::from_seed(algorithm, &seed).unwrap();
            let der = pair.to_pkcs8v1().unwrap();
            let info = PrivateKeyInfo::from_der(der.as_ref()).unwrap();
            let raw = pair.private_key().as_raw_bytes().unwrap();
            let expanded = OctetStringRef::new(raw.as_ref()).unwrap();
            let seed = OctetStringRef::new(&seed).unwrap();
            let issue = |inner: &[u8]| {
                let encoded = PrivateKeyInfo::new(info.algorithm, inner).to_der().unwrap();
                parse_private_key(&encoded).unwrap_err()
            };
            assert_eq!(issue(&[0x04]), KeyIssue::Malformed);
            assert_eq!(issue(&[0x30, 0xff]), KeyIssue::Malformed);
            assert_eq!(issue(&seed.to_der().unwrap()), KeyIssue::Malformed);
            assert_eq!(issue(&[seed, seed].to_der().unwrap()), KeyIssue::Malformed);
            assert_eq!(issue(&expanded.to_der().unwrap()), KeyIssue::Unsupported);
            assert_eq!(
                issue(&[expanded, seed].to_der().unwrap()),
                KeyIssue::Malformed
            );
            let other_seed = OctetStringRef::new(&[2; 32]).unwrap();
            assert_eq!(
                issue(&[other_seed, expanded].to_der().unwrap()),
                KeyIssue::Malformed
            );

            let both = [seed, expanded].to_der().unwrap();
            let mut combined = PrivateKeyInfo::new(info.algorithm, &both);
            for public in [None, Some(pair.public_key().as_ref())] {
                combined.public_key = public;
                let inspected = inspect(combined.to_der().unwrap()).unwrap();
                let result = PasskeyKeyInspection::decode(inspected.as_slice()).unwrap();
                assert_eq!(
                    result.key_material.as_ref().unwrap().private_key_pkcs8,
                    der.as_ref()
                );
            }
            let wrong_public = vec![0; pair.public_key().as_ref().len()];
            combined.public_key = Some(&wrong_public);
            assert_eq!(
                parse_private_key(&combined.to_der().unwrap()).unwrap_err(),
                KeyIssue::Malformed
            );
        }
    }

    #[test]
    fn ml_dsa_rejects_wrong_parameters_and_inconsistent_public_keys() {
        use pkcs8::der::Encode as _;
        let encoded = generate(PasskeyAlgorithm::MlDsa44 as i32).unwrap();
        let key = PasskeyKeyMaterial::decode(encoded.as_slice()).unwrap();
        for alg in [
            PasskeyAlgorithm::MlDsa65,
            PasskeyAlgorithm::MlDsa87,
            PasskeyAlgorithm::Es256,
        ] {
            let result = sign_with(alg, &key.private_key_pkcs8, &[1]);
            assert_eq!(result.error, PasskeyKeyError::Unsupported as i32);
        }
        let mut info = PrivateKeyInfo::from_der(&key.private_key_pkcs8).unwrap();
        info.public_key = Some(&key.public_key_raw);
        let inspected = inspect(info.to_der().unwrap()).unwrap();
        let result = PasskeyKeyInspection::decode(inspected.as_slice()).unwrap();
        assert_eq!(result.key_material.as_ref(), Some(&key));
        let other = vec![0; 1312];
        info.public_key = Some(&other);
        assert_eq!(
            parse_private_key(&info.to_der().unwrap()).unwrap_err(),
            KeyIssue::Malformed
        );
        info.public_key = None;
        info.algorithm.parameters = Some(AnyRef::NULL);
        assert_eq!(
            parse_private_key(&info.to_der().unwrap()).unwrap_err(),
            KeyIssue::Malformed
        );
        info.algorithm.parameters = None;
        let mut unsupported = info.clone();
        // SLH-DSA-SHA2-128s.
        unsupported.algorithm.oid = ObjectIdentifier::new_unwrap("2.16.840.1.101.3.4.3.20");
        assert_eq!(
            parse_private_key(&unsupported.to_der().unwrap()).unwrap_err(),
            KeyIssue::Unsupported
        );
        info.private_key = &info.private_key[2..];
        assert_eq!(
            parse_private_key(&info.to_der().unwrap()).unwrap_err(),
            KeyIssue::Malformed
        );
    }

    // RFC 8410 §10.3, the private key without attributes, and §10.1, its public key.
    const RFC8410_KEY: &str = "302e020100300506032b657004220420d4ee72dbf913584ad5b6d8f1f769f8ad3afe7c28cbf1d4fbe097a88f44755842";
    const RFC8410_SPKI: &str =
        "302a300506032b657003210019bf44096984cdfe8541bac167dc3b96c85086aa30b6b6cb0c5c38ad703166e1";

    fn sign_with(algorithm: PasskeyAlgorithm, pkcs8: &[u8], data: &[u8]) -> PasskeySignResult {
        let signed = sign(algorithm as i32, pkcs8.to_vec(), data.to_vec()).expect("sign");
        PasskeySignResult::decode(signed.as_slice()).expect("sign result")
    }

    fn inspected(pkcs8: &[u8]) -> PasskeyKeyMaterial {
        let payload = inspect(pkcs8.to_vec()).expect("inspect");
        let result = PasskeyKeyInspection::decode(payload.as_slice()).expect("inspection");
        result.key_material.clone().expect("usable key")
    }

    fn issue(pkcs8: &[u8]) -> KeyIssue {
        parse_private_key(pkcs8).expect_err("unusable key")
    }

    #[test]
    fn unknown_algorithms_generate_no_key() {
        for algorithm in [PasskeyAlgorithm::Unspecified as i32, 1000] {
            assert_eq!(generate(algorithm), Err(PrimitiveError::InvalidArgument));
        }
    }

    #[test]
    fn generated_eddsa_and_rs256_keys_are_canonical() {
        for algorithm in [PasskeyAlgorithm::Eddsa, PasskeyAlgorithm::Rs256] {
            let payload = generate(algorithm as i32).expect("generate");
            let key = PasskeyKeyMaterial::decode(payload.as_slice()).expect("material");
            assert!(
                inspected(&key.private_key_pkcs8) == key,
                "noncanonical inspection"
            );
            if algorithm == PasskeyAlgorithm::Rs256 {
                assert_eq!(key.public_key_n.len(), 256);
                assert_eq!(key.public_key_e, [1, 0, 1]);
            }
        }
    }

    #[test]
    fn ed25519_signs_the_rfc_8032_vector() {
        // RFC 8032 §7.1, test 2.
        let seed = "4ccd089b28ff96da9db6c346ec114e0f5b8a319f35aba624da8cf6ed4fb8a6fb";
        let key = crate::test_support::hex(&format!("302e020100300506032b657004220420{seed}"));
        let result = sign_with(PasskeyAlgorithm::Eddsa, &key, &[0x72]);
        assert_eq!(
            result.signature,
            Some(PasskeySignature {
                algorithm: PasskeyAlgorithm::Eddsa as i32,
                signature: crate::test_support::hex(
                    "92a009a9f0d4cab8720e820b5f642540a2b27b5416503f8fb3762223ebdb69da\
                     085ac1e43e15996e458f3613d0f11d8c387b2eaeb4302aeeb00d291612bb0c00"
                ),
            })
        );
        for other in [PasskeyAlgorithm::Es256, PasskeyAlgorithm::Rs256] {
            let result = sign_with(other, &key, &[0x72]);
            assert_eq!(result.error, PasskeyKeyError::Unsupported as i32);
            assert!(result.signature.is_none());
        }
    }

    #[test]
    fn ed25519_inspection_checks_the_document_and_drops_the_public_key() {
        use pkcs8::der::Encode as _;

        let der = crate::test_support::hex(RFC8410_KEY);
        let spki = crate::test_support::hex(RFC8410_SPKI);
        let material = inspected(&der);
        assert_eq!(material.profile, PasskeyKeyProfile::Ed25519 as i32);
        assert_eq!(material.private_key_pkcs8, der);
        assert_eq!(material.public_key_spki, spki);
        assert!(material.public_key_x.is_empty() && material.public_key_y.is_empty());
        assert!(material.public_key_n.is_empty() && material.public_key_e.is_empty());
        assert_eq!(material.public_key_raw, spki[12..]);

        let info = PrivateKeyInfo::from_der(&der).expect("PKCS#8");
        let mut with_public = info.clone();
        with_public.public_key = Some(&spki[12..]);
        let encoded = with_public.to_der().expect("PKCS#8");
        assert_ne!(encoded, der);
        assert!(inspected(&encoded) == material, "noncanonical inspection");

        with_public.public_key = Some(&[1; 32]);
        assert_eq!(
            issue(&with_public.to_der().expect("PKCS#8")),
            KeyIssue::Malformed
        );
        let mut with_parameters = info.clone();
        with_parameters.algorithm.parameters = Some(AnyRef::NULL);
        assert_eq!(
            issue(&with_parameters.to_der().expect("PKCS#8")),
            KeyIssue::Malformed
        );
        for seed in [&[1_u8; 31][..], &[1; 33], &[]] {
            let inner = OctetStringRef::new(seed)
                .and_then(|seed| seed.to_der())
                .expect("seed");
            let encoded = PrivateKeyInfo::new(info.algorithm, &inner).to_der();
            assert_eq!(issue(&encoded.expect("PKCS#8")), KeyIssue::Malformed);
        }
        // The seed without its own octet string.
        let bare = PrivateKeyInfo::new(info.algorithm, &[1; 32]).to_der();
        assert_eq!(issue(&bare.expect("PKCS#8")), KeyIssue::Malformed);

        // Ed448 and X25519 are not passkey algorithms.
        for oid in ["1.3.101.113", "1.3.101.110"] {
            let mut other = info.clone();
            other.algorithm.oid = ObjectIdentifier::new_unwrap(oid);
            assert_eq!(
                issue(&other.to_der().expect("PKCS#8")),
                KeyIssue::Unsupported
            );
        }
    }

    fn rsa_pkcs8(size: KeySize) -> Vec<u8> {
        let key = RsaKeyPair::generate(size).expect("RSA key");
        let pkcs8: Pkcs8V1Der<'_> = key.as_der().expect("PKCS#8");
        pkcs8.as_ref().to_vec()
    }

    #[test]
    fn rs256_signs_with_2048_and_3072_bit_keys() {
        use aws_lc_rs::signature::{RSA_PKCS1_2048_8192_SHA256, UnparsedPublicKey};
        use pkcs8::{SubjectPublicKeyInfoRef, der::Encode as _};

        for size in [KeySize::Rsa2048, KeySize::Rsa3072] {
            let der = rsa_pkcs8(size);
            let material = inspected(&der);
            assert_eq!(material.profile, PasskeyKeyProfile::Rsa as i32);
            assert_eq!(material.private_key_pkcs8, der);
            assert!(material.public_key_x.is_empty() && material.public_key_y.is_empty());
            assert!(material.public_key_raw.is_empty());
            let spki = SubjectPublicKeyInfoRef::from_der(&material.public_key_spki).expect("SPKI");
            assert_eq!(spki.algorithm.oid, OID_RSA_ENCRYPTION);
            assert_eq!(spki.algorithm.parameters, Some(AnyRef::NULL));

            let result = sign_with(PasskeyAlgorithm::Rs256, &der, b"assertion");
            let signature = result.signature.clone().expect("signature");
            assert_eq!(signature.algorithm, PasskeyAlgorithm::Rs256 as i32);
            assert_eq!(signature.signature.len(), size.len());
            let public_key = spki.subject_public_key.raw_bytes();
            let components = RsaPublicKey::from_der(public_key).expect("PKCS#1");
            assert_eq!(material.public_key_n, components.modulus.as_bytes());
            assert_eq!(material.public_key_n.len(), size.len());
            assert_eq!(material.public_key_e, components.public_exponent.as_bytes());
            UnparsedPublicKey::new(&RSA_PKCS1_2048_8192_SHA256, public_key)
                .verify(b"assertion", &signature.signature)
                .expect("valid signature");
            for other in [PasskeyAlgorithm::Es256, PasskeyAlgorithm::Eddsa] {
                let result = sign_with(other, &der, b"assertion");
                assert_eq!(result.error, PasskeyKeyError::Unsupported as i32);
            }

            // The parameters may be missing and the public key may be embedded.
            let mut info = PrivateKeyInfo::from_der(&der).expect("PKCS#8");
            info.algorithm.parameters = None;
            info.public_key = Some(public_key);
            let encoded = info.to_der().expect("PKCS#8");
            assert!(inspected(&encoded) == material, "noncanonical inspection");
        }
    }

    #[test]
    fn rs256_rejects_other_sizes_and_inconsistent_keys() {
        use pkcs1::UintRef;
        use pkcs8::der::Encode as _;

        let der = rsa_pkcs8(KeySize::Rsa2048);
        let info = PrivateKeyInfo::from_der(&der).expect("PKCS#8");
        let issue_of = |pkcs1: &[u8]| {
            let pkcs8 = PrivateKeyInfo::new(info.algorithm, pkcs1).to_der();
            issue(&pkcs8.expect("PKCS#8"))
        };
        let key = RsaPrivateKey::from_der(info.private_key).expect("PKCS#1");
        for bytes in [128, 512] {
            let modulus = vec![0xff; bytes];
            let resized = RsaPrivateKey {
                modulus: UintRef::new(&modulus).expect("modulus"),
                ..key.clone()
            };
            let pkcs1 = resized.to_der().expect("PKCS#1");
            assert_eq!(issue_of(&pkcs1), KeyIssue::Unsupported);
        }
        let zero = UintRef::new(&[0]).expect("zero");
        for (broken, why) in [
            (
                RsaPrivateKey {
                    exponent1: key.exponent2,
                    exponent2: key.exponent1,
                    ..key.clone()
                },
                "swapped CRT exponents",
            ),
            (
                RsaPrivateKey {
                    private_exponent: key.exponent1,
                    ..key.clone()
                },
                "another private exponent",
            ),
            (
                RsaPrivateKey {
                    coefficient: zero,
                    ..key.clone()
                },
                "no CRT coefficient",
            ),
            (
                RsaPrivateKey {
                    public_exponent: zero,
                    prime1: zero,
                    prime2: zero,
                    exponent1: zero,
                    exponent2: zero,
                    coefficient: zero,
                    ..key.clone()
                },
                "only the modulus and the private exponent",
            ),
            (
                RsaPrivateKey {
                    public_exponent: UintRef::new(&[1, 0, 0]).expect("even"),
                    ..key.clone()
                },
                "even public exponent",
            ),
        ] {
            let pkcs1 = broken.to_der().expect("PKCS#1");
            assert_eq!(issue_of(&pkcs1), KeyIssue::Malformed, "{why}");
        }
        let trailing = [info.private_key, &[0]].concat();
        assert_eq!(issue_of(&trailing), KeyIssue::Malformed);

        let other = RsaPublicKey {
            modulus: key.modulus,
            public_exponent: UintRef::new(&[3]).expect("exponent"),
        };
        let other = other.to_der().expect("PKCS#1");
        let mut mismatched = info.clone();
        mismatched.public_key = Some(&other);
        assert_eq!(
            issue(&mismatched.to_der().expect("PKCS#8")),
            KeyIssue::Malformed
        );
        let mut parameters = info.clone();
        parameters.algorithm.parameters = Some(AnyRef::from(&OID_ED25519));
        assert_eq!(
            issue(&parameters.to_der().expect("PKCS#8")),
            KeyIssue::Malformed
        );
    }

    #[test]
    fn es384_and_es512_round_trip_and_verify_with_their_hashes() {
        use aws_lc_rs::signature::{
            ECDSA_P384_SHA384_ASN1, ECDSA_P521_SHA512_ASN1, UnparsedPublicKey,
        };

        for (algorithm, profile, coordinate_len, verification) in [
            (
                PasskeyAlgorithm::Es384,
                PasskeyKeyProfile::EcP384,
                48,
                &ECDSA_P384_SHA384_ASN1,
            ),
            (
                PasskeyAlgorithm::Es512,
                PasskeyKeyProfile::EcP521,
                66,
                &ECDSA_P521_SHA512_ASN1,
            ),
        ] {
            let payload = generate(algorithm as i32).expect("generate");
            let key = PasskeyKeyMaterial::decode(payload.as_slice()).expect("material");
            assert_eq!(key.profile, profile as i32);
            assert_eq!(key.public_key_x.len(), coordinate_len);
            assert_eq!(key.public_key_y.len(), coordinate_len);
            assert!(
                inspected(&key.private_key_pkcs8) == key,
                "noncanonical inspection"
            );

            let message = b"authenticator data and client data hash";
            let result = sign_with(algorithm, &key.private_key_pkcs8, message);
            let signature = result.signature.clone().expect("signature");
            assert_eq!(signature.algorithm, algorithm as i32);
            let point = [&[0x04], key.public_key_x.as_slice(), &key.public_key_y].concat();
            UnparsedPublicKey::new(verification, &point)
                .verify(message, &signature.signature)
                .expect("valid signature");
        }
    }

    #[test]
    fn es384_inspection_canonicalizes_points_and_checks_both_public_keys() {
        use pkcs8::der::Encode as _;

        let payload = generate(PasskeyAlgorithm::Es384 as i32).expect("generate");
        let key = PasskeyKeyMaterial::decode(payload.as_slice()).expect("material");
        let info = PrivateKeyInfo::from_der(&key.private_key_pkcs8).expect("PKCS#8");
        let ec = EcPrivateKey::from_der(info.private_key).expect("SEC1");
        let point =
            p384::PublicKey::from_sec1_bytes(ec.public_key.expect("point")).expect("public");
        let compressed = point.to_encoded_point(true);
        let encode = |inner: Option<&[u8]>, outer: Option<&[u8]>| {
            let sec1 = EcPrivateKey {
                public_key: inner,
                ..ec
            }
            .to_der()
            .expect("SEC1");
            let mut pkcs8 = PrivateKeyInfo::new(info.algorithm, &sec1);
            pkcs8.public_key = outer;
            pkcs8.to_der().expect("PKCS#8")
        };
        for (inner, outer) in [
            (None, None),
            (Some(compressed.as_bytes()), None),
            (ec.public_key, Some(compressed.as_bytes())),
        ] {
            let result = inspect(encode(inner, outer)).expect("inspect");
            let inspected = PasskeyKeyInspection::decode(result.as_slice()).expect("inspection");
            assert!(
                inspected.key_material.as_ref() == Some(&key),
                "noncanonical inspection"
            );
        }

        // Flipping the Y parity gives a different, still valid compressed point.
        let mut other = compressed.as_bytes().to_vec();
        other[0] ^= 1;
        for (inner, outer) in [
            (Some(other.as_slice()), None),
            (ec.public_key, Some(other.as_slice())),
        ] {
            assert_eq!(
                parse_private_key(&encode(inner, outer)).expect_err("public key mismatch"),
                KeyIssue::Malformed
            );
        }
    }

    #[test]
    fn es512_reads_the_rfc_6979_key() {
        use pkcs8::{AlgorithmIdentifierRef, der::Encode as _};

        // RFC 6979 appendix A.2.7.
        let scalar = crate::test_support::hex(
            "00fad06daa62ba3b25d2fb40133da757205de67f5bb0018fee8c86e1b68c7e75caa8\
             96eb32f1f47c70855836a6d16fcc1466f6d8fbec67db89ec0c08b0e996b83538",
        );
        let x = crate::test_support::hex(
            "01894550d0785932e00eaa23b694f213f8c3121f86dc97a04e5a7167db4e5bcd3711\
             23d46e45db6b5d5370a7f20fb633155d38ffa16d2bd761dcac474b9a2f5023a4",
        );
        let y = crate::test_support::hex(
            "00493101c962cd4d2fddf782285e64584139c2f91b47f87ff82354d6630f746a28a0\
             db25741b5b34a828008b22acc23f924faafbd4d33f81ea66956dfeaa2bfdfcf5",
        );
        let encode = |scalar: &[u8]| {
            let sec1 = EcPrivateKey {
                private_key: scalar,
                parameters: None,
                public_key: None,
            }
            .to_der()
            .expect("SEC1");
            let algorithm = AlgorithmIdentifierRef {
                oid: EC_PUBLIC_KEY_OID,
                parameters: Some(AnyRef::from(&NistP521::OID)),
            };
            PrivateKeyInfo::new(algorithm, &sec1)
                .to_der()
                .expect("PKCS#8")
        };

        let key = inspected(&encode(&scalar));
        assert_eq!(key.profile, PasskeyKeyProfile::EcP521 as i32);
        assert_eq!(key.public_key_x, x);
        assert_eq!(key.public_key_y, y);
        // RFC 5915 pads the scalar to the width of the order.
        assert_eq!(issue(&encode(&scalar[1..])), KeyIssue::Malformed);
    }

    #[test]
    fn the_first_scalar_byte_is_masked_to_the_width_of_the_order() {
        assert_eq!(first_byte_mask::<NistP256>(), 0xff);
        assert_eq!(first_byte_mask::<NistP384>(), 0xff);
        assert_eq!(first_byte_mask::<NistP521>(), 0x01);
    }

    #[test]
    fn refuses_to_sign_with_a_different_curve_than_the_requested_algorithm() {
        for (generate_alg, sign_alg) in [
            (PasskeyAlgorithm::Es256, PasskeyAlgorithm::Es384),
            (PasskeyAlgorithm::Es384, PasskeyAlgorithm::Es256),
            (PasskeyAlgorithm::Es384, PasskeyAlgorithm::Es512),
            (PasskeyAlgorithm::Es512, PasskeyAlgorithm::Es384),
        ] {
            let payload = generate(generate_alg as i32).expect("generate");
            let key = PasskeyKeyMaterial::decode(payload.as_slice()).expect("material");
            let signed =
                sign(sign_alg as i32, key.private_key_pkcs8.clone(), vec![1]).expect("sign");
            let result = PasskeySignResult::decode(signed.as_slice()).expect("result");
            assert_eq!(result.error, PasskeyKeyError::Unsupported as i32);
            assert!(result.signature.is_none());
        }
    }

    /// The dispatcher moves the request's secrets into `inspect` and `sign`, so
    /// those locals are their last owner and must be under a zeroizing guard
    /// before any statement can leave the function. Nothing observable at
    /// runtime distinguishes a guarded early return from an unguarded one: the
    /// vectors are already freed once either function comes back, and reading a
    /// freed block needs the unsafe code this crate forbids. Pin the ordering
    /// to the source text instead.
    #[test]
    fn moved_secrets_are_guarded_before_any_early_return() {
        let source = include_str!("passkeys.rs");
        let cases: [(&str, &[&str]); 2] = [
            (
                "pub(crate) fn inspect(",
                &["let private_key_pkcs8 = Zeroizing::new(private_key_pkcs8);"],
            ),
            (
                "pub(crate) fn sign(",
                &[
                    "let private_key_pkcs8 = Zeroizing::new(private_key_pkcs8);",
                    "let data = Zeroizing::new(data);",
                ],
            ),
        ];

        for (signature, guards) in cases {
            let body = function_code(source, signature);
            let early_exit = first_early_exit(&body);
            for guard in guards {
                let guarded = body
                    .find(guard)
                    .unwrap_or_else(|| panic!("`{signature}` must keep `{guard}`"));
                assert!(
                    guarded < early_exit,
                    "`{signature}` must run `{guard}` before its first early return",
                );
            }
        }
    }

    /// Returns the source of the function opening with `signature`, stripped of
    /// comment lines so prose cannot be mistaken for control flow.
    fn function_code(source: &str, signature: &str) -> String {
        let start = source.find(signature).expect("function signature");
        let body = source[start..]
            .split("\n}\n")
            .next()
            .expect("function body up to its closing brace");
        body.lines()
            .filter(|line| !line.trim_start().starts_with("//"))
            .collect::<Vec<_>>()
            .join("\n")
    }

    /// Byte offset of the earliest statement that can leave the function: a `?`
    /// operator or an explicit `return`.
    fn first_early_exit(body: &str) -> usize {
        body.match_indices('?')
            .chain(body.match_indices("return"))
            .map(|(offset, _)| offset)
            .min()
            .expect("early-exit statement")
    }
}
