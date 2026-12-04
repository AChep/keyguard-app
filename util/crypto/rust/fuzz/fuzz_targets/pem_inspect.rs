#![no_main]

use base64ct::{Base64, Encoding};
use keyguard_crypto_core::{
    PROTOCOL_VERSION,
    protocol::{NativeRequest, PemInspectRequest, native_request},
};
use libfuzzer_sys::fuzz_target;
use prost::Message;

const LABELS: &[&str] = &[
    "CERTIFICATE",
    "TRUSTED CERTIFICATE",
    "X509 CERTIFICATE",
    "X.509 CERTIFICATE",
    "PUBLIC KEY",
    "RSA PUBLIC KEY",
    "PRIVATE KEY",
    "ENCRYPTED PRIVATE KEY",
    "RSA PRIVATE KEY",
    "EC PRIVATE KEY",
    "OPENSSH PRIVATE KEY",
    "CERTIFICATE REQUEST",
];

fuzz_target!(|data: &[u8]| {
    let max_blocks = data.first().map_or(0, |&b| u32::from(b & 0x07));
    inspect(data.to_vec(), max_blocks);

    // Wrap raw bytes inside a framed PEM block so every DER/ASN.1 inspector is
    // reachable without the fuzzer first guessing PEM markers and Base64.
    if let Some((&selector, body)) = data.split_first() {
        let label = LABELS[selector as usize % LABELS.len()];
        let pem = format!(
            "-----BEGIN {label}-----\n{}\n-----END {label}-----\n",
            Base64::encode_string(body),
        );
        inspect(pem.into_bytes(), 0);
    }
});

fn inspect(data: Vec<u8>, max_blocks: u32) {
    let request = NativeRequest {
        protocol_version: PROTOCOL_VERSION,
        operation: Some(native_request::Operation::PemInspect(PemInspectRequest {
            data,
            max_blocks,
        })),
    };
    let response = keyguard_crypto_core::call(&request.encode_to_vec());
    assert!(response.len() <= keyguard_crypto_core::MAX_CONTROL_ENVELOPE_BYTES);
}
