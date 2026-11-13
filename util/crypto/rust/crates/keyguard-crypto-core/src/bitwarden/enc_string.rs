//! The COSE_Encrypt0 of a type 7 EncString.
//!
//! The content type in the protected header says what the plaintext is. Only
//! UTF-8 text is padded, to hide its length. A symmetric key travels as its
//! 64 raw bytes or as an unpadded COSE_Key; both leave this module in their
//! encoded form, so a caller never holds an unpadded COSE_Key.

use coset::{
    Header, HeaderBuilder, Label, RegisteredLabel,
    iana::CoapContentFormat::{Cbor, CoseKey, OctetStream, Pkcs8},
};
use prost::Message;
use zeroize::Zeroizing;

use super::{
    cose,
    key::{self, LEGACY_KEY_BYTES, SymmetricKey},
    padded_secret, secret_with_capacity, unpadded_length,
};
use crate::{
    MAX_CONTROL_ENVELOPE_BYTES,
    primitives::PrimitiveError,
    protocol::{
        BitwardenContentFormat, BitwardenEncStringOpenRequest, BitwardenEncStringOpenResult,
        BitwardenEncStringSealRequest, BitwardenEncStringSealResult,
    },
};

const CONTENT_TYPE_PADDED_UTF8: &str = "application/x.bitwarden.utf8-padded";
const CONTENT_TYPE_LEGACY_KEY: &str = "application/x.bitwarden.legacy-key";
const CONTENT_TYPE_SPKI_PUBLIC_KEY: &str = "application/x.bitwarden.spki-public-key";
/// UTF-8 text is padded to the next multiple of this, always by at least one byte.
const UTF8_PADDING_BLOCK_BYTES: usize = 32;
/// Leaves room for the protobuf and COSE framing inside a control envelope.
const MAX_MESSAGE_BYTES: usize = MAX_CONTROL_ENVELOPE_BYTES - 1024;
const MAX_PLAINTEXT_BYTES: usize = MAX_MESSAGE_BYTES - 1024;

/// What the protected header of a message says its plaintext is.
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub(super) enum WireContent {
    Utf8,
    Pkcs8PrivateKey,
    SpkiPublicKey,
    LegacyKey,
    CoseKey,
    OctetStream,
    Cbor,
}

impl WireContent {
    fn from_header(header: &Header) -> Option<Self> {
        match header.content_type.as_ref()? {
            RegisteredLabel::Text(value) => match value.as_str() {
                CONTENT_TYPE_PADDED_UTF8 => Some(Self::Utf8),
                CONTENT_TYPE_LEGACY_KEY => Some(Self::LegacyKey),
                CONTENT_TYPE_SPKI_PUBLIC_KEY => Some(Self::SpkiPublicKey),
                _ => None,
            },
            RegisteredLabel::Assigned(Pkcs8) => Some(Self::Pkcs8PrivateKey),
            RegisteredLabel::Assigned(CoseKey) => Some(Self::CoseKey),
            RegisteredLabel::Assigned(OctetStream) => Some(Self::OctetStream),
            RegisteredLabel::Assigned(Cbor) => Some(Self::Cbor),
            RegisteredLabel::Assigned(_) => None,
        }
    }

    fn header(self) -> Header {
        let builder = HeaderBuilder::new();
        match self {
            Self::Utf8 => builder.content_type(CONTENT_TYPE_PADDED_UTF8.to_owned()),
            Self::LegacyKey => builder.content_type(CONTENT_TYPE_LEGACY_KEY.to_owned()),
            Self::SpkiPublicKey => builder.content_type(CONTENT_TYPE_SPKI_PUBLIC_KEY.to_owned()),
            Self::Pkcs8PrivateKey => builder.content_format(Pkcs8),
            Self::CoseKey => builder.content_format(CoseKey),
            Self::OctetStream => builder.content_format(OctetStream),
            Self::Cbor => builder.content_format(Cbor),
        }
        .build()
    }
}

