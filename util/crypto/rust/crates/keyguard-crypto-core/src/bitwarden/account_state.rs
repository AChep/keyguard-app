//! The signed state of a v2 account.
//!
//! A v2 account holds a signing key, wrapped by its user key, and two objects
//! that key signed: its public encryption key and its security state, whose
//! version says which protections every client of the account must apply.
//! Each object is a COSE_Sign1 over a CBOR document, and its protected header
//! names the namespace it was signed for, so one cannot stand in for another.
//!
//! Verification trusts nothing but the user key:
//! the verifying key is derived from the signing key that the user key opens,
//! never taken from the server. The signing key does not leave this module.

use aws_lc_rs::signature::{
    KeyPair as _, ML_DSA_44, ML_DSA_44_SIGNING, PqdsaKeyPair, UnparsedPublicKey,
};
use ciborium_io::Read as _;
use ciborium_ll::{Decoder, Header};
use coset::{
    CborSerializable, CoseSign1, RegisteredLabel,
    cbor::Value,
    iana::{self, EnumI64 as _},
};
use keyguard_crypto_sensitive::ml_dsa::{ML_DSA_44_PUBLIC_KEY_BYTES, ML_DSA_44_SEED_BYTES};
use prost::Message;
use zeroize::Zeroizing;

use super::{
    aead::ContentAlgorithm,
    cose,
    enc_string::{self, WireContent},
    key::{self, integer, pull},
};
use crate::{
    ed25519,
    primitives::PrimitiveError,
    protocol::{BitwardenAccountStateVerifyRequest, BitwardenAccountStateVerifyResult},
};

/// Protected header label: what a signature was made for.
pub(super) const SIGNING_NAMESPACE: i64 = -80_000;
pub(super) const NAMESPACE_SIGNED_PUBLIC_KEY: i64 = 1;
pub(super) const NAMESPACE_SECURITY_STATE: i64 = 2;
/// The public-key encryption algorithm of an account: RSA-OAEP with SHA-1.
const PUBLIC_KEY_ALGORITHM_RSA_OAEP_SHA1: i128 = 0;
/// The format of a signed public key: SubjectPublicKeyInfo DER.
const PUBLIC_KEY_FORMAT_SPKI: i128 = 0;

const ED25519_SEED_BYTES: usize = 32;
/// The longest value of a signing key: the ML-DSA-44 public key it carries.
const MAX_SIGNING_KEY_VALUE_BYTES: usize = ML_DSA_44_PUBLIC_KEY_BYTES;
/// An ML-DSA-44 signing key is about 1400 bytes, its signature 2420.
const MAX_SIGNING_KEY_BYTES: usize = 4 * 1024;
const MAX_SIGNED_OBJECT_BYTES: usize = 64 * 1024;

/// Verifies the signed state; returns an encoded
/// [`BitwardenAccountStateVerifyResult`].
pub(crate) fn verify(
    mut request: BitwardenAccountStateVerifyRequest,
) -> Result<Vec<u8>, PrimitiveError> {
    let encoded_user_key = Zeroizing::new(std::mem::take(&mut request.user_key));
    let wrapped_signing_key = std::mem::take(&mut request.wrapped_signing_key);
    let signed_public_key = std::mem::take(&mut request.signed_public_key);
    let signed_security_state = std::mem::take(&mut request.signed_security_state);
    if signed_public_key.len() > MAX_SIGNED_OBJECT_BYTES
        || signed_security_state.len() > MAX_SIGNED_OBJECT_BYTES
    {
        return Err(PrimitiveError::ResourceLimit);
    }

    let user_key = key::parse(&encoded_user_key)?;
    // The user key of a v2 account is an XAES-256-GCM key and nothing else.
    if user_key.algorithm() != ContentAlgorithm::XAes256Gcm {
        return Err(PrimitiveError::InvalidArgument);
    }
    let (signing_key, content) = enc_string::open_message(&user_key, &wrapped_signing_key)?;
    if content != WireContent::CoseKey || signing_key.len() > MAX_SIGNING_KEY_BYTES {
        return Err(PrimitiveError::InvalidArgument);
    }
    let verifying_key = VerifyingKey::of_signing_key(&signing_key)?;

    let public_key = verifying_key.open_signed(&signed_public_key, NAMESPACE_SIGNED_PUBLIC_KEY)?;
    let security_state =
        verifying_key.open_signed(&signed_security_state, NAMESPACE_SECURITY_STATE)?;
    Ok(BitwardenAccountStateVerifyResult {
        public_key_spki: parse_signed_public_key(&public_key)?,
        security_version: parse_security_state(&security_state)?,
    }
    .encode_to_vec())
}

