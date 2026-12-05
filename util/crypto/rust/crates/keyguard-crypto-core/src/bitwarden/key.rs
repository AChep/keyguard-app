//! Encoded Bitwarden symmetric keys.
//!
//! An encoded key tells its kind by its length. 64 bytes are an
//! AES-256-CBC-HMAC key, the encryption key followed by the MAC key. Anything
//! longer is a COSE_Key padded to at least 65 bytes, because an unpadded
//! COSE_Key may itself be 64 bytes long.
//!
//! A COSE_Key is read with the low-level CBOR decoder straight into wiped
//! buffers, and only in the one shape the official clients write: a `kty` of
//! Symmetric, a 16-byte `kid`, an algorithm, the allowed operations and a
//! 32-byte `k`.

use ciborium_io::Read as _;
use ciborium_ll::{Decoder, Header};
use keyguard_crypto_sensitive::{DigestAlgorithm, DigestContext};
use prost::Message;
use zeroize::Zeroizing;

use super::{aead::ContentAlgorithm, padded_secret, secret_with_capacity, unpadded_length};
use crate::{
    primitives::PrimitiveError,
    protocol::{BitwardenKeyAlgorithm, BitwardenKeyInspectRequest, BitwardenKeyInspectResult},
};

/// Length of a key ID.
pub(super) const KEY_ID_BYTES: usize = 16;
/// Length of an AES-256-CBC-HMAC key: a 32-byte encryption and a 32-byte MAC key.
pub(super) const LEGACY_KEY_BYTES: usize = 64;
/// Length of the key material of a COSE key.
pub(super) const COSE_KEY_MATERIAL_BYTES: usize = 32;
/// Upper bound of an encoded key. The largest key the official clients write
/// is 69 bytes.
pub(super) const MAX_ENCODED_KEY_BYTES: usize = 1024;
/// A padded COSE_Key is longer than an AES-256-CBC-HMAC key.
const MIN_ENCODED_COSE_KEY_BYTES: usize = LEGACY_KEY_BYTES + 1;

const OPERATION_ENCRYPT: u8 = 1 << 0;
const OPERATION_DECRYPT: u8 = 1 << 1;
const OPERATION_WRAP_KEY: u8 = 1 << 2;
const OPERATION_UNWRAP_KEY: u8 = 1 << 3;

const PARAMETER_KTY: u8 = 1 << 0;
const PARAMETER_KID: u8 = 1 << 1;
const PARAMETER_ALG: u8 = 1 << 2;
const PARAMETER_OPS: u8 = 1 << 3;
const PARAMETER_K: u8 = 1 << 4;
const REQUIRED_PARAMETERS: u8 = PARAMETER_KTY | PARAMETER_KID | PARAMETER_ALG | PARAMETER_K;

/// The COSE key type of a symmetric key.
const KEY_TYPE_SYMMETRIC: u64 = 4;
/// CBOR of the map `{1: 4, -1: h'..64 bytes..'}` up to the key material: the
/// required parameters of a symmetric COSE key in their canonical order.
const LEGACY_THUMBPRINT_PREFIX: [u8; 6] = [0xa2, 0x01, 0x04, 0x20, 0x58, 0x40];

/// A validated symmetric key.
pub(super) struct SymmetricKey {
    algorithm: ContentAlgorithm,
    key_id: [u8; KEY_ID_BYTES],
    material: Zeroizing<Vec<u8>>,
    operations: u8,
}

impl SymmetricKey {
    /// The content cipher this key belongs to.
    pub(super) const fn algorithm(&self) -> ContentAlgorithm {
        self.algorithm
    }

    /// The ID a message names this key by.
    pub(super) const fn key_id(&self) -> &[u8; KEY_ID_BYTES] {
        &self.key_id
    }

    /// The key bytes: 64 for AES-256-CBC-HMAC and 32 for a COSE key.
    pub(super) fn material(&self) -> &[u8] {
        &self.material
    }

    /// Whether the key may open a message.
    pub(super) const fn can_decrypt(&self) -> bool {
        self.operations & OPERATION_DECRYPT != 0
    }

    /// Whether the key may seal a message.
    pub(super) const fn can_encrypt(&self) -> bool {
        self.operations & OPERATION_ENCRYPT != 0
    }

