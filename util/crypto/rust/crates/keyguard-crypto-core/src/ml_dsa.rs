//! ML-DSA-65 and ML-DSA-87 (FIPS 204) through AWS-LC: the public key of a seed, a signature
//! by the key pair of a seed, and verification.
//!
//! A person of a native account signs every statement with Ed25519 and with an
//! ML-DSA-65 key made from their signing seed (format, choice F33), and a
//! device signs its `deviceAdd` with both of its own (choice F37):
//! `KeyGen_internal(xi)` of a 32-byte `xi`. The private key never leaves this
//! module: each signature makes the key pair again from `xi`. Signing is pure
//! ML-DSA with an empty context, hedged as FIPS 204 recommends. AWS-LC keeps
//! the expanded key and the seed in `OPENSSL_malloc` allocations, which
//! `OPENSSL_free` cleanses when the key pair is dropped.

use aws_lc_rs::signature::{
    self, KeyPair, PqdsaKeyPair, PqdsaSigningAlgorithm, PqdsaVerificationAlgorithm,
    UnparsedPublicKey,
};
use prost::Message;
use zeroize::Zeroizing;

#[cfg(feature = "full")]
use crate::protocol::{MlDsaSignResult, MlDsaVerifyResult};
use crate::{
    primitives::{self, PrimitiveError},
    protocol::MlDsaPublicKeyFromSeedResult,
};

/// Length of a key generation seed, `xi`.
pub(crate) const SEED_BYTES: usize = 32;

pub(crate) struct MlDsa {
    signing: &'static PqdsaSigningAlgorithm,
    verification: &'static PqdsaVerificationAlgorithm,
    public_key_bytes: usize,
    pub(crate) signature_bytes: usize,
}

pub(crate) const ML_DSA_87: MlDsa = MlDsa {
    signing: &signature::ML_DSA_87_SIGNING,
    verification: &signature::ML_DSA_87,
    public_key_bytes: 2592,
    signature_bytes: 4627,
};

#[cfg(feature = "full")]
pub(crate) const ML_DSA_65: MlDsa = MlDsa {
    signing: &signature::ML_DSA_65_SIGNING,
    verification: &signature::ML_DSA_65,
    public_key_bytes: 1952,
    signature_bytes: 3309,
};

impl MlDsa {
    fn key_pair(&self, seed: &[u8; SEED_BYTES]) -> Result<PqdsaKeyPair, PrimitiveError> {
        PqdsaKeyPair::from_seed(self.signing, seed).map_err(|_| PrimitiveError::CryptoFailure)
    }

    /// The ML-DSA public key of a 32-byte seed.
    pub(crate) fn public_key_from_seed(
        &self,
        seed: &[u8; SEED_BYTES],
    ) -> Result<Vec<u8>, PrimitiveError> {
        let pair = self.key_pair(seed)?;
        let public_key = pair.public_key().as_ref();
        if public_key.len() != self.public_key_bytes {
            return Err(PrimitiveError::CryptoFailure);
        }
        Ok(public_key.to_vec())
    }

    /// Returns an encoded [`MlDsaPublicKeyFromSeedResult`].
    pub(crate) fn public_key_from_seed_op(&self, seed: Vec<u8>) -> Result<Vec<u8>, PrimitiveError> {
        // The dispatcher moves the secret out of the protobuf request, so the
        // local must own it under a zeroizing guard before any early return.
        let seed = Zeroizing::new(seed);
        Ok(MlDsaPublicKeyFromSeedResult {
            public_key: self.public_key_from_seed(primitives::fixed(&seed)?)?,
        }
        .encode_to_vec())
    }

    /// The ML-DSA signature of `message` by the key pair of a 32-byte seed.
    pub(crate) fn sign(
        &self,
        seed: &[u8; SEED_BYTES],
        message: &[u8],
    ) -> Result<Vec<u8>, PrimitiveError> {
        let pair = self.key_pair(seed)?;
        let mut signature = vec![0; self.signature_bytes];
        let length = pair
            .sign(message, &mut signature)
            .map_err(|_| PrimitiveError::CryptoFailure)?;
        if length != self.signature_bytes {
            return Err(PrimitiveError::CryptoFailure);
        }
        Ok(signature)
    }

    /// Returns an encoded [`MlDsaSignResult`].
    #[cfg(feature = "full")]
    pub(crate) fn sign_op(&self, seed: Vec<u8>, message: &[u8]) -> Result<Vec<u8>, PrimitiveError> {
        // The dispatcher moves the secret out of the protobuf request, so the
        // local must own it under a zeroizing guard before any early return.
        let seed = Zeroizing::new(seed);
        Ok(MlDsaSignResult {
            signature: self.sign(primitives::fixed(&seed)?, message)?,
        }
        .encode_to_vec())
    }

