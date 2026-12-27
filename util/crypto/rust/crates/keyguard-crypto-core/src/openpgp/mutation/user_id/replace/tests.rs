use super::*;
use crate::openpgp::adapter::wire::{
    Message as _, OpenPgpKeyGenerateRequest, OpenPgpKeyKind, OpenPgpKeyMaterial,
};
use crate::openpgp::certificate::{
    armor_key_packets, canonicalize_public_certificate, parse_single_public, parse_single_secret,
    project_secret_certificate, rebuild_secret_certificate,
};
use crate::openpgp::crypto::verification::{
    cryptographic_signature_material_cmp, is_certification, signature_config_is_non_exportable,
};
use crate::openpgp::mutation::{
    UserIdRevocationInput, UserIdUpdate, UserIdUpdateInput, revoke_user_id_request,
    update_user_id_request,
};
use crate::openpgp::packet::{PUBLIC_SUBKEY_TAG, RawPacketStream};
use crate::openpgp::policy::{
    OpenPgpPolicyBudget, OpenPgpPolicyError, PolicyContext, PolicySelection, all_components,
    select_newest_policy_signature, signature_expired, signature_is_revocable,
    validate_certificate,
};
use pgp::armor::BlockType;
use pgp::composed::{SignedPublicKey, SignedSecretKey};
use pgp::crypto::hash::HashAlgorithm;
use pgp::packet::{KeyFlags, SignatureConfig, SignatureType, Subpacket, SubpacketData};
use pgp::ser::Serialize;
use pgp::types::{
    KeyDetails, Password, RevocationKey, RevocationKeyClass, SignedUser, Tag, Timestamp,
};

/// Test-only mirror of the policy-effective certification lookup, for
/// fixtures that build certificates by hand.
fn select_effective_certification<'a>(
    certificate: &'a SignedPublicKey,
    user: &'a SignedUser,
    reference_time: u64,
) -> Result<&'a Signature, UserIdMutationFailure> {
    let verified = user.signatures.iter().filter(|signature| {
        is_certification(signature.typ())
            && signature
                .verify_certification(&certificate.primary_key, Tag::UserId, &user.id)
                .is_ok()
            && !signature_expired(signature, reference_time)
    });
    match select_newest_policy_signature(verified, PolicyContext::Identity, |_| Ok(false))? {
        PolicySelection::Selected { signature, .. } => Ok(signature),
        PolicySelection::Missing => Err(UserIdMutationFailure::MissingSelfSignature),
        PolicySelection::Conflict => Err(UserIdMutationFailure::PolicyConflict),
    }
}

/// Applies hand-built additions to a certificate document, mirroring what
/// the production path does with the same packet-set API.
fn apply_test_additions(document: &[u8], additions: &[CertificateAddition]) -> Vec<u8> {
    let mut packet_set = crate::openpgp::certificate::parse_single_certificate_packet_set(document)
        .expect("parse fixture certificate");
    packet_set
        .apply_additions(additions)
        .expect("apply fixture additions");
    packet_set
        .finalize()
        .expect("finalize fixture certificate")
        .bytes
}

const CREATED: u64 = 1_700_000_000;
const REFERENCE: u64 = CREATED + 120;
const OLD_USER_ID: &str = "Old Identity <old@example.test>";
const SECOND_USER_ID: &str = "Second Identity <second@example.test>";
const NEW_USER_ID: &str = "New Identity <new@example.test>";

fn generated_material() -> OpenPgpKeyMaterial {
    generated_material_version(0)
}

fn generated_material_version(version: i32) -> OpenPgpKeyMaterial {
    let generated = crate::openpgp::adapter::key::generate(OpenPgpKeyGenerateRequest {
        version,
        kind: if version == 6 {
            OpenPgpKeyKind::Ed25519X25519
        } else {
            OpenPgpKeyKind::LegacyEd25519X25519
        } as i32,
        user_id: OLD_USER_ID.to_owned(),
        rsa_bits: 0,
        creation_time_epoch_seconds: CREATED,
        expiration_seconds: None,
    })
    .expect("generate certificate");
    OpenPgpKeyMaterial::decode(generated.as_slice()).expect("decode material")
}

fn material_with_secondary_user_id_exportability(
    hashed: &[bool],
    unhashed: &[bool],
    version: i32,
) -> OpenPgpKeyMaterial {
    let mut material = generated_material_version(version);
    let secret = parse_single_secret(&material.private_key_armored).expect("parse secret");
    let public = parse_single_public(&material.public_key_armored).expect("parse public");
    let signer = OpenPgpSecretSigner::for_packet(SecretPacketRef::Primary(&secret.primary_key))
        .expect("resolve signer");
    let signer = signer.as_ref();
    let template = select_effective_certification(&public, &public.details.users[0], REFERENCE)
        .expect("select primary template");
    let mut config = new_user_id_certification_config(
        template,
        template,
        signer,
        Timestamp::from_secs(u32::try_from(CREATED + 1).expect("test timestamp")),
        false,
    )
    .expect("build local secondary configuration");
    config.hashed_subpackets.extend(
        hashed
            .iter()
            .copied()
            .map(exportable_certification_subpacket),
    );
    config.unhashed_subpackets.extend(
        unhashed
            .iter()
            .copied()
            .map(exportable_certification_subpacket),
    );
    let certification =
        UserIdCertificationBuilder::new(signer, &public.primary_key, SECOND_USER_ID, config)
            .build()
            .expect("certify secondary user ID");
    let mut packet_set = crate::openpgp::certificate::parse_single_certificate_packet_set(
        &material.public_key_armored,
    )
    .expect("parse generated certificate");
    packet_set
        .apply_additions(&[CertificateAddition::Identity {
            tag: USER_ID_TAG,
            body: certification.user_id.id().to_vec(),
            signature_bodies: vec![
                serialize_packet_body(&certification.signature)
                    .expect("serialize secondary certification"),
            ],
        }])
        .expect("add secondary identity");
    let canonical = packet_set.finalize().expect("finalize secondary fixture");
    let (_, overlay) = project_secret_certificate(&material.private_key_armored)
        .expect("project generated secret certificate");
    let private = rebuild_secret_certificate(&canonical.retained_bytes, &overlay)
        .expect("rebuild secondary secret certificate");
    material.public_key_armored = armor_key_packets(&canonical.bytes, BlockType::PublicKey)
        .expect("armor secondary public certificate");
    material.private_key_armored = armor_key_packets(&private, BlockType::PrivateKey)
        .expect("armor secondary secret certificate");
    material
}

