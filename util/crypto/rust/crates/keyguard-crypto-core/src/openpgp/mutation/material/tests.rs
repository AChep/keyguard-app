use super::*;
use crate::openpgp::{
    certificate::{CertificateAddition, CertificateSignatureOwner, serialize_packet_body},
    packet::USER_ID_TAG,
};
use pgp::{
    crypto::hash::HashAlgorithm,
    packet::{Signature, SignatureConfig, SignatureType, Subpacket, SubpacketData},
    types::{Password, Tag, Timestamp},
};

const PUBLIC_KEY: &[u8] = include_bytes!("../../../../tests/fixtures/openpgp/cv25519-public.asc");
const SECRET_KEY: &[u8] = include_bytes!("../../../../tests/fixtures/openpgp/cv25519-secret.asc");
const OTHER_PUBLIC_KEY: &[u8] = include_bytes!("../../../../tests/fixtures/openpgp/mdc-public.asc");

#[test]
fn preflight_maps_a_different_primary_key_to_fingerprint_mismatch() {
    assert_eq!(
        MutationPreflight::open(SECRET_KEY, OTHER_PUBLIC_KEY, &[], "", 1_700_000_000)
            .err()
            .expect("mismatched certificate must be refused"),
        MutationMaterialError::FingerprintMismatch,
    );
}

/// Certifies the fixture's own User ID once more, at `created`.
fn self_certification(created: u32) -> Signature {
    let secret = parse_single_secret(SECRET_KEY).expect("parse secret");
    let mut config = SignatureConfig::v4(
        SignatureType::CertPositive,
        secret.primary_key.algorithm(),
        HashAlgorithm::Sha256,
    );
    config.hashed_subpackets = [
        SubpacketData::SignatureCreationTime(Timestamp::from_secs(created)),
        SubpacketData::IssuerFingerprint(secret.primary_key.fingerprint()),
    ]
    .map(|data| Subpacket::regular(data).expect("certification subpacket"))
    .to_vec();
    config
        .sign_certification(
            &secret.primary_key,
            secret.primary_key.public_key(),
            &Password::empty(),
            Tag::UserId,
            &secret.details.users[0].id,
        )
        .expect("certify fixture user ID")
}

fn certified_document(document: &[u8], certification: &Signature) -> CanonicalCertificate {
    let mut packet_set =
        parse_single_certificate_packet_set(document).expect("parse fixture certificate");
    let user_id = parse_single_secret(SECRET_KEY)
        .expect("parse secret")
        .details
        .users[0]
        .id
        .id()
        .to_vec();
    packet_set
        .apply_additions(&[CertificateAddition::Signature {
            owner: CertificateSignatureOwner::Identity {
                tag: USER_ID_TAG,
                body: user_id,
            },
            body: serialize_packet_body(certification).expect("serialize certification"),
        }])
        .expect("add certification");
    packet_set.finalize().expect("finalize fixture certificate")
}

#[test]
fn preflight_unions_the_secret_projection_with_the_stored_certificate() {
    let only_stored = self_certification(1_600_000_001);
    let only_secret = self_certification(1_600_000_002);
    let stored = certified_document(PUBLIC_KEY, &only_stored).bytes;
    let (projection, overlay) = project_secret_certificate(SECRET_KEY).expect("project secret");
    let secret = rebuild_secret_certificate(
        &certified_document(&projection, &only_secret).retained_bytes,
        &overlay,
    )
    .expect("rebuild secret certificate");

    let preflight =
        MutationPreflight::open(&secret, &stored, &[], "", 1_700_000_000).expect("open preflight");
    let certifications = &preflight.canonical.semantic.details.users[0].signatures;
    assert!(certifications.contains(&only_stored));
    assert!(certifications.contains(&only_secret));

    // Marker packets carry no evidence, so adding one must not change the
    // union the mutation operates on.
    let mut with_marker = stored;
    with_marker.extend_from_slice(&[0xca, 0x03, b'P', b'G', b'P']);
    let guarded = MutationPreflight::open(&secret, &with_marker, &[], "", 1_700_000_000)
        .expect("open guarded preflight");
    assert_eq!(guarded.canonical.bytes, preflight.canonical.bytes);
}
