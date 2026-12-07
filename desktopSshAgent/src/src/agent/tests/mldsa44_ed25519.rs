//! `ssh-mldsa44-ed25519` host and user keys, with session bindings captured
//! from OpenSSH_10.6p1: `ssh` to a local `sshd` whose host key is
//! `ssh-mldsa44-ed25519` (`host_key.session_bind`) or a certificate over it
//! signed by an `ssh-mldsa44-ed25519` CA (`host_cert.session_bind`), through
//! an agent proxy that recorded the `session-bind@openssh.com` details. The
//! user key and its certificate (`-n test-user`) come from `ssh-keygen`.

use super::*;
use ml_dsa::{ExpandedSigningKey, MlDsa44};
use ssh_encoding::Decode;
use ssh_key::sha2::{Digest, Sha512};
use ssh_key::{Certificate, PublicKey};

const HOST_KEY_BINDING: &[u8] = include_bytes!("mldsa44_ed25519/host_key.session_bind");
const HOST_CERT_BINDING: &[u8] = include_bytes!("mldsa44_ed25519/host_cert.session_bind");
const USER_KEY: &str = include_str!("mldsa44_ed25519/user_key.pub");
const USER_CERT: &str = include_str!("mldsa44_ed25519/user_cert.pub");
const ALGORITHM: &str = "ssh-mldsa44-ed25519";
const CERT_ALGORITHM: &str = "ssh-mldsa44-ed25519-cert";
const ML_DSA_SIGNATURE_BYTES: usize = 2420;
const SIGNATURE_BYTES: usize = 2484;

/// The fields of a session binding, with the signature blob split.
struct Binding {
    host_key_blob: Vec<u8>,
    session_id: Vec<u8>,
    signature_algorithm: Vec<u8>,
    signature: Vec<u8>,
    flag: u8,
}

fn read_string(input: &mut &[u8]) -> Vec<u8> {
    Vec::<u8>::decode(input).unwrap()
}

impl Binding {
    fn parse(mut details: &[u8]) -> Self {
        let host_key_blob = read_string(&mut details);
        let session_id = read_string(&mut details);
        let signature_blob = read_string(&mut details);
        let mut signature_reader = signature_blob.as_slice();
        let signature_algorithm = read_string(&mut signature_reader);
        let signature = read_string(&mut signature_reader);
        assert!(signature_reader.is_empty());
        assert_eq!(details.len(), 1);
        Self {
            host_key_blob,
            session_id,
            signature_algorithm,
            signature,
            flag: details[0],
        }
    }

    fn extension(&self) -> Extension {
        let mut signature_blob = Vec::new();
        push_ssh_string(&mut signature_blob, &self.signature_algorithm);
        push_ssh_string(&mut signature_blob, &self.signature);
        let mut details = Vec::new();
        push_ssh_string(&mut details, &self.host_key_blob);
        push_ssh_string(&mut details, &self.session_id);
        push_ssh_string(&mut details, &signature_blob);
        details.push(self.flag);
        Extension {
            name: SESSION_BIND_EXTENSION.to_owned(),
            details: details.into(),
        }
    }
}

fn captured(details: &[u8]) -> Extension {
    Extension {
        name: SESSION_BIND_EXTENSION.to_owned(),
        details: details.to_vec().into(),
    }
}

fn provider() -> FakeKeyProvider {
    FakeKeyProvider::new(vec![
        SshKey {
            name: "key".to_owned(),
            public_key: USER_KEY.trim().to_owned(),
            key_type: ALGORITHM.to_owned(),
            fingerprint: String::new(),
        },
        SshKey {
            name: "certificate".to_owned(),
            public_key: USER_CERT.trim().to_owned(),
            key_type: CERT_ALGORITHM.to_owned(),
            fingerprint: String::new(),
        },
    ])
    .with_sign_result(SignDataResponse {
        signature: vec![42; SIGNATURE_BYTES],
        algorithm: ALGORITHM.to_owned(),
    })
}

async fn assert_rejected(extension: Extension) {
    let provider = FakeKeyProvider::new(vec![]);
    let mut agent = KeyguardAgent::new(provider);
    let result = agent.extension(extension).await;
    assert!(matches!(result, Err(AgentError::ExtensionFailure)));
    assert!(agent.session_bindings.is_poisoned());
}

