//! Bounded PEM container inspection for attachment previews.
//!
//! Splits input into RFC 7468 / RFC 1421 blocks and dispatches each recognized
//! label to a dedicated inspector module. Unrecognized labels are returned as
//! opaque blocks and malformed bodies degrade per-block without hiding valid
//! sibling blocks in the same file. A backend (AWS-LC) failure while checking
//! a composite `OPENSSH PRIVATE KEY` block fails the whole call instead.

mod certificate;
mod framing;
mod private_key;
pub(crate) mod public_key;

use keyguard_crypto_sensitive::{DigestAlgorithm, DigestContext};
use prost::Message;
use zeroize::Zeroizing;

use crate::{
    primitives::PrimitiveError,
    protocol::{PemBlock, PemInspectResult, PemMalformed, PemOpaque, pem_block},
};

use self::framing::{FramedPemBlock, MAX_INSPECTED_BLOCKS, MAX_PEM_INPUT_BYTES};

/// Inspects a PEM byte buffer and returns an encoded [`PemInspectResult`].
///
/// A malformed block is reported as such; a backend (AWS-LC) failure in a
/// composite `OPENSSH PRIVATE KEY` block fails the whole call.
pub(crate) fn inspect(data: Vec<u8>, max_blocks: u32) -> Result<Vec<u8>, PrimitiveError> {
    let data = Zeroizing::new(data);
    if data.len() > MAX_PEM_INPUT_BYTES {
        return Err(PrimitiveError::ResourceLimit);
    }

    // `parse_blocks` clamps the limit to `1..=MAX_INSPECTED_BLOCKS`.
    let limit = match max_blocks {
        0 => MAX_INSPECTED_BLOCKS,
        n => n as usize,
    };
    let doc = framing::parse_blocks(&data, limit);
    let blocks = doc
        .blocks
        .iter()
        .map(inspect_block)
        .collect::<Result<_, _>>()?;

    Ok(PemInspectResult {
        blocks,
        skipped_blocks: doc.skipped_blocks,
    }
    .encode_to_vec())
}

/// Inspects one block. A malformed body degrades to [`PemMalformed`]; only a
/// crypto backend failure is an error.
fn inspect_block(block: &FramedPemBlock<'_>) -> Result<PemBlock, PrimitiveError> {
    let body = block.body.as_deref().map(Vec::as_slice);
    let byte_length = body.and_then(|b| u32::try_from(b.len()).ok()).unwrap_or(0);

    let payload = match (body, block.label) {
        (Some(der), "OPENSSH PRIVATE KEY") => private_key::inspect_openssh(der)?,
        _ => body.and_then(|der| match block.label {
            "CERTIFICATE" | "X509 CERTIFICATE" | "X.509 CERTIFICATE" => certificate::inspect(der),
            "TRUSTED CERTIFICATE" => certificate::inspect_trusted(der),
            "PUBLIC KEY" => public_key::inspect_spki(der),
            "RSA PUBLIC KEY" => public_key::inspect_pkcs1_rsa(der),
            "PRIVATE KEY" => private_key::inspect_pkcs8(der),
            "ENCRYPTED PRIVATE KEY" => private_key::inspect_encrypted_pkcs8(der),
            "RSA PRIVATE KEY" => private_key::inspect_pkcs1_rsa(block, der),
            "EC PRIVATE KEY" => private_key::inspect_sec1_ec(block, der),
            _ => Some(pem_block::Payload::Opaque(PemOpaque {})),
        }),
    }
    .unwrap_or(pem_block::Payload::Malformed(PemMalformed {}));

    Ok(PemBlock {
        label: block.label.to_owned(),
        byte_length,
        payload: Some(payload),
    })
}

