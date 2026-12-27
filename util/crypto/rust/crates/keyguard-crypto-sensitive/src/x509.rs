//! Bounded X.509 certificate metadata inspection via AWS-LC.
//!
//! Shared between PKCS#12 client-identity import and PEM attachment inspection
//! so distinguished names, validity timestamps, serial numbers, fingerprints,
//! and key descriptions stay consistent across every surface.

use std::{ffi::CStr, ptr, slice};

use aws_lc_sys as lc;

/// The largest DER-encoded X.509 certificate accepted for inspection.
pub const MAX_CERTIFICATE_DER_BYTES: usize = 1024 * 1024;
/// Largest serial number copied into [`X509CertificateInfo::serial_number`].
/// RFC 5280 caps serial numbers at 20 octets; anything above 64 bytes is omitted
/// so hostile certificates cannot blow up hex formatting on low-memory devices.
const MAX_SERIAL_NUMBER_BYTES: usize = 64;
/// Maximum byte length for formatted distinguished names (`subject` / `issuer`).
const MAX_DISTINGUISHED_NAME_BYTES: usize = 1024;
/// Maximum byte length for short certificate metadata strings (CN, algorithm, key type).
const MAX_SHORT_FIELD_BYTES: usize = 256;

/// Failure from inspecting a DER-encoded X.509 certificate.
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum X509InspectError {
    /// The input is empty, exceeds [`MAX_CERTIFICATE_DER_BYTES`], is malformed,
    /// or contains trailing bytes after the certificate structure.
    Invalid,
}

/// Public metadata extracted from a single X.509 certificate.
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct X509CertificateInfo {
    /// Certificate subject as an RFC 2253 distinguished name.
    pub subject: String,
    /// Most specific subject common name, or empty when absent.
    pub subject_common_name: String,
    /// Certificate issuer as an RFC 2253 distinguished name.
    pub issuer: String,
    /// Most specific issuer common name, or empty when absent.
    pub issuer_common_name: String,
    /// Start of the validity period in Unix seconds.
    pub not_before: i64,
    /// End of the validity period in Unix seconds.
    pub not_after: i64,
    /// Big-endian serial number magnitude.
    pub serial_number: Vec<u8>,
    /// SHA-256 digest of the DER-encoded certificate.
    pub sha256_fingerprint: Vec<u8>,
    /// Key algorithm and size, e.g. `RSA 2048`, `EC P-256`, or `Ed25519`; empty if unknown.
    pub key_type: String,
    /// Signature algorithm short name (e.g. `sha256WithRSAEncryption`); empty if unknown.
    pub signature_algorithm: String,
    /// 1-based X.509 version number (`1`, `2`, or `3`).
    pub version: u32,
    /// Whether the certificate's Basic Constraints extension sets `cA = true`.
    pub is_ca: bool,
}

struct ErrorQueueGuard;
impl Drop for ErrorQueueGuard {
    fn drop(&mut self) {
        // SAFETY: clears the calling thread's AWS-LC error queue with no borrowed pointers.
        unsafe { lc::ERR_clear_error() };
    }
}

struct OwnedCertificate(*mut lc::X509);
impl Drop for OwnedCertificate {
    fn drop(&mut self) {
        // SAFETY: this guard uniquely owns the X509 allocation returned by d2i_X509*.
        unsafe { lc::X509_free(self.0) };
    }
}

struct OwnedKey(*mut lc::EVP_PKEY);
impl Drop for OwnedKey {
    fn drop(&mut self) {
        // SAFETY: this guard uniquely owns the EVP_PKEY returned by X509_get_pubkey.
        unsafe { lc::EVP_PKEY_free(self.0) };
    }
}

struct MemoryBio(*mut lc::BIO);
impl Drop for MemoryBio {
    fn drop(&mut self) {
        // SAFETY: this guard uniquely owns the memory BIO.
        unsafe { lc::BIO_free(self.0) };
    }
}

