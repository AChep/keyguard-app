//! Private key PEM block inspection (metadata only, no passphrase required).
//!
//! Secret scalars are never returned. For unencrypted keys and OpenSSH keys,
//! only algorithm, key size/curve, and public-key fingerprints are reported.

use ed25519_dalek::SigningKey as Ed25519SigningKey;
use pkcs1::{RsaPrivateKey, RsaPublicKey};
use pkcs8::{
    AlgorithmIdentifierRef, ObjectIdentifier, PrivateKeyInfo,
    der::{Decode as _, Reader as _, SliceReader, Tagged as _, asn1::OctetStringRef},
};
use sec1::{EcParameters, EcPrivateKey};
use ssh_key::{
    Algorithm, EcdsaCurve, HashAlg, PrivateKey as OpenSshPrivateKey,
    private::{EcdsaKeypair, KeypairData},
    public::KeyData,
};
use x25519_dalek::{PublicKey as X25519PublicKey, StaticSecret as X25519StaticSecret};
use zeroize::Zeroizing;

use crate::{
    legacy_pem::validate_legacy_pem_metadata,
    primitives::PrimitiveError,
    protocol::{PemKeyFormat, PemPrivateKey, pem_block},
    ssh_keys, ssh_mldsa44_ed25519,
};

use super::{
    framing::{FramedPemBlock, HeaderLookup},
    public_key::{
        NamedCurve, OID_DSA, OID_EC_PUBLIC_KEY, OID_ED25519, OID_RSA_ENCRYPTION, OID_X25519,
        ec_curve_oid, ec_key_type, ec_private_spki_sha256, format_rsa_bits, is_null_or_absent,
        lookup_oid, raw_key_algorithm, raw_spki_sha256, rsa_key_type, rsa_modulus_bits,
        rsa_spki_sha256,
    },
};

const OID_PBES2: ObjectIdentifier = ObjectIdentifier::new_unwrap("1.2.840.113549.1.5.13");

/// PKCS#5 v1.5 and PKCS#12 password-based encryption schemes.
const PBE_SCHEMES: &[(ObjectIdentifier, &str)] = &[
    (
        ObjectIdentifier::new_unwrap("1.2.840.113549.1.5.3"),
        "PBE-MD5-DES",
    ),
    (
        ObjectIdentifier::new_unwrap("1.2.840.113549.1.5.10"),
        "PBE-SHA1-DES",
    ),
    (
        ObjectIdentifier::new_unwrap("1.2.840.113549.1.5.11"),
        "PBE-SHA1-RC2-64",
    ),
    (
        ObjectIdentifier::new_unwrap("1.2.840.113549.1.12.1.1"),
        "PBE-SHA1-RC4-128",
    ),
    (
        ObjectIdentifier::new_unwrap("1.2.840.113549.1.12.1.2"),
        "PBE-SHA1-RC4-40",
    ),
    (
        ObjectIdentifier::new_unwrap("1.2.840.113549.1.12.1.3"),
        "PBE-SHA1-3DES",
    ),
    (
        ObjectIdentifier::new_unwrap("1.2.840.113549.1.12.1.4"),
        "PBE-SHA1-2DES",
    ),
    (
        ObjectIdentifier::new_unwrap("1.2.840.113549.1.12.1.5"),
        "PBE-SHA1-RC2-128",
    ),
    (
        ObjectIdentifier::new_unwrap("1.2.840.113549.1.12.1.6"),
        "PBE-SHA1-RC2-40",
    ),
];

/// PBES2 encryption schemes.
const PBES2_CIPHERS: &[(ObjectIdentifier, &str)] = &[
    (
        ObjectIdentifier::new_unwrap("2.16.840.1.101.3.4.1.42"),
        "AES-256-CBC",
    ),
    (
        ObjectIdentifier::new_unwrap("2.16.840.1.101.3.4.1.2"),
        "AES-128-CBC",
    ),
    (
        ObjectIdentifier::new_unwrap("2.16.840.1.101.3.4.1.22"),
        "AES-192-CBC",
    ),
    (
        ObjectIdentifier::new_unwrap("1.2.840.113549.3.7"),
        "3DES-CBC",
    ),
];

const MAX_LEGACY_CIPHER_LEN: usize = 32;
const MAX_OPENSSH_COMMENT_CHARS: usize = 256;

