//! XAES-256-GCM, the extended-nonce AES-GCM of <https://c2sp.org/XAES-256-GCM>.
//!
//! The first half of the 24-byte nonce derives a fresh AES-256-GCM key with
//! one CMAC-based counter-mode step; the second half is the GCM nonce.

use aes::Aes256;
use aws_lc_rs::aead::AES_256_GCM;
use cipher::{Block, BlockEncrypt, KeyInit};
use zeroize::Zeroizing;

use crate::primitives::{self, AES_BLOCK_BYTES, CipherOperation, PrimitiveError};

const KEY_BYTES: usize = 32;
const NONCE_BYTES: usize = 24;
const GCM_NONCE_BYTES: usize = 12;

/// Seals by appending the tag, or opens and removes it.
pub(super) fn in_place(
    operation: CipherOperation,
    key: &[u8; KEY_BYTES],
    nonce: &[u8; NONCE_BYTES],
    associated_data: &[u8],
    payload: &mut Vec<u8>,
) -> Result<(), PrimitiveError> {
    let derived_key = derive_key(key, nonce)?;
    primitives::aead_in_place(
        &AES_256_GCM,
        operation,
        derived_key.as_ref(),
        &nonce[GCM_NONCE_BYTES..],
        associated_data,
        payload,
    )
}

fn derive_key(
    key: &[u8; KEY_BYTES],
    nonce: &[u8; NONCE_BYTES],
) -> Result<Zeroizing<[u8; KEY_BYTES]>, PrimitiveError> {
    let cipher = Aes256::new_from_slice(key).map_err(|_| PrimitiveError::CryptoFailure)?;
    let mut l = Zeroizing::new([0_u8; AES_BLOCK_BYTES]);
    cipher.encrypt_block(Block::<Aes256>::from_mut_slice(l.as_mut()));
    let cmac_subkey = double_cmac_subkey(&l);

    let mut derived_key = Zeroizing::new([0_u8; KEY_BYTES]);
    let (output_blocks, remainder) = derived_key.as_mut().as_chunks_mut::<AES_BLOCK_BYTES>();
    debug_assert!(remainder.is_empty());
    for (counter, output) in [1_u8, 2_u8].into_iter().zip(output_blocks) {
        let mut message = Zeroizing::new([0_u8; AES_BLOCK_BYTES]);
        message[..4].copy_from_slice(&[0, counter, b'X', 0]);
        message[4..].copy_from_slice(&nonce[..GCM_NONCE_BYTES]);
        for (byte, subkey_byte) in message.iter_mut().zip(cmac_subkey.iter()) {
            *byte ^= subkey_byte;
        }
        cipher.encrypt_block(Block::<Aes256>::from_mut_slice(message.as_mut()));
        output.copy_from_slice(message.as_ref());
    }
    Ok(derived_key)
}

/// Doubles a block in GF(2^128), as CMAC derives its first subkey.
fn double_cmac_subkey(input: &[u8; AES_BLOCK_BYTES]) -> Zeroizing<[u8; AES_BLOCK_BYTES]> {
    let mut output = Zeroizing::new([0_u8; AES_BLOCK_BYTES]);
    let mut carry = 0_u8;
    for (input_byte, output_byte) in input.iter().rev().zip(output.iter_mut().rev()) {
        let next_carry = input_byte >> 7;
        *output_byte = (input_byte << 1) | carry;
        carry = next_carry;
    }
    let reduction_mask = 0_u8.wrapping_sub(carry);
    output[AES_BLOCK_BYTES - 1] ^= 0x87 & reduction_mask;
    output
}

#[cfg(test)]
mod tests {
    use super::{super::test_support::hex, *};

    const NONCE: &[u8; NONCE_BYTES] = b"ABCDEFGHIJKLMNOPQRSTUVWX";
    const PLAINTEXT: &[u8] = b"XAES-256-GCM";

    /// The two known-answer vectors of the C2SP specification, with the
    /// intermediate values of its key derivation.
    #[test]
    fn matches_the_c2sp_known_answer_vectors() {
        let vectors = [
            (
                [1_u8; KEY_BYTES],
                "7298caa565031eadc6ce23d23ea66378",
                "e531954aca063d5b8d9c47a47d4cc6f0",
                "c8612c9ed53fe43e8e005b828a1631a0bbcb6ab2f46514ec4f439fcfd0fa969b",
                b"".as_slice(),
                "ce546ef63c9cc60765923609b33a9a1974e96e52daf2fcf7075e2271",
            ),
            (
                [3_u8; KEY_BYTES],
                "91c08762876dccf9ba204a33768fa5fe",
                "23810ec50edb99f374409466ed1f4b7b",
                "e9c621d4cdd9b11b00a6427ad7e559aeedd66b3857646677748f8ca796cb3fd8",
                b"c2sp.org/XAES-256-GCM".as_slice(),
                "986ec1832593df5443a179437fd083bf3fdb41abd740a21f71eb769d",
            ),
        ];

        for (key, expected_l, expected_subkey, expected_key, aad, expected_ciphertext) in vectors {
            let cipher = Aes256::new_from_slice(&key).unwrap();
            let mut l = [0_u8; AES_BLOCK_BYTES];
            cipher.encrypt_block(Block::<Aes256>::from_mut_slice(&mut l));
            assert_eq!(l.as_slice(), hex(expected_l));
            assert_eq!(double_cmac_subkey(&l).as_slice(), hex(expected_subkey));
            assert_eq!(
                derive_key(&key, NONCE).unwrap().as_slice(),
                hex(expected_key)
            );

            let mut payload = PLAINTEXT.to_vec();
            in_place(CipherOperation::Encrypt, &key, NONCE, aad, &mut payload).unwrap();
            assert_eq!(payload, hex(expected_ciphertext));
            in_place(CipherOperation::Decrypt, &key, NONCE, aad, &mut payload).unwrap();
            assert_eq!(payload, PLAINTEXT);
        }
    }

    #[test]
    fn rejects_a_tampered_tag_nonce_and_associated_data() {
        let key = [7_u8; KEY_BYTES];
        let mut sealed = PLAINTEXT.to_vec();
        in_place(CipherOperation::Encrypt, &key, NONCE, b"aad", &mut sealed).unwrap();

        let open = |nonce: &[u8; NONCE_BYTES], aad: &[u8], mut payload: Vec<u8>| {
            in_place(CipherOperation::Decrypt, &key, nonce, aad, &mut payload)
        };
        let mut tampered = sealed.clone();
        *tampered.last_mut().unwrap() ^= 1;
        assert_eq!(
            open(NONCE, b"aad", tampered),
            Err(PrimitiveError::AuthenticationFailed)
        );
        // Either half of the nonce changes the result: the first the key,
        // the second the GCM nonce.
        for index in [0, NONCE_BYTES - 1] {
            let mut nonce = *NONCE;
            nonce[index] ^= 1;
            assert_eq!(
                open(&nonce, b"aad", sealed.clone()),
                Err(PrimitiveError::AuthenticationFailed)
            );
        }
        assert_eq!(
            open(NONCE, b"other", sealed.clone()),
            Err(PrimitiveError::AuthenticationFailed)
        );
        assert!(open(NONCE, b"aad", sealed).is_ok());
    }
}