/// The public half of a signing key.
enum VerifyingKey {
    Ed25519([u8; 32]),
    MlDsa44(Vec<u8>),
}

impl VerifyingKey {
    /// Derives the verifying key from a signing key, a COSE_Key of the shape
    /// the official clients write:
    ///
    /// - Ed25519: `{1: 1 (OKP), 2: kid, 3: -8 (EdDSA), 4: [1], -4: seed, -1: 6}`
    /// - ML-DSA-44: `{1: 7 (AKP), 2: kid, 3: -48, 4: [1], -1: public key, -2: seed}`
    ///
    /// Either way the public key is computed from the seed.
    fn of_signing_key(signing_key: &[u8]) -> Result<Self, PrimitiveError> {
        let key = SigningKey::parse(signing_key)?;
        let key_type = key.integer(iana::KeyParameter::Kty.to_i64())?;
        let algorithm = key.integer(iana::KeyParameter::Alg.to_i64())?;
        if key_type == iana::KeyType::OKP.to_i64() && algorithm == iana::Algorithm::EdDSA.to_i64() {
            if key.integer(iana::OkpKeyParameter::Crv.to_i64())?
                != iana::EllipticCurve::Ed25519.to_i64()
            {
                return Err(PrimitiveError::InvalidArgument);
            }
            let seed: &[u8; ED25519_SEED_BYTES] = key
                .bytes(iana::OkpKeyParameter::D.to_i64())?
                .try_into()
                .map_err(|_| PrimitiveError::InvalidArgument)?;
            Ok(Self::Ed25519(ed25519::public_key(seed)))
        } else if key_type == iana::KeyType::AKP.to_i64()
            && algorithm == iana::Algorithm::ML_DSA_44.to_i64()
        {
            let seed = key.bytes(iana::AkpKeyParameter::Priv.to_i64())?;
            if seed.len() != ML_DSA_44_SEED_BYTES {
                return Err(PrimitiveError::InvalidArgument);
            }
            let key_pair = PqdsaKeyPair::from_seed(&ML_DSA_44_SIGNING, seed)
                .map_err(|_| PrimitiveError::InvalidArgument)?;
            Ok(Self::MlDsa44(key_pair.public_key().as_ref().to_vec()))
        } else {
            Err(PrimitiveError::InvalidArgument)
        }
    }

    fn algorithm(&self) -> coset::Algorithm {
        coset::Algorithm::Assigned(match self {
            Self::Ed25519(_) => iana::Algorithm::EdDSA,
            Self::MlDsa44(_) => iana::Algorithm::ML_DSA_44,
        })
    }

    /// Ed25519 verification is strict; ML-DSA is the pure variant with an
    /// empty context.
    fn verify(&self, signature: &[u8], data: &[u8]) -> Result<(), PrimitiveError> {
        let valid = match self {
            Self::Ed25519(public_key) => ed25519::verify_strict(public_key, data, signature),
            Self::MlDsa44(public_key) => UnparsedPublicKey::new(&ML_DSA_44, public_key)
                .verify(data, signature)
                .is_ok(),
        };
        if valid {
            Ok(())
        } else {
            Err(PrimitiveError::AuthenticationFailed)
        }
    }

    /// Verifies a COSE_Sign1 made for `namespace` and returns its payload.
    fn open_signed(&self, message: &[u8], namespace: i64) -> Result<Vec<u8>, PrimitiveError> {
        let signed = CoseSign1::from_slice(message).map_err(|_| PrimitiveError::InvalidArgument)?;
        cose::check_protected(&signed.protected)?;
        let protected = &signed.protected.header;
        if protected.alg.as_ref() != Some(&self.algorithm())
            || protected.content_type
                != Some(RegisteredLabel::Assigned(iana::CoapContentFormat::Cbor))
        {
            return Err(PrimitiveError::InvalidArgument);
        }
        let payload = signed
            .payload
            .as_deref()
            .ok_or(PrimitiveError::InvalidArgument)?;

        let signed_for = cose::protected_integer(&protected.rest, SIGNING_NAMESPACE)?;
        // A valid signature for another purpose is no signature for this one.
        if signed_for != Some(i128::from(namespace)) {
            return Err(PrimitiveError::AuthenticationFailed);
        }
        signed.verify_signature(&[], |signature, data| self.verify(signature, data))?;
        Ok(payload.to_vec())
    }
}

