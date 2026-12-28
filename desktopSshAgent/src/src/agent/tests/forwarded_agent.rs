//! Requests that sign something other than an SSH sign-in. Programs on a host
//! that the agent is forwarded to send them.

use super::*;

/// The type and message number of a pam_ssh_agent_auth request.
const PAM_SSH_AGENT_AUTH_REQUEST_V1: u32 = 101;
const SSH2_MSG_USERAUTH_TRUST_REQUEST: u8 = 54;

/// What `sudo` signs through pam_ssh_agent_auth. The layout is a capture from
/// Ubuntu 22.04.
fn pam_ssh_agent_auth_data() -> Vec<u8> {
    let mut action = Vec::new();
    action.extend_from_slice(&2_u32.to_be_bytes());
    push_ssh_string(&mut action, b"apt");
    push_ssh_string(&mut action, b"update");

    let mut session_id = Vec::new();
    session_id.extend_from_slice(&PAM_SSH_AGENT_AUTH_REQUEST_V1.to_be_bytes());
    push_ssh_string(&mut session_id, &[0x5a; 80]);
    push_ssh_string(&mut session_id, b"pam-user");
    push_ssh_string(&mut session_id, b"pam-user");
    push_ssh_string(&mut session_id, b"sudo");
    push_ssh_string(&mut session_id, b"/home/pam-user");
    push_ssh_string(&mut session_id, &action);
    push_ssh_string(&mut session_id, b"pam-host");
    session_id.extend_from_slice(&1_766_620_800_u64.to_be_bytes());

    let public_key = ssh_key::PublicKey::from_openssh(TEST_ED25519_PUBKEY).unwrap();
    let mut output = Vec::new();
    push_ssh_string(&mut output, &session_id);
    output.push(SSH2_MSG_USERAUTH_TRUST_REQUEST);
    push_ssh_string(&mut output, b"pam-user");
    push_ssh_string(&mut output, b"pam_ssh_agent_auth");
    push_ssh_string(&mut output, PUBLICKEY_METHOD);
    output.push(1);
    push_ssh_string(&mut output, public_key.algorithm().as_str().as_bytes());
    push_ssh_string(&mut output, &public_key.to_bytes().unwrap());
    output
}

/// What `ssh-keygen -Y sign -n git` signs.
fn sshsig_data() -> Vec<u8> {
    ssh_key::SshSig::signed_data("git", ssh_key::HashAlg::Sha512, b"commit").unwrap()
}

#[tokio::test]
async fn requests_other_than_sign_in_are_unrememberable() {
    for (label, data) in [
        ("sudo", pam_ssh_agent_auth_data()),
        ("sshsig", sshsig_data()),
    ] {
        for is_forwarding in [true, false] {
            let mut agent = authorized_agent(test_key_provider());
            agent
                .extension(session_bind_extension(50, b"session", is_forwarding))
                .await
                .unwrap();
            let label = format!("{label}, forwarding={is_forwarding}");
            assert_signs_unrememberable(&mut agent, test_key_request(data.clone()), &label).await;
        }
    }
}
