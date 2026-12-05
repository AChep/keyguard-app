//! Integrity manifest and end-to-end corpus tests for curated real-world PEM
//! fixtures generated with OpenSSL and OpenSSH (`ssh-keygen`).

use aws_lc_rs::digest::{SHA256, digest};

const X509_CHAIN: &[u8] = include_bytes!("fixtures/pem/x509-ca-and-leaf-chain.pem");
const X509_TRUSTED: &[u8] = include_bytes!("fixtures/pem/x509-trusted-cert.pem");
const RSA_2048_BUNDLE: &[u8] = include_bytes!("fixtures/pem/rsa-2048-bundle.pem");
const EC_CURVES_BUNDLE: &[u8] = include_bytes!("fixtures/pem/ec-curves-bundle.pem");
const ED_AND_X_BUNDLE: &[u8] = include_bytes!("fixtures/pem/ed-and-x-keys-bundle.pem");
const ENCRYPTED_BUNDLE: &[u8] = include_bytes!("fixtures/pem/encrypted-keys-bundle.pem");
const OPENSSH_BUNDLE: &[u8] = include_bytes!("fixtures/pem/openssh-keys-bundle.pem");
const MIXED_BUNDLE: &[u8] = include_bytes!("fixtures/pem/mixed-opaque-and-malformed.pem");
const FRAMING_EDGE_CASES: &[u8] = include_bytes!("fixtures/pem/framing-edge-cases.pem");

#[test]
fn checked_in_pem_fixtures_match_the_reviewed_manifest() {
    let fixtures: &[(&str, &[u8], &str)] = &[
        (
            "ec-curves-bundle.pem",
            EC_CURVES_BUNDLE,
            "c3fba5e43ee1620d1c4c98bf805e0b48f15ee1923a8c1b18352d8e66537f1df9",
        ),
        (
            "ed-and-x-keys-bundle.pem",
            ED_AND_X_BUNDLE,
            "b5d349c54485f8068827938176170634782bf12c2dbc9e8e6e6152e40cf886b2",
        ),
        (
            "encrypted-keys-bundle.pem",
            ENCRYPTED_BUNDLE,
            "5d0edfd6bf47ab7445c48052dd6a7ea825905e1e946b6914b6ccbccfe50e17f4",
        ),
        (
            "framing-edge-cases.pem",
            FRAMING_EDGE_CASES,
            "ded7a89b7bccde681eb96388a21c3d195bac07e596a482a0ceb96761c99625bf",
        ),
        (
            "mixed-opaque-and-malformed.pem",
            MIXED_BUNDLE,
            "4a1fab9ee67cb811ca9c632a3ba66673264ad4991ae07e09c89a3896b370f92f",
        ),
        (
            "openssh-keys-bundle.pem",
            OPENSSH_BUNDLE,
            "f2692a54e33f13fc9771ea9c96401bb98f57b2004190b3738ffb6cffdc1ff913",
        ),
        (
            "rsa-2048-bundle.pem",
            RSA_2048_BUNDLE,
            "e86624b333e2e28c7469cee8841e72682dd9c037fc4ad8a15fc0d6ead57e106b",
        ),
        (
            "x509-ca-and-leaf-chain.pem",
            X509_CHAIN,
            "6f1c9e709df6234370894ef2673cac19869be08fad322b1edcae8e14f55e68b2",
        ),
        (
            "x509-trusted-cert.pem",
            X509_TRUSTED,
            "1f14553dd14cc3927fdcf297b654cfccfe322c1d2f06ce16ea62cb65f6947e47",
        ),
    ];

    for (name, contents, expected) in fixtures {
        let actual = hex(digest(&SHA256, contents).as_ref());
        assert_eq!(actual, *expected, "fixture digest changed: {name}");
    }
}

fn hex(bytes: &[u8]) -> String {
    bytes.iter().map(|b| format!("{b:02x}")).collect()
}

