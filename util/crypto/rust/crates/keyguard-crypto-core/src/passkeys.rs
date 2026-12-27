//! WebAuthn passkey key generation, PKCS#8 validation, and signing.

use aws_lc_rs::{
    constant_time,
    encoding::{AsDer, AsRawBytes as _},
    rand::{SecureRandom, SystemRandom},
    signature::{
        KeyPair, ML_DSA_44_SIGNING, ML_DSA_65_SIGNING, PqdsaKeyPair, PqdsaSigningAlgorithm,
    },
};
use p256::{
    NistP256,
    ecdsa::signature::Signer as _,
    elliptic_curve::{
        AffinePoint, CurveArithmetic, FieldBytesSize, PublicKey, SecretKey,
        generic_array::typenum::Unsigned as _,
        sec1::{FromEncodedPoint, ModulusSize, ToEncodedPoint},
    },
    pkcs8::{AssociatedOid, EncodePrivateKey as _, EncodePublicKey as _},
};
use p384::NistP384;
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
// FIPS 204 table 2 expanded private key sizes; AWS-LC exposes no accessor.
const ML_DSA_44_EXPANDED_KEY_LEN: usize = 2560;
const ML_DSA_65_EXPANDED_KEY_LEN: usize = 4032;

#[derive(Debug)]
enum PasskeySecret {
    P256(SecretKey<NistP256>),
    P384(SecretKey<NistP384>),
    MlDsa44(PqdsaKeyPair),
    MlDsa65(PqdsaKeyPair),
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
        Ok(PasskeyAlgorithm::MlDsa44) => PasskeySecret::MlDsa44(
            PqdsaKeyPair::generate(&ML_DSA_44_SIGNING)
                .map_err(|_| PrimitiveError::CryptoFailure)?,
        ),
        Ok(PasskeyAlgorithm::MlDsa65) => PasskeySecret::MlDsa65(
            PqdsaKeyPair::generate(&ML_DSA_65_SIGNING)
                .map_err(|_| PrimitiveError::CryptoFailure)?,
        ),
        _ => return Err(PrimitiveError::InvalidArgument),
    };
    Ok(encode_material(&key)?.encode_to_vec())
}

/// A uniformly random P-256 private key; out-of-range scalars are redrawn.
pub(crate) fn random_p256_secret_key() -> Result<p256::SecretKey, PrimitiveError> {
    random_secret_key()
}

