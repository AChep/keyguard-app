//! RFC 9980 composite keys: interoperability with Sequoia's fixtures and
//! round trips through the AWS-LC private operations.

use super::*;
use crate::openpgp::adapter::wire::{
    OpenPgpAgentOperation, OpenPgpKeyComponentIndexV2, OpenPgpKeyVersion, OpenPgpPolicyUse,
    OpenPgpPublicKeyInfo, OpenPgpPublicKeyParseRequest, OpenPgpPublicKeyParseResult,
    OpenPgpRenewalAuthorization, open_pgp_public_key_parse_result,
};
use crate::openpgp::crypto::pq::{
    AwsLcPqSecretKey, aws_lc_decapsulations, is_ml_dsa_algorithm, is_ml_kem_algorithm,
    is_pq_algorithm,
};
use crate::openpgp::crypto::secret::{OpenPgpSecretSigner, SecretPacketRef};
use crate::openpgp::format::hex_upper;
use crate::openpgp::key::{secret_primary_from_params, secret_subkey_from_params};

/// 2027-01-01. The fixture keys date from 2026-01-01 and never expire; the
/// signatures inside the Sequoia messages date from 2026-12-11.
const REFERENCE_TIME: u64 = 1_798_761_600;
const SQ_PLAINTEXT: &[u8] = b"RFC 9980 interoperability fixture\n";

const MLDSA65_SECRET: &[u8] =
    include_bytes!("../../../../../tests/fixtures/openpgp/rfc9980-mldsa65-secret.asc");
const MLDSA87_SECRET: &[u8] =
    include_bytes!("../../../../../tests/fixtures/openpgp/rfc9980-mldsa87-secret.asc");
const MLKEM768_V4_SECRET: &[u8] =
    include_bytes!("../../../../../tests/fixtures/openpgp/rfc9980-mlkem768-v4-secret.asc");

struct Fixture {
    label: &'static str,
    secret: &'static [u8],
    message: &'static [u8],
    signing_fingerprint: &'static str,
    encryption_fingerprint: &'static str,
}

const FIXTURES: [Fixture; 3] = [
    Fixture {
        label: "ML-DSA-65+Ed25519 / ML-KEM-768+X25519",
        secret: MLDSA65_SECRET,
        message: include_bytes!(
            "../../../../../tests/fixtures/openpgp/rfc9980-mldsa65-message.asc"
        ),
        signing_fingerprint: "DDFF0221FC88B306EE193F24C3B21A37FBA92A8EC88CD2674E18FABDD57D6791",
        encryption_fingerprint: "71644D35BD0FE6B8BCC215D74BB90EB57E417EAFE574DB65C67AA6CF9A606B33",
    },
    Fixture {
        label: "ML-DSA-87+Ed448 / ML-KEM-1024+X448",
        secret: MLDSA87_SECRET,
        message: include_bytes!(
            "../../../../../tests/fixtures/openpgp/rfc9980-mldsa87-message.asc"
        ),
        signing_fingerprint: "55D4A307A9B5EFD5EA0BDAB5E4070A1ADDF33CDFAFEE56543FDA0C818B9D9D7B",
        encryption_fingerprint: "5CEF4C0287400A79060667794D075830692A0C5E5E863A5CB07070B8CFD8D39B",
    },
    Fixture {
        label: "v4 Ed25519 / ML-KEM-768+X25519",
        secret: MLKEM768_V4_SECRET,
        message: include_bytes!(
            "../../../../../tests/fixtures/openpgp/rfc9980-mlkem768-v4-message.asc"
        ),
        signing_fingerprint: "5147EE48D871B274868FC337C85166099EA72505",
        encryption_fingerprint: "CCCF8B765C270828E9B8184FAA7A3B1F170FDCA4",
    },
];

fn import_fixture(secret: &[u8]) -> OpenPgpKeyMaterial {
    imported_material(
        OpenPgpKeyImportResult::decode(
            import_key_request(OpenPgpKeyImportRequest {
                key_data: secret.to_vec(),
                passphrases_utf8: Vec::new(),
                reference_time_epoch_seconds: Some(REFERENCE_TIME),
            })
            .expect("import RFC 9980 fixture")
            .as_slice(),
        )
        .expect("decode RFC 9980 import result"),
    )
}

fn decrypt_with(
    content: Vec<u8>,
    material: &OpenPgpKeyMaterial,
) -> Result<OpenPgpDecryptResult, String> {
    decrypt_at(content, material, Some(REFERENCE_TIME))
}

/// `reference_time` None is the wall clock, for messages signed now.
fn decrypt_at(
    content: Vec<u8>,
    material: &OpenPgpKeyMaterial,
    reference_time: Option<u64>,
) -> Result<OpenPgpDecryptResult, String> {
    decrypt_request(OpenPgpDecryptRequest {
        content,
        private_keys: vec![material.private_key_armored.clone()],
        verification_public_keys: vec![material.public_key_armored.clone()],
        reference_time_epoch_seconds: reference_time,
        allow_signed_only: None,
    })
    .map(|result| OpenPgpDecryptResult::decode(result.as_slice()).expect("decode decryption"))
    .map_err(|error| error.to_string())
}

/// Encrypts `content` to `material` at the reference time, signed by it
/// when `signed`.
fn encrypt(
    material: &OpenPgpKeyMaterial,
    content: &[u8],
    signed: bool,
) -> Result<OpenPgpEncryptResult, OpenPgpWriteError> {
    encrypt_request(OpenPgpEncryptRequest {
        content: content.to_vec(),
        public_keys: vec![material.public_key_armored.clone()],
        signing_private_key: signed.then(|| material.private_key_armored.clone()),
        preferred_signing_fingerprint: String::new(),
        file_name: String::new(),
        armored: false,
        literal_time_epoch_seconds: None,
        reference_time_epoch_seconds: Some(REFERENCE_TIME),
        enable_compression: Some(false),
        candidate_revocation_keys: Vec::new(),
    })
    .map(|bytes| OpenPgpEncryptResult::decode(bytes.as_slice()).expect("decode encryption"))
}

