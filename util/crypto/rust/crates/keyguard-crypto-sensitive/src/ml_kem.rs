//! ML-KEM-1024 key generation from a seed, FIPS 203 `KeyGen_internal(d, z)`.
//!
//! `aws-lc-rs` generates ML-KEM keys from AWS-LC's random source only. AWS-LC
//! itself derives a key pair from a 64-byte seed `d || z` through
//! `EVP_PKEY_keygen_deterministic`; this adapter is the narrow call to it.
//! AWS-LC keeps the key pair and a copy of the seed in `OPENSSL_malloc`
//! allocations, which `OPENSSL_free` cleanses when the key is freed.

use std::ptr::{self, NonNull};

use aws_lc_sys as aws_lc;
use zeroize::Zeroizing;

use crate::SensitiveBackendError;

/// Length of a seed: `d` then `z`.
pub const ML_KEM_1024_SEED_BYTES: usize = 64;
/// Length of an encapsulation key.
pub const ML_KEM_1024_PUBLIC_KEY_BYTES: usize = 1568;
/// Length of a decapsulation key.
pub const ML_KEM_1024_PRIVATE_KEY_BYTES: usize = 3168;

/// An ML-KEM-1024 key pair in FIPS 203 encodings.
pub struct MlKem1024KeyPair {
    /// The 3168-byte decapsulation key.
    pub private_key: Zeroizing<Vec<u8>>,
    /// The 1568-byte encapsulation key.
    pub public_key: Vec<u8>,
}

struct Context(NonNull<aws_lc::EVP_PKEY_CTX>);

impl Drop for Context {
    fn drop(&mut self) {
        // SAFETY: this guard uniquely owns the live context.
        unsafe { aws_lc::EVP_PKEY_CTX_free(self.0.as_ptr()) }
    }
}

struct Key(*mut aws_lc::EVP_PKEY);

impl Drop for Key {
    fn drop(&mut self) {
        // SAFETY: this guard uniquely owns the key, or holds null, which
        // `EVP_PKEY_free` ignores. Freeing the KEM key cleanses its secret
        // key and seed copies.
        unsafe { aws_lc::EVP_PKEY_free(self.0) }
    }
}

/// Derives the ML-KEM-1024 key pair of `seed`, whose first 32 bytes are `d`
/// and last 32 are `z`.
pub fn ml_kem_1024_key_pair_from_seed(
    seed: &[u8; ML_KEM_1024_SEED_BYTES],
) -> Result<MlKem1024KeyPair, SensitiveBackendError> {
    // Idempotent, and required if AWS-LC is ever built without its static
    // initializer.
    aws_lc::init();
    let result = derive(seed);
    // SAFETY: no arguments; it only clears this thread's error queue, which a
    // failed call may have filled.
    unsafe { aws_lc::ERR_clear_error() };
    result
}

fn derive(seed: &[u8; ML_KEM_1024_SEED_BYTES]) -> Result<MlKem1024KeyPair, SensitiveBackendError> {
    // SAFETY: the id names a built-in method and the engine is null; a
    // non-null result is uniquely owned by the guard.
    let context = unsafe { aws_lc::EVP_PKEY_CTX_new_id(aws_lc::EVP_PKEY_KEM, ptr::null_mut()) };
    let context = Context(NonNull::new(context).ok_or(SensitiveBackendError::AllocationFailure)?);
    // SAFETY: the context is live and has no key yet.
    if unsafe { aws_lc::EVP_PKEY_CTX_kem_set_params(context.0.as_ptr(), aws_lc::NID_MLKEM1024) }
        != 1
    {
        return Err(SensitiveBackendError::BackendFailure);
    }
    // SAFETY: the context is live and configured for ML-KEM-1024.
    if unsafe { aws_lc::EVP_PKEY_keygen_init(context.0.as_ptr()) } != 1 {
        return Err(SensitiveBackendError::BackendFailure);
    }
    let mut key = Key(ptr::null_mut());
    let mut seed_length = seed.len();
    // SAFETY: the context is initialized for key generation, `key.0` is a
    // writable null slot that receives a new key owned by the guard, and the
    // seed is readable for `seed_length` bytes, which AWS-LC checks against
    // the parameter set's 64.
    if unsafe {
        aws_lc::EVP_PKEY_keygen_deterministic(
            context.0.as_ptr(),
            &mut key.0,
            seed.as_ptr(),
            &mut seed_length,
        )
    } != 1
        || key.0.is_null()
    {
        return Err(SensitiveBackendError::BackendFailure);
    }

    let mut private_key = Zeroizing::new(vec![0_u8; ML_KEM_1024_PRIVATE_KEY_BYTES]);
    let mut private_length = private_key.len();
    // SAFETY: the key is live and the output is writable for
    // `private_length` bytes; AWS-LC writes at most that and reports the count.
    if unsafe {
        aws_lc::EVP_PKEY_get_raw_private_key(key.0, private_key.as_mut_ptr(), &mut private_length)
    } != 1
        || private_length != ML_KEM_1024_PRIVATE_KEY_BYTES
    {
        return Err(SensitiveBackendError::BackendFailure);
    }
    let mut public_key = vec![0_u8; ML_KEM_1024_PUBLIC_KEY_BYTES];
    let mut public_length = public_key.len();
    // SAFETY: as above, for the public key.
    if unsafe {
        aws_lc::EVP_PKEY_get_raw_public_key(key.0, public_key.as_mut_ptr(), &mut public_length)
    } != 1
        || public_length != ML_KEM_1024_PUBLIC_KEY_BYTES
    {
        return Err(SensitiveBackendError::BackendFailure);
    }
    Ok(MlKem1024KeyPair {
        private_key,
        public_key,
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_seed_always_gives_the_same_key_pair() {
        let first = ml_kem_1024_key_pair_from_seed(&[7; ML_KEM_1024_SEED_BYTES]).expect("first");
        let second = ml_kem_1024_key_pair_from_seed(&[7; ML_KEM_1024_SEED_BYTES]).expect("second");
        let other = ml_kem_1024_key_pair_from_seed(&[8; ML_KEM_1024_SEED_BYTES]).expect("other");
        assert_eq!(*first.private_key, *second.private_key);
        assert_eq!(first.public_key, second.public_key);
        assert_ne!(first.public_key, other.public_key);
        // FIPS 203: dk = dk_PKE || ek || H(ek) || z.
        assert_eq!(&first.private_key[1536..3104], first.public_key.as_slice());
        assert_eq!(&first.private_key[3136..], &[7; 32]);
    }
}