struct OwnedBasicConstraints(*mut lc::BASIC_CONSTRAINTS);
impl Drop for OwnedBasicConstraints {
    fn drop(&mut self) {
        if !self.0.is_null() {
            // SAFETY: this guard uniquely owns the BASIC_CONSTRAINTS returned by X509_get_ext_d2i.
            unsafe { lc::BASIC_CONSTRAINTS_free(self.0) };
        }
    }
}

/// Inspects a single DER-encoded X.509 certificate and returns its public metadata.
///
/// Trailing bytes after the DER `Certificate` structure are rejected.
pub fn inspect_certificate_der(der: &[u8]) -> Result<X509CertificateInfo, X509InspectError> {
    inspect_der(der, false)
}

/// Inspects a DER-encoded OpenSSL `TRUSTED CERTIFICATE` (an X.509 certificate
/// optionally followed by `X509_CERT_AUX` trust attributes).
///
/// Trailing bytes after the auxiliary structure are rejected.
pub fn inspect_trusted_certificate_der(
    der: &[u8],
) -> Result<X509CertificateInfo, X509InspectError> {
    inspect_der(der, true)
}

fn inspect_der(der: &[u8], allow_aux: bool) -> Result<X509CertificateInfo, X509InspectError> {
    if der.is_empty() || der.len() > MAX_CERTIFICATE_DER_BYTES {
        return Err(X509InspectError::Invalid);
    }
    lc::init();
    let _error_guard = ErrorQueueGuard;
    // SAFETY: `der` is a live, bounded byte slice. `d2i_X509` / `d2i_X509_AUX`
    // advance `cursor` within `der`; `OwnedCertificate` frees the parsed `X509`
    // and `ErrorQueueGuard` clears the thread-local error queue on every exit.
    unsafe {
        lc::ERR_clear_error();
        let d2i = if allow_aux {
            lc::d2i_X509_AUX
        } else {
            lc::d2i_X509
        };
        let mut cursor = der.as_ptr();
        let cert = OwnedCertificate(d2i(
            ptr::null_mut(),
            &mut cursor,
            der.len() as std::os::raw::c_long,
        ));
        if cert.0.is_null() {
            return Err(X509InspectError::Invalid);
        }
        let consumed = cursor.offset_from(der.as_ptr());
        if consumed < 0 || consumed as usize != der.len() {
            return Err(X509InspectError::Invalid);
        }
        extract_certificate_info(cert.0)
    }
}