fn exportable_certification_subpacket(exportable: bool) -> Subpacket {
    let data = SubpacketData::ExportableCertification(exportable);
    if exportable {
        Subpacket::regular(data).expect("exportable certification subpacket")
    } else {
        Subpacket::critical(data).expect("non-exportable certification subpacket")
    }
}

fn signature_has_local_marker(signature: &Signature) -> bool {
    signature
        .config()
        .is_some_and(signature_config_is_non_exportable)
}

fn document_contains_user_id(document: &[u8], user_id: &str) -> bool {
    let stream = RawPacketStream::parse(document, 64).expect("parse certificate packets");
    stream.packets().iter().any(|packet| {
        packet.tag() == USER_ID_TAG && stream.body(packet).as_slice() == user_id.as_bytes()
    })
}

#[test]
fn renaming_onto_a_bare_user_id_packet_reports_a_duplicate_identity() {
    // The target name already exists as a packet, even though it carries no
    // certification. Adding it again is impossible, and reporting a missing
    // self-signature described the wrong object entirely.
    let material = generated_material();
    let document = crate::openpgp::certificate::parse_single_certificate_packet_set(
        &material.public_key_armored,
    )
    .expect("parse generated certificate")
    .finalize()
    .expect("finalize generated certificate")
    .bytes;
    let bare =
        pgp::packet::UserId::from_str(Default::default(), NEW_USER_ID).expect("bare user id");
    let body = bare.id().to_vec();
    let mut bare_packet = Vec::new();
    pgp::packet::PacketHeader::new_fixed(
        Tag::UserId,
        u32::try_from(body.len()).expect("user id length"),
    )
    .to_writer(&mut bare_packet)
    .expect("write bare user id header");
    bare_packet.extend_from_slice(&body);

    let stream =
        RawPacketStream::parse(&document, 8 * 1024).expect("parse finalized certificate packets");
    let first_subkey = stream
        .packets()
        .iter()
        .position(|packet| packet.tag() == PUBLIC_SUBKEY_TAG)
        .expect("generated certificate has a subkey");
    let mut document_with_bare_identity = Vec::new();
    for (index, packet) in stream.packets().iter().enumerate() {
        if index == first_subkey {
            document_with_bare_identity.extend_from_slice(&bare_packet);
        }
        document_with_bare_identity.extend_from_slice(stream.raw(packet));
    }

    let Err(error) = replace_user_id_request(UserIdReplacementInput {
        documents: MutationDocuments {
            private_key: material.private_key_armored.clone(),
            public_key: armor_key_packets(&document_with_bare_identity, BlockType::PublicKey)
                .expect("armor certificate"),
            expected_primary_fingerprint: material.fingerprint.clone(),
            candidate_revocation_keys: Vec::new(),
            reference_time_epoch_seconds: REFERENCE,
        },
        old_identity_id: identity_id(13, OLD_USER_ID.as_bytes()),
        new_user_id: NEW_USER_ID.to_owned(),
    }) else {
        panic!("a name that already has a packet cannot be added again");
    };
    assert_eq!(error, UserIdMutationFailure::DuplicateIdentity);
}

/// Signs a statement about the primary key of `certificate`.
fn primary_key_statement(
    signer: &SignedSecretKey,
    certificate: &SignedPublicKey,
    kind: SignatureType,
    revoker: Option<&SignedSecretKey>,
) -> CertificateAddition {
    let mut config =
        SignatureConfig::v4(kind, signer.primary_key.algorithm(), HashAlgorithm::Sha256);
    let mut data = vec![
        SubpacketData::SignatureCreationTime(Timestamp::from_secs((CREATED + 1) as u32)),
        SubpacketData::IssuerFingerprint(signer.primary_key.fingerprint()),
    ];
    data.extend(revoker.map(|revoker| {
        SubpacketData::RevocationKey(RevocationKey::new(
            RevocationKeyClass::Default,
            revoker.primary_key.algorithm(),
            revoker.primary_key.fingerprint().as_bytes(),
        ))
    }));
    config.hashed_subpackets = data
        .into_iter()
        .map(|data| Subpacket::regular(data).expect("primary key statement subpacket"))
        .collect();
    let signature = config
        .sign_key(
            &signer.primary_key,
            &Password::empty(),
            &certificate.primary_key,
        )
        .expect("sign primary key statement");
    CertificateAddition::Signature {
        owner: CertificateSignatureOwner::Direct,
        body: serialize_packet_body(&signature).expect("serialize primary key statement"),
    }
}

