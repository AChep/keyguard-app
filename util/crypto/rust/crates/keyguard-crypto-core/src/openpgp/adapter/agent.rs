//! Protobuf mapping for one-shot gpg-agent operations.

use zeroize::Zeroizing;

use crate::{
    openpgp::{
        agent::{
            self as workflow, AgentDecryptInput, AgentOperationFailure, AgentOperationOutcome,
            AgentSignInput, OpenPgpAgentError,
        },
        crypto::ssh::SshPrivateKey,
    },
    primitives::PrimitiveError,
    ssh_ecdsa, ssh_keys,
};

use super::wire::{
    Message as _, OpenPgpAgentDecryptRequest, OpenPgpAgentDecryptResult,
    OpenPgpAgentDecryptSuccess, OpenPgpAgentError as ProtocolAgentError, OpenPgpAgentErrorReason,
    OpenPgpAgentSignRequest, OpenPgpAgentSignResult, OpenPgpAgentSignSuccess,
    OpenPgpSshKeyExportRequest, open_pgp_agent_decrypt_result, open_pgp_agent_sign_result,
};

pub(crate) fn sign(mut request: OpenPgpAgentSignRequest) -> Result<Vec<u8>, PrimitiveError> {
    let mut outcome = workflow::sign(AgentSignInput {
        private_key: std::mem::take(&mut request.private_key),
        preferred_fingerprint: std::mem::take(&mut request.preferred_fingerprint),
        hash_algorithm: std::mem::take(&mut request.hash_algorithm),
        hash: std::mem::take(&mut request.hash),
        candidate_revocation_keys: std::mem::take(&mut request.candidate_revocation_keys),
    })
    .map_err(agent_error)?;
    Ok(match &mut outcome {
        AgentOperationOutcome::Success(canonical_sexp) => OpenPgpAgentSignResult {
            result: Some(open_pgp_agent_sign_result::Result::Success(
                OpenPgpAgentSignSuccess {
                    canonical_sexp: std::mem::take(canonical_sexp),
                },
            )),
        }
        .encode_to_vec(),
        AgentOperationOutcome::Failure(reason) => OpenPgpAgentSignResult {
            result: Some(open_pgp_agent_sign_result::Result::Error(
                ProtocolAgentError {
                    reason: agent_reason(*reason) as i32,
                },
            )),
        }
        .encode_to_vec(),
    })
}

pub(crate) fn decrypt(mut request: OpenPgpAgentDecryptRequest) -> Result<Vec<u8>, PrimitiveError> {
    let mut outcome = workflow::decrypt(AgentDecryptInput {
        private_key: std::mem::take(&mut request.private_key),
        preferred_fingerprint: std::mem::take(&mut request.preferred_fingerprint),
        ciphertext: std::mem::take(&mut request.ciphertext),
        unwrap_ecdh: request.unwrap_ecdh,
    })
    .map_err(agent_error)?;
    Ok(match &mut outcome {
        AgentOperationOutcome::Success(canonical_sexp) => OpenPgpAgentDecryptResult {
            result: Some(open_pgp_agent_decrypt_result::Result::Success(
                OpenPgpAgentDecryptSuccess {
                    canonical_sexp: std::mem::take(canonical_sexp),
                },
            )),
        }
        .encode_to_vec(),
        AgentOperationOutcome::Failure(reason) => OpenPgpAgentDecryptResult {
            result: Some(open_pgp_agent_decrypt_result::Result::Error(
                ProtocolAgentError {
                    reason: agent_reason(*reason) as i32,
                },
            )),
        }
        .encode_to_vec(),
    })
}

/// Returns an encoded `SshKeyMaterial`, the shape of a generated SSH key.
pub(crate) fn export_ssh_key(
    mut request: OpenPgpSshKeyExportRequest,
) -> Result<Vec<u8>, PrimitiveError> {
    let private_key = Zeroizing::new(std::mem::take(&mut request.private_key));
    let key = workflow::export_ssh_key(&private_key, &request.component_fingerprint)
        .map_err(agent_error)?
        .ok_or(PrimitiveError::NoUsableKey)?;
    let material = match key {
        SshPrivateKey::Rsa(pkcs1) => ssh_keys::encode_rsa_material(&pkcs1)?,
        SshPrivateKey::Ed25519(seed) => {
            ssh_keys::encode_ed25519_material(&seed, ssh_keys::random_u32()?)?
        }
        SshPrivateKey::Ecdsa(keypair) => {
            ssh_ecdsa::encode_material(&keypair, ssh_keys::random_u32()?)?
        }
    };
    Ok(material.encode_to_vec())
}

fn agent_reason(reason: AgentOperationFailure) -> OpenPgpAgentErrorReason {
    match reason {
        AgentOperationFailure::KeyNotFound => OpenPgpAgentErrorReason::KeyNotFound,
        AgentOperationFailure::UnsupportedAlgorithm => {
            OpenPgpAgentErrorReason::UnsupportedAlgorithm
        }
    }
}

fn agent_error(error: OpenPgpAgentError) -> PrimitiveError {
    match error {
        OpenPgpAgentError::InvalidArgument => PrimitiveError::InvalidArgument,
        OpenPgpAgentError::ResourceLimit => PrimitiveError::ResourceLimit,
        OpenPgpAgentError::CryptoFailure => PrimitiveError::CryptoFailure,
        OpenPgpAgentError::Internal => PrimitiveError::Internal,
    }
}
