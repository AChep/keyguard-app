//! ML-DSA-87 (FIPS 204) through AWS-LC: the public key of a seed, a signature
//! by the key pair of a seed, and verification.
//!
//! A person of a native account signs every statement with Ed25519 and with an
//! ML-DSA-87 key made from their signing seed (format, choice F33):
//! `KeyGen_internal(xi)` of a 32-byte `xi`. The private key never leaves this
//! module: each signature makes the key pair again from `xi`. Signing is pure
//! ML-DSA with an empty context, hedged as FIPS 204 recommends. AWS-LC keeps
//! the expanded key and the seed in `OPENSSL_malloc` allocations, which
//! `OPENSSL_free` cleanses when the key pair is dropped.

use aws_lc_rs::signature::{
    KeyPair, ML_DSA_87, ML_DSA_87_SIGNING, PqdsaKeyPair, UnparsedPublicKey,
};
use prost::Message;
use zeroize::Zeroizing;

use crate::{
    primitives::{self, PrimitiveError},
    protocol::{MlDsaPublicKeyFromSeedResult, MlDsaSignResult, MlDsaVerifyResult},
};

/// Length of a key generation seed, `xi`.
pub(crate) const SEED_BYTES: usize = 32;
/// Length of an ML-DSA-87 public key.
pub(crate) const PUBLIC_KEY_BYTES: usize = 2592;
/// Length of an ML-DSA-87 signature.
pub(crate) const SIGNATURE_BYTES: usize = 4627;

fn key_pair(seed: &[u8; SEED_BYTES]) -> Result<PqdsaKeyPair, PrimitiveError> {
    PqdsaKeyPair::from_seed(&ML_DSA_87_SIGNING, seed).map_err(|_| PrimitiveError::CryptoFailure)
}

/// The ML-DSA-87 public key of a 32-byte seed.
pub(crate) fn public_key_from_seed(seed: &[u8; SEED_BYTES]) -> Result<Vec<u8>, PrimitiveError> {
    let pair = key_pair(seed)?;
    let public_key = pair.public_key().as_ref();
    if public_key.len() != PUBLIC_KEY_BYTES {
        return Err(PrimitiveError::CryptoFailure);
    }
    Ok(public_key.to_vec())
}

/// Returns an encoded [`MlDsaPublicKeyFromSeedResult`].
pub(crate) fn public_key_from_seed_op(seed: Vec<u8>) -> Result<Vec<u8>, PrimitiveError> {
    // The dispatcher moves the secret out of the protobuf request, so the
    // local must own it under a zeroizing guard before any early return.
    let seed = Zeroizing::new(seed);
    Ok(MlDsaPublicKeyFromSeedResult {
        public_key: public_key_from_seed(primitives::fixed(&seed)?)?,
    }
    .encode_to_vec())
}

/// The ML-DSA-87 signature of `message` by the key pair of a 32-byte seed.
pub(crate) fn sign(seed: &[u8; SEED_BYTES], message: &[u8]) -> Result<Vec<u8>, PrimitiveError> {
    let pair = key_pair(seed)?;
    let mut signature = vec![0; SIGNATURE_BYTES];
    let length = pair
        .sign(message, &mut signature)
        .map_err(|_| PrimitiveError::CryptoFailure)?;
    if length != SIGNATURE_BYTES {
        return Err(PrimitiveError::CryptoFailure);
    }
    Ok(signature)
}

/// Returns an encoded [`MlDsaSignResult`].
pub(crate) fn sign_op(seed: Vec<u8>, message: &[u8]) -> Result<Vec<u8>, PrimitiveError> {
    // The dispatcher moves the secret out of the protobuf request, so the
    // local must own it under a zeroizing guard before any early return.
    let seed = Zeroizing::new(seed);
    Ok(MlDsaSignResult {
        signature: sign(primitives::fixed(&seed)?, message)?,
    }
    .encode_to_vec())
}

/// `true` if `signature` is a valid ML-DSA-87 signature of `message` under
/// `public_key`; a key or a signature of another size is not.
pub(crate) fn is_valid(public_key: &[u8], message: &[u8], signature: &[u8]) -> bool {
    public_key.len() == PUBLIC_KEY_BYTES
        && signature.len() == SIGNATURE_BYTES
        && UnparsedPublicKey::new(&ML_DSA_87, public_key)
            .verify(message, signature)
            .is_ok()
}