#[test]
fn mutation_authorization_and_policy_failures_keep_stable_reasons() {
    let material = generated_material();
    let secret = parse_single_secret(&material.private_key_armored).expect("parse secret");
    let public = parse_single_public(&material.public_key_armored).expect("parse public");
    let missing_revoker = parse_single_secret(&generated_material().private_key_armored)
        .expect("parse missing revoker");
    let revoked = vec![primary_key_statement(
        &secret,
        &public,
        SignatureType::KeyRevocation,
        None,
    )];
    let unresolved = vec![
        primary_key_statement(&secret, &public, SignatureType::Key, Some(&missing_revoker)),
        primary_key_statement(
            &missing_revoker,
            &public,
            SignatureType::KeyRevocation,
            None,
        ),
    ];
    for (statements, reason) in [
        (revoked, UserIdMutationFailure::CertificateRevoked),
        (
            unresolved,
            UserIdMutationFailure::UnresolvedRevocationAuthority,
        ),
    ] {
        let certificate = apply_test_additions(&material.public_key_armored, &statements);
        let documents = || MutationDocuments {
            private_key: material.private_key_armored.clone(),
            public_key: armor_key_packets(&certificate, BlockType::PublicKey)
                .expect("armor certificate"),
            expected_primary_fingerprint: material.fingerprint.clone(),
            candidate_revocation_keys: Vec::new(),
            reference_time_epoch_seconds: REFERENCE,
        };
        let old_identity_id = identity_id(USER_ID_TAG, OLD_USER_ID.as_bytes());

        let replaced = replace_user_id_request(UserIdReplacementInput {
            documents: documents(),
            old_identity_id: old_identity_id.clone(),
            new_user_id: NEW_USER_ID.to_owned(),
        });
        assert_eq!(replaced.err(), Some(reason), "replace");
        let revoked = revoke_user_id_request(UserIdRevocationInput {
            documents: documents(),
            identity_id: old_identity_id.clone(),
        });
        assert_eq!(revoked.err(), Some(reason), "revoke");
        for change in [
            UserIdUpdate::Add(NEW_USER_ID.to_owned()),
            UserIdUpdate::MakePrimary(old_identity_id.clone()),
        ] {
            let updated = update_user_id_request(UserIdUpdateInput {
                documents: documents(),
                change,
            });
            assert_eq!(updated.err(), Some(reason), "add or make primary");
        }
    }
    assert_eq!(
        UserIdMutationFailure::from(OpenPgpPolicyError::ResourceLimit),
        UserIdMutationFailure::ResourceLimit,
    );
}

#[test]
fn every_postcondition_rejects_its_own_violation() {
    let material = generated_material();
    // Both identities are active, revocable and explicitly primary. The second
    // one is newer, so policy selects it.
    let public = parse_single_public(&add_secondary_user_id(&material, false, false, true))
        .expect("parse public");
    let policy = validate_certificate(
        &public,
        &all_components(std::slice::from_ref(&public)),
        REFERENCE,
        &mut OpenPgpPolicyBudget::default(),
    )
    .expect("policy");
    let satisfied = || UserIdPostconditions {
        inactive: Some(NEW_USER_ID.as_bytes()),
        active: vec![OLD_USER_ID.as_bytes(), SECOND_USER_ID.as_bytes()],
        expected_primary: Some(SECOND_USER_ID.as_bytes()),
        exclusive_primary: false,
        primary_snapshot: Some(PrimaryKeyPolicySnapshot::capture(&policy)),
        fallback_primary: Some((SECOND_USER_ID.as_bytes(), true)),
    };
    assert_eq!(satisfied().check(&policy), Ok(()));

    let mut other_snapshot = PrimaryKeyPolicySnapshot::capture(&policy);
    other_snapshot.key_expiration_seconds = Some(3_600);
    for (guard, violated) in [
        (
            "inactive",
            UserIdPostconditions {
                inactive: Some(OLD_USER_ID.as_bytes()),
                ..satisfied()
            },
        ),
        (
            "active",
            UserIdPostconditions {
                active: vec![OLD_USER_ID.as_bytes(), NEW_USER_ID.as_bytes()],
                ..satisfied()
            },
        ),
        (
            "expected primary",
            UserIdPostconditions {
                expected_primary: Some(OLD_USER_ID.as_bytes()),
                ..satisfied()
            },
        ),
        (
            "exclusive primary",
            UserIdPostconditions {
                exclusive_primary: true,
                ..satisfied()
            },
        ),
        (
            "primary snapshot",
            UserIdPostconditions {
                primary_snapshot: Some(other_snapshot),
                ..satisfied()
            },
        ),
        (
            "fallback primary",
            UserIdPostconditions {
                fallback_primary: Some((SECOND_USER_ID.as_bytes(), false)),
                ..satisfied()
            },
        ),
    ] {
        assert_eq!(
            violated.check(&policy),
            Err(UserIdMutationFailure::SignatureVerificationFailed),
            "{guard}",
        );
    }
}

#[test]
fn primary_policy_snapshot_distinguishes_missing_from_negative_features() {
    let snapshot = |features| PrimaryKeyPolicySnapshot {
        authenticated: true,
        revocation_status: crate::openpgp::policy::RevocationStatus::NotRevoked,
        key_flags: None,
        key_expiration_seconds: None,
        features,
        allows_gnupg_ocb: false,
        preferred_encryption_modes: crate::openpgp::policy::EncryptionModePreferences::Missing,
    };

    assert_ne!(
        snapshot(crate::openpgp::policy::AuthenticatedFeatures::Missing),
        snapshot(crate::openpgp::policy::AuthenticatedFeatures::Present(
            vec![0x01].into_boxed_slice(),
        )),
    );
}