pub(super) fn sha256(data: &[u8]) -> Option<Vec<u8>> {
    let mut ctx = DigestContext::new(DigestAlgorithm::Sha256).ok()?;
    ctx.update(data).ok()?;
    let mut digest = vec![0u8; DigestAlgorithm::Sha256.output_size()];
    ctx.finalize_into(&mut digest).ok()?;
    Some(digest)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::protocol::{PemKeyFormat, PemPrivateKey, PemPublicKey};
    use base64ct::{Base64, Encoding};
    use pkcs1::der::Encode as _;

    const EC_CERT_CHAIN_PEM: &str = concat!(
        "Bag Attributes\n",
        "subject=CN=Keyguard Test EC Client\n",
        "-----BEGIN CERTIFICATE-----\n",
        "MIIBgjCCASegAwIBAgIUHbab0FIC/Odi9WhMO7ijIau+yyYwCgYIKoZIzj0EAwIw\n",
        "GzEZMBcGA1UEAwwQS2V5Z3VhcmQgVGVzdCBDQTAeFw0yNjExMDIwNTU4MjVaFw0z\n",
        "NjEwMzAwNTU4MjVaMCIxIDAeBgNVBAMMF0tleWd1YXJkIFRlc3QgRUMgQ2xpZW50\n",
        "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAENgitAZTP1YgfLO8/eJ5+UaKaJ2nN\n",
        "GPqjEQeJ5Qfz7s2bhiNkZzri3vw/4m7B8OtO0QiEZ6ZZQY1PH1kT0ki2EaNCMEAw\n",
        "HQYDVR0OBBYEFNBrtftKoqSfB6bix29HWLMKGWNKMB8GA1UdIwQYMBaAFEXm9JqV\n",
        "Jk0ePHj+REeDVlZyZyBdMAoGCCqGSM49BAMCA0kAMEYCIQCuoR1Z0Ilpj1ocV1J9\n",
        "E7zxsfLLvB47TlvomVHCK88eCAIhAMKTfW4PNAjE+RnheRYdcrmKvRHifHbMyJ+r\n",
        "5WhnhNy9\n",
        "-----END CERTIFICATE-----\n",
        "-----BEGIN CERTIFICATE-----\n",
        "MIIBazCCARCgAwIBAgIUJpkF94hikdfzld2p+oAd5GEacnEwCgYIKoZIzj0EAwIw\n",
        "GzEZMBcGA1UEAwwQS2V5Z3VhcmQgVGVzdCBDQTAeFw0yNjExMDIwNTU4MjVaFw0z\n",
        "NjEwMzAwNTU4MjVaMBsxGTAXBgNVBAMMEEtleWd1YXJkIFRlc3QgQ0EwWTATBgcq\n",
        "hkjOPQIBBggqhkjOPQMBBwNCAAQYs5LDJ9lPOeINn8PVxWws7PqOTf1K6YkeV4Nf\n",
        "2WtRujA43cwrEB+5viOjLa84sKQwrxZCJRy21WIAZhJFOBowozIwMDAdBgNVHQ4E\n",
        "FgQUReb0mpUmTR48eP5ER4NWVnJnIF0wDwYDVR0TAQH/BAUwAwEB/zAKBggqhkjO\n",
        "PQQDAgNJADBGAiEAtpU2o0x44ToLBh8jWU6BJM+UPl+oSQDx/jO0u+zSRG0CIQDa\n",
        "qQPVV24us6+jmRcoY7e+FCZLXJhcDkz2zvpP+9/Fmw==\n",
        "-----END CERTIFICATE-----\n",
    );

    // RFC 8410 Ed25519 SPKI DER (44 bytes).
    const ED25519_SPKI_DER: [u8; 44] = [
        0x30, 0x2a, 0x30, 0x05, 0x06, 0x03, 0x2b, 0x65, 0x70, 0x03, 0x21, 0x00, 0xd7, 0x5a, 0x98,
        0x01, 0x82, 0xb1, 0x0a, 0xb7, 0xd5, 0x4b, 0xfe, 0xd3, 0xc9, 0x64, 0x07, 0x3a, 0x0e, 0xe1,
        0x72, 0xf3, 0xda, 0xa6, 0x23, 0x25, 0xaf, 0x02, 0x1a, 0x68, 0xf7, 0x07, 0x51, 0x1a,
    ];

    fn decode_result(pem: &[u8], max_blocks: u32) -> PemInspectResult {
        let encoded = inspect(pem.to_vec(), max_blocks).expect("pem inspect");
        PemInspectResult::decode(encoded.as_slice()).expect("decode PemInspectResult")
    }

    #[test]
    fn non_pem_and_binary_inputs_return_empty() {
        assert!(decode_result(b"hello world", 0).blocks.is_empty());
        assert!(decode_result(&[0xff, 0x00, 0xfe], 0).blocks.is_empty());
    }

    #[test]
    fn rejects_oversized_input() {
        let oversized = vec![b'A'; MAX_PEM_INPUT_BYTES + 1];
        assert_eq!(inspect(oversized, 0), Err(PrimitiveError::ResourceLimit));
    }

    #[test]
    fn handles_many_unterminated_begins_in_linear_time_and_recovers_siblings() {
        let mut input = Vec::with_capacity(2 * 1024 * 1024);
        for _ in 0..100_000 {
            input.extend_from_slice(b"-----BEGIN UNTERMINATED-----\n");
        }
        input.extend_from_slice(
            format!(
                "-----BEGIN PUBLIC KEY-----\n{}\n-----END PUBLIC KEY-----\n",
                Base64::encode_string(&ED25519_SPKI_DER),
            )
            .as_bytes(),
        );
        let result = decode_result(&input, 0);
        assert_eq!(result.blocks.len(), 1);
        assert!(matches!(
            result.blocks[0].payload,
            Some(pem_block::Payload::PublicKey(_))
        ));
    }

    #[test]
    fn non_utf8_preamble_and_bom_and_cr_only_endings_parse() {
        let mut input = vec![0xEF, 0xBB, 0xBF];
        input.extend_from_slice(b"Latin-1 comment: caf\xe9\r");
        let b64 = Base64::encode_string(&ED25519_SPKI_DER);
        let (part1, part2) = b64.split_at(20);
        input.extend_from_slice(
            format!("-----BEGIN PUBLIC KEY-----\r{part1}\r{part2}\r-----END PUBLIC KEY-----\r")
                .as_bytes(),
        );
        let result = decode_result(&input, 0);
        assert_eq!(result.blocks.len(), 1);
        assert!(matches!(
            result.blocks[0].payload,
            Some(pem_block::Payload::PublicKey(ref key)) if key.key_type == "Ed25519"
        ));
    }

    #[test]
    fn parses_x509_certificate_chain_and_trusted_certificate() {
        let result = decode_result(EC_CERT_CHAIN_PEM.as_bytes(), 0);
        assert_eq!(result.skipped_blocks, 0);
        assert_eq!(result.blocks.len(), 2);

        let Some(pem_block::Payload::Certificate(leaf)) = &result.blocks[0].payload else {
            panic!("expected certificate payload, got {:?}", result.blocks[0]);
        };
        assert_eq!(leaf.subject_common_name, "Keyguard Test EC Client");
        assert_eq!(leaf.issuer_common_name, "Keyguard Test CA");
        assert_eq!(leaf.subject, "CN=Keyguard Test EC Client");
        assert_eq!(leaf.issuer, "CN=Keyguard Test CA");
        assert_eq!(leaf.key_type, "EC P-256");
        assert_eq!(leaf.version, 3);
        assert!(!leaf.is_ca);
        assert!(leaf.not_before < leaf.not_after);
        assert_eq!(leaf.sha256_fingerprint.len(), 32);
        assert!(!leaf.serial_number.is_empty());
        assert!(!leaf.signature_algorithm.is_empty());

        let Some(pem_block::Payload::Certificate(ca)) = &result.blocks[1].payload else {
            panic!(
                "expected CA certificate payload, got {:?}",
                result.blocks[1]
            );
        };
        assert_eq!(ca.subject_common_name, "Keyguard Test CA");
        assert_eq!(ca.issuer_common_name, "Keyguard Test CA");
        assert!(ca.is_ca);
        assert_eq!(ca.key_type, "EC P-256");

        // Append an OpenSSL X509_CERT_AUX sequence (empty alias/trust SEQUENCE {})
        // and verify `TRUSTED CERTIFICATE` accepts it while `CERTIFICATE` rejects it.
        let ca_b64: String = EC_CERT_CHAIN_PEM
            .split("-----BEGIN CERTIFICATE-----")
            .nth(2)
            .unwrap()
            .split("-----END CERTIFICATE-----")
            .next()
            .unwrap()
            .chars()
            .filter(|c| !c.is_whitespace())
            .collect();
        let mut trusted_der = Base64::decode_vec(&ca_b64).unwrap();
        trusted_der.extend_from_slice(&[0x30, 0x00]); // empty X509_CERT_AUX SEQUENCE
        let trusted_b64 = Base64::encode_string(&trusted_der);
        let trusted_pem = format!(
            "-----BEGIN TRUSTED CERTIFICATE-----\n{trusted_b64}\n-----END TRUSTED CERTIFICATE-----\n\
             -----BEGIN CERTIFICATE-----\n{trusted_b64}\n-----END CERTIFICATE-----\n"
        );
        let trusted_res = decode_result(trusted_pem.as_bytes(), 0);
        assert_eq!(trusted_res.blocks.len(), 2);
        assert!(matches!(
            trusted_res.blocks[0].payload,
            Some(pem_block::Payload::Certificate(ref cert)) if cert.subject_common_name == "Keyguard Test CA"
        ));
        assert!(matches!(
            trusted_res.blocks[1].payload,
            Some(pem_block::Payload::Malformed(_))
        ));
    }

    #[test]
    fn parses_legacy_encrypted_rsa_key_headers_and_rejects_malformed_headers() {
        let valid_pem = concat!(
            "-----BEGIN RSA PRIVATE KEY-----\r\n",
            "Proc-Type: 4,ENCRYPTED\r\n",
            "DEK-Info: AES-256-CBC,0123456789ABCDEF0123456789ABCDEF\r\n",
            "\r\n",
            "AQIDBAUGBwgJCgsMDQ4PEA==\r\n",
            "-----END RSA PRIVATE KEY-----\r\n",
        );
        let result = decode_result(valid_pem.as_bytes(), 0);
        assert_eq!(result.blocks.len(), 1);
        let block = &result.blocks[0];
        assert_eq!(block.label, "RSA PRIVATE KEY");
        assert_eq!(block.byte_length, 16);
        assert_eq!(
            block.payload,
            Some(pem_block::Payload::PrivateKey(PemPrivateKey {
                format: PemKeyFormat::Pkcs1 as i32,
                encrypted: true,
                key_type: "RSA".to_owned(),
                encryption_algorithm: "AES-256-CBC".to_owned(),
                public_sha256_fingerprint: Vec::new(),
                comment: String::new(),
            }))
        );

        // Missing Proc-Type or bogus DEK-Info must not claim Encrypted.
        let spoofed = concat!(
            "-----BEGIN RSA PRIVATE KEY-----\n",
            "DEK-Info: fake-text-without-iv\n",
            "\n",
            "AQIDBAUGBwgJCgsMDQ4PEA==\n",
            "-----END RSA PRIVATE KEY-----\n",
        );
        let spoofed_res = decode_result(spoofed.as_bytes(), 0);
        assert!(matches!(
            spoofed_res.blocks[0].payload,
            Some(pem_block::Payload::Malformed(_))
        ));

        // Duplicate headers, wrong IV length for AES, non-block-aligned CBC body,
        // and overlong header names must all fail as Malformed.
        let duplicate_dek = concat!(
            "-----BEGIN RSA PRIVATE KEY-----\n",
            "Proc-Type: 4,ENCRYPTED\n",
            "DEK-Info: AES-256-CBC,0123456789ABCDEF0123456789ABCDEF\n",
            "DEK-Info: DES-EDE3-CBC,0123456789ABCDEF\n",
            "\n",
            "AQIDBAUGBwgJCgsMDQ4PEA==\n",
            "-----END RSA PRIVATE KEY-----\n",
        );
        let wrong_iv_len = concat!(
            "-----BEGIN RSA PRIVATE KEY-----\n",
            "Proc-Type: 4,ENCRYPTED\n",
            "DEK-Info: AES-256-CBC,0123456789ABCDEF\n",
            "\n",
            "AQIDBAUGBwgJCgsMDQ4PEA==\n",
            "-----END RSA PRIVATE KEY-----\n",
        );
        let unaligned_cbc = concat!(
            "-----BEGIN RSA PRIVATE KEY-----\n",
            "Proc-Type: 4,ENCRYPTED\n",
            "DEK-Info: AES-256-CBC,0123456789ABCDEF0123456789ABCDEF\n",
            "\n",
            "AQIDBA==\n",
            "-----END RSA PRIVATE KEY-----\n",
        );
        let long_header_name = format!(
            "-----BEGIN RSA PRIVATE KEY-----\n{}: value\nProc-Type: 4,ENCRYPTED\nDEK-Info: AES-256-CBC,0123456789ABCDEF0123456789ABCDEF\n\nAQIDBAUGBwgJCgsMDQ4PEA==\n-----END RSA PRIVATE KEY-----\n",
            "X".repeat(80),
        );
        for case in [
            duplicate_dek,
            wrong_iv_len,
            unaligned_cbc,
            long_header_name.as_str(),
        ] {
            let res = decode_result(case.as_bytes(), 0);
            assert!(
                matches!(
                    res.blocks[0].payload,
                    Some(pem_block::Payload::Malformed(_))
                ),
                "expected Malformed for case: {case}"
            );
        }
    }

    #[test]
    fn parses_ed25519_spki_and_rejects_empty_ed25519_bit_string() {
        let pem = format!(
            "-----BEGIN PUBLIC KEY-----\n{}\n-----END PUBLIC KEY-----\n",
            Base64::encode_string(&ED25519_SPKI_DER)
        );
        let result = decode_result(pem.as_bytes(), 0);
        assert_eq!(result.blocks.len(), 1);
        assert_eq!(
            result.blocks[0].payload,
            Some(pem_block::Payload::PublicKey(PemPublicKey {
                format: PemKeyFormat::Spki as i32,
                key_type: "Ed25519".to_owned(),
                sha256_fingerprint: sha256(&ED25519_SPKI_DER).unwrap(),
            }))
        );

        // Ed25519 SPKI with 0-byte BIT STRING must fail validation.
        let bad_spki: [u8; 12] = [
            0x30, 0x0a, 0x30, 0x05, 0x06, 0x03, 0x2b, 0x65, 0x70, 0x03, 0x01, 0x00,
        ];
        let bad_pem = format!(
            "-----BEGIN PUBLIC KEY-----\n{}\n-----END PUBLIC KEY-----\n",
            Base64::encode_string(&bad_spki)
        );
        let bad_res = decode_result(bad_pem.as_bytes(), 0);
        assert!(matches!(
            bad_res.blocks[0].payload,
            Some(pem_block::Payload::Malformed(_))
        ));
    }

    #[test]
    fn rsa_public_key_and_spki_share_the_same_spki_fingerprint() {
        let rsa_pub = pkcs1::RsaPublicKey {
            modulus: pkcs1::UintRef::new(&[0x01, 0x00, 0x01]).unwrap(),
            public_exponent: pkcs1::UintRef::new(&[0x01, 0x00, 0x01]).unwrap(),
        };
        let pkcs1_der = rsa_pub.to_der().unwrap();
        let spki = pkcs8::SubjectPublicKeyInfoRef {
            algorithm: pkcs8::AlgorithmIdentifierRef {
                oid: public_key::OID_RSA_ENCRYPTION,
                parameters: Some(pkcs8::der::asn1::AnyRef::from(pkcs8::der::asn1::Null)),
            },
            subject_public_key: pkcs8::der::asn1::BitStringRef::from_bytes(&pkcs1_der).unwrap(),
        };
        let spki_der = spki.to_der().unwrap();
        let spki_no_null = pkcs8::SubjectPublicKeyInfoRef {
            algorithm: pkcs8::AlgorithmIdentifierRef {
                oid: public_key::OID_RSA_ENCRYPTION,
                parameters: None,
            },
            subject_public_key: pkcs8::der::asn1::BitStringRef::from_bytes(&pkcs1_der).unwrap(),
        };
        let spki_no_null_der = spki_no_null.to_der().unwrap();
        let pem = format!(
            "-----BEGIN RSA PUBLIC KEY-----\n{}\n-----END RSA PUBLIC KEY-----\n\
             -----BEGIN PUBLIC KEY-----\n{}\n-----END PUBLIC KEY-----\n\
             -----BEGIN PUBLIC KEY-----\n{}\n-----END PUBLIC KEY-----\n",
            Base64::encode_string(&pkcs1_der),
            Base64::encode_string(&spki_der),
            Base64::encode_string(&spki_no_null_der),
        );
        let res = decode_result(pem.as_bytes(), 0);
        assert_eq!(res.blocks.len(), 3);
        let Some(pem_block::Payload::PublicKey(k1)) = &res.blocks[0].payload else {
            panic!("expected PKCS#1 public key");
        };
        let Some(pem_block::Payload::PublicKey(k2)) = &res.blocks[1].payload else {
            panic!("expected SPKI public key");
        };
        let Some(pem_block::Payload::PublicKey(k3)) = &res.blocks[2].payload else {
            panic!("expected SPKI (absent params) public key");
        };
        assert_eq!(k1.format, PemKeyFormat::Pkcs1 as i32);
        assert_eq!(k2.format, PemKeyFormat::Spki as i32);
        assert_eq!(k3.format, PemKeyFormat::Spki as i32);
        assert_eq!(k1.sha256_fingerprint, k2.sha256_fingerprint);
        assert_eq!(k2.sha256_fingerprint, k3.sha256_fingerprint);
    }

    #[test]
    fn canonicalizes_ec_and_ed25519_fingerprints_and_rejects_mismatched_private_keys() {
        use p256::elliptic_curve::sec1::ToEncodedPoint as _;
        use pkcs8::der::{Decode as _, Encode as _};

        // 1. P-256 compressed SPKI, uncompressed SPKI, and SEC1 private key all share one fingerprint.
        let secret = p256::SecretKey::from_slice(&[0x11u8; 32]).unwrap();
        let other_secret = p256::SecretKey::from_slice(&[0x22u8; 32]).unwrap();
        let pub_uncompressed = secret.public_key().to_encoded_point(false);
        let pub_compressed = secret.public_key().to_encoded_point(true);
        let other_pub = other_secret.public_key().to_encoded_point(false);
        let curve_der = public_key::OID_SECP256R1.to_der().unwrap();
        let p384_der = public_key::OID_SECP384R1.to_der().unwrap();

        let spki_uncompressed = pkcs8::SubjectPublicKeyInfoRef {
            algorithm: pkcs8::AlgorithmIdentifierRef {
                oid: public_key::OID_EC_PUBLIC_KEY,
                parameters: Some(pkcs8::der::asn1::AnyRef::from_der(&curve_der).unwrap()),
            },
            subject_public_key: pkcs8::der::asn1::BitStringRef::from_bytes(
                pub_uncompressed.as_bytes(),
            )
            .unwrap(),
        }
        .to_der()
        .unwrap();
        let spki_compressed = pkcs8::SubjectPublicKeyInfoRef {
            algorithm: pkcs8::AlgorithmIdentifierRef {
                oid: public_key::OID_EC_PUBLIC_KEY,
                parameters: Some(pkcs8::der::asn1::AnyRef::from_der(&curve_der).unwrap()),
            },
            subject_public_key: pkcs8::der::asn1::BitStringRef::from_bytes(
                pub_compressed.as_bytes(),
            )
            .unwrap(),
        }
        .to_der()
        .unwrap();
        let sec1_valid = sec1::EcPrivateKey {
            private_key: &[0x11u8; 32],
            parameters: Some(sec1::EcParameters::NamedCurve(public_key::OID_SECP256R1)),
            public_key: Some(pub_compressed.as_bytes()),
        }
        .to_der()
        .unwrap();
        let sec1_forged_pub = sec1::EcPrivateKey {
            private_key: &[0x11u8; 32],
            parameters: Some(sec1::EcParameters::NamedCurve(public_key::OID_SECP256R1)),
            public_key: Some(other_pub.as_bytes()),
        }
        .to_der()
        .unwrap();
        let pkcs8_mismatched_curves = pkcs8::PrivateKeyInfo {
            algorithm: pkcs8::AlgorithmIdentifierRef {
                oid: public_key::OID_EC_PUBLIC_KEY,
                parameters: Some(pkcs8::der::asn1::AnyRef::from_der(&p384_der).unwrap()),
            },
            private_key: &sec1_valid,
            public_key: None,
        }
        .to_der()
        .unwrap();

        let ec_pem = format!(
            "-----BEGIN PUBLIC KEY-----\n{}\n-----END PUBLIC KEY-----\n\
             -----BEGIN PUBLIC KEY-----\n{}\n-----END PUBLIC KEY-----\n\
             -----BEGIN EC PRIVATE KEY-----\n{}\n-----END EC PRIVATE KEY-----\n\
             -----BEGIN EC PRIVATE KEY-----\n{}\n-----END EC PRIVATE KEY-----\n\
             -----BEGIN PRIVATE KEY-----\n{}\n-----END PRIVATE KEY-----\n",
            Base64::encode_string(&spki_uncompressed),
            Base64::encode_string(&spki_compressed),
            Base64::encode_string(&sec1_valid),
            Base64::encode_string(&sec1_forged_pub),
            Base64::encode_string(&pkcs8_mismatched_curves),
        );
        let ec_res = decode_result(ec_pem.as_bytes(), 0);
        assert_eq!(ec_res.blocks.len(), 5);
        let Some(pem_block::Payload::PublicKey(u)) = &ec_res.blocks[0].payload else {
            panic!("expected uncompressed EC public key");
        };
        let Some(pem_block::Payload::PublicKey(c)) = &ec_res.blocks[1].payload else {
            panic!("expected compressed EC public key");
        };
        let Some(pem_block::Payload::PrivateKey(p)) = &ec_res.blocks[2].payload else {
            panic!("expected valid SEC1 EC private key");
        };
        assert_eq!(u.sha256_fingerprint, c.sha256_fingerprint);
        assert_eq!(u.sha256_fingerprint, p.public_sha256_fingerprint);
        assert!(matches!(
            ec_res.blocks[3].payload,
            Some(pem_block::Payload::Malformed(_))
        ));
        assert!(matches!(
            ec_res.blocks[4].payload,
            Some(pem_block::Payload::Malformed(_))
        ));

        // 2. Ed25519 PKCS#8 derives its SPKI fingerprint even without embedded public_key,
        //    and rejects a mismatched embedded public_key.
        let seed = [0x33u8; 32];
        let pub_bytes = ed25519_dalek::SigningKey::from_bytes(&seed)
            .verifying_key()
            .to_bytes();
        let inner_seed = pkcs8::der::asn1::OctetStringRef::new(&seed)
            .unwrap()
            .to_der()
            .unwrap();
        let ed_spki = pkcs8::SubjectPublicKeyInfoRef {
            algorithm: pkcs8::AlgorithmIdentifierRef {
                oid: public_key::OID_ED25519,
                parameters: None,
            },
            subject_public_key: pkcs8::der::asn1::BitStringRef::from_bytes(&pub_bytes).unwrap(),
        }
        .to_der()
        .unwrap();
        let ed_pkcs8_v1 = pkcs8::PrivateKeyInfo {
            algorithm: pkcs8::AlgorithmIdentifierRef {
                oid: public_key::OID_ED25519,
                parameters: None,
            },
            private_key: &inner_seed,
            public_key: None,
        }
        .to_der()
        .unwrap();
        let forged_ed_pub = [0x44u8; 32];
        let ed_pkcs8_forged = pkcs8::PrivateKeyInfo {
            algorithm: pkcs8::AlgorithmIdentifierRef {
                oid: public_key::OID_ED25519,
                parameters: None,
            },
            private_key: &inner_seed,
            public_key: Some(&forged_ed_pub),
        }
        .to_der()
        .unwrap();
        let ed_pem = format!(
            "-----BEGIN PUBLIC KEY-----\n{}\n-----END PUBLIC KEY-----\n\
             -----BEGIN PRIVATE KEY-----\n{}\n-----END PRIVATE KEY-----\n\
             -----BEGIN PRIVATE KEY-----\n{}\n-----END PRIVATE KEY-----\n",
            Base64::encode_string(&ed_spki),
            Base64::encode_string(&ed_pkcs8_v1),
            Base64::encode_string(&ed_pkcs8_forged),
        );
        let ed_res = decode_result(ed_pem.as_bytes(), 0);
        assert_eq!(ed_res.blocks.len(), 3);
        let Some(pem_block::Payload::PublicKey(ed_pub)) = &ed_res.blocks[0].payload else {
            panic!("expected Ed25519 public key");
        };
        let Some(pem_block::Payload::PrivateKey(ed_priv)) = &ed_res.blocks[1].payload else {
            panic!("expected Ed25519 private key");
        };
        assert_eq!(ed_pub.sha256_fingerprint, ed_priv.public_sha256_fingerprint);
        assert!(matches!(
            ed_res.blocks[2].payload,
            Some(pem_block::Payload::Malformed(_))
        ));
    }

    #[test]
    fn parses_openssh_private_key_with_non_standard_wrapping() {
        let seed = [7u8; 32];
        let signing = ed25519_dalek::SigningKey::from_bytes(&seed);
        let keypair = ssh_key::private::Ed25519Keypair {
            public: ssh_key::public::Ed25519PublicKey(signing.verifying_key().to_bytes()),
            private: ssh_key::private::Ed25519PrivateKey::from_bytes(&seed),
        };
        let long_comment = format!("alice@host\n\t{}", "z".repeat(400));
        let unencrypted = ssh_key::PrivateKey::new(
            ssh_key::private::KeypairData::Ed25519(keypair),
            long_comment,
        )
        .expect("build openssh key");
        let openssh_bytes = unencrypted.to_bytes().expect("encode openssh bytes");
        // Single-line base64 + leading spaces on BEGIN/END should still parse cleanly.
        let pem = format!(
            "  -----BEGIN OPENSSH PRIVATE KEY-----\n{}\n  -----END OPENSSH PRIVATE KEY-----\n",
            Base64::encode_string(&openssh_bytes),
        );
        let result = decode_result(pem.as_bytes(), 0);
        assert_eq!(result.blocks.len(), 1);
        let Some(pem_block::Payload::PrivateKey(key)) = &result.blocks[0].payload else {
            panic!(
                "expected OpenSSH private key payload, got {:?}",
                result.blocks[0]
            );
        };
        assert_eq!(key.format, PemKeyFormat::Openssh as i32);
        assert!(!key.encrypted);
        assert_eq!(key.key_type, "Ed25519");
        assert!(key.comment.starts_with("alice@host zzz"));
        assert!(key.comment.ends_with('…'));
        assert!(!key.comment.chars().any(char::is_control));
        assert_eq!(key.comment.chars().count(), 257);
        assert_eq!(key.public_sha256_fingerprint.len(), 32);
    }

    #[test]
    fn parses_pbes2_encrypted_pkcs8_and_sec1_ec_keys() {
        use pkcs8::EncodePublicKey as _;

        // Minimal EncryptedPrivateKeyInfo with PBES2 + AES-256-CBC.
        // SEQUENCE {
        //   SEQUENCE { OID PBES2, SEQUENCE { SEQUENCE { OID PBKDF2, NULL }, SEQUENCE { OID AES-256-CBC, NULL } } }
        //   OCTET STRING { 01 02 03 04 }
        // }
        let pbes2_der: &[u8] = &[
            0x30, 0x33, 0x30, 0x2b, 0x06, 0x09, 0x2a, 0x86, 0x48, 0x86, 0xf7, 0x0d, 0x01, 0x05,
            0x0d, 0x30, 0x1e, 0x30, 0x0d, 0x06, 0x09, 0x2a, 0x86, 0x48, 0x86, 0xf7, 0x0d, 0x01,
            0x05, 0x0c, 0x05, 0x00, 0x30, 0x0d, 0x06, 0x09, 0x60, 0x86, 0x48, 0x01, 0x65, 0x03,
            0x04, 0x01, 0x2a, 0x05, 0x00, 0x04, 0x04, 0x01, 0x02, 0x03, 0x04,
        ];
        let sec1_ec = sec1::EcPrivateKey {
            private_key: &[0x11u8; 32],
            parameters: Some(sec1::EcParameters::NamedCurve(public_key::OID_SECP256R1)),
            public_key: None,
        };
        let sec1_der = sec1_ec.to_der().unwrap();
        let pem = format!(
            "-----BEGIN ENCRYPTED PRIVATE KEY-----\n{}\n-----END ENCRYPTED PRIVATE KEY-----\n\
             -----BEGIN EC PRIVATE KEY-----\n{}\n-----END EC PRIVATE KEY-----\n",
            Base64::encode_string(pbes2_der),
            Base64::encode_string(&sec1_der),
        );
        let result = decode_result(pem.as_bytes(), 0);
        assert_eq!(result.blocks.len(), 2);
        let Some(pem_block::Payload::PrivateKey(enc)) = &result.blocks[0].payload else {
            panic!("expected encrypted PKCS#8");
        };
        assert!(enc.encrypted);
        assert_eq!(enc.format, PemKeyFormat::Pkcs8 as i32);
        assert_eq!(enc.encryption_algorithm, "PBES2, AES-256-CBC");

        let Some(pem_block::Payload::PrivateKey(ec)) = &result.blocks[1].payload else {
            panic!("expected SEC1 EC key");
        };
        assert!(!ec.encrypted);
        assert_eq!(ec.format, PemKeyFormat::Sec1 as i32);
        assert_eq!(ec.key_type, "EC P-256");
        // The key carries no public point, so it is derived from the scalar.
        let spki = p256::SecretKey::from_slice(&[0x11u8; 32])
            .unwrap()
            .public_key()
            .to_public_key_der()
            .unwrap();
        assert_eq!(
            Some(&ec.public_sha256_fingerprint),
            sha256(spki.as_bytes()).as_ref()
        );
    }

    #[test]
    fn handles_opaque_malformed_and_block_cap() {
        let pem = concat!(
            "preamble text\n",
            "-----BEGIN CERTIFICATE-----\n",
            "AAAA\n",
            "-----END CERTIFICATE-----\n",
            "-----BEGIN DH PARAMETERS-----\n",
            "AQIDBA==\n",
            "-----END DH PARAMETERS-----\n",
            "-----BEGIN CUSTOM BLOCK-----\n",
            "AQIDBA==\n",
            "-----END CUSTOM BLOCK-----\n",
        );
        let result = decode_result(pem.as_bytes(), 2);
        assert_eq!(result.blocks.len(), 2);
        assert_eq!(result.skipped_blocks, 1);
        assert!(matches!(
            result.blocks[0].payload,
            Some(pem_block::Payload::Malformed(_))
        ));
        assert!(matches!(
            result.blocks[1].payload,
            Some(pem_block::Payload::Opaque(_))
        ));
        assert_eq!(result.blocks[1].label, "DH PARAMETERS");
        assert_eq!(result.blocks[1].byte_length, 4);
    }

    #[test]
    fn enforces_round3_rust_review_hardening() {
        // 1. Folded/indented line containing ':' must not become DEK-Info, and
        //    invented cipher names must be rejected while real OpenSSL CAMELLIA-256-CBC parses.
        let indented_dek = concat!(
            "-----BEGIN RSA PRIVATE KEY-----\n",
            "Proc-Type: 4,ENCRYPTED\n",
            "  DEK-Info: AES-256-CBC,0123456789ABCDEF0123456789ABCDEF\n",
            "\n",
            "AQIDBAUGBwgJCgsMDQ4PEA==\n",
            "-----END RSA PRIVATE KEY-----\n",
        );
        let bogus_cipher = concat!(
            "-----BEGIN RSA PRIVATE KEY-----\n",
            "Proc-Type: 4,ENCRYPTED\n",
            "DEK-Info: AES-256-BOGUS-CBC,0123456789ABCDEF0123456789ABCDEF\n",
            "\n",
            "AQIDBAUGBwgJCgsMDQ4PEA==\n",
            "-----END RSA PRIVATE KEY-----\n",
        );
        let camellia_cipher = concat!(
            "-----BEGIN RSA PRIVATE KEY-----\n",
            "Proc-Type: 4,ENCRYPTED\n",
            "DEK-Info: CAMELLIA-256-CBC,0123456789ABCDEF0123456789ABCDEF\n",
            "\n",
            "AQIDBAUGBwgJCgsMDQ4PEA==\n",
            "-----END RSA PRIVATE KEY-----\n",
        );
        assert!(matches!(
            decode_result(indented_dek.as_bytes(), 0).blocks[0].payload,
            Some(pem_block::Payload::Malformed(_))
        ));
        assert!(matches!(
            decode_result(bogus_cipher.as_bytes(), 0).blocks[0].payload,
            Some(pem_block::Payload::Malformed(_))
        ));
        assert!(matches!(
            decode_result(camellia_cipher.as_bytes(), 0).blocks[0].payload,
            Some(pem_block::Payload::PrivateKey(ref k))
                if k.encrypted && k.encryption_algorithm == "CAMELLIA-256-CBC"
        ));

        // 2. X.509 CERTIFICATE parses as Certificate and PKCS #7 SIGNED DATA shows as Opaque.
        let ca_b64 = EC_CERT_CHAIN_PEM
            .split("-----BEGIN CERTIFICATE-----\n")
            .nth(2)
            .unwrap()
            .split("\n-----END CERTIFICATE-----")
            .next()
            .unwrap();
        let rfc7468_labels = format!(
            "-----BEGIN X.509 CERTIFICATE-----\n{ca_b64}\n-----END X.509 CERTIFICATE-----\n\
             -----BEGIN PKCS #7 SIGNED DATA-----\nAQIDBA==\n-----END PKCS #7 SIGNED DATA-----\n"
        );
        let label_res = decode_result(rfc7468_labels.as_bytes(), 0);
        assert_eq!(label_res.blocks.len(), 2);
        assert!(matches!(
            label_res.blocks[0].payload,
            Some(pem_block::Payload::Certificate(_))
        ));
        assert!(matches!(
            label_res.blocks[1].payload,
            Some(pem_block::Payload::Opaque(_))
        ));
        assert_eq!(label_res.blocks[1].label, "PKCS #7 SIGNED DATA");

        // 3. Unencrypted OpenSSH Ed25519 key with mismatched public key is rejected,
        //    and bidi override characters in OpenSSH comments are stripped.
        let seed_a = [0x11u8; 32];
        let seed_b = [0x22u8; 32];
        let pub_a = ed25519_dalek::SigningKey::from_bytes(&seed_a)
            .verifying_key()
            .to_bytes();
        let pub_b = ed25519_dalek::SigningKey::from_bytes(&seed_b)
            .verifying_key()
            .to_bytes();
        let forged_ssh = ssh_key::PrivateKey::new(
            ssh_key::private::KeypairData::Ed25519(ssh_key::private::Ed25519Keypair {
                public: ssh_key::public::Ed25519PublicKey(pub_b),
                private: ssh_key::private::Ed25519PrivateKey::from_bytes(&seed_a),
            }),
            "forged",
        )
        .unwrap();
        let valid_bidi_ssh = ssh_key::PrivateKey::new(
            ssh_key::private::KeypairData::Ed25519(ssh_key::private::Ed25519Keypair {
                public: ssh_key::public::Ed25519PublicKey(pub_a),
                private: ssh_key::private::Ed25519PrivateKey::from_bytes(&seed_a),
            }),
            "alice\u{202E}@host",
        )
        .unwrap();
        let ssh_pem = format!(
            "-----BEGIN OPENSSH PRIVATE KEY-----\n{}\n-----END OPENSSH PRIVATE KEY-----\n\
             -----BEGIN OPENSSH PRIVATE KEY-----\n{}\n-----END OPENSSH PRIVATE KEY-----\n",
            Base64::encode_string(&forged_ssh.to_bytes().unwrap()),
            Base64::encode_string(&valid_bidi_ssh.to_bytes().unwrap()),
        );
        let ssh_res = decode_result(ssh_pem.as_bytes(), 0);
        assert_eq!(ssh_res.blocks.len(), 2);
        assert!(matches!(
            ssh_res.blocks[0].payload,
            Some(pem_block::Payload::Malformed(_))
        ));
        assert!(matches!(
            ssh_res.blocks[1].payload,
            Some(pem_block::Payload::PrivateKey(ref k)) if k.comment == "alice@host"
        ));

        // 4. PBES2 parameters with trailing garbage fall back to plain "PBES2".
        let bad_pbes2_der: &[u8] = &[
            0x30, 0x35, 0x30, 0x2d, 0x06, 0x09, 0x2a, 0x86, 0x48, 0x86, 0xf7, 0x0d, 0x01, 0x05,
            0x0d, 0x30, 0x20, 0x30, 0x0d, 0x06, 0x09, 0x2a, 0x86, 0x48, 0x86, 0xf7, 0x0d, 0x01,
            0x05, 0x0c, 0x05, 0x00, 0x30, 0x0d, 0x06, 0x09, 0x60, 0x86, 0x48, 0x01, 0x65, 0x03,
            0x04, 0x01, 0x2a, 0x05, 0x00, 0x05, 0x00, 0x04, 0x04, 0x01, 0x02, 0x03, 0x04,
        ];
        let bad_pbes2_pem = format!(
            "-----BEGIN ENCRYPTED PRIVATE KEY-----\n{}\n-----END ENCRYPTED PRIVATE KEY-----\n",
            Base64::encode_string(bad_pbes2_der)
        );
        assert!(matches!(
            decode_result(bad_pbes2_pem.as_bytes(), 0).blocks[0].payload,
            Some(pem_block::Payload::PrivateKey(ref k))
                if k.encrypted && k.encryption_algorithm == "PBES2"
        ));
    }

    #[test]
    fn rejects_encrypted_mldsa44_ed25519_key_with_malformed_public_key() {
        const ENCRYPTED: &str = include_str!(
            "../../../../../../../thirdParty/rust/ssh-key-0.6.7-keyguard/tests/examples/id_mldsa44_ed25519.aes256-ctr.enc"
        );
        fn read_string(data: &[u8], offset: usize) -> (usize, usize) {
            let len = u32::from_be_bytes(data[offset..offset + 4].try_into().unwrap()) as usize;
            (offset + 4, offset + 4 + len)
        }
        fn wire_string(out: &mut Vec<u8>, data: &[u8]) {
            out.extend_from_slice(&u32::try_from(data.len()).unwrap().to_be_bytes());
            out.extend_from_slice(data);
        }
        fn to_pem(der: &[u8]) -> String {
            format!(
                "-----BEGIN OPENSSH PRIVATE KEY-----\n{}\n-----END OPENSSH PRIVATE KEY-----\n",
                Base64::encode_string(der),
            )
        }

        let body: String = ENCRYPTED
            .lines()
            .filter(|line| !line.starts_with("-----"))
            .collect();
        let der = Base64::decode_vec(&body).expect("fixture base64");

        let result = decode_result(to_pem(&der).as_bytes(), 0);
        assert!(matches!(
            result.blocks[0].payload,
            Some(pem_block::Payload::PrivateKey(ref k))
                if k.encrypted && k.key_type == "ssh-mldsa44-ed25519"
        ));

        // Skip magic, cipher, KDF name, KDF options and the key count.
        let mut offset = b"openssh-key-v1\0".len();
        for _ in 0..3 {
            offset = read_string(&der, offset).1;
        }
        offset += 4;
        let (blob_start, blob_end) = read_string(&der, offset);
        let blob = &der[blob_start..blob_end];
        let (_, algorithm_end) = read_string(blob, 0);
        let (key_start, key_end) = read_string(blob, algorithm_end);

        let key = &blob[key_start..key_end];
        // A truncated key, and a right-length key whose Ed25519 half is the
        // small-order identity point.
        let mut small_order = key.to_vec();
        let ed25519 = small_order.len() - 32;
        small_order[ed25519..].fill(0);
        small_order[ed25519] = 1;
        for malformed in [&key[..key.len() - 1], &small_order[..]] {
            let mut tampered_blob = blob[..algorithm_end].to_vec();
            wire_string(&mut tampered_blob, malformed);
            let mut tampered = der[..offset].to_vec();
            wire_string(&mut tampered, &tampered_blob);
            tampered.extend_from_slice(&der[blob_end..]);

            let result = decode_result(to_pem(&tampered).as_bytes(), 0);
            assert!(
                matches!(
                    result.blocks[0].payload,
                    Some(pem_block::Payload::Malformed(_))
                ),
                "got {:?}",
                result.blocks[0].payload
            );
        }
    }
}