/// Opens a type 7 EncString; returns an encoded [`BitwardenEncStringOpenResult`].
pub(crate) fn open(mut request: BitwardenEncStringOpenRequest) -> Result<Vec<u8>, PrimitiveError> {
    let encoded_key = Zeroizing::new(std::mem::take(&mut request.key));
    let message = std::mem::take(&mut request.cose_encrypt0);
    let key = key::parse(&encoded_key)?;
    let (plaintext, content) = open_message(&key, &message)?;

    let (mut plaintext, content_format) = match content {
        WireContent::Utf8 => (plaintext, BitwardenContentFormat::Utf8),
        WireContent::Pkcs8PrivateKey => (plaintext, BitwardenContentFormat::Pkcs8PrivateKey),
        WireContent::SpkiPublicKey => (plaintext, BitwardenContentFormat::SpkiPublicKey),
        WireContent::OctetStream => (plaintext, BitwardenContentFormat::OctetStream),
        WireContent::Cbor => (plaintext, BitwardenContentFormat::Cbor),
        WireContent::LegacyKey => {
            if plaintext.len() != LEGACY_KEY_BYTES {
                return Err(PrimitiveError::InvalidArgument);
            }
            (plaintext, BitwardenContentFormat::SymmetricKey)
        }
        WireContent::CoseKey => {
            let encoded = key::encode_cose_key(&plaintext)?;
            // The padded key must read back as a symmetric key: the same
            // content format also wraps signing keys, which are not.
            key::parse(&encoded)?;
            (encoded, BitwardenContentFormat::SymmetricKey)
        }
    };
    Ok(BitwardenEncStringOpenResult {
        plaintext: std::mem::take(&mut *plaintext),
        content_format: content_format as i32,
    }
    .encode_to_vec())
}

/// Seals a type 7 EncString; returns an encoded [`BitwardenEncStringSealResult`].
pub(crate) fn seal(mut request: BitwardenEncStringSealRequest) -> Result<Vec<u8>, PrimitiveError> {
    let content_format = BitwardenContentFormat::try_from(request.content_format)
        .map_err(|_| PrimitiveError::InvalidArgument)?;
    let encoded_key = Zeroizing::new(std::mem::take(&mut request.key));
    let plaintext = Zeroizing::new(std::mem::take(&mut request.plaintext));
    if plaintext.len() > MAX_PLAINTEXT_BYTES {
        return Err(PrimitiveError::ResourceLimit);
    }
    let key = key::parse(&encoded_key)?;
    if !key.can_seal_enc_string() {
        return Err(PrimitiveError::NoUsableKey);
    }

    let (content, plaintext) = match content_format {
        BitwardenContentFormat::Unspecified => return Err(PrimitiveError::InvalidArgument),
        BitwardenContentFormat::Utf8 => {
            std::str::from_utf8(&plaintext).map_err(|_| PrimitiveError::InvalidArgument)?;
            let padded_length =
                UTF8_PADDING_BLOCK_BYTES * (1 + plaintext.len() / UTF8_PADDING_BLOCK_BYTES);
            (WireContent::Utf8, padded_secret(&plaintext, padded_length)?)
        }
        BitwardenContentFormat::SymmetricKey => {
            // Only a key that parses is wrapped, so nothing else ever leaves
            // under a key content type.
            key::parse(&plaintext)?;
            if plaintext.len() == LEGACY_KEY_BYTES {
                (WireContent::LegacyKey, plaintext)
            } else {
                let length = unpadded_length(&plaintext)?;
                (
                    WireContent::CoseKey,
                    secret_with_capacity(&plaintext[..length], 0)?,
                )
            }
        }
        BitwardenContentFormat::Pkcs8PrivateKey => (WireContent::Pkcs8PrivateKey, plaintext),
        BitwardenContentFormat::SpkiPublicKey => (WireContent::SpkiPublicKey, plaintext),
        BitwardenContentFormat::OctetStream => (WireContent::OctetStream, plaintext),
        BitwardenContentFormat::Cbor => (WireContent::Cbor, plaintext),
    };
    let cose_encrypt0 = cose::seal(
        key.algorithm(),
        key.key_id(),
        key.material(),
        content.header(),
        &plaintext,
    )?;
    Ok(BitwardenEncStringSealResult { cose_encrypt0 }.encode_to_vec())
}

