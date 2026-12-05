//! DataEnvelope: the sealed CBOR document of a vault item.
//!
//! An envelope is a COSE_Encrypt0 under its own content-encryption key, a
//! COSE key that is wrapped separately with the key of the item. Two
//! namespaces in the protected header say what the envelope is and what it
//! holds, so an envelope sealed for one use does not open as another. The
//! document is padded to at least 64 bytes to hide the length of short ones.
//!
//! It seals with AES-256-GCM and also opens envelopes under
//! XChaCha20-Poly1305 and XAES-256-GCM.

use aws_lc_rs::rand;
use coset::{
    Header, HeaderBuilder, Label, RegisteredLabel,
    cbor::{Value, value::Integer},
};
use prost::Message;
use zeroize::Zeroizing;

use super::{
    aead::ContentAlgorithm,
    cose::{self, CONTENT_KIND_LABEL, OBJECT_KIND_LABEL},
    key::{self, COSE_KEY_MATERIAL_BYTES, KEY_ID_BYTES, SymmetricKey},
    padded_secret, unpadded_length,
};
use crate::{
    primitives::PrimitiveError,
    protocol::{
        BitwardenDataEnvelopeNamespace, BitwardenDataEnvelopeOpenRequest,
        BitwardenDataEnvelopeOpenResult, BitwardenDataEnvelopeSealRequest,
        BitwardenDataEnvelopeSealResult,
    },
};

const CONTENT_TYPE_PADDED_CBOR: &str = "application/x.bitwarden.cbor-padded";
const OBJECT_NAMESPACE_DATA_ENVELOPE: i64 = 2;
const CONTENT_NAMESPACE_VAULT_ITEM: i64 = 1;
/// A document is padded to at least this length, always by at least one byte.
const MIN_PADDED_BYTES: usize = 64;
/// The longest envelope this opens or seals, which bounds the memory and the
/// padding work. Its base64 fits in the 500,000 characters the server allows
/// for the data of a cipher; the Kotlin side checks that limit on the final
/// JSON.
const MAX_ENVELOPE_BYTES: usize = 375_000;
/// Leaves room for the COSE framing of the envelope, and for its wrapped key
/// and the JSON around it in the data of the cipher.
const MAX_DOCUMENT_BYTES: usize = MAX_ENVELOPE_BYTES - 2048;

/// Opens a DataEnvelope; returns an encoded [`BitwardenDataEnvelopeOpenResult`].
pub(crate) fn open(
    mut request: BitwardenDataEnvelopeOpenRequest,
) -> Result<Vec<u8>, PrimitiveError> {
    let namespace = content_namespace(request.expected_namespace)?;
    let encoded_key = Zeroizing::new(std::mem::take(&mut request.content_encryption_key));
    let message = std::mem::take(&mut request.cose_encrypt0);
    if message.len() > MAX_ENVELOPE_BYTES {
        return Err(PrimitiveError::ResourceLimit);
    }
    let key = key::parse(&encoded_key)?;
    let mut document = open_document(&key, &message, namespace)?;
    Ok(BitwardenDataEnvelopeOpenResult {
        cbor: std::mem::take(&mut *document),
    }
    .encode_to_vec())
}

/// Opens an envelope sealed for the content `namespace` and removes the
/// padding of its document.
fn open_document(
    key: &SymmetricKey,
    message: &[u8],
    namespace: i64,
) -> Result<Zeroizing<Vec<u8>>, PrimitiveError> {
    if !key.opens_data_envelopes() {
        return Err(PrimitiveError::InvalidArgument);
    }
    let cose::Opened {
        header,
        mut plaintext,
    } = cose::open(key, message)?;
    match header.content_type.as_ref() {
        Some(RegisteredLabel::Text(value)) if value == CONTENT_TYPE_PADDED_CBOR => {}
        _ => return Err(PrimitiveError::InvalidArgument),
    }
    check_namespaces(&header.rest, namespace)?;

    // Writers pad to the minimum, and any padding length is
    // accepted.
    let length = unpadded_length(&plaintext)?;
    if length == 0 {
        return Err(PrimitiveError::InvalidArgument);
    }
    plaintext.truncate(length);
    Ok(plaintext)
}