/// Extracts public metadata from a borrowed live `X509` certificate pointer.
///
/// # Safety
/// `cert` must be a non-null, valid `X509` pointer for the duration of the call.
/// Callers must hold an [`ErrorQueueGuard`] so AWS-LC's thread-local error queue
/// is cleared on exit.
unsafe fn extract_certificate_info(
    cert: *mut lc::X509,
) -> Result<X509CertificateInfo, X509InspectError> {
    // SAFETY: caller guarantees `cert` is live and non-null. Borrowed sub-objects
    // live as long as `cert`; owned allocations (`OwnedKey`) are freed via RAII.
    unsafe {
        let subject_name = lc::X509_get_subject_name(cert);
        let issuer_name = lc::X509_get_issuer_name(cert);
        let subject = sanitize_display_text(&name(subject_name)?, MAX_DISTINGUISHED_NAME_BYTES);
        let subject_common_name = short_field(common_name(subject_name));
        let issuer = sanitize_display_text(&name(issuer_name)?, MAX_DISTINGUISHED_NAME_BYTES);
        let issuer_common_name = short_field(common_name(issuer_name));

        let mut not_before = 0;
        let mut not_after = 0;
        if lc::ASN1_TIME_to_posix(lc::X509_get0_notBefore(cert), &mut not_before) != 1
            || lc::ASN1_TIME_to_posix(lc::X509_get0_notAfter(cert), &mut not_after) != 1
        {
            return Err(X509InspectError::Invalid);
        }

        let serial = lc::X509_get0_serialNumber(cert);
        let raw_serial = asn1_bytes(serial);
        let serial_number = if raw_serial.len() <= MAX_SERIAL_NUMBER_BYTES {
            raw_serial.to_vec()
        } else {
            Vec::new()
        };

        let mut fingerprint = [0u8; lc::EVP_MAX_MD_SIZE as usize];
        let mut fingerprint_len = 0;
        if lc::X509_digest(
            cert,
            lc::EVP_sha256(),
            fingerprint.as_mut_ptr(),
            &mut fingerprint_len,
        ) != 1
        {
            return Err(X509InspectError::Invalid);
        }
        let sha256_fingerprint = fingerprint[..fingerprint_len as usize].to_vec();

        let pubkey = OwnedKey(lc::X509_get_pubkey(cert));
        let key_type = short_field((!pubkey.0.is_null()).then(|| key_type(pubkey.0)));

        let sig_nid = lc::X509_get_signature_nid(cert);
        let short_name = if sig_nid == lc::NID_undef {
            ptr::null()
        } else {
            lc::OBJ_nid2sn(sig_nid)
        };
        let signature_algorithm = short_field(
            (!short_name.is_null())
                .then(|| CStr::from_ptr(short_name).to_string_lossy().into_owned()),
        );

        let raw_version = lc::X509_get_version(cert);
        let version = u32::try_from(raw_version)
            .ok()
            .and_then(|v| v.checked_add(1))
            .unwrap_or(0);

        // Read Basic Constraints directly rather than relying on `X509_check_ca`,
        // which treats self-issued v1 certificates as CAs and clears the CA flag
        // when Key Usage omits `keyCertSign`. Duplicate or malformed Basic
        // Constraints extensions fail certificate inspection.
        let is_ca = is_basic_constraints_ca(cert)?;

        Ok(X509CertificateInfo {
            subject,
            subject_common_name,
            issuer,
            issuer_common_name,
            not_before,
            not_after,
            serial_number,
            sha256_fingerprint,
            key_type,
            signature_algorithm,
            version,
            is_ca,
        })
    }
}

/// Formats an `X509_NAME` as RFC 2253, keeping UTF-8 instead of escaping it.
///
/// # Safety
/// `x509_name` must be a valid `X509_NAME` pointer for the duration of the call.
pub(crate) unsafe fn name(x509_name: *const lc::X509_NAME) -> Result<String, X509InspectError> {
    if x509_name.is_null() {
        return Err(X509InspectError::Invalid);
    }
    // SAFETY: caller guarantees `x509_name` is live. The memory BIO owns the
    // printed text until the guard frees it after we copy it.
    unsafe {
        let bio = MemoryBio(lc::BIO_new(lc::BIO_s_mem()));
        if bio.0.is_null() {
            return Err(X509InspectError::Invalid);
        }
        let flags = (lc::XN_FLAG_RFC2253 & !lc::ASN1_STRFLGS_ESC_MSB) as _;
        if lc::X509_NAME_print_ex(bio.0, x509_name, 0, flags) < 0 {
            return Err(X509InspectError::Invalid);
        }
        let mut contents = ptr::null();
        let mut length = 0;
        if lc::BIO_mem_contents(bio.0, &mut contents, &mut length) != 1 {
            return Err(X509InspectError::Invalid);
        }
        if length == 0 {
            return Ok(String::new());
        }
        Ok(String::from_utf8_lossy(slice::from_raw_parts(contents, length)).into_owned())
    }
}