fn encrypt_signed(material: &OpenPgpKeyMaterial, content: &[u8]) -> OpenPgpEncryptResult {
    encrypt(material, content, true).expect("encrypt for RFC 9980 recipient")
}

fn sign_detached_at(
    material: &OpenPgpKeyMaterial,
    content: &[u8],
    time: u64,
) -> Result<Vec<u8>, OpenPgpWriteError> {
    sign_request(OpenPgpSignRequest {
        kind: OpenPgpSignKind::Detached as i32,
        content: content.to_vec(),
        private_key: material.private_key_armored.clone(),
        preferred_fingerprint: String::new(),
        armored: false,
        signature_time_epoch_seconds: Some(time),
        reference_time_epoch_seconds: Some(time),
        candidate_revocation_keys: Vec::new(),
    })
}

fn sign_detached(material: &OpenPgpKeyMaterial, content: &[u8]) -> Vec<u8> {
    sign_detached_at(material, content, REFERENCE_TIME).expect("sign with RFC 9980 key")
}

/// Verifies a detached signature at `reference_time`, or now for `None`.
fn verify_detached_at(
    material: &OpenPgpKeyMaterial,
    content: &[u8],
    signature: &[u8],
    reference_time: Option<u64>,
) -> OpenPgpVerification {
    OpenPgpVerification::decode(
        crate::openpgp::adapter::verify(OpenPgpVerifyRequest {
            kind: OpenPgpVerifyKind::Detached as i32,
            content: content.to_vec(),
            signature: signature.to_vec(),
            public_keys: vec![material.public_key_armored.clone()],
            reference_time_epoch_seconds: reference_time,
        })
        .expect("verify RFC 9980 detached signature")
        .as_slice(),
    )
    .expect("decode RFC 9980 verification")
}

fn verify_detached_at_reference(
    material: &OpenPgpKeyMaterial,
    content: &[u8],
    signature: &[u8],
) -> OpenPgpVerification {
    verify_detached_at(material, content, signature, Some(REFERENCE_TIME))
}

fn secret_key(material: &OpenPgpKeyMaterial) -> SignedSecretKey {
    SignedSecretKey::from_reader_single(Cursor::new(material.private_key_armored.as_slice()))
        .expect("parse RFC 9980 secret key")
        .0
}

/// Index of the ML-KEM subkey in a fixture or generated key.
fn ml_kem_subkey_index(secret: &SignedSecretKey) -> usize {
    secret
        .secret_subkeys
        .iter()
        .position(|subkey| is_ml_kem_algorithm(subkey.key.algorithm()))
        .expect("ML-KEM subkey")
}

fn components(material: &OpenPgpKeyMaterial) -> Vec<OpenPgpKeyComponentIndexV2> {
    let mut resolution = OpenPgpMetadataResolveResult::decode(
        crate::openpgp::adapter::resolve_metadata(OpenPgpMetadataResolveRequest {
            private_key_data: Some(material.private_key_armored.clone()),
            public_key_data: Some(material.public_key_armored.clone()),
            normalized_fingerprint: material.fingerprint.clone(),
            candidate_revocation_keys: Vec::new(),
            reference_time_epoch_seconds: Some(REFERENCE_TIME),
        })
        .expect("resolve RFC 9980 metadata")
        .as_slice(),
    )
    .expect("decode RFC 9980 metadata")
    .resolution
    .expect("RFC 9980 metadata resolution");
    resolution
        .certificates
        .swap_remove(0)
        .index
        .expect("RFC 9980 certificate index")
        .components
}

/// Byte offset of the ECDH ciphertext in a v6 PKESK body addressed to a key
/// with a `fingerprint_len`-byte fingerprint: version, length, key version,
/// fingerprint, algorithm.
fn pkesk_ecdh_offset(fingerprint_len: usize) -> usize {
    3 + fingerprint_len + 1
}

fn seipd_v2_ciphersuite(message: &[u8]) -> (SymmetricKeyAlgorithm, AeadAlgorithm) {
    let packets =
        RawPacketStream::parse(message, MAX_OPENPGP_PACKETS).expect("scan RFC 9980 message");
    let seipd = packets
        .packets()
        .iter()
        .find(|packet| packet.tag() == u8::from(Tag::SymEncryptedProtectedData))
        .expect("SEIPD packet");
    // Version, cipher, AEAD mode, chunk size, salt.
    let header = packets.body_to_vec(seipd);
    assert_eq!(header[0], 2, "SEIPDv2");
    (
        SymmetricKeyAlgorithm::from(header[1]),
        AeadAlgorithm::from(header[2]),
    )
}

#[test]
fn sequoia_messages_decrypt_and_verify() {
    for fixture in &FIXTURES {
        let material = import_fixture(fixture.secret);
        let secret = secret_key(&material);
        let algorithm = secret.secret_subkeys[ml_kem_subkey_index(&secret)]
            .key
            .algorithm();
        let decapsulations = aws_lc_decapsulations(algorithm);
        let decrypted = decrypt_with(fixture.message.to_vec(), &material)
            .unwrap_or_else(|error| panic!("{}: {error}", fixture.label));
        assert_eq!(decrypted.data, SQ_PLAINTEXT, "{}", fixture.label);
        // rPGP could decrypt these too; the private operation must be AWS-LC's.
        assert!(
            aws_lc_decapsulations(algorithm) > decapsulations,
            "{}",
            fixture.label,
        );
        assert_eq!(
            decrypted.decryption_key_fingerprint.as_deref(),
            Some(fixture.encryption_fingerprint),
            "{}",
            fixture.label,
        );
        let verification = decrypted.verification.as_ref().expect("inline signature");
        assert_eq!(
            verification.status,
            OpenPgpVerificationStatus::Valid as i32,
            "{}",
            fixture.label,
        );
        assert_eq!(
            verification.fingerprint.as_deref(),
            Some(fixture.signing_fingerprint),
            "{}",
            fixture.label,
        );
    }
}