    /// Whether the key seals a type 7 EncString. Only an XAES-256-GCM key
    /// does: under the other algorithms a type 7 value is only opened.
    pub(super) const fn can_seal_enc_string(&self) -> bool {
        matches!(self.algorithm, ContentAlgorithm::XAes256Gcm) && self.can_encrypt()
    }

    /// Whether the algorithm of the key opens a type 7 EncString. An
    /// AES-256-GCM key only seals DataEnvelopes: the nonce of that cipher is
    /// too short for a long-lived key. Opening checks the operations.
    pub(super) const fn opens_enc_strings(&self) -> bool {
        !matches!(self.algorithm, ContentAlgorithm::Aes256Gcm)
    }

    /// Whether the algorithm of the key opens a DataEnvelope. A
    /// content-encryption key is a COSE key, never a 64-byte one. Opening
    /// checks the operations.
    pub(super) const fn opens_data_envelopes(&self) -> bool {
        !matches!(self.algorithm, ContentAlgorithm::Aes256CbcHmacSha256)
    }
}

/// Parses an encoded key.
pub(super) fn parse(encoded: &[u8]) -> Result<SymmetricKey, PrimitiveError> {
    match encoded.len() {
        LEGACY_KEY_BYTES => legacy_key(encoded),
        MIN_ENCODED_COSE_KEY_BYTES..=MAX_ENCODED_KEY_BYTES => {
            let length = unpadded_length(encoded)?;
            parse_cose_key(&encoded[..length])
        }
        _ => Err(PrimitiveError::InvalidArgument),
    }
}

/// Pads an unpadded COSE_Key into its encoded form.
pub(super) fn encode_cose_key(cose_key: &[u8]) -> Result<Zeroizing<Vec<u8>>, PrimitiveError> {
    padded_secret(cose_key, MIN_ENCODED_COSE_KEY_BYTES)
}

/// Builds the encoded form of a fresh AES-256-GCM key that may only decrypt,
/// as the content-encryption key of a sealed DataEnvelope is stored.
pub(super) fn encode_decrypt_only_aes_256_gcm_key(
    key_id: &[u8; KEY_ID_BYTES],
    material: &[u8; COSE_KEY_MATERIAL_BYTES],
) -> Result<Zeroizing<Vec<u8>>, PrimitiveError> {
    // {1: 4, 2: h'kid', 3: 3, 4: [4], -1: h'k'}
    let mut cose_key = Zeroizing::new(Vec::new());
    cose_key
        .try_reserve_exact(MIN_ENCODED_COSE_KEY_BYTES)
        .map_err(|_| PrimitiveError::ResourceLimit)?;
    cose_key.extend_from_slice(&[0xa5, 0x01, 0x04, 0x02, 0x50]);
    cose_key.extend_from_slice(key_id);
    cose_key.extend_from_slice(&[0x03, 0x03, 0x04, 0x81, 0x04, 0x20, 0x58, 0x20]);
    cose_key.extend_from_slice(material);
    encode_cose_key(&cose_key)
}

/// Validates an encoded key; returns an encoded [`BitwardenKeyInspectResult`].
pub(crate) fn inspect(mut request: BitwardenKeyInspectRequest) -> Result<Vec<u8>, PrimitiveError> {
    let encoded = Zeroizing::new(std::mem::take(&mut request.key));
    let key = parse(&encoded)?;
    let algorithm = match key.algorithm() {
        ContentAlgorithm::Aes256CbcHmacSha256 => BitwardenKeyAlgorithm::Aes256CbcHmacSha256,
        ContentAlgorithm::XAes256Gcm => BitwardenKeyAlgorithm::Xaes256Gcm,
        ContentAlgorithm::XChaCha20Poly1305 => BitwardenKeyAlgorithm::Xchacha20Poly1305,
        ContentAlgorithm::Aes256Gcm => BitwardenKeyAlgorithm::Aes256Gcm,
    };
    Ok(BitwardenKeyInspectResult {
        algorithm: algorithm as i32,
        can_seal_enc_string: key.can_seal_enc_string(),
    }
    .encode_to_vec())
}