#[test]
fn replacement_canonically_resolves_tied_conflicting_certifications() {
    let material = generated_material();
    let secret = parse_single_secret(&material.private_key_armored).expect("parse secret");
    let public = parse_single_public(&material.public_key_armored).expect("parse public");
    let signer = OpenPgpSecretSigner::for_packet(SecretPacketRef::Primary(&secret.primary_key))
        .expect("resolve signer");
    let signer = signer.as_ref();
    let primary_user = &public.details.users[0];
    let template = select_effective_certification(&public, primary_user, REFERENCE)
        .expect("select primary template");
    let tied_certification = |flags: KeyFlags| {
        let mut config = existing_user_id_recertification_config(
            template,
            signer,
            Timestamp::from_secs((CREATED + 1) as u32),
            true,
        )
        .expect("build tied certification configuration");
        config
            .hashed_subpackets
            .retain(|subpacket| !matches!(subpacket.data, SubpacketData::KeyFlags(_)));
        config
            .hashed_subpackets
            .push(Subpacket::regular(SubpacketData::KeyFlags(flags)).expect("key flags"));
        UserIdCertificationBuilder::for_existing(
            signer,
            &public.primary_key,
            &primary_user.id,
            config,
        )
        .build()
        .expect("build tied certification")
        .signature
    };
    let mut signing = KeyFlags::default();
    signing.set_sign(true);
    let mut certifying = KeyFlags::default();
    certifying.set_certify(true);
    let tied = [tied_certification(signing), tied_certification(certifying)];
    let canonical_flags = tied
        .iter()
        .min_by(|first, second| cryptographic_signature_material_cmp(first, second))
        .expect("canonical tied certification")
        .key_flags();
    for order in [[0, 1], [1, 0]] {
        let additions = order.map(|index| CertificateAddition::Signature {
            owner: CertificateSignatureOwner::Identity {
                tag: USER_ID_TAG,
                body: primary_user.id.id().to_vec(),
            },
            body: serialize_packet_body(&tied[index]).expect("serialize tied certification"),
        });
        let merged = apply_test_additions(&material.public_key_armored, &additions);

        let success = replace_user_id_request(UserIdReplacementInput {
            documents: MutationDocuments {
                private_key: material.private_key_armored.clone(),
                public_key: armor_key_packets(&merged, BlockType::PublicKey)
                    .expect("armor tied certificate"),
                expected_primary_fingerprint: material.fingerprint.clone(),
                candidate_revocation_keys: Vec::new(),
                reference_time_epoch_seconds: REFERENCE,
            },
            old_identity_id: identity_id(USER_ID_TAG, OLD_USER_ID.as_bytes()),
            new_user_id: NEW_USER_ID.to_owned(),
        })
        .expect("canonical tied policy permits replacement");

        assert!(success.changed);
        assert_eq!(success.primary_user_id, NEW_USER_ID);
        let replaced = parse_single_public(&success.key_material.public_key_armored)
            .expect("parse replaced certificate");
        let replacement = replaced
            .details
            .users
            .iter()
            .find(|user| user.id.id() == NEW_USER_ID.as_bytes())
            .expect("replacement identity");
        assert_eq!(replacement.signatures[0].key_flags(), canonical_flags);
    }
}

fn add_secondary_user_id(
    material: &OpenPgpKeyMaterial,
    demote_primary: bool,
    non_revocable_primary: bool,
    secondary_is_primary: bool,
) -> Vec<u8> {
    let secret = parse_single_secret(&material.private_key_armored).expect("parse secret");
    let public = parse_single_public(&material.public_key_armored).expect("parse public");
    let signer = OpenPgpSecretSigner::for_packet(SecretPacketRef::Primary(&secret.primary_key))
        .expect("resolve signer");
    let signer = signer.as_ref();
    let primary_user = &public.details.users[0];
    let policy_template = select_effective_certification(&public, primary_user, REFERENCE)
        .expect("select primary template");
    let timestamp = |seconds| {
        u32::try_from(seconds)
            .map(Timestamp::from_secs)
            .expect("test timestamp")
    };

    let secondary_config = new_user_id_certification_config(
        policy_template,
        policy_template,
        signer,
        timestamp(CREATED + 1),
        secondary_is_primary,
    )
    .expect("build secondary configuration");
    let secondary = UserIdCertificationBuilder::new(
        signer,
        &public.primary_key,
        SECOND_USER_ID,
        secondary_config,
    )
    .build()
    .expect("certify secondary user ID");

    let attached_signatures = if demote_primary {
        let mut primary_config = existing_user_id_recertification_config(
            policy_template,
            signer,
            timestamp(CREATED + 2),
            false,
        )
        .expect("build fallback-primary configuration");
        if non_revocable_primary {
            primary_config.hashed_subpackets.push(
                Subpacket::critical(SubpacketData::Revocable(false))
                    .expect("non-revocable subpacket"),
            );
        }
        let primary = UserIdCertificationBuilder::new(
            signer,
            &public.primary_key,
            OLD_USER_ID,
            primary_config,
        )
        .build()
        .expect("re-certify fallback primary");
        vec![CertificateAddition::Signature {
            owner: CertificateSignatureOwner::Identity {
                tag: USER_ID_TAG,
                body: primary_user.id.id().to_vec(),
            },
            body: serialize_packet_body(&primary.signature).expect("serialize primary"),
        }]
    } else {
        Vec::new()
    };
    let mut additions = attached_signatures;
    additions.push(CertificateAddition::Identity {
        tag: USER_ID_TAG,
        body: secondary.user_id.id().to_vec(),
        signature_bodies: vec![
            serialize_packet_body(&secondary.signature).expect("serialize secondary"),
        ],
    });
    let merged = apply_test_additions(&material.public_key_armored, &additions);
    armor_key_packets(&merged, BlockType::PublicKey).expect("armor certificate")
}