/// Seals a document under a fresh content-encryption key; returns an encoded
/// [`BitwardenDataEnvelopeSealResult`].
pub(crate) fn seal(
    mut request: BitwardenDataEnvelopeSealRequest,
) -> Result<Vec<u8>, PrimitiveError> {
    let namespace = content_namespace(request.namespace)?;
    let document = Zeroizing::new(std::mem::take(&mut request.cbor));
    if document.is_empty() {
        return Err(PrimitiveError::InvalidArgument);
    }
    if document.len() > MAX_DOCUMENT_BYTES {
        return Err(PrimitiveError::ResourceLimit);
    }
    let padded = padded_secret(&document, MIN_PADDED_BYTES)?;

    // The key seals this one envelope, so its random nonce never repeats.
    let mut key_id = [0_u8; KEY_ID_BYTES];
    let mut material = Zeroizing::new([0_u8; COSE_KEY_MATERIAL_BYTES]);
    rand::fill(&mut key_id)
        .and_then(|()| rand::fill(material.as_mut_slice()))
        .map_err(|_| PrimitiveError::CryptoFailure)?;

    let cose_encrypt0 = cose::seal(
        ContentAlgorithm::Aes256Gcm,
        &key_id,
        material.as_ref(),
        protected_header(namespace),
        &padded,
    )?;
    // Once the envelope is sealed its key may only decrypt.
    let mut content_encryption_key = key::encode_decrypt_only_aes_256_gcm_key(&key_id, &material)?;
    Ok(BitwardenDataEnvelopeSealResult {
        cose_encrypt0,
        content_encryption_key: std::mem::take(&mut *content_encryption_key),
    }
    .encode_to_vec())
}

/// The content type and both namespaces of an envelope for the content
/// `namespace`. The algorithm and the key ID are set when it is sealed.
fn protected_header(namespace: i64) -> Header {
    let mut protected = HeaderBuilder::new()
        .content_type(CONTENT_TYPE_PADDED_CBOR.to_owned())
        .build();
    protected.rest.push((
        Label::Int(OBJECT_KIND_LABEL),
        Value::Integer(Integer::from(OBJECT_NAMESPACE_DATA_ENVELOPE)),
    ));
    protected.rest.push((
        Label::Int(CONTENT_KIND_LABEL),
        Value::Integer(Integer::from(namespace)),
    ));
    protected
}

fn content_namespace(namespace: i32) -> Result<i64, PrimitiveError> {
    match BitwardenDataEnvelopeNamespace::try_from(namespace) {
        Ok(BitwardenDataEnvelopeNamespace::VaultItem) => Ok(CONTENT_NAMESPACE_VAULT_ITEM),
        _ => Err(PrimitiveError::InvalidArgument),
    }
}