#[test]
fn sequoia_detached_ml_dsa_signature_verifies() {
    let material = import_fixture(MLDSA65_SECRET);
    let body = include_bytes!("../../../../../tests/fixtures/openpgp/detached-body.txt");
    let signature = include_bytes!(
        "../../../../../tests/fixtures/openpgp/rfc9980-mldsa65-detached-signature.asc"
    );
    let verification = verify_detached_at_reference(&material, body, signature);
    assert_eq!(verification.status, OpenPgpVerificationStatus::Valid as i32);
    assert_eq!(
        verification.fingerprint.as_deref(),
        Some(FIXTURES[0].signing_fingerprint),
    );

    let mut tampered = body.to_vec();
    tampered[0] ^= 1;
    let verification = verify_detached_at_reference(&material, &tampered, signature);
    assert_eq!(
        verification.status,
        OpenPgpVerificationStatus::Invalid as i32
    );
}

#[test]
fn ml_dsa_signatures_from_aws_lc_verify_in_rpgp_and_keyguard() {
    let content = b"RFC 9980 detached signature";
    for fixture in &FIXTURES[..2] {
        let material = import_fixture(fixture.secret);
        let signature = sign_detached(&material, content);
        let (parsed, _) = DetachedSignature::from_reader_single(Cursor::new(&signature))
            .expect("parse RFC 9980 signature");
        assert_eq!(parsed.signature.version(), SignatureVersion::V6);
        let hash = parsed.signature.hash_alg().expect("signature hash");
        assert!(
            hash.digest_size().is_some_and(|size| size >= 32),
            "{hash:?}"
        );

        // rPGP's RustCrypto verifier is the independent control.
        let certificate: SignedPublicKey = secret_key(&material).into();
        let signer = certificate
            .public_subkeys
            .iter()
            .find(|subkey| {
                hex_upper(subkey.key.fingerprint().as_bytes()) == fixture.signing_fingerprint
            })
            .expect("RFC 9980 signing subkey");
        parsed
            .verify(&signer.key, &content[..])
            .unwrap_or_else(|error| panic!("{}: rPGP verify: {error}", fixture.label));

        let verification = verify_detached_at_reference(&material, content, &signature);
        assert_eq!(
            verification.status,
            OpenPgpVerificationStatus::Valid as i32,
            "{}",
            fixture.label,
        );
    }
}

#[test]
fn ml_dsa_keys_sign_through_aws_lc() {
    for fixture in &FIXTURES[..2] {
        let secret = secret_key(&import_fixture(fixture.secret));
        let packets = std::iter::once(SecretPacketRef::Primary(&secret.primary_key)).chain(
            secret
                .secret_subkeys
                .iter()
                .map(|subkey| SecretPacketRef::Subkey(&subkey.key)),
        );
        let mut ml_dsa_keys = 0;
        for packet in packets {
            let ml_dsa = is_ml_dsa_algorithm(packet.algorithm());
            let Ok(signer) = OpenPgpSecretSigner::for_packet(packet) else {
                assert!(!ml_dsa, "{}", fixture.label);
                continue;
            };
            assert_eq!(
                signer.signs_with_aws_lc_ml_dsa(),
                ml_dsa,
                "{}",
                fixture.label
            );
            ml_dsa_keys += usize::from(ml_dsa);
        }
        assert_eq!(ml_dsa_keys, 2, "{}", fixture.label);
    }
}

/// Re-encodes the ML-DSA hint that ends a binary detached signature with one
/// index repeated, which ml-dsa 0.0.4 decodes to the same hint. Returns
/// `false`, leaving the signature unchanged, when the hint has no index to
/// repeat or no spare slot to repeat it in.
fn repeat_hint_index(signature: &mut [u8], omega: usize, polynomials: usize) -> bool {
    let hint = signature.len() - omega - polynomials;
    let (indices, ends) = signature[hint..].split_at_mut(omega);
    let start_of = |ends: &[u8], polynomial: usize| {
        polynomial
            .checked_sub(1)
            .map_or(0, |previous| usize::from(ends[previous]))
    };
    let total = usize::from(ends[polynomials - 1]);
    if total >= omega {
        return false;
    }
    let Some(polynomial) = (0..polynomials)
        .find(|&polynomial| usize::from(ends[polynomial]) > start_of(ends, polynomial))
    else {
        return false;
    };
    let start = start_of(ends, polynomial);
    indices.copy_within(start..total, start + 1);
    for end in &mut ends[polynomial..] {
        *end += 1;
    }
    true
}

#[test]
fn ml_dsa_signatures_with_a_repeated_hint_index_are_rejected() {
    let content = b"RFC 9980 non-canonical hint";
    for (fixture, omega, polynomials) in [(&FIXTURES[0], 55, 6), (&FIXTURES[1], 75, 8)] {
        let material = import_fixture(fixture.secret);
        // ML-DSA signing is randomized, and about one valid signature in a
        // hundred fills every hint slot; signing again draws a new one.
        let signature = (0..32)
            .find_map(|_| {
                let mut signature = sign_detached(&material, content);
                repeat_hint_index(&mut signature, omega, polynomials).then_some(signature)
            })
            .expect("a signature with a spare hint slot");

        // rPGP alone still accepts it: the decoded hint is unchanged.
        let (parsed, _) = DetachedSignature::from_reader_single(Cursor::new(&signature))
            .expect("parse re-encoded signature");
        let certificate: SignedPublicKey = secret_key(&material).into();
        let signer = certificate
            .public_subkeys
            .iter()
            .find(|subkey| {
                hex_upper(subkey.key.fingerprint().as_bytes()) == fixture.signing_fingerprint
            })
            .expect("RFC 9980 signing subkey");
        assert!(
            parsed.verify(&signer.key, &content[..]).is_ok(),
            "{}",
            fixture.label,
        );

        let verification = verify_detached_at_reference(&material, content, &signature);
        assert_ne!(
            verification.status,
            OpenPgpVerificationStatus::Valid as i32,
            "{}",
            fixture.label,
        );
    }
}

