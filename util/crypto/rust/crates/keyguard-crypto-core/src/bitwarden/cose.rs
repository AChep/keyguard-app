//! COSE_Encrypt0 framing shared by EncStrings and DataEnvelopes.
//!
//! A message carries the algorithm, the content type and the ID of its key
//! in the protected header, and nothing but the nonce in the unprotected
//! one. The associated data is the `Enc_structure` of RFC 9052 over the
//! protected header exactly as it was received, with no external data.

use aws_lc_rs::rand;
use coset::{
    CborSerializable, CoseEncrypt0, CoseEncrypt0Builder, Header, HeaderBuilder, Label,
    ProtectedHeader, cbor::Value,
};
use zeroize::Zeroizing;

use super::{
    aead::{self, ContentAlgorithm},
    key::{KEY_ID_BYTES, SymmetricKey},
    secret_with_capacity,
};
use crate::primitives::PrimitiveError;

/// The longest nonce of a content cipher.
const MAX_NONCE_BYTES: usize = 24;
/// Protected header label: which kind of sealed object a message is.
pub(super) const OBJECT_KIND_LABEL: i64 = -80_002;
/// Protected header label: what a sealed object of that kind holds.
pub(super) const CONTENT_KIND_LABEL: i64 = -80_001;

/// An opened message: its authenticated protected header and its plaintext.
pub(super) struct Opened {
    pub(super) header: Header,
    pub(super) plaintext: Zeroizing<Vec<u8>>,
}

/// Parses a COSE_Encrypt0, checks that `key` is the key it names and opens it.
pub(super) fn open(key: &SymmetricKey, message: &[u8]) -> Result<Opened, PrimitiveError> {
    if !key.can_decrypt() {
        return Err(PrimitiveError::NoUsableKey);
    }
    let mut envelope =
        CoseEncrypt0::from_slice(message).map_err(|_| PrimitiveError::InvalidArgument)?;
    check_headers(&envelope, key)?;

    // The ciphertext is opened where it was parsed, so the plaintext never
    // has a second copy.
    let associated_data = coset::enc_structure_data(
        coset::EncryptionContext::CoseEncrypt0,
        envelope.protected.clone(),
        &[],
    );
    let mut plaintext = Zeroizing::new(
        envelope
            .ciphertext
            .take()
            .ok_or(PrimitiveError::InvalidArgument)?,
    );
    aead::open_in_place(
        key.algorithm(),
        key.material(),
        &envelope.unprotected.iv,
        &associated_data,
        &mut plaintext,
    )?;
    Ok(Opened {
        header: envelope.protected.header,
        plaintext,
    })
}

/// Seals `plaintext` under a fresh nonce. `protected` holds the content type
/// and whatever else the message authenticates; the algorithm and the key ID
/// are set here.
pub(super) fn seal(
    algorithm: ContentAlgorithm,
    key_id: &[u8; KEY_ID_BYTES],
    key_material: &[u8],
    mut protected: Header,
    plaintext: &[u8],
) -> Result<Vec<u8>, PrimitiveError> {
    protected.alg = Some(algorithm.to_cose());
    protected.key_id = key_id.to_vec();

    let mut nonce = [0_u8; MAX_NONCE_BYTES];
    let nonce = &mut nonce[..algorithm.nonce_bytes()];
    rand::fill(nonce).map_err(|_| PrimitiveError::CryptoFailure)?;

    let envelope = CoseEncrypt0Builder::new()
        .protected(protected)
        .unprotected(HeaderBuilder::new().iv(nonce.to_vec()).build())
        .try_create_ciphertext(plaintext, &[], |plaintext, associated_data| {
            let mut payload = secret_with_capacity(plaintext, algorithm.tag_bytes())?;
            aead::seal_in_place(
                algorithm,
                key_material,
                nonce,
                associated_data,
                &mut payload,
            )?;
            Ok::<_, PrimitiveError>(std::mem::take(&mut *payload))
        })?
        .build();
    envelope.to_vec().map_err(|_| PrimitiveError::CryptoFailure)
}

/// A protected header must have arrived as bytes, which are what the tag or
/// the signature of its message covers, and must not name critical headers.
pub(super) fn check_protected(protected: &ProtectedHeader) -> Result<(), PrimitiveError> {
    if protected
        .original_data
        .as_deref()
        .is_none_or(<[u8]>::is_empty)
        || !protected.header.crit.is_empty()
    {
        return Err(PrimitiveError::InvalidArgument);
    }
    Ok(())
}

/// The integer a protected header holds under the private `label`, if any.
/// Its value must be an integer. A parsed header never repeats a label.
pub(super) fn protected_integer(
    headers: &[(Label, Value)],
    label: i64,
) -> Result<Option<i128>, PrimitiveError> {
    match headers
        .iter()
        .find(|(candidate, _)| *candidate == Label::Int(label))
    {
        None => Ok(None),
        Some((_, Value::Integer(value))) => Ok(Some(i128::from(*value))),
        Some(_) => Err(PrimitiveError::InvalidArgument),
    }
}

fn check_headers(envelope: &CoseEncrypt0, key: &SymmetricKey) -> Result<(), PrimitiveError> {
    check_protected(&envelope.protected)?;
    let protected = &envelope.protected.header;
    if !protected.iv.is_empty()
        || !protected.partial_iv.is_empty()
        || !protected.counter_signatures.is_empty()
    {
        return Err(PrimitiveError::InvalidArgument);
    }
    let algorithm = protected
        .alg
        .as_ref()
        .and_then(ContentAlgorithm::from_cose)
        .ok_or(PrimitiveError::InvalidArgument)?;
    // The key picks the cipher. A message that names another one was not
    // sealed for this key, whatever its key ID says.
    if algorithm != key.algorithm() || protected.key_id.len() != KEY_ID_BYTES {
        return Err(PrimitiveError::InvalidArgument);
    }
    if protected.key_id.as_slice() != key.key_id() {
        return Err(PrimitiveError::AuthenticationFailed);
    }

    let unprotected = &envelope.unprotected;
    if unprotected.alg.is_some()
        || !unprotected.crit.is_empty()
        || unprotected.content_type.is_some()
        || !unprotected.key_id.is_empty()
        || unprotected.iv.len() != algorithm.nonce_bytes()
        || !unprotected.partial_iv.is_empty()
        || !unprotected.counter_signatures.is_empty()
        || !unprotected.rest.is_empty()
    {
        return Err(PrimitiveError::InvalidArgument);
    }
    Ok(())
}