/// A namespace that is present must match. A missing one is accepted.
/// Other protected values are authenticated and otherwise ignored.
fn check_namespaces(headers: &[(Label, Value)], expected: i64) -> Result<(), PrimitiveError> {
    let object_namespace = cose::protected_integer(headers, OBJECT_KIND_LABEL)?;
    let content_namespace = cose::protected_integer(headers, CONTENT_KIND_LABEL)?;
    if object_namespace.is_some_and(|value| value != i128::from(OBJECT_NAMESPACE_DATA_ENVELOPE))
        || content_namespace.is_some_and(|value| value != i128::from(expected))
    {
        return Err(PrimitiveError::InvalidArgument);
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use coset::{CborSerializable, CoseEncrypt0};
    use prost::Message;

    use super::{
        super::{
            fuzzing::encoded_key,
            key::tests::legacy_key,
            test_support::{base64, fixture},
        },
        *,
    };
    /// The budget for the data of a cipher, in characters: a Bitwarden server
    /// refuses longer data.
    const SERVER_MAX_CIPHER_DATA_CHARS: usize = 500_000;

    use crate::protocol::{
        BitwardenKeyAlgorithm, reset_zeroized_secret_output_drops,
        reset_zeroized_secret_request_drops, zeroized_secret_output_drops,
        zeroized_secret_request_drops,
    };

    fn open_result(
        content_encryption_key: Vec<u8>,
        cose_encrypt0: Vec<u8>,
    ) -> Result<Vec<u8>, PrimitiveError> {
        let result = open(BitwardenDataEnvelopeOpenRequest {
            content_encryption_key,
            cose_encrypt0,
            expected_namespace: BitwardenDataEnvelopeNamespace::VaultItem as i32,
        })?;
        let mut result = BitwardenDataEnvelopeOpenResult::decode(result.as_slice()).unwrap();
        Ok(std::mem::take(&mut result.cbor))
    }

    fn seal_result(cbor: &[u8]) -> Result<(Vec<u8>, Vec<u8>), PrimitiveError> {
        let result = seal(BitwardenDataEnvelopeSealRequest {
            cbor: cbor.to_vec(),
            namespace: BitwardenDataEnvelopeNamespace::VaultItem as i32,
        })?;
        let mut result = BitwardenDataEnvelopeSealResult::decode(result.as_slice()).unwrap();
        Ok((
            std::mem::take(&mut result.cose_encrypt0),
            std::mem::take(&mut result.content_encryption_key),
        ))
    }

    /// Seals `padded` as it is, with the vault item headers `mutate` leaves.
    fn seal_raw(key: &[u8], padded: &[u8], mutate: impl FnOnce(&mut Header)) -> Vec<u8> {
        let key = key::parse(key).unwrap();
        let mut protected = protected_header(CONTENT_NAMESPACE_VAULT_ITEM);
        mutate(&mut protected);
        cose::seal(
            key.algorithm(),
            key.key_id(),
            key.material(),
            protected,
            padded,
        )
        .unwrap()
    }

    #[test]
    fn opens_the_captured_vault_item_envelope() {
        // A secure note sealed by the official client under an AES-256-GCM
        // key that may only decrypt.
        let cek = base64(fixture("secure_note_cek"));
        let envelope = base64(fixture("secure_note_envelope"));
        let key = key::parse(&cek).unwrap();
        assert_eq!(key.algorithm(), ContentAlgorithm::Aes256Gcm);
        assert!(key.can_decrypt() && !key.can_encrypt());

        let cbor = open_result(cek.clone(), envelope.clone()).unwrap();
        // {"version": "1", "content": {..}}
        assert_eq!(cbor[0], 0xa2);
        let text = String::from_utf8_lossy(&cbor);
        assert!(text.contains("version") && text.contains("secureNote"));
        assert!(text.contains("Fixture note body"));
        // The namespace of another use does not open it.
        assert_eq!(
            open_document(&key, &envelope, CONTENT_NAMESPACE_VAULT_ITEM + 1).err(),
            Some(PrimitiveError::InvalidArgument)
        );

        // The key and the headers this writes have the layout of the captured
        // ones.
        let (written_envelope, written) = seal_result(&[0xa0; 20]).unwrap();
        assert_eq!(written.len(), cek.len());
        assert_eq!(written[..5], cek[..5]);
        assert_eq!(written[21..29], cek[21..29]);
        assert_eq!(written[61..], cek[61..]);
        let written = CoseEncrypt0::from_slice(&written_envelope)
            .unwrap()
            .protected
            .header;
        let captured = CoseEncrypt0::from_slice(&envelope)
            .unwrap()
            .protected
            .header;
        assert_eq!(written.alg, captured.alg);
        assert_eq!(written.content_type, captured.content_type);
        assert_eq!(written.rest[0], captured.rest[0]);
        assert_eq!(written.rest[1].0, captured.rest[1].0);
    }

    #[test]
    fn the_largest_document_fits_in_the_data_of_a_cipher() {
        let (envelope, _) = seal_result(&vec![0xa0; MAX_DOCUMENT_BYTES]).unwrap();
        // The base64 of the envelope, with room for the wrapped key and JSON.
        assert!(envelope.len() <= MAX_ENVELOPE_BYTES);
        assert!(envelope.len().div_ceil(3) * 4 + 1024 <= SERVER_MAX_CIPHER_DATA_CHARS);
        assert_eq!(
            seal_result(&vec![0xa0; MAX_DOCUMENT_BYTES + 1]),
            Err(PrimitiveError::ResourceLimit)
        );
    }

    #[test]
    fn seals_what_it_opens() {
        for length in [1, 20, 63, 64, 65, 1000] {
            let document = vec![0xa0; length];
            let (envelope, key) = seal_result(&document).unwrap();
            assert_eq!(open_result(key, envelope).unwrap(), document, "{length}");
        }
    }

    #[test]
    fn writes_a_decrypt_only_aes_256_gcm_key_and_its_envelope() {
        let (envelope, key) = seal_result(&[0xa0; 20]).unwrap();
        // The key is a 61-byte AES-256-GCM COSE key that may only decrypt.
        assert_eq!(key.len(), 65);
        assert_eq!(&key[..5], [0xa5, 0x01, 0x04, 0x02, 0x50]);
        assert_eq!(
            &key[21..29],
            [0x03, 0x03, 0x04, 0x81, 0x04, 0x20, 0x58, 0x20]
        );

        let envelope = CoseEncrypt0::from_slice(&envelope).unwrap();
        let protected = envelope.protected.header;
        assert_eq!(
            protected.alg,
            Some(coset::Algorithm::Assigned(coset::iana::Algorithm::A256GCM))
        );
        assert_eq!(
            protected.content_type,
            Some(RegisteredLabel::Text(
                "application/x.bitwarden.cbor-padded".to_owned()
            ))
        );
        assert_eq!(protected.key_id, key[5..21]);
        assert_eq!(
            protected.rest,
            [
                (Label::Int(-80_002), Value::Integer(Integer::from(2))),
                (Label::Int(-80_001), Value::Integer(Integer::from(1))),
            ]
        );
        assert_eq!(envelope.unprotected.iv.len(), 12);
        // 20 bytes padded to 64, and the 16-byte tag.
        assert_eq!(envelope.ciphertext.unwrap().len(), 80);
    }

    #[test]
    fn pads_short_documents_to_sixty_four_bytes_and_longer_ones_by_one() {
        for (length, padded) in [(1, 64), (63, 64), (64, 65), (200, 201)] {
            let (envelope, _) = seal_result(&vec![0xa0; length]).unwrap();
            let envelope = CoseEncrypt0::from_slice(&envelope).unwrap();
            assert_eq!(envelope.ciphertext.unwrap().len(), padded + 16, "{length}");
        }
    }

    #[test]
    fn every_seal_uses_a_fresh_key() {
        let (first_envelope, first_key) = seal_result(&[0xa0]).unwrap();
        let (second_envelope, second_key) = seal_result(&[0xa0]).unwrap();
        assert_ne!(first_key, second_key);
        assert_eq!(
            open_result(second_key, first_envelope),
            Err(PrimitiveError::AuthenticationFailed)
        );
        assert!(open_result(first_key, second_envelope).is_err());
    }

    #[test]
    fn opens_envelopes_under_every_content_encryption_algorithm() {
        let mut padded = vec![0xa0; 20];
        padded.resize(64, 44);
        for algorithm in [
            BitwardenKeyAlgorithm::Aes256Gcm,
            BitwardenKeyAlgorithm::Xchacha20Poly1305,
            BitwardenKeyAlgorithm::Xaes256Gcm,
        ] {
            let key = encoded_key(algorithm);
            let envelope = seal_raw(&key, &padded, |_| {});
            assert_eq!(open_result(key, envelope).unwrap(), [0xa0; 20]);
        }
    }

    #[test]
    fn a_sixty_four_byte_key_does_not_open_an_envelope() {
        let (envelope, _) = seal_result(&[0xa0]).unwrap();
        assert_eq!(
            open_result(legacy_key(), envelope),
            Err(PrimitiveError::InvalidArgument)
        );
    }

    #[test]
    fn checks_the_namespaces_that_are_present() {
        let key = encoded_key(BitwardenKeyAlgorithm::Aes256Gcm);
        let mut padded = vec![0xa0; 20];
        padded.resize(64, 44);
        let open_with = |mutate: &dyn Fn(&mut Header)| {
            open_result(key.clone(), seal_raw(&key, &padded, mutate))
        };
        let set = |header: &mut Header, label: i64, value: Value| {
            let slot = header
                .rest
                .iter_mut()
                .find(|(existing, _)| *existing == Label::Int(label))
                .unwrap();
            slot.1 = value;
        };

        // Missing namespaces are accepted, and unknown labels ignored.
        assert!(open_with(&|header| header.rest.clear()).is_ok());
        assert!(
            open_with(&|header| {
                header
                    .rest
                    .push((Label::Int(-80_003), Value::Integer(Integer::from(9))));
            })
            .is_ok()
        );
        // Another kind of object, other content, and a value of the wrong type.
        for (label, value) in [
            (-80_002, Value::Integer(Integer::from(1))),
            (-80_001, Value::Integer(Integer::from(2))),
            (-80_001, Value::Text("1".to_owned())),
        ] {
            assert_eq!(
                open_with(&|header| set(header, label, value.clone())),
                Err(PrimitiveError::InvalidArgument)
            );
        }
        // Another content type.
        assert_eq!(
            open_with(&|header| {
                header.content_type = Some(RegisteredLabel::Assigned(
                    coset::iana::CoapContentFormat::Cbor,
                ));
            }),
            Err(PrimitiveError::InvalidArgument)
        );
    }

    #[test]
    fn accepts_any_uniform_padding_around_a_document() {
        let key = encoded_key(BitwardenKeyAlgorithm::Aes256Gcm);
        let open_padded =
            |padded: Vec<u8>| open_result(key.clone(), seal_raw(&key, &padded, |_| {}));

        // Shorter than the minimum, and longer than it with more than one
        // byte of padding, all accepted.
        for (document, padded) in [(20, 63), (70, 72), (20, 64)] {
            let mut bytes = vec![0xa0; document];
            bytes.resize(padded, u8::try_from(padded - document).unwrap());
            assert_eq!(open_padded(bytes).unwrap(), vec![0xa0; document]);
        }

        // Nothing but padding, and padding that is not uniform.
        let empty = vec![64_u8; 64];
        let mut mixed = vec![0xa0; 20];
        mixed.resize(64, 44);
        mixed[30] = 1;
        for padded in [empty, mixed] {
            assert_eq!(open_padded(padded), Err(PrimitiveError::InvalidArgument));
        }
    }

    #[test]
    fn rejects_a_namespace_it_does_not_know_and_an_empty_document() {
        assert_eq!(
            seal(BitwardenDataEnvelopeSealRequest {
                cbor: vec![0xa0],
                namespace: BitwardenDataEnvelopeNamespace::Unspecified as i32,
            }),
            Err(PrimitiveError::InvalidArgument)
        );
        assert_eq!(seal_result(&[]), Err(PrimitiveError::InvalidArgument));
        let (envelope, key) = seal_result(&[0xa0]).unwrap();
        assert_eq!(
            open(BitwardenDataEnvelopeOpenRequest {
                content_encryption_key: key,
                cose_encrypt0: envelope,
                expected_namespace: 7,
            }),
            Err(PrimitiveError::InvalidArgument)
        );
    }

    #[test]
    fn requests_and_secret_results_are_erased_on_drop() {
        reset_zeroized_secret_request_drops();
        reset_zeroized_secret_output_drops();
        let (envelope, key) = seal_result(&[0xa0]).unwrap();
        assert_eq!(zeroized_secret_request_drops(), 1);
        // The encoded result and the copy this test decoded.
        assert_eq!(zeroized_secret_output_drops(), 2);
        open_result(key, envelope).unwrap();
        assert_eq!(zeroized_secret_request_drops(), 2);
        assert_eq!(zeroized_secret_output_drops(), 4);
    }
}
