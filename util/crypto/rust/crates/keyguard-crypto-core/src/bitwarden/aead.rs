//! The content ciphers of Bitwarden COSE messages.
//!
//! AES-GCM and ChaCha20-Poly1305 run on AWS-LC, as every other AEAD of this
//! crate. XChaCha20-Poly1305 adds the HChaCha20 subkey step in front of it,
//! and XAES-256-GCM its own key derivation, see [`super::xaes256gcm`]. The
//! AES-256-CBC-HMAC-SHA256 AEAD frames the crate's CBC and HMAC primitives.

use aws_lc_rs::{aead::AES_256_GCM, constant_time};
use chacha20::hchacha;
use cipher::{consts::U10, generic_array::GenericArray};
use zeroize::{Zeroize, Zeroizing};

use super::xaes256gcm;
use crate::primitives::{self, CipherOperation, PrimitiveError};

/// The standard COSE identifier of AES-256-GCM.
const COSE_A256GCM: i64 = 3;
/// Bitwarden's private-use COSE identifier of XChaCha20-Poly1305.
const COSE_XCHACHA20_POLY1305: i64 = -70_000;
/// Bitwarden's private-use COSE identifier of XAES-256-GCM.
const COSE_XAES_256_GCM: i64 = -70_010;
/// Bitwarden's private-use COSE identifier of its AES-256-CBC-HMAC-SHA256
/// AEAD, the profile a 64-byte key opens.
const COSE_AES_256_CBC_HMAC_SHA256: i64 = -70_011;

const EXTENDED_NONCE_BYTES: usize = 24;
const CHACHA20_POLY1305_NONCE_BYTES: usize = 12;
const HCHACHA20_INPUT_BYTES: usize = 16;

/// A content cipher, as the protected header of a message and the algorithm
/// of a COSE key name it.
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub(super) enum ContentAlgorithm {
    Aes256Gcm,
    XAes256Gcm,
    XChaCha20Poly1305,
    Aes256CbcHmacSha256,
}

impl ContentAlgorithm {
    /// Maps a COSE algorithm identifier.
    pub(super) const fn from_cose_identifier(identifier: i64) -> Option<Self> {
        match identifier {
            COSE_A256GCM => Some(Self::Aes256Gcm),
            COSE_XAES_256_GCM => Some(Self::XAes256Gcm),
            COSE_XCHACHA20_POLY1305 => Some(Self::XChaCha20Poly1305),
            COSE_AES_256_CBC_HMAC_SHA256 => Some(Self::Aes256CbcHmacSha256),
            _ => None,
        }
    }

    /// Maps the algorithm of a COSE header.
    pub(super) fn from_cose(algorithm: &coset::Algorithm) -> Option<Self> {
        match algorithm {
            coset::Algorithm::Assigned(coset::iana::Algorithm::A256GCM) => Some(Self::Aes256Gcm),
            coset::Algorithm::PrivateUse(identifier) => Self::from_cose_identifier(*identifier)
                .filter(|algorithm| *algorithm != Self::Aes256Gcm),
            _ => None,
        }
    }

    /// The algorithm as a COSE header names it.
    pub(super) const fn to_cose(self) -> coset::Algorithm {
        match self {
            Self::Aes256Gcm => coset::Algorithm::Assigned(coset::iana::Algorithm::A256GCM),
            Self::XAes256Gcm => coset::Algorithm::PrivateUse(COSE_XAES_256_GCM),
            Self::XChaCha20Poly1305 => coset::Algorithm::PrivateUse(COSE_XCHACHA20_POLY1305),
            Self::Aes256CbcHmacSha256 => coset::Algorithm::PrivateUse(COSE_AES_256_CBC_HMAC_SHA256),
        }
    }

    /// Length of the nonce a message carries.
    pub(super) const fn nonce_bytes(self) -> usize {
        match self {
            Self::Aes256Gcm => 12,
            Self::XAes256Gcm | Self::XChaCha20Poly1305 => EXTENDED_NONCE_BYTES,
            Self::Aes256CbcHmacSha256 => primitives::AES_BLOCK_BYTES,
        }
    }