/// Opens the COSE_Encrypt0 of an EncString and removes the padding of text.
/// A key is returned as it travels: its 64 raw bytes or an unpadded COSE_Key.
pub(super) fn open_message(
    key: &SymmetricKey,
    message: &[u8],
) -> Result<(Zeroizing<Vec<u8>>, WireContent), PrimitiveError> {
    if message.len() > MAX_MESSAGE_BYTES {
        return Err(PrimitiveError::ResourceLimit);
    }
    if !key.opens_enc_strings() {
        return Err(PrimitiveError::InvalidArgument);
    }
    let cose::Opened {
        header,
        mut plaintext,
    } = cose::open(key, message)?;
    // Other protected values are authenticated and ignored. The namespaces mark a sealed object of another kind, which
    // must not open as an EncString.
    if header.rest.iter().any(|(label, _)| {
        *label == Label::Int(cose::OBJECT_KIND_LABEL)
            || *label == Label::Int(cose::CONTENT_KIND_LABEL)
    }) {
        return Err(PrimitiveError::InvalidArgument);
    }
    let content = WireContent::from_header(&header).ok_or(PrimitiveError::InvalidArgument)?;
    if content == WireContent::Utf8 {
        // Writers pad to the next block, and any padding length is
        // accepted.
        let length = unpadded_length(&plaintext)?;
        // The padding is not secret, so truncating without wiping it is fine.
        plaintext.truncate(length);
        std::str::from_utf8(&plaintext).map_err(|_| PrimitiveError::InvalidArgument)?;
    }
    Ok((plaintext, content))
}

#[cfg(test)]
mod tests {
    use coset::{CborSerializable, CoseEncrypt0, CoseEncrypt0Builder, Label, cbor::Value};
    use prost::Message;

    use super::{
        super::{
            fuzzing::{ed25519_signing_key, encoded_key},
            key::tests::{legacy_key, xaes_key, xchacha_key},
            test_support::{base64, fixture},
        },
        *,
    };
    use crate::{
        primitives,
        protocol::{
            BitwardenKeyAlgorithm, CipherDirection, reset_zeroized_secret_output_drops,
            reset_zeroized_secret_request_drops, zeroized_secret_output_drops,
            zeroized_secret_request_drops,
        },
    };

    const XCHACHA_PLAINTEXT: &[u8] = b"Keyguard XChaCha20-Poly1305 message";
    const LEGACY_PLAINTEXT: &[u8] = b"Keyguard AES-256-CBC-HMAC message";
    const LEGACY_TEXT: &[u8] = b"Keyguard type 7 text message";

    /// The key 0x00..0x1f with the key ID 0x00..0x0f as an XChaCha20-Poly1305
    /// key.
    fn xchacha_vector_key() -> Vec<u8> {
        encoded_key(BitwardenKeyAlgorithm::Xchacha20Poly1305)
    }

    /// An octet stream that [`xchacha_vector_key`] sealed.
    fn xchacha_encrypt0() -> Vec<u8> {
        let key = key::parse(&xchacha_vector_key()).unwrap();
        cose::seal(
            key.algorithm(),
            key.key_id(),
            key.material(),
            WireContent::OctetStream.header(),
            XCHACHA_PLAINTEXT,
        )
        .unwrap()
    }