/// A uniformly random private key; out-of-range scalars are redrawn.
fn random_secret_key<C: CurveArithmetic>() -> Result<SecretKey<C>, PrimitiveError> {
    let rng = SystemRandom::new();
    let mut scalar = Zeroizing::new([0_u8; 48]);
    let scalar = &mut scalar[..FieldBytesSize::<C>::USIZE];
    loop {
        rng.fill(scalar)
            .map_err(|_| PrimitiveError::CryptoFailure)?;
        if let Ok(secret_key) = SecretKey::from_slice(scalar) {
            return Ok(secret_key);
        }
    }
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
        (PasskeyAlgorithm::MlDsa44, Ok(PasskeySecret::MlDsa44(key)))
        | (PasskeyAlgorithm::MlDsa65, Ok(PasskeySecret::MlDsa65(key))) => {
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

    let private_key_info = PrivateKeyInfo::from_der(input).map_err(|_| KeyIssue::Malformed)?;
    match private_key_info.algorithm.oid {
        ML_DSA_44_OID => {
            return parse_ml_dsa(
                &private_key_info,
                &ML_DSA_44_SIGNING,
                ML_DSA_44_EXPANDED_KEY_LEN,
            )
            .map(PasskeySecret::MlDsa44);
        }
        ML_DSA_65_OID => {
            return parse_ml_dsa(
                &private_key_info,
                &ML_DSA_65_SIGNING,
                ML_DSA_65_EXPANDED_KEY_LEN,
            )
            .map(PasskeySecret::MlDsa65);
        }
        EC_PUBLIC_KEY_OID => (),
        _ => return Err(KeyIssue::Unsupported),
    }

    let parameters = private_key_info
        .algorithm
        .parameters
        .ok_or(KeyIssue::Unsupported)?;
    let curve_oid = parameters
        .decode_as::<DerObjectIdentifier>()
        .map_err(|_| KeyIssue::Unsupported)?;
    if curve_oid != NistP256::OID && curve_oid != NistP384::OID {
        return Err(KeyIssue::Unsupported);
    }
    let ec_private_key =
        EcPrivateKey::from_der(private_key_info.private_key).map_err(|_| KeyIssue::Malformed)?;
    if let Some(parameters) = ec_private_key.parameters {
        match parameters {
            EcParameters::NamedCurve(oid) if oid == curve_oid => (),
            _ => return Err(KeyIssue::Unsupported),
        };
    }

    let embedded = [ec_private_key.public_key, private_key_info.public_key];
    if curve_oid == NistP384::OID {
        parse_secret_key(ec_private_key.private_key, embedded).map(PasskeySecret::P384)
    } else {
        parse_secret_key(ec_private_key.private_key, embedded).map(PasskeySecret::P256)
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

/// Parses a fixed-width private scalar and checks that every embedded SEC1
/// public key, compressed or not, matches it.
fn parse_secret_key<C>(
    scalar: &[u8],
    embedded: [Option<&[u8]>; 2],
) -> Result<SecretKey<C>, KeyIssue>
where
    C: CurveArithmetic,
    FieldBytesSize<C>: ModulusSize,
    AffinePoint<C>: FromEncodedPoint<C> + ToEncodedPoint<C>,
{
    if scalar.len() != FieldBytesSize::<C>::USIZE {
        return Err(KeyIssue::Malformed);
    }
    let secret_key = SecretKey::<C>::from_slice(scalar).map_err(|_| KeyIssue::Malformed)?;
    for encoded in embedded.into_iter().flatten() {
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
        PasskeySecret::P256(key) => encode_key_material(key, PasskeyKeyProfile::EcP256),
        PasskeySecret::P384(key) => encode_key_material(key, PasskeyKeyProfile::EcP384),
        PasskeySecret::MlDsa44(key) => encode_ml_dsa(key, PasskeyKeyProfile::MlDsa44),
        PasskeySecret::MlDsa65(key) => encode_ml_dsa(key, PasskeyKeyProfile::MlDsa65),
    }
}

fn encode_ml_dsa(
    key: &PqdsaKeyPair,
    profile: PasskeyKeyProfile,
) -> Result<PasskeyKeyMaterial, PrimitiveError> {
    let pkcs8 = key
        .to_pkcs8v1()
        .map_err(|_| PrimitiveError::CryptoFailure)?;
    let spki = key
        .public_key()
        .as_der()
        .map_err(|_| PrimitiveError::CryptoFailure)?;
    Ok(PasskeyKeyMaterial {
        profile: profile as i32,
        private_key_pkcs8: pkcs8.as_ref().to_vec(),
        public_key_raw: key.public_key().as_ref().to_vec(),
        public_key_spki: spki.as_ref().to_vec(),
        public_key_x: Vec::new(),
        public_key_y: Vec::new(),
    })
}

fn encode_key_material<C>(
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
    let public_key = secret_key.public_key().to_encoded_point(false);
    let public_key_spki = secret_key
        .public_key()
        .to_public_key_der()
        .map_err(|_| PrimitiveError::CryptoFailure)?;
    let public_key_x = public_key.x().ok_or(PrimitiveError::CryptoFailure)?;
    let public_key_y = public_key.y().ok_or(PrimitiveError::CryptoFailure)?;

    Ok(PasskeyKeyMaterial {
        profile: profile as i32,
        private_key_pkcs8: private_key.as_bytes().to_vec(),
        public_key_raw: Vec::new(),
        public_key_x: public_key_x.to_vec(),
        public_key_y: public_key_y.to_vec(),
        public_key_spki: public_key_spki.as_bytes().to_vec(),
    })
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

    use super::*;

    const P384_SCALAR_BYTES: usize = 48;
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
    fn rejects_arbitrary_bytes_as_malformed() {
        assert_eq!(
            parse_private_key(&[0, 1, 2, 3, 4, 5]).expect_err("invalid key"),
            KeyIssue::Malformed,
        );
    }

    #[test]
    fn rejects_trailing_der_and_oversized_inputs() {
        let mut trailing = Base64UrlUnpadded::decode_vec(CXF_P256_KEY).expect("fixture");
        trailing.push(0);

        assert_eq!(
            parse_private_key(&trailing).expect_err("invalid key"),
            KeyIssue::Malformed
        );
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
            signature::{ML_DSA_44, ML_DSA_65, UnparsedPublicKey},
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
    fn backend_failures_are_not_reported_as_credential_errors() {
        assert!(matches!(
            KeyIssue::CryptoFailure.to_proto(),
            Err(PrimitiveError::CryptoFailure)
        ));
    }

    #[test]
    fn ml_dsa_validates_combined_keys_and_canonicalizes_to_seed_only() {
        use pkcs8::der::Encode as _;

        let seed = [1; 32];
        for algorithm in [&ML_DSA_44_SIGNING, &ML_DSA_65_SIGNING] {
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
        for alg in [PasskeyAlgorithm::MlDsa65, PasskeyAlgorithm::Es256] {
            let result = sign(alg as i32, key.private_key_pkcs8.clone(), vec![1]).unwrap();
            assert_eq!(
                PasskeySignResult::decode(result.as_slice()).unwrap().error,
                PasskeyKeyError::Unsupported as i32
            );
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
        info.algorithm.parameters = Some(pkcs8::der::asn1::AnyRef::NULL);
        assert_eq!(
            parse_private_key(&info.to_der().unwrap()).unwrap_err(),
            KeyIssue::Malformed
        );
        info.algorithm.parameters = None;
        let mut unsupported = info.clone();
        unsupported.algorithm.oid = ObjectIdentifier::new_unwrap("2.16.840.1.101.3.4.3.19");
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

    #[test]
    fn es384_round_trips_and_verifies_with_sha384() {
        let payload = generate(PasskeyAlgorithm::Es384 as i32).expect("generate");
        let key = PasskeyKeyMaterial::decode(payload.as_slice()).expect("material");
        assert_eq!(key.profile, PasskeyKeyProfile::EcP384 as i32);
        assert_eq!(key.public_key_x.len(), 48);
        assert_eq!(key.public_key_y.len(), 48);
        let inspected = inspect(key.private_key_pkcs8.clone()).expect("inspect");
        let result = PasskeyKeyInspection::decode(inspected.as_slice()).expect("inspection");
        assert_eq!(result.key_material.as_ref(), Some(&key));

        let message = b"authenticator data and client data hash";
        let signed = sign(
            PasskeyAlgorithm::Es384 as i32,
            key.private_key_pkcs8.clone(),
            message.to_vec(),
        )
        .expect("sign");
        let result = PasskeySignResult::decode(signed.as_slice()).expect("result");
        let signature = result.signature.expect("signature");
        assert_eq!(signature.algorithm, PasskeyAlgorithm::Es384 as i32);
        let point = [
            &[0x04],
            key.public_key_x.as_slice(),
            key.public_key_y.as_slice(),
        ]
        .concat();
        let verifier = p384::ecdsa::VerifyingKey::from_sec1_bytes(&point).expect("public key");
        let signature = p384::ecdsa::Signature::from_der(&signature.signature).expect("DER");
        verifier
            .verify(message, &signature)
            .expect("valid signature");
    }

    #[test]
    fn es384_inspection_canonicalizes_points_and_checks_the_outer_public_key() {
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
        let invalid = encode(ec.public_key, Some(&other));
        assert_eq!(
            parse_private_key(&invalid).expect_err("outer mismatch"),
            KeyIssue::Malformed
        );
    }

    #[test]
    fn es384_rejects_a_mismatched_embedded_point_and_a_zero_scalar() {
        let payload = generate(PasskeyAlgorithm::Es384 as i32).expect("generate");
        let key = PasskeyKeyMaterial::decode(payload.as_slice()).expect("material");
        let mut input = key.private_key_pkcs8.clone();
        let info = PrivateKeyInfo::from_der(&input).expect("PKCS#8");
        let ec = EcPrivateKey::from_der(info.private_key).expect("EC private key");
        let offset = input
            .windows(P384_SCALAR_BYTES)
            .position(|w| w == ec.private_key)
            .expect("scalar");
        input[offset..offset + P384_SCALAR_BYTES].fill(0);
        input[offset + P384_SCALAR_BYTES - 1] = 1;
        assert_eq!(
            parse_private_key(&input).expect_err("mismatch"),
            KeyIssue::Malformed
        );
        input[offset + P384_SCALAR_BYTES - 1] = 0;
        assert_eq!(
            parse_private_key(&input).expect_err("zero"),
            KeyIssue::Malformed
        );
    }

    #[test]
    fn refuses_to_sign_with_a_different_curve_than_the_requested_algorithm() {
        for (generate_alg, sign_alg) in [
            (PasskeyAlgorithm::Es256, PasskeyAlgorithm::Es384),
            (PasskeyAlgorithm::Es384, PasskeyAlgorithm::Es256),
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
