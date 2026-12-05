//! RFC 8032 Ed25519 key generation, signing, and strict verification.
//!
//! A private key is the 32-byte seed and a public key is the 32-byte encoded
//! point. Signing is deterministic and does not branch on secret data.
//!
//! A signature `R || S` by public key `A` over `M` is valid only if `S` is
//! below the group order; `A` and `R` are each the one canonical encoding of
//! a curve point, and neither is of small order; and `[S]B = R + [k]A` holds
//! without the cofactor, `k` = SHA-512(R || A || M) reduced. `verify_strict`
//! of `ed25519-dalek` 2.2.0 enforces all of it but the encoding of `A`: it
//! rejects `S` that is not reduced, small-order `A` and `R`, and compares the
//! recomputed `R` by its canonical bytes, yet decodes `A` modulo p and hashes
//! the bytes it was given. So `A` is checked to re-encode to itself first.

use aws_lc_rs::rand::{SecureRandom, SystemRandom};
use ed25519_dalek::{
    PUBLIC_KEY_LENGTH, SECRET_KEY_LENGTH, Signature, Signer as _, SigningKey, VerifyingKey,
};
use prost::Message;
use zeroize::Zeroizing;

use crate::{
    primitives::{self, PrimitiveError},
    protocol::{
        Ed25519KeyGenerateResult, Ed25519PublicKeyResult, Ed25519SignResult, Ed25519VerifyResult,
    },
};

pub(crate) fn generate() -> Result<Vec<u8>, PrimitiveError> {
    let mut seed = Zeroizing::new([0_u8; SECRET_KEY_LENGTH]);
    SystemRandom::new()
        .fill(seed.as_mut())
        .map_err(|_| PrimitiveError::CryptoFailure)?;
    let public_key = SigningKey::from_bytes(&seed).verifying_key().to_bytes();
    Ok(Ed25519KeyGenerateResult {
        private_key: seed.to_vec(),
        public_key: public_key.to_vec(),
    }
    .encode_to_vec())
}

/// The public key of a private key, the 32-byte seed; returns an encoded
/// [`Ed25519PublicKeyResult`].
pub(crate) fn public_key_op(private_key: Vec<u8>) -> Result<Vec<u8>, PrimitiveError> {
    // The dispatcher moves the secret out of the protobuf request, so the
    // local must own it under a zeroizing guard before any early return.
    let private_key = Zeroizing::new(private_key);
    Ok(Ed25519PublicKeyResult {
        public_key: public_key(primitives::fixed::<SECRET_KEY_LENGTH>(&private_key)?).to_vec(),
    }
    .encode_to_vec())
}

/// Whether `public_key` is the canonical encoding of a curve point that is
/// not of small order. A key of another size is not usable.
pub(crate) fn is_usable_public_key(public_key: &[u8]) -> bool {
    let Ok(public_key) = <&[u8; PUBLIC_KEY_LENGTH]>::try_from(public_key) else {
        return false;
    };
    VerifyingKey::from_bytes(public_key).is_ok_and(|key| is_canonical(&key) && !key.is_weak())
}

/// Whether the key's bytes are the canonical encoding of its point. The
/// decoder reduces y modulo p and accepts a sign bit on x = 0; encoding
/// does neither.
fn is_canonical(key: &VerifyingKey) -> bool {
    key.to_edwards().compress().as_bytes() == key.as_bytes()
}

pub(crate) fn sign(private_key: Vec<u8>, data: Vec<u8>) -> Result<Vec<u8>, PrimitiveError> {
    // The dispatcher moves both secrets out of the protobuf request, so the
    // locals must own them under a zeroizing guard before any early return.
    let private_key = Zeroizing::new(private_key);
    let data = Zeroizing::new(data);
    let seed: &[u8; SECRET_KEY_LENGTH] = private_key
        .as_slice()
        .try_into()
        .map_err(|_| PrimitiveError::InvalidArgument)?;
    let signature = SigningKey::from_bytes(seed).sign(data.as_slice());
    Ok(Ed25519SignResult {
        signature: signature.to_bytes().to_vec(),
    }
    .encode_to_vec())
}