pub(super) fn inspect_pkcs8(der: &[u8]) -> Option<pem_block::Payload> {
    let info = PrivateKeyInfo::from_der(der).ok()?;
    let oid = info.algorithm.oid;
    let key_info = if oid == OID_RSA_ENCRYPTION {
        if !is_null_or_absent(info.algorithm.parameters) {
            return None;
        }
        let rsa = RsaPrivateKey::from_der(info.private_key).ok()?;
        if let Some(pub_der) = info.public_key {
            let supplied = RsaPublicKey::from_der(pub_der).ok()?;
            if supplied.modulus != rsa.modulus || supplied.public_exponent != rsa.public_exponent {
                return None;
            }
        }
        rsa_private_key_info(&rsa)?
    } else if oid == OID_EC_PUBLIC_KEY {
        let outer_curve = match info.algorithm.parameters {
            Some(params) => Some(ec_curve_oid(Some(params))?),
            None => None,
        };
        let ec = EcPrivateKey::from_der(info.private_key).ok()?;
        let inner_curve = sec1_named_curve(&ec);
        if let (Some(outer), Some(inner)) = (outer_curve, inner_curve)
            && outer != inner
        {
            return None;
        }
        ec_private_key_info(outer_curve.or(inner_curve), &ec, info.public_key)?
    } else if let Some((name, len)) = raw_key_algorithm(oid) {
        if info.algorithm.parameters.is_some() {
            return None;
        }
        let private_key = extract_raw_pkcs8_private_key(info.private_key, len)?;
        let fp = match derive_raw_public_key(oid, private_key) {
            Some(derived) => {
                if info.public_key.is_some_and(|supplied| supplied != derived) {
                    return None;
                }
                raw_spki_sha256(oid, &derived).unwrap_or_default()
            }
            // Omit the fingerprint: Ed448/X448 public keys are not derived
            // here, so an embedded public_key cannot be verified.
            None => {
                if info
                    .public_key
                    .is_some_and(|supplied| supplied.len() != len)
                {
                    return None;
                }
                Vec::new()
            }
        };
        (name.to_owned(), fp)
    } else {
        if info.private_key.is_empty() {
            return None;
        }
        let key_type = if oid == OID_DSA { "DSA" } else { "" };
        (key_type.to_owned(), Vec::new())
    };
    Some(unencrypted_payload(PemKeyFormat::Pkcs8, key_info))
}

pub(super) fn inspect_encrypted_pkcs8(der: &[u8]) -> Option<pem_block::Payload> {
    // EncryptedPrivateKeyInfo ::= SEQUENCE {
    //   encryptionAlgorithm  AlgorithmIdentifier,
    //   encryptedData        OCTET STRING
    // }
    let mut reader = SliceReader::new(der).ok()?;
    let (alg, encrypted_data) = reader
        .sequence(|seq| {
            let alg: AlgorithmIdentifierRef<'_> = seq.decode()?;
            let data: OctetStringRef<'_> = seq.decode()?;
            Ok((alg, data))
        })
        .ok()?;
    if !reader.is_finished() || encrypted_data.as_bytes().is_empty() {
        return None;
    }
    Some(encrypted_payload(
        PemKeyFormat::Pkcs8,
        "",
        describe_pkcs8_encryption(alg),
    ))
}

pub(super) fn inspect_pkcs1_rsa(
    block: &FramedPemBlock<'_>,
    der: &[u8],
) -> Option<pem_block::Payload> {
    inspect_legacy_key(
        block,
        der,
        PemKeyFormat::Pkcs1,
        "RSA",
        |der| RsaPrivateKey::from_der(der).ok(),
        |rsa| rsa_private_key_info(&rsa),
    )
}

pub(super) fn inspect_sec1_ec(
    block: &FramedPemBlock<'_>,
    der: &[u8],
) -> Option<pem_block::Payload> {
    inspect_legacy_key(
        block,
        der,
        PemKeyFormat::Sec1,
        "EC",
        |der| EcPrivateKey::from_der(der).ok(),
        |ec| ec_private_key_info(sec1_named_curve(&ec), &ec, None),
    )
}

