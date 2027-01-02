//! Export of an authentication key as an SSH key.

use crate::openpgp::{
    certificate::{
        MutationMaterialError, parse_single_certificate_packet_set, project_secret_certificate,
    },
    crypto::{
        secret::SecretPacketRef,
        ssh::{SshPrivateKey, ssh_private_key},
    },
    format::normalize_fingerprint,
    policy::{OpenPgpPolicyBudget, certificate_components, reference_time, validate_certificate},
};

use super::{OpenPgpAgentError, map_policy_error, unlock_agent_packet};

/// Returns the private key of the component that `component_fingerprint`
/// names, or `None` when it has no usable SSH key: the secret is not stored,
/// current policy does not let it authenticate, or Keyguard's SSH keys do not
/// support its algorithm.
///
/// The input holds one certificate and is judged by the same view of it that
/// the public key parser reports, so a key that the parser calls unusable is
/// never exported. Callers name the component they showed to the user: a blank
/// or unknown fingerprint never selects another one. External revocation keys
/// are not taken: without them a designated revocation is indeterminate, which
/// also makes the component unusable.
pub(crate) fn export_ssh_key(
    private_key: &[u8],
    component_fingerprint: &str,
) -> Result<Option<SshPrivateKey>, OpenPgpAgentError> {
    let (projection, secrets) = project_secret_certificate(private_key)?;
    let certificate = parse_single_certificate_packet_set(&projection)
        .and_then(|packets| packets.finalize())
        .map_err(MutationMaterialError::from)?;
    let candidates = certificate_components(&certificate.semantic).collect::<Vec<_>>();
    let mut budget = OpenPgpPolicyBudget::default();
    let policy = validate_certificate(
        &certificate.semantic,
        &candidates,
        reference_time(None),
        &mut budget,
    )
    .map_err(map_policy_error)?;
    if !policy.primary_available() {
        return Ok(None);
    }

    let fingerprint = normalize_fingerprint(component_fingerprint);
    if fingerprint == certificate.fingerprint {
        return match secrets.secret_primary()? {
            Some(key) if policy.primary_component().ssh_key_kind().is_some() => {
                unlock_agent_packet(SecretPacketRef::Primary(&key), ssh_private_key).map(Some)
            }
            _ => Ok(None),
        };
    }
    match secrets.secret_subkey(&fingerprint)? {
        Some(key)
            if policy
                .subkey(&key)
                .is_some_and(|component| component.ssh_key_kind().is_some()) =>
        {
            unlock_agent_packet(SecretPacketRef::Subkey(&key), ssh_private_key).map(Some)
        }
        _ => Ok(None),
    }
}
