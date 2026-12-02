//! XChaCha20-Poly1305 (draft-irtf-cfrg-xchacha-03).
//!
//! HChaCha20 of the key and the first 16 bytes of the nonce gives a subkey,
//! under which AWS-LC's ChaCha20-Poly1305 (RFC 8439) runs with the nonce
//! `0x00000000 || the last 8 bytes`. HChaCha20 is the `hchacha` of the pinned
//! RustCrypto `chacha20`. The subkey lives in a zeroizing buffer; the working
//! state of HChaCha20 is a stack array that is not wiped, like the stack of
//! AWS-LC's own ChaCha20.

use aws_lc_rs::aead::CHACHA20_POLY1305;
use chacha20::{
    Key,
    cipher::{
        consts::{U10, U16},
        generic_array::GenericArray,
    },
    hchacha,
};
use zeroize::{Zeroize, Zeroizing};

use crate::{
    primitives::{self, CipherOperation, PrimitiveError},
    protocol::CipherDirection,
};

/// Length of a key.
pub(crate) const KEY_BYTES: usize = 32;
/// Length of a nonce.
pub(crate) const NONCE_BYTES: usize = 24;
/// Length of the authentication tag.
pub(crate) const TAG_BYTES: usize = 16;
/// The largest plaintext: four times the 256 KiB objects of native accounts.
pub(crate) const MAX_PLAINTEXT_BYTES: usize = 1024 * 1024;
/// The largest associated data.
pub(crate) const MAX_ASSOCIATED_DATA_BYTES: usize = 64 * 1024;

/// HChaCha20 subkey and the 12-byte ChaCha20-Poly1305 nonce of `nonce`.
fn subkey(
    key: &[u8; KEY_BYTES],
    nonce: &[u8; NONCE_BYTES],
) -> (Zeroizing<[u8; KEY_BYTES]>, [u8; 12]) {
    let mut derived = hchacha::<U10>(
        Key::from_slice(key),
        GenericArray::<u8, U16>::from_slice(&nonce[..16]),
    );
    let mut subkey = Zeroizing::new([0_u8; KEY_BYTES]);
    subkey.copy_from_slice(&derived);
    derived.as_mut_slice().zeroize();
    let mut inner = [0_u8; 12];
    inner[4..].copy_from_slice(&nonce[16..]);
    (subkey, inner)
}

/// Seals `buffer` in place and appends the tag. Reserve [`TAG_BYTES`] beyond
/// its length so that no plaintext is left in a retired allocation.
pub(crate) fn seal_in_place(
    key: &[u8; KEY_BYTES],
    nonce: &[u8; NONCE_BYTES],
    associated_data: &[u8],
    buffer: &mut Vec<u8>,
) -> Result<(), PrimitiveError> {
    let (subkey, inner) = subkey(key, nonce);
    primitives::aead_in_place(
        &CHACHA20_POLY1305,
        CipherOperation::Encrypt,
        subkey.as_slice(),
        &inner,
        associated_data,
        buffer,
    )
}

/// Opens `buffer` in place and drops the tag. Anything that does not open,
/// a buffer shorter than the tag included, fails authentication.
pub(crate) fn open_in_place(
    key: &[u8; KEY_BYTES],
    nonce: &[u8; NONCE_BYTES],
    associated_data: &[u8],
    buffer: &mut Vec<u8>,
) -> Result<(), PrimitiveError> {
    if buffer.len() < TAG_BYTES {
        return Err(PrimitiveError::AuthenticationFailed);
    }
    let (subkey, inner) = subkey(key, nonce);
    primitives::aead_in_place(
        &CHACHA20_POLY1305,
        CipherOperation::Decrypt,
        subkey.as_slice(),
        &inner,
        associated_data,
        buffer,
    )
}