    /// `true` if `signature` is a valid ML-DSA signature of `message` under
    /// `public_key`; a key or a signature of another size is not.
    pub(crate) fn is_valid(&self, public_key: &[u8], message: &[u8], signature: &[u8]) -> bool {
        public_key.len() == self.public_key_bytes
            && signature.len() == self.signature_bytes
            && UnparsedPublicKey::new(self.verification, public_key)
                .verify(message, signature)
                .is_ok()
    }

    /// Returns an encoded [`MlDsaVerifyResult`].
    #[cfg(feature = "full")]
    pub(crate) fn verify_op(&self, public_key: &[u8], message: &[u8], signature: &[u8]) -> Vec<u8> {
        MlDsaVerifyResult {
            valid: self.is_valid(public_key, message, signature),
        }
        .encode_to_vec()
    }
}

const BROWSER_PROOF_DOMAIN: &[u8] = b"keyguard-browser-proof/v1\n";

/// The extension signs only its own proof (role 1). The request owns and wipes the seed.
pub(crate) fn sign_extension_proof(
    seed: &[u8],
    transcript: &[u8],
) -> Result<Vec<u8>, PrimitiveError> {
    let transcript = primitives::fixed::<32>(transcript)?;
    let message = [BROWSER_PROOF_DOMAIN, &[1], transcript].concat();
    ML_DSA_87.sign(primitives::fixed(seed)?, &message)
}

/// The extension accepts only the app's proof (role 0).
pub(crate) fn verify_app_proof(
    public_key: &[u8],
    transcript: &[u8],
    signature: &[u8],
) -> Result<bool, PrimitiveError> {
    let transcript = primitives::fixed::<32>(transcript)?;
    let message = [BROWSER_PROOF_DOMAIN, &[0], transcript].concat();
    Ok(ML_DSA_87.is_valid(public_key, &message, signature))
}

#[cfg(all(test, feature = "full"))]
mod tests {
    use super::*;
    use crate::{
        protocol::{
            self, MlDsaPublicKeyFromSeedRequest, MlDsaSignRequest, MlDsaVerifyRequest,
            NativeErrorCode, native_request,
        },
        test_support::{bytes_value, fixture, hex, invoke_counting_erasure, status},
    };

    // Each row holds a seed and the SHA-256 of its ML-DSA-65 and ML-DSA-87
    // public keys, checked independently with OpenSSL.
    const VECTORS: [(&str, &str, &str); 4] = [
        (
            "29b8aada6f28be2a91aad29af0c0e309df94618550309a628f65d21a0001e814",
            "0752c1240defdfb785f9f6ec5313d11c3134c9f1cb91041dc615e1889e6553b2",
            "fe635644047593b51e6c0c3fc1d59a50e0187e572c08c9548072e56cb3bd400e",
        ),
        (
            "0777771edccf15f132c20b0a9c23463a4518d0bec6612c7c1f3cd25d1d13b421",
            "57840080eb8ca068a2848dfe5ab2033914d61cbf89b28585d085f2964f189ac4",
            "25c586809015f20d2d14baf3bc5eb652b10a4593bd340ce6b25387edd9c892a1",
        ),
        (
            "e03546cff7f42fae1231651616a1916b89dc2fd134a7b3151ed7bda0b9a5b653",
            "4f0b409d204e74bbb89fb9210e92d8ffdb20f588bc78b13b228a0565baa3dd91",
            "2b42ca3a27c8ff83e9a52032372503fb84881dc88cdb0a3b5433df298633c106",
        ),
        (
            "000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f",
            "d666806e11cee19a7c989f7445f90dd419cf4d2d51db8c0fdb4c0f0a542238c9",
            "91dc389cfaa01470b7f66eee45a4ae9026d154817c754dfe22298b3fa241ffcd",
        ),
    ];

    fn sha256(data: &[u8]) -> Vec<u8> {
        aws_lc_rs::digest::digest(&aws_lc_rs::digest::SHA256, data)
            .as_ref()
            .to_vec()
    }

    #[test]
    fn a_seed_gives_the_public_key_of_the_vectors() {
        for (xi, digest65, digest87) in VECTORS {
            let seed = hex(xi).try_into().expect("seed");
            for (algorithm, digest) in [(&ML_DSA_65, digest65), (&ML_DSA_87, digest87)] {
                let key = algorithm.public_key_from_seed(&seed).expect("public key");
                assert_eq!(sha256(&key), hex(digest), "xi {xi}");
                assert_eq!(key, algorithm.public_key_from_seed(&seed).unwrap());
                assert_ne!(
                    key,
                    algorithm.public_key_from_seed(&[7; SEED_BYTES]).unwrap()
                );
            }
        }
    }

