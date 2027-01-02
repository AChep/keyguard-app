#![allow(clippy::expect_used, clippy::panic, clippy::unwrap_used)]

use std::io::Cursor;

use pgp::{
    composed::{
        Deserializable, KeyType, SecretKeyParamsBuilder, SignedPublicSubKey, SignedSecretKey,
        SubkeyParamsBuilder,
    },
    crypto::ecc_curve::ECCCurve,
    packet::{SignatureConfig, SignatureType, Subpacket, SubpacketData},
    ser::Serialize as _,
    types::{KeyVersion, Timestamp},
};
use rand::{SeedableRng as _, rngs::StdRng};

use super::*;
use crate::{
    openpgp::{
        adapter::wire::{
            Message as _, OpenPgpPublicKeyInfo, OpenPgpPublicKeyParseRequest,
            OpenPgpPublicKeyParseResult, OpenPgpPublicSubKeyInfo, OpenPgpSshKeyExportRequest,
            SshKeyDescription, SshKeyMaterial, SshKeyType, open_pgp_public_key_parse_result,
        },
        certificate::serialize_packet_body,
        crypto::ssh::ssh_private_key,
        format::fingerprint_hex,
        packet::write_fixed_packet,
    },
    primitives::PrimitiveError,
    ssh_keys,
};

const SUBKEYS: &[u8] =
    include_bytes!("../../../tests/fixtures/openpgp/ssh-auth-subkeys-secret.asc");
const PRIMARY: &[u8] =
    include_bytes!("../../../tests/fixtures/openpgp/ssh-auth-primary-secret.asc");
/// `<fingerprint> <ssh public key>`, as `gpg --export-ssh-key` prints the key.
const PUBLIC_KEYS: &str = include_str!("../../../tests/fixtures/openpgp/ssh-auth-public-keys.txt");

const RSA: &str = "9828FA024198B59D7942A2971FFE32C8DDDB6EF2";
const ED25519: &str = "FD1C46BEB2EC42381661A8B66519E046DCDF3CA4";
const REVOKED: &str = "899B18A0F1D0B813EC5EE4DFDEF0026A4E5AF630";
const PRIMARY_FINGERPRINT: &str = "67AB63A3FA23CCD1BE57C65F4DDDF02C70F79859";

fn export(private_key: &[u8], fingerprint: &str) -> Result<SshKeyMaterial, PrimitiveError> {
    crate::openpgp::adapter::export_ssh_key(OpenPgpSshKeyExportRequest {
        private_key: private_key.to_vec(),
        component_fingerprint: fingerprint.to_owned(),
    })
    .map(|encoded| SshKeyMaterial::decode(encoded.as_slice()).expect("decode SSH key material"))
}

fn parse(key_data: &[u8]) -> OpenPgpPublicKeyInfo {
    let encoded = crate::openpgp::adapter::parse_public_key(OpenPgpPublicKeyParseRequest {
        key_data: key_data.to_vec(),
        ..Default::default()
    })
    .expect("parse certificate");
    let result =
        OpenPgpPublicKeyParseResult::decode(encoded.as_slice()).expect("decode parse result");
    match result.result {
        Some(open_pgp_public_key_parse_result::Result::Success(success)) => {
            success.keys.into_iter().next().expect("one certificate")
        }
        other => panic!("expected a parsed certificate, got {other:?}"),
    }
}

fn subkey<'a>(key: &'a OpenPgpPublicKeyInfo, fingerprint: &str) -> &'a OpenPgpPublicSubKeyInfo {
    key.subkeys
        .iter()
        .find(|subkey| subkey.fingerprint == fingerprint)
        .unwrap_or_else(|| panic!("missing subkey {fingerprint}"))
}

/// Writes the material as text, and checks that the text is one key pair.
fn describe(material: &SshKeyMaterial) -> SshKeyDescription {
    let encoded = ssh_keys::describe(
        material.r#type(),
        material.private_key.clone(),
        material.public_key.clone(),
    )
    .expect("describe SSH key");
    let description = SshKeyDescription::decode(encoded.as_slice()).expect("decode description");
    ssh_keys::parse(
        description.private_key_pem.clone(),
        description.public_key_openssh.clone(),
    )
    .expect("the two halves are one key pair");
    description
}