/// Inspects an OpenSSH private key. `Ok(None)` is a malformed key; an
/// AWS-LC failure while checking an `ssh-mldsa44-ed25519` key is an error.
pub(super) fn inspect_openssh(der: &[u8]) -> Result<Option<pem_block::Payload>, PrimitiveError> {
    let Ok(key) = OpenSshPrivateKey::from_bytes(der) else {
        return Ok(None);
    };
    if !verify_openssh_keypair(&key)? {
        return Ok(None);
    }
    let encrypted = key.is_encrypted();
    let encryption_algorithm = if encrypted {
        key.cipher().as_str().to_owned()
    } else {
        String::new()
    };
    Ok(Some(pem_block::Payload::PrivateKey(PemPrivateKey {
        format: PemKeyFormat::Openssh as i32,
        encrypted,
        key_type: describe_openssh_key_type(&key),
        encryption_algorithm,
        public_sha256_fingerprint: key.fingerprint(HashAlg::Sha256).as_bytes().to_vec(),
        comment: sanitize_comment(key.comment()),
    })))
}

/// Verifies that unencrypted Ed25519, ECDSA and `ssh-mldsa44-ed25519` OpenSSH
/// private keys actually derive the public key they advertise, and that an
/// encrypted `ssh-mldsa44-ed25519` key has a usable cleartext public key.
fn verify_openssh_keypair(key: &OpenSshPrivateKey) -> Result<bool, PrimitiveError> {
    if let KeyData::Other(public) = key.public_key().key_data()
        && public.algorithm().as_str() == ssh_mldsa44_ed25519::ALGORITHM
        && !ssh_mldsa44_ed25519::is_usable_public_key(public.as_ref())?
    {
        return Ok(false);
    }
    Ok(match key.key_data() {
        KeypairData::Ed25519(kp) => {
            let seed = Zeroizing::new(kp.private.to_bytes());
            let derived = Ed25519SigningKey::from_bytes(&seed)
                .verifying_key()
                .to_bytes();
            derived == kp.public.0
        }
        KeypairData::Ecdsa(ec) => {
            let (curve, private_bytes, public_bytes) = match ec {
                EcdsaKeypair::NistP256 { public, private } => {
                    (NamedCurve::P256, private.as_slice(), public.as_bytes())
                }
                EcdsaKeypair::NistP384 { public, private } => {
                    (NamedCurve::P384, private.as_slice(), public.as_bytes())
                }
                EcdsaKeypair::NistP521 { public, private } => {
                    (NamedCurve::P521, private.as_slice(), public.as_bytes())
                }
            };
            curve
                .derive_verified_point(private_bytes, &[Some(public_bytes)])
                .is_some()
        }
        KeypairData::Other(kp) if kp.algorithm().as_str() == ssh_mldsa44_ed25519::ALGORITHM => {
            match ssh_keys::mldsa44_ed25519_keypair(kp) {
                Ok(_) => true,
                Err(PrimitiveError::InvalidArgument) => false,
                Err(error) => return Err(error),
            }
        }
        _ => true,
    })
}

fn unencrypted_payload(
    format: PemKeyFormat,
    (key_type, public_sha256_fingerprint): (String, Vec<u8>),
) -> pem_block::Payload {
    pem_block::Payload::PrivateKey(PemPrivateKey {
        format: format as i32,
        encrypted: false,
        key_type,
        encryption_algorithm: String::new(),
        public_sha256_fingerprint,
        comment: String::new(),
    })
}

fn encrypted_payload(
    format: PemKeyFormat,
    key_type: &str,
    encryption_algorithm: String,
) -> pem_block::Payload {
    pem_block::Payload::PrivateKey(PemPrivateKey {
        format: format as i32,
        encrypted: true,
        key_type: key_type.to_owned(),
        encryption_algorithm,
        public_sha256_fingerprint: Vec::new(),
        comment: String::new(),
    })
}