    /// Length the cipher adds to a plaintext that needs no padding.
    pub(super) const fn tag_bytes(self) -> usize {
        match self {
            Self::Aes256Gcm | Self::XAes256Gcm | Self::XChaCha20Poly1305 => 16,
            Self::Aes256CbcHmacSha256 => primitives::HMAC_SHA256_BYTES,
        }
    }
}

/// Opens `payload` in place and removes its tag.
pub(super) fn open_in_place(
    algorithm: ContentAlgorithm,
    key: &[u8],
    nonce: &[u8],
    associated_data: &[u8],
    payload: &mut Vec<u8>,
) -> Result<(), PrimitiveError> {
    if nonce.len() != algorithm.nonce_bytes() || payload.len() < algorithm.tag_bytes() {
        return Err(PrimitiveError::InvalidArgument);
    }
    match algorithm {
        ContentAlgorithm::Aes256CbcHmacSha256 => {
            aes256_cbc_hmac_sha256_open_in_place(key, nonce, associated_data, payload)
        }
        _ => stream_aead_in_place(
            algorithm,
            CipherOperation::Decrypt,
            key,
            nonce,
            associated_data,
            payload,
        ),
    }
}

/// Seals `payload` in place and appends its tag. The AES-256-CBC-HMAC-SHA256
/// AEAD is only opened: a 64-byte key writes type 2 values instead.
pub(super) fn seal_in_place(
    algorithm: ContentAlgorithm,
    key: &[u8],
    nonce: &[u8],
    associated_data: &[u8],
    payload: &mut Vec<u8>,
) -> Result<(), PrimitiveError> {
    if nonce.len() != algorithm.nonce_bytes() || algorithm == ContentAlgorithm::Aes256CbcHmacSha256
    {
        return Err(PrimitiveError::InvalidArgument);
    }
    stream_aead_in_place(
        algorithm,
        CipherOperation::Encrypt,
        key,
        nonce,
        associated_data,
        payload,
    )
}

fn stream_aead_in_place(
    algorithm: ContentAlgorithm,
    operation: CipherOperation,
    key: &[u8],
    nonce: &[u8],
    associated_data: &[u8],
    payload: &mut Vec<u8>,
) -> Result<(), PrimitiveError> {
    match algorithm {
        ContentAlgorithm::Aes256Gcm => primitives::aead_in_place(
            &AES_256_GCM,
            operation,
            key,
            nonce,
            associated_data,
            payload,
        ),
        ContentAlgorithm::XAes256Gcm => xaes256gcm::in_place(
            operation,
            key.try_into()
                .map_err(|_| PrimitiveError::InvalidArgument)?,
            nonce
                .try_into()
                .map_err(|_| PrimitiveError::InvalidArgument)?,
            associated_data,
            payload,
        ),
        ContentAlgorithm::XChaCha20Poly1305 => xchacha20_poly1305_in_place(
            operation,
            key.try_into()
                .map_err(|_| PrimitiveError::InvalidArgument)?,
            nonce
                .try_into()
                .map_err(|_| PrimitiveError::InvalidArgument)?,
            associated_data,
            payload,
        ),
        ContentAlgorithm::Aes256CbcHmacSha256 => Err(PrimitiveError::InvalidArgument),
    }
}