fn legacy_key(encoded: &[u8]) -> Result<SymmetricKey, PrimitiveError> {
    Ok(SymmetricKey {
        algorithm: ContentAlgorithm::Aes256CbcHmacSha256,
        key_id: legacy_key_id(encoded)?,
        material: secret_with_capacity(encoded, 0)?,
        operations: OPERATION_ENCRYPT
            | OPERATION_DECRYPT
            | OPERATION_WRAP_KEY
            | OPERATION_UNWRAP_KEY,
    })
}

/// An AES-256-CBC-HMAC key has no field for a key ID, so its ID is derived:
/// the RFC 9679 thumbprint of the key as a symmetric COSE key, truncated.
fn legacy_key_id(key: &[u8]) -> Result<[u8; KEY_ID_BYTES], PrimitiveError> {
    let mut digest =
        DigestContext::new(DigestAlgorithm::Sha256).map_err(|_| PrimitiveError::CryptoFailure)?;
    digest
        .update(&LEGACY_THUMBPRINT_PREFIX)
        .and_then(|()| digest.update(key))
        .map_err(|_| PrimitiveError::CryptoFailure)?;
    let mut thumbprint = Zeroizing::new([0_u8; 32]);
    digest
        .finalize_into(thumbprint.as_mut())
        .map_err(|_| PrimitiveError::CryptoFailure)?;
    let mut key_id = [0_u8; KEY_ID_BYTES];
    key_id.copy_from_slice(&thumbprint[..KEY_ID_BYTES]);
    Ok(key_id)
}

fn parse_cose_key(input: &[u8]) -> Result<SymmetricKey, PrimitiveError> {
    let mut decoder = Decoder::from(input);
    let parameter_count = match pull(&mut decoder)? {
        Header::Map(Some(count)) if count <= 5 => count,
        _ => return Err(PrimitiveError::InvalidArgument),
    };

    let mut seen = 0_u8;
    let mut algorithm = None;
    let mut key_id = None;
    let mut material = None;
    let mut operations = 0_u8;
    for _ in 0..parameter_count {
        let parameter = match pull(&mut decoder)? {
            Header::Positive(1) => PARAMETER_KTY,
            Header::Positive(2) => PARAMETER_KID,
            Header::Positive(3) => PARAMETER_ALG,
            Header::Positive(4) => PARAMETER_OPS,
            Header::Negative(0) => PARAMETER_K,
            _ => return Err(PrimitiveError::InvalidArgument),
        };
        if seen & parameter != 0 {
            return Err(PrimitiveError::InvalidArgument);
        }
        seen |= parameter;

        match parameter {
            PARAMETER_KTY => match pull(&mut decoder)? {
                Header::Positive(KEY_TYPE_SYMMETRIC) => {}
                _ => return Err(PrimitiveError::InvalidArgument),
            },
            PARAMETER_KID => {
                let mut value = [0_u8; KEY_ID_BYTES];
                read_bytes(&mut decoder, &mut value)?;
                key_id = Some(value);
            }
            PARAMETER_ALG => algorithm = Some(parse_algorithm(&mut decoder)?),
            PARAMETER_OPS => operations = parse_operations(&mut decoder)?,
            _ => {
                let mut value = Zeroizing::new(vec![0_u8; COSE_KEY_MATERIAL_BYTES]);
                read_bytes(&mut decoder, value.as_mut_slice())?;
                material = Some(value);
            }
        }
    }

    if seen & REQUIRED_PARAMETERS != REQUIRED_PARAMETERS || decoder.offset() != input.len() {
        return Err(PrimitiveError::InvalidArgument);
    }
    Ok(SymmetricKey {
        algorithm: algorithm.ok_or(PrimitiveError::InvalidArgument)?,
        key_id: key_id.ok_or(PrimitiveError::InvalidArgument)?,
        material: material.ok_or(PrimitiveError::InvalidArgument)?,
        operations,
    })
}

/// Reads the head of the next CBOR item of a COSE_Key.
pub(super) fn pull(decoder: &mut Decoder<&[u8]>) -> Result<Header, PrimitiveError> {
    decoder.pull().map_err(|_| PrimitiveError::InvalidArgument)
}

