//! WebAuthn passkey key generation, PKCS#8 validation, and ECDSA signing.

use aws_lc_rs::rand::{SecureRandom, SystemRandom};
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
    der::{Decode as _, asn1::ObjectIdentifier as DerObjectIdentifier},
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

pub(crate) const MAX_PRIVATE_KEY_BYTES: usize = 4 * 1024;
pub(crate) const MAX_SIGN_DATA_BYTES: usize = 64 * 1024;

const EC_PUBLIC_KEY_OID: ObjectIdentifier = ObjectIdentifier::new_unwrap("1.2.840.10045.2.1");

#[derive(Debug)]
enum PasskeySecret {
    P256(SecretKey<NistP256>),
    P384(SecretKey<NistP384>),
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
enum KeyIssue {
    Malformed,
    Unsupported,
    ResourceLimit,
}

pub(crate) fn generate(algorithm: i32) -> Result<Vec<u8>, PrimitiveError> {
    let key = match PasskeyAlgorithm::try_from(algorithm) {
        Ok(PasskeyAlgorithm::Es256) => PasskeySecret::P256(random_secret_key()?),
        Ok(PasskeyAlgorithm::Es384) => PasskeySecret::P384(random_secret_key()?),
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
            error: issue.to_proto() as i32,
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
        Ok(alg @ (PasskeyAlgorithm::Es256 | PasskeyAlgorithm::Es384)) => alg,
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
        (_, Err(issue)) => Err(issue),
        _ => Err(KeyIssue::Unsupported),
    };
    let result = match signature {
        Ok(signature_der) => PasskeySignResult {
            signature: Some(PasskeySignature {
                algorithm: algorithm as i32,
                signature_der,
            }),
            error: PasskeyKeyError::Unspecified as i32,
        },
        Err(issue) => PasskeySignResult {
            signature: None,
            error: issue.to_proto() as i32,
        },
    };
    Ok(result.encode_to_vec())
}

fn parse_private_key(input: &[u8]) -> Result<PasskeySecret, KeyIssue> {
    if input.len() > MAX_PRIVATE_KEY_BYTES {
        return Err(KeyIssue::ResourceLimit);
    }

    let private_key_info = PrivateKeyInfo::from_der(input).map_err(|_| KeyIssue::Malformed)?;
    if private_key_info.algorithm.oid != EC_PUBLIC_KEY_OID {
        return Err(KeyIssue::Unsupported);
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
    }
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
        public_key_x: public_key_x.to_vec(),
        public_key_y: public_key_y.to_vec(),
        public_key_spki: public_key_spki.as_bytes().to_vec(),
    })
}

impl KeyIssue {
    fn to_proto(self) -> PasskeyKeyError {
        match self {
            Self::Malformed => PasskeyKeyError::Malformed,
            Self::Unsupported => PasskeyKeyError::Unsupported,
            Self::ResourceLimit => PasskeyKeyError::ResourceLimit,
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
        assert_eq!(material.public_key_x.len(), 32);
        assert_eq!(material.public_key_y.len(), 32);
        assert!(parse_private_key(&material.private_key_pkcs8).is_ok());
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
        let signature = Signature::from_der(&signature.signature_der).expect("DER signature");
        verifying_key
            .verify(&message, &signature)
            .expect("valid signature");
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
        let signature = p384::ecdsa::Signature::from_der(&signature.signature_der).expect("DER");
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