    /// Seals `plaintext` as a COSE_Encrypt0 under the 64-byte key
    /// [`legacy_key`], with the AES-256-CBC-HMAC-SHA256 AEAD. Nothing but
    /// these tests writes such a message: the core only opens them.
    fn legacy_encrypt0(content: WireContent, plaintext: &[u8]) -> Vec<u8> {
        const MAC_DOMAIN_SEPARATOR: &[u8] = b"bitwarden.aes256-cbc-hmac-sha256-aead.v1";
        let key = key::parse(&legacy_key()).unwrap();
        let (encryption_key, mac_key) = key.material().split_at(32);
        let iv: Vec<u8> = (0_u8..16).map(|i| 0xe0 + i).collect();
        let mut protected = content.header();
        protected.alg = Some(key.algorithm().to_cose());
        protected.key_id = key.key_id().to_vec();
        CoseEncrypt0Builder::new()
            .protected(protected)
            .unprotected(HeaderBuilder::new().iv(iv.clone()).build())
            .create_ciphertext(plaintext, &[], |plaintext, associated_data| {
                let mut payload = primitives::aes_cbc_pkcs7(
                    CipherDirection::Encrypt,
                    encryption_key.to_vec(),
                    iv.clone(),
                    plaintext.to_vec(),
                )
                .unwrap();
                let mut mac = [0_u8; 32];
                primitives::hmac_sha256_into(
                    mac_key,
                    &[
                        MAC_DOMAIN_SEPARATOR,
                        &iv,
                        &(payload.len() as u64).to_be_bytes(),
                        &payload,
                        &(associated_data.len() as u64).to_be_bytes(),
                        associated_data,
                    ],
                    &mut mac,
                )
                .unwrap();
                payload.extend_from_slice(&mac);
                payload
            })
            .build()
            .to_vec()
            .unwrap()
    }

    /// Text under the 64-byte key, padded to a block as type 7 text is.
    fn legacy_text_encrypt0() -> Vec<u8> {
        let padded = padded_secret(LEGACY_TEXT, 32).unwrap();
        legacy_encrypt0(WireContent::Utf8, &padded)
    }

    fn open_result(
        key: Vec<u8>,
        cose_encrypt0: Vec<u8>,
    ) -> Result<(Vec<u8>, BitwardenContentFormat), PrimitiveError> {
        let result = open(BitwardenEncStringOpenRequest { key, cose_encrypt0 })?;
        let mut result = BitwardenEncStringOpenResult::decode(result.as_slice()).unwrap();
        Ok((
            std::mem::take(&mut result.plaintext),
            result.content_format(),
        ))
    }

    fn seal_result(
        key: Vec<u8>,
        plaintext: &[u8],
        content_format: BitwardenContentFormat,
    ) -> Result<Vec<u8>, PrimitiveError> {
        let result = seal(BitwardenEncStringSealRequest {
            key,
            plaintext: plaintext.to_vec(),
            content_format: content_format as i32,
        })?;
        let result = BitwardenEncStringSealResult::decode(result.as_slice()).unwrap();
        Ok(result.cose_encrypt0)
    }

    #[test]
    fn opens_xchacha20_poly1305_messages() {
        assert_eq!(
            open_result(xchacha_vector_key(), xchacha_encrypt0()).unwrap(),
            (
                XCHACHA_PLAINTEXT.to_vec(),
                BitwardenContentFormat::OctetStream
            )
        );
    }

    #[test]
    fn opens_messages_under_a_sixty_four_byte_key() {
        assert_eq!(
            open_result(
                legacy_key(),
                legacy_encrypt0(WireContent::OctetStream, LEGACY_PLAINTEXT)
            )
            .unwrap(),
            (
                LEGACY_PLAINTEXT.to_vec(),
                BitwardenContentFormat::OctetStream
            )
        );
        assert_eq!(
            open_result(legacy_key(), legacy_text_encrypt0()).unwrap(),
            (LEGACY_TEXT.to_vec(), BitwardenContentFormat::Utf8)
        );
    }