#[test]
fn exported_keys_match_gpg_export_ssh_key() {
    let mut exported = 0;
    for line in PUBLIC_KEYS.lines() {
        let (fingerprint, expected) = line.split_once(' ').expect("fingerprint and key");
        let secret = if fingerprint == PRIMARY_FINGERPRINT {
            PRIMARY
        } else {
            SUBKEYS
        };
        let material = export(secret, fingerprint)
            .unwrap_or_else(|error| panic!("export {fingerprint}: {error}"));
        assert_eq!(describe(&material).public_key_openssh.trim(), expected);
        exported += 1;
    }
    assert_eq!(exported, 6);
}

#[test]
fn an_exported_key_signs_as_its_openpgp_public_key() {
    for (fingerprint, flags) in [(ED25519, 0), (RSA, 4)] {
        let description = describe(&export(SUBKEYS, fingerprint).expect("export"));
        ssh_keys::sign(
            description.private_key_pem.clone(),
            // `sign` refuses a private key of another public key.
            Some(
                PUBLIC_KEYS
                    .lines()
                    .find_map(|line| line.strip_prefix(fingerprint))
                    .expect("gpg public key")
                    .trim()
                    .to_owned(),
            ),
            b"ssh login".to_vec(),
            flags,
        )
        .expect("sign with the exported key");
    }
}

#[test]
fn a_fingerprint_may_be_grouped_or_lower_case() {
    let grouped = "fd1c 46be b2ec 4238 1661  a8b6 6519 e046 dcdf 3ca4";
    assert_eq!(
        export(SUBKEYS, grouped).expect("export").public_key,
        export(SUBKEYS, ED25519).expect("export").public_key,
    );
}

#[test]
fn unusable_components_have_no_ssh_key() {
    for (reason, fingerprint) in [
        ("Brainpool", "797CB392109F15D8A08B4D9DCABF05A99F5C6F64"),
        ("secp256k1", "14264470A7946BB77F9C67A35B93C0D3453F7721"),
        ("sign only", "068A2F9B7F702FD11D9C33C1977EB1FC6AB2D6E5"),
        ("expired", "3CEB1420C7F6ABCAEEBCB39C59F6743075A379E7"),
        ("revoked", REVOKED),
        ("another certificate", PRIMARY_FINGERPRINT),
        ("blank", ""),
        // A key ID is no fingerprint.
        ("key ID", "6519E046DCDF3CA4"),
    ] {
        assert_eq!(
            export(SUBKEYS, fingerprint).expect_err(reason),
            PrimitiveError::NoUsableKey,
            "{reason}",
        );
    }
}

#[test]
fn malformed_input_is_an_invalid_argument() {
    for input in [&b""[..], b"not a key", &SUBKEYS[..SUBKEYS.len() / 2]] {
        assert_eq!(
            export(input, ED25519).expect_err("malformed"),
            PrimitiveError::InvalidArgument,
        );
    }
}

#[test]
fn a_document_with_two_certificates_is_refused() {
    let certificate = composed(PRIMARY).to_bytes().expect("serialize");
    assert!(export(&certificate, PRIMARY_FINGERPRINT).is_ok());
    // One of two copies may miss a revocation that the other one has.
    assert_eq!(
        export(&certificate.repeat(2), PRIMARY_FINGERPRINT).expect_err("two certificates"),
        PrimitiveError::InvalidArgument,
    );
}

#[test]
fn a_revoked_certificate_has_no_ssh_keys() {
    let generated = generated(KeyVersion::V4, KeyType::Ed25519);
    let subkey_fingerprint = fingerprint_hex(&generated.secret_subkeys[0].key);
    for (mut secret, fingerprint) in [
        (composed(PRIMARY), PRIMARY_FINGERPRINT),
        (generated, &subkey_fingerprint),
    ] {
        assert!(export(&secret.to_bytes().expect("serialize"), fingerprint).is_ok());

        let primary = &secret.primary_key;
        let revocation = signature_config(&secret, SignatureType::KeyRevocation)
            .sign_key(primary, &Password::empty(), primary.public_key())
            .expect("revoke the certificate");
        secret.details.revocation_signatures.push(revocation);
        let secret = secret.to_bytes().expect("serialize");

        let key = parse(&secret);
        assert!(key.revoked);
        assert!(!key.primary_can_authenticate);
        assert_eq!(key.primary_ssh_key_type(), SshKeyType::Unspecified);
        for subkey in &key.subkeys {
            assert!(!subkey.can_authenticate);
            assert_eq!(subkey.ssh_key_type(), SshKeyType::Unspecified);
        }
        assert_eq!(
            export(&secret, fingerprint).expect_err("revoked certificate"),
            PrimitiveError::NoUsableKey,
        );
    }
}