#[test]
fn captured_bindings_use_the_composite() {
    for (details, host_key_algorithm) in [
        (HOST_KEY_BINDING, ALGORITHM),
        (HOST_CERT_BINDING, CERT_ALGORITHM),
    ] {
        let binding = Binding::parse(details);
        let mut host_key = binding.host_key_blob.as_slice();
        assert_eq!(read_string(&mut host_key), host_key_algorithm.as_bytes());
        assert_eq!(binding.signature_algorithm, ALGORITHM.as_bytes());
        assert_eq!(binding.signature.len(), SIGNATURE_BYTES);
        assert_eq!(binding.flag, 0);
    }
}

#[tokio::test]
async fn openssh_host_bindings_are_verified() {
    for details in [HOST_KEY_BINDING, HOST_CERT_BINDING] {
        let mut agent = KeyguardAgent::new(FakeKeyProvider::new(vec![]));
        assert!(matches!(agent.extension(captured(details)).await, Ok(None)));
        let context = agent.verified_session_binding_context().unwrap();
        assert_eq!(context.binding_count(), 1);
        assert!(!context.final_is_forwarding());
    }
}

#[tokio::test]
async fn either_tampered_half_is_rejected() {
    for details in [HOST_KEY_BINDING, HOST_CERT_BINDING] {
        // The first byte of the ML-DSA half, the last of the ML-DSA half, and
        // bytes in the Ed25519 half's R and S.
        for index in [
            0,
            ML_DSA_SIGNATURE_BYTES - 1,
            ML_DSA_SIGNATURE_BYTES,
            SIGNATURE_BYTES - 1,
        ] {
            let mut binding = Binding::parse(details);
            binding.signature[index] ^= 1;
            assert_rejected(binding.extension()).await;
        }
    }
}

#[tokio::test]
async fn the_other_session_is_rejected() {
    let mut binding = Binding::parse(HOST_KEY_BINDING);
    binding.session_id[0] ^= 1;
    assert_rejected(binding.extension()).await;
}

#[tokio::test]
async fn halves_of_another_signature_are_rejected() {
    // Both captures are by the same host key over different sessions, so a
    // half from the other capture is a genuine signature, of another session.
    let own = Binding::parse(HOST_KEY_BINDING).signature;
    let other = Binding::parse(HOST_CERT_BINDING).signature;
    let (own_ml_dsa, own_ed25519) = own.split_at(ML_DSA_SIGNATURE_BYTES);
    let (other_ml_dsa, other_ed25519) = other.split_at(ML_DSA_SIGNATURE_BYTES);
    for signature in [
        [own_ml_dsa, other_ed25519].concat(),
        [other_ml_dsa, own_ed25519].concat(),
    ] {
        let mut binding = Binding::parse(HOST_KEY_BINDING);
        binding.signature = signature;
        assert_rejected(binding.extension()).await;
    }
}

#[tokio::test]
async fn wrong_lengths_are_rejected() {
    let signature = Binding::parse(HOST_KEY_BINDING).signature;
    for signature in [
        signature[..SIGNATURE_BYTES - 1].to_vec(),
        [signature.as_slice(), &[0]].concat(),
        signature[..ML_DSA_SIGNATURE_BYTES].to_vec(),
    ] {
        let mut binding = Binding::parse(HOST_KEY_BINDING);
        binding.signature = signature;
        assert_rejected(binding.extension()).await;
    }

    // A host key one byte short or long of the composite.
    let binding = Binding::parse(HOST_KEY_BINDING);
    let mut host_key = binding.host_key_blob.as_slice();
    read_string(&mut host_key);
    let key = read_string(&mut host_key);
    for key in [
        key[..key.len() - 1].to_vec(),
        [key.as_slice(), &[0]].concat(),
    ] {
        let mut binding = Binding::parse(HOST_KEY_BINDING);
        binding.host_key_blob.clear();
        push_ssh_string(&mut binding.host_key_blob, ALGORITHM.as_bytes());
        push_ssh_string(&mut binding.host_key_blob, &key);
        assert_rejected(binding.extension()).await;
    }
}

#[tokio::test]
async fn a_signature_of_another_algorithm_is_rejected() {
    let mut binding = Binding::parse(HOST_KEY_BINDING);
    binding.signature_algorithm = b"ssh-mldsa65-ed25519@example.com".to_vec();
    assert_rejected(binding.extension()).await;

    // The genuine Ed25519 half alone, as an `ssh-ed25519` signature.
    let mut binding = Binding::parse(HOST_KEY_BINDING);
    binding.signature_algorithm = b"ssh-ed25519".to_vec();
    binding.signature = binding.signature[ML_DSA_SIGNATURE_BYTES..].to_vec();
    assert_eq!(binding.signature.len(), 64);
    assert_rejected(binding.extension()).await;
}