    #[test]
    fn opens_the_captured_enc_strings() {
        let user_key = base64(fixture("account_user_key"));
        // The name of a folder.
        assert_eq!(
            open_result(user_key.clone(), base64(fixture("folder_name"))).unwrap(),
            (b"Fixture folder".to_vec(), BitwardenContentFormat::Utf8)
        );
        // The 64-byte key of a cipher, wrapped as a legacy key.
        let (cipher_key, content) =
            open_result(user_key, base64(fixture("cipher_key_wrapped"))).unwrap();
        assert_eq!(content, BitwardenContentFormat::SymmetricKey);
        assert_eq!(cipher_key, base64(fixture("cipher_key")));
        assert_eq!(cipher_key.len(), 64);
    }

    #[test]
    fn seals_and_opens_every_content_format() {
        let key = xaes_key();
        for (content_format, plaintext) in [
            (BitwardenContentFormat::Utf8, b"h\xc3\xa9llo".to_vec()),
            (BitwardenContentFormat::Utf8, Vec::new()),
            (BitwardenContentFormat::Pkcs8PrivateKey, vec![0x30; 40]),
            (BitwardenContentFormat::SpkiPublicKey, vec![0x30; 40]),
            (BitwardenContentFormat::OctetStream, vec![0xff; 16]),
            (BitwardenContentFormat::Cbor, vec![0xa0]),
            (BitwardenContentFormat::SymmetricKey, legacy_key()),
            (BitwardenContentFormat::SymmetricKey, xchacha_key()),
            (BitwardenContentFormat::SymmetricKey, xaes_key()),
        ] {
            let sealed = seal_result(key.clone(), &plaintext, content_format).unwrap();
            assert_eq!(
                open_result(key.clone(), sealed).unwrap(),
                (plaintext, content_format),
                "{content_format:?}"
            );
        }
    }

    #[test]
    fn writes_the_headers_of_every_content_format() {
        let key = xaes_key();
        let content_type = |plaintext: &[u8], content_format| {
            let sealed = seal_result(key.clone(), plaintext, content_format).unwrap();
            let envelope = CoseEncrypt0::from_slice(&sealed).unwrap();
            let protected = envelope.protected.header;
            assert_eq!(
                protected.alg,
                Some(coset::Algorithm::PrivateUse(-70_010)),
                "XAES-256-GCM"
            );
            assert_eq!(protected.key_id, key::parse(&xaes_key()).unwrap().key_id());
            assert!(protected.rest.is_empty());
            assert_eq!(envelope.unprotected.iv.len(), 24);
            protected.content_type.unwrap()
        };
        assert_eq!(
            content_type(b"text", BitwardenContentFormat::Utf8),
            RegisteredLabel::Text("application/x.bitwarden.utf8-padded".to_owned())
        );
        assert_eq!(
            content_type(&[0x30], BitwardenContentFormat::Pkcs8PrivateKey),
            RegisteredLabel::Assigned(Pkcs8)
        );
        assert_eq!(
            content_type(&[0x30], BitwardenContentFormat::SpkiPublicKey),
            RegisteredLabel::Text("application/x.bitwarden.spki-public-key".to_owned())
        );
        assert_eq!(
            content_type(&[1], BitwardenContentFormat::OctetStream),
            RegisteredLabel::Assigned(OctetStream)
        );
        // A 64-byte key travels as it is, a COSE key without its padding.
        assert_eq!(
            content_type(&legacy_key(), BitwardenContentFormat::SymmetricKey),
            RegisteredLabel::Text("application/x.bitwarden.legacy-key".to_owned())
        );
        assert_eq!(
            content_type(&xchacha_key(), BitwardenContentFormat::SymmetricKey),
            RegisteredLabel::Assigned(CoseKey)
        );
    }

    #[test]
    fn a_wrapped_cose_key_travels_without_its_padding() {
        let key = key::parse(&xaes_key()).unwrap();
        let wrapped = xchacha_key();
        let sealed =
            seal_result(xaes_key(), &wrapped, BitwardenContentFormat::SymmetricKey).unwrap();
        let (plaintext, content) = open_message(&key, &sealed).unwrap();
        assert_eq!(content, WireContent::CoseKey);
        assert_eq!(plaintext.as_slice(), &wrapped[..wrapped.len() - 1]);
    }