#[cfg(not(feature = "full"))]
#[test]
fn noise_only_build_refuses_pem_inspect() {
    use keyguard_crypto_core::{
        PROTOCOL_VERSION,
        protocol::{
            NativeErrorCode, NativeRequest, NativeResponse, PemInspectRequest, native_request,
        },
    };
    use prost::Message;

    let req = NativeRequest {
        protocol_version: PROTOCOL_VERSION,
        operation: Some(native_request::Operation::PemInspect(PemInspectRequest {
            data: X509_CHAIN.to_vec(),
            max_blocks: 0,
        })),
    };
    let raw = keyguard_crypto_core::call(&req.encode_to_vec());
    let resp = NativeResponse::decode(raw.as_slice()).expect("decode response");
    assert_eq!(
        resp.status.expect("status").code,
        NativeErrorCode::UnsupportedOperation as i32
    );
}

#[cfg(feature = "full")]
mod full {
    use keyguard_crypto_core::{
        PROTOCOL_VERSION,
        protocol::{
            NativeErrorCode, NativeRequest, NativeResponse, PemInspectRequest, PemInspectResult,
            PemKeyFormat, native_request, native_response, pem_block,
        },
    };
    use prost::Message;

    use super::*;

    const LEAF_CERT_FP: &str = "d5515f0b85cc8254411e4291b3a3cb454ef2e04c466846f1e08694d99d2d3d47";
    const CA_CERT_FP: &str = "56c18a562c2e59cbc7273523ea523fb9e9da594684877e01fa0d52d5ac23f4ba";

    fn inspect(data: &[u8], max_blocks: u32) -> PemInspectResult {
        let req = NativeRequest {
            protocol_version: PROTOCOL_VERSION,
            operation: Some(native_request::Operation::PemInspect(PemInspectRequest {
                data: data.to_vec(),
                max_blocks,
            })),
        };
        let raw = keyguard_crypto_core::call(&req.encode_to_vec());
        let resp = NativeResponse::decode(raw.as_slice()).expect("decode NativeResponse");
        assert_eq!(
            resp.status.expect("status").code,
            NativeErrorCode::Ok as i32
        );
        let Some(native_response::Result::BytesValue(bytes)) = resp.result else {
            panic!("expected BytesValue result, got {:?}", resp.result);
        };
        PemInspectResult::decode(bytes.as_slice()).expect("decode PemInspectResult")
    }

    #[test]
    fn x509_chain_and_trusted_certificate_match_openssl_fingerprints() {
        let chain = inspect(X509_CHAIN, 0);
        assert_eq!(chain.skipped_blocks, 0);
        assert_eq!(chain.blocks.len(), 2);

        let Some(pem_block::Payload::Certificate(leaf)) = &chain.blocks[0].payload else {
            panic!("expected leaf certificate");
        };
        assert_eq!(leaf.subject_common_name, "leaf.example.test");
        assert_eq!(leaf.issuer_common_name, "Keyguard Fixture Root CA");
        assert_eq!(leaf.version, 3);
        assert!(!leaf.is_ca);
        assert_eq!(leaf.key_type, "EC P-256");
        assert_eq!(hex(&leaf.sha256_fingerprint), LEAF_CERT_FP);

        let Some(pem_block::Payload::Certificate(ca)) = &chain.blocks[1].payload else {
            panic!("expected CA certificate");
        };
        assert_eq!(ca.subject_common_name, "Keyguard Fixture Root CA");
        assert_eq!(ca.version, 3);
        assert!(ca.is_ca);
        assert_eq!(hex(&ca.sha256_fingerprint), CA_CERT_FP);

        // OpenSSL TRUSTED CERTIFICATE with X509_CERT_AUX must hash identically to CERTIFICATE.
        let trusted = inspect(X509_TRUSTED, 0);
        assert_eq!(trusted.blocks.len(), 1);
        assert_eq!(trusted.blocks[0].label, "TRUSTED CERTIFICATE");
        let Some(pem_block::Payload::Certificate(trusted_ca)) = &trusted.blocks[0].payload else {
            panic!("expected trusted CA certificate");
        };
        assert!(trusted_ca.is_ca);
        assert_eq!(hex(&trusted_ca.sha256_fingerprint), CA_CERT_FP);
    }

