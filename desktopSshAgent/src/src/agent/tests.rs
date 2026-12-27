use super::session_binding::{
    HOSTBOUND_PUBLICKEY_METHOD, MAX_SESSION_BINDINGS, MAX_SESSION_ID_LEN, PUBLICKEY_METHOD,
    SESSION_BIND_EXTENSION, SSH2_MSG_USERAUTH_REQUEST, SSH_CONNECTION_SERVICE,
};
use super::*;
use crate::ipc::messages::{
    CallerAuthorization, CallerAuthorizationEvidenceSource, CallerAuthorizationSubject,
    CallerAuthorizationSubjectKind, SignDataRequest, SshKey,
};
use keyguard_agent_identity::PRINCIPAL_FINGERPRINT_LEN;
use signature::Signer;
use ssh_agent_lib::proto::extension::SessionBind;
use ssh_key::private::Ed25519Keypair;
use ssh_key::public::KeyData;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::Mutex;
use tracing::instrument::WithSubscriber;

mod certificate_userauth;
mod ecdsa;
mod forwarded_agent;
mod mldsa44_ed25519;
mod rsa_session_binding;

async fn capture_logs<T>(action: impl std::future::Future<Output = T>) -> (T, String) {
    let output = tempfile::NamedTempFile::new().unwrap();
    let subscriber = tracing_subscriber::fmt()
        .with_max_level(tracing::Level::TRACE)
        .with_ansi(false)
        .with_writer(output.reopen().unwrap())
        .finish();
    let result = action.with_subscriber(subscriber).await;
    (result, std::fs::read_to_string(output.path()).unwrap())
}

// A well-known Ed25519 test public key (generated for testing).
const TEST_ED25519_PUBKEY: &str =
        "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIHLbRWVjaj0MMLgFjoxGc8TFfDfb8rVIeONrdiZpigKW test@keyguard";

#[cfg(windows)]
#[test]
fn windows_fallback_authorization_is_connection_scoped() {
    assert_eq!(unverified_windows_caller().app_name, "Unverified caller");
    let authorization = connection_only_authorization(
        keyguard_agent_identity::ConnectionFingerprint::from_bytes([0xA5; 32]),
    );

    assert_eq!(authorization.connection_fingerprint, vec![0xA5; 32]);
    assert!(authorization.subjects.is_empty());
    assert!(authorization.authorization_context_fingerprint.is_empty());
}

#[cfg(windows)]
#[tokio::test]
async fn windows_factory_supplies_process_evidence_to_the_key_provider() {
    use ssh_agent_lib::agent::{Agent, NamedPipeListener};
    use tokio::net::windows::named_pipe::{ClientOptions, ServerOptions};

    let provider = FakeKeyProvider::new(Vec::new());
    let mut factory = KeyguardAgentFactory::new(provider.clone());
    let mut authorizations = Vec::new();
    for _ in 0..2 {
        let nonce = keyguard_agent_identity::ConnectionFingerprint::generate().unwrap();
        let name = format!(
            r"\\.\pipe\keyguard-factory-test-{}",
            hex::encode(nonce.as_bytes())
        );
        let server = ServerOptions::new()
            .first_pipe_instance(true)
            .create(&name)
            .unwrap();
        let _client = ClientOptions::new().open(&name).unwrap();
        server.connect().await.unwrap();
        let mut session = <KeyguardAgentFactory<_> as Agent<NamedPipeListener>>::new_session(
            &mut factory,
            &server,
        );
        session.request_identities().await.unwrap();
        let caller = provider.last_list_caller().unwrap();
        assert_eq!(caller.pid, std::process::id());
        let authorization = caller.authorization.unwrap();
        assert_eq!(
            authorization.subjects[0].kind,
            CallerAuthorizationSubjectKind::Process as i32
        );
        assert_eq!(
            authorization.subjects[0].evidence_source,
            CallerAuthorizationEvidenceSource::WindowsProcessSnapshot as i32
        );
        authorizations.push(authorization);
    }
    assert_ne!(
        authorizations[0].connection_fingerprint,
        authorizations[1].connection_fingerprint
    );
    assert_eq!(authorizations[0].subjects[0], authorizations[1].subjects[0]);
}

// A second key that is intentionally invalid.
const TEST_INVALID_PUBKEY: &str = "not-a-valid-key";

#[cfg(target_os = "macos")]
#[tokio::test]
async fn exited_macos_peer_is_rejected_before_key_provider_on_repeated_requests() {
    use std::process::Stdio;
    use std::time::Duration;

    let directory = tempfile::tempdir().unwrap();
    let socket_path = directory.path().join("peer.sock");
    let listener = tokio::net::UnixListener::bind(&socket_path).unwrap();
    // A real signed system peer exercises the retained socket/audit-token
    // boundary without touching the user's agent or any private key.
    let mut peer = tokio::process::Command::new("/usr/bin/nc")
        .arg("-U")
        .arg(&socket_path)
        .stdin(Stdio::piped())
        .stdout(Stdio::null())
        .stderr(Stdio::null())
        .kill_on_drop(true)
        .spawn()
        .unwrap();
    let (stream, _) = tokio::time::timeout(Duration::from_secs(5), listener.accept())
        .await
        .unwrap()
        .unwrap();
    let (caller, guard) = keyguard_agent_proto_adapter::caller_from_unix_stream(&stream);
    assert!(caller.is_some(), "authenticated test peer");
    assert!(guard.macos().is_some());
    let provider = FakeKeyProvider::new(vec![]);
    let mut agent = KeyguardAgent::with_caller_guard(provider.clone(), caller, guard);
    peer.kill().await.unwrap();

    for _ in 0..2 {
        assert!(agent.request_identities().await.is_err());
        let pubkey = ssh_key::PublicKey::from_openssh(TEST_ED25519_PUBKEY).unwrap();
        assert!(agent
            .sign(SignRequest {
                credential: PublicCredential::Key(pubkey.key_data().clone()),
                data: vec![1, 2, 3],
                flags: 0,
            })
            .await
            .is_err());
    }
    assert!(provider.last_list_caller().is_none());
    assert!(provider.last_sign_caller().is_none());
}

fn session_bind_extension(seed_byte: u8, session_id: &[u8], is_forwarding: bool) -> Extension {
    session_bind_extension_signed_for(seed_byte, session_id, session_id, is_forwarding)
}

fn session_bind_extension_signed_for(
    seed_byte: u8,
    session_id: &[u8],
    signed_session_id: &[u8],
    is_forwarding: bool,
) -> Extension {
    let keypair = Ed25519Keypair::from_seed(&[seed_byte; 32]);
    let signature = keypair
        .try_sign(signed_session_id)
        .expect("test Ed25519 signature should be valid");

    Extension::new_message(SessionBind {
        host_key: KeyData::Ed25519(keypair.public),
        session_id: session_id.to_vec(),
        signature,
        is_forwarding,
    })
    .expect("test session-bind message should encode")
}