/// The parameters of a signing key, read with the low-level CBOR decoder so
/// its seed only ever lives in a wiped buffer.
struct SigningKey {
    parameters: Vec<(i64, Parameter)>,
}

enum Parameter {
    Integer(i64),
    Bytes(Zeroizing<Vec<u8>>),
    /// The allowed operations. Verification does not depend on them.
    Operations,
}

impl SigningKey {
    fn parse(input: &[u8]) -> Result<Self, PrimitiveError> {
        let mut decoder = Decoder::from(input);
        let count = match pull(&mut decoder)? {
            Header::Map(Some(count)) if count <= 6 => count,
            _ => return Err(PrimitiveError::InvalidArgument),
        };
        let mut parameters: Vec<(i64, Parameter)> = Vec::with_capacity(count);
        for _ in 0..count {
            let label = integer(pull(&mut decoder)?)?;
            if parameters.iter().any(|(existing, _)| *existing == label) {
                return Err(PrimitiveError::InvalidArgument);
            }
            let value = match pull(&mut decoder)? {
                Header::Bytes(Some(length)) if length <= MAX_SIGNING_KEY_VALUE_BYTES => {
                    let mut value = Zeroizing::new(vec![0_u8; length]);
                    decoder
                        .read_exact(value.as_mut_slice())
                        .map_err(|_| PrimitiveError::InvalidArgument)?;
                    Parameter::Bytes(value)
                }
                Header::Array(Some(length)) if length <= 8 => {
                    for _ in 0..length {
                        integer(pull(&mut decoder)?)?;
                    }
                    Parameter::Operations
                }
                header => Parameter::Integer(integer(header)?),
            };
            parameters.push((label, value));
        }
        if decoder.offset() != input.len() {
            return Err(PrimitiveError::InvalidArgument);
        }
        Ok(Self { parameters })
    }

    fn parameter(&self, label: i64) -> Result<&Parameter, PrimitiveError> {
        self.parameters
            .iter()
            .find_map(|(existing, value)| (*existing == label).then_some(value))
            .ok_or(PrimitiveError::InvalidArgument)
    }

    fn integer(&self, label: i64) -> Result<i64, PrimitiveError> {
        match self.parameter(label)? {
            Parameter::Integer(value) => Ok(*value),
            _ => Err(PrimitiveError::InvalidArgument),
        }
    }

    fn bytes(&self, label: i64) -> Result<&[u8], PrimitiveError> {
        match self.parameter(label)? {
            Parameter::Bytes(value) => Ok(value),
            _ => Err(PrimitiveError::InvalidArgument),
        }
    }
}

/// Reads the CBOR map a signed object carries. Keys it does not know are
/// ignored, but nothing may follow the map.
fn parse_document(payload: &[u8]) -> Result<Vec<(Value, Value)>, PrimitiveError> {
    let mut remaining = payload;
    match coset::cbor::de::from_reader::<Value, _>(&mut remaining) {
        Ok(Value::Map(entries)) if remaining.is_empty() => Ok(entries),
        _ => Err(PrimitiveError::InvalidArgument),
    }
}

/// The value of a field the reader knows. It
/// rejects a document that holds the field twice.
fn field<'a>(document: &'a [(Value, Value)], name: &str) -> Result<&'a Value, PrimitiveError> {
    let mut values = document.iter().filter_map(|(key, value)| match key {
        Value::Text(key) if key == name => Some(value),
        _ => None,
    });
    match (values.next(), values.next()) {
        (Some(value), None) => Ok(value),
        _ => Err(PrimitiveError::InvalidArgument),
    }
}

fn integer_field(document: &[(Value, Value)], name: &str) -> Result<i128, PrimitiveError> {
    match field(document, name)? {
        Value::Integer(value) => Ok(i128::from(*value)),
        _ => Err(PrimitiveError::InvalidArgument),
    }
}