#[test]
fn ml_kem_messages_round_trip_through_aws_lc() {
    let plaintext = b"RFC 9980 encrypted round trip";
    for fixture in &FIXTURES {
        let material = import_fixture(fixture.secret);
        let encrypted = encrypt_signed(&material, plaintext);
        // The fixtures advertise SEIPDv2, so every message carries a v6 PKESK.
        assert_eq!(
            encrypted.protection_mode,
            OpenPgpProtectionMode::SeipdV2Aead as i32,
            "{}",
            fixture.label,
        );
        // They list no AEAD ciphersuites; RFC 9980 section 7.1 implies
        // AES-256/OCB for a certificate with a PQ key.
        assert_eq!(
            seipd_v2_ciphersuite(&encrypted.data),
            (SymmetricKeyAlgorithm::AES256, AeadAlgorithm::Ocb),
            "{}",
            fixture.label,
        );

        // rPGP's RustCrypto ML-KEM is the independent control.
        let mut oracle = Message::from_reader(Cursor::new(encrypted.data.as_slice()))
            .expect("parse RFC 9980 message")
            .0
            .decrypt(&Password::empty(), &secret_key(&material))
            .unwrap_or_else(|error| panic!("{}: rPGP decrypt: {error}", fixture.label));
        let mut expected = Vec::new();
        oracle
            .read_to_end(&mut expected)
            .expect("read rPGP plaintext");
        assert_eq!(expected, plaintext, "{}", fixture.label);

        // The inline signature is made now; verify it now.
        let decrypted = decrypt_at(encrypted.data.clone(), &material, None)
            .unwrap_or_else(|error| panic!("{}: {error}", fixture.label));
        assert_eq!(decrypted.data, plaintext, "{}", fixture.label);
        assert_eq!(
            decrypted
                .verification
                .as_ref()
                .expect("inline signature")
                .status,
            OpenPgpVerificationStatus::Valid as i32,
            "{}",
            fixture.label,
        );
    }
}

#[test]
fn v3_pkesk_to_a_v4_ml_kem_subkey_decrypts_only_with_aes() {
    let material = import_fixture(MLKEM768_V4_SECRET);
    let secret = secret_key(&material);
    let subkey = secret.secret_subkeys[ml_kem_subkey_index(&secret)].public_key();
    let plaintext = b"RFC 9980 SEIPDv1";
    for cipher in [SymmetricKeyAlgorithm::AES128, SymmetricKeyAlgorithm::AES256] {
        let mut rng = AwsLcRng;
        let mut builder =
            MessageBuilder::from_bytes("", plaintext.to_vec()).seipd_v1(&mut rng, cipher);
        builder
            .encrypt_to_key(&mut rng, &subkey)
            .expect("encrypt v3 PKESK to ML-KEM subkey");
        let encrypted = builder.to_vec(rng).expect("serialize SEIPDv1 message");
        let decrypted = decrypt_with(encrypted, &material)
            .unwrap_or_else(|error| panic!("{cipher:?}: {error}"));
        assert_eq!(decrypted.data, plaintext, "{cipher:?}");
    }

    // RFC 9980 section 4.3.1 permits only AES in a v3 ML-KEM PKESK.
    let mut rng = AwsLcRng;
    let mut builder = MessageBuilder::from_bytes("", plaintext.to_vec())
        .seipd_v1(&mut rng, SymmetricKeyAlgorithm::Twofish);
    builder
        .encrypt_to_key(&mut rng, &subkey)
        .expect("encrypt Twofish v3 PKESK");
    let encrypted = builder.to_vec(rng).expect("serialize Twofish message");
    assert!(decrypt_with(encrypted, &material).is_err());
}

#[test]
fn damaged_ml_kem_pkesk_does_not_decrypt() {
    let material = import_fixture(MLDSA65_SECRET);
    let encrypted = encrypt_signed(&material, b"RFC 9980 damaged PKESK").data;
    let ecdh = pkesk_ecdh_offset(32);
    // X25519 ciphertext, ML-KEM ciphertext, wrapped session key.
    for offset in [ecdh, ecdh + 32 + 100, usize::MAX] {
        let damaged =
            rewrite_first_packet_body(&encrypted, Tag::PublicKeyEncryptedSessionKey, |body| {
                let index = offset.min(body.len() - 1);
                body[index] ^= 1;
            });
        assert!(
            decrypt_with(damaged, &material).is_err(),
            "damage at {offset} must not decrypt",
        );
    }
}

#[test]
fn rfc9980_components_never_reach_the_agent() {
    for fixture in &FIXTURES {
        let material = import_fixture(fixture.secret);
        for component in components(&material) {
            let algorithm = PublicKeyAlgorithm::from(
                u8::try_from(component.public_key_algorithm_id).expect("algorithm id"),
            );
            if is_pq_algorithm(algorithm) {
                assert_eq!(
                    component.supports_message_decryption,
                    is_ml_kem_algorithm(algorithm),
                    "{component:?}",
                );
                assert!(component.agent_operations.is_empty(), "{component:?}");
                assert!(component.keygrips.is_empty(), "{component:?}");
                assert!(component.algorithm.starts_with("ML-"), "{component:?}");
            } else {
                // The v4 fixture's Ed25519 keys stay agent-capable.
                assert_eq!(
                    component.agent_operations,
                    vec![OpenPgpAgentOperation::Sign as i32],
                    "{component:?}",
                );
            }
        }
    }
}

/// The certificate summary Keyguard shows for `material` at `time`.
fn key_info_at(material: &OpenPgpKeyMaterial, time: u64) -> OpenPgpPublicKeyInfo {
    let result = OpenPgpPublicKeyParseResult::decode(
        crate::openpgp::adapter::parse_public_key(OpenPgpPublicKeyParseRequest {
            key_data: material.private_key_armored.clone(),
            reference_time_epoch_seconds: Some(time),
        })
        .expect("parse key")
        .as_slice(),
    )
    .expect("decode parsed key");
    match result.result {
        Some(open_pgp_public_key_parse_result::Result::Success(success)) => {
            success.keys.into_iter().next().expect("one parsed key")
        }
        other => panic!("expected a parsed key, got {other:?}"),
    }
}