/// The parser finds the owner of a signature that follows another component.
#[test]
fn a_misplaced_revocation_still_counts() {
    let mut secret = composed(SUBKEYS);
    let revoked = secret
        .secret_subkeys
        .iter_mut()
        .find(|subkey| fingerprint_hex(&subkey.key) == REVOKED)
        .expect("revoked subkey");
    let position = revoked
        .signatures
        .iter()
        .position(|signature| signature.typ() == Some(SignatureType::SubkeyRevocation))
        .expect("revocation");
    let revocation = revoked.signatures.remove(position);
    let other = secret
        .secret_subkeys
        .iter_mut()
        .find(|subkey| fingerprint_hex(&subkey.key) == ED25519)
        .expect("another subkey");
    other.signatures.push(revocation);
    let secret = secret.to_bytes().expect("serialize");

    let key = parse(&secret);
    assert!(subkey(&key, REVOKED).revoked);
    assert!(!subkey(&key, REVOKED).can_authenticate);
    assert_eq!(
        export(&secret, REVOKED).expect_err("revoked"),
        PrimitiveError::NoUsableKey,
    );
    assert!(export(&secret, ED25519).is_ok());
}

#[test]
fn a_subkey_without_key_flags_has_no_ssh_key() {
    let mut secret = generated(KeyVersion::V4, KeyType::Ed25519);
    let primary = &secret.primary_key;
    let binding = signature_config(&secret, SignatureType::SubkeyBinding)
        .sign_subkey_binding(
            primary,
            primary.public_key(),
            &Password::empty(),
            secret.secret_subkeys[0].key.public_key(),
        )
        .expect("bind the subkey");
    secret.secret_subkeys[0].signatures = vec![binding];
    let secret = secret.to_bytes().expect("serialize");

    let subkey = &parse(&secret).subkeys[0];
    assert!(subkey.authenticated);
    assert!(!subkey.can_authenticate);
    assert_eq!(
        export(&secret, &subkey.fingerprint).expect_err("no Key Flags"),
        PrimitiveError::NoUsableKey,
    );
}

/// GnuPG writes such a primary key when its secret is kept elsewhere.
#[test]
fn a_gnupg_stub_has_no_ssh_key() {
    let secret = composed(PRIMARY);
    let mut body =
        serialize_packet_body(secret.primary_key.public_key()).expect("serialize primary");
    body.extend_from_slice(&[254, 0, 101, 0, b'G', b'N', b'U', 1]);
    let mut stub = Vec::new();
    write_fixed_packet(SECRET_KEY_TAG, &body, &mut stub).expect("write stub");
    let certificate = secret.to_bytes().expect("serialize");
    let stream = RawPacketStream::parse(&certificate, MAX_AGENT_PACKETS).expect("scan");
    for packet in &stream.packets()[1..] {
        stub.extend_from_slice(stream.raw(packet));
    }

    assert!(parse(&stub).primary_can_authenticate);
    assert_eq!(
        export(&stub, PRIMARY_FINGERPRINT).expect_err("no secret"),
        PrimitiveError::NoUsableKey,
    );
}

#[test]
fn a_component_without_its_secret_has_no_ssh_key() {
    let mut secret = composed(SUBKEYS);
    let position = secret
        .secret_subkeys
        .iter()
        .position(|subkey| fingerprint_hex(&subkey.key) == ED25519)
        .expect("authentication subkey");
    let removed = secret.secret_subkeys.remove(position);
    secret.public_subkeys.push(SignedPublicSubKey::new(
        removed.key.public_key().clone(),
        removed.signatures,
    ));
    let secret = secret.to_bytes().expect("serialize");

    assert!(subkey(&parse(&secret), ED25519).can_authenticate);
    assert_eq!(
        export(&secret, ED25519).expect_err("no secret"),
        PrimitiveError::NoUsableKey,
    );
}