/// `{"algorithm": 0, "contentFormat": 0, "publicKey": h'..'}`: the RSA public
/// key of the account as SubjectPublicKeyInfo DER.
fn parse_signed_public_key(payload: &[u8]) -> Result<Vec<u8>, PrimitiveError> {
    let document = parse_document(payload)?;
    if integer_field(&document, "algorithm")? != PUBLIC_KEY_ALGORITHM_RSA_OAEP_SHA1
        || integer_field(&document, "contentFormat")? != PUBLIC_KEY_FORMAT_SPKI
    {
        return Err(PrimitiveError::InvalidArgument);
    }
    match field(&document, "publicKey")? {
        Value::Bytes(public_key) if !public_key.is_empty() => Ok(public_key.clone()),
        _ => Err(PrimitiveError::InvalidArgument),
    }
}

/// `{"version": 2, ..}`
fn parse_security_state(payload: &[u8]) -> Result<u64, PrimitiveError> {
    let document = parse_document(payload)?;
    u64::try_from(integer_field(&document, "version")?).map_err(|_| PrimitiveError::InvalidArgument)
}

#[cfg(test)]
mod tests {
    use keyguard_crypto_sensitive::ml_dsa::ML_DSA_44_SIGNATURE_BYTES;
    use prost::Message;

    use super::{
        super::{
            fuzzing::{ed25519_sign, ed25519_signing_key, sign},
            key::tests::{xaes_key, xchacha_key},
            test_support::{base64, fixture},
        },
        *,
    };
    use crate::{
        primitives,
        protocol::{reset_zeroized_secret_request_drops, zeroized_secret_request_drops},
    };

    fn account_request() -> BitwardenAccountStateVerifyRequest {
        BitwardenAccountStateVerifyRequest {
            user_key: base64(fixture("account_user_key")),
            wrapped_signing_key: base64(fixture("account_signing_key")),
            signed_public_key: base64(fixture("account_signed_public_key")),
            signed_security_state: base64(fixture("account_security_state")),
        }
    }

    fn verify_result(
        request: BitwardenAccountStateVerifyRequest,
    ) -> Result<(Vec<u8>, u64), PrimitiveError> {
        let result = verify(request)?;
        let result = BitwardenAccountStateVerifyResult::decode(result.as_slice()).unwrap();
        Ok((result.public_key_spki, result.security_version))
    }

    /// Wraps `signing_key` under the XAES-256-GCM test key.
    fn wrap_signing_key(signing_key: &[u8]) -> Vec<u8> {
        super::super::fuzzing::wrap_signing_key(&xaes_key(), signing_key)
    }

    /// `{"algorithm": 0, "contentFormat": 0, "publicKey": h'30'}`
    const PUBLIC_KEY_DOCUMENT: &[u8] = &[
        0xa3, 0x69, b'a', b'l', b'g', b'o', b'r', b'i', b't', b'h', b'm', 0x00, 0x6d, b'c', b'o',
        b'n', b't', b'e', b'n', b't', b'F', b'o', b'r', b'm', b'a', b't', 0x00, 0x69, b'p', b'u',
        b'b', b'l', b'i', b'c', b'K', b'e', b'y', 0x41, 0x30,
    ];
    /// `{"version": 3}`
    const SECURITY_STATE_DOCUMENT: &[u8] =
        &[0xa1, 0x67, b'v', b'e', b'r', b's', b'i', b'o', b'n', 0x03];

    fn ed25519_request(
        public_key_namespace: i64,
        security_state_namespace: i64,
    ) -> BitwardenAccountStateVerifyRequest {
        BitwardenAccountStateVerifyRequest {
            user_key: xaes_key(),
            wrapped_signing_key: wrap_signing_key(&ed25519_signing_key()),
            signed_public_key: sign(
                iana::Algorithm::EdDSA,
                public_key_namespace,
                PUBLIC_KEY_DOCUMENT,
                ed25519_sign,
            ),
            signed_security_state: sign(
                iana::Algorithm::EdDSA,
                security_state_namespace,
                SECURITY_STATE_DOCUMENT,
                ed25519_sign,
            ),
        }
    }

