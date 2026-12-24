//! Labels, and the hash and key derivation of native accounts built on them.
//!
//! A label is ASCII with no zero byte. The fixed labels of this library are
//! joined to a prefix the caller gives, as release and development builds
//! use different ones:
//!
//! - `H(label, data)` = SHA-256(label || 0x00 || data);
//! - `KDF(key, label, context, n)` = HKDF-SHA256 (RFC 5869), both steps, with
//!   `key` as input keying material, a salt of zero length, and
//!   label || 0x00 || context as info.

use keyguard_crypto_sensitive::{DigestAlgorithm, DigestContext};
use zeroize::Zeroizing;

use crate::primitives::{self, PrimitiveError};

/// The longest label, and the longest prefix.
pub(crate) const MAX_LABEL_BYTES: usize = 255;
/// The longest context.
pub(crate) const MAX_CONTEXT_BYTES: usize = 64 * 1024;

/// Checks that `label` is 1 to [`MAX_LABEL_BYTES`] ASCII bytes, none zero.
pub(crate) fn check(label: &[u8]) -> Result<(), PrimitiveError> {
    if (1..=MAX_LABEL_BYTES).contains(&label.len())
        && label.iter().all(|byte| (1..0x80).contains(byte))
    {
        Ok(())
    } else {
        Err(PrimitiveError::InvalidArgument)
    }
}

/// The full label `prefix || name`.
pub(crate) fn join(prefix: &[u8], name: &str) -> Result<Vec<u8>, PrimitiveError> {
    check(prefix)?;
    let label = [prefix, name.as_bytes()].concat();
    check(&label)?;
    Ok(label)
}

/// Checks the size of a context.
pub(crate) fn check_context(context: &[u8]) -> Result<(), PrimitiveError> {
    if context.len() > MAX_CONTEXT_BYTES {
        Err(PrimitiveError::ResourceLimit)
    } else {
        Ok(())
    }
}

/// `H(label, parts joined)`.
pub(crate) fn hash(label: &[u8], parts: &[&[u8]]) -> Result<[u8; 32], PrimitiveError> {
    let failure = |_| PrimitiveError::CryptoFailure;
    let mut digest = DigestContext::new(DigestAlgorithm::Sha256).map_err(failure)?;
    digest.update(label).map_err(failure)?;
    digest.update(&[0]).map_err(failure)?;
    for part in parts {
        digest.update(part).map_err(failure)?;
    }
    let mut output = [0_u8; 32];
    digest.finalize_into(&mut output).map_err(failure)?;
    Ok(output)
}

/// `KDF(key, label, context parts joined, length)`.
pub(crate) fn kdf(
    key: &[u8],
    label: &[u8],
    context: &[&[u8]],
    length: u32,
) -> Result<Zeroizing<Vec<u8>>, PrimitiveError> {
    let mut info =
        Vec::with_capacity(label.len() + 1 + context.iter().map(|part| part.len()).sum::<usize>());
    info.extend_from_slice(label);
    info.push(0);
    for part in context {
        info.extend_from_slice(part);
    }
    // A present, empty salt runs both steps of RFC 5869; an absent one would
    // skip the first, see `primitives::hkdf_sha256`.
    primitives::hkdf_sha256(key.to_vec(), Some(Vec::new()), Some(info), length).map(Zeroizing::new)
}

/// `KDF(key, label, context parts joined, 32)`, the length of a key.
pub(crate) fn kdf32(
    key: &[u8],
    label: &[u8],
    context: &[&[u8]],
) -> Result<Zeroizing<[u8; 32]>, PrimitiveError> {
    let derived = kdf(key, label, context, 32)?;
    let mut output = Zeroizing::new([0_u8; 32]);
    output.copy_from_slice(&derived);
    Ok(output)
}

/// `label || 0x00 || context`, the associated data of a box or a seal.
pub(crate) fn associated_data(label: &[u8], context: &[u8]) -> Vec<u8> {
    let mut data = Vec::with_capacity(label.len() + 1 + context.len());
    data.extend_from_slice(label);
    data.push(0);
    data.extend_from_slice(context);
    data
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::test_support::HkdfLength;
    use aws_lc_rs::{digest, hkdf};

    #[test]
    fn labels_are_ascii_without_zero_bytes() {
        assert_eq!(
            join(b"kg-native/v1/", "seal"),
            Ok(b"kg-native/v1/seal".to_vec())
        );
        for prefix in [
            &b""[..],
            b"a\0b",
            b"caf\xc3\xa9",
            &[b'a'; MAX_LABEL_BYTES + 1],
        ] {
            assert_eq!(join(prefix, "seal"), Err(PrimitiveError::InvalidArgument));
        }
        // The joined label must fit too.
        assert_eq!(
            join(&[b'a'; MAX_LABEL_BYTES], "seal"),
            Err(PrimitiveError::InvalidArgument),
        );
        assert_eq!(check(&[0x7f]), Ok(()));
        assert_eq!(check(&[0x80]), Err(PrimitiveError::InvalidArgument));
    }

    #[test]
    fn hash_and_kdf_match_aws_lc_hkdf_and_sha256() {
        // A second computation through AWS-LC's own HKDF and SHA-256, which
        // share none of the HMAC loop above.
        let label = b"kg-test/id/entry";
        let expected = digest::digest(&digest::SHA256, b"kg-test/id/entry\0abcdef");
        assert_eq!(
            hash(label, &[b"abc", b"def"]).expect("hash"),
            expected.as_ref(),
        );

        for length in [32_usize, 64, 100] {
            let mut expected = vec![0_u8; length];
            hkdf::Salt::new(hkdf::HKDF_SHA256, &[])
                .extract(b"input keying material")
                .expand(&[b"kg-test/wrap\0", b"context"], HkdfLength(length))
                .expect("expand")
                .fill(&mut expected)
                .expect("fill");
            assert_eq!(
                *kdf(
                    b"input keying material",
                    b"kg-test/wrap",
                    &[b"con", b"text"],
                    u32::try_from(length).expect("length"),
                )
                .expect("kdf"),
                expected,
            );
        }
    }
}