fn recertify_primary_user_id(
    material: &OpenPgpKeyMaterial,
    certifications: &[(u64, bool)],
) -> Vec<u8> {
    let secret = parse_single_secret(&material.private_key_armored).expect("parse secret");
    let public = parse_single_public(&material.public_key_armored).expect("parse public");
    let signer = OpenPgpSecretSigner::for_packet(SecretPacketRef::Primary(&secret.primary_key))
        .expect("resolve signer");
    let signer = signer.as_ref();
    let primary_user = &public.details.users[0];
    let policy_template = select_effective_certification(&public, primary_user, REFERENCE)
        .expect("select primary template");
    let additions = certifications
        .iter()
        .map(|(creation_time, non_revocable)| {
            let mut config = existing_user_id_recertification_config(
                policy_template,
                signer,
                u32::try_from(*creation_time)
                    .map(Timestamp::from_secs)
                    .expect("test timestamp"),
                true,
            )
            .expect("build primary recertification configuration");
            if *non_revocable {
                config.hashed_subpackets.push(
                    Subpacket::regular(SubpacketData::Revocable(false))
                        .expect("non-revocable subpacket"),
                );
            }
            let certification =
                UserIdCertificationBuilder::new(signer, &public.primary_key, OLD_USER_ID, config)
                    .build()
                    .expect("re-certify primary user ID");
            CertificateAddition::Signature {
                owner: CertificateSignatureOwner::Identity {
                    tag: USER_ID_TAG,
                    body: primary_user.id.id().to_vec(),
                },
                body: serialize_packet_body(&certification.signature)
                    .expect("serialize primary recertification"),
            }
        })
        .collect::<Vec<_>>();
    let merged = apply_test_additions(&material.public_key_armored, &additions);
    armor_key_packets(&merged, BlockType::PublicKey).expect("armor certificate")
}

#[test]
fn older_non_revocable_certification_blocks_user_id_replacement() {
    let material = generated_material();
    let public_key =
        recertify_primary_user_id(&material, &[(CREATED + 1, true), (CREATED + 2, false)]);

    let Err(error) = replace_user_id_request(UserIdReplacementInput {
        documents: MutationDocuments {
            private_key: material.private_key_armored.clone(),
            public_key,
            expected_primary_fingerprint: material.fingerprint.clone(),
            candidate_revocation_keys: Vec::new(),
            reference_time_epoch_seconds: REFERENCE,
        },
        old_identity_id: identity_id(13, OLD_USER_ID.as_bytes()),
        new_user_id: NEW_USER_ID.to_owned(),
    }) else {
        panic!("the older non-revocable certification must survive");
    };

    assert_eq!(error, UserIdMutationFailure::NonRevocable);
}

#[test]
fn effective_non_revocable_certification_blocks_user_id_replacement() {
    let material = generated_material();
    let public_key =
        recertify_primary_user_id(&material, &[(CREATED + 1, false), (CREATED + 2, true)]);

    let Err(error) = replace_user_id_request(UserIdReplacementInput {
        documents: MutationDocuments {
            private_key: material.private_key_armored.clone(),
            public_key,
            expected_primary_fingerprint: material.fingerprint.clone(),
            candidate_revocation_keys: Vec::new(),
            reference_time_epoch_seconds: REFERENCE,
        },
        old_identity_id: identity_id(13, OLD_USER_ID.as_bytes()),
        new_user_id: NEW_USER_ID.to_owned(),
    }) else {
        panic!("the effective non-revocable certification must be preserved");
    };

    assert_eq!(error, UserIdMutationFailure::NonRevocable);
}

#[test]
fn replacing_local_user_id_keeps_the_mutation_private() {
    for version in [4, 6] {
        assert_local_user_id_replacement(version);
    }
}

fn assert_local_user_id_replacement(version: i32) {
    let material = material_with_secondary_user_id_exportability(&[true, false], &[], version);

    let success = replace_user_id_request(UserIdReplacementInput {
        documents: MutationDocuments {
            private_key: material.private_key_armored.clone(),
            public_key: material.public_key_armored.clone(),
            expected_primary_fingerprint: material.fingerprint.clone(),
            candidate_revocation_keys: Vec::new(),
            reference_time_epoch_seconds: REFERENCE,
        },
        old_identity_id: identity_id(USER_ID_TAG, SECOND_USER_ID.as_bytes()),
        new_user_id: NEW_USER_ID.to_owned(),
    })
    .expect("replace local identity");

    assert!(success.changed);
    assert!(success.replacement_certificate_armored.is_empty());
    let returned_public = parse_single_public(&success.key_material.public_key_armored)
        .expect("parse returned public certificate");
    assert!(
        returned_public
            .details
            .users
            .iter()
            .flat_map(|user| &user.signatures)
            .all(|signature| !signature_has_local_marker(signature)),
    );
    let transferable = canonicalize_public_certificate(&success.key_material.public_key_armored)
        .expect("export returned public certificate")
        .0;
    assert_eq!(
        transferable,
        canonicalize_public_certificate(&material.public_key_armored)
            .expect("original transferable material")
            .0,
        "local identity edits preserve unrelated transferable material",
    );
    assert!(!document_contains_user_id(&transferable, SECOND_USER_ID));
    assert!(!document_contains_user_id(&transferable, NEW_USER_ID));

    let (private_projection, _) =
        project_secret_certificate(&success.key_material.private_key_armored)
            .expect("project returned private certificate");
    let retained = parse_single_public(&private_projection).expect("parse private projection");
    let old = retained
        .details
        .users
        .iter()
        .find(|user| user.id.as_str() == Some(SECOND_USER_ID))
        .expect("retain old local identity");
    assert!(old.signatures.iter().any(|signature| {
        signature.typ() == Some(SignatureType::CertRevocation)
            && signature_has_local_marker(signature)
    }));
    let new = retained
        .details
        .users
        .iter()
        .find(|user| user.id.as_str() == Some(NEW_USER_ID))
        .expect("retain replacement local identity");
    assert!(signature_has_local_marker(
        select_effective_certification(&retained, new, REFERENCE)
            .expect("select replacement certification"),
    ));
    let candidates = all_components(std::slice::from_ref(&retained));
    let policy = validate_certificate(
        &retained,
        &candidates,
        REFERENCE,
        &mut OpenPgpPolicyBudget::default(),
    )
    .expect("validate retained local replacement");
    assert!(
        policy
            .user_id(SECOND_USER_ID.as_bytes())
            .is_some_and(|identity| identity.revocation_status.is_revoked()),
    );
    assert!(
        policy
            .authenticated_user_ids()
            .any(|identity| identity.packet_body() == NEW_USER_ID.as_bytes()),
    );
}