#[test]
fn slh_dsa_keys_verify_but_never_sign() {
    let created_at = Timestamp::from_secs(TEST_TIME as u32);
    let secret = SecretKeyParamsBuilder::default()
        .version(KeyVersion::V6)
        .key_type(KeyType::SlhDsaShake128f)
        .can_certify(true)
        .can_sign(true)
        .created_at(created_at)
        .primary_user_id("SLH-DSA TEST ONLY <slh-dsa@example.test>".to_owned())
        .passphrase(None)
        .build()
        .expect("build SLH-DSA key parameters")
        .generate(AwsLcRng)
        .expect("generate SLH-DSA key");
    let secret = with_self_signatures_at(secret, created_at);
    assert!(
        OpenPgpSecretSigner::for_packet(SecretPacketRef::Primary(&secret.primary_key)).is_err()
    );

    let material = imported_material(import_secret(&secret));
    let time = TEST_TIME + 1;
    // The certificate is valid then, so only the signer can refuse.
    let info = key_info_at(&material, time);
    assert!(info.authenticated);
    // Every certificate edit is signed by the primary key.
    assert!(!info.can_modify_user_ids);
    assert!(!info.user_id_details.is_empty());
    for identity in &info.user_id_details {
        assert!(!identity.can_replace && !identity.can_revoke && !identity.can_make_primary);
    }
    assert_eq!(info.renewal, OpenPgpRenewalAuthorization::None as i32);

    let content = b"RFC 9980 SLH-DSA";
    assert!(matches!(
        sign_detached_at(&material, content, time),
        Err(OpenPgpWriteError::MissingKey),
    ));

    let signature = DetachedSignature::sign_binary_data(
        AwsLcRng,
        &secret.primary_key,
        &Password::empty(),
        HashAlgorithm::Sha3_256,
        &content[..],
    )
    .expect("rPGP SLH-DSA signature")
    .to_bytes()
    .expect("serialize SLH-DSA signature");
    assert_eq!(
        verify_detached_at(&material, content, &signature, None).status,
        OpenPgpVerificationStatus::Valid as i32,
    );
}

fn generate_pq(version: i32) -> Result<OpenPgpKeyMaterial, OpenPgpWriteError> {
    generate_key_request(OpenPgpKeyGenerateRequest {
        kind: OpenPgpKeyKind::MlDsa65MlKem768 as i32,
        version,
        user_id: "Post-Quantum TEST ONLY <pq@example.test>".to_owned(),
        rsa_bits: 0,
        creation_time_epoch_seconds: TEST_TIME,
        expiration_seconds: None,
    })
    .map(|bytes| OpenPgpKeyMaterial::decode(bytes.as_slice()).expect("decode PQ key material"))
}

#[test]
fn generated_post_quantum_keys_sign_and_decrypt_through_aws_lc() {
    for version in [0, OpenPgpKeyVersion::V4 as i32] {
        assert!(generate_pq(version).is_err(), "version {version}");
    }
    let material = generate_pq(OpenPgpKeyVersion::V6 as i32).expect("generate PQ key");

    // rPGP's RustCrypto ML-DSA checks every AWS-LC self-signature.
    let secret = secret_key(&material);
    secret.verify_bindings().expect("verify PQ self-signatures");
    assert_eq!(secret.primary_key.version(), KeyVersion::V6);
    assert_eq!(
        secret.primary_key.algorithm(),
        PublicKeyAlgorithm::MlDsa65Ed25519
    );
    let algorithms = secret
        .secret_subkeys
        .iter()
        .map(|subkey| subkey.key.algorithm())
        .collect::<Vec<_>>();
    assert_eq!(
        algorithms,
        [
            PublicKeyAlgorithm::MlDsa65Ed25519,
            PublicKeyAlgorithm::MlKem768X25519
        ]
    );
    assert!(
        components(&material)
            .iter()
            .all(|component| component.agent_operations.is_empty())
    );

    let content = b"generated RFC 9980 key";
    let signature = sign_detached(&material, content);
    assert_eq!(
        verify_detached_at_reference(&material, content, &signature).status,
        OpenPgpVerificationStatus::Valid as i32,
    );
    let encrypted = encrypt_signed(&material, content);
    assert_eq!(
        seipd_v2_ciphersuite(&encrypted.data),
        (SymmetricKeyAlgorithm::AES256, AeadAlgorithm::Ocb),
    );
    let decrypted = decrypt_at(encrypted.data, &material, None).expect("decrypt for generated key");
    assert_eq!(decrypted.data, content);
    assert_eq!(
        decrypted
            .verification
            .as_ref()
            .expect("inline signature")
            .status,
        OpenPgpVerificationStatus::Valid as i32,
    );
}