    #[test]
    fn rsa_2048_public_and_private_formats_share_canonical_spki_fingerprint() {
        const EXPECTED_FP: &str =
            "a425985f287965b0e927491dfdd5ac1ba2236f4a638cd7d9be396bbd8e0d3274";

        let res = inspect(RSA_2048_BUNDLE, 0);
        assert_eq!(res.skipped_blocks, 0);
        assert_eq!(res.blocks.len(), 4);

        let Some(pem_block::Payload::PublicKey(pkcs1_pub)) = &res.blocks[0].payload else {
            panic!("expected PKCS#1 RSA public key");
        };
        assert_eq!(pkcs1_pub.format, PemKeyFormat::Pkcs1 as i32);
        assert_eq!(pkcs1_pub.key_type, "RSA 2048");
        assert_eq!(hex(&pkcs1_pub.sha256_fingerprint), EXPECTED_FP);

        let Some(pem_block::Payload::PublicKey(spki_pub)) = &res.blocks[1].payload else {
            panic!("expected SPKI RSA public key");
        };
        assert_eq!(spki_pub.format, PemKeyFormat::Spki as i32);
        assert_eq!(spki_pub.key_type, "RSA 2048");
        assert_eq!(hex(&spki_pub.sha256_fingerprint), EXPECTED_FP);

        let Some(pem_block::Payload::PrivateKey(pkcs1_priv)) = &res.blocks[2].payload else {
            panic!("expected PKCS#1 RSA private key");
        };
        assert_eq!(pkcs1_priv.format, PemKeyFormat::Pkcs1 as i32);
        assert!(!pkcs1_priv.encrypted);
        assert_eq!(pkcs1_priv.key_type, "RSA 2048");
        assert_eq!(hex(&pkcs1_priv.public_sha256_fingerprint), EXPECTED_FP);

        let Some(pem_block::Payload::PrivateKey(pkcs8_priv)) = &res.blocks[3].payload else {
            panic!("expected PKCS#8 RSA private key");
        };
        assert_eq!(pkcs8_priv.format, PemKeyFormat::Pkcs8 as i32);
        assert!(!pkcs8_priv.encrypted);
        assert_eq!(pkcs8_priv.key_type, "RSA 2048");
        assert_eq!(hex(&pkcs8_priv.public_sha256_fingerprint), EXPECTED_FP);
    }

    #[test]
    fn ec_curves_match_canonical_spki_fingerprints_and_respect_block_cap() {
        let expected_curves = [
            (
                "EC P-256",
                "b9f40d65f334ccfeb5b362a53529f6fbdf825de0917688338c3824fdf584edf2",
            ),
            (
                "EC P-384",
                "6c10eb9dfe8ba7ab275e880990a24309dbf54cfdcc0c51e032f5909dd97fabc8",
            ),
            (
                "EC P-521",
                "4529a469e431b3385d66acf2bde376f6d1b69b43b2c9d4149f5b10a2a070c733",
            ),
            (
                "EC secp256k1",
                "9e0574f3954a86f37bada9115e224bc7594e537f8e96f7c3f7a3f0e216de6bd5",
            ),
        ];

        let res = inspect(EC_CURVES_BUNDLE, 0);
        assert_eq!(res.skipped_blocks, 0);
        assert_eq!(res.blocks.len(), 16);

        for (group_idx, (expected_type, expected_fp)) in expected_curves.iter().enumerate() {
            let base = group_idx * 4;
            // 0: uncompressed SPKI, 1: compressed SPKI
            for offset in [0, 1] {
                let Some(pem_block::Payload::PublicKey(pub_key)) =
                    &res.blocks[base + offset].payload
                else {
                    panic!("expected EC SPKI at index {}", base + offset);
                };
                assert_eq!(pub_key.format, PemKeyFormat::Spki as i32);
                assert_eq!(pub_key.key_type, *expected_type);
                assert_eq!(hex(&pub_key.sha256_fingerprint), *expected_fp);
            }
            // 2: SEC1 private key, 3: PKCS#8 private key
            for (offset, expected_fmt) in [(2, PemKeyFormat::Sec1), (3, PemKeyFormat::Pkcs8)] {
                let Some(pem_block::Payload::PrivateKey(priv_key)) =
                    &res.blocks[base + offset].payload
                else {
                    panic!("expected EC private key at index {}", base + offset);
                };
                assert_eq!(priv_key.format, expected_fmt as i32);
                assert!(!priv_key.encrypted);
                assert_eq!(priv_key.key_type, *expected_type);
                assert_eq!(hex(&priv_key.public_sha256_fingerprint), *expected_fp);
            }
        }

        // Verify max_blocks cap counts skipped blocks cleanly.
        let capped = inspect(EC_CURVES_BUNDLE, 5);
        assert_eq!(capped.blocks.len(), 5);
        assert_eq!(capped.skipped_blocks, 11);
    }