/// Inspects a traditional `RSA PRIVATE KEY` / `EC PRIVATE KEY` block, which is
/// either RFC 1421 encrypted or a plaintext key that `decode` parses.
fn inspect_legacy_key<'a, T>(
    block: &FramedPemBlock<'_>,
    der: &'a [u8],
    format: PemKeyFormat,
    encrypted_key_type: &str,
    decode: impl Fn(&'a [u8]) -> Option<T>,
    describe: impl FnOnce(T) -> Option<(String, Vec<u8>)>,
) -> Option<pem_block::Payload> {
    match legacy_encryption_header(block, der.len()) {
        LegacyEncryptionHeader::Encrypted(encryption_algorithm) => {
            // Reject conflicting blocks where RFC 1421 headers claim encryption
            // but the body actually parses as a plaintext key.
            if decode(der).is_some() {
                return None;
            }
            Some(encrypted_payload(
                format,
                encrypted_key_type,
                encryption_algorithm,
            ))
        }
        LegacyEncryptionHeader::Malformed => None,
        LegacyEncryptionHeader::None => {
            let key_info = describe(decode(der)?)?;
            Some(unencrypted_payload(format, key_info))
        }
    }
}

enum LegacyEncryptionHeader {
    None,
    Encrypted(String),
    Malformed,
}

fn legacy_encryption_header(block: &FramedPemBlock<'_>, der_len: usize) -> LegacyEncryptionHeader {
    let proc_type = block.unique_header("Proc-Type");
    let dek_info = block.unique_header("DEK-Info");
    let (proc_val, dek_val) = match (proc_type, dek_info) {
        (HeaderLookup::Absent, HeaderLookup::Absent) => return LegacyEncryptionHeader::None,
        (HeaderLookup::Single(proc_val), HeaderLookup::Single(dek_val)) => (proc_val, dek_val),
        _ => return LegacyEncryptionHeader::Malformed,
    };

    // RFC 1421 §4.6.1: `Proc-Type: 4,ENCRYPTED` paired with `DEK-Info: <alg>,<hex-iv>`.
    if !is_rfc1421_encrypted_proc_type(proc_val) {
        return LegacyEncryptionHeader::Malformed;
    }

    let Some((alg, iv_hex)) = dek_val.split_once(',') else {
        return LegacyEncryptionHeader::Malformed;
    };
    let alg = alg.trim();
    let iv_hex = iv_hex.trim();
    if !is_valid_legacy_cipher_name(alg) || !is_valid_legacy_iv_hex(iv_hex) {
        return LegacyEncryptionHeader::Malformed;
    }
    let alg_upper = alg.to_ascii_uppercase();
    if !validate_legacy_pem_metadata(&alg_upper, iv_hex.len() / 2, der_len) {
        return LegacyEncryptionHeader::Malformed;
    }

    LegacyEncryptionHeader::Encrypted(alg_upper)
}

fn is_rfc1421_encrypted_proc_type(value: &str) -> bool {
    let Some((version, kind)) = value.split_once(',') else {
        return false;
    };
    version.trim() == "4" && kind.trim().eq_ignore_ascii_case("ENCRYPTED")
}

fn is_valid_legacy_cipher_name(alg: &str) -> bool {
    (3..=MAX_LEGACY_CIPHER_LEN).contains(&alg.len())
        && alg.bytes().all(|b| b.is_ascii_alphanumeric() || b == b'-')
}

fn is_valid_legacy_iv_hex(iv: &str) -> bool {
    (16..=32).contains(&iv.len())
        && iv.len().is_multiple_of(2)
        && iv.bytes().all(|b| b.is_ascii_hexdigit())
}

fn extract_raw_pkcs8_private_key(der: &[u8], expected_len: usize) -> Option<&[u8]> {
    let octet = OctetStringRef::from_der(der).ok()?;
    let bytes = octet.as_bytes();
    (bytes.len() == expected_len).then_some(bytes)
}

/// Describes an EC private key and verifies its embedded public keys.
fn ec_private_key_info(
    curve_oid: Option<ObjectIdentifier>,
    ec: &EcPrivateKey<'_>,
    outer_public_key: Option<&[u8]>,
) -> Option<(String, Vec<u8>)> {
    if ec.private_key.is_empty() {
        return None;
    }
    let Some(oid) = curve_oid else {
        // Without a named curve, only the scalar size hints at the key type.
        let key_type = match ec.private_key.len() {
            32 => "EC 256",
            48 => "EC 384",
            66 => "EC 521",
            _ => "EC",
        };
        return Some((key_type.to_owned(), Vec::new()));
    };
    let fp = ec_private_spki_sha256(oid, ec.private_key, &[ec.public_key, outer_public_key])?;
    Some((ec_key_type(oid), fp))
}