#[test]
fn parsed_certificates_report_authentication_and_the_ssh_key_type() {
    let key = parse(SUBKEYS);
    assert!(!key.primary_can_authenticate);
    assert_eq!(key.primary_ssh_key_type(), SshKeyType::Unspecified);
    for (fingerprint, can_authenticate, key_type) in [
        (RSA, true, SshKeyType::Rsa),
        (
            "58E683F8F1ED5863F3C7169EB85B3C2F4BAA747A",
            true,
            SshKeyType::EcdsaP256,
        ),
        (
            "B2F478273E8D68896CDF5D5DBC0D422F8784BCA9",
            true,
            SshKeyType::EcdsaP384,
        ),
        (
            "47CEA28ACE89C099124C7E012A5049062A039E61",
            true,
            SshKeyType::EcdsaP521,
        ),
        (ED25519, true, SshKeyType::Ed25519),
        (
            "14264470A7946BB77F9C67A35B93C0D3453F7721",
            true,
            SshKeyType::Unspecified,
        ),
        (
            "068A2F9B7F702FD11D9C33C1977EB1FC6AB2D6E5",
            false,
            SshKeyType::Unspecified,
        ),
        (
            "3CEB1420C7F6ABCAEEBCB39C59F6743075A379E7",
            false,
            SshKeyType::Unspecified,
        ),
        (REVOKED, false, SshKeyType::Unspecified),
    ] {
        let subkey = subkey(&key, fingerprint);
        assert_eq!(subkey.can_authenticate, can_authenticate, "{fingerprint}");
        assert_eq!(subkey.ssh_key_type(), key_type, "{fingerprint}");
    }
    let key = parse(PRIMARY);
    assert!(key.primary_can_authenticate);
    assert_eq!(key.primary_ssh_key_type(), SshKeyType::Ed25519);
}

/// RFC 9580 stores an Ed25519 key of a v6 certificate under its own algorithm.
#[test]
fn a_v6_certificate_exports_its_native_ed25519_subkey() {
    let secret = generated(KeyVersion::V6, KeyType::Ed25519);
    let fingerprint = fingerprint_hex(&secret.secret_subkeys[0].key);
    let material =
        export(&secret.to_bytes().expect("serialize"), &fingerprint).expect("export v6 subkey");
    assert_eq!(material.r#type(), SshKeyType::Ed25519);
    describe(&material);
}

#[test]
fn an_ed448_subkey_has_no_ssh_key() {
    let secret = generated(KeyVersion::V6, KeyType::Ed448)
        .to_bytes()
        .expect("serialize");
    let subkey = &parse(&secret).subkeys[0];
    assert!(subkey.can_authenticate);
    assert_eq!(subkey.ssh_key_type(), SshKeyType::Unspecified);
    assert_eq!(
        export(&secret, &subkey.fingerprint).expect_err("Ed448"),
        PrimitiveError::NoUsableKey,
    );
}

#[test]
fn a_private_key_of_another_public_key_is_refused() {
    for key_type in [KeyType::Ed25519, KeyType::ECDSA(ECCCurve::P256)] {
        let first = generated(KeyVersion::V6, key_type.clone());
        let second = generated(KeyVersion::V4, key_type);
        let public = first.secret_subkeys[0].key.public_key().public_params();
        let refused = second.secret_subkeys[0]
            .key
            .unlock(&Password::empty(), |_, private| {
                Ok(ssh_private_key(public, private).is_err())
            })
            .expect("unlock")
            .expect("read");
        assert!(refused);
    }
}

fn composed(armored: &[u8]) -> SignedSecretKey {
    SignedSecretKey::from_armor_single(Cursor::new(armored))
        .expect("parse fixture")
        .0
}

/// A signature by the v4 primary key that says only when it was made.
fn signature_config(secret: &SignedSecretKey, signature_type: SignatureType) -> SignatureConfig {
    let primary = &secret.primary_key;
    let mut config =
        SignatureConfig::v4(signature_type, primary.algorithm(), HashAlgorithm::Sha256);
    config.hashed_subpackets = vec![
        Subpacket::regular(SubpacketData::SignatureCreationTime(primary.created_at()))
            .expect("creation time"),
        Subpacket::regular(SubpacketData::IssuerFingerprint(primary.fingerprint()))
            .expect("issuer"),
    ];
    config
}

fn generated(version: KeyVersion, key_type: KeyType) -> SignedSecretKey {
    let created_at = Timestamp::from_secs(1_700_000_000);
    SecretKeyParamsBuilder::default()
        .version(version)
        .key_type(KeyType::Ed25519)
        .can_certify(true)
        .created_at(created_at)
        .primary_user_id("SSH export <ssh-export@example.test>".to_owned())
        .passphrase(None)
        .subkey(
            SubkeyParamsBuilder::default()
                .version(version)
                .key_type(key_type)
                .can_authenticate(true)
                .created_at(created_at)
                .passphrase(None)
                .build()
                .expect("build subkey"),
        )
        .build()
        .expect("build certificate")
        // The version keeps two certificates of one key type apart.
        .generate(StdRng::seed_from_u64(u64::from(u8::from(version))))
        .expect("generate certificate")
}
