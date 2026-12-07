//! ML-DSA-44 (FIPS 204) signing and verification with a context string.
//!
//! `aws-lc-rs` signs and verifies pure ML-DSA with an empty context only.
//! OpenSSH's `ssh-mldsa44-ed25519` composite passes its label as the FIPS 204
//! context, so this adapter calls AWS-LC directly: the key pair comes from the
//! 32-byte seed `xi` through `EVP_PKEY_pqdsa_new_raw_private_key`, and the
//! context is set on the `EVP_DigestSign`/`EVP_DigestVerify` operation.
//! Signing is hedged: AWS-LC draws the 32-byte `rnd` of FIPS 204 from its
//! random source, as OpenSSH does. AWS-LC keeps the expanded key and the seed
//! in `OPENSSL_malloc` allocations, which `OPENSSL_free` cleanses when the key
//! is freed.

use std::ptr::{self, NonNull};

use aws_lc_sys as aws_lc;

use crate::SensitiveBackendError;

/// Length of a key generation seed, `xi`.
pub const ML_DSA_44_SEED_BYTES: usize = 32;
/// Length of an ML-DSA-44 public key.
pub const ML_DSA_44_PUBLIC_KEY_BYTES: usize = 1312;
/// Length of an ML-DSA-44 signature.
pub const ML_DSA_44_SIGNATURE_BYTES: usize = 2420;
/// The longest context string FIPS 204 admits.
pub const ML_DSA_MAX_CONTEXT_BYTES: usize = 255;

struct Key(NonNull<aws_lc::EVP_PKEY>);

impl Drop for Key {
    fn drop(&mut self) {
        // SAFETY: this guard uniquely owns the key. Freeing an ML-DSA key
        // cleanses its expanded secret key and seed copies.
        unsafe { aws_lc::EVP_PKEY_free(self.0.as_ptr()) }
    }
}

struct DigestContext(NonNull<aws_lc::EVP_MD_CTX>);

impl Drop for DigestContext {
    fn drop(&mut self) {
        // SAFETY: this guard uniquely owns the context. Freeing it also frees
        // the `EVP_PKEY_CTX` that `EVP_DigestSignInit` or
        // `EVP_DigestVerifyInit` attached, which holds a reference to the key.
        unsafe { aws_lc::EVP_MD_CTX_free(self.0.as_ptr()) }
    }
}

impl DigestContext {
    fn new() -> Result<Self, SensitiveBackendError> {
        // SAFETY: no arguments; a non-null result is uniquely owned by the
        // guard.
        let context = unsafe { aws_lc::EVP_MD_CTX_new() };
        NonNull::new(context)
            .map(Self)
            .ok_or(SensitiveBackendError::AllocationFailure)
    }
}

/// Runs `operation`, then clears this thread's AWS-LC error queue, which a
/// failed call may have filled.
fn with_clean_errors<T>(operation: impl FnOnce() -> T) -> T {
    // Idempotent, and required if AWS-LC is ever built without its static
    // initializer.
    aws_lc::init();
    let result = operation();
    // SAFETY: no arguments; it only clears this thread's error queue.
    unsafe { aws_lc::ERR_clear_error() };
    result
}

fn private_key(seed: &[u8; ML_DSA_44_SEED_BYTES]) -> Result<Key, SensitiveBackendError> {
    // SAFETY: the seed is readable for its 32 bytes, which AWS-LC recognizes
    // as the ML-DSA-44 seed length and expands into a key pair; a non-null
    // result is uniquely owned by the guard.
    let key = unsafe {
        aws_lc::EVP_PKEY_pqdsa_new_raw_private_key(aws_lc::NID_MLDSA44, seed.as_ptr(), seed.len())
    };
    NonNull::new(key)
        .map(Key)
        .ok_or(SensitiveBackendError::BackendFailure)
}

/// The ML-DSA-44 public key of a 32-byte seed, FIPS 204 `KeyGen_internal(xi)`.
pub fn ml_dsa_44_public_key_from_seed(
    seed: &[u8; ML_DSA_44_SEED_BYTES],
) -> Result<Vec<u8>, SensitiveBackendError> {
    with_clean_errors(|| {
        let key = private_key(seed)?;
        let mut public_key = vec![0_u8; ML_DSA_44_PUBLIC_KEY_BYTES];
        let mut length = public_key.len();
        // SAFETY: the key is live and the output is writable for `length`
        // bytes; AWS-LC writes at most that and reports the count.
        if unsafe {
            aws_lc::EVP_PKEY_get_raw_public_key(
                key.0.as_ptr(),
                public_key.as_mut_ptr(),
                &mut length,
            )
        } != 1
            || length != ML_DSA_44_PUBLIC_KEY_BYTES
        {
            return Err(SensitiveBackendError::BackendFailure);
        }
        Ok(public_key)
    })
}