/// The value of an integer head.
pub(super) fn integer(header: Header) -> Result<i64, PrimitiveError> {
    match header {
        Header::Positive(value) => i64::try_from(value).ok(),
        // CBOR stores a negative integer `n` as `-1 - n`.
        Header::Negative(value) => i64::try_from(value)
            .ok()
            .and_then(|value| (-1_i64).checked_sub(value)),
        _ => None,
    }
    .ok_or(PrimitiveError::InvalidArgument)
}

fn parse_algorithm(decoder: &mut Decoder<&[u8]>) -> Result<ContentAlgorithm, PrimitiveError> {
    ContentAlgorithm::from_cose_identifier(integer(pull(decoder)?)?)
        // A COSE key never names the AEAD profile of a 64-byte key.
        .filter(|algorithm| *algorithm != ContentAlgorithm::Aes256CbcHmacSha256)
        .ok_or(PrimitiveError::InvalidArgument)
}

fn parse_operations(decoder: &mut Decoder<&[u8]>) -> Result<u8, PrimitiveError> {
    let count = match pull(decoder)? {
        Header::Array(Some(count)) if count <= 4 => count,
        _ => return Err(PrimitiveError::InvalidArgument),
    };
    let mut operations = 0_u8;
    for _ in 0..count {
        let operation = match pull(decoder)? {
            Header::Positive(3) => OPERATION_ENCRYPT,
            Header::Positive(4) => OPERATION_DECRYPT,
            Header::Positive(5) => OPERATION_WRAP_KEY,
            Header::Positive(6) => OPERATION_UNWRAP_KEY,
            _ => return Err(PrimitiveError::InvalidArgument),
        };
        if operations & operation != 0 {
            return Err(PrimitiveError::InvalidArgument);
        }
        operations |= operation;
    }
    Ok(operations)
}

fn read_bytes(decoder: &mut Decoder<&[u8]>, output: &mut [u8]) -> Result<(), PrimitiveError> {
    match pull(decoder)? {
        Header::Bytes(Some(length)) if length == output.len() => decoder
            .read_exact(output)
            .map_err(|_| PrimitiveError::InvalidArgument),
        _ => Err(PrimitiveError::InvalidArgument),
    }
}

#[cfg(test)]
pub(super) mod tests {
    use coset::{CborSerializable, CoseKeyBuilder, iana::KeyOperation};
    use prost::Message;

    use super::{
        ContentAlgorithm, KEY_ID_BYTES, encode_cose_key, encode_decrypt_only_aes_256_gcm_key,
        inspect, parse,
    };
    use crate::{
        primitives::PrimitiveError,
        protocol::{BitwardenKeyAlgorithm, BitwardenKeyInspectRequest, BitwardenKeyInspectResult},
    };

    /// Builds an encoded COSE key of `algorithm` with the key ID
    /// `key_id..key_id + 16` and the key material `material..material + 32`.
    fn cose_key(
        algorithm: ContentAlgorithm,
        key_id: u8,
        material: u8,
        operations: &[KeyOperation],
    ) -> Vec<u8> {
        let mut builder = CoseKeyBuilder::new_symmetric_key(
            (0_u8..32).map(|i| material.wrapping_add(i)).collect(),
        )
        .key_id((0_u8..16).map(|i| key_id.wrapping_add(i)).collect());
        for operation in operations {
            builder = builder.add_key_op(*operation);
        }
        let mut cose_key = builder.build();
        cose_key.alg = Some(algorithm.to_cose());
        encode_cose_key(&cose_key.to_vec().unwrap())
            .unwrap()
            .to_vec()
    }

    /// An XAES-256-GCM key with the key ID 0xa0..0xaf, the key bytes
    /// 0x60..0x7f, and the encrypt and decrypt operations.
    pub(in super::super) fn xaes_key() -> Vec<u8> {
        cose_key(
            ContentAlgorithm::XAes256Gcm,
            0xa0,
            0x60,
            &[KeyOperation::Encrypt, KeyOperation::Decrypt],
        )
    }

    /// An XChaCha20-Poly1305 key with the key ID 0xc0..0xcf, the key bytes
    /// 0x90..0xaf, and the encrypt, decrypt, wrap and unwrap operations.
    pub(in super::super) fn xchacha_key() -> Vec<u8> {
        cose_key(
            ContentAlgorithm::XChaCha20Poly1305,
            0xc0,
            0x90,
            &[
                KeyOperation::Encrypt,
                KeyOperation::Decrypt,
                KeyOperation::WrapKey,
                KeyOperation::UnwrapKey,
            ],
        )
    }