    #[test]
    fn ed_and_x_keys_derive_ed25519_x25519_and_omit_unverified_448_private_fingerprints() {
        let cases = [
            (
                "Ed25519",
                "cae1c60a215386576d8b6862a333a411a09a4a04b078f03c7da21eaa7ae01433",
                true,
            ),
            (
                "X25519",
                "1326fd76c82e7e8f3a27e30ae0b4be1e03fcba6c78b6acd04d0c3bbd296782d5",
                true,
            ),
            (
                "Ed448",
                "64b23082c6e550acf2b63584c054f15fff3e36a5e7291f167444143871d969ef",
                false,
            ),
            (
                "X448",
                "b4dd00865c740f9ed5ccfe3bf921d929b8a096962552be10cced05d4433a2533",
                false,
            ),
        ];

        let res = inspect(ED_AND_X_BUNDLE, 0);
        assert_eq!(res.blocks.len(), 8);

        for (idx, (expected_type, expected_fp, derives_private_fp)) in cases.iter().enumerate() {
            let Some(pem_block::Payload::PublicKey(pub_key)) = &res.blocks[idx * 2].payload else {
                panic!("expected public key for {expected_type}");
            };
            assert_eq!(pub_key.format, PemKeyFormat::Spki as i32);
            assert_eq!(pub_key.key_type, *expected_type);
            assert_eq!(hex(&pub_key.sha256_fingerprint), *expected_fp);

            let Some(pem_block::Payload::PrivateKey(priv_key)) = &res.blocks[idx * 2 + 1].payload
            else {
                panic!("expected private key for {expected_type}");
            };
            assert_eq!(priv_key.format, PemKeyFormat::Pkcs8 as i32);
            assert!(!priv_key.encrypted);
            assert_eq!(priv_key.key_type, *expected_type);
            if *derives_private_fp {
                assert_eq!(hex(&priv_key.public_sha256_fingerprint), *expected_fp);
            } else {
                assert!(priv_key.public_sha256_fingerprint.is_empty());
            }
        }
    }

    #[test]
    fn encrypted_pkcs8_and_legacy_openssl_keys_report_algorithms_without_passphrase() {
        let expected = [
            (PemKeyFormat::Pkcs8, "", "PBES2, AES-256-CBC"),
            (PemKeyFormat::Pkcs8, "", "PBES2, AES-128-CBC"),
            (PemKeyFormat::Pkcs8, "", "PBE-SHA1-3DES"),
            (PemKeyFormat::Pkcs1, "RSA", "AES-256-CBC"),
            (PemKeyFormat::Sec1, "EC", "DES-EDE3-CBC"),
            (PemKeyFormat::Pkcs1, "RSA", "CAMELLIA-256-CBC"),
        ];

        let res = inspect(ENCRYPTED_BUNDLE, 0);
        assert_eq!(res.blocks.len(), expected.len());

        for (idx, (fmt, key_type, alg)) in expected.iter().enumerate() {
            let Some(pem_block::Payload::PrivateKey(key)) = &res.blocks[idx].payload else {
                panic!("expected encrypted private key at index {idx}");
            };
            assert!(key.encrypted);
            assert_eq!(key.format, *fmt as i32);
            assert_eq!(key.key_type, *key_type);
            assert_eq!(key.encryption_algorithm, *alg);
            assert!(key.public_sha256_fingerprint.is_empty());
        }
    }

