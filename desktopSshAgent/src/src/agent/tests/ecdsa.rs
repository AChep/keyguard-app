//! ECDSA host and user keys on P-256, P-384 and P-521, with session bindings
//! captured from OpenSSH_10.6p1. For each curve `N` of 256, 384 and 521:
//!
//! ```text
//! ssh-keygen -q -t ecdsa -b N -N '' -C host -f host_N
//! ssh-keygen -q -t ecdsa -b N -N '' -C ca -f ca_N
//! ssh-keygen -q -s ca_N -h -I keyguard-host -n 127.0.0.1,localhost -z 1 host_N.pub
//! ssh-keygen -q -t ecdsa -b N -N '' -C user -f user_N
//! ssh-keygen -q -s ca_N -I keyguard-ecdsa-nistpN-user -n test-user -z 3 user_N.pub
//! ```
//!
//! `nistpN/user_key.pub` and `nistpN/user_cert.pub` are `user_N.pub` and
//! `user_N-cert.pub`. An unprivileged `sshd -D -e -f sshd_config` on 127.0.0.1
//! served all three host keys, each with `HostCertificate host_N-cert.pub`,
//! and trusted every `ca_N.pub` for user certificates (`TrustedUserCAKeys`,
//! `AuthorizedPrincipalsFile` with `test-user`). A throwaway `ssh-agent` held
//! the user keys and certificates behind a proxy that recorded the details of
//! every `session-bind@openssh.com` extension; `ssh-agent` accepted all of
//! them, and every login succeeded:
//!
//! ```text
//! ssh -F /dev/null -p PORT -o IdentityAgent=proxy.sock \
//!     -o IdentitiesOnly=yes -o IdentityFile=IDENTITY \
//!     -o UserKnownHostsFile=known_hosts -o GlobalKnownHostsFile=/dev/null \
//!     -o StrictHostKeyChecking=yes -o HostKeyAlgorithms=ALGORITHM \
//!     -o PubkeyAcceptedAlgorithms=ALGORITHM \
//!     -o PreferredAuthentications=publickey -o BatchMode=yes \
//!     127.0.0.1 'echo login-ok'
//! ```
//!
//! `nistpN/host_key.session_bind` used `ALGORITHM=ecdsa-sha2-nistpN` and
//! `IDENTITY=user_N.pub`; `nistpN/host_cert.session_bind` used
//! `ALGORITHM=ecdsa-sha2-nistpN-cert-v01@openssh.com` and
//! `IDENTITY=user_N-cert.pub`. `known_hosts` listed every `host_N.pub`, and
//! every `ca_N.pub` as a `@cert-authority`.

use super::*;
use ssh_key::{Certificate, PublicKey};

/// The fixtures of one curve.
pub(super) struct Curve {
    pub(super) algorithm: &'static str,
    pub(super) cert_algorithm: &'static str,
    /// The octets of a field element, the most a scalar may take.
    pub(super) field_size: usize,
    host_key_binding: &'static [u8],
    host_cert_binding: &'static [u8],
    pub(super) user_key: &'static str,
    pub(super) user_cert: &'static str,
}

pub(super) static CURVES: [Curve; 3] = [
    Curve {
        algorithm: "ecdsa-sha2-nistp256",
        cert_algorithm: "ecdsa-sha2-nistp256-cert-v01@openssh.com",
        field_size: 32,
        host_key_binding: include_bytes!("ecdsa/nistp256/host_key.session_bind"),
        host_cert_binding: include_bytes!("ecdsa/nistp256/host_cert.session_bind"),
        user_key: include_str!("ecdsa/nistp256/user_key.pub"),
        user_cert: include_str!("ecdsa/nistp256/user_cert.pub"),
    },
    Curve {
        algorithm: "ecdsa-sha2-nistp384",
        cert_algorithm: "ecdsa-sha2-nistp384-cert-v01@openssh.com",
        field_size: 48,
        host_key_binding: include_bytes!("ecdsa/nistp384/host_key.session_bind"),
        host_cert_binding: include_bytes!("ecdsa/nistp384/host_cert.session_bind"),
        user_key: include_str!("ecdsa/nistp384/user_key.pub"),
        user_cert: include_str!("ecdsa/nistp384/user_cert.pub"),
    },
    Curve {
        algorithm: "ecdsa-sha2-nistp521",
        cert_algorithm: "ecdsa-sha2-nistp521-cert-v01@openssh.com",
        field_size: 66,
        host_key_binding: include_bytes!("ecdsa/nistp521/host_key.session_bind"),
        host_cert_binding: include_bytes!("ecdsa/nistp521/host_cert.session_bind"),
        user_key: include_str!("ecdsa/nistp521/user_key.pub"),
        user_cert: include_str!("ecdsa/nistp521/user_cert.pub"),
    },
];

