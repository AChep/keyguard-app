//! Authenticated Bitwarden inputs for fuzzing past encryption and signature checks.
//!
//! The unit tests of this module's siblings build their keys and signed
//! objects here too, so the fuzz target and the tests never drift apart.

use std::sync::OnceLock;

use coset::{
    CborSerializable, CoseKeyBuilder, CoseSign1Builder, HeaderBuilder,
    cbor::Value,
    iana::{Algorithm, CoapContentFormat, KeyOperation},
};
use ed25519_dalek::{Signer as _, SigningKey};

use super::{
    account_state::{
        NAMESPACE_SECURITY_STATE as SECURITY_STATE_NAMESPACE,
        NAMESPACE_SIGNED_PUBLIC_KEY as PUBLIC_KEY_NAMESPACE, SIGNING_NAMESPACE,
    },
    aead::ContentAlgorithm,
    cose, key,
};
use crate::protocol::{BitwardenAccountStateVerifyRequest, BitwardenKeyAlgorithm};

const SIGNING_SEED: [u8; 32] = [9; 32];
/// Bounds the encryption and signing work performed for one fuzz input.
const MAX_INPUT_BYTES: usize = 64 * 1024;
/// The longest encoded key the core accepts.
pub const MAX_ENCODED_KEY_BYTES: usize = key::MAX_ENCODED_KEY_BYTES;

static ACCOUNT: OnceLock<BitwardenAccountStateVerifyRequest> = OnceLock::new();

/// Pads a COSE key into the encoded form the core accepts.
///
/// # Panics
///
/// When the key is too long to pad.
#[must_use]
pub fn encode_cose_key(cose_key: &[u8]) -> Vec<u8> {
    key::encode_cose_key(cose_key)
        .expect("fuzz key must encode")
        .to_vec()
}

/// Removes the padding of an encoded key, if it is valid.
#[must_use]
pub fn unpadded_cose_key(encoded: &[u8]) -> Option<&[u8]> {
    super::unpadded_length(encoded)
        .ok()
        .map(|length| &encoded[..length])
}

/// An encoded key of `algorithm`: the 64-byte key 0x00..0x3f, or a COSE key
/// with the key ID 0x00..0x0f and the key 0x00..0x1f that may encrypt and
/// decrypt.
///
/// # Panics
///
/// When `algorithm` is unspecified.
#[must_use]
pub fn encoded_key(algorithm: BitwardenKeyAlgorithm) -> Vec<u8> {
    let algorithm = match algorithm {
        BitwardenKeyAlgorithm::Unspecified => panic!("a fuzz key needs an algorithm"),
        BitwardenKeyAlgorithm::Aes256CbcHmacSha256 => return (0_u8..64).collect(),
        BitwardenKeyAlgorithm::Xaes256Gcm => ContentAlgorithm::XAes256Gcm,
        BitwardenKeyAlgorithm::Xchacha20Poly1305 => ContentAlgorithm::XChaCha20Poly1305,
        BitwardenKeyAlgorithm::Aes256Gcm => ContentAlgorithm::Aes256Gcm,
    };
    let mut cose_key = CoseKeyBuilder::new_symmetric_key((0_u8..32).collect())
        .key_id((0_u8..16).collect())
        .add_key_op(KeyOperation::Encrypt)
        .add_key_op(KeyOperation::Decrypt)
        .build();
    cose_key.alg = Some(algorithm.to_cose());
    encode_cose_key(&cose_key.to_vec().expect("fuzz key must serialize"))
}

/// Builds five requests, each replacing one part of a valid account:
///
/// 1. `data` encrypted as the signing key, to reach COSE_Key parsing.
/// 2. `data` as the public-key COSE_Sign1 message.
/// 3. `data` as the security-state COSE_Sign1 message.
/// 4. `data` signed as the public-key document, to reach its CBOR parser.
/// 5. `data` signed as the security-state document, to reach its CBOR parser.
///
/// All other fields remain valid, so an earlier authentication check cannot
/// prevent the selected parser from seeing the input. Inputs are capped at
/// 64 KiB to bound the work of an iteration.
#[must_use]
pub fn bitwarden_account_state_requests(data: &[u8]) -> [BitwardenAccountStateVerifyRequest; 5] {
    let data = &data[..data.len().min(MAX_INPUT_BYTES)];
    let account = ACCOUNT.get_or_init(account);
    let mut requests = std::array::from_fn(|_| account.clone());
    requests[0].wrapped_signing_key = wrap_signing_key(&account.user_key, data);
    requests[1].signed_public_key = data.to_vec();
    requests[2].signed_security_state = data.to_vec();
    requests[3].signed_public_key = sign_document(PUBLIC_KEY_NAMESPACE, data);
    requests[4].signed_security_state = sign_document(SECURITY_STATE_NAMESPACE, data);
    requests
}