    #[test]
    fn verifies_the_captured_v2_account() {
        let (public_key_spki, security_version) = verify_result(account_request()).unwrap();
        assert_eq!(security_version, 2);

        // The signed public key is the public half of the account's private
        // key, which the same user key wraps.
        let user_key = key::parse(&base64(fixture("account_user_key"))).unwrap();
        let (private_key, content) =
            enc_string::open_message(&user_key, &base64(fixture("account_private_key"))).unwrap();
        assert_eq!(content, WireContent::Pkcs8PrivateKey);
        assert_eq!(
            public_key_spki,
            primitives::rsa_pkcs8_to_spki(private_key.to_vec()).unwrap()
        );
    }

    #[test]
    fn rejects_a_tampered_signature_and_a_tampered_payload() {
        for tamper in [
            |request: &mut BitwardenAccountStateVerifyRequest| {
                *request.signed_public_key.last_mut().unwrap() ^= 1;
            },
            |request: &mut BitwardenAccountStateVerifyRequest| {
                *request.signed_security_state.last_mut().unwrap() ^= 1;
            },
            // The version inside the signed security state.
            |request: &mut BitwardenAccountStateVerifyRequest| {
                // The version precedes the signature and its three-byte
                // byte-string header.
                let index = request.signed_security_state.len() - ML_DSA_44_SIGNATURE_BYTES - 4;
                assert_eq!(request.signed_security_state[index], 2);
                request.signed_security_state[index] = 3;
            },
        ] {
            let mut request = account_request();
            tamper(&mut request);
            assert_eq!(
                verify_result(request),
                Err(PrimitiveError::AuthenticationFailed)
            );
        }
    }

    #[test]
    fn a_signature_for_one_namespace_does_not_verify_for_another() {
        assert_eq!(
            verify_result(ed25519_request(1, 2)).unwrap(),
            (vec![0x30], 3)
        );
        // The same signed objects, each made for the other purpose.
        for (public_key_namespace, security_state_namespace) in [(2, 2), (1, 1), (2, 1), (1, 3)] {
            assert_eq!(
                verify_result(ed25519_request(
                    public_key_namespace,
                    security_state_namespace
                )),
                Err(PrimitiveError::AuthenticationFailed)
            );
        }
        // The two objects of the captured account, swapped.
        let mut swapped = account_request();
        std::mem::swap(
            &mut swapped.signed_public_key,
            &mut swapped.signed_security_state,
        );
        assert_eq!(
            verify_result(swapped),
            Err(PrimitiveError::AuthenticationFailed)
        );
    }

    #[test]
    fn rejects_a_state_signed_by_another_key() {
        let mut request = ed25519_request(1, 2);
        let mut other = ed25519_signing_key();
        other[30] ^= 1;
        request.wrapped_signing_key = wrap_signing_key(&other);
        assert_eq!(
            verify_result(request),
            Err(PrimitiveError::AuthenticationFailed)
        );
    }

    #[test]
    fn the_user_key_must_be_an_xaes_key_that_wraps_the_signing_key() {
        // A user key of another algorithm.
        let mut request = account_request();
        request.user_key = xchacha_key();
        assert_eq!(verify_result(request), Err(PrimitiveError::InvalidArgument));
        // A 64-byte user key belongs to a v1 account.
        let mut request = account_request();
        request.user_key = (0_u8..64).collect();
        assert_eq!(verify_result(request), Err(PrimitiveError::InvalidArgument));
        // Another XAES key did not wrap this signing key.
        let mut request = account_request();
        request.user_key = xaes_key();
        assert_eq!(
            verify_result(request),
            Err(PrimitiveError::AuthenticationFailed)
        );
        // The wrapped value is the private key, not a COSE key.
        let mut request = account_request();
        request.wrapped_signing_key = base64(fixture("account_private_key"));
        assert_eq!(verify_result(request), Err(PrimitiveError::InvalidArgument));
    }

    /// The ML-DSA-44 seed of the keys these tests make: byte `i` is `i * 7 + 1`.
    fn ml_dsa_seed() -> Vec<u8> {
        (0_u8..32).map(|i| i * 7 + 1).collect()
    }

    fn ml_dsa_key_pair() -> PqdsaKeyPair {
        PqdsaKeyPair::from_seed(&ML_DSA_44_SIGNING, &ml_dsa_seed()).unwrap()
    }