/// Returns the most specific common name in `x509_name`, if any.
///
/// # Safety
/// `x509_name` must be a valid `X509_NAME` pointer (or null) for the duration of the call.
pub(crate) unsafe fn common_name(x509_name: *const lc::X509_NAME) -> Option<String> {
    if x509_name.is_null() {
        return None;
    }
    // SAFETY: caller guarantees `x509_name` is live. Entries and their data
    // are borrowed; the UTF-8 copy is owned and released here.
    unsafe {
        let mut index = -1;
        let mut last = -1;
        loop {
            index = lc::X509_NAME_get_index_by_NID(x509_name, lc::NID_commonName, index);
            if index < 0 {
                break;
            }
            last = index;
        }
        if last < 0 {
            return None;
        }
        let data = lc::X509_NAME_ENTRY_get_data(lc::X509_NAME_get_entry(x509_name, last));
        let mut utf8 = ptr::null_mut();
        let length = lc::ASN1_STRING_to_UTF8(&mut utf8, data);
        if length < 0 || utf8.is_null() {
            return None;
        }
        let result = String::from_utf8_lossy(slice::from_raw_parts(utf8, length as usize))
            .trim()
            .to_owned();
        lc::OPENSSL_free(utf8.cast());
        Some(result).filter(|it| !it.is_empty())
    }
}

/// Borrows the content bytes of an ASN.1 string.
///
/// # Safety
/// `value` must be null or a live ASN.1 string that outlives the result.
pub(crate) unsafe fn asn1_bytes<'a>(value: *const lc::ASN1_STRING) -> &'a [u8] {
    // SAFETY: guaranteed by the caller.
    unsafe {
        if value.is_null() {
            return &[];
        }
        let data = lc::ASN1_STRING_get0_data(value);
        let length = lc::ASN1_STRING_length(value);
        if data.is_null() || length <= 0 {
            return &[];
        }
        slice::from_raw_parts(data, length as usize)
    }
}

/// Describes a key as its algorithm and size, e.g. `RSA 2048` or `EC P-256`,
/// or returns an empty string for an algorithm without a known name.
///
/// # Safety
/// `key` must be a non-null, valid `EVP_PKEY` pointer for the duration of the call.
pub(crate) unsafe fn key_type(key: *const lc::EVP_PKEY) -> String {
    // SAFETY: callers pass a live key. Curve names are static strings.
    unsafe {
        match lc::EVP_PKEY_id(key) {
            lc::EVP_PKEY_RSA => format!("RSA {}", lc::EVP_PKEY_bits(key)),
            lc::EVP_PKEY_EC => {
                let group = lc::EC_KEY_get0_group(lc::EVP_PKEY_get0_EC_KEY(key));
                let curve = if group.is_null() {
                    ptr::null()
                } else {
                    lc::EC_curve_nid2nist(lc::EC_GROUP_get_curve_name(group))
                };
                if curve.is_null() {
                    format!("EC {}", lc::EVP_PKEY_bits(key))
                } else {
                    format!("EC {}", CStr::from_ptr(curve).to_string_lossy())
                }
            }
            lc::EVP_PKEY_ED25519 => "Ed25519".to_owned(),
            lc::EVP_PKEY_ED448 => "Ed448".to_owned(),
            _ => String::new(),
        }
    }
}

/// Returns whether the certificate's Basic Constraints extension sets `cA = true`.
///
/// Returns `Ok(false)` when Basic Constraints is absent or sets `cA = false`,
/// and `Err(X509InspectError::Invalid)` when the extension is duplicated or
/// cannot be decoded.
///
/// # Safety
/// `cert` must be a non-null, valid `X509` pointer for the duration of the call.
unsafe fn is_basic_constraints_ca(cert: *const lc::X509) -> Result<bool, X509InspectError> {
    let mut critical: std::os::raw::c_int = -1;
    // SAFETY: `cert` is guaranteed live by the caller; `OwnedBasicConstraints`
    // frees any non-null struct returned by `X509_get_ext_d2i`.
    let raw = unsafe {
        lc::X509_get_ext_d2i(
            cert,
            lc::NID_basic_constraints,
            &mut critical,
            ptr::null_mut(),
        )
        .cast::<lc::BASIC_CONSTRAINTS>()
    };
    let bc = OwnedBasicConstraints(raw);
    if bc.0.is_null() {
        // AWS-LC sets `critical = -1` when the extension is absent, and `-2`
        // (duplicate) or `0`/`1` (decode error) when present but invalid.
        return if critical == -1 {
            Ok(false)
        } else {
            Err(X509InspectError::Invalid)
        };
    }
    // SAFETY: `bc.0` is non-null and uniquely owned until `bc` drops.
    Ok(unsafe { (*bc.0).ca != 0 })
}

