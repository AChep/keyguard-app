//! Helpers shared by native crypto tests.

use std::sync::{Mutex, MutexGuard};

use aws_lc_rs::hkdf;
use prost::Message;

use crate::{
    PROTOCOL_VERSION, call,
    protocol::{self, NativeRequest, NativeResponse, native_request, native_response},
};

pub(crate) use crate::hex::fixture as hex;

/// Even a rejected verifier open can briefly hold a process-wide worker permit.
pub(crate) fn verifier_worker_test_guard() -> MutexGuard<'static, ()> {
    static LOCK: Mutex<()> = Mutex::new(());
    LOCK.lock()
        .unwrap_or_else(std::sync::PoisonError::into_inner)
}

/// The value of `name=hex` in a fixture of such lines.
pub(crate) fn fixture(text: &str, name: &str) -> Vec<u8> {
    let prefix = format!("{name}=");
    hex(text
        .lines()
        .find_map(|line| line.strip_prefix(&prefix))
        .unwrap_or_else(|| panic!("fixture field {name} must exist")))
}

/// An output length for `aws_lc_rs::hkdf`.
pub(crate) struct HkdfLength(pub(crate) usize);

impl hkdf::KeyType for HkdfLength {
    fn len(&self) -> usize {
        self.0
    }
}

fn encode(operation: native_request::Operation) -> Vec<u8> {
    NativeRequest {
        protocol_version: PROTOCOL_VERSION,
        operation: Some(operation),
    }
    .encode_to_vec()
}

fn decode(response: &[u8]) -> NativeResponse {
    NativeResponse::decode(response).expect("native response must decode")
}

/// Runs `operation` through the dispatcher.
pub(crate) fn invoke(operation: native_request::Operation) -> NativeResponse {
    decode(&call(&encode(operation)))
}

/// Runs `operation` through the dispatcher, counting from zero the requests
/// whose secrets are erased when they are dropped.
pub(crate) fn invoke_counting_erasure(operation: native_request::Operation) -> NativeResponse {
    let encoded = encode(operation);
    protocol::reset_zeroized_secret_request_drops();
    decode(&call(&encoded))
}

/// The status code and operation name of a response.
pub(crate) fn status(response: &NativeResponse) -> (i32, &str) {
    let status = response.status.as_ref().expect("status");
    (status.code, status.operation.as_str())
}

/// The bytes a successful response carries.
pub(crate) fn bytes_value(response: NativeResponse) -> Vec<u8> {
    match response.result {
        Some(native_response::Result::BytesValue(bytes)) => bytes,
        _ => panic!("response must carry bytes"),
    }
}
