//! Bitwarden account encryption v2.
//!
//! [`key`] parses the encoded symmetric keys, [`aead`] holds the content
//! ciphers and [`cose`] frames a message. On top of them, [`enc_string`]
//! opens and seals the COSE_Encrypt0 of a type 7 EncString, [`data_envelope`]
//! the sealed document of a vault item, and [`account_state`] verifies the
//! signed state of an account.
//!
//! Every COSE header is built and checked here, and the AEAD associated data
//! is always the COSE `Enc_structure` over the protected header as received.

mod account_state;
mod aead;
mod cose;
mod data_envelope;
mod enc_string;
// The unit tests share its builders; without the feature, the fuzz-only
// entry points go unused.
#[cfg(any(test, feature = "fuzzing"))]
#[cfg_attr(not(feature = "fuzzing"), allow(dead_code))]
pub mod fuzzing;
mod key;
mod xaes256gcm;

pub(crate) use account_state::verify as account_state_verify;
pub(crate) use data_envelope::{open as data_envelope_open, seal as data_envelope_seal};
pub(crate) use enc_string::{open as enc_string_open, seal as enc_string_seal};
pub(crate) use key::inspect as key_inspect;

use crate::primitives::PrimitiveError;

/// Removes the padding: the last `n` bytes each hold `n`.
///
/// The length is not bounded. A byte inside the padding that differs from the
/// last is rejected.
fn unpadded_length(padded: &[u8]) -> Result<usize, PrimitiveError> {
    let padding = usize::from(*padded.last().ok_or(PrimitiveError::InvalidArgument)?);
    if padding == 0 || padding > padded.len() {
        return Err(PrimitiveError::InvalidArgument);
    }
    let length = padded.len() - padding;
    if padded[length..]
        .iter()
        .any(|byte| usize::from(*byte) != padding)
    {
        return Err(PrimitiveError::InvalidArgument);
    }
    Ok(length)
}

/// Copies a secret into a buffer padded to at least `minimum` bytes, always
/// by at least one.
///
/// The buffer is reserved in full first, so padding it never leaves a copy
/// of the secret behind.
fn padded_secret(
    secret: &[u8],
    minimum: usize,
) -> Result<zeroize::Zeroizing<Vec<u8>>, PrimitiveError> {
    let padding = minimum.saturating_sub(secret.len()).max(1);
    let byte = u8::try_from(padding).map_err(|_| PrimitiveError::InvalidArgument)?;
    let mut padded = secret_with_capacity(secret, padding)?;
    padded.resize(secret.len() + padding, byte);
    Ok(padded)
}

/// Copies a secret into a buffer with room for `extra` more bytes.
fn secret_with_capacity(
    secret: &[u8],
    extra: usize,
) -> Result<zeroize::Zeroizing<Vec<u8>>, PrimitiveError> {
    let mut output = zeroize::Zeroizing::new(Vec::new());
    let capacity = secret
        .len()
        .checked_add(extra)
        .ok_or(PrimitiveError::ResourceLimit)?;
    output
        .try_reserve_exact(capacity)
        .map_err(|_| PrimitiveError::ResourceLimit)?;
    output.extend_from_slice(secret);
    Ok(output)
}

#[cfg(test)]
mod test_support {
    /// Decodes the standard, padded base64 of the test vectors.
    pub(super) fn base64(input: &str) -> Vec<u8> {
        use base64ct::{Base64, Encoding as _};
        Base64::decode_vec(input).expect("test vector must be valid base64")
    }

    /// Returns a vector of `tests/fixtures/bitwarden_v2.txt`.
    pub(super) fn fixture(name: &str) -> &'static str {
        let prefix = format!("{name}=");
        include_str!("../../tests/fixtures/bitwarden_v2.txt")
            .lines()
            .find_map(|line| line.strip_prefix(&prefix))
            .expect("Bitwarden fixture field must exist")
    }

    pub(super) fn hex(input: &str) -> Vec<u8> {
        let (pairs, remainder) = input.as_bytes().as_chunks::<2>();
        assert!(remainder.is_empty());
        pairs
            .iter()
            .map(|pair| {
                let pair = std::str::from_utf8(pair).expect("test vector must be ASCII");
                u8::from_str_radix(pair, 16).expect("test vector must be hex")
            })
            .collect()
    }
}

#[cfg(test)]
mod tests {
    use super::{padded_secret, unpadded_length};

    #[test]
    fn pads_to_the_minimum_and_always_by_at_least_one_byte() {
        for (length, minimum, expected) in [(63, 65, 65), (64, 65, 65), (65, 65, 66), (0, 32, 32)] {
            let data = padded_secret(&vec![0xaa; length], minimum).unwrap();
            assert_eq!(data.len(), expected);
            assert_eq!(unpadded_length(&data).unwrap(), length);
        }
    }

    #[test]
    fn rejects_padding_that_is_empty_too_long_or_inconsistent() {
        assert!(unpadded_length(&[]).is_err());
        assert!(unpadded_length(&[1, 2, 0]).is_err());
        assert!(unpadded_length(&[4, 4, 4]).is_err());
        assert!(unpadded_length(&[9, 3, 2, 3]).is_err());
        assert_eq!(unpadded_length(&[3, 3, 3]).unwrap(), 0);
    }
}