/// A classical v4 host certificate that lists only AES-128 and no AEAD
/// ciphersuites, advertises SEIPDv2 when `seipd_v2`, and has the fixture's
/// ML-KEM-768+X25519 subkey appended with a binding from the host only when
/// `bound`.
fn host_with_ml_kem_subkey(bound: bool, seipd_v2: bool) -> OpenPgpKeyMaterial {
    let created_at = Timestamp::from_secs((REFERENCE_TIME - 365 * 24 * 60 * 60) as u32);
    let host = SecretKeyParamsBuilder::default()
        .version(KeyVersion::V4)
        .key_type(KeyType::Ed25519Legacy)
        .can_certify(true)
        .can_sign(true)
        .feature_seipd_v2(seipd_v2)
        .preferred_symmetric_algorithms(vec![SymmetricKeyAlgorithm::AES128].into())
        .created_at(created_at)
        .primary_user_id("Classical Host <host@example.test>".to_owned())
        .passphrase(None)
        .subkey(
            SubkeyParamsBuilder::default()
                .version(KeyVersion::V4)
                .key_type(KeyType::ECDH(ECCCurve::Curve25519Legacy))
                .can_encrypt(EncryptionCaps::All)
                // Newer than the ML-KEM subkey, so encryption selects it.
                .created_at(Timestamp::from_secs(created_at.as_secs() + 24 * 60 * 60))
                .build()
                .expect("build classical encryption subkey"),
        )
        .build()
        .expect("build classical host")
        .generate(AwsLcRng)
        .expect("generate classical host");
    let mut host = with_self_signatures_at(host, created_at);
    let mut fixture = secret_key(&import_fixture(MLKEM768_V4_SECRET));
    let foreign = fixture
        .secret_subkeys
        .swap_remove(ml_kem_subkey_index(&fixture));
    let signatures = if bound {
        vec![
            subkey_binding_signature(
                SigningKeyRef(&host.primary_key),
                host.primary_key.public_key(),
                foreign.key.public_key(),
                &Password::empty(),
                created_at,
                None,
                false,
                None,
            )
            .expect("bind ML-KEM subkey to the host"),
        ]
    } else {
        // Made by the fixture's primary key, so it fails for the host.
        foreign.signatures
    };
    host.secret_subkeys
        .push(pgp::composed::SignedSecretSubKey::new(
            foreign.key,
            signatures,
        ));
    wire_key_material(encode_key_material(&host).expect("encode host key material"))
}

#[test]
fn only_an_authenticated_pq_subkey_implies_aes_256() {
    let encrypt = |material: &OpenPgpKeyMaterial| {
        encrypt(material, b"RFC 9980 implicit preferences", false)
            .expect("encrypt to the classical host")
            .data
    };
    // RFC 9580 section 5.2.3.15: AES-128/OCB is the implicit ciphersuite.
    assert_eq!(
        seipd_v2_ciphersuite(&encrypt(&host_with_ml_kem_subkey(false, true))),
        (SymmetricKeyAlgorithm::AES128, AeadAlgorithm::Ocb),
    );
    // RFC 9980 section 7.1 applies once the host binds the subkey.
    assert_eq!(
        seipd_v2_ciphersuite(&encrypt(&host_with_ml_kem_subkey(true, true))),
        (SymmetricKeyAlgorithm::AES256, AeadAlgorithm::Ocb),
    );
}

#[test]
fn only_an_authenticated_pq_subkey_implies_aes_256_for_seipd_v1() {
    for (bound, symmetric) in [
        // RFC 9580 section 12.2: AES-128 is the implicit cipher.
        (false, SymmetricKeyAlgorithm::AES128),
        // RFC 9980 section 7.1 applies once the host binds the subkey.
        (true, SymmetricKeyAlgorithm::AES256),
    ] {
        let material = host_with_ml_kem_subkey(bound, false);
        let certificates = parse_public_key_documents(
            std::slice::from_ref(&material.public_key_armored),
            &mut OpenPgpReadBudget::default(),
        )
        .expect("parse the classical host");
        let (_, _, support) = select_recipients(
            &certificates,
            &[],
            REFERENCE_TIME,
            &mut OpenPgpReadBudget::default(),
        )
        .expect("select the classical host");
        let algorithms = select_message_algorithms(&support, false).expect("select algorithms");
        assert_eq!(
            (algorithms.protection_mode, algorithms.symmetric),
            (ProtectionMode::SeipdV1Mdc, symmetric),
            "bound: {bound}",
        );
    }
}

#[test]
fn an_ml_kem_key_never_decapsulates_as_a_primary_key() {
    // v4 ML-KEM-768+X25519, v6 ML-KEM-768+X25519 and v6 ML-KEM-1024+X448.
    for fixture in [MLKEM768_V4_SECRET, MLDSA65_SECRET, MLDSA87_SECRET] {
        let secret = secret_key(&import_fixture(fixture));
        let subkey = &secret.secret_subkeys[ml_kem_subkey_index(&secret)].key;
        assert!(AwsLcPqSecretKey::new(SecretPacketRef::Subkey(subkey)).is_ok());

        let primary = secret_primary_from_params(
            subkey.version(),
            subkey.algorithm(),
            subkey.created_at(),
            subkey.public_params().clone(),
            subkey.secret_params().clone(),
        )
        .expect("ML-KEM primary");
        assert!(
            AwsLcPqSecretKey::new(SecretPacketRef::Primary(&primary)).is_err(),
            "{:?} {:?}",
            subkey.version(),
            subkey.algorithm(),
        );
    }
}

/// The ML-KEM subkey of `fixture`, rebound by its primary key after
/// `edit` rewrites the subkey's public key packet.
fn rebind_ml_kem_subkey(
    fixture: &[u8],
    edit: impl FnOnce(&mut PublicParams),
) -> Result<OpenPgpEncryptResult, OpenPgpWriteError> {
    let mut secret = secret_key(&import_fixture(fixture));
    let index = ml_kem_subkey_index(&secret);
    let original = &secret.secret_subkeys[index].key;
    let mut params = original.public_params().clone();
    edit(&mut params);
    let subkey = secret_subkey_from_params(
        original.version(),
        original.algorithm(),
        original.created_at(),
        params,
        original.secret_params().clone(),
    )
    .expect("rebuilt ML-KEM subkey");
    let binding = subkey_binding_signature(
        SigningKeyRef(&secret.primary_key),
        secret.primary_key.public_key(),
        subkey.public_key(),
        &Password::empty(),
        subkey.created_at(),
        None,
        false,
        None,
    )
    .expect("bind ML-KEM subkey");
    secret.secret_subkeys[index] = pgp::composed::SignedSecretSubKey::new(subkey, vec![binding]);
    let material =
        wire_key_material(encode_key_material(&secret).expect("encode rebound key material"));
    encrypt(&material, b"RFC 9980 recipient ECDH key", false)
}