    /// An AES-256-GCM key whose unpadded COSE_Key is exactly 64 bytes long.
    fn aes_gcm_key() -> Vec<u8> {
        cose_key(
            ContentAlgorithm::Aes256Gcm,
            0x2b,
            0x5c,
            &[
                KeyOperation::Encrypt,
                KeyOperation::Decrypt,
                KeyOperation::WrapKey,
                KeyOperation::UnwrapKey,
            ],
        )
    }

    /// A 64-byte key whose byte `i` is `i * 5 + 3`: the encryption key
    /// comes first, the MAC key follows.
    pub(in super::super) fn legacy_key() -> Vec<u8> {
        (0_u8..64)
            .map(|i| i.wrapping_mul(5).wrapping_add(3))
            .collect()
    }

    #[test]
    fn parses_keys_of_every_algorithm() {
        let xaes = parse(&xaes_key()).unwrap();
        assert_eq!(xaes.algorithm(), ContentAlgorithm::XAes256Gcm);
        assert_eq!(
            xaes.key_id(),
            &core::array::from_fn::<u8, 16, _>(|i| 0xa0 + i as u8)
        );
        assert_eq!(xaes.material(), (0x60_u8..0x80).collect::<Vec<_>>());
        assert!(xaes.can_decrypt() && xaes.can_seal_enc_string());

        let xchacha = parse(&xchacha_key()).unwrap();
        assert_eq!(xchacha.algorithm(), ContentAlgorithm::XChaCha20Poly1305);
        assert!(xchacha.can_decrypt() && xchacha.can_encrypt());
        assert!(!xchacha.can_seal_enc_string());

        let aes_gcm = parse(&aes_gcm_key()).unwrap();
        assert_eq!(aes_gcm.algorithm(), ContentAlgorithm::Aes256Gcm);
        assert_eq!(
            aes_gcm.key_id(),
            &core::array::from_fn::<u8, 16, _>(|i| 0x2b + i as u8)
        );
        assert_eq!(aes_gcm.material(), (0x5c_u8..0x7c).collect::<Vec<_>>());
    }

    #[test]
    fn derives_the_key_id_of_a_legacy_key_from_its_thumbprint() {
        let key = parse(&legacy_key()).unwrap();
        assert_eq!(key.algorithm(), ContentAlgorithm::Aes256CbcHmacSha256);
        // RFC 9679: the SHA-256 of the key as `{1: 4, -1: h'key'}`, truncated.
        let mut thumbprint = vec![0xa2, 0x01, 0x04, 0x20, 0x58, 0x40];
        thumbprint.extend_from_slice(&legacy_key());
        let digest = aws_lc_rs::digest::digest(&aws_lc_rs::digest::SHA256, &thumbprint);
        assert_eq!(key.key_id().as_slice(), &digest.as_ref()[..KEY_ID_BYTES]);
        assert!(key.can_decrypt());
        assert!(!key.can_seal_enc_string());
    }

    #[test]
    fn a_sixty_four_byte_cose_key_is_told_apart_by_its_padding() {
        let encoded = aes_gcm_key();
        assert_eq!(encoded.len(), 65);
        let cose_key = &encoded[..64];
        // Unpadded, the same bytes would be read as an AES-256-CBC-HMAC key.
        assert_eq!(
            parse(cose_key).unwrap().algorithm(),
            ContentAlgorithm::Aes256CbcHmacSha256
        );
        assert_eq!(encode_cose_key(cose_key).unwrap().as_slice(), encoded);
    }

    #[test]
    fn encodes_cose_keys_to_at_least_sixty_five_bytes() {
        for (length, expected) in [(61, 65), (64, 65), (68, 69)] {
            let encoded = encode_cose_key(&vec![0xa5; length]).unwrap();
            assert_eq!(encoded.len(), expected);
            assert_eq!(usize::from(encoded[expected - 1]), expected - length);
        }
    }