fn sec1_named_curve(ec: &EcPrivateKey<'_>) -> Option<ObjectIdentifier> {
    ec.parameters.map(|EcParameters::NamedCurve(oid)| oid)
}

/// Derives the X25519/Ed25519 public key; Ed448 and X448 are not derived.
fn derive_raw_public_key(oid: ObjectIdentifier, private_key: &[u8]) -> Option<[u8; 32]> {
    let seed: &[u8; 32] = private_key.try_into().ok()?;
    if oid == OID_ED25519 {
        Some(
            Ed25519SigningKey::from_bytes(seed)
                .verifying_key()
                .to_bytes(),
        )
    } else if oid == OID_X25519 {
        Some(X25519PublicKey::from(&X25519StaticSecret::from(*seed)).to_bytes())
    } else {
        None
    }
}

fn rsa_private_key_info(rsa: &RsaPrivateKey<'_>) -> Option<(String, Vec<u8>)> {
    let public = RsaPublicKey {
        modulus: rsa.modulus,
        public_exponent: rsa.public_exponent,
    };
    let key_type = rsa_key_type(&public)?;
    Some((key_type, rsa_spki_sha256(&public).unwrap_or_default()))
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

fn sanitize_comment(raw: &str) -> String {
    let mut out = String::new();
    let mut count = 0usize;
    let mut last_was_space = true;
    for ch in raw.chars() {
        if is_unsafe_format_char(ch) {
            continue;
        }
        let normalized = if ch.is_control() || ch.is_whitespace() {
            ' '
        } else {
            ch
        };
        if normalized == ' ' {
            if last_was_space {
                continue;
            }
            last_was_space = true;
        } else {
            last_was_space = false;
        }
        if count >= MAX_OPENSSH_COMMENT_CHARS {
            let trimmed_len = out.trim_end().len();
            out.truncate(trimmed_len);
            out.push('…');
            return out;
        }
        out.push(normalized);
        count += 1;
    }
    let trimmed_len = out.trim_end().len();
    out.truncate(trimmed_len);
    out
}

fn describe_pkcs8_encryption(alg: AlgorithmIdentifierRef<'_>) -> String {
    if alg.oid == OID_PBES2 {
        return match extract_pbes2_cipher(alg) {
            Some(cipher) => format!("PBES2, {cipher}"),
            None => "PBES2".to_owned(),
        };
    }
    lookup_oid(PBE_SCHEMES, alg.oid)
        .unwrap_or_default()
        .to_owned()
}

fn extract_pbes2_cipher(alg: AlgorithmIdentifierRef<'_>) -> Option<&'static str> {
    let params = alg.parameters?;
    if params.tag() != pkcs8::der::Tag::Sequence {
        return None;
    }
    let mut reader = SliceReader::new(params.value()).ok()?;
    let _kdf: AlgorithmIdentifierRef<'_> = reader.decode().ok()?;
    let enc: AlgorithmIdentifierRef<'_> = reader.decode().ok()?;
    if !reader.is_finished() {
        return None;
    }
    lookup_oid(PBES2_CIPHERS, enc.oid)
}

fn describe_openssh_key_type(key: &OpenSshPrivateKey) -> String {
    match key.algorithm() {
        Algorithm::Rsa { .. } => {
            let bits = key
                .public_key()
                .key_data()
                .rsa()
                .map(|rsa| rsa_modulus_bits(rsa.n.as_bytes()))
                .unwrap_or(0);
            format_rsa_bits(bits)
        }
        Algorithm::Ed25519 => "Ed25519".to_owned(),
        Algorithm::Ecdsa { curve } => match curve {
            EcdsaCurve::NistP256 => "EC P-256".to_owned(),
            EcdsaCurve::NistP384 => "EC P-384".to_owned(),
            EcdsaCurve::NistP521 => "EC P-521".to_owned(),
        },
        Algorithm::Dsa => "DSA".to_owned(),
        Algorithm::SkEd25519 => "SK-Ed25519".to_owned(),
        Algorithm::SkEcdsaSha2NistP256 => "SK-ECDSA P-256".to_owned(),
        other => other.as_str().to_owned(),
    }
}
