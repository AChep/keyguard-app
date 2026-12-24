//! Verification of OpenSSH `ssh-mldsa44-ed25519` signatures, the ML-DSA-44
//! and Ed25519 composite of draft-ietf-sshm-composite-sigs that OpenSSH 10.6
//! supports.
//!
//! - Public key: `mldsa44_pk[1312] || ed25519_pk[32]`.
//! - Signature: `mldsa44_sig[2420] || ed25519_sig[64]`.
//!
//! Both halves sign `M' = "CompositeAlgorithmSignatures2025" ||
//! "COMPSIG-MLDSA44-Ed25519-SHA512" || len(ctx) || ctx || SHA-512(M)`, where SSH
//! uses the empty `ctx`. ML-DSA verifies `M'` with the label as its FIPS 204
//! context; Ed25519 verifies `M'` itself with `verify_strict`, which refuses
//! small-order keys and `R` points. Both halves must verify.
//!
//! The agent only verifies: Keyguard signs with the user's keys.

use ml_dsa::{EncodedVerifyingKey, MlDsa44, VerifyingKey};
use ssh_key::sha2::{Digest, Sha512};
use ssh_key::{Algorithm, Signature};

/// The SSH name of the key and of its signatures.
pub(super) const ALGORITHM: &str = "ssh-mldsa44-ed25519";
/// The SSH name of a certificate over such a key. Unlike older OpenSSH
/// certificate types it has no `-v01@openssh.com` suffix.
pub(super) const CERTIFICATE_ALGORITHM: &str = "ssh-mldsa44-ed25519-cert";

const ML_DSA_44_PUBLIC_KEY_BYTES: usize = 1312;
const ML_DSA_44_SIGNATURE_BYTES: usize = 2420;
const ED25519_PUBLIC_KEY_BYTES: usize = 32;
const ED25519_SIGNATURE_BYTES: usize = 64;
const PUBLIC_KEY_BYTES: usize = ML_DSA_44_PUBLIC_KEY_BYTES + ED25519_PUBLIC_KEY_BYTES;
const SIGNATURE_BYTES: usize = ML_DSA_44_SIGNATURE_BYTES + ED25519_SIGNATURE_BYTES;

const PREFIX: &[u8] = b"CompositeAlgorithmSignatures2025";
const LABEL: &[u8] = b"COMPSIG-MLDSA44-Ed25519-SHA512";

/// Whether `algorithm` is `ssh-mldsa44-ed25519`.
pub(super) fn is_algorithm(algorithm: &Algorithm) -> bool {
    matches!(algorithm, Algorithm::Other(name) if name.as_str() == ALGORITHM)
}

/// The `ssh-mldsa44-ed25519` algorithm.
pub(super) fn algorithm() -> Algorithm {
    Algorithm::new(ALGORITHM).expect("the SSH fork accepts ssh-mldsa44-ed25519")
}

/// Whether `signature` is a valid composite signature of `message` by the
/// composite `public_key`. A key or signature of another length, or a
/// signature of another algorithm, never verifies.
pub(super) fn verify(public_key: &[u8], message: &[u8], signature: &Signature) -> bool {
    if !is_algorithm(&signature.algorithm()) {
        return false;
    }
    let signature = signature.as_bytes();
    if public_key.len() != PUBLIC_KEY_BYTES || signature.len() != SIGNATURE_BYTES {
        return false;
    }
    let (ml_dsa_public, ed25519_public) = public_key.split_at(ML_DSA_44_PUBLIC_KEY_BYTES);
    let (ml_dsa_signature, ed25519_signature) = signature.split_at(ML_DSA_44_SIGNATURE_BYTES);
    let m_prime = m_prime(message);
    // Evaluate both halves; neither short-circuits the other's result.
    let ml_dsa = verify_ml_dsa(ml_dsa_public, &m_prime, ml_dsa_signature);
    let ed25519 = verify_ed25519(ed25519_public, &m_prime, ed25519_signature);
    ml_dsa & ed25519
}

fn verify_ml_dsa(public_key: &[u8], message: &[u8], signature: &[u8]) -> bool {
    let Ok(public_key) = EncodedVerifyingKey::<MlDsa44>::try_from(public_key) else {
        return false;
    };
    let Ok(signature) = ml_dsa::Signature::<MlDsa44>::try_from(signature) else {
        return false;
    };
    VerifyingKey::<MlDsa44>::decode(&public_key).verify_with_context(message, LABEL, &signature)
}

fn verify_ed25519(public_key: &[u8], message: &[u8], signature: &[u8]) -> bool {
    let Ok(public_key) = <&[u8; ED25519_PUBLIC_KEY_BYTES]>::try_from(public_key) else {
        return false;
    };
    let Ok(signature) = ed25519_dalek::Signature::from_slice(signature) else {
        return false;
    };
    ed25519_dalek::VerifyingKey::from_bytes(public_key)
        .is_ok_and(|key| key.verify_strict(message, &signature).is_ok())
}

/// `M'` of the composite with the empty context string SSH uses.
fn m_prime(message: &[u8]) -> Vec<u8> {
    let hash = Sha512::digest(message);
    let mut m_prime = Vec::with_capacity(PREFIX.len() + LABEL.len() + 1 + hash.len());
    m_prime.extend_from_slice(PREFIX);
    m_prime.extend_from_slice(LABEL);
    m_prime.push(0);
    m_prime.extend_from_slice(&hash);
    m_prime
}