/// `M'` of the composite with the empty context string SSH uses.
fn m_prime(message: &[u8]) -> Vec<u8> {
    [
        b"CompositeAlgorithmSignatures2025".as_slice(),
        b"COMPSIG-MLDSA44-Ed25519-SHA512",
        &[0],
        &Sha512::digest(message),
    ]
    .concat()
}

/// A binding of the captured session by a composite host key made here: a
/// fixed ML-DSA-44 half that signs genuinely, and the Ed25519 half
/// `ed25519_public`, whose signature of `M'` `ed25519_sign` returns.
fn composite_binding(
    ed25519_public: [u8; 32],
    ed25519_sign: impl FnOnce(&[u8]) -> [u8; 64],
) -> Binding {
    let mut binding = Binding::parse(HOST_KEY_BINDING);
    let m_prime = m_prime(&binding.session_id);
    let ml_dsa = ExpandedSigningKey::<MlDsa44>::from_seed(&ml_dsa::Seed::from([7; 32]));
    let ml_dsa_signature = ml_dsa
        .sign_deterministic(&m_prime, b"COMPSIG-MLDSA44-Ed25519-SHA512")
        .unwrap()
        .encode();
    let public = [ml_dsa.verifying_key().encode().as_slice(), &ed25519_public].concat();
    binding.host_key_blob.clear();
    push_ssh_string(&mut binding.host_key_blob, ALGORITHM.as_bytes());
    push_ssh_string(&mut binding.host_key_blob, &public);
    binding.signature = [ml_dsa_signature.as_slice(), &ed25519_sign(&m_prime)].concat();
    binding
}

#[tokio::test]
async fn a_small_order_ed25519_half_is_rejected() {
    // A genuine Ed25519 half makes the composite verify.
    let ed25519 = ed25519_dalek::SigningKey::from_bytes(&[9; 32]);
    let genuine = composite_binding(ed25519.verifying_key().to_bytes(), |m_prime| {
        ed25519_dalek::Signer::sign(&ed25519, m_prime).to_bytes()
    });
    let mut agent = KeyguardAgent::new(FakeKeyProvider::new(vec![]));
    assert!(matches!(
        agent.extension(genuine.extension()).await,
        Ok(None)
    ));

    // The identity point as the key, with R = identity and s = 0:
    // [s]B = R + [k]A holds for every message.
    let mut identity = [0_u8; 32];
    identity[0] = 1;
    let mut forged = [0_u8; 64];
    forged[0] = 1;
    let weak = composite_binding(identity, |_| forged);

    // Lenient verification, which the agent used before, accepts the half.
    let lenient = ssh_key::public::Ed25519PublicKey(identity);
    let forged_signature = ssh_key::Signature::new(ssh_key::Algorithm::Ed25519, forged).unwrap();
    assert!(
        signature::Verifier::verify(&lenient, &m_prime(&weak.session_id), &forged_signature)
            .is_ok()
    );
    assert_rejected(weak.extension()).await;
}

#[tokio::test]
async fn keys_and_certificates_are_listed() {
    let mut agent = KeyguardAgent::new(provider());
    let identities = agent.request_identities().await.unwrap();

    assert_eq!(identities.len(), 2);
    let PublicCredential::Key(key) = &identities[0].credential else {
        panic!("expected a key: {:?}", identities[0]);
    };
    assert_eq!(key.algorithm().as_str(), ALGORITHM);
    let PublicCredential::Cert(cert) = &identities[1].credential else {
        panic!("expected a certificate: {:?}", identities[1]);
    };
    assert_eq!(cert.algorithm().as_str(), ALGORITHM);
    assert_eq!(cert.public_key(), key);
}