/// Bounds and sanitizes an optional short metadata string, or returns empty.
fn short_field(value: Option<String>) -> String {
    value
        .map(|value| sanitize_display_text(&value, MAX_SHORT_FIELD_BYTES))
        .unwrap_or_default()
}

fn is_unsafe_format_char(ch: char) -> bool {
    matches!(
        ch,
        '\u{061C}'
            | '\u{200B}'..='\u{200F}'
            | '\u{202A}'..='\u{202E}'
            | '\u{2060}'..='\u{206F}'
            | '\u{FEFF}'
            | '\u{FFF9}'..='\u{FFFB}'
            | '\u{E0000}'..='\u{E007F}'
    )
}

/// Strips Unicode bidi/format characters, normalizes control characters to
/// spaces, trims surrounding whitespace, and truncates to `max_bytes` UTF-8 bytes.
fn sanitize_display_text(value: &str, max_bytes: usize) -> String {
    let mut cleaned = String::with_capacity(value.len().min(max_bytes + '…'.len_utf8()));
    for ch in value.chars() {
        if is_unsafe_format_char(ch) {
            continue;
        }
        let ch = if ch.is_control() { ' ' } else { ch };
        if cleaned.len() + ch.len_utf8() > max_bytes {
            let trimmed_len = cleaned.trim_end().len();
            cleaned.truncate(trimmed_len);
            cleaned.push('…');
            return cleaned;
        }
        cleaned.push(ch);
    }
    cleaned.trim().to_owned()
}

#[cfg(test)]
mod tests {
    use super::*;