fn with_forwarding_flag(extension: Extension, flag: u8) -> Extension {
    let mut details = extension.details.into_bytes();
    *details
        .last_mut()
        .expect("encoded session-bind includes a forwarding flag") = flag;
    Extension {
        name: extension.name,
        details: details.into(),
    }
}

fn session_bind_host_key_blob(seed_byte: u8) -> Vec<u8> {
    let keypair = Ed25519Keypair::from_seed(&[seed_byte; 32]);
    ssh_key::PublicKey::new(KeyData::Ed25519(keypair.public), "")
        .to_bytes()
        .expect("test host key should encode")
}

fn push_ssh_string(output: &mut Vec<u8>, value: &[u8]) {
    let len = u32::try_from(value.len()).expect("test SSH string fits in u32");
    output.extend_from_slice(&len.to_be_bytes());
    output.extend_from_slice(value);
}

fn bound_userauth_data(
    session_id: &[u8],
    public_key: &KeyData,
    host_key_blob: Option<&[u8]>,
) -> Vec<u8> {
    let public_key_blob = ssh_key::PublicKey::new(public_key.clone(), "")
        .to_bytes()
        .expect("test public key should encode");
    bound_userauth_data_with_key_blob(
        session_id,
        public_key.algorithm().as_str(),
        &public_key_blob,
        host_key_blob,
    )
}

fn bound_userauth_data_with_key_blob(
    session_id: &[u8],
    algorithm: &str,
    public_key_blob: &[u8],
    host_key_blob: Option<&[u8]>,
) -> Vec<u8> {
    let method = if host_key_blob.is_some() {
        HOSTBOUND_PUBLICKEY_METHOD
    } else {
        PUBLICKEY_METHOD
    };

    let mut output = Vec::new();
    push_ssh_string(&mut output, session_id);
    output.push(SSH2_MSG_USERAUTH_REQUEST);
    push_ssh_string(&mut output, b"test-user");
    push_ssh_string(&mut output, SSH_CONNECTION_SERVICE);
    push_ssh_string(&mut output, method);
    output.push(1);
    push_ssh_string(&mut output, algorithm.as_bytes());
    push_ssh_string(&mut output, public_key_blob);
    if let Some(host_key_blob) = host_key_blob {
        push_ssh_string(&mut output, host_key_blob);
    }
    output
}

/// The fields of a session binding, with the signature blob split.
struct Binding {
    host_key_blob: Vec<u8>,
    session_id: Vec<u8>,
    signature_algorithm: Vec<u8>,
    signature: Vec<u8>,
    flag: u8,
}