    #[test]
    fn builds_a_decrypt_only_content_encryption_key() {
        let encoded = encode_decrypt_only_aes_256_gcm_key(&[7; 16], &[9; 32]).unwrap();
        assert_eq!(encoded.len(), 65);
        assert_eq!(&encoded[61..], [4, 4, 4, 4]);
        let key = parse(&encoded).unwrap();
        assert_eq!(key.algorithm(), ContentAlgorithm::Aes256Gcm);
        assert_eq!(key.key_id(), &[7; 16]);
        assert_eq!(key.material(), [9; 32]);
        assert!(key.can_decrypt());
        assert!(!key.can_encrypt());
    }

    #[test]
    fn rejects_keys_of_another_shape() {
        let xaes = xaes_key();
        let cose_key = &xaes[..xaes.len() - 1];
        let reject = |cose_key: &[u8]| {
            let encoded = encode_cose_key(cose_key).unwrap();
            assert_eq!(
                parse(&encoded).err(),
                Some(PrimitiveError::InvalidArgument),
                "{cose_key:02x?}"
            );
        };

        // Lengths that are neither a legacy key nor a padded COSE key.
        for length in [0, 16, 32, 63] {
            assert!(parse(&vec![0_u8; length]).is_err());
        }
        assert!(parse(&vec![1_u8; 1025]).is_err());
        // Inconsistent padding.
        let mut padding = xaes.clone();
        padding.push(3);
        assert!(parse(&padding).is_err());

        // A key type other than Symmetric.
        let mut key_type = cose_key.to_vec();
        key_type[2] = 0x01;
        reject(&key_type);
        // A key ID of 15 bytes.
        let mut key_id = cose_key.to_vec();
        key_id[4] = 0x4f;
        key_id.remove(5);
        reject(&key_id);
        // An unknown algorithm.
        let mut algorithm = cose_key.to_vec();
        algorithm[26] ^= 1;
        reject(&algorithm);
        // An operation that is not encrypt, decrypt, wrap or unwrap.
        let mut operation = cose_key.to_vec();
        operation[29] = 0x01;
        reject(&operation);
        // The same operation twice.
        let mut repeated = cose_key.to_vec();
        repeated[30] = 0x03;
        reject(&repeated);
        // Key material of 31 bytes.
        let mut material = cose_key.to_vec();
        material[33] = 0x1f;
        material.pop();
        reject(&material);
        // Trailing bytes after the map.
        let mut trailing = cose_key.to_vec();
        trailing.push(0x00);
        reject(&trailing);
        // A sixth parameter.
        let mut extra = cose_key.to_vec();
        extra[0] = 0xa6;
        extra.extend_from_slice(&[0x05, 0x00]);
        reject(&extra);
        // A parameter that appears twice.
        let mut duplicate = cose_key.to_vec();
        duplicate[1] = 0x02;
        reject(&duplicate);
        // No key material at all.
        let mut missing = cose_key[..31].to_vec();
        missing[0] = 0xa4;
        reject(&missing);
    }

    #[test]
    fn a_key_without_operations_neither_opens_nor_seals() {
        let xaes = xaes_key();
        let mut cose_key = xaes[..xaes.len() - 1].to_vec();
        // Drop `4: [3, 4]` and shrink the map to four parameters.
        cose_key.drain(27..31);
        cose_key[0] = 0xa4;
        let key = parse(&encode_cose_key(&cose_key).unwrap()).unwrap();
        assert!(!key.can_decrypt() && !key.can_encrypt() && !key.can_seal_enc_string());
    }

    #[test]
    fn inspects_every_key_algorithm() {
        let inspect = |key: Vec<u8>| {
            let result = inspect(BitwardenKeyInspectRequest { key }).unwrap();
            let result = BitwardenKeyInspectResult::decode(result.as_slice()).unwrap();
            (result.algorithm(), result.can_seal_enc_string)
        };
        assert_eq!(
            inspect(legacy_key()),
            (BitwardenKeyAlgorithm::Aes256CbcHmacSha256, false)
        );
        assert_eq!(
            inspect(xaes_key()),
            (BitwardenKeyAlgorithm::Xaes256Gcm, true)
        );
        assert_eq!(
            inspect(xchacha_key()),
            (BitwardenKeyAlgorithm::Xchacha20Poly1305, false)
        );
        assert_eq!(
            inspect(aes_gcm_key()),
            (BitwardenKeyAlgorithm::Aes256Gcm, false)
        );
    }
}