    const VALID_EC_CA_DER: &[u8] = &[
        0x30, 0x82, 0x01, 0x6b, 0x30, 0x82, 0x01, 0x10, 0xa0, 0x03, 0x02, 0x01, 0x02, 0x02, 0x14,
        0x26, 0x99, 0x05, 0xf7, 0x88, 0x62, 0x91, 0xd7, 0xf3, 0x95, 0xdd, 0xa9, 0xfa, 0x80, 0x1d,
        0xe4, 0x61, 0x1a, 0x72, 0x71, 0x30, 0x0a, 0x06, 0x08, 0x2a, 0x86, 0x48, 0xce, 0x3d, 0x04,
        0x03, 0x02, 0x30, 0x1b, 0x31, 0x19, 0x30, 0x17, 0x06, 0x03, 0x55, 0x04, 0x03, 0x0c, 0x10,
        0x4b, 0x65, 0x79, 0x67, 0x75, 0x61, 0x72, 0x64, 0x20, 0x54, 0x65, 0x73, 0x74, 0x20, 0x43,
        0x41, 0x30, 0x1e, 0x17, 0x0d, 0x32, 0x36, 0x31, 0x31, 0x30, 0x32, 0x30, 0x35, 0x35, 0x38,
        0x32, 0x35, 0x5a, 0x17, 0x0d, 0x33, 0x36, 0x31, 0x30, 0x33, 0x30, 0x30, 0x35, 0x35, 0x38,
        0x32, 0x35, 0x5a, 0x30, 0x1b, 0x31, 0x19, 0x30, 0x17, 0x06, 0x03, 0x55, 0x04, 0x03, 0x0c,
        0x10, 0x4b, 0x65, 0x79, 0x67, 0x75, 0x61, 0x72, 0x64, 0x20, 0x54, 0x65, 0x73, 0x74, 0x20,
        0x43, 0x41, 0x30, 0x59, 0x30, 0x13, 0x06, 0x07, 0x2a, 0x86, 0x48, 0xce, 0x3d, 0x02, 0x01,
        0x06, 0x08, 0x2a, 0x86, 0x48, 0xce, 0x3d, 0x03, 0x01, 0x07, 0x03, 0x42, 0x00, 0x04, 0x18,
        0xb3, 0x92, 0xc3, 0x27, 0xd9, 0x4f, 0x39, 0xe2, 0x0d, 0x9f, 0xc3, 0xd5, 0xc5, 0x6c, 0x2c,
        0xec, 0xfa, 0x8e, 0x4d, 0xfd, 0x4a, 0xe9, 0x89, 0x1e, 0x57, 0x83, 0x5f, 0xd9, 0x6b, 0x51,
        0xba, 0x30, 0x38, 0xdd, 0xcc, 0x2b, 0x10, 0x1f, 0xb9, 0xbe, 0x23, 0xa3, 0x2d, 0xaf, 0x38,
        0xb0, 0xa4, 0x30, 0xaf, 0x16, 0x42, 0x25, 0x1c, 0xb6, 0xd5, 0x62, 0x00, 0x66, 0x12, 0x45,
        0x38, 0x1a, 0x30, 0xa3, 0x32, 0x30, 0x30, 0x30, 0x1d, 0x06, 0x03, 0x55, 0x1d, 0x0e, 0x04,
        0x16, 0x04, 0x14, 0x45, 0xe6, 0xf4, 0x9a, 0x95, 0x26, 0x4d, 0x1e, 0x3c, 0x78, 0xfe, 0x44,
        0x47, 0x83, 0x56, 0x56, 0x72, 0x67, 0x20, 0x5d, 0x30, 0x0f, 0x06, 0x03, 0x55, 0x1d, 0x13,
        0x01, 0x01, 0xff, 0x04, 0x05, 0x30, 0x03, 0x01, 0x01, 0xff, 0x30, 0x0a, 0x06, 0x08, 0x2a,
        0x86, 0x48, 0xce, 0x3d, 0x04, 0x03, 0x02, 0x03, 0x49, 0x00, 0x30, 0x46, 0x02, 0x21, 0x00,
        0xb6, 0x95, 0x36, 0xa3, 0x4c, 0x78, 0xe1, 0x3a, 0x0b, 0x06, 0x1f, 0x23, 0x59, 0x4e, 0x81,
        0x24, 0xcf, 0x94, 0x3e, 0x5f, 0xa8, 0x49, 0x00, 0xf1, 0xfe, 0x33, 0xb4, 0xbb, 0xec, 0xd2,
        0x44, 0x6d, 0x02, 0x21, 0x00, 0xda, 0xa9, 0x03, 0xd5, 0x57, 0x6e, 0x2e, 0xb3, 0xaf, 0xa3,
        0x99, 0x17, 0x28, 0x63, 0xb7, 0xbe, 0x14, 0x26, 0x4b, 0x5c, 0x98, 0x5c, 0x0e, 0x4c, 0xf6,
        0xce, 0xfa, 0x4f, 0xfb, 0xd1, 0x66, 0xc0,
    ];

    #[test]
    fn rejects_empty_and_malformed_der() {
        assert_eq!(inspect_certificate_der(&[]), Err(X509InspectError::Invalid));
        assert_eq!(
            inspect_certificate_der(b"not a cert"),
            Err(X509InspectError::Invalid)
        );
    }