/// Opens Bitwarden's AES-256-CBC-HMAC-SHA256 AEAD in place: `payload` is the
/// CBC ciphertext followed by its 32-byte tag, and `key` the encryption key
/// followed by the MAC key.
///
/// Unlike type 2 EncStrings, the tag covers a domain separator and the
/// lengths of the ciphertext and of the associated data, so it binds the
/// COSE header a message carries. The tag is checked before any decryption.
fn aes256_cbc_hmac_sha256_open_in_place(
    key: &[u8],
    iv: &[u8],
    associated_data: &[u8],
    payload: &mut Vec<u8>,
) -> Result<(), PrimitiveError> {
    const KEY_BYTES: usize = 32;
    const MAC_DOMAIN_SEPARATOR: &[u8] = b"bitwarden.aes256-cbc-hmac-sha256-aead.v1";

    if key.len() != 2 * KEY_BYTES
        || iv.len() != primitives::AES_BLOCK_BYTES
        || payload.len() < primitives::HMAC_SHA256_BYTES + primitives::AES_BLOCK_BYTES
        || !(payload.len() - primitives::HMAC_SHA256_BYTES)
            .is_multiple_of(primitives::AES_BLOCK_BYTES)
    {
        return Err(PrimitiveError::InvalidArgument);
    }
    let (encryption_key, mac_key) = key.split_at(KEY_BYTES);
    let ciphertext_length = payload.len() - primitives::HMAC_SHA256_BYTES;
    let (ciphertext, expected_mac) = payload.split_at(ciphertext_length);

    let mut actual_mac = Zeroizing::new([0_u8; primitives::HMAC_SHA256_BYTES]);
    primitives::hmac_sha256_into(
        mac_key,
        &[
            MAC_DOMAIN_SEPARATOR,
            iv,
            &(ciphertext.len() as u64).to_be_bytes(),
            ciphertext,
            &(associated_data.len() as u64).to_be_bytes(),
            associated_data,
        ],
        actual_mac.as_mut_slice(),
    )?;
    constant_time::verify_slices_are_equal(actual_mac.as_slice(), expected_mac)
        .map_err(|_| PrimitiveError::AuthenticationFailed)?;

    payload.truncate(ciphertext_length);
    primitives::aes256_cbc_pkcs7_decrypt_in_place(encryption_key, iv, payload)
}

/// XChaCha20-Poly1305: HChaCha20 over the key and the first 16 nonce bytes
/// yields the subkey, and the last 8 nonce bytes follow four zero bytes as
/// the nonce of ChaCha20-Poly1305.
fn xchacha20_poly1305_in_place(
    operation: CipherOperation,
    key: &[u8; 32],
    nonce: &[u8; EXTENDED_NONCE_BYTES],
    associated_data: &[u8],
    payload: &mut Vec<u8>,
) -> Result<(), PrimitiveError> {
    let mut derived = hchacha::<U10>(
        GenericArray::from_slice(key),
        GenericArray::from_slice(&nonce[..HCHACHA20_INPUT_BYTES]),
    );
    let mut subkey = Zeroizing::new([0_u8; 32]);
    subkey.copy_from_slice(derived.as_slice());
    derived.as_mut_slice().zeroize();

    let mut chacha_nonce = [0_u8; CHACHA20_POLY1305_NONCE_BYTES];
    chacha_nonce[4..].copy_from_slice(&nonce[HCHACHA20_INPUT_BYTES..]);
    primitives::chacha20_poly1305_in_place(
        operation,
        subkey.as_ref(),
        &chacha_nonce,
        associated_data,
        payload,
    )
}

#[cfg(test)]
mod tests {
    use super::{super::test_support::hex, *};

    /// draft-irtf-cfrg-xchacha-03, appendix A.3.1.
    #[test]
    fn matches_the_xchacha20_poly1305_draft_vector() {
        let plaintext = b"Ladies and Gentlemen of the class of '99: If I could offer you only one tip for the future, sunscreen would be it.";
        let key = hex("808182838485868788898a8b8c8d8e8f909192939495969798999a9b9c9d9e9f");
        let nonce = hex("404142434445464748494a4b4c4d4e4f5051525354555657");
        let aad = hex("50515253c0c1c2c3c4c5c6c7");
        let sealed = hex(concat!(
            "bd6d179d3e83d43b9576579493c0e939572a1700252bfaccbed2902c21396cbb",
            "731c7f1b0b4aa6440bf3a82f4eda7e39ae64c6708c54c216cb96b72e1213b452",
            "2f8c9ba40db5d945b11b69b982c1bb9e3f3fac2bc369488f76b2383565d3fff9",
            "21f9664c97637da9768812f615c68b13b52e",
            "c0875924c1c7987947deafd8780acf49",
        ));

        let mut payload = plaintext.to_vec();
        seal_in_place(
            ContentAlgorithm::XChaCha20Poly1305,
            &key,
            &nonce,
            &aad,
            &mut payload,
        )
        .unwrap();
        assert_eq!(payload, sealed);
        open_in_place(
            ContentAlgorithm::XChaCha20Poly1305,
            &key,
            &nonce,
            &aad,
            &mut payload,
        )
        .unwrap();
        assert_eq!(payload, plaintext);
    }