/// The curve whose signatures `algorithm` names.
pub(super) fn curve(algorithm: &str) -> Option<&'static Curve> {
    CURVES.iter().find(|curve| curve.algorithm == algorithm)
}

impl Curve {
    fn bindings(&self) -> [&'static [u8]; 2] {
        [self.host_key_binding, self.host_cert_binding]
    }

    /// A genuine signature of this curve, a canonical mpint pair: the host's
    /// in `host_key.session_bind`.
    pub(super) fn signature(&self) -> Vec<u8> {
        Binding::parse(self.host_key_binding).signature
    }

    /// The next curve, whose names this curve's keys must not take.
    fn other(&self) -> &'static Curve {
        let index = CURVES
            .iter()
            .position(|curve| curve.algorithm == self.algorithm)
            .unwrap();
        &CURVES[(index + 1) % CURVES.len()]
    }
}

fn provider(curve: &Curve) -> FakeKeyProvider {
    FakeKeyProvider::new(vec![
        SshKey {
            name: "key".to_owned(),
            public_key: curve.user_key.trim().to_owned(),
            key_type: curve.algorithm.to_owned(),
            fingerprint: String::new(),
        },
        SshKey {
            name: "certificate".to_owned(),
            public_key: curve.user_cert.trim().to_owned(),
            key_type: curve.cert_algorithm.to_owned(),
            fingerprint: String::new(),
        },
    ])
    .with_sign_result(SignDataResponse {
        signature: curve.signature(),
        algorithm: curve.algorithm.to_owned(),
    })
}

#[test]
fn captured_bindings_use_the_curve() {
    for curve in &CURVES {
        for (details, host_key_algorithm) in [
            (curve.host_key_binding, curve.algorithm),
            (curve.host_cert_binding, curve.cert_algorithm),
        ] {
            let binding = Binding::parse(details);
            let mut host_key = binding.host_key_blob.as_slice();
            assert_eq!(read_string(&mut host_key), host_key_algorithm.as_bytes());
            assert_eq!(binding.signature_algorithm, curve.algorithm.as_bytes());
            assert_eq!(binding.flag, 0);
        }
    }
}

#[tokio::test]
async fn openssh_host_bindings_are_verified() {
    for curve in &CURVES {
        for details in curve.bindings() {
            let mut agent = KeyguardAgent::new(FakeKeyProvider::new(vec![]));
            let result = agent.extension(captured(details)).await;
            assert!(
                matches!(result, Ok(None)),
                "{}: {result:?}",
                curve.algorithm
            );
            let context = agent.verified_session_binding_context().unwrap();
            assert_eq!(context.binding_count(), 1);
            assert!(!context.final_is_forwarding());
        }
    }
}

#[tokio::test]
async fn tampered_bindings_are_rejected() {
    for curve in &CURVES {
        for details in curve.bindings() {
            // Another session.
            let mut binding = Binding::parse(details);
            binding.session_id[0] ^= 1;
            assert_rejected(binding.extension()).await;

            // The last octet of s.
            let mut binding = Binding::parse(details);
            *binding.signature.last_mut().unwrap() ^= 1;
            assert_rejected(binding.extension()).await;

            // The genuine pair, named for another curve.
            let mut binding = Binding::parse(details);
            binding.signature_algorithm = curve.other().algorithm.as_bytes().to_vec();
            assert_rejected(binding.extension()).await;
        }
    }
}