    #[test]
    fn text_is_padded_to_the_next_multiple_of_thirty_two_bytes() {
        let key = xaes_key();
        for (length, padded) in [(0, 32), (1, 32), (31, 32), (32, 64), (63, 64), (64, 96)] {
            let sealed = seal_result(
                key.clone(),
                &vec![b'a'; length],
                BitwardenContentFormat::Utf8,
            )
            .unwrap();
            let envelope = CoseEncrypt0::from_slice(&sealed).unwrap();
            assert_eq!(envelope.ciphertext.unwrap().len(), padded + 16, "{length}");
        }
    }

    #[test]
    fn sealing_uses_a_fresh_nonce_every_time() {
        let key = xaes_key();
        let nonce = || {
            let sealed = seal_result(key.clone(), b"text", BitwardenContentFormat::Utf8).unwrap();
            CoseEncrypt0::from_slice(&sealed).unwrap().unprotected.iv
        };
        assert_ne!(nonce(), nonce());
    }

    #[test]
    fn only_an_xaes_key_that_may_encrypt_seals() {
        for key in [legacy_key(), xchacha_key(), xchacha_vector_key()] {
            assert_eq!(
                seal_result(key, b"text", BitwardenContentFormat::Utf8),
                Err(PrimitiveError::NoUsableKey)
            );
        }
        // The key without the encrypt operation.
        let xaes = xaes_key();
        let mut decrypt_only = xaes[..xaes.len() - 1].to_vec();
        decrypt_only.remove(29);
        decrypt_only[28] = 0x81;
        let decrypt_only = key::encode_cose_key(&decrypt_only).unwrap().to_vec();
        assert_eq!(
            seal_result(decrypt_only.clone(), b"text", BitwardenContentFormat::Utf8),
            Err(PrimitiveError::NoUsableKey)
        );
        // It still opens what the full key sealed.
        let sealed = seal_result(xaes, b"text", BitwardenContentFormat::Utf8).unwrap();
        assert_eq!(
            open_result(decrypt_only, sealed).unwrap(),
            (b"text".to_vec(), BitwardenContentFormat::Utf8)
        );
    }

    #[test]
    fn a_key_that_may_not_decrypt_does_not_open() {
        let xaes = xaes_key();
        let sealed = seal_result(xaes.clone(), b"text", BitwardenContentFormat::Utf8).unwrap();
        let mut encrypt_only = xaes[..xaes.len() - 1].to_vec();
        encrypt_only.remove(30);
        encrypt_only[28] = 0x81;
        let encrypt_only = key::encode_cose_key(&encrypt_only).unwrap().to_vec();
        assert_eq!(
            open_result(encrypt_only, sealed),
            Err(PrimitiveError::NoUsableKey)
        );
    }

    #[test]
    fn rejects_plaintext_that_does_not_match_its_content_format() {
        let key = xaes_key();
        assert_eq!(
            seal_result(key.clone(), &[0xff, 0xfe], BitwardenContentFormat::Utf8),
            Err(PrimitiveError::InvalidArgument)
        );
        // Neither 64 bytes nor a padded COSE key.
        for plaintext in [vec![1_u8; 32], vec![1_u8; 63], vec![1_u8; 70]] {
            assert_eq!(
                seal_result(
                    key.clone(),
                    &plaintext,
                    BitwardenContentFormat::SymmetricKey
                ),
                Err(PrimitiveError::InvalidArgument)
            );
        }
        assert_eq!(
            seal_result(key, b"text", BitwardenContentFormat::Unspecified),
            Err(PrimitiveError::InvalidArgument)
        );
    }