#[test]
fn low_order_recipient_ecdh_keys_are_not_encrypted_to() {
    // p = 2^255 - 19 and p = 2^448 - 2^224 - 1, little-endian: non-canonical
    // encodings of zero, which the curve crates' own checks miss.
    let mut x25519_p = [0xff_u8; 32];
    x25519_p[0] = 0xed;
    x25519_p[31] = 0x7f;
    let mut x448_p = [0xff_u8; 56];
    x448_p[28] = 0xfe;
    // The rebinding alone keeps the subkey usable.
    for fixture in [MLKEM768_V4_SECRET, MLDSA65_SECRET, MLDSA87_SECRET] {
        assert!(rebind_ml_kem_subkey(fixture, |_| {}).is_ok());
    }
    for (fixture, low_order) in [
        (MLKEM768_V4_SECRET, [0_u8; 32].to_vec()),
        (MLKEM768_V4_SECRET, x25519_p.to_vec()),
        (MLDSA65_SECRET, x25519_p.to_vec()),
        (MLDSA87_SECRET, [0_u8; 56].to_vec()),
        (MLDSA87_SECRET, x448_p.to_vec()),
    ] {
        let result = rebind_ml_kem_subkey(fixture, |params| match params {
            PublicParams::MlKem768X25519(params) => {
                params.x25519_key =
                    x25519_dalek::PublicKey::from(<[u8; 32]>::try_from(&low_order[..]).unwrap());
            }
            PublicParams::MlKem1024X448(params) => {
                params.x448_key = cx448::x448::PublicKey::from_bytes_unchecked(&low_order)
                    .expect("56-byte X448 key");
            }
            _ => unreachable!("ML-KEM public parameters"),
        });
        // rPGP refuses a canonical low-order X448 key while parsing; the
        // policy refuses the rest as recipients.
        assert!(result.is_err(), "{}", hex_upper(&low_order));
    }
}

const RSA_HOST_CREATED_AT: u32 = 1_609_459_200;

/// A v4 RSA certificate from 2021.
fn rsa_host() -> SignedSecretKey {
    let created_at = Timestamp::from_secs(RSA_HOST_CREATED_AT);
    let host = SecretKeyParamsBuilder::default()
        .version(KeyVersion::V4)
        .key_type(KeyType::Rsa(2048))
        .can_certify(true)
        .can_sign(true)
        .created_at(created_at)
        .primary_user_id("Legacy Host <legacy@example.test>".to_owned())
        .passphrase(None)
        .build()
        .expect("build RSA host")
        .generate(AwsLcRng)
        .expect("generate RSA host");
    with_self_signatures_at(host, created_at)
}

/// rPGP dates a generated key's self-signatures at the current time, and the
/// tests evaluate at fixed times, so re-sign them as made at `at`: otherwise
/// they would lie in the future once the clock passes the evaluation time.
fn with_self_signatures_at(mut key: SignedSecretKey, at: Timestamp) -> SignedSecretKey {
    let restamped = |signature: &pgp::packet::Signature| {
        let mut config = signature.config().expect("self-signature config").clone();
        for subpacket in &mut config.hashed_subpackets {
            if matches!(subpacket.data, SubpacketData::SignatureCreationTime(_)) {
                *subpacket = Subpacket::regular(SubpacketData::SignatureCreationTime(at))
                    .expect("signature creation time");
            }
        }
        config
    };
    let primary = &key.primary_key;
    let password = Password::empty();
    key.details.direct_signatures = key
        .details
        .direct_signatures
        .iter()
        .map(|signature| {
            restamped(signature)
                .sign_key(primary, &password, primary.public_key())
                .expect("re-sign direct-key signature")
        })
        .collect();
    for user in &mut key.details.users {
        user.signatures = user
            .signatures
            .iter()
            .map(|signature| {
                restamped(signature)
                    .sign_certification(
                        primary,
                        primary.public_key(),
                        &password,
                        Tag::UserId,
                        &user.id,
                    )
                    .expect("re-sign user ID certification")
            })
            .collect();
    }
    for subkey in &mut key.secret_subkeys {
        subkey.signatures = subkey
            .signatures
            .iter()
            .map(|signature| {
                restamped(signature)
                    .sign_subkey_binding(
                        primary,
                        primary.public_key(),
                        &password,
                        subkey.key.public_key(),
                    )
                    .expect("re-sign subkey binding")
            })
            .collect();
    }
    key
}

/// `host` with the fixture's ML-KEM-768+X25519 key as a subkey from 2021,
/// bound with `hash`.
fn with_ml_kem_subkey(mut host: SignedSecretKey, hash: HashAlgorithm) -> SignedPublicKey {
    let created_at = Timestamp::from_secs(RSA_HOST_CREATED_AT);
    let fixture = secret_key(&import_fixture(MLKEM768_V4_SECRET));
    let foreign = &fixture.secret_subkeys[ml_kem_subkey_index(&fixture)].key;
    let subkey = secret_subkey_from_params(
        KeyVersion::V4,
        PublicKeyAlgorithm::MlKem768X25519,
        created_at,
        foreign.public_params().clone(),
        foreign.secret_params().clone(),
    )
    .expect("rebuilt ML-KEM subkey");
    let mut flags = KeyFlags::default();
    flags.set_encrypt_comms(true);
    flags.set_encrypt_storage(true);
    let mut config =
        SignatureConfig::v4(SignatureType::SubkeyBinding, PublicKeyAlgorithm::RSA, hash);
    config.hashed_subpackets = vec![
        Subpacket::regular(SubpacketData::SignatureCreationTime(created_at))
            .expect("binding creation time"),
        Subpacket::regular(SubpacketData::IssuerFingerprint(
            host.primary_key.fingerprint(),
        ))
        .expect("binding issuer"),
        Subpacket::regular(SubpacketData::KeyFlags(flags)).expect("binding key flags"),
    ];
    let binding = config
        .sign_subkey_binding(
            &host.primary_key,
            host.primary_key.public_key(),
            &Password::empty(),
            subkey.public_key(),
        )
        .expect("bind ML-KEM subkey");
    host.secret_subkeys
        .push(pgp::composed::SignedSecretSubKey::new(
            subkey,
            vec![binding],
        ));
    host.to_public_key()
}