fn read_string(input: &mut &[u8]) -> Vec<u8> {
    <Vec<u8> as ssh_encoding::Decode>::decode(input).unwrap()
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

async fn assert_rejected(extension: Extension) {
    let provider = FakeKeyProvider::new(vec![]);
    let mut agent = KeyguardAgent::new(provider);
    let result = agent.extension(extension).await;
    assert!(matches!(result, Err(AgentError::ExtensionFailure)));
    assert!(agent.session_bindings.is_poisoned());
}

/// Lists `TEST_ED25519_PUBKEY` and signs with it.
fn test_key_provider() -> FakeKeyProvider {
    FakeKeyProvider::new(vec![SshKey {
        name: "test-key".to_owned(),
        public_key: TEST_ED25519_PUBKEY.to_owned(),
        key_type: "ssh-ed25519".to_owned(),
        fingerprint: String::new(),
    }])
    .with_sign_result(SignDataResponse {
        signature: vec![42; 64],
        algorithm: "ssh-ed25519".to_owned(),
    })
}

/// Asks `TEST_ED25519_PUBKEY` to sign `data`.
fn test_key_request(data: Vec<u8>) -> SignRequest {
    let public_key = ssh_key::PublicKey::from_openssh(TEST_ED25519_PUBKEY).unwrap();
    SignRequest {
        credential: PublicCredential::Key(public_key.key_data().clone()),
        data,
        flags: 0,
    }
}

/// Asks `TEST_ED25519_PUBKEY` to sign in to the session `session_id`.
fn test_key_userauth_request(session_id: &[u8], host_key_blob: Option<&[u8]>) -> SignRequest {
    let public_key = ssh_key::PublicKey::from_openssh(TEST_ED25519_PUBKEY).unwrap();
    let data = bound_userauth_data(session_id, public_key.key_data(), host_key_blob);
    test_key_request(data)
}

/// A caller with every display field and the authorization that lets the app
/// remember an approval.
fn authorized_caller() -> CallerIdentity {
    CallerIdentity {
        pid: 123,
        uid: 456,
        gid: 789,
        process_name: "ssh".to_owned(),
        executable_path: "/usr/bin/ssh".to_owned(),
        app_pid: 321,
        app_name: "Terminal".to_owned(),
        app_bundle_path: "/System/Applications/Utilities/Terminal.app".to_owned(),
        authorization: Some(CallerAuthorization {
            connection_fingerprint: vec![0xa5; PRINCIPAL_FINGERPRINT_LEN],
            subjects: vec![CallerAuthorizationSubject {
                kind: CallerAuthorizationSubjectKind::StableApplication as i32,
                evidence_source: CallerAuthorizationEvidenceSource::MacosCodeSigning as i32,
                fingerprint: vec![0x51; PRINCIPAL_FINGERPRINT_LEN],
            }],
            authorization_context_fingerprint: Vec::new(),
        }),
    }
}

fn authorized_agent(provider: FakeKeyProvider) -> KeyguardAgent<FakeKeyProvider> {
    KeyguardAgent::with_caller(provider, Some(authorized_caller()))
}

/// Asserts that the agent signs `request` and that the approval can be
/// remembered for the bound destination.
async fn assert_signs_rememberable(
    agent: &mut KeyguardAgent<FakeKeyProvider>,
    request: SignRequest,
    label: &str,
) -> Signature {
    let context = agent.verified_session_binding_context().unwrap();
    let context = AuthorizationContextFingerprint::derive(context.cache_context_digest()).unwrap();
    let mut caller = authorized_caller();
    caller
        .authorization
        .as_mut()
        .unwrap()
        .authorization_context_fingerprint = context.into_bytes().to_vec();
    assert_signs_for(agent, request, caller, label).await
}

/// Asserts that the agent signs `request`, but that the approval can't be
/// remembered. The caller keeps its display fields.
async fn assert_signs_unrememberable(
    agent: &mut KeyguardAgent<FakeKeyProvider>,
    request: SignRequest,
    label: &str,
) -> Signature {
    let caller = CallerIdentity {
        authorization: None,
        ..authorized_caller()
    };
    assert_signs_for(agent, request, caller, label).await
}

async fn assert_signs_for(
    agent: &mut KeyguardAgent<FakeKeyProvider>,
    request: SignRequest,
    expected_caller: CallerIdentity,
    label: &str,
) -> Signature {
    // Without authorization to begin with, its absence would prove nothing.
    assert_eq!(agent.caller, Some(authorized_caller()), "{label}");
    let provider = agent.key_provider.clone();
    let (data, flags) = (request.data.clone(), request.flags);

    let signature = agent
        .sign(request)
        .await
        .unwrap_or_else(|error| panic!("{label}: {error:?}"));

    assert_eq!(
        provider.last_sign_caller(),
        Some(expected_caller),
        "{label}"
    );
    let signed = provider.last_sign_request().unwrap();
    assert_eq!(signed.data, data, "{label}");
    assert_eq!(signed.flags, flags, "{label}");
    signature
}

/// A fake `KeyProvider` for testing.
#[derive(Clone)]
struct FakeKeyProvider {
    keys: Vec<SshKey>,
    sign_result: Option<SignDataResponse>,
    should_fail_list: Arc<AtomicBool>,
    should_fail_sign: Arc<AtomicBool>,
    last_list_caller: Arc<Mutex<Option<CallerIdentity>>>,
    last_sign_caller: Arc<Mutex<Option<CallerIdentity>>>,
    last_sign_request: Arc<Mutex<Option<SignDataRequest>>>,
}

use std::sync::Arc;

impl FakeKeyProvider {
    fn new(keys: Vec<SshKey>) -> Self {
        Self {
            keys,
            sign_result: None,
            should_fail_list: Arc::new(AtomicBool::new(false)),
            should_fail_sign: Arc::new(AtomicBool::new(false)),
            last_list_caller: Arc::new(Mutex::new(None)),
            last_sign_caller: Arc::new(Mutex::new(None)),
            last_sign_request: Arc::new(Mutex::new(None)),
        }
    }

    fn with_sign_result(mut self, result: SignDataResponse) -> Self {
        self.sign_result = Some(result);
        self
    }

    fn set_list_failure(&self, fail: bool) {
        self.should_fail_list.store(fail, Ordering::Relaxed);
    }

    fn set_sign_failure(&self, fail: bool) {
        self.should_fail_sign.store(fail, Ordering::Relaxed);
    }

    fn last_list_caller(&self) -> Option<CallerIdentity> {
        self.last_list_caller.lock().ok().and_then(|v| v.clone())
    }

    fn last_sign_caller(&self) -> Option<CallerIdentity> {
        self.last_sign_caller.lock().ok().and_then(|v| v.clone())
    }

    fn last_sign_request(&self) -> Option<SignDataRequest> {
        self.last_sign_request.lock().unwrap().clone()
    }
}

#[ssh_agent_lib::async_trait]
impl KeyProvider for FakeKeyProvider {
    async fn list_keys(&self, caller: Option<CallerIdentity>) -> Result<ListKeysResponse> {
        if let Ok(mut slot) = self.last_list_caller.lock() {
            *slot = caller;
        }
        if self.should_fail_list.load(Ordering::Relaxed) {
            anyhow::bail!("Simulated list_keys failure");
        }
        Ok(ListKeysResponse {
            keys: self.keys.clone(),
        })
    }

    async fn sign_data(
        &self,
        public_key: &str,
        data: &[u8],
        flags: u32,
        caller: Option<CallerIdentity>,
    ) -> Result<SignDataResponse> {
        *self.last_sign_request.lock().unwrap() = Some(SignDataRequest {
            public_key: public_key.to_owned(),
            data: data.to_vec(),
            flags,
            caller: caller.clone(),
        });
        if let Ok(mut slot) = self.last_sign_caller.lock() {
            *slot = caller;
        }
        if self.should_fail_sign.load(Ordering::Relaxed) {
            anyhow::bail!("Simulated sign_data failure");
        }
        self.sign_result
            .clone()
            .ok_or_else(|| anyhow::anyhow!("No sign result configured"))
    }
}

// ================================================================
// parse_openssh_pubkey tests
// ================================================================

#[test]
fn parse_openssh_pubkey_valid_ed25519() {
    let result = parse_openssh_pubkey(TEST_ED25519_PUBKEY);
    assert!(result.is_ok(), "Should parse a valid Ed25519 public key");
}

#[test]
fn parse_openssh_pubkey_invalid_returns_error() {
    let result = parse_openssh_pubkey(TEST_INVALID_PUBKEY);
    assert!(result.is_err(), "Should fail on an invalid public key");
}

#[test]
fn parse_openssh_pubkey_empty_returns_error() {
    let result = parse_openssh_pubkey("");
    assert!(result.is_err(), "Should fail on empty string");
}

// ================================================================
// KeyguardAgent::request_identities tests
// ================================================================

#[tokio::test]
async fn request_identities_returns_valid_keys() {
    let provider = FakeKeyProvider::new(vec![SshKey {
        name: "test-key".to_string(),
        public_key: TEST_ED25519_PUBKEY.to_string(),
        key_type: "ssh-ed25519".to_string(),
        fingerprint: "SHA256:test".to_string(),
    }]);
    let mut agent = KeyguardAgent::new(provider);

    let identities = agent.request_identities().await.unwrap();
    assert_eq!(identities.len(), 1);
    assert_eq!(identities[0].comment, "test-key");
}

#[tokio::test]
async fn request_identities_skips_unparseable_keys() {
    let provider = FakeKeyProvider::new(vec![
        SshKey {
            name: "valid-key".to_string(),
            public_key: TEST_ED25519_PUBKEY.to_string(),
            key_type: "ssh-ed25519".to_string(),
            fingerprint: "".to_string(),
        },
        SshKey {
            name: "bad-key".to_string(),
            public_key: TEST_INVALID_PUBKEY.to_string(),
            key_type: "unknown".to_string(),
            fingerprint: "".to_string(),
        },
    ]);
    let mut agent = KeyguardAgent::new(provider);

    let (result, logs) = capture_logs(agent.request_identities()).await;
    let identities = result.unwrap();
    assert_eq!(identities.len(), 1, "Should skip the unparseable key");
    assert_eq!(identities[0].comment, "valid-key");
    assert!(logs.contains("Failed to parse SSH public key"), "{logs}");
    assert!(!logs.contains("bad-key"), "{logs}");
    assert!(!logs.contains(TEST_INVALID_PUBKEY), "{logs}");
}

#[tokio::test]
async fn request_identities_empty_list() {
    let provider = FakeKeyProvider::new(vec![]);
    let mut agent = KeyguardAgent::new(provider);

    let identities = agent.request_identities().await.unwrap();
    assert!(identities.is_empty());
}

#[tokio::test]
async fn request_identities_ipc_error_returns_failure() {
    let provider = FakeKeyProvider::new(vec![]);
    provider.set_list_failure(true);
    let mut agent = KeyguardAgent::new(provider);

    let (result, logs) = capture_logs(agent.request_identities()).await;
    assert!(result.is_err(), "Should return AgentError on IPC failure");
    assert!(logs.contains("Failed to list keys from Keyguard"), "{logs}");
    assert!(!logs.contains("Simulated list_keys failure"), "{logs}");
}

// ================================================================
// KeyguardAgent::sign tests
// ================================================================

#[tokio::test]
async fn sign_no_matching_key_returns_failure() {
    // Provide one key but request signing with a different pubkey.
    let provider = test_key_provider();
    let mut agent = KeyguardAgent::new(provider.clone());

    // Build a SignRequest with a pubkey that doesn't match any key.
    let request = SignRequest {
        credential: PublicCredential::Key(ssh_key::public::KeyData::Ed25519(
            ssh_key::public::Ed25519PublicKey(Default::default()),
        )),
        data: vec![1, 2, 3],
        flags: 0,
    };

    let result = agent.sign(request).await;
    assert!(result.is_err(), "Should fail when no key matches");
    assert_eq!(provider.last_sign_request(), None);
}

#[tokio::test]
async fn sign_ipc_error_returns_failure() {
    let provider = FakeKeyProvider::new(vec![SshKey {
        name: "test-key".to_string(),
        public_key: TEST_ED25519_PUBKEY.to_string(),
        key_type: "ssh-ed25519".to_string(),
        fingerprint: "".to_string(),
    }])
    .with_sign_result(SignDataResponse {
        signature: vec![0; 64],
        algorithm: "ssh-ed25519".to_string(),
    });
    provider.set_sign_failure(true);

    let mut agent = KeyguardAgent::new(provider);

    // Parse the real pubkey to get the matching KeyData.
    let pubkey = ssh_key::PublicKey::from_openssh(TEST_ED25519_PUBKEY).unwrap();
    let request = SignRequest {
        credential: PublicCredential::Key(pubkey.key_data().clone()),
        data: vec![1, 2, 3],
        flags: 0,
    };

    let (result, logs) = capture_logs(agent.sign(request)).await;
    assert!(result.is_err(), "Should fail when IPC sign fails");
    assert!(logs.contains("Signing request failed"), "{logs}");
    assert!(!logs.contains("Simulated sign_data failure"), "{logs}");
}

#[tokio::test]
async fn sign_preserves_legacy_and_sha2_rsa_wire_signatures() {
    use ssh_encoding::{Decode, Encode};

    let public_key = include_str!(
        "../../../../thirdParty/rust/ssh-key-0.6.7-keyguard/tests/examples/id_rsa_3072.pub"
    );
    let pubkey = ssh_key::PublicKey::from_openssh(public_key).unwrap();
    for (flags, algorithm) in [(0, "ssh-rsa"), (2, "rsa-sha2-256"), (4, "rsa-sha2-512")] {
        let raw_signature = vec![42; 384];
        let provider = FakeKeyProvider::new(vec![SshKey {
            name: "rsa".to_owned(),
            public_key: public_key.to_owned(),
            key_type: "ssh-rsa".to_owned(),
            fingerprint: String::new(),
        }])
        .with_sign_result(SignDataResponse {
            signature: raw_signature.clone(),
            algorithm: algorithm.to_owned(),
        });
        let signature = KeyguardAgent::new(provider)
            .sign(SignRequest {
                credential: PublicCredential::Key(pubkey.key_data().clone()),
                data: vec![1, 2, 3],
                flags,
            })
            .await
            .unwrap();
        let mut wire = Vec::new();
        signature.encode(&mut wire).unwrap();
        let decoded = Signature::decode(&mut wire.as_slice()).unwrap();
        assert_eq!(decoded.algorithm().as_str(), algorithm);
        assert_eq!(decoded.as_bytes(), raw_signature);
    }
}

#[tokio::test]
async fn sign_returns_valid_signature() {
    let fake_sig = vec![42u8; 64];
    let provider = FakeKeyProvider::new(vec![SshKey {
        name: "test-key".to_string(),
        public_key: TEST_ED25519_PUBKEY.to_string(),
        key_type: "ssh-ed25519".to_string(),
        fingerprint: "".to_string(),
    }])
    .with_sign_result(SignDataResponse {
        signature: fake_sig.clone(),
        algorithm: "ssh-ed25519".to_string(),
    });

    let mut agent = KeyguardAgent::new(provider);

    let pubkey = ssh_key::PublicKey::from_openssh(TEST_ED25519_PUBKEY).unwrap();
    let request = SignRequest {
        credential: PublicCredential::Key(pubkey.key_data().clone()),
        data: vec![1, 2, 3],
        flags: 0,
    };

    let (result, logs) = capture_logs(agent.sign(request)).await;
    assert!(result.is_ok(), "Should succeed with valid sign response");
    let sig = result.unwrap();
    assert_eq!(sig.algorithm(), Algorithm::Ed25519);
    assert!(
        logs.contains("Requesting signature from Keyguard"),
        "{logs}"
    );
    assert!(!logs.contains("test-key"), "{logs}");
    assert!(!logs.contains(TEST_ED25519_PUBKEY), "{logs}");
}

/// `value` as a canonical SSH mpint: a 0x00 sign octet precedes a set top bit.
fn mpint(value: &[u8]) -> Vec<u8> {
    let sign: &[u8] = if value[0] & 0x80 == 0 { &[] } else { &[0] };
    let mut output = Vec::new();
    push_ssh_string(&mut output, &[sign, value].concat());
    output
}

async fn sign_with_ecdsa(
    curve: &ecdsa::Curve,
    raw_signature: Vec<u8>,
) -> Result<Signature, AgentError> {
    let provider = FakeKeyProvider::new(vec![SshKey {
        name: "ecdsa".to_owned(),
        public_key: curve.user_key.trim().to_owned(),
        key_type: curve.algorithm.to_owned(),
        fingerprint: String::new(),
    }])
    .with_sign_result(SignDataResponse {
        signature: raw_signature,
        algorithm: curve.algorithm.to_owned(),
    });
    let pubkey = ssh_key::PublicKey::from_openssh(curve.user_key).unwrap();
    KeyguardAgent::new(provider)
        .sign(SignRequest {
            credential: PublicCredential::Key(pubkey.key_data().clone()),
            data: vec![1, 2, 3],
            flags: 0,
        })
        .await
}

#[tokio::test]
async fn sign_accepts_canonical_ecdsa_mpint_pairs_only() {
    use ssh_encoding::{Decode, Encode};

    for curve in &ecdsa::CURVES {
        let size = curve.field_size;
        // The widest r: on P-256 and P-384 it takes a sign octet, while the
        // top octet of a P-521 scalar is at most 0x01. s omits leading zeros.
        let top = if size == 66 { 0x01 } else { 0x80 };
        let r = [&[top][..], &vec![0x5a; size - 1]].concat();
        let s = [0x7f, 0x01];
        let canonical = [mpint(&r), mpint(&s)].concat();
        let signature = sign_with_ecdsa(curve, canonical.clone()).await.unwrap();
        let mut wire = Vec::new();
        signature.encode(&mut wire).unwrap();
        let decoded = Signature::decode(&mut wire.as_slice()).unwrap();
        assert_eq!(decoded.algorithm().as_str(), curve.algorithm);
        assert_eq!(decoded.as_bytes(), canonical);

        let mut superfluous_zero = Vec::new();
        push_ssh_string(&mut superfluous_zero, &[0, 0x7f, 0x01]);
        // Shorter than the field, so the missing sign octet is all that is wrong.
        let mut negative = Vec::new();
        push_ssh_string(&mut negative, &vec![0x80; size - 1]);
        let oversized = vec![0x01; size + 1];
        for (label, raw_signature) in [
            (
                "superfluous leading zero",
                [mpint(&r), superfluous_zero].concat(),
            ),
            ("missing sign octet", [negative, mpint(&s)].concat()),
            ("oversized scalar", [mpint(&r), mpint(&oversized)].concat()),
            ("trailing bytes", [canonical.as_slice(), &[0]].concat()),
        ] {
            let result = sign_with_ecdsa(curve, raw_signature).await;
            assert!(
                matches!(result, Err(AgentError::Other(_))),
                "{}, {label}: {result:?}",
                curve.algorithm
            );
        }
    }
}

#[tokio::test]
async fn caller_identity_is_forwarded_to_provider() {
    let provider = FakeKeyProvider::new(vec![SshKey {
        name: "test-key".to_string(),
        public_key: TEST_ED25519_PUBKEY.to_string(),
        key_type: "ssh-ed25519".to_string(),
        fingerprint: "".to_string(),
    }])
    .with_sign_result(SignDataResponse {
        signature: vec![42u8; 64],
        algorithm: "ssh-ed25519".to_string(),
    });

    let caller = CallerIdentity {
        pid: 123,
        uid: 456,
        gid: 789,
        process_name: "ssh".to_string(),
        executable_path: "/usr/bin/ssh".to_string(),
        app_pid: 321,
        app_name: "Terminal".to_string(),
        app_bundle_path: "/System/Applications/Utilities/Terminal.app".to_string(),
        authorization: None,
    };

    let mut agent = KeyguardAgent::with_caller(provider.clone(), Some(caller.clone()));

    // List keys should forward identity.
    agent.request_identities().await.unwrap();
    assert_eq!(provider.last_list_caller().unwrap().pid, caller.pid);

    // Sign should forward identity.
    let pubkey = ssh_key::PublicKey::from_openssh(TEST_ED25519_PUBKEY).unwrap();
    let request = SignRequest {
        credential: PublicCredential::Key(pubkey.key_data().clone()),
        data: vec![1, 2, 3],
        flags: 0,
    };
    agent.sign(request).await.unwrap();
    assert_eq!(provider.last_sign_caller().unwrap().pid, caller.pid);
}

#[tokio::test]
async fn unbound_connection_keeps_authorization_for_any_data() {
    let mut agent = authorized_agent(test_key_provider());

    assert_signs_for(
        &mut agent,
        test_key_request(vec![1, 2, 3]),
        authorized_caller(),
        "unbound",
    )
    .await;
}

#[tokio::test]
async fn verified_session_binding_partitions_sign_authorization_only() {
    let provider = FakeKeyProvider::new(vec![SshKey {
        name: "test-key".to_string(),
        public_key: TEST_ED25519_PUBKEY.to_string(),
        key_type: "ssh-ed25519".to_string(),
        fingerprint: "".to_string(),
    }])
    .with_sign_result(SignDataResponse {
        signature: vec![42u8; 64],
        algorithm: "ssh-ed25519".to_string(),
    });
    let connection = [0xa5; PRINCIPAL_FINGERPRINT_LEN];
    let caller = CallerIdentity {
        pid: 123,
        uid: 456,
        gid: 789,
        process_name: "ssh".to_string(),
        executable_path: "/usr/bin/ssh".to_string(),
        app_pid: 321,
        app_name: "Terminal".to_string(),
        app_bundle_path: "/System/Applications/Utilities/Terminal.app".to_string(),
        authorization: Some(CallerAuthorization {
            connection_fingerprint: connection.to_vec(),
            subjects: Vec::new(),
            authorization_context_fingerprint: Vec::new(),
        }),
    };
    let mut agent = KeyguardAgent::with_caller(provider.clone(), Some(caller));
    agent
        .extension(session_bind_extension(6, b"bound-sign-session", false))
        .await
        .unwrap();
    let context = agent.verified_session_binding_context().unwrap();
    let expected = AuthorizationContextFingerprint::derive(context.cache_context_digest())
        .expect("verified cache context")
        .into_bytes();
    let pubkey = ssh_key::PublicKey::from_openssh(TEST_ED25519_PUBKEY).unwrap();

    agent
        .sign(SignRequest {
            credential: PublicCredential::Key(pubkey.key_data().clone()),
            data: bound_userauth_data(b"bound-sign-session", pubkey.key_data(), None),
            flags: 0,
        })
        .await
        .unwrap();

    let list_authorization = provider
        .last_list_caller()
        .and_then(|caller| caller.authorization)
        .expect("list caller authorization");
    let sign_authorization = provider
        .last_sign_caller()
        .and_then(|caller| caller.authorization)
        .expect("sign caller authorization");
    assert_eq!(list_authorization.connection_fingerprint, connection);
    assert_eq!(sign_authorization.connection_fingerprint, connection);
    assert!(list_authorization
        .authorization_context_fingerprint
        .is_empty());
    assert_eq!(
        sign_authorization.authorization_context_fingerprint,
        expected
    );
}

#[tokio::test]
async fn session_binding_preserves_subject_and_sets_separate_cache_context() {
    let provider = FakeKeyProvider::new(vec![SshKey {
        name: "test-key".to_string(),
        public_key: TEST_ED25519_PUBKEY.to_string(),
        key_type: "ssh-ed25519".to_string(),
        fingerprint: String::new(),
    }])
    .with_sign_result(SignDataResponse {
        signature: vec![42u8; 64],
        algorithm: "ssh-ed25519".to_string(),
    });
    let subject = [0x51; PRINCIPAL_FINGERPRINT_LEN];
    let connection = [0x62; PRINCIPAL_FINGERPRINT_LEN];
    let caller = CallerIdentity {
        pid: 123,
        uid: 456,
        gid: 789,
        process_name: "ssh".to_string(),
        executable_path: "/usr/bin/ssh".to_string(),
        app_pid: 0,
        app_name: String::new(),
        app_bundle_path: String::new(),
        authorization: Some(CallerAuthorization {
            connection_fingerprint: connection.to_vec(),
            subjects: vec![CallerAuthorizationSubject {
                kind: CallerAuthorizationSubjectKind::StableApplication as i32,
                evidence_source: CallerAuthorizationEvidenceSource::MacosApplicationAncestry as i32,
                fingerprint: subject.to_vec(),
            }],
            authorization_context_fingerprint: Vec::new(),
        }),
    };
    let mut agent = KeyguardAgent::with_caller(provider.clone(), Some(caller));
    agent
        .extension(session_bind_extension(32, b"v2-bound-session", false))
        .await
        .unwrap();
    let context = agent.verified_session_binding_context().unwrap();
    let expected_context = AuthorizationContextFingerprint::derive(context.cache_context_digest())
        .expect("verified cache context")
        .into_bytes();
    let pubkey = ssh_key::PublicKey::from_openssh(TEST_ED25519_PUBKEY).unwrap();

    agent
        .sign(SignRequest {
            credential: PublicCredential::Key(pubkey.key_data().clone()),
            data: bound_userauth_data(b"v2-bound-session", pubkey.key_data(), None),
            flags: 0,
        })
        .await
        .unwrap();

    let list = provider
        .last_list_caller()
        .and_then(|caller| caller.authorization)
        .expect("list authorization");
    let sign = provider
        .last_sign_caller()
        .and_then(|caller| caller.authorization)
        .expect("sign authorization");
    assert_eq!(list.subjects[0].fingerprint, subject);
    assert_eq!(sign.subjects[0].fingerprint, subject);
    assert_eq!(list.connection_fingerprint, connection);
    assert_eq!(sign.connection_fingerprint, connection);
    assert!(list.authorization_context_fingerprint.is_empty());
    assert_eq!(sign.authorization_context_fingerprint, expected_context);
}

// ================================================================
// Additional edge case tests
// ================================================================

#[tokio::test]
async fn request_identities_all_invalid_keys_returns_empty() {
    let provider = FakeKeyProvider::new(vec![
        SshKey {
            name: "bad1".to_string(),
            public_key: "invalid-key-1".to_string(),
            key_type: "unknown".to_string(),
            fingerprint: "".to_string(),
        },
        SshKey {
            name: "bad2".to_string(),
            public_key: "also not a key".to_string(),
            key_type: "unknown".to_string(),
            fingerprint: "".to_string(),
        },
    ]);
    let mut agent = KeyguardAgent::new(provider);

    let identities = agent.request_identities().await.unwrap();
    assert!(
        identities.is_empty(),
        "All unparseable keys should be skipped"
    );
}

#[tokio::test]
async fn request_identities_preserves_comment_from_key_name() {
    let provider = FakeKeyProvider::new(vec![SshKey {
        name: "My Important Server Key".to_string(),
        public_key: TEST_ED25519_PUBKEY.to_string(),
        key_type: "ssh-ed25519".to_string(),
        fingerprint: "SHA256:test".to_string(),
    }]);
    let mut agent = KeyguardAgent::new(provider);

    let identities = agent.request_identities().await.unwrap();
    assert_eq!(identities.len(), 1);
    assert_eq!(
        identities[0].comment, "My Important Server Key",
        "Identity comment should match the key name"
    );
}

#[tokio::test]
async fn sign_list_keys_failure_during_sign_returns_error() {
    // The sign() method calls list_keys() to find the matching key.
    // If list_keys fails during this step, sign should fail.
    let provider = FakeKeyProvider::new(vec![SshKey {
        name: "test-key".to_string(),
        public_key: TEST_ED25519_PUBKEY.to_string(),
        key_type: "ssh-ed25519".to_string(),
        fingerprint: "".to_string(),
    }])
    .with_sign_result(SignDataResponse {
        signature: vec![0; 64],
        algorithm: "ssh-ed25519".to_string(),
    });
    // Fail the list_keys call that sign() makes internally.
    provider.set_list_failure(true);

    let mut agent = KeyguardAgent::new(provider.clone());

    let pubkey = ssh_key::PublicKey::from_openssh(TEST_ED25519_PUBKEY).unwrap();
    let request = SignRequest {
        credential: PublicCredential::Key(pubkey.key_data().clone()),
        data: vec![1, 2, 3],
        flags: 0,
    };

    let (result, logs) = capture_logs(agent.sign(request)).await;
    assert!(
        result.is_err(),
        "Should fail when list_keys fails during sign"
    );
    assert_eq!(provider.last_sign_request(), None);
    // The failed request must not look like one for an unknown key.
    assert!(logs.contains("Failed to list keys for sign"), "{logs}");
    assert!(!logs.contains("Simulated list_keys failure"), "{logs}");
}

#[tokio::test]
async fn sign_skips_invalid_keys() {
    let mut provider = test_key_provider();
    let valid_keys = std::mem::replace(
        &mut provider.keys,
        vec![SshKey {
            name: "bad-key".to_string(),
            public_key: "not-a-real-key".to_string(),
            key_type: "unknown".to_string(),
            fingerprint: "".to_string(),
        }],
    );

    let result = KeyguardAgent::new(provider.clone())
        .sign(test_key_request(vec![1, 2, 3]))
        .await;
    assert!(
        result.is_err(),
        "Should fail when no keys can be parsed to match"
    );
    assert_eq!(provider.last_sign_request(), None);

    // One bad key in the vault must not block the keys after it.
    provider.keys.extend(valid_keys);
    KeyguardAgent::new(provider.clone())
        .sign(test_key_request(vec![1, 2, 3]))
        .await
        .unwrap();
    assert_eq!(
        provider.last_sign_request().unwrap().public_key,
        TEST_ED25519_PUBKEY
    );
}

#[tokio::test]
async fn extension_query_returns_supported_extensions() {
    let provider = FakeKeyProvider::new(vec![]);
    let mut agent = KeyguardAgent::new(provider);

    let request = Extension {
        name: "query".to_string(),
        details: Vec::new().into(),
    };

    let result = agent.extension(request).await;
    assert!(result.is_ok(), "Query extension should be supported");

    let response = result.unwrap();
    assert!(
        response.is_some(),
        "Query extension should return a response"
    );
    let response = response.unwrap();

    assert_eq!(response.name, "query");
    assert_eq!(
        response.details.as_ref(),
        b"\x00\x00\x00\x18session-bind@openssh.com",
        "Query response must encode extension names as consecutive SSH strings",
    );
}

#[tokio::test]
async fn extension_unknown_name_returns_generic_failure() {
    let provider = FakeKeyProvider::new(vec![]);
    let mut agent = KeyguardAgent::new(provider);

    let request = Extension {
        name: "unknown@example.com".to_string(),
        details: Vec::new().into(),
    };

    let result = agent.extension(request).await;
    assert!(
        matches!(result, Err(AgentError::Failure)),
        "Unknown extension should return generic failure"
    );
}

#[tokio::test]
async fn session_bind_valid_signature_records_verified_context() {
    let provider = FakeKeyProvider::new(vec![]);
    let mut agent = KeyguardAgent::new(provider);
    let request = session_bind_extension(7, b"valid-session-id", false);

    let result = agent.extension(request).await;

    assert!(matches!(result, Ok(None)));
    let context = agent
        .verified_session_binding_context()
        .expect("valid session binding should expose a context");
    assert_eq!(context.binding_count(), 1);
    assert_eq!(context.forwarding_hops(), 0);
    assert!(!context.final_is_forwarding());
    assert_eq!(context.digest().len(), 32);
}

#[tokio::test]
async fn session_bind_digests_identify_the_ordered_path() {
    /// Binds two hops, given their host keys and the forwarding flag of the last.
    async fn context(hosts: [u8; 2], final_is_forwarding: bool) -> VerifiedSessionBindingContext {
        let mut agent = KeyguardAgent::new(FakeKeyProvider::new(vec![]));
        for request in [
            session_bind_extension(hosts[0], b"first-hop", true),
            session_bind_extension(hosts[1], b"last-hop", final_is_forwarding),
        ] {
            agent.extension(request).await.unwrap();
        }
        agent.verified_session_binding_context().unwrap()
    }

    let first = context([8, 9], false).await;
    assert_eq!(first, context([8, 9], false).await);
    assert_eq!(first.binding_count(), 2);
    assert_eq!(first.forwarding_hops(), 1);
    assert!(!first.final_is_forwarding());

    // An approval for one path must not cover another.
    for (label, hosts, final_is_forwarding) in [
        ("another first host", [10, 9], false),
        ("another last host", [8, 10], false),
        ("swapped hosts", [9, 8], false),
        ("another forwarding flag", [8, 9], true),
    ] {
        let other = context(hosts, final_is_forwarding).await;
        assert_ne!(first.digest(), other.digest(), "{label}");
        assert_ne!(
            first.cache_context_digest(),
            other.cache_context_digest(),
            "{label}"
        );
    }
}

#[tokio::test]
async fn session_bind_cache_context_is_stable_across_ephemeral_session_ids() {
    let provider = FakeKeyProvider::new(vec![]);
    let mut first_agent = KeyguardAgent::new(provider.clone());
    let mut second_agent = KeyguardAgent::new(provider);

    first_agent
        .extension(session_bind_extension(31, b"session-one", false))
        .await
        .unwrap();
    second_agent
        .extension(session_bind_extension(31, b"session-two", false))
        .await
        .unwrap();

    let first = first_agent.verified_session_binding_context().unwrap();
    let second = second_agent.verified_session_binding_context().unwrap();
    assert_ne!(first.digest(), second.digest());
    assert_eq!(
        first.cache_context_digest(),
        second.cache_context_digest(),
        "the verified host path, not the ephemeral SSH session ID, scopes reusable approval",
    );
}

#[tokio::test]
async fn session_bind_invalid_signature_poisoned_connection_signs_unrememberable() {
    let mut agent = authorized_agent(test_key_provider());
    let invalid = session_bind_extension_signed_for(
        10,
        b"claimed-session-id",
        b"different-session-id",
        false,
    );

    let bind_result = agent.extension(invalid).await;

    assert!(matches!(bind_result, Err(AgentError::ExtensionFailure)));
    assert!(agent.verified_session_binding_context().is_none());
    // An unbound connection would keep its authorization for the same data.
    assert_signs_unrememberable(&mut agent, test_key_request(vec![1, 2, 3]), "poisoned").await;
}

#[tokio::test]
async fn session_bind_duplicate_is_idempotent_and_preserves_connection() {
    let provider = FakeKeyProvider::new(vec![]);
    let mut agent = KeyguardAgent::new(provider);
    let binding = session_bind_extension(11, b"duplicate-session-id", true);

    assert!(agent.extension(binding.clone()).await.is_ok());
    let duplicate_result = agent.extension(binding).await;

    assert!(matches!(duplicate_result, Ok(None)));
    let context = agent.verified_session_binding_context().unwrap();
    assert_eq!(context.binding_count(), 1);
    assert!(context.final_is_forwarding());
}

#[tokio::test]
async fn session_bind_same_id_with_different_host_key_is_rejected() {
    let provider = FakeKeyProvider::new(vec![]);
    let mut agent = KeyguardAgent::new(provider);

    assert!(agent
        .extension(session_bind_extension(12, b"conflicting-session-id", true))
        .await
        .is_ok());
    let conflict_result = agent
        .extension(session_bind_extension(13, b"conflicting-session-id", true))
        .await;

    assert!(matches!(conflict_result, Err(AgentError::ExtensionFailure)));
    let context = agent.verified_session_binding_context().unwrap();
    assert_eq!(context.binding_count(), 1);
    assert!(context.final_is_forwarding());
}

#[tokio::test]
async fn session_bind_authentication_binding_is_final() {
    let provider = FakeKeyProvider::new(vec![]);
    let mut agent = KeyguardAgent::new(provider);

    assert!(agent
        .extension(session_bind_extension(14, b"authentication", false))
        .await
        .is_ok());
    let late_binding_result = agent
        .extension(session_bind_extension(14, b"late-forward", true))
        .await;

    assert!(matches!(
        late_binding_result,
        Err(AgentError::ExtensionFailure)
    ));
    let context = agent.verified_session_binding_context().unwrap();
    assert_eq!(context.binding_count(), 1);
    assert!(!context.final_is_forwarding());
}

#[tokio::test]
async fn session_bind_multiple_forwarded_hops_then_authentication_is_accepted() {
    let provider = FakeKeyProvider::new(vec![]);
    let mut agent = KeyguardAgent::new(provider);

    for request in [
        session_bind_extension(15, b"forward-one", true),
        session_bind_extension(16, b"forward-two", true),
        session_bind_extension(17, b"final-authentication", false),
    ] {
        assert!(matches!(agent.extension(request).await, Ok(None)));
    }

    let context = agent.verified_session_binding_context().unwrap();
    assert_eq!(context.binding_count(), 3);
    assert_eq!(context.forwarding_hops(), 2);
    assert!(!context.final_is_forwarding());
}

#[tokio::test]
async fn session_bind_forwarding_hop_signs_unrememberable() {
    let mut agent = authorized_agent(test_key_provider());
    agent
        .extension(session_bind_extension(22, b"forwarding-hop", true))
        .await
        .unwrap();

    // The request matches the binding in everything but its forwarding flag.
    // OpenSSH before 8.9 on the remote host also gets here: it does not bind
    // its onward sessions.
    let request = test_key_userauth_request(b"forwarding-hop", None);
    assert_signs_unrememberable(&mut agent, request, "forwarding hop").await;
}

#[tokio::test]
async fn session_bind_wrong_session_sign_request_is_unrememberable() {
    let mut agent = authorized_agent(test_key_provider());
    agent
        .extension(session_bind_extension(23, b"expected-session", false))
        .await
        .unwrap();

    let request = test_key_userauth_request(b"wrong-session", None);
    assert_signs_unrememberable(&mut agent, request, "wrong session").await;
}

#[tokio::test]
async fn forwarded_path_is_rememberable_only_with_the_final_hostbound_key() {
    let mut agent = authorized_agent(test_key_provider());
    agent
        .extension(session_bind_extension(24, b"forwarded-session", true))
        .await
        .unwrap();
    agent
        .extension(session_bind_extension(25, b"final-session", false))
        .await
        .unwrap();
    let request = |host_key_blob| test_key_userauth_request(b"final-session", host_key_blob);
    let wrong_host = session_bind_host_key_blob(26);
    let final_host = session_bind_host_key_blob(25);

    // The method of a server without host-bound support, such as gitlab.com.
    assert_signs_unrememberable(&mut agent, request(None), "plain publickey").await;
    assert_signs_unrememberable(&mut agent, request(Some(&wrong_host)), "wrong host").await;
    assert_signs_rememberable(&mut agent, request(Some(&final_host)), "final host").await;
}

#[tokio::test]
async fn session_bind_trailing_bytes_are_rejected() {
    let provider = FakeKeyProvider::new(vec![]);
    let mut agent = KeyguardAgent::new(provider);
    let request = session_bind_extension(18, b"session-id", false);
    let mut details = request.details.into_bytes();
    details.push(0xaa);

    let result = agent
        .extension(Extension {
            name: SESSION_BIND_EXTENSION.to_string(),
            details: details.into(),
        })
        .await;

    assert!(matches!(result, Err(AgentError::ExtensionFailure)));
    assert!(agent.verified_session_binding_context().is_none());
}

#[tokio::test]
async fn session_bind_nonzero_forwarding_flag_is_true() {
    let provider = FakeKeyProvider::new(vec![]);
    let mut canonical_agent = KeyguardAgent::new(provider.clone());
    canonical_agent
        .extension(session_bind_extension(19, b"session-id", true))
        .await
        .unwrap();
    let canonical = canonical_agent.verified_session_binding_context().unwrap();

    for flag in [2, 0xff] {
        let mut agent = KeyguardAgent::new(provider.clone());
        let request = with_forwarding_flag(session_bind_extension(19, b"session-id", false), flag);

        let result = agent.extension(request).await;

        assert!(matches!(result, Ok(None)), "flag {flag}: {result:?}");
        let context = agent.verified_session_binding_context().unwrap();
        assert!(context.final_is_forwarding());
        assert_eq!(context, canonical);
    }
}

#[tokio::test]
async fn extension_response_frames_distinguish_unsupported_from_failed() {
    let unknown = Extension {
        name: "unknown@example.com".to_string(),
        details: Vec::new().into(),
    };
    // Response types: SSH_AGENT_SUCCESS (6), SSH_AGENT_FAILURE (5), and
    // SSH_AGENT_EXTENSION_FAILURE (28).
    let cases = [
        (
            "canonical forwarding flag",
            session_bind_extension(22, b"session-id", true),
            6,
        ),
        (
            "nonzero forwarding flag",
            with_forwarding_flag(session_bind_extension(22, b"session-id", false), 2),
            6,
        ),
        ("unsupported extension", unknown, 5),
        (
            "failed session binding",
            session_bind_extension_signed_for(22, b"session-id", b"other-session", false),
            28,
        ),
    ];

    for (case, extension, response_type) in cases {
        let mut agent = KeyguardAgent::new(FakeKeyProvider::new(vec![]));
        let frame = crate::socket::response_frame(
            &mut agent,
            ssh_agent_lib::proto::Request::Extension(extension),
        )
        .await;
        assert_eq!(frame, [0, 0, 0, 1, response_type], "{case}");
    }
}

#[tokio::test]
async fn session_bind_caps_session_identifier_length() {
    let provider = FakeKeyProvider::new(vec![]);
    let mut agent = KeyguardAgent::new(provider);
    let request = session_bind_extension(20, &[0x55; MAX_SESSION_ID_LEN + 1], false);

    let result = agent.extension(request).await;

    assert!(matches!(result, Err(AgentError::ExtensionFailure)));
}

#[tokio::test]
async fn session_bind_caps_number_of_bindings() {
    let provider = FakeKeyProvider::new(vec![]);
    let mut agent = KeyguardAgent::new(provider);

    for index in 0..MAX_SESSION_BINDINGS {
        let session_id = index.to_be_bytes();
        assert!(agent
            .extension(session_bind_extension(21, &session_id, true))
            .await
            .is_ok());
    }
    let overflow_result = agent
        .extension(session_bind_extension(21, b"overflow", true))
        .await;

    assert!(matches!(overflow_result, Err(AgentError::ExtensionFailure)));
    let context = agent.verified_session_binding_context().unwrap();
    assert_eq!(context.binding_count(), MAX_SESSION_BINDINGS);
    assert!(context.final_is_forwarding());
}

#[tokio::test]
async fn extension_query_does_not_require_key_provider_calls() {
    let provider = FakeKeyProvider::new(vec![]);
    let mut agent = KeyguardAgent::new(provider.clone());

    let request = Extension {
        name: "query".to_string(),
        details: Vec::new().into(),
    };

    let result = agent.extension(request).await;
    assert!(result.is_ok(), "Query extension should succeed");
    assert!(
        provider.last_list_caller().is_none(),
        "Query extension should not call list_keys"
    );
    assert!(
        provider.last_sign_caller().is_none(),
        "Query extension should not call sign_data"
    );
}

#[test]
fn parse_openssh_pubkey_with_whitespace_only() {
    let result = parse_openssh_pubkey("   ");
    assert!(result.is_err(), "Should fail on whitespace-only input");
}

#[test]
fn parse_openssh_pubkey_partial_key_type() {
    let result = parse_openssh_pubkey("ssh-ed25519");
    assert!(result.is_err(), "Should fail on key type without key data");
}
