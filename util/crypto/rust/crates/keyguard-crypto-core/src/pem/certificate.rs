//! X.509 certificate PEM block inspection.

use keyguard_crypto_sensitive::x509::{self, X509CertificateInfo};

use crate::protocol::{PemCertificate, pem_block};

pub(super) fn inspect(der: &[u8]) -> Option<pem_block::Payload> {
    x509::inspect_certificate_der(der).ok().map(to_payload)
}

pub(super) fn inspect_trusted(der: &[u8]) -> Option<pem_block::Payload> {
    x509::inspect_trusted_certificate_der(der)
        .ok()
        .map(to_payload)
}

fn to_payload(info: X509CertificateInfo) -> pem_block::Payload {
    pem_block::Payload::Certificate(PemCertificate {
        subject: info.subject,
        subject_common_name: info.subject_common_name,
        issuer: info.issuer,
        issuer_common_name: info.issuer_common_name,
        not_before: info.not_before,
        not_after: info.not_after,
        serial_number: info.serial_number,
        sha256_fingerprint: info.sha256_fingerprint,
        key_type: info.key_type,
        signature_algorithm: info.signature_algorithm,
        version: info.version,
        is_ca: info.is_ca,
    })
}