#[tokio::test]
async fn bound_keys_and_certificates_sign() {
    let key = PublicKey::from_openssh(USER_KEY).unwrap();
    let key_blob = key.to_bytes().unwrap();
    let cert = Certificate::from_openssh(USER_CERT).unwrap();
    let cert_blob = cert.to_bytes().unwrap();
    for host in [HOST_KEY_BINDING, HOST_CERT_BINDING] {
        let binding = Binding::parse(host);
        for (credential, algorithm, blob, listed) in [
            (
                PublicCredential::Key(key.key_data().clone()),
                ALGORITHM,
                &key_blob,
                USER_KEY,
            ),
            (
                PublicCredential::Cert(Box::new(cert.clone())),
                CERT_ALGORITHM,
                &cert_blob,
                USER_CERT,
            ),
            // `ssh` selects the plain agent key, while the bytes to sign
            // carry the certificate from `CertificateFile`.
            (
                PublicCredential::Key(key.key_data().clone()),
                CERT_ALGORITHM,
                &cert_blob,
                USER_KEY,
            ),
        ] {
            let provider = provider();
            let mut agent = KeyguardAgent::new(provider.clone());
            agent.extension(captured(host)).await.unwrap();
            let data = bound_userauth_data_with_key_blob(
                &binding.session_id,
                algorithm,
                blob,
                Some(&binding.host_key_blob),
            );

            let signature = agent
                .sign(SignRequest {
                    credential,
                    data: data.clone(),
                    flags: 0,
                })
                .await
                .unwrap();

            assert_eq!(signature.algorithm().as_str(), ALGORITHM);
            assert_eq!(signature.as_bytes().len(), SIGNATURE_BYTES);
            let request = provider.last_sign_request().unwrap();
            assert_eq!(request.public_key, listed.trim());
            assert_eq!(request.data, data);
        }
    }
}

#[tokio::test]
async fn a_certificate_sign_request_from_the_wire_signs() {
    let cert = Certificate::from_openssh(USER_CERT).unwrap();
    let cert_blob = cert.to_bytes().unwrap();
    let binding = Binding::parse(HOST_KEY_BINDING);
    let provider = provider();
    let mut agent = KeyguardAgent::new(provider.clone());
    agent.extension(captured(HOST_KEY_BINDING)).await.unwrap();
    let data = bound_userauth_data_with_key_blob(
        &binding.session_id,
        CERT_ALGORITHM,
        &cert_blob,
        Some(&binding.host_key_blob),
    );

    // SSH_AGENTC_SIGN_REQUEST as `ssh` sends it: the certificate blob, the
    // data, and no flags.
    let mut wire = Vec::new();
    push_ssh_string(&mut wire, &cert_blob);
    push_ssh_string(&mut wire, &data);
    wire.extend_from_slice(&0_u32.to_be_bytes());
    let request = SignRequest::decode(&mut wire.as_slice()).unwrap();
    let PublicCredential::Cert(decoded) = &request.credential else {
        panic!("expected a certificate: {:?}", request.credential);
    };
    assert_eq!(decoded.to_bytes().unwrap(), cert_blob);

    let signature = agent.sign(request).await.unwrap();
    assert_eq!(signature.algorithm().as_str(), ALGORITHM);
    assert_eq!(signature.as_bytes().len(), SIGNATURE_BYTES);
    let signed = provider.last_sign_request().unwrap();
    assert_eq!(signed.public_key, USER_CERT.trim());
    assert_eq!(signed.data, data);
    assert_eq!(signed.flags, 0);
}

#[tokio::test]
async fn bound_userauth_names_must_match_the_blob() {
    let key = PublicKey::from_openssh(USER_KEY).unwrap();
    let key_blob = key.to_bytes().unwrap();
    let cert = Certificate::from_openssh(USER_CERT).unwrap();
    let cert_blob = cert.to_bytes().unwrap();
    let binding = Binding::parse(HOST_KEY_BINDING);
    for (credential, algorithm, blob) in [
        // The certificate name never selects a plain key, nor the reverse.
        (
            PublicCredential::Key(key.key_data().clone()),
            CERT_ALGORITHM,
            &key_blob,
        ),
        (
            PublicCredential::Cert(Box::new(cert.clone())),
            ALGORITHM,
            &cert_blob,
        ),
        // Nor does an OpenSSH-style `-v01` name OpenSSH does not use.
        (
            PublicCredential::Cert(Box::new(cert.clone())),
            "ssh-mldsa44-ed25519-cert-v01@openssh.com",
            &cert_blob,
        ),
    ] {
        let provider = provider();
        let mut agent = KeyguardAgent::new(provider.clone());
        agent.extension(captured(HOST_KEY_BINDING)).await.unwrap();
        let result = agent
            .sign(SignRequest {
                credential,
                data: bound_userauth_data_with_key_blob(
                    &binding.session_id,
                    algorithm,
                    blob,
                    Some(&binding.host_key_blob),
                ),
                flags: 0,
            })
            .await;
        assert!(result.is_err(), "{algorithm}");
        assert!(provider.last_sign_request().is_none());
    }
}