/// The hedged ML-DSA-44 signature of `message` under `context` by the key
/// pair of a 32-byte seed, FIPS 204 `ML-DSA.Sign`.
pub fn ml_dsa_44_sign(
    seed: &[u8; ML_DSA_44_SEED_BYTES],
    message: &[u8],
    context: &[u8],
) -> Result<Vec<u8>, SensitiveBackendError> {
    if context.len() > ML_DSA_MAX_CONTEXT_BYTES {
        return Err(SensitiveBackendError::BackendFailure);
    }
    with_clean_errors(|| {
        let key = private_key(seed)?;
        let digest = DigestContext::new()?;
        let mut key_context = ptr::null_mut();
        // SAFETY: both contexts are live; the digest and engine are null, as
        // pure ML-DSA hashes the message itself. AWS-LC stores a borrowed
        // `EVP_PKEY_CTX` owned by `digest` in `key_context` and takes its own
        // reference to the key.
        if unsafe {
            aws_lc::EVP_DigestSignInit(
                digest.0.as_ptr(),
                &mut key_context,
                ptr::null(),
                ptr::null_mut(),
                key.0.as_ptr(),
            )
        } != 1
            || key_context.is_null()
        {
            return Err(SensitiveBackendError::BackendFailure);
        }
        set_context(key_context, context)?;
        let mut signature = vec![0_u8; ML_DSA_44_SIGNATURE_BYTES];
        let mut length = signature.len();
        // SAFETY: the context is initialized for signing, the output is
        // writable for `length` bytes, and the message is readable for its
        // length, including zero.
        if unsafe {
            aws_lc::EVP_DigestSign(
                digest.0.as_ptr(),
                signature.as_mut_ptr(),
                &mut length,
                message.as_ptr(),
                message.len(),
            )
        } != 1
            || length != ML_DSA_44_SIGNATURE_BYTES
        {
            return Err(SensitiveBackendError::BackendFailure);
        }
        Ok(signature)
    })
}

/// `true` if `signature` is a valid ML-DSA-44 signature of `message` under
/// `context` by `public_key`; a key, a signature or a context of another size
/// is not.
#[must_use]
pub fn ml_dsa_44_verify(
    public_key: &[u8],
    message: &[u8],
    context: &[u8],
    signature: &[u8],
) -> bool {
    if public_key.len() != ML_DSA_44_PUBLIC_KEY_BYTES
        || signature.len() != ML_DSA_44_SIGNATURE_BYTES
        || context.len() > ML_DSA_MAX_CONTEXT_BYTES
    {
        return false;
    }
    with_clean_errors(|| verify(public_key, message, context, signature).unwrap_or(false))
}

/// Whether `public_key` is an ML-DSA-44 public key AWS-LC loads. A key of
/// another length is not one; FIPS 204 `pkDecode` admits every key of the
/// right length, so AWS-LC failing to load one is a backend failure.
pub fn ml_dsa_44_is_public_key(public_key: &[u8]) -> Result<bool, SensitiveBackendError> {
    if public_key.len() != ML_DSA_44_PUBLIC_KEY_BYTES {
        return Ok(false);
    }
    with_clean_errors(|| public_key_of(public_key).map(|_| true))
}

fn public_key_of(public_key: &[u8]) -> Result<Key, SensitiveBackendError> {
    // SAFETY: the input is readable for its length, which AWS-LC checks
    // against the parameter set; a non-null result is uniquely owned by the
    // guard.
    let key = unsafe {
        aws_lc::EVP_PKEY_pqdsa_new_raw_public_key(
            aws_lc::NID_MLDSA44,
            public_key.as_ptr(),
            public_key.len(),
        )
    };
    NonNull::new(key)
        .map(Key)
        .ok_or(SensitiveBackendError::BackendFailure)
}

