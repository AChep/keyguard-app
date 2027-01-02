//! Concrete OpenPGP cryptographic adapters.
//!
//! Private RSA operations remain behind the sensitive-crypto boundary, and
//! private ML-KEM and ML-DSA operations of RFC 9980 keys run in AWS-LC; this
//! module only adapts those implementations to the rPGP interfaces in use.

pub(in crate::openpgp) mod key_signature;
mod keygrip;
pub(crate) mod pq;
mod public;
pub(super) mod secret;
pub(crate) mod signer;
pub(crate) mod ssh;
pub(crate) mod verification;
pub(crate) mod verifier;

pub(crate) use keygrip::{algorithm_name, keygrip};
pub(crate) use public::{leading_mpi_bits, supports_decryption_key, supports_signing_key};