    #[test]
    fn a_signature_verifies_under_the_key_of_its_seed_only() {
        let seed = [7; SEED_BYTES];
        let message = b"kg-test/v1/sig/statement\0body";
        for (algorithm, other) in [(&ML_DSA_65, &ML_DSA_87), (&ML_DSA_87, &ML_DSA_65)] {
            let key = algorithm.public_key_from_seed(&seed).unwrap();
            let signature = algorithm.sign(&seed, message).unwrap();
            assert!(algorithm.is_valid(&key, message, &signature));
            assert!(!other.is_valid(&key, message, &signature));
            let again = algorithm.sign(&seed, message).unwrap();
            assert_ne!(signature, again);
            assert!(algorithm.is_valid(&key, message, &again));
            let other_key = algorithm.public_key_from_seed(&[8; SEED_BYTES]).unwrap();
            assert!(!algorithm.is_valid(&other_key, message, &signature));
            assert!(!algorithm.is_valid(&key[..key.len() - 1], message, &signature));
            assert!(!algorithm.is_valid(&key, message, &signature[..signature.len() - 1]));
        }
    }

    #[test]
    fn a_signature_by_openssl_verifies_and_a_changed_one_does_not() {
        for (algorithm, vector) in [
            (
                &ML_DSA_65,
                include_str!("../tests/fixtures/ml_dsa_65_openssl.hex"),
            ),
            (
                &ML_DSA_87,
                include_str!("../tests/fixtures/ml_dsa_87_openssl.hex"),
            ),
        ] {
            let key = fixture(vector, "public_key");
            let message = fixture(vector, "message");
            let signature = fixture(vector, "signature");
            assert!(algorithm.is_valid(&key, &message, &signature));
            let mut changed = signature.clone();
            changed[100] ^= 1;
            assert!(!algorithm.is_valid(&key, &message, &changed));
            let mut changed = message.clone();
            changed[0] ^= 1;
            assert!(!algorithm.is_valid(&key, &changed, &signature));
        }
    }

    #[test]
    fn both_parameter_sets_dispatch_and_erase_request_data() {
        use native_request::Operation;
        let (xi, digest65, digest87) = VECTORS[3];
        // The original unqualified wire names always mean ML-DSA-87.
        check_dispatch(
            "ml_dsa",
            xi,
            digest87,
            4627,
            Operation::MlDsaPublicKeyFromSeed,
            Operation::MlDsaSign,
            Operation::MlDsaVerify,
        );
        check_dispatch(
            "ml_dsa_65",
            xi,
            digest65,
            3309,
            Operation::MlDsa65PublicKeyFromSeed,
            Operation::MlDsa65Sign,
            Operation::MlDsa65Verify,
        );
    }

    fn check_dispatch(
        prefix: &str,
        xi: &str,
        digest: &str,
        signature_size: usize,
        derive: fn(MlDsaPublicKeyFromSeedRequest) -> native_request::Operation,
        sign: fn(MlDsaSignRequest) -> native_request::Operation,
        verify: fn(MlDsaVerifyRequest) -> native_request::Operation,
    ) {
        let derive_name = format!("{prefix}_public_key_from_seed");
        for size in [0, 31, 33, 64] {
            let request = derive(MlDsaPublicKeyFromSeedRequest {
                seed: vec![1; size],
            });
            let response = invoke_counting_erasure(request);
            assert_eq!(
                status(&response),
                (
                    NativeErrorCode::InvalidArgument as i32,
                    derive_name.as_str()
                )
            );
            assert_eq!(protocol::zeroized_secret_request_drops(), 1);
        }
        let request = derive(MlDsaPublicKeyFromSeedRequest { seed: hex(xi) });
        let response = invoke_counting_erasure(request);
        assert_eq!(
            status(&response),
            (NativeErrorCode::Ok as i32, derive_name.as_str())
        );
        assert_eq!(protocol::zeroized_secret_request_drops(), 1);
        let key = MlDsaPublicKeyFromSeedResult::decode(bytes_value(response).as_slice())
            .unwrap()
            .public_key;
        assert_eq!(sha256(&key), hex(digest));

        let request = sign(MlDsaSignRequest {
            seed: hex(xi),
            message: b"message".to_vec(),
        });
        let response = invoke_counting_erasure(request);
        assert_eq!(
            status(&response),
            (
                NativeErrorCode::Ok as i32,
                format!("{prefix}_sign").as_str()
            )
        );
        assert_eq!(protocol::zeroized_secret_request_drops(), 1);
        let signature = MlDsaSignResult::decode(bytes_value(response).as_slice())
            .unwrap()
            .signature;
        assert_eq!(signature.len(), signature_size);
        for (message, expected) in [(b"message".to_vec(), true), (b"other".to_vec(), false)] {
            let request = verify(MlDsaVerifyRequest {
                public_key: key.clone(),
                message,
                signature: signature.clone(),
            });
            let response = invoke_counting_erasure(request);
            assert_eq!(
                status(&response),
                (
                    NativeErrorCode::Ok as i32,
                    format!("{prefix}_verify").as_str()
                )
            );
            assert_eq!(protocol::zeroized_secret_request_drops(), 1);
            let result = MlDsaVerifyResult::decode(bytes_value(response).as_slice()).unwrap();
            assert_eq!(result.valid, expected);
        }
    }
}