    /// An ML-DSA-44 signing key made from [`ml_dsa_seed`]:
    /// `{1: 7, 2: kid, 3: -48, 4: [1], -1: public key, -2: seed}`.
    fn ml_dsa_signing_key() -> Vec<u8> {
        let public_key = ml_dsa_key_pair().public_key().as_ref().to_vec();
        let value = Value::Map(vec![
            (Value::from(1), Value::from(7)),
            (Value::from(2), Value::Bytes(vec![0x11; 16])),
            (Value::from(3), Value::from(-48)),
            (Value::from(4), Value::Array(vec![Value::from(1)])),
            (Value::from(-1), Value::Bytes(public_key)),
            (Value::from(-2), Value::Bytes(ml_dsa_seed())),
        ]);
        let mut bytes = Vec::new();
        coset::cbor::ser::into_writer(&value, &mut bytes).unwrap();
        bytes
    }

    fn ml_dsa_sign(data: &[u8]) -> Vec<u8> {
        let mut signature = vec![0_u8; ML_DSA_44_SIGNATURE_BYTES];
        let length = ml_dsa_key_pair().sign(data, &mut signature).unwrap();
        signature.truncate(length);
        signature
    }

    #[test]
    fn derives_the_ml_dsa_verifying_key_from_the_seed_and_verifies_its_signature() {
        let verifying_key = VerifyingKey::of_signing_key(&ml_dsa_signing_key()).unwrap();
        let VerifyingKey::MlDsa44(public_key) = &verifying_key else {
            panic!("an ML-DSA-44 key must yield an ML-DSA-44 verifying key");
        };
        assert_eq!(public_key.len(), ML_DSA_44_PUBLIC_KEY_BYTES);
        assert_eq!(
            public_key.as_slice(),
            ml_dsa_key_pair().public_key().as_ref()
        );

        let signature = ml_dsa_sign(b"Test message");
        verifying_key.verify(&signature, b"Test message").unwrap();
        assert_eq!(
            verifying_key.verify(&signature, b"Other message"),
            Err(PrimitiveError::AuthenticationFailed)
        );
        let mut tampered = signature;
        tampered[100] ^= 1;
        assert_eq!(
            verifying_key.verify(&tampered, b"Test message"),
            Err(PrimitiveError::AuthenticationFailed)
        );
    }

    #[test]
    fn derives_the_verifying_key_of_the_captured_account() {
        let user_key = key::parse(&base64(fixture("account_user_key"))).unwrap();
        let (signing_key, content) =
            enc_string::open_message(&user_key, &base64(fixture("account_signing_key"))).unwrap();
        assert_eq!(content, WireContent::CoseKey);
        let verifying_key = VerifyingKey::of_signing_key(&signing_key).unwrap();
        let VerifyingKey::MlDsa44(public_key) = verifying_key else {
            panic!("the captured account signs with ML-DSA-44");
        };
        assert_eq!(public_key.len(), ML_DSA_44_PUBLIC_KEY_BYTES);
    }

    #[test]
    fn verifies_an_account_that_signs_with_ml_dsa() {
        let signing_key = ml_dsa_signing_key();
        let request = || BitwardenAccountStateVerifyRequest {
            user_key: xaes_key(),
            wrapped_signing_key: wrap_signing_key(&signing_key),
            signed_public_key: sign(
                iana::Algorithm::ML_DSA_44,
                NAMESPACE_SIGNED_PUBLIC_KEY,
                PUBLIC_KEY_DOCUMENT,
                ml_dsa_sign,
            ),
            signed_security_state: sign(
                iana::Algorithm::ML_DSA_44,
                NAMESPACE_SECURITY_STATE,
                SECURITY_STATE_DOCUMENT,
                ml_dsa_sign,
            ),
        };
        assert_eq!(verify_result(request()).unwrap(), (vec![0x30], 3));

        let mut tampered = request();
        tampered.signed_security_state[60] ^= 1;
        assert!(verify_result(tampered).is_err());
        // An Ed25519 key does not verify what names ML-DSA.
        let mut other_algorithm = request();
        other_algorithm.wrapped_signing_key = wrap_signing_key(&ed25519_signing_key());
        assert_eq!(
            verify_result(other_algorithm),
            Err(PrimitiveError::InvalidArgument)
        );
    }