#[tokio::test]
async fn keys_and_certificates_are_listed() {
    for curve in &CURVES {
        let mut agent = KeyguardAgent::new(provider(curve));
        let identities = agent.request_identities().await.unwrap();

        assert_eq!(identities.len(), 2);
        let PublicCredential::Key(key) = &identities[0].credential else {
            panic!("expected a key: {:?}", identities[0]);
        };
        assert_eq!(key.algorithm().as_str(), curve.algorithm);
        let PublicCredential::Cert(cert) = &identities[1].credential else {
            panic!("expected a certificate: {:?}", identities[1]);
        };
        assert_eq!(cert.algorithm().as_str(), curve.algorithm);
        assert_eq!(cert.public_key(), key);
    }
}

#[tokio::test]
async fn bound_keys_and_certificates_sign() {
    for curve in &CURVES {
        let key = PublicKey::from_openssh(curve.user_key).unwrap();
        let key_blob = key.to_bytes().unwrap();
        let cert = Certificate::from_openssh(curve.user_cert).unwrap();
        let cert_blob = cert.to_bytes().unwrap();
        for host in curve.bindings() {
            let binding = Binding::parse(host);
            for (credential, algorithm, blob, listed) in [
                (
                    PublicCredential::Key(key.key_data().clone()),
                    curve.algorithm,
                    &key_blob,
                    curve.user_key,
                ),
                (
                    PublicCredential::Cert(Box::new(cert.clone())),
                    curve.cert_algorithm,
                    &cert_blob,
                    curve.user_cert,
                ),
                // `ssh` selects the plain agent key, while the bytes to sign
                // carry the certificate from `CertificateFile`.
                (
                    PublicCredential::Key(key.key_data().clone()),
                    curve.cert_algorithm,
                    &cert_blob,
                    curve.user_key,
                ),
            ] {
                let provider = provider(curve);
                let mut agent = KeyguardAgent::new(provider.clone());
                agent.extension(captured(host)).await.unwrap();
                let data = bound_userauth_data_with_key_blob(
                    &binding.session_id,
                    algorithm,
                    blob,
                    Some(&binding.host_key_blob),
                );

                let result = agent
                    .sign(SignRequest {
                        credential,
                        data: data.clone(),
                        flags: 0,
                    })
                    .await;

                let signature = result.unwrap_or_else(|error| panic!("{algorithm}: {error:?}"));
                assert_eq!(signature.algorithm().as_str(), curve.algorithm);
                assert_eq!(signature.as_bytes(), curve.signature());
                let request = provider.last_sign_request().unwrap();
                assert_eq!(request.public_key, listed.trim());
                assert_eq!(request.data, data);
            }
        }
    }
}

#[tokio::test]
async fn bound_userauth_names_must_match_the_curve() {
    for curve in &CURVES {
        let other = curve.other();
        let key = PublicKey::from_openssh(curve.user_key).unwrap();
        let key_blob = key.to_bytes().unwrap();
        let cert = Certificate::from_openssh(curve.user_cert).unwrap();
        let cert_blob = cert.to_bytes().unwrap();
        let binding = Binding::parse(curve.host_key_binding);
        for (credential, algorithm, blob) in [
            // The certificate name never selects a plain key, nor the reverse.
            (
                PublicCredential::Key(key.key_data().clone()),
                curve.cert_algorithm,
                &key_blob,
            ),
            (
                PublicCredential::Cert(Box::new(cert.clone())),
                curve.algorithm,
                &cert_blob,
            ),
            // Nor does a name of another curve.
            (
                PublicCredential::Key(key.key_data().clone()),
                other.algorithm,
                &key_blob,
            ),
            (
                PublicCredential::Key(key.key_data().clone()),
                other.cert_algorithm,
                &cert_blob,
            ),
            (
                PublicCredential::Cert(Box::new(cert.clone())),
                other.cert_algorithm,
                &cert_blob,
            ),
        ] {
            let provider = provider(curve);
            let mut agent = KeyguardAgent::new(provider.clone());
            agent
                .extension(captured(curve.host_key_binding))
                .await
                .unwrap();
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
            assert!(result.is_err(), "{}: {algorithm}", curve.algorithm);
            assert!(provider.last_sign_request().is_none());
        }
    }
}