    #[test]
    fn rejects_a_message_for_another_key_or_algorithm() {
        let sealed = seal_result(xaes_key(), b"text", BitwardenContentFormat::Utf8).unwrap();

        // Another key ID.
        let mut other_id = xaes_key();
        other_id[5] ^= 1;
        assert_eq!(
            open_result(other_id, sealed.clone()),
            Err(PrimitiveError::AuthenticationFailed)
        );
        // The same key ID, other key bytes.
        let mut other_key = xaes_key();
        other_key[40] ^= 1;
        assert_eq!(
            open_result(other_key, sealed.clone()),
            Err(PrimitiveError::AuthenticationFailed)
        );
        // A key of another algorithm, even with the ID the message names.
        assert_eq!(
            open_result(xchacha_vector_key(), sealed.clone()),
            Err(PrimitiveError::InvalidArgument)
        );
        assert_eq!(
            open_result(legacy_key(), sealed),
            Err(PrimitiveError::InvalidArgument)
        );
        // The 64-byte key profile names the derived key ID.
        let mut other_legacy = legacy_key();
        other_legacy[0] ^= 1;
        assert_eq!(
            open_result(
                other_legacy,
                legacy_encrypt0(WireContent::OctetStream, LEGACY_PLAINTEXT)
            ),
            Err(PrimitiveError::AuthenticationFailed)
        );
    }

    #[test]
    fn an_aes_256_gcm_key_does_not_open_an_enc_string() {
        let key = key::encode_decrypt_only_aes_256_gcm_key(&[0; 16], &[0; 32]).unwrap();
        assert_eq!(
            open_result(key.to_vec(), xchacha_encrypt0()),
            Err(PrimitiveError::InvalidArgument)
        );
    }

    #[test]
    fn rejects_tampering_with_any_part_of_a_message() {
        for (key, message) in [
            (xchacha_vector_key(), xchacha_encrypt0()),
            (
                legacy_key(),
                legacy_encrypt0(WireContent::OctetStream, LEGACY_PLAINTEXT),
            ),
        ] {
            let last = message.len() - 1;
            // The content type in the protected header, the nonce, the
            // ciphertext and the tag.
            for index in [13, 36, last - 40, last] {
                let mut tampered = message.clone();
                tampered[index] ^= 1;
                assert!(
                    open_result(key.clone(), tampered).is_err(),
                    "byte {index} of the message"
                );
            }
        }
    }

    #[test]
    fn rejects_headers_outside_the_profile() {
        let key = xaes_key();
        let sealed = seal_result(key.clone(), b"text", BitwardenContentFormat::Utf8).unwrap();
        let envelope = CoseEncrypt0::from_slice(&sealed).unwrap();
        let reject = |mutate: &dyn Fn(&mut CoseEncrypt0)| {
            let mut envelope = envelope.clone();
            // Re-encode the protected header from its fields.
            envelope.protected.original_data = None;
            mutate(&mut envelope);
            let message = envelope.to_vec().unwrap();
            assert_eq!(
                open_result(key.clone(), message),
                Err(PrimitiveError::InvalidArgument)
            );
        };

        reject(&|envelope| envelope.protected.header.alg = None);
        reject(&|envelope| envelope.protected.header.key_id.pop().map_or((), |_| ()));
        reject(&|envelope| envelope.protected.header.iv = vec![0; 24]);
        reject(&|envelope| envelope.unprotected.iv.pop().map_or((), |_| ()));
        reject(&|envelope| envelope.unprotected.key_id = vec![1]);
        reject(&|envelope| {
            envelope
                .unprotected
                .rest
                .push((Label::Int(99), Value::from(1)));
        });
        reject(&|envelope| envelope.ciphertext = None);

        // An authentic message whose protected header is outside the profile:
        // no content type, one this profile does not know, and a label of
        // another kind of object.
        let parsed_key = key::parse(&key).unwrap();
        let reject_sealed = |protected: Header| {
            let message = cose::seal(
                parsed_key.algorithm(),
                parsed_key.key_id(),
                parsed_key.material(),
                protected,
                b"text",
            )
            .unwrap();
            assert_eq!(
                open_result(key.clone(), message),
                Err(PrimitiveError::InvalidArgument)
            );
        };
        reject_sealed(Header::default());
        reject_sealed(
            HeaderBuilder::new()
                .content_type("text/plain".to_owned())
                .build(),
        );
        for label in [-80_001, -80_002] {
            let mut namespaced = WireContent::OctetStream.header();
            namespaced.rest.push((Label::Int(label), Value::from(1)));
            reject_sealed(namespaced);
        }

        // A protected value this profile does not know is ignored.
        let mut extended = WireContent::OctetStream.header();
        extended.rest.push((Label::Int(-80_003), Value::from(1)));
        extended
            .rest
            .push((Label::Text("x".to_owned()), Value::from(2)));
        let message = cose::seal(
            parsed_key.algorithm(),
            parsed_key.key_id(),
            parsed_key.material(),
            extended,
            b"text",
        )
        .unwrap();
        assert_eq!(
            open_result(key.clone(), message).unwrap(),
            (b"text".to_vec(), BitwardenContentFormat::OctetStream)
        );

        // Not a COSE_Encrypt0 at all.
        for message in [Vec::new(), vec![0x83], b"7.text".to_vec()] {
            assert_eq!(
                open_result(key.clone(), message),
                Err(PrimitiveError::InvalidArgument)
            );
        }
    }