/// Returns an encoded [`MlDsaVerifyResult`].
pub(crate) fn verify_op(public_key: &[u8], message: &[u8], signature: &[u8]) -> Vec<u8> {
    MlDsaVerifyResult {
        valid: is_valid(public_key, message, signature),
    }
    .encode_to_vec()
}

/// Wasm signs only extension proofs and verifies only desktop proofs.
pub(crate) fn browser_proof(extension: bool, digest: &[u8]) -> Result<Vec<u8>, PrimitiveError> {
    let digest = primitives::fixed::<32>(digest)?;
    Ok([
        b"keyguard-browser-proof/v1\n".as_slice(),
        &[u8::from(extension)],
        digest,
    ]
    .concat())
}

#[cfg(all(test, feature = "full"))]
mod tests {
    use super::*;
    use crate::{
        protocol::{
            self, MlDsaPublicKeyFromSeedRequest, MlDsaSignRequest, MlDsaVerifyRequest,
            NativeErrorCode, NativeResponse, native_request,
        },
        test_support::{bytes_value, fixture, hex, invoke_counting_erasure, status},
    };

    /// `xi`, then the SHA-256 of its public key: the four keys of `pq.mldsa87Keys`
    /// in `docs/native-accounts-v6-format/vectors.json`, which OpenSSL 3.5.9 and
    /// 4.1.0 make from the same seeds.
    const VECTORS: [(&str, &str); 4] = [
        (
            "29b8aada6f28be2a91aad29af0c0e309df94618550309a628f65d21a0001e814",
            "fe635644047593b51e6c0c3fc1d59a50e0187e572c08c9548072e56cb3bd400e",
        ),
        (
            "0777771edccf15f132c20b0a9c23463a4518d0bec6612c7c1f3cd25d1d13b421",
            "25c586809015f20d2d14baf3bc5eb652b10a4593bd340ce6b25387edd9c892a1",
        ),
        (
            "e03546cff7f42fae1231651616a1916b89dc2fd134a7b3151ed7bda0b9a5b653",
            "2b42ca3a27c8ff83e9a52032372503fb84881dc88cdb0a3b5433df298633c106",
        ),
        (
            "000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f",
            "91dc389cfaa01470b7f66eee45a4ae9026d154817c754dfe22298b3fa241ffcd",
        ),
    ];

    fn sha256(data: &[u8]) -> Vec<u8> {
        aws_lc_rs::digest::digest(&aws_lc_rs::digest::SHA256, data)
            .as_ref()
            .to_vec()
    }

    fn dispatch(seed: Vec<u8>) -> NativeResponse {
        invoke_counting_erasure(native_request::Operation::MlDsaPublicKeyFromSeed(
            MlDsaPublicKeyFromSeedRequest { seed },
        ))
    }

    fn openssl(name: &str) -> Vec<u8> {
        fixture(
            include_str!("../tests/fixtures/ml_dsa_87_openssl.hex"),
            name,
        )
    }

    #[test]
    fn a_seed_gives_the_public_key_of_the_vectors() {
        for (xi, digest) in VECTORS {
            let seed: [u8; SEED_BYTES] = hex(xi).try_into().expect("seed");
            let public_key = public_key_from_seed(&seed).expect("public key");
            assert_eq!(public_key.len(), PUBLIC_KEY_BYTES);
            assert_eq!(sha256(&public_key), hex(digest), "xi {xi}");
        }
    }

    #[test]
    fn a_seed_always_gives_the_same_key_and_another_seed_another() {
        let first = public_key_from_seed(&[7; SEED_BYTES]).expect("first");
        assert_eq!(
            first,
            public_key_from_seed(&[7; SEED_BYTES]).expect("again")
        );
        assert_ne!(
            first,
            public_key_from_seed(&[8; SEED_BYTES]).expect("other")
        );
    }

    #[test]
    fn a_seed_of_another_size_is_an_invalid_argument_and_is_erased() {
        for size in [0, 31, 33, 64] {
            let response = dispatch(vec![1; size]);
            assert_eq!(
                status(&response),
                (
                    NativeErrorCode::InvalidArgument as i32,
                    "ml_dsa_public_key_from_seed"
                ),
                "size {size}"
            );
            assert_eq!(protocol::zeroized_secret_request_drops(), 1);
        }
    }