#[test]
fn pq_subkey_bindings_never_accept_legacy_hashes() {
    // 2022-01-01: before Keyguard's SHA-1 cutoff for self-signatures.
    const HISTORICAL: u64 = 1_640_995_200;
    let host = rsa_host();
    for (hash, accepted) in [(HashAlgorithm::Sha1, false), (HashAlgorithm::Sha256, true)] {
        let certificate = with_ml_kem_subkey(host.clone(), hash);
        let packets = crate::openpgp::certificate::parse_single_certificate_packet_set(
            &certificate.to_bytes().expect("serialize RSA host"),
        )
        .expect("parse RSA host packets");
        // Renewal refuses a certificate with a subkey it cannot bind.
        assert_eq!(
            packets.subkeys_are_bound().expect("check subkey bindings"),
            accepted,
            "{hash:?} renewal preflight",
        );
        let exported = packets.finalize().expect("finalize RSA host").bytes;
        let exports_subkey = RawPacketStream::parse(&exported, MAX_OPENPGP_PACKETS)
            .expect("scan exported RSA host")
            .packets()
            .iter()
            .any(|packet| packet.tag() == u8::from(Tag::PublicSubkey));
        assert_eq!(exports_subkey, accepted, "{hash:?} export");

        let candidates = all_components(std::slice::from_ref(&certificate));
        for reference_time in [HISTORICAL, REFERENCE_TIME] {
            let mut budget = OpenPgpPolicyBudget::default();
            let policy =
                validate_certificate(&certificate, &candidates, reference_time, &mut budget)
                    .expect("validate RSA host");
            let subkey = policy.subkey_components().next().expect("ML-KEM subkey");
            let subkey = subkey.policy();
            // RFC 9980 section 7.2: neither authenticated nor renewable.
            assert_eq!(
                subkey.authenticated || subkey.has_template(),
                accepted,
                "{hash:?} at {reference_time}",
            );
        }
    }
}

#[test]
fn a_newer_slh_dsa_subkey_does_not_block_signing() {
    let material = generate_pq(OpenPgpKeyVersion::V6 as i32).expect("generate PQ key");
    let mut secret = secret_key(&material);
    let created_at = Timestamp::from_secs((TEST_TIME + 1) as u32);
    let (public_params, secret_params) = KeyType::SlhDsaShake128f
        .generate(AwsLcRng)
        .expect("generate SLH-DSA subkey");
    let slh_dsa = secret_subkey_from_params(
        KeyVersion::V6,
        PublicKeyAlgorithm::SlhDsaShake128f,
        created_at,
        public_params,
        secret_params,
    )
    .expect("SLH-DSA subkey");
    let slh_dsa_fingerprint = hex_upper(slh_dsa.fingerprint().as_bytes());
    let mut back_signature = SignatureConfig::v6(
        AwsLcRng,
        SignatureType::KeyBinding,
        PublicKeyAlgorithm::SlhDsaShake128f,
        HashAlgorithm::Sha3_256,
    )
    .expect("SLH-DSA back-signature config");
    back_signature.hashed_subpackets = vec![
        Subpacket::regular(SubpacketData::SignatureCreationTime(created_at))
            .expect("back-signature creation time"),
        Subpacket::regular(SubpacketData::IssuerFingerprint(slh_dsa.fingerprint()))
            .expect("back-signature issuer"),
    ];
    let back_signature = back_signature
        .sign_primary_key_binding(
            &slh_dsa,
            slh_dsa.public_key(),
            &Password::empty(),
            secret.primary_key.public_key(),
        )
        .expect("SLH-DSA back-signature");
    let binding = subkey_binding_signature(
        SigningKeyRef(&secret.primary_key),
        secret.primary_key.public_key(),
        slh_dsa.public_key(),
        &Password::empty(),
        created_at,
        None,
        true,
        Some(back_signature),
    )
    .expect("bind SLH-DSA subkey");
    secret
        .secret_subkeys
        .push(pgp::composed::SignedSecretSubKey::new(
            slh_dsa,
            vec![binding],
        ));
    let material = wire_key_material(encode_key_material(&secret).expect("encode key material"));

    // Keyguard verifies SLH-DSA but cannot sign with it, so the metadata must
    // not offer the subkey for new signatures.
    let metadata = OpenPgpMetadataResolveResult::decode(
        crate::openpgp::adapter::resolve_metadata(OpenPgpMetadataResolveRequest {
            private_key_data: Some(material.private_key_armored.clone()),
            public_key_data: Some(material.public_key_armored.clone()),
            normalized_fingerprint: material.fingerprint.clone(),
            candidate_revocation_keys: Vec::new(),
            reference_time_epoch_seconds: Some(TEST_TIME + 2),
        })
        .expect("resolve metadata")
        .as_slice(),
    )
    .expect("decode metadata")
    .resolution
    .expect("metadata");
    let signs_new_data = metadata
        .certificates
        .iter()
        .flat_map(|certificate| &certificate.policy)
        .filter(|policy| {
            policy
                .allowed_new_data_uses
                .contains(&(OpenPgpPolicyUse::SignNewData as i32))
        })
        .map(|policy| policy.fingerprint.as_str())
        .collect::<Vec<_>>();
    assert!(!signs_new_data.is_empty(), "the ML-DSA keys still sign");
    assert!(!signs_new_data.contains(&slh_dsa_fingerprint.as_str()));

    let content = b"RFC 9980 signing past SLH-DSA";
    let signature =
        sign_detached_at(&material, content, TEST_TIME + 2).expect("sign with the ML-DSA subkey");
    let signature = DetachedSignature::from_bytes(signature.as_slice())
        .expect("parse detached signature")
        .signature;
    assert_eq!(
        signature.config().expect("signature config").pub_alg,
        PublicKeyAlgorithm::MlDsa65Ed25519,
    );
}