fn account() -> BitwardenAccountStateVerifyRequest {
    let user_key = encoded_key(BitwardenKeyAlgorithm::Xaes256Gcm);
    let request = BitwardenAccountStateVerifyRequest {
        wrapped_signing_key: wrap_signing_key(&user_key, &ed25519_signing_key()),
        signed_public_key: sign_document(PUBLIC_KEY_NAMESPACE, &public_key_document()),
        signed_security_state: sign_document(SECURITY_STATE_NAMESPACE, &security_state_document(2)),
        user_key,
    };
    super::account_state::verify(request.clone()).expect("fuzz account must verify");
    request
}

/// An Ed25519 signing key with the seed `[9; 32]` and the key ID `[7; 16]`,
/// as the official clients write it:
/// `{1: 1, 2: kid, 3: -8, 4: [1], -4: seed, -1: 6}`.
pub(super) fn ed25519_signing_key() -> Vec<u8> {
    let mut key = vec![0xa6, 0x01, 0x01, 0x02, 0x50];
    key.extend_from_slice(&[7; 16]);
    key.extend_from_slice(&[0x03, 0x27, 0x04, 0x81, 0x01, 0x23, 0x58, 0x20]);
    key.extend_from_slice(&SIGNING_SEED);
    key.extend_from_slice(&[0x20, 0x06]);
    key
}

/// Signs `data` with [`ed25519_signing_key`].
pub(super) fn ed25519_sign(data: &[u8]) -> Vec<u8> {
    SigningKey::from_bytes(&SIGNING_SEED)
        .sign(data)
        .to_bytes()
        .to_vec()
}

fn public_key_document() -> Vec<u8> {
    encode(Value::Map(vec![
        (Value::Text("algorithm".into()), Value::from(0)),
        (Value::Text("contentFormat".into()), Value::from(0)),
        (Value::Text("publicKey".into()), Value::Bytes(vec![0x30])),
    ]))
}

fn security_state_document(version: u64) -> Vec<u8> {
    encode(Value::Map(vec![(
        Value::Text("version".into()),
        Value::from(version),
    )]))
}

fn encode(value: Value) -> Vec<u8> {
    let mut bytes = Vec::new();
    coset::cbor::ser::into_writer(&value, &mut bytes).expect("fuzz document must serialize");
    bytes
}

/// Wraps `plaintext` as a signing key under the encoded `user_key`.
pub(super) fn wrap_signing_key(user_key: &[u8], plaintext: &[u8]) -> Vec<u8> {
    let key = key::parse(user_key).expect("fuzz user key must parse");
    cose::seal(
        key.algorithm(),
        key.key_id(),
        key.material(),
        HeaderBuilder::new()
            .content_format(CoapContentFormat::CoseKey)
            .build(),
        plaintext,
    )
    .expect("fuzz signing key must seal")
}

fn sign_document(namespace: i64, payload: &[u8]) -> Vec<u8> {
    sign(Algorithm::EdDSA, namespace, payload, ed25519_sign)
}

/// Signs `payload` for `namespace` in the shape of a signed account document.
pub(super) fn sign(
    algorithm: Algorithm,
    namespace: i64,
    payload: &[u8],
    signer: impl FnOnce(&[u8]) -> Vec<u8>,
) -> Vec<u8> {
    CoseSign1Builder::new()
        .protected(
            HeaderBuilder::new()
                .algorithm(algorithm)
                .key_id(vec![7; 16])
                .content_format(CoapContentFormat::Cbor)
                .value(SIGNING_NAMESPACE, Value::from(namespace))
                .build(),
        )
        .payload(payload.to_vec())
        .create_signature(&[], signer)
        .build()
        .to_vec()
        .expect("fuzz signature must serialize")
}

#[cfg(test)]
mod tests {
    use prost::Message;

    use super::*;
    use crate::{primitives::PrimitiveError, protocol::BitwardenAccountStateVerifyResult};

    #[test]
    fn each_parser_receives_valid_input_past_all_prior_authentication_checks() {
        let account = ACCOUNT.get_or_init(account);
        let inputs = [
            ed25519_signing_key(),
            account.signed_public_key.clone(),
            account.signed_security_state.clone(),
            public_key_document(),
            security_state_document(42),
        ];
        for (index, input) in inputs.iter().enumerate() {
            let request = bitwarden_account_state_requests(input)[index].clone();
            let result = super::super::account_state::verify(request)
                .expect("the selected input must reach its parser and verify");
            let result = BitwardenAccountStateVerifyResult::decode(result.as_slice()).unwrap();
            assert_eq!(result.public_key_spki, [0x30]);
            assert_eq!(result.security_version, if index == 4 { 42 } else { 2 });
        }
    }

    #[test]
    fn malformed_inner_inputs_fail_parsing_instead_of_authentication() {
        for request in bitwarden_account_state_requests(&[0xff]) {
            assert_eq!(
                super::super::account_state::verify(request),
                Err(PrimitiveError::InvalidArgument)
            );
        }
    }
}
