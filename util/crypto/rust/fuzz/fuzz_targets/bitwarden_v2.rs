#![cfg_attr(not(test), no_main)]

use keyguard_crypto_core::{
    MAX_CONTROL_ENVELOPE_BYTES, PROTOCOL_VERSION,
    fuzzing::{
        MAX_ENCODED_KEY_BYTES, bitwarden_account_state_requests, encoded_key,
        unpadded_cose_key as core_unpadded_cose_key,
    },
    protocol::{
        BitwardenAccountStateVerifyRequest, BitwardenContentFormat, BitwardenDataEnvelopeNamespace,
        BitwardenDataEnvelopeOpenRequest, BitwardenDataEnvelopeOpenResult,
        BitwardenDataEnvelopeSealRequest, BitwardenDataEnvelopeSealResult,
        BitwardenEncStringOpenRequest, BitwardenEncStringOpenResult, BitwardenEncStringSealRequest,
        BitwardenEncStringSealResult, BitwardenKeyAlgorithm, BitwardenKeyInspectRequest,
        NativeErrorCode, NativeRequest, NativeResponse, native_request::Operation, native_response,
    },
};
#[cfg(not(test))]
use libfuzzer_sys::fuzz_target;
use prost::Message;

#[cfg(not(test))]
fuzz_target!(|data: &[u8]| run(data));

fn run(data: &[u8]) {
    // The input as a key and a message reaches the COSE_Key and COSE_Encrypt0
    // parsers of every operation with arbitrary bytes.
    let split = data.len().min(MAX_ENCODED_KEY_BYTES);
    let (key, message) = data.split_at(split);
    call(Operation::BitwardenKeyInspect(BitwardenKeyInspectRequest {
        key: key.to_vec(),
    }));
    call(Operation::BitwardenEncStringOpen(
        BitwardenEncStringOpenRequest {
            key: key.to_vec(),
            cose_encrypt0: message.to_vec(),
        },
    ));
    call(Operation::BitwardenDataEnvelopeOpen(
        BitwardenDataEnvelopeOpenRequest {
            content_encryption_key: key.to_vec(),
            cose_encrypt0: message.to_vec(),
            expected_namespace: BitwardenDataEnvelopeNamespace::VaultItem as i32,
        },
    ));

    // The input as a message under a valid key of every algorithm gets past
    // key parsing into the header checks and the ciphers.
    for key in [
        encoded_key(BitwardenKeyAlgorithm::Aes256CbcHmacSha256),
        encoded_key(BitwardenKeyAlgorithm::Xaes256Gcm),
        encoded_key(BitwardenKeyAlgorithm::Xchacha20Poly1305),
        encoded_key(BitwardenKeyAlgorithm::Aes256Gcm),
    ] {
        call(Operation::BitwardenEncStringOpen(
            BitwardenEncStringOpenRequest {
                key: key.clone(),
                cose_encrypt0: data.to_vec(),
            },
        ));
        call(Operation::BitwardenDataEnvelopeOpen(
            BitwardenDataEnvelopeOpenRequest {
                content_encryption_key: key,
                cose_encrypt0: data.to_vec(),
                expected_namespace: BitwardenDataEnvelopeNamespace::VaultItem as i32,
            },
        ));
    }

    // Arbitrary wire bytes still exercise rejection at the outer boundary.
    let third = data.len() / 3;
    call(Operation::BitwardenAccountStateVerify(
        BitwardenAccountStateVerifyRequest {
            user_key: encoded_key(BitwardenKeyAlgorithm::Xaes256Gcm),
            wrapped_signing_key: data[..third].to_vec(),
            signed_public_key: data[third..2 * third].to_vec(),
            signed_security_state: data[2 * third..].to_vec(),
        },
    ));

    // Authenticate one arbitrary part at a time, keeping the preceding parts
    // valid, to reach the signing key, both COSE_Sign1 and both CBOR parsers.
    for request in bitwarden_account_state_requests(data) {
        call(Operation::BitwardenAccountStateVerify(request));
    }

    // Whatever seals must open again to the same plaintext.
    let xaes_key = encoded_key(BitwardenKeyAlgorithm::Xaes256Gcm);
    let content_format = data.first().map_or(0, |byte| i32::from(byte % 8));
    if let Some(sealed) = call(Operation::BitwardenEncStringSeal(
        BitwardenEncStringSealRequest {
            key: xaes_key.clone(),
            plaintext: data.to_vec(),
            content_format,
        },
    )) {
        let sealed = BitwardenEncStringSealResult::decode(sealed.as_slice())
            .expect("seal result must decode");
        let opened = call(Operation::BitwardenEncStringOpen(
            BitwardenEncStringOpenRequest {
                key: xaes_key,
                cose_encrypt0: sealed.cose_encrypt0.clone(),
            },
        ))
        .expect("a sealed EncString must open");
        let opened = BitwardenEncStringOpenResult::decode(opened.as_slice())
            .expect("open result must decode");
        if content_format == BitwardenContentFormat::SymmetricKey as i32 && data.len() > 64 {
            // A wrapped COSE key travels without padding. Opening reapplies
            // the minimum padding, which may differ from the accepted input.
            assert_eq!(
                unpadded_cose_key(&opened.plaintext),
                unpadded_cose_key(data)
            );
        } else {
            assert_eq!(opened.plaintext, data);
        }
        assert_eq!(opened.content_format, content_format);
        assert_ne!(
            content_format,
            BitwardenContentFormat::Unspecified as i32,
            "an unspecified content format must not seal"
        );
    }

    if let Some(sealed) = call(Operation::BitwardenDataEnvelopeSeal(
        BitwardenDataEnvelopeSealRequest {
            cbor: data.to_vec(),
            namespace: BitwardenDataEnvelopeNamespace::VaultItem as i32,
        },
    )) {
        let sealed = BitwardenDataEnvelopeSealResult::decode(sealed.as_slice())
            .expect("seal result must decode");
        let opened = call(Operation::BitwardenDataEnvelopeOpen(
            BitwardenDataEnvelopeOpenRequest {
                content_encryption_key: sealed.content_encryption_key.clone(),
                cose_encrypt0: sealed.cose_encrypt0.clone(),
                expected_namespace: BitwardenDataEnvelopeNamespace::VaultItem as i32,
            },
        ))
        .expect("a sealed DataEnvelope must open");
        let opened = BitwardenDataEnvelopeOpenResult::decode(opened.as_slice())
            .expect("open result must decode");
        assert_eq!(opened.cbor, data);
    }
}