#[test]
fn replacing_user_id_with_final_hashed_true_exports_replacement_and_revocation() {
    let material = material_with_secondary_user_id_exportability(&[false, true], &[false], 4);

    let success = replace_user_id_request(UserIdReplacementInput {
        documents: MutationDocuments {
            private_key: material.private_key_armored.clone(),
            public_key: material.public_key_armored.clone(),
            expected_primary_fingerprint: material.fingerprint.clone(),
            candidate_revocation_keys: Vec::new(),
            reference_time_epoch_seconds: REFERENCE,
        },
        old_identity_id: identity_id(USER_ID_TAG, SECOND_USER_ID.as_bytes()),
        new_user_id: NEW_USER_ID.to_owned(),
    })
    .expect("replace transport-visible identity");

    assert!(success.changed);
    assert!(!success.replacement_certificate_armored.is_empty());
    let artifact = parse_single_public(&success.replacement_certificate_armored)
        .expect("parse replacement artifact");
    let old = artifact
        .details
        .users
        .iter()
        .find(|user| user.id.as_str() == Some(SECOND_USER_ID))
        .expect("artifact contains old identity");
    assert!(old.signatures.iter().any(|signature| {
        signature.typ() == Some(SignatureType::CertRevocation)
            && !signature_has_local_marker(signature)
    }));
    let new = artifact
        .details
        .users
        .iter()
        .find(|user| user.id.as_str() == Some(NEW_USER_ID))
        .expect("artifact contains replacement identity");
    assert!(!signature_has_local_marker(
        select_effective_certification(&artifact, new, REFERENCE)
            .expect("select replacement certification"),
    ));
    assert!(document_contains_user_id(
        &success.key_material.public_key_armored,
        NEW_USER_ID,
    ));
}

#[test]
fn replaces_last_primary_user_id_atomically_and_idempotently() {
    let material = generated_material();
    let request = UserIdReplacementInput {
        documents: MutationDocuments {
            private_key: material.private_key_armored.clone(),
            public_key: material.public_key_armored.clone(),
            expected_primary_fingerprint: material.fingerprint.clone(),
            candidate_revocation_keys: Vec::new(),
            reference_time_epoch_seconds: REFERENCE,
        },
        old_identity_id: identity_id(13, OLD_USER_ID.as_bytes()),
        new_user_id: NEW_USER_ID.to_owned(),
    };
    let success = replace_user_id_request(request).expect("replace identity");
    assert!(success.changed);
    assert!(!success.replacement_certificate_armored.is_empty());
    assert_eq!(success.effective_at_epoch_seconds, REFERENCE);
    assert_eq!(success.primary_user_id, NEW_USER_ID);
    assert_eq!(
        success.new_identity_id,
        identity_id(13, NEW_USER_ID.as_bytes())
    );
    let artifact = RawPacketStream::parse(&success.replacement_certificate_armored, 8)
        .expect("parse replacement artifact");
    let artifact_tags = artifact
        .packets()
        .iter()
        .map(|packet| packet.tag())
        .collect::<Vec<_>>();
    assert_eq!(artifact_tags.first(), Some(&6));
    assert_eq!(artifact_tags.iter().filter(|tag| **tag == 13).count(), 2);
    assert_eq!(artifact_tags.iter().filter(|tag| **tag == 2).count(), 2);
    assert_eq!(artifact_tags.len(), 5);

    let updated = success.key_material;
    let reparsed = parse_single_public(&updated.public_key_armored).expect("parse updated");
    let candidates = all_components(std::slice::from_ref(&reparsed));
    let mut budget = OpenPgpPolicyBudget::default();
    let policy = validate_certificate(&reparsed, &candidates, REFERENCE, &mut budget)
        .expect("inspect updated certificate");
    assert_eq!(
        policy.verified_user_ids_for_test(),
        vec![NEW_USER_ID.to_owned()],
    );
    assert_eq!(
        policy.primary_user_id_for_test().as_deref(),
        Some(NEW_USER_ID),
    );

    let repeated = replace_user_id_request(UserIdReplacementInput {
        documents: MutationDocuments {
            private_key: updated.private_key_armored.clone(),
            public_key: updated.public_key_armored.clone(),
            expected_primary_fingerprint: updated.fingerprint.clone(),
            candidate_revocation_keys: Vec::new(),
            reference_time_epoch_seconds: REFERENCE,
        },
        old_identity_id: identity_id(13, OLD_USER_ID.as_bytes()),
        new_user_id: NEW_USER_ID.to_owned(),
    })
    .expect("repeat replacement");
    assert!(!repeated.changed);
    assert!(repeated.replacement_certificate_armored.is_empty());
    assert_eq!(repeated.primary_user_id, NEW_USER_ID);
}