/// Returns an encoded [`Ed25519VerifyResult`]. Verification only answers
/// whether the signature is valid: a key or a signature of the wrong size is
/// a failed decoding, so the signature is not (RFC 8032, section 5.1.7).
pub(crate) fn verify(public_key: &[u8], data: Vec<u8>, signature: &[u8]) -> Vec<u8> {
    let data = Zeroizing::new(data);
    let valid = <&[u8; PUBLIC_KEY_LENGTH]>::try_from(public_key)
        .is_ok_and(|public_key| verify_strict(public_key, data.as_slice(), signature));
    Ed25519VerifyResult { valid }.encode_to_vec()
}

/// Returns the public key of the private key `seed`.
pub(crate) fn public_key(seed: &[u8; SECRET_KEY_LENGTH]) -> [u8; PUBLIC_KEY_LENGTH] {
    SigningKey::from_bytes(seed).verifying_key().to_bytes()
}

pub(crate) fn verify_strict(
    public_key: &[u8; PUBLIC_KEY_LENGTH],
    data: &[u8],
    signature: &[u8],
) -> bool {
    let Ok(signature) = Signature::from_slice(signature) else {
        return false;
    };
    let Ok(verifying_key) = VerifyingKey::from_bytes(public_key) else {
        return false;
    };
    // `verify_strict` checks the rest of the rules, see the module comment.
    is_canonical(&verifying_key) && verifying_key.verify_strict(data, &signature).is_ok()
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::{
        PROTOCOL_VERSION, call,
        protocol::{
            self, Ed25519KeyGenerateRequest, Ed25519PublicKeyRequest, Ed25519SignRequest,
            Ed25519VerifyRequest, NativeErrorCode, NativeRequest, NativeResponse, native_request,
            native_response,
        },
    };

    struct Vector {
        private_key: &'static str,
        public_key: &'static str,
        message: &'static str,
        signature: &'static str,
    }

    /// RFC 8032 section 7.1, TEST 1 to TEST 3.
    const RFC_8032_VECTORS: [Vector; 3] = [
        Vector {
            private_key: "9d61b19deffd5a60ba844af492ec2cc44449c5697b326919703bac031cae7f60",
            public_key: "d75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a",
            message: "",
            signature: "e5564300c360ac729086e2cc806e828a84877f1eb8e5d974d873e06522490155\
                        5fb8821590a33bacc61e39701cf9b46bd25bf5f0595bbe24655141438e7a100b",
        },
        Vector {
            private_key: "4ccd089b28ff96da9db6c346ec114e0f5b8a319f35aba624da8cf6ed4fb8a6fb",
            public_key: "3d4017c3e843895a92b70aa74d1b7ebc9c982ccf2ec4968cc0cd55f12af4660c",
            message: "72",
            signature: "92a009a9f0d4cab8720e820b5f642540a2b27b5416503f8fb3762223ebdb69da\
                        085ac1e43e15996e458f3613d0f11d8c387b2eaeb4302aeeb00d291612bb0c00",
        },
        Vector {
            private_key: "c5aa8df43f9f837bedb7442f31dcb7b166d38535076f094b85ce3a2e0b4458f7",
            public_key: "fc51cd8e6218a1a38da47ed00230f0580816ed13ba3303ac5deb911548908025",
            message: "af82",
            signature: "6291d657deec24024827e69c3abe01a30ce548a284743a445e3680d7db5ac3ac\
                        18ff9b538d16f290ae67f760984dc6594a7c15e9716ed28dc027beceea1ec40a",
        },
    ];

    /// The group order L = 2^252 + 27742317777372353535851937790883648493, little endian.
    const GROUP_ORDER: [u8; 32] = [
        0xed, 0xd3, 0xf5, 0x5c, 0x1a, 0x63, 0x12, 0x58, 0xd6, 0x9c, 0xf7, 0xa2, 0xde, 0xf9, 0xde,
        0x14, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00,
        0x00, 0x10,
    ];

    fn hex(value: &str) -> Vec<u8> {
        assert_eq!(value.len() % 2, 0, "test hex must have an even length");
        (0..value.len())
            .step_by(2)
            .map(|index| u8::from_str_radix(&value[index..index + 2], 16).expect("test hex"))
            .collect()
    }

    fn signature_of(private_key: Vec<u8>, data: Vec<u8>) -> Vec<u8> {
        let encoded = sign(private_key, data).expect("sign");
        Ed25519SignResult::decode(encoded.as_slice())
            .expect("sign result")
            .signature
    }

    fn is_valid(public_key: Vec<u8>, data: Vec<u8>, signature: Vec<u8>) -> bool {
        let encoded = verify(&public_key, data, &signature);
        Ed25519VerifyResult::decode(encoded.as_slice())
            .expect("verify result")
            .valid
    }

    fn invoke(operation: native_request::Operation) -> NativeResponse {
        let request = NativeRequest {
            protocol_version: PROTOCOL_VERSION,
            operation: Some(operation),
        };
        NativeResponse::decode(call(&request.encode_to_vec()).as_slice())
            .expect("native response must decode")
    }

    fn status(response: &NativeResponse) -> (i32, &str) {
        let status = response.status.as_ref().expect("status");
        (status.code, status.operation.as_str())
    }

    fn bytes_value(response: NativeResponse) -> Vec<u8> {
        match response.result {
            Some(native_response::Result::BytesValue(bytes)) => bytes,
            _ => panic!("response must carry bytes"),
        }
    }

    #[test]
    fn rfc_8032_vectors_derive_sign_and_verify() {
        for vector in RFC_8032_VECTORS {
            let seed: [u8; SECRET_KEY_LENGTH] =
                hex(vector.private_key).try_into().expect("32-byte seed");
            assert_eq!(
                SigningKey::from_bytes(&seed)
                    .verifying_key()
                    .to_bytes()
                    .to_vec(),
                hex(vector.public_key),
            );
            assert_eq!(
                signature_of(hex(vector.private_key), hex(vector.message)),
                hex(vector.signature),
            );
            assert!(is_valid(
                hex(vector.public_key),
                hex(vector.message),
                hex(vector.signature),
            ));
        }
    }

    #[test]
    fn rejects_tampered_signatures_messages_and_keys() {
        let [first, second, _] = RFC_8032_VECTORS;
        for bit in [0, 7, 255, 256, 511] {
            let mut signature = hex(second.signature);
            signature[bit / 8] ^= 1 << (bit % 8);
            assert!(!is_valid(
                hex(second.public_key),
                hex(second.message),
                signature
            ));
        }
        assert!(!is_valid(
            hex(second.public_key),
            b"s".to_vec(),
            hex(second.signature),
        ));
        assert!(!is_valid(
            hex(first.public_key),
            hex(second.message),
            hex(second.signature),
        ));
    }

    #[test]
    fn rejects_a_non_canonical_scalar() {
        let vector = &RFC_8032_VECTORS[1];
        let mut signature = hex(vector.signature);
        let mut carry = 0_u16;
        for (byte, order) in signature[32..].iter_mut().zip(GROUP_ORDER) {
            let sum = u16::from(*byte) + u16::from(order) + carry;
            *byte = sum as u8;
            carry = sum >> 8;
        }
        assert_eq!(carry, 0, "S + L must still fit in 32 bytes");

        assert!(!is_valid(
            hex(vector.public_key),
            hex(vector.message),
            signature
        ));
    }

    #[test]
    fn rejects_a_small_order_key_that_lenient_verification_accepts() {
        // With the identity point as both A and R and S = 0, the cofactorless
        // equation [S]B = R + [k]A holds for every message.
        let mut identity = [0_u8; PUBLIC_KEY_LENGTH];
        identity[0] = 1;
        let mut signature = [0_u8; 64];
        signature[0] = 1;
        let message = b"any message";
        let key = VerifyingKey::from_bytes(&identity).expect("identity decodes");
        assert!(
            ed25519_dalek::Verifier::verify(&key, message, &Signature::from_bytes(&signature))
                .is_ok(),
            "the fixture must be accepted by lenient verification",
        );

        assert!(!is_valid(
            identity.to_vec(),
            message.to_vec(),
            signature.to_vec(),
        ));
    }

    #[test]
    fn length_errors_are_invalid_arguments_when_signing_and_invalid_signatures_when_verifying() {
        let vector = &RFC_8032_VECTORS[1];
        assert_eq!(
            sign(vec![0; SECRET_KEY_LENGTH - 1], Vec::new()),
            Err(PrimitiveError::InvalidArgument),
        );
        assert_eq!(
            sign(vec![0; SECRET_KEY_LENGTH + 1], Vec::new()),
            Err(PrimitiveError::InvalidArgument),
        );
        // A key of the wrong size is a failed decoding, so the signature is
        // invalid, as for a signature of the wrong size.
        for public_key in [hex(vector.public_key)[1..].to_vec(), Vec::new()] {
            assert!(!is_valid(
                public_key,
                hex(vector.message),
                hex(vector.signature)
            ));
        }
        let mut long_key = hex(vector.public_key);
        long_key.push(0);
        assert!(!is_valid(
            long_key,
            hex(vector.message),
            hex(vector.signature)
        ));
        let mut long_signature = hex(vector.signature);
        long_signature.push(0);
        assert!(!is_valid(
            hex(vector.public_key),
            hex(vector.message),
            long_signature,
        ));
        assert!(!is_valid(
            hex(vector.public_key),
            hex(vector.message),
            hex(vector.signature)[1..].to_vec(),
        ));
        // Not every 32-byte string is the encoding of a curve point.
        let mut off_curve = [0_u8; PUBLIC_KEY_LENGTH];
        off_curve[0] = 2;
        assert!(VerifyingKey::from_bytes(&off_curve).is_err());
        assert!(!is_valid(
            off_curve.to_vec(),
            hex(vector.message),
            hex(vector.signature),
        ));
    }

    #[test]
    fn dispatched_generated_keys_sign_and_verify() {
        let first = bytes_value(invoke(native_request::Operation::Ed25519KeyGenerate(
            Ed25519KeyGenerateRequest {},
        )));
        let first = Ed25519KeyGenerateResult::decode(first.as_slice()).expect("key pair");
        let second = bytes_value(invoke(native_request::Operation::Ed25519KeyGenerate(
            Ed25519KeyGenerateRequest {},
        )));
        let second = Ed25519KeyGenerateResult::decode(second.as_slice()).expect("key pair");
        assert_eq!(first.private_key.len(), SECRET_KEY_LENGTH);
        assert_eq!(first.public_key.len(), PUBLIC_KEY_LENGTH);
        assert_ne!(first.private_key, second.private_key);
        assert_ne!(first.public_key, second.public_key);

        let message = b"roster entry".to_vec();
        let response = invoke(native_request::Operation::Ed25519Sign(Ed25519SignRequest {
            private_key: first.private_key.clone(),
            data: message.clone(),
        }));
        assert_eq!(
            status(&response),
            (NativeErrorCode::Ok as i32, "ed25519_sign")
        );
        let signature = Ed25519SignResult::decode(bytes_value(response).as_slice())
            .expect("signature")
            .signature;
        assert_eq!(signature.len(), 64);

        for (public_key, expected) in [
            (first.public_key.clone(), true),
            (second.public_key.clone(), false),
        ] {
            let response = invoke(native_request::Operation::Ed25519Verify(
                Ed25519VerifyRequest {
                    public_key,
                    data: message.clone(),
                    signature: signature.clone(),
                },
            ));
            assert_eq!(
                status(&response),
                (NativeErrorCode::Ok as i32, "ed25519_verify")
            );
            let result = Ed25519VerifyResult::decode(bytes_value(response).as_slice())
                .expect("verify result");
            assert_eq!(result.valid, expected);
        }
    }

    #[test]
    fn dispatched_invalid_lengths_report_invalid_argument() {
        let response = invoke(native_request::Operation::Ed25519Sign(Ed25519SignRequest {
            private_key: vec![0; 64],
            data: b"data".to_vec(),
        }));
        assert_eq!(
            status(&response),
            (NativeErrorCode::InvalidArgument as i32, "ed25519_sign"),
        );
        // Verification answers a key of the wrong size with an invalid
        // signature, not an argument error.
        let response = invoke(native_request::Operation::Ed25519Verify(
            Ed25519VerifyRequest {
                public_key: vec![0; 33],
                data: b"data".to_vec(),
                signature: vec![0; 64],
            },
        ));
        assert_eq!(
            status(&response),
            (NativeErrorCode::Ok as i32, "ed25519_verify"),
        );
        assert!(
            !Ed25519VerifyResult::decode(bytes_value(response).as_slice())
                .expect("verify result")
                .valid
        );
    }

    #[test]
    fn decoded_secret_request_zeroizes_on_invalid_argument() {
        let encoded = NativeRequest {
            protocol_version: PROTOCOL_VERSION,
            operation: Some(native_request::Operation::Ed25519Sign(Ed25519SignRequest {
                private_key: b"short secret private key".to_vec(),
                data: b"secret payload".to_vec(),
            })),
        }
        .encode_to_vec();
        protocol::reset_zeroized_secret_request_drops();

        let response = NativeResponse::decode(call(&encoded).as_slice()).expect("response");

        assert_eq!(
            status(&response),
            (NativeErrorCode::InvalidArgument as i32, "ed25519_sign"),
        );
        assert_eq!(protocol::zeroized_secret_request_drops(), 1);
    }

    #[test]
    fn generated_private_key_zeroizes_after_response_encoding() {
        protocol::reset_zeroized_secret_output_drops();
        let response = invoke(native_request::Operation::Ed25519KeyGenerate(
            Ed25519KeyGenerateRequest {},
        ));
        assert_eq!(
            status(&response),
            (NativeErrorCode::Ok as i32, "ed25519_key_generate"),
        );
        assert_eq!(protocol::zeroized_secret_output_drops(), 1);
    }

    // The vectors below were computed by an independent edwards25519
    // implementation in plain Python (integers and hashlib only, sharing no
    // code with ed25519-dalek), which also checked each point equation.

    /// The eight points of small order, canonically encoded: the multiples of
    /// [L]Q for a curve point Q whose torsion part has order 8.
    const SMALL_ORDER_POINTS: [&str; 8] = [
        "0000000000000000000000000000000000000000000000000000000000000000",
        "0000000000000000000000000000000000000000000000000000000000000080",
        "0100000000000000000000000000000000000000000000000000000000000000",
        "26e8958fc2b227b045c3f489f2ef98f0d5dfac05d3c63339b13802886d53fc05",
        "26e8958fc2b227b045c3f489f2ef98f0d5dfac05d3c63339b13802886d53fc85",
        "c7176a703d4dd84fba3c0b760d10670f2a2053fa2c39ccc64ec7fd7792ac037a",
        "c7176a703d4dd84fba3c0b760d10670f2a2053fa2c39ccc64ec7fd7792ac03fa",
        "ecffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff7f",
    ];

    /// [a]B + T, with a the secret scalar of RFC 8032 TEST 1 and T the point
    /// of order 8 that starts with 26e8: a canonical key of mixed order, which
    /// rule 2 does not refuse.
    const MIXED_ORDER_KEY: &str =
        "9158312a9a8d6e3b34c891d6d61444f8b8211c5117ebad15bdb0bd68b07e0245";

    /// Message and signature by [`MIXED_ORDER_KEY`] whose R is each point of
    /// small order: R = -[k]T and S = k·a, so [S]B = R + [k]A holds.
    const SMALL_ORDER_R_VECTORS: [(&str, &str); 8] = [
        (
            "736d616c6c206f7264657220522017",
            "0000000000000000000000000000000000000000000000000000000000000000\
             f0ae6d01e77879bdcfe00573d0bb124565f7f2203aeb388f4551280ae015530e",
        ),
        (
            "736d616c6c206f7264657220522000",
            "0000000000000000000000000000000000000000000000000000000000000080\
             bc398eff160a3d4c3b5e6b7b3200a3d1c084553954ad903a64fa0eda7fd93308",
        ),
        (
            "736d616c6c206f726465722052200c",
            "0100000000000000000000000000000000000000000000000000000000000000\
             673ad26d54583e2f9bc9bf1a498107adfcb4a5a834149172424a2da38ddb2c08",
        ),
        (
            "736d616c6c206f7264657220522009",
            "26e8958fc2b227b045c3f489f2ef98f0d5dfac05d3c63339b13802886d53fc05\
             442fe42d02e75eca872c2309efcf39a303cdb5df0212764c32a39ccfc9f8bb04",
        ),
        (
            "736d616c6c206f726465722052200a",
            "26e8958fc2b227b045c3f489f2ef98f0d5dfac05d3c63339b13802886d53fc85\
             a3920bd3d3f53ee703d2f3e235a134757b2b60ac5ceb8b93c71019ea232c5a0c",
        ),
        (
            "736d616c6c206f726465722052200b",
            "c7176a703d4dd84fba3c0b760d10670f2a2053fa2c39ccc64ec7fd7792ac037a\
             72edefa74d788fb187903c9ae09d0cf1cc0fa44a898058bb52c02f517508f904",
        ),
        (
            "736d616c6c206f7264657220522004",
            "c7176a703d4dd84fba3c0b760d10670f2a2053fa2c39ccc64ec7fd7792ac03fa\
             ac63fb35deebd65c0c943f9a12b4f92588c13037648aca9cbf95484a7b63ed07",
        ),
        (
            "736d616c6c206f7264657220522007",
            "ecffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff7f\
             048b854d7ab875ea1f45cb9bdca27620ac017b9d108174c605b561f8a1478a07",
        ),
    ];

    fn lenient_verify(public_key: &[u8], message: &[u8], signature: &[u8]) -> bool {
        let key = VerifyingKey::from_bytes(public_key.try_into().expect("32 bytes"))
            .expect("the key decodes");
        let signature = Signature::from_slice(signature).expect("64 bytes");
        ed25519_dalek::Verifier::verify(&key, message, &signature).is_ok()
    }

    /// Every encoding that is not canonical: y in [p, 2^255) with either sign
    /// bit, and the sign bit on x = 0, for y = 1 and y = p - 1.
    fn non_canonical_encodings() -> Vec<[u8; 32]> {
        // p = 2^255 - 19, little endian.
        let mut p = [0xff_u8; 32];
        p[0] = 0xed;
        p[31] = 0x7f;
        let mut encodings = Vec::new();
        for delta in 0..19_u8 {
            for sign in [0, 0x80] {
                let mut encoding = p;
                encoding[0] += delta;
                encoding[31] |= sign;
                encodings.push(encoding);
            }
        }
        let mut one = [0_u8; 32];
        one[0] = 1;
        let mut minus_one = p;
        minus_one[0] -= 1;
        for mut encoding in [one, minus_one] {
            encoding[31] |= 0x80;
            encodings.push(encoding);
        }
        encodings
    }

    #[test]
    fn public_keys_of_rfc_8032_seeds() {
        for vector in RFC_8032_VECTORS {
            let encoded = public_key_op(hex(vector.private_key)).expect("public key");
            assert_eq!(
                Ed25519PublicKeyResult::decode(encoded.as_slice())
                    .expect("result")
                    .public_key,
                hex(vector.public_key),
            );
            assert!(is_usable_public_key(&hex(vector.public_key)));
        }
        for length in [0, SECRET_KEY_LENGTH - 1, SECRET_KEY_LENGTH + 1] {
            assert_eq!(
                public_key_op(vec![1; length]),
                Err(PrimitiveError::InvalidArgument)
            );
        }
    }

    #[test]
    fn small_order_points_are_not_usable_keys() {
        let mut seen = std::collections::BTreeSet::new();
        for point in SMALL_ORDER_POINTS {
            let point = hex(point);
            assert!(seen.insert(point.clone()), "the points are distinct");
            // ed25519-dalek agrees that each is of small order.
            let key = VerifyingKey::from_bytes(point.as_slice().try_into().expect("32 bytes"))
                .expect("decodes");
            assert!(key.is_weak());
            assert!(!is_usable_public_key(&point));
        }
        assert!(is_usable_public_key(&hex(MIXED_ORDER_KEY)));
        for length in [0, 31, 33] {
            assert!(!is_usable_public_key(&vec![9; length]));
        }
    }

    #[test]
    fn a_small_order_key_is_refused_where_the_equation_holds() {
        // R is the identity and S = 0, so [S]B = R + [k]A holds whenever [k]A
        // is the identity: for some message, as A is of small order.
        let mut signature = [0_u8; 64];
        signature[0] = 1;
        for point in SMALL_ORDER_POINTS {
            let key = hex(point);
            let message = (0..=255_u8)
                .map(|index| vec![index])
                .find(|message| lenient_verify(&key, message, &signature))
                .expect("a message for which the equation holds");
            assert!(!is_valid(key, message, signature.to_vec()));
        }
    }

    #[test]
    fn a_small_order_r_is_refused_where_the_equation_holds() {
        for (message, signature) in SMALL_ORDER_R_VECTORS {
            assert!(
                lenient_verify(&hex(MIXED_ORDER_KEY), &hex(message), &hex(signature)),
                "the vector satisfies the equation",
            );
            assert!(!is_valid(
                hex(MIXED_ORDER_KEY),
                hex(message),
                hex(signature)
            ));
        }
    }

    #[test]
    fn non_canonical_keys_are_refused() {
        let encodings = non_canonical_encodings();
        assert_eq!(encodings.len(), 40);
        let vector = &RFC_8032_VECTORS[0];
        let mut accepted_by_the_decoder = 0;
        for encoding in &encodings {
            assert!(!is_usable_public_key(encoding));
            assert!(!is_valid(
                encoding.to_vec(),
                hex(vector.message),
                hex(vector.signature),
            ));
            if VerifyingKey::from_bytes(encoding).is_ok_and(|key| !key.is_weak()) {
                accepted_by_the_decoder += 1;
            }
        }
        // ed25519-dalek decodes 20 of them, as the Python implementation
        // does, to points that are not of small order: neither its decoder nor
        // `verify_strict` refuses those keys.
        assert_eq!(accepted_by_the_decoder, 20);
    }

    #[test]
    fn a_non_canonical_r_is_refused() {
        // R = y = p + 1, a non-canonical encoding of the identity, S = k·a
        // with the RFC 8032 TEST 1 key: the equation holds on the point that
        // the bytes decode to modulo p.
        let vector = &RFC_8032_VECTORS[0];
        assert!(!is_valid(
            hex(vector.public_key),
            hex("736d616c6c206f726465722052"),
            hex(
                "eeffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff7f\
                 3a3519e854fe89c4b229072f9593ae2b40d65290e62de6fd243ba8a451924905"
            ),
        ));
        // The same with the canonical identity is refused for its small order.
        assert!(!is_valid(
            hex(vector.public_key),
            hex("736d616c6c206f726465722052"),
            hex(
                "0100000000000000000000000000000000000000000000000000000000000000\
                 f0a69ddebb802c89e405561d3315c191f2a6a984f8b7999f1f271e28c0a9850d"
            ),
        ));
    }

    #[test]
    fn the_equation_must_hold_without_the_cofactor() {
        // R = [r]B + T and S = r + k·a with the RFC 8032 TEST 1 key: [8][S]B =
        // [8](R + [k]A) holds, [S]B = R + [k]A does not.
        let vector = &RFC_8032_VECTORS[0];
        assert!(!is_valid(
            hex(vector.public_key),
            b"cofactor".to_vec(),
            hex(
                "186ed2bdbd1a36f6437c5168b0221914018ea4f32a1c3fcd1c1794d64fbd596e\
                 355dfbb40609eff38624817f12ce828407181b14dfd28fb3108ed41a1c180501"
            ),
        ));
    }

    #[test]
    fn dispatched_public_key_reports_its_codes() {
        let vector = &RFC_8032_VECTORS[2];
        let response = invoke(native_request::Operation::Ed25519PublicKey(
            Ed25519PublicKeyRequest {
                private_key: hex(vector.private_key),
            },
        ));
        assert_eq!(
            status(&response),
            (NativeErrorCode::Ok as i32, "ed25519_public_key")
        );
        assert_eq!(
            Ed25519PublicKeyResult::decode(bytes_value(response).as_slice())
                .expect("result")
                .public_key,
            hex(vector.public_key),
        );

        let encoded = NativeRequest {
            protocol_version: PROTOCOL_VERSION,
            operation: Some(native_request::Operation::Ed25519PublicKey(
                Ed25519PublicKeyRequest {
                    private_key: b"short secret private key".to_vec(),
                },
            )),
        }
        .encode_to_vec();
        protocol::reset_zeroized_secret_request_drops();
        let response = NativeResponse::decode(call(&encoded).as_slice()).expect("response");
        assert_eq!(
            status(&response),
            (
                NativeErrorCode::InvalidArgument as i32,
                "ed25519_public_key"
            ),
        );
        assert_eq!(protocol::zeroized_secret_request_drops(), 1);
    }
}
