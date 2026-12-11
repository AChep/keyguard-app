//! Domain inputs and results for OpenPGP key workflows.
//!
//! Secret request buffers enter the workflow in zeroizing ownership. Protocol
//! enum numbers, optional message wrappers, and result oneofs stay in the
//! native adapter.

use zeroize::Zeroizing;

use crate::openpgp::certificate::KeyMaterial;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub(in crate::openpgp) enum KeyKind {
    Unspecified,
    LegacyEd25519X25519,
    Rsa,
    Ed25519X25519,
    /// RFC 9980 ML-DSA-65+Ed25519 signing and ML-KEM-768+X25519 encryption, V6 only.
    MlDsa65MlKem768,
}

pub(in crate::openpgp) struct KeyGenerationInput {
    pub(in crate::openpgp) kind: KeyKind,
    pub(in crate::openpgp) version: pgp::types::KeyVersion,
    pub(in crate::openpgp) user_id: String,
    pub(in crate::openpgp) rsa_bits: u32,
    pub(in crate::openpgp) creation_time_epoch_seconds: u64,
    pub(in crate::openpgp) expiration_seconds: Option<u32>,
}

pub(in crate::openpgp) struct KeyImportInput {
    pub(in crate::openpgp) key_data: Zeroizing<Vec<u8>>,
    /// Tried in order on every encrypted component.
    pub(in crate::openpgp) passphrases_utf8: Vec<Zeroizing<Vec<u8>>>,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub(in crate::openpgp) enum KeyImportFailureReason {
    Empty,
    UnsupportedFormat,
    InvalidPassphrase,
    MalformedKey,
}

pub(in crate::openpgp) enum KeyImportResult {
    Success(KeyMaterial),
    /// Some encrypted components are still locked. No unlocked secret
    /// material is returned in this case.
    NeedsPassphrase {
        /// Uppercase hex fingerprints of the locked components, primary first.
        locked_fingerprints: Vec<String>,
        /// Indexes of the passphrases that unlocked at least one component.
        unlocking_passphrase_indexes: Vec<u32>,
    },
    Error(KeyImportFailureReason),
}