/// The `xchacha20_poly1305` operation: ciphertext and tag when encrypting,
/// plaintext when decrypting.
pub(crate) fn process(
    direction: CipherDirection,
    key: Vec<u8>,
    nonce: Vec<u8>,
    associated_data: Vec<u8>,
    data: Vec<u8>,
) -> Result<Vec<u8>, PrimitiveError> {
    // The dispatcher moves the secrets out of the protobuf request, so the
    // locals must own them under a zeroizing guard before any early return.
    let key = Zeroizing::new(key);
    let nonce = Zeroizing::new(nonce);
    let associated_data = Zeroizing::new(associated_data);
    let mut data = Zeroizing::new(data);
    let key: &[u8; KEY_BYTES] = key
        .as_slice()
        .try_into()
        .map_err(|_| PrimitiveError::InvalidArgument)?;
    let nonce: &[u8; NONCE_BYTES] = nonce
        .as_slice()
        .try_into()
        .map_err(|_| PrimitiveError::InvalidArgument)?;
    if associated_data.len() > MAX_ASSOCIATED_DATA_BYTES {
        return Err(PrimitiveError::ResourceLimit);
    }
    match direction {
        CipherDirection::Encrypt => {
            if data.len() > MAX_PLAINTEXT_BYTES {
                return Err(PrimitiveError::ResourceLimit);
            }
            let mut buffer = Zeroizing::new(Vec::with_capacity(data.len() + TAG_BYTES));
            buffer.extend_from_slice(&data);
            seal_in_place(key, nonce, &associated_data, &mut buffer)?;
            Ok(std::mem::take(&mut *buffer))
        }
        CipherDirection::Decrypt => {
            if data.len() > MAX_PLAINTEXT_BYTES + TAG_BYTES {
                return Err(PrimitiveError::ResourceLimit);
            }
            open_in_place(key, nonce, &associated_data, &mut data)?;
            Ok(std::mem::take(&mut *data))
        }
        CipherDirection::Unspecified => Err(PrimitiveError::InvalidArgument),
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::{
        PROTOCOL_VERSION, call,
        protocol::{
            self, NativeErrorCode, NativeRequest, NativeResponse, XChaCha20Poly1305Request,
            native_request, native_response,
        },
    };
    use prost::Message;

    fn hex(value: &str) -> Vec<u8> {
        let value: String = value.split_whitespace().collect();
        assert_eq!(value.len() % 2, 0, "test hex must have an even length");
        (0..value.len())
            .step_by(2)
            .map(|index| u8::from_str_radix(&value[index..index + 2], 16).expect("test hex"))
            .collect()
    }

    // draft-irtf-cfrg-xchacha-03, appendix A.3.1.
    const PLAINTEXT: &str = "4c616469657320616e642047656e746c656d656e206f662074686520636c6173
        73206f66202739393a204966204920636f756c64206f6666657220796f75206f
        6e6c79206f6e652074697020666f7220746865206675747572652c2073756e73
        637265656e20776f756c642062652069742e";
    const AAD: &str = "50515253c0c1c2c3c4c5c6c7";
    const KEY: &str = "808182838485868788898a8b8c8d8e8f909192939495969798999a9b9c9d9e9f";
    const NONCE: &str = "404142434445464748494a4b4c4d4e4f5051525354555657";
    const CIPHERTEXT: &str = "bd6d179d3e83d43b9576579493c0e939572a1700252bfaccbed2902c21396cbb
        731c7f1b0b4aa6440bf3a82f4eda7e39ae64c6708c54c216cb96b72e1213b452
        2f8c9ba40db5d945b11b69b982c1bb9e3f3fac2bc369488f76b2383565d3fff9
        21f9664c97637da9768812f615c68b13b52e";
    const TAG: &str = "c0875924c1c7987947deafd8780acf49";

    fn run(
        direction: CipherDirection,
        key: &str,
        nonce: &str,
        aad: &str,
        data: Vec<u8>,
    ) -> Vec<u8> {
        process(direction, hex(key), hex(nonce), hex(aad), data).expect("process")
    }

    fn sealed_vector() -> Vec<u8> {
        [hex(CIPHERTEXT), hex(TAG)].concat()
    }

    fn invoke(request: XChaCha20Poly1305Request) -> NativeResponse {
        let request = NativeRequest {
            protocol_version: PROTOCOL_VERSION,
            operation: Some(native_request::Operation::Xchacha20Poly1305(request)),
        };
        NativeResponse::decode(call(&request.encode_to_vec()).as_slice()).expect("response")
    }

    fn code(response: &NativeResponse) -> i32 {
        let status = response.status.as_ref().expect("status");
        assert_eq!(status.operation, "xchacha20_poly1305");
        status.code
    }

    #[test]
    fn hchacha20_matches_the_draft_vector() {
        // draft-irtf-cfrg-xchacha-03, section 2.2.1. The draft's nonce is 16
        // bytes; the subkey takes the first 16 of the 24.
        let key: [u8; 32] = hex("000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f")
            .try_into()
            .expect("key");
        let mut nonce = [0_u8; NONCE_BYTES];
        nonce[..16].copy_from_slice(&hex("000000090000004a0000000031415927"));
        let (subkey, inner) = subkey(&key, &nonce);
        assert_eq!(
            subkey.to_vec(),
            hex("82413b4227b27bfed30e42508a877d73a0f9e4d58a74a853c12ec41326d3ecdc"),
        );
        assert_eq!(inner, [0; 12]);
    }

    #[test]
    fn aead_matches_the_draft_vector_in_both_directions() {
        let sealed = run(CipherDirection::Encrypt, KEY, NONCE, AAD, hex(PLAINTEXT));
        assert_eq!(sealed, sealed_vector());
        let opened = run(CipherDirection::Decrypt, KEY, NONCE, AAD, sealed_vector());
        assert_eq!(opened, hex(PLAINTEXT));
    }

    #[test]
    fn a_change_anywhere_fails_authentication() {
        let sealed = sealed_vector();
        for index in [0, 57, sealed.len() - 16, sealed.len() - 1] {
            let mut forged = sealed.clone();
            forged[index] ^= 1;
            assert_eq!(
                process(
                    CipherDirection::Decrypt,
                    hex(KEY),
                    hex(NONCE),
                    hex(AAD),
                    forged
                ),
                Err(PrimitiveError::AuthenticationFailed),
            );
        }
        let mut aad = hex(AAD);
        aad[0] ^= 1;
        let mut nonce = hex(NONCE);
        nonce[23] ^= 1;
        let mut early_nonce = hex(NONCE);
        early_nonce[0] ^= 1;
        let mut key = hex(KEY);
        key[31] ^= 1;
        for (key, nonce, aad) in [
            (hex(KEY), hex(NONCE), aad),
            (hex(KEY), nonce, hex(AAD)),
            (hex(KEY), early_nonce, hex(AAD)),
            (key, hex(NONCE), hex(AAD)),
        ] {
            assert_eq!(
                process(CipherDirection::Decrypt, key, nonce, aad, sealed.clone()),
                Err(PrimitiveError::AuthenticationFailed),
            );
        }
        for length in [0, TAG_BYTES - 1] {
            assert_eq!(
                process(
                    CipherDirection::Decrypt,
                    hex(KEY),
                    hex(NONCE),
                    hex(AAD),
                    vec![0; length],
                ),
                Err(PrimitiveError::AuthenticationFailed),
            );
        }
    }

    #[test]
    fn sizes_and_limits_are_checked() {
        for (key, nonce) in [(vec![0; 31], vec![0; 24]), (vec![0; 32], vec![0; 12])] {
            assert_eq!(
                process(CipherDirection::Encrypt, key, nonce, Vec::new(), Vec::new()),
                Err(PrimitiveError::InvalidArgument),
            );
        }
        let empty = run(CipherDirection::Encrypt, KEY, NONCE, "", Vec::new());
        assert_eq!(empty.len(), TAG_BYTES);
        assert!(
            run(CipherDirection::Decrypt, KEY, NONCE, "", empty).is_empty(),
            "an empty plaintext round-trips",
        );
        let largest = run(
            CipherDirection::Encrypt,
            KEY,
            NONCE,
            "",
            vec![1; MAX_PLAINTEXT_BYTES],
        );
        assert_eq!(
            run(CipherDirection::Decrypt, KEY, NONCE, "", largest),
            vec![1; MAX_PLAINTEXT_BYTES],
        );
        assert_eq!(
            process(
                CipherDirection::Encrypt,
                hex(KEY),
                hex(NONCE),
                Vec::new(),
                vec![0; MAX_PLAINTEXT_BYTES + 1],
            ),
            Err(PrimitiveError::ResourceLimit),
        );
        assert_eq!(
            process(
                CipherDirection::Decrypt,
                hex(KEY),
                hex(NONCE),
                Vec::new(),
                vec![0; MAX_PLAINTEXT_BYTES + TAG_BYTES + 1],
            ),
            Err(PrimitiveError::ResourceLimit),
        );
        assert_eq!(
            process(
                CipherDirection::Encrypt,
                hex(KEY),
                hex(NONCE),
                vec![0; MAX_ASSOCIATED_DATA_BYTES + 1],
                Vec::new(),
            ),
            Err(PrimitiveError::ResourceLimit),
        );
        assert_eq!(
            process(
                CipherDirection::Unspecified,
                hex(KEY),
                hex(NONCE),
                Vec::new(),
                Vec::new(),
            ),
            Err(PrimitiveError::InvalidArgument),
        );
    }

    #[test]
    fn dispatched_requests_report_their_codes() {
        let request = |direction: CipherDirection, data: Vec<u8>| XChaCha20Poly1305Request {
            direction: direction as i32,
            key: hex(KEY),
            nonce: hex(NONCE),
            associated_data: hex(AAD),
            data,
        };
        let response = invoke(request(CipherDirection::Encrypt, hex(PLAINTEXT)));
        assert_eq!(code(&response), NativeErrorCode::Ok as i32);
        assert_eq!(
            response.result,
            Some(native_response::Result::BytesValue(sealed_vector())),
        );
        let mut forged = sealed_vector();
        forged[0] ^= 1;
        let response = invoke(request(CipherDirection::Decrypt, forged));
        assert_eq!(
            code(&response),
            NativeErrorCode::AuthenticationFailed as i32
        );
        assert!(response.result.is_none());
        let response = invoke(request(CipherDirection::Unspecified, Vec::new()));
        assert_eq!(code(&response), NativeErrorCode::InvalidArgument as i32);
    }

    #[test]
    fn decoded_secret_request_zeroizes_on_invalid_argument() {
        let encoded = NativeRequest {
            protocol_version: PROTOCOL_VERSION,
            operation: Some(native_request::Operation::Xchacha20Poly1305(
                XChaCha20Poly1305Request {
                    direction: CipherDirection::Encrypt as i32,
                    key: b"short secret key".to_vec(),
                    nonce: hex(NONCE),
                    associated_data: Vec::new(),
                    data: b"secret".to_vec(),
                },
            )),
        }
        .encode_to_vec();
        protocol::reset_zeroized_secret_request_drops();
        let response = NativeResponse::decode(call(&encoded).as_slice()).expect("response");
        assert_eq!(code(&response), NativeErrorCode::InvalidArgument as i32);
        assert_eq!(protocol::zeroized_secret_request_drops(), 1);
    }
}