#[test]
fn replaces_deterministically_selected_primary_when_multiple_are_explicit() {
    let material = generated_material();
    let public_key = add_secondary_user_id(&material, false, false, true);
    let before_snapshot = {
        let before = parse_single_public(&public_key).expect("parse certificate");
        let candidates = all_components(std::slice::from_ref(&before));
        let policy = validate_certificate(
            &before,
            &candidates,
            CREATED + 1,
            &mut OpenPgpPolicyBudget::default(),
        )
        .expect("inspect certificate");
        let explicit_primary_count = policy
            .authenticated_user_ids()
            .filter(|user_id| {
                policy
                    .user_id_at(user_id.index())
                    .and_then(|identity| identity.effective_signature)
                    .is_some_and(signature_is_primary)
            })
            .count();
        assert_eq!(explicit_primary_count, 2);
        assert_eq!(
            policy.primary_user_id_for_test().as_deref(),
            Some(SECOND_USER_ID),
            "the newer explicit-primary certification wins",
        );
        PrimaryKeyPolicySnapshot::capture(&policy)
    };

    let success = replace_user_id_request(UserIdReplacementInput {
        documents: MutationDocuments {
            private_key: material.private_key_armored.clone(),
            public_key,
            expected_primary_fingerprint: material.fingerprint.clone(),
            candidate_revocation_keys: Vec::new(),
            reference_time_epoch_seconds: CREATED + 2,
        },
        old_identity_id: identity_id(13, SECOND_USER_ID.as_bytes()),
        new_user_id: NEW_USER_ID.to_owned(),
    })
    .expect("replace the deterministically selected primary identity");
    assert!(success.changed);
    assert_eq!(success.effective_at_epoch_seconds, CREATED + 2);
    assert_eq!(success.primary_user_id, NEW_USER_ID);

    let updated = success.key_material;
    let reparsed = parse_single_public(&updated.public_key_armored).expect("parse updated");
    let candidates = all_components(std::slice::from_ref(&reparsed));
    let policy = validate_certificate(
        &reparsed,
        &candidates,
        CREATED + 2,
        &mut OpenPgpPolicyBudget::default(),
    )
    .expect("inspect updated certificate");
    assert_eq!(
        policy.primary_user_id_for_test().as_deref(),
        Some(NEW_USER_ID),
    );
    assert!(
        PrimaryKeyPolicySnapshot::capture(&policy) == before_snapshot,
        "replacement must preserve primary-key policy",
    );
}

#[test]
fn replacing_secondary_preserves_newest_certification_fallback_primary() {
    let material = generated_material();
    let public_key = add_secondary_user_id(&material, true, false, false);
    let before = parse_single_public(&public_key).expect("parse certificate");
    let before_candidates = all_components(std::slice::from_ref(&before));
    let before_policy = validate_certificate(
        &before,
        &before_candidates,
        REFERENCE,
        &mut OpenPgpPolicyBudget::default(),
    )
    .expect("inspect certificate");
    assert_eq!(
        before_policy.primary_user_id_for_test().as_deref(),
        Some(OLD_USER_ID),
    );
    assert!(before.details.users.iter().all(|user| {
        !signature_is_primary(
            select_effective_certification(&before, user, REFERENCE)
                .expect("select effective certification"),
        )
    }));

    let success = replace_user_id_request(UserIdReplacementInput {
        documents: MutationDocuments {
            private_key: material.private_key_armored.clone(),
            public_key,
            expected_primary_fingerprint: material.fingerprint.clone(),
            candidate_revocation_keys: Vec::new(),
            reference_time_epoch_seconds: REFERENCE,
        },
        old_identity_id: identity_id(13, SECOND_USER_ID.as_bytes()),
        new_user_id: NEW_USER_ID.to_owned(),
    })
    .expect("replace secondary identity");
    assert!(success.changed);
    assert_eq!(success.primary_user_id, OLD_USER_ID);

    let artifact = RawPacketStream::parse(&success.replacement_certificate_armored, 8)
        .expect("parse replacement artifact");
    let artifact_tags = artifact
        .packets()
        .iter()
        .map(|packet| packet.tag())
        .collect::<Vec<_>>();
    assert_eq!(artifact_tags.iter().filter(|tag| **tag == 13).count(), 3);
    assert_eq!(artifact_tags.iter().filter(|tag| **tag == 2).count(), 3);

    let updated = success.key_material;
    let reparsed = parse_single_public(&updated.public_key_armored).expect("parse updated");
    let candidates = all_components(std::slice::from_ref(&reparsed));
    let policy = validate_certificate(
        &reparsed,
        &candidates,
        REFERENCE,
        &mut OpenPgpPolicyBudget::default(),
    )
    .expect("inspect updated certificate");
    assert_eq!(policy.authenticated_user_ids().count(), 2);
    assert!(
        policy
            .authenticated_user_ids()
            .any(|user_id| user_id.packet_body() == OLD_USER_ID.as_bytes()),
    );
    assert!(
        policy
            .authenticated_user_ids()
            .any(|user_id| user_id.packet_body() == NEW_USER_ID.as_bytes()),
    );
    assert_eq!(
        policy.primary_user_id_for_test().as_deref(),
        Some(OLD_USER_ID),
    );
    let primary_user = reparsed
        .details
        .users
        .iter()
        .find(|user| user.id.as_str() == Some(OLD_USER_ID))
        .expect("find preserved primary");
    assert!(signature_is_primary(
        select_effective_certification(&reparsed, primary_user, REFERENCE)
            .expect("select preserved primary certification"),
    ));
}

#[test]
fn fallback_primary_recertification_preserves_non_revocable_policy() {
    let material = generated_material();
    let public_key = add_secondary_user_id(&material, true, true, false);
    let before = parse_single_public(&public_key).expect("parse certificate");
    let before_primary = before
        .details
        .users
        .iter()
        .find(|user| user.id.as_str() == Some(OLD_USER_ID))
        .expect("find fallback primary");
    assert!(!signature_is_revocable(
        select_effective_certification(&before, before_primary, REFERENCE)
            .expect("select non-revocable certification"),
    ));

    let success = replace_user_id_request(UserIdReplacementInput {
        documents: MutationDocuments {
            private_key: material.private_key_armored.clone(),
            public_key,
            expected_primary_fingerprint: material.fingerprint.clone(),
            candidate_revocation_keys: Vec::new(),
            reference_time_epoch_seconds: REFERENCE,
        },
        old_identity_id: identity_id(13, SECOND_USER_ID.as_bytes()),
        new_user_id: NEW_USER_ID.to_owned(),
    })
    .expect("replace secondary identity");

    let updated = success.key_material;
    let reparsed = parse_single_public(&updated.public_key_armored).expect("parse updated");
    let primary_user = reparsed
        .details
        .users
        .iter()
        .find(|user| user.id.as_str() == Some(OLD_USER_ID))
        .expect("find preserved primary");
    let effective = select_effective_certification(&reparsed, primary_user, REFERENCE)
        .expect("select preserved certification");
    assert!(signature_is_primary(effective));
    assert!(!signature_is_revocable(effective));
    let revocable = effective
        .config()
        .expect("V4 signature configuration")
        .hashed_subpackets
        .iter()
        .rev()
        .find(|subpacket| matches!(&subpacket.data, SubpacketData::Revocable(_)))
        .expect("preserved revocable subpacket");
    assert!(revocable.is_critical);
    assert!(matches!(&revocable.data, SubpacketData::Revocable(false)));
}