    #[test]
    fn every_stream_cipher_round_trips_and_authenticates() {
        for algorithm in [
            ContentAlgorithm::Aes256Gcm,
            ContentAlgorithm::XAes256Gcm,
            ContentAlgorithm::XChaCha20Poly1305,
        ] {
            let key = [5_u8; 32];
            let nonce = vec![9_u8; algorithm.nonce_bytes()];
            let mut payload = b"secret".to_vec();
            seal_in_place(algorithm, &key, &nonce, b"aad", &mut payload).unwrap();
            assert_eq!(payload.len(), 6 + algorithm.tag_bytes());

            let mut tampered = payload.clone();
            tampered[0] ^= 1;
            assert_eq!(
                open_in_place(algorithm, &key, &nonce, b"aad", &mut tampered),
                Err(PrimitiveError::AuthenticationFailed)
            );
            let mut other_aad = payload.clone();
            assert_eq!(
                open_in_place(algorithm, &key, &nonce, b"dad", &mut other_aad),
                Err(PrimitiveError::AuthenticationFailed)
            );
            open_in_place(algorithm, &key, &nonce, b"aad", &mut payload).unwrap();
            assert_eq!(payload, b"secret");
        }
    }

    #[test]
    fn rejects_nonces_keys_and_payloads_of_the_wrong_size() {
        for algorithm in [
            ContentAlgorithm::Aes256Gcm,
            ContentAlgorithm::XAes256Gcm,
            ContentAlgorithm::XChaCha20Poly1305,
            ContentAlgorithm::Aes256CbcHmacSha256,
        ] {
            let key = vec![5_u8; 32];
            let nonce = vec![9_u8; algorithm.nonce_bytes() + 1];
            let mut payload = vec![0_u8; 64];
            assert_eq!(
                open_in_place(algorithm, &key, &nonce, &[], &mut payload),
                Err(PrimitiveError::InvalidArgument)
            );
            assert_eq!(
                seal_in_place(algorithm, &key, &nonce, &[], &mut payload),
                Err(PrimitiveError::InvalidArgument)
            );
            let nonce = vec![9_u8; algorithm.nonce_bytes()];
            let mut short = vec![0_u8; algorithm.tag_bytes() - 1];
            assert_eq!(
                open_in_place(algorithm, &key, &nonce, &[], &mut short),
                Err(PrimitiveError::InvalidArgument)
            );
            let mut payload = vec![0_u8; 64];
            assert_eq!(
                open_in_place(algorithm, &key[..31], &nonce, &[], &mut payload),
                Err(PrimitiveError::InvalidArgument)
            );
        }
        // A 64-byte key never seals.
        let mut payload = b"secret".to_vec();
        assert_eq!(
            seal_in_place(
                ContentAlgorithm::Aes256CbcHmacSha256,
                &[5_u8; 64],
                &[9_u8; 16],
                &[],
                &mut payload,
            ),
            Err(PrimitiveError::InvalidArgument)
        );
    }

    #[test]
    fn maps_cose_identifiers_both_ways() {
        for algorithm in [
            ContentAlgorithm::Aes256Gcm,
            ContentAlgorithm::XAes256Gcm,
            ContentAlgorithm::XChaCha20Poly1305,
            ContentAlgorithm::Aes256CbcHmacSha256,
        ] {
            assert_eq!(
                ContentAlgorithm::from_cose(&algorithm.to_cose()),
                Some(algorithm)
            );
        }
        // AES-256-GCM is a registered algorithm, never a private-use one.
        assert_eq!(
            ContentAlgorithm::from_cose(&coset::Algorithm::PrivateUse(3)),
            None
        );
        assert_eq!(
            ContentAlgorithm::from_cose(&coset::Algorithm::Assigned(
                coset::iana::Algorithm::A128GCM
            )),
            None
        );
        assert_eq!(ContentAlgorithm::from_cose_identifier(-70_001), None);
    }
}