    #[test]
    fn the_operation_answers_through_the_dispatcher_and_erases_the_seed() {
        let (xi, digest) = VECTORS[3];
        let response = dispatch(hex(xi));
        assert_eq!(
            status(&response),
            (NativeErrorCode::Ok as i32, "ml_dsa_public_key_from_seed")
        );
        assert_eq!(protocol::zeroized_secret_request_drops(), 1);
        let result =
            MlDsaPublicKeyFromSeedResult::decode(bytes_value(response).as_slice()).expect("result");
        assert_eq!(sha256(&result.public_key), hex(digest));
    }

    #[test]
    fn a_signature_verifies_under_the_key_of_its_seed_and_nowhere_else() {
        let (xi, _) = VECTORS[3];
        let seed: [u8; SEED_BYTES] = hex(xi).try_into().expect("seed");
        let public_key = public_key_from_seed(&seed).expect("public key");
        let signature = sign(&seed, b"kg-test/v1/sig/statement\0body").expect("sign");
        assert_eq!(signature.len(), SIGNATURE_BYTES);
        assert!(is_valid(
            &public_key,
            b"kg-test/v1/sig/statement\0body",
            &signature
        ));
        // Hedged: a second signature of the same message differs, and verifies.
        let again = sign(&seed, b"kg-test/v1/sig/statement\0body").expect("sign");
        assert_ne!(signature, again);
        assert!(is_valid(
            &public_key,
            b"kg-test/v1/sig/statement\0body",
            &again
        ));

        assert!(!is_valid(
            &public_key,
            b"kg-test/v1/sig/statement\0other",
            &signature
        ));
        let other = public_key_from_seed(&[7; SEED_BYTES]).expect("other key");
        assert!(!is_valid(
            &other,
            b"kg-test/v1/sig/statement\0body",
            &signature
        ));
        let mut changed = signature.clone();
        changed[100] ^= 1;
        assert!(!is_valid(
            &public_key,
            b"kg-test/v1/sig/statement\0body",
            &changed
        ));
        assert!(!is_valid(
            &public_key[..2591],
            b"kg-test/v1/sig/statement\0body",
            &signature
        ));
        assert!(!is_valid(
            &public_key,
            b"kg-test/v1/sig/statement\0body",
            &signature[..4626]
        ));
    }

    #[test]
    fn a_signature_by_openssl_verifies_and_a_changed_one_does_not() {
        // Another implementation than AWS-LC made this signature, pure ML-DSA
        // with an empty context, so it pins both.
        let public_key = openssl("public_key");
        let message = openssl("message");
        let signature = openssl("signature");
        assert!(is_valid(&public_key, &message, &signature));
        let mut changed = signature.clone();
        changed[100] ^= 1;
        assert!(!is_valid(&public_key, &message, &changed));
        let mut changed = message.clone();
        changed[0] ^= 1;
        assert!(!is_valid(&public_key, &changed, &signature));
    }

    #[test]
    fn sign_and_verify_answer_through_the_dispatcher() {
        let (xi, _) = VECTORS[3];
        let response =
            invoke_counting_erasure(native_request::Operation::MlDsaSign(MlDsaSignRequest {
                seed: hex(xi),
                message: b"message".to_vec(),
            }));
        assert_eq!(
            status(&response),
            (NativeErrorCode::Ok as i32, "ml_dsa_sign")
        );
        assert_eq!(protocol::zeroized_secret_request_drops(), 1);
        let signature = MlDsaSignResult::decode(bytes_value(response).as_slice())
            .expect("result")
            .signature;

        let public_key = public_key_from_seed(&hex(xi).try_into().expect("seed")).expect("key");
        for (message, expected) in [(b"message".to_vec(), true), (b"other".to_vec(), false)] {
            let response = invoke_counting_erasure(native_request::Operation::MlDsaVerify(
                MlDsaVerifyRequest {
                    public_key: public_key.clone(),
                    message,
                    signature: signature.clone(),
                },
            ));
            assert_eq!(
                status(&response),
                (NativeErrorCode::Ok as i32, "ml_dsa_verify")
            );
            // The message may hold private contents, so it is erased too.
            assert_eq!(protocol::zeroized_secret_request_drops(), 1);
            let result =
                MlDsaVerifyResult::decode(bytes_value(response).as_slice()).expect("result");
            assert_eq!(result.valid, expected);
        }
    }
}