fn verify(
    public_key: &[u8],
    message: &[u8],
    context: &[u8],
    signature: &[u8],
) -> Result<bool, SensitiveBackendError> {
    let key = public_key_of(public_key)?;
    let digest = DigestContext::new()?;
    let mut key_context = ptr::null_mut();
    // SAFETY: as in `ml_dsa_44_sign`, for verification.
    if unsafe {
        aws_lc::EVP_DigestVerifyInit(
            digest.0.as_ptr(),
            &mut key_context,
            ptr::null(),
            ptr::null_mut(),
            key.0.as_ptr(),
        )
    } != 1
        || key_context.is_null()
    {
        return Err(SensitiveBackendError::BackendFailure);
    }
    set_context(key_context, context)?;
    // SAFETY: the context is initialized for verification, and the signature
    // and the message are readable for their lengths, including zero.
    let valid = unsafe {
        aws_lc::EVP_DigestVerify(
            digest.0.as_ptr(),
            signature.as_ptr(),
            signature.len(),
            message.as_ptr(),
            message.len(),
        )
    } == 1;
    Ok(valid)
}

fn set_context(
    key_context: *mut aws_lc::EVP_PKEY_CTX,
    context: &[u8],
) -> Result<(), SensitiveBackendError> {
    if context.is_empty() {
        return Ok(());
    }
    // SAFETY: the key context is live, owned by the caller's digest context,
    // and the context string is readable for its length, at most 255 bytes;
    // AWS-LC copies it.
    if unsafe {
        aws_lc::EVP_PKEY_CTX_set1_signature_context_string(
            key_context,
            context.as_ptr(),
            context.len(),
        )
    } != 1
    {
        return Err(SensitiveBackendError::BackendFailure);
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    const CONTEXT: &[u8] = b"COMPSIG-MLDSA44-Ed25519-SHA512";

    #[test]
    fn a_signature_verifies_only_under_its_own_context() {
        let seed = [7; ML_DSA_44_SEED_BYTES];
        let public_key = ml_dsa_44_public_key_from_seed(&seed).expect("public key");
        assert_eq!(public_key.len(), ML_DSA_44_PUBLIC_KEY_BYTES);
        assert_eq!(
            public_key,
            ml_dsa_44_public_key_from_seed(&seed).expect("same public key"),
        );
        assert_eq!(ml_dsa_44_is_public_key(&public_key), Ok(true));

        let signature = ml_dsa_44_sign(&seed, b"message", CONTEXT).expect("signature");
        assert!(ml_dsa_44_verify(
            &public_key,
            b"message",
            CONTEXT,
            &signature
        ));
        assert!(!ml_dsa_44_verify(
            &public_key,
            b"other",
            CONTEXT,
            &signature
        ));
        assert!(!ml_dsa_44_verify(&public_key, b"message", b"", &signature));
        assert!(!ml_dsa_44_verify(
            &public_key,
            b"message",
            b"other",
            &signature
        ));
        // Hedged: the same message signs differently each time.
        let again = ml_dsa_44_sign(&seed, b"message", CONTEXT).expect("second signature");
        assert_ne!(signature, again);
        assert!(ml_dsa_44_verify(&public_key, b"message", CONTEXT, &again));

        let empty = ml_dsa_44_sign(&seed, b"", b"").expect("empty context");
        assert!(ml_dsa_44_verify(&public_key, b"", b"", &empty));
        assert!(!ml_dsa_44_verify(&public_key, b"", CONTEXT, &empty));
    }

    #[test]
    fn malformed_inputs_are_refused() {
        let seed = [9; ML_DSA_44_SEED_BYTES];
        let public_key = ml_dsa_44_public_key_from_seed(&seed).expect("public key");
        let signature = ml_dsa_44_sign(&seed, b"m", CONTEXT).expect("signature");
        assert!(!ml_dsa_44_verify(
            &public_key[1..],
            b"m",
            CONTEXT,
            &signature
        ));
        assert!(!ml_dsa_44_verify(
            &public_key,
            b"m",
            CONTEXT,
            &signature[1..]
        ));
        assert!(!ml_dsa_44_verify(&public_key, b"m", &[0; 256], &signature));
        assert!(ml_dsa_44_sign(&seed, b"m", &[0; 256]).is_err());
        assert_eq!(ml_dsa_44_is_public_key(&public_key[1..]), Ok(false));
        assert_eq!(ml_dsa_44_is_public_key(&[]), Ok(false));
    }
}