    #[test]
    fn accepts_any_uniform_text_padding() {
        let key = key::parse(&xaes_key()).unwrap();
        let seal_padded = |padded: &[u8]| {
            cose::seal(
                key.algorithm(),
                key.key_id(),
                key.material(),
                WireContent::Utf8.header(),
                padded,
            )
            .unwrap()
        };
        // The next block, a length that is not a multiple of the block, and
        // padding longer than a block, all accepted.
        for (length, padding) in [(32, 28), (31, 27), (5, 1), (64, 60)] {
            let mut padded = b"text".to_vec();
            padded.resize(length, padding);
            let (plaintext, content) = open_message(&key, &seal_padded(&padded)).unwrap();
            assert_eq!(
                (plaintext.as_slice(), content),
                (b"text".as_slice(), WireContent::Utf8)
            );
        }

        // No padding at all, padding that is not uniform, and text that is
        // not UTF-8.
        let mut mixed = b"text".to_vec();
        mixed.resize(32, 28);
        mixed[10] = 1;
        let mut not_utf8 = vec![0xff_u8; 4];
        not_utf8.resize(32, 28);
        for padded in [vec![b'a'; 32], mixed, not_utf8, Vec::new()] {
            assert_eq!(
                open_message(&key, &seal_padded(&padded)).err(),
                Some(PrimitiveError::InvalidArgument)
            );
        }
    }

    #[test]
    fn a_wrapped_signing_key_is_not_returned_as_a_symmetric_key() {
        let key = key::parse(&xaes_key()).unwrap();
        let signing_key = ed25519_signing_key();
        let sealed = cose::seal(
            key.algorithm(),
            key.key_id(),
            key.material(),
            WireContent::CoseKey.header(),
            &signing_key,
        )
        .unwrap();
        assert_eq!(
            open_result(xaes_key(), sealed.clone()),
            Err(PrimitiveError::InvalidArgument)
        );
        // Inside the core it opens as the COSE key it is.
        let (plaintext, content) = open_message(&key, &sealed).unwrap();
        assert_eq!(content, WireContent::CoseKey);
        assert_eq!(plaintext.as_slice(), signing_key);
    }

    #[test]
    fn requests_and_plaintext_results_are_erased_on_drop() {
        reset_zeroized_secret_request_drops();
        reset_zeroized_secret_output_drops();
        let key = xaes_key();
        let sealed = seal_result(key.clone(), b"text", BitwardenContentFormat::Utf8).unwrap();
        assert_eq!(zeroized_secret_request_drops(), 1);
        open_result(key, sealed).unwrap();
        assert_eq!(zeroized_secret_request_drops(), 2);
        // The encoded result and the copy this test decoded.
        assert_eq!(zeroized_secret_output_drops(), 2);
    }
}
