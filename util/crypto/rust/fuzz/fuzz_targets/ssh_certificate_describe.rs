#![no_main]

use base64ct::{Base64, Encoding};
use keyguard_crypto_core::{
    PROTOCOL_VERSION,
    protocol::{NativeRequest, SshCertificateDescribeRequest, native_request},
};
use libfuzzer_sys::fuzz_target;
use prost::Message;

fuzz_target!(|data: &[u8]| {
    describe(String::from_utf8_lossy(data).into_owned(), None);

    // Wrap the input as a certificate blob, so the wire parser is reachable
    // without first guessing a well-formed OpenSSH line.
    // Bit 1 supplies a public key; the other bits choose the algorithm.
    let selector = data.first().copied().unwrap_or_default();
    let body = data.get(1..).unwrap_or_default();
    let algorithm = [
        "ssh-ed25519-cert-v01@openssh.com",
        "ssh-rsa-cert-v01@openssh.com",
        "ssh-mldsa44-ed25519-cert",
        "ecdsa-sha2-nistp256-cert-v01@openssh.com",
        "ecdsa-sha2-nistp384-cert-v01@openssh.com",
        "ecdsa-sha2-nistp521-cert-v01@openssh.com",
    ][usize::from((selector & 1) | ((selector >> 1) & !1)) % 6];
    let mut blob = Vec::with_capacity(4 + algorithm.len() + body.len());
    blob.extend_from_slice(&(algorithm.len() as u32).to_be_bytes());
    blob.extend_from_slice(algorithm.as_bytes());
    blob.extend_from_slice(body);
    let certificate = format!("{algorithm} {}", Base64::encode_string(&blob));
    let public_key = (selector & 2 != 0).then(|| match algorithm {
        // A composite key line over the certificate's own subject bytes, so
        // the match and the composite subject validation are reachable.
        "ssh-mldsa44-ed25519-cert" => composite_public_key(body),
        // An ECDSA key line over the certified curve and point, so the
        // match and the point validation are reachable.
        _ => match algorithm.strip_suffix("-cert-v01@openssh.com") {
            Some(key) if key.starts_with("ecdsa-") => ecdsa_public_key(key, body),
            _ => String::from_utf8_lossy(body).into_owned(),
        },
    });
    describe(certificate, public_key);
});

/// An `ssh-mldsa44-ed25519` public key line whose key bytes are the
/// certificate subject: the second SSH string of `body`, after the nonce, or
/// `body` itself when it holds no such string.
fn composite_public_key(body: &[u8]) -> String {
    const ALGORITHM: &str = "ssh-mldsa44-ed25519";
    let key = ssh_string(body)
        .and_then(|(_nonce, rest)| ssh_string(rest))
        .map_or(body, |(key, _rest)| key);
    let mut blob = Vec::with_capacity(8 + ALGORITHM.len() + key.len());
    for field in [ALGORITHM.as_bytes(), key] {
        blob.extend_from_slice(&(field.len() as u32).to_be_bytes());
        blob.extend_from_slice(field);
    }
    format!("{ALGORITHM} {}", Base64::encode_string(&blob))
}

/// An ECDSA public key line whose curve and point are the certificate
/// subject: the second and third SSH strings of `body`, after the nonce, or
/// `body` itself as the point when it holds no such strings.
fn ecdsa_public_key(algorithm: &str, body: &[u8]) -> String {
    let curve = algorithm.strip_prefix("ecdsa-sha2-").unwrap_or_default();
    let subject = ssh_string(body)
        .and_then(|(_nonce, rest)| ssh_string(rest))
        .and_then(|(curve, rest)| Some((curve, ssh_string(rest)?.0)));
    let (curve, point) = subject.unwrap_or((curve.as_bytes(), body));
    let mut blob = Vec::with_capacity(12 + algorithm.len() + curve.len() + point.len());
    for field in [algorithm.as_bytes(), curve, point] {
        blob.extend_from_slice(&(field.len() as u32).to_be_bytes());
        blob.extend_from_slice(field);
    }
    format!("{algorithm} {}", Base64::encode_string(&blob))
}

/// The leading SSH string of `bytes` and what follows it.
fn ssh_string(bytes: &[u8]) -> Option<(&[u8], &[u8])> {
    let (length, rest) = bytes.split_first_chunk::<4>()?;
    let length = usize::try_from(u32::from_be_bytes(*length)).ok()?;
    rest.split_at_checked(length)
}

fn describe(certificate_openssh: String, public_key_openssh: Option<String>) {
    let request = NativeRequest {
        protocol_version: PROTOCOL_VERSION,
        operation: Some(native_request::Operation::SshCertificateDescribe(
            SshCertificateDescribeRequest {
                certificate_openssh,
                public_key_openssh,
            },
        )),
    };
    let response = keyguard_crypto_core::call(&request.encode_to_vec());
    assert!(response.len() <= keyguard_crypto_core::MAX_CONTROL_ENVELOPE_BYTES);
}