    #[test]
    fn rejects_oversized_der() {
        // A valid certificate, padded by an extension with a private OID.
        let certificate = |padding: usize| {
            let extension = der_tlv(
                0x30,
                &[
                    der_tlv(0x06, &[0x2a, 0x03, 0x04]),
                    der_tlv(0x04, &vec![0; padding]),
                ]
                .concat(),
            );
            build_test_cert(Some(2), &[0x01], &[extension])
        };
        let padding = MAX_CERTIFICATE_DER_BYTES - 1024;
        let largest_padding = padding + MAX_CERTIFICATE_DER_BYTES - certificate(padding).len();

        let largest = certificate(largest_padding);
        assert_eq!(largest.len(), MAX_CERTIFICATE_DER_BYTES);
        assert!(inspect_certificate_der(&largest).is_ok());

        let oversized = certificate(largest_padding + 1);
        assert_eq!(oversized.len(), MAX_CERTIFICATE_DER_BYTES + 1);
        assert_eq!(
            inspect_certificate_der(&oversized),
            Err(X509InspectError::Invalid)
        );
    }

    #[test]
    fn rejects_trailing_bytes_after_valid_certificate() {
        let info = inspect_certificate_der(VALID_EC_CA_DER).expect("valid cert");
        assert_eq!(info.subject_common_name, "Keyguard Test CA");
        assert!(info.is_ca);

        let mut with_trailing = VALID_EC_CA_DER.to_vec();
        with_trailing.push(0x00);
        assert_eq!(
            inspect_certificate_der(&with_trailing),
            Err(X509InspectError::Invalid)
        );
    }

    #[test]
    fn ca_flag_follows_basic_constraints_and_bounds_huge_serials() {
        // 1. Self-issued v1 certificate without Basic Constraints -> not a CA.
        let v1 = build_test_cert(None, &[0x01], &[]);
        let v1_info = inspect_certificate_der(&v1).expect("v1 self-issued cert");
        assert_eq!(v1_info.version, 1);
        assert!(!v1_info.is_ca);

        // 2. v3 certificate with Basic Constraints cA=true and Key Usage digitalSignature only
        //    (omitting keyCertSign) -> still reports Basic Constraints cA=true.
        // Basic Constraints (2.5.29.19): SEQUENCE { BOOLEAN TRUE }
        let bc_ext = der_tlv(
            0x30,
            &[
                der_tlv(0x06, &[0x55, 0x1d, 0x13]),
                der_tlv(0x01, &[0xff]),
                der_tlv(0x04, &der_tlv(0x30, &der_tlv(0x01, &[0xff]))),
            ]
            .concat(),
        );
        // Key Usage (2.5.29.15): BIT STRING 0x80 (digitalSignature only, no keyCertSign)
        let ku_ext = der_tlv(
            0x30,
            &[
                der_tlv(0x06, &[0x55, 0x1d, 0x0f]),
                der_tlv(0x01, &[0xff]),
                der_tlv(0x04, &der_tlv(0x03, &[0x07, 0x80])),
            ]
            .concat(),
        );
        let v3_ca = build_test_cert(Some(2), &[0x02], &[bc_ext.clone(), ku_ext]);
        let v3_info = inspect_certificate_der(&v3_ca).expect("v3 ca without keyCertSign");
        assert_eq!(v3_info.version, 3);
        assert!(v3_info.is_ca);

        // 3. Certificate with an oversized (>64-byte) serial omits serial_number instead of expanding it.
        let huge_serial = vec![0x42u8; MAX_SERIAL_NUMBER_BYTES + 32];
        let huge_serial_cert = build_test_cert(Some(2), &huge_serial, &[]);
        let huge_info = inspect_certificate_der(&huge_serial_cert).expect("huge serial cert");
        assert!(huge_info.serial_number.is_empty());

        // 4. Duplicate or malformed Basic Constraints must fail inspection.
        let dup_bc_cert = build_test_cert(Some(2), &[0x03], &[bc_ext.clone(), bc_ext]);
        assert_eq!(
            inspect_certificate_der(&dup_bc_cert),
            Err(X509InspectError::Invalid)
        );
        let bad_bc_ext = der_tlv(
            0x30,
            &[
                der_tlv(0x06, &[0x55, 0x1d, 0x13]),
                der_tlv(0x04, &[0x02, 0x01, 0x01]),
            ]
            .concat(),
        );
        let bad_bc_cert = build_test_cert(Some(2), &[0x04], &[bad_bc_ext]);
        assert_eq!(
            inspect_certificate_der(&bad_bc_cert),
            Err(X509InspectError::Invalid)
        );

        // 5. Bidi override and control characters are stripped/normalized in CN and DN.
        let bidi_cert = build_test_cert_with_cn(Some(2), &[0x05], "evil\u{202E}\nname", &[]);
        let bidi_info = inspect_certificate_der(&bidi_cert).expect("bidi cert");
        assert_eq!(bidi_info.subject_common_name, "evil name");
        assert!(!bidi_info.subject.contains('\u{202E}'));
        assert!(!bidi_info.subject.contains('\n'));
    }