    #[test]
    fn rejects_signing_keys_of_another_shape() {
        let reject = |signing_key: &[u8]| {
            assert_eq!(
                VerifyingKey::of_signing_key(signing_key).err(),
                Some(PrimitiveError::InvalidArgument),
                "{signing_key:02x?}"
            );
        };
        let key = ed25519_signing_key();
        assert!(VerifyingKey::of_signing_key(&key).is_ok());

        // Another curve, another algorithm, another key type.
        let mut curve = key.clone();
        *curve.last_mut().unwrap() = 0x07;
        reject(&curve);
        let mut algorithm = key.clone();
        algorithm[22] = 0x26;
        reject(&algorithm);
        let mut key_type = key.clone();
        key_type[2] = 0x02;
        reject(&key_type);
        // A seed of 31 bytes.
        let mut seed = key.clone();
        seed[28] = 0x1f;
        seed.remove(29);
        reject(&seed);
        // No seed, a parameter twice, and bytes after the map.
        let mut missing = key[..27].to_vec();
        missing[0] = 0xa5;
        missing.extend_from_slice(&[0x20, 0x06]);
        reject(&missing);
        let mut duplicate = key.clone();
        duplicate[3] = 0x01;
        reject(&duplicate);
        let mut trailing = key.clone();
        trailing.push(0x00);
        reject(&trailing);
        // A symmetric key is no signing key.
        let xaes = xaes_key();
        reject(&xaes[..xaes.len() - 1]);
        reject(&[]);
    }

    #[test]
    fn rejects_signed_objects_outside_the_profile() {
        let verify_documents = |public_key: &[u8], security_state: &[u8]| {
            let mut request = ed25519_request(1, 2);
            request.signed_public_key = sign(iana::Algorithm::EdDSA, 1, public_key, ed25519_sign);
            request.signed_security_state =
                sign(iana::Algorithm::EdDSA, 2, security_state, ed25519_sign);
            verify_result(request)
        };
        assert!(verify_documents(PUBLIC_KEY_DOCUMENT, SECURITY_STATE_DOCUMENT).is_ok());

        // An algorithm other than RSA-OAEP with SHA-1.
        let mut algorithm = PUBLIC_KEY_DOCUMENT.to_vec();
        algorithm[11] = 0x01;
        // A format other than SubjectPublicKeyInfo.
        let mut format = PUBLIC_KEY_DOCUMENT.to_vec();
        format[26] = 0x01;
        for document in [algorithm.as_slice(), &format, &[0xa0], &[0x80], &[]] {
            assert_eq!(
                verify_documents(document, SECURITY_STATE_DOCUMENT),
                Err(PrimitiveError::InvalidArgument)
            );
        }
        // A security state without a version, with a negative one, with two
        // versions, and with bytes after the map.
        let mut twice = vec![0xa2];
        twice.extend_from_slice(&SECURITY_STATE_DOCUMENT[1..]);
        twice.extend_from_slice(&[0x67, b'v', b'e', b'r', b's', b'i', b'o', b'n', 0x02]);
        let mut trailing = SECURITY_STATE_DOCUMENT.to_vec();
        trailing.push(0x00);
        for document in [
            [0xa0].as_slice(),
            &[0xa1, 0x67, b'v', b'e', b'r', b's', b'i', b'o', b'n', 0x20],
            &twice,
            &trailing,
        ] {
            assert_eq!(
                verify_documents(PUBLIC_KEY_DOCUMENT, document),
                Err(PrimitiveError::InvalidArgument)
            );
        }
        // Keys the reader does not know are ignored.
        let mut extended = vec![0xa2, 0x61, b'x', 0x01];
        extended.extend_from_slice(&SECURITY_STATE_DOCUMENT[1..]);
        assert_eq!(
            verify_documents(PUBLIC_KEY_DOCUMENT, &extended).unwrap().1,
            3
        );

        // Not a COSE_Sign1 at all.
        let mut request = ed25519_request(1, 2);
        request.signed_public_key = vec![0x84];
        assert_eq!(verify_result(request), Err(PrimitiveError::InvalidArgument));
    }

    #[test]
    fn the_request_is_erased_on_drop() {
        reset_zeroized_secret_request_drops();
        verify_result(account_request()).unwrap();
        assert_eq!(zeroized_secret_request_drops(), 1);
    }
}