    #[test]
    fn openssh_keys_match_ssh_keygen_fingerprints_and_metadata() {
        // In the OpenSSH private-key format, the comment lives inside the
        // encrypted private section, so encrypted keys expose their algorithm,
        // cipher, and SHA-256 fingerprint without revealing the comment.
        let expected = [
            (
                false,
                "Ed25519",
                "",
                "ed25519@fixture",
                "d4a7d916d8fcd9f2c2cb3b9241a4f6ec7ba18641b408359fab8d949cb3f21c65",
            ),
            (
                true,
                "Ed25519",
                "aes256-ctr",
                "",
                "b9d3afe2fc6683fbf16bb8a6f6ddda7cf6d754d4900a39943cbc1e48ca86182d",
            ),
            (
                false,
                "EC P-256",
                "",
                "p256@fixture",
                "8d03ffc77513fe67eb3d9801c97a1a6af10f881c484e7d16e16cd18571f53d36",
            ),
            (
                true,
                "EC P-384",
                "aes256-ctr",
                "",
                "4433d23b0b400f8a4898e1cc44eef098997e6d1f6bad2228952ba608e047be56",
            ),
            (
                true,
                "RSA 2048",
                "aes256-ctr",
                "",
                "377fdd92bb5aded7a39dd9215d737ef62d4621a1b3ed8206512211b275346308",
            ),
        ];

        let res = inspect(OPENSSH_BUNDLE, 0);
        assert_eq!(res.blocks.len(), expected.len());

        for (idx, (encrypted, key_type, alg, comment, fp)) in expected.iter().enumerate() {
            let Some(pem_block::Payload::PrivateKey(key)) = &res.blocks[idx].payload else {
                panic!("expected OpenSSH private key at index {idx}");
            };
            assert_eq!(key.format, PemKeyFormat::Openssh as i32);
            assert_eq!(key.encrypted, *encrypted);
            assert_eq!(key.key_type, *key_type);
            assert_eq!(key.encryption_algorithm, *alg);
            assert_eq!(key.comment, *comment);
            assert_eq!(hex(&key.public_sha256_fingerprint), *fp);
        }
    }

    #[test]
    fn mixed_opaque_malformed_and_framing_edge_cases_recover_valid_siblings() {
        let mixed = inspect(MIXED_BUNDLE, 0);
        assert_eq!(mixed.blocks.len(), 4);
        assert_eq!(mixed.blocks[0].label, "CERTIFICATE REQUEST");
        assert!(matches!(
            mixed.blocks[0].payload,
            Some(pem_block::Payload::Opaque(_))
        ));
        assert!(mixed.blocks[0].byte_length > 0);
        assert_eq!(mixed.blocks[1].label, "DH PARAMETERS");
        assert!(matches!(
            mixed.blocks[1].payload,
            Some(pem_block::Payload::Opaque(_))
        ));
        assert_eq!(mixed.blocks[2].label, "CERTIFICATE");
        assert!(matches!(
            mixed.blocks[2].payload,
            Some(pem_block::Payload::Malformed(_))
        ));
        let Some(pem_block::Payload::PublicKey(sibling_pub)) = &mixed.blocks[3].payload else {
            panic!("expected valid sibling Ed25519 SPKI");
        };
        assert_eq!(sibling_pub.key_type, "Ed25519");
        assert_eq!(
            hex(&sibling_pub.sha256_fingerprint),
            "cae1c60a215386576d8b6862a333a411a09a4a04b078f03c7da21eaa7ae01433"
        );

        // UTF-8 BOM + Latin-1 preamble + unterminated BEGIN + CR-only X.509 CERTIFICATE + PKCS #7.
        let edge = inspect(FRAMING_EDGE_CASES, 0);
        assert_eq!(edge.blocks.len(), 2);
        assert_eq!(edge.blocks[0].label, "X.509 CERTIFICATE");
        let Some(pem_block::Payload::Certificate(cert)) = &edge.blocks[0].payload else {
            panic!("expected X.509 CERTIFICATE");
        };
        assert_eq!(hex(&cert.sha256_fingerprint), CA_CERT_FP);
        assert_eq!(edge.blocks[1].label, "PKCS #7 SIGNED DATA");
        assert!(matches!(
            edge.blocks[1].payload,
            Some(pem_block::Payload::Opaque(_))
        ));
        assert_eq!(edge.blocks[1].byte_length, 4);
    }
}