#[test]
fn replacing_secondary_does_not_recertify_explicit_primary() {
    let material = generated_material();
    let public_key = add_secondary_user_id(&material, false, false, false);
    let before = parse_single_public(&public_key).expect("parse certificate");
    let primary_signature_count = before.details.users[0].signatures.len();

    let success = replace_user_id_request(UserIdReplacementInput {
        documents: MutationDocuments {
            private_key: material.private_key_armored.clone(),
            public_key,
            expected_primary_fingerprint: material.fingerprint.clone(),
            candidate_revocation_keys: Vec::new(),
            reference_time_epoch_seconds: REFERENCE,
        },
        old_identity_id: identity_id(13, SECOND_USER_ID.as_bytes()),
        new_user_id: NEW_USER_ID.to_owned(),
    })
    .expect("replace secondary identity");
    assert_eq!(success.primary_user_id, OLD_USER_ID);

    let artifact = RawPacketStream::parse(&success.replacement_certificate_armored, 8)
        .expect("parse replacement artifact");
    let artifact_tags = artifact
        .packets()
        .iter()
        .map(|packet| packet.tag())
        .collect::<Vec<_>>();
    assert_eq!(artifact_tags.iter().filter(|tag| **tag == 13).count(), 2);
    assert_eq!(artifact_tags.iter().filter(|tag| **tag == 2).count(), 2);

    let updated = success.key_material;
    let reparsed = parse_single_public(&updated.public_key_armored).expect("parse updated");
    let primary_user = reparsed
        .details
        .users
        .iter()
        .find(|user| user.id.as_str() == Some(OLD_USER_ID))
        .expect("find explicit primary");
    assert_eq!(primary_user.signatures.len(), primary_signature_count);
}

#[test]
fn validates_user_id_content_and_utf8_byte_limit_before_signing() {
    let material = generated_material();
    let request = |new_user_id: &str| UserIdReplacementInput {
        documents: MutationDocuments {
            private_key: material.private_key_armored.clone(),
            public_key: material.public_key_armored.clone(),
            expected_primary_fingerprint: material.fingerprint.clone(),
            candidate_revocation_keys: Vec::new(),
            reference_time_epoch_seconds: REFERENCE,
        },
        old_identity_id: identity_id(13, OLD_USER_ID.as_bytes()),
        new_user_id: new_user_id.to_owned(),
    };

    assert!(matches!(
        replace_user_id_request(request(OLD_USER_ID)),
        Err(UserIdMutationFailure::SameIdentity),
    ));
    assert!(matches!(
        replace_user_id_request(request(" \t ")),
        Err(UserIdMutationFailure::InvalidNewUserId),
    ));
    assert!(matches!(
        replace_user_id_request(request("New\u{0000}Identity")),
        Err(UserIdMutationFailure::InvalidNewUserId),
    ));

    // The limit is bytes, not characters: these values contain only 512/513
    // characters, but occupy 1024/1026 bytes after UTF-8 encoding.
    let at_limit = "é".repeat(512);
    assert_eq!(at_limit.len(), 1024);
    let success = replace_user_id_request(request(&at_limit))
        .expect("a User ID at the UTF-8 byte limit can be certified");
    let updated = parse_single_public(&success.key_material.public_key_armored)
        .expect("parse certificate after replacement");
    assert!(
        updated
            .details
            .users
            .iter()
            .any(|user| user.id.as_str() == Some(at_limit.as_str())),
    );

    let over_limit = "é".repeat(513);
    assert_eq!(over_limit.len(), 1026);
    assert!(matches!(
        replace_user_id_request(request(&over_limit)),
        Err(UserIdMutationFailure::InvalidNewUserId),
    ));
}

#[test]
fn replacement_waits_for_clock_and_is_effective_when_returned() {
    let material = generated_material();
    let request = |time| UserIdReplacementInput {
        documents: MutationDocuments {
            private_key: material.private_key_armored.clone(),
            public_key: material.public_key_armored.clone(),
            expected_primary_fingerprint: material.fingerprint.clone(),
            candidate_revocation_keys: Vec::new(),
            reference_time_epoch_seconds: time,
        },
        old_identity_id: identity_id(13, OLD_USER_ID.as_bytes()),
        new_user_id: NEW_USER_ID.to_owned(),
    };
    assert!(
        matches!(replace_user_id_request(request(CREATED)), Err(UserIdMutationFailure::RetryAt(time)) if time == CREATED + 1)
    );
    let success = replace_user_id_request(request(CREATED + 1)).expect("retry after predecessor");
    assert_eq!(success.effective_at_epoch_seconds, CREATED + 1);
    let public = parse_single_public(&success.key_material.public_key_armored).expect("public");
    let candidates = all_components(std::slice::from_ref(&public));
    let policy = validate_certificate(
        &public,
        &candidates,
        CREATED + 1,
        &mut OpenPgpPolicyBudget::default(),
    )
    .expect("current policy");
    assert!(
        policy
            .user_id(OLD_USER_ID.as_bytes())
            .unwrap()
            .revocation_status
            .is_revoked()
    );
    assert_eq!(
        policy.primary_user_id_for_test().as_deref(),
        Some(NEW_USER_ID)
    );
}
