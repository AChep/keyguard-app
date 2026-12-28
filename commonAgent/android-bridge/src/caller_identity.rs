//! Peer identity of a client connected to the helper's Unix socket.

use keyguard_agent_identity::unix_caller_identity::{
    caller_from_unix_stream as shared_caller_from_unix_stream, UnixCallerIdentity,
};
use keyguard_agent_proto::CallerIdentity as ProtoCallerIdentity;
use tokio::net::UnixStream;

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct CallerIdentity {
    pub pid: Option<u32>,
    pub uid: u32,
    pub gid: u32,
    pub process_name: Option<String>,
    pub executable_path: Option<String>,
}

impl From<UnixCallerIdentity> for CallerIdentity {
    fn from(value: UnixCallerIdentity) -> Self {
        Self {
            pid: value.pid,
            uid: value.uid,
            gid: value.gid,
            process_name: value.process_name,
            executable_path: value.executable_path,
        }
    }
}

impl From<&CallerIdentity> for ProtoCallerIdentity {
    fn from(value: &CallerIdentity) -> Self {
        Self {
            pid: value.pid.unwrap_or(0),
            uid: value.uid,
            gid: value.gid,
            process_name: value.process_name.clone().unwrap_or_default(),
            executable_path: value.executable_path.clone().unwrap_or_default(),
            app_pid: 0,
            app_name: String::new(),
            app_bundle_path: String::new(),
            // Android authorization is replaced with framework-derived
            // evidence by the Keyguard app bridge, never trusted from this
            // transport payload.
            authorization: None,
        }
    }
}

pub fn caller_from_unix_stream(stream: &UnixStream) -> Option<CallerIdentity> {
    shared_caller_from_unix_stream(stream).map(Into::into)
}