/// Returns the COSE bytes of an encoded key accepted by a successful seal/open.
fn unpadded_cose_key(encoded: &[u8]) -> &[u8] {
    assert!(
        encoded.len() > 64,
        "a COSE key must remain padded past 64 bytes"
    );
    let key = core_unpadded_cose_key(encoded).expect("an accepted COSE key must be padded");
    assert!(!key.is_empty());
    key
}

/// Dispatches one operation; returns its result when it succeeded.
fn call(operation: Operation) -> Option<Vec<u8>> {
    let request = NativeRequest {
        protocol_version: PROTOCOL_VERSION,
        operation: Some(operation),
    }
    .encode_to_vec();
    if request.len() > MAX_CONTROL_ENVELOPE_BYTES {
        return None;
    }
    let response = keyguard_crypto_core::call(&request);
    assert!(response.len() <= MAX_CONTROL_ENVELOPE_BYTES);
    let response = NativeResponse::decode(response.as_slice()).expect("response must decode");
    let code = response.status.expect("response must carry a status").code;
    assert_ne!(
        code,
        NativeErrorCode::Panic as i32,
        "no input may panic the core"
    );
    assert_ne!(
        code,
        NativeErrorCode::Internal as i32,
        "no input may break an invariant of the core"
    );
    match response.result {
        Some(native_response::Result::BytesValue(bytes)) if code == NativeErrorCode::Ok as i32 => {
            Some(bytes)
        }
        _ => None,
    }
}

#[cfg(test)]
mod tests {
    use super::run;

    #[test]
    fn accepts_a_wrapped_cose_key_with_nonminimal_padding() {
        // A 62-byte XAES key without key_ops, padded by four instead of three.
        // Its first byte also selects the symmetric-key content format.
        let mut key = vec![0xa4, 0x01, 0x04, 0x02, 0x50];
        key.extend(0_u8..16);
        key.extend_from_slice(&[0x03, 0x3a, 0x00, 0x01, 0x11, 0x79, 0x20, 0x58, 0x20]);
        key.extend(0_u8..32);
        key.extend_from_slice(&[4; 4]);
        run(&key);
    }
}
