//! Auto-generated protobuf message types and convenience re-exports.

pub mod proto {
    include!(concat!(env!("OUT_DIR"), "/keyguard.gpgagent.rs"));
}

pub use proto::*;

// The caller, handshake and error messages are generated once, in
// keyguard-agent-proto.
pub use keyguard_agent_proto::{
    AuthenticateRequest, AuthenticateResponse, CallerAuthorization,
    CallerAuthorizationEvidenceSource, CallerAuthorizationSubject, CallerAuthorizationSubjectKind,
    CallerIdentity, ErrorCode, ErrorResponse,
};

#[cfg(test)]
mod fixtures;