    fn der_tlv(tag: u8, content: &[u8]) -> Vec<u8> {
        let mut out = Vec::with_capacity(4 + content.len());
        out.push(tag);
        if content.len() < 128 {
            out.push(content.len() as u8);
        } else if content.len() <= 0xff {
            out.push(0x81);
            out.push(content.len() as u8);
        } else if content.len() > 0xffff {
            out.push(0x83);
            out.extend_from_slice(&(content.len() as u32).to_be_bytes()[1..]);
        } else {
            out.push(0x82);
            out.push((content.len() >> 8) as u8);
            out.push((content.len() & 0xff) as u8);
        }
        out.extend_from_slice(content);
        out
    }

    fn build_test_cert(version: Option<u8>, serial: &[u8], extensions: &[Vec<u8>]) -> Vec<u8> {
        build_test_cert_with_cn(version, serial, "Test", extensions)
    }

    fn build_test_cert_with_cn(
        version: Option<u8>,
        serial: &[u8],
        common_name: &str,
        extensions: &[Vec<u8>],
    ) -> Vec<u8> {
        // ecdsa-with-SHA256 AlgorithmIdentifier
        let sig_alg = der_tlv(
            0x30,
            &der_tlv(0x06, &[0x2a, 0x86, 0x48, 0xce, 0x3d, 0x04, 0x03, 0x02]),
        );
        // CN=<common_name>
        let cn = der_tlv(
            0x30,
            &der_tlv(
                0x31,
                &der_tlv(
                    0x30,
                    &[
                        der_tlv(0x06, &[0x55, 0x04, 0x03]),
                        der_tlv(0x0c, common_name.as_bytes()),
                    ]
                    .concat(),
                ),
            ),
        );
        let validity = der_tlv(
            0x30,
            &[
                der_tlv(0x17, b"260101000000Z"),
                der_tlv(0x17, b"360101000000Z"),
            ]
            .concat(),
        );
        // Ed25519 SPKI (32-byte public key)
        let spki = der_tlv(
            0x30,
            &[
                der_tlv(0x30, &der_tlv(0x06, &[0x2b, 0x65, 0x70])),
                der_tlv(0x03, &[&[0x00][..], &[0x11; 32]].concat()),
            ]
            .concat(),
        );
        let mut tbs = Vec::new();
        if let Some(v) = version {
            tbs.extend_from_slice(&der_tlv(0xa0, &der_tlv(0x02, &[v])));
        }
        tbs.extend_from_slice(&der_tlv(0x02, serial));
        tbs.extend_from_slice(&sig_alg);
        tbs.extend_from_slice(&cn);
        tbs.extend_from_slice(&validity);
        tbs.extend_from_slice(&cn);
        tbs.extend_from_slice(&spki);
        if !extensions.is_empty() {
            let exts_seq = der_tlv(0x30, &extensions.concat());
            tbs.extend_from_slice(&der_tlv(0xa3, &exts_seq));
        }
        let tbs_cert = der_tlv(0x30, &tbs);
        let sig_val = der_tlv(0x03, &[0x00, 0x01, 0x02]);
        der_tlv(0x30, &[tbs_cert, sig_alg, sig_val].concat())
    }
}
