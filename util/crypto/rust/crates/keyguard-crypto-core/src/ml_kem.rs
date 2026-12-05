//! ML-KEM-1024 (FIPS 203) through AWS-LC.
//!
//! Device-to-device sync uses it in the `hfs` handshakes of Noise, see
//! [`crate::noise`], and to seal the items a device leaves on the relay to
//! the static key of its peer. A private key is the 3168-byte decapsulation
//! key, a public key the 1568-byte encapsulation key.
//!
//! A key pair also comes from a 64-byte seed, by FIPS 203
//! `KeyGen_internal(d, z)`; `aws-lc-rs` has no call for it, so the
//! sensitive crate calls AWS-LC.
//!
//! Decapsulation does not fail on a ciphertext of the right size: ML-KEM
//! rejects a forged one implicitly, with a pseudorandom secret that opens
//! nothing.

use aws_lc_rs::kem::{Ciphertext, DecapsulationKey, EncapsulationKey, ML_KEM_1024};
use keyguard_crypto_sensitive::ml_kem::ML_KEM_1024_PUBLIC_KEY_BYTES;
#[cfg(feature = "full")]
use keyguard_crypto_sensitive::ml_kem::ml_kem_1024_key_pair_from_seed;
#[cfg(feature = "full")]
use keyguard_crypto_sensitive::ml_kem::{ML_KEM_1024_PRIVATE_KEY_BYTES, ML_KEM_1024_SEED_BYTES};
#[cfg(feature = "full")]
use prost::Message;
use zeroize::Zeroizing;

#[cfg(feature = "full")]
use crate::primitives;
use crate::primitives::PrimitiveError;
#[cfg(feature = "full")]
use crate::protocol::{MlKemDecapsulateResult, MlKemEncapsulateResult, MlKemKeyGenerateResult};

/// Length of an encapsulation key.
pub(crate) const PUBLIC_KEY_BYTES: usize = ML_KEM_1024_PUBLIC_KEY_BYTES;
/// Length of a decapsulation key.
#[cfg(feature = "full")]
pub(crate) const PRIVATE_KEY_BYTES: usize = ML_KEM_1024_PRIVATE_KEY_BYTES;
/// Length of a ciphertext.
pub(crate) const CIPHERTEXT_BYTES: usize = 1568;
/// Length of a shared secret.
pub(crate) const SHARED_SECRET_BYTES: usize = 32;
/// Length of a key generation seed, d || z.
#[cfg(feature = "full")]
pub(crate) const SEED_BYTES: usize = ML_KEM_1024_SEED_BYTES;
/// Where the encapsulation key starts inside a decapsulation key: after
/// dk_PKE, 384 bytes for each of the 4 polynomials.
#[cfg(feature = "full")]
const PUBLIC_KEY_OFFSET: usize = 384 * 4;

/// A shared secret, wiped when it is dropped.
pub(crate) type SharedSecret = Zeroizing<[u8; SHARED_SECRET_BYTES]>;

/// A decapsulation key held in AWS-LC, which cleanses it when it is dropped,
/// and its encapsulation key.
pub(crate) struct KeyPair {
    secret: DecapsulationKey,
    public: Vec<u8>,
}

impl KeyPair {
    /// Generates a key pair from AWS-LC's random source.
    pub(crate) fn generate() -> Result<Self, PrimitiveError> {
        let secret =
            DecapsulationKey::generate(&ML_KEM_1024).map_err(|_| PrimitiveError::CryptoFailure)?;
        let public = secret
            .encapsulation_key()
            .and_then(|key| key.key_bytes())
            .map_err(|_| PrimitiveError::CryptoFailure)?
            .as_ref()
            .to_vec();
        if public.len() != PUBLIC_KEY_BYTES {
            return Err(PrimitiveError::CryptoFailure);
        }
        Ok(Self { secret, public })
    }

    /// The encapsulation key.
    pub(crate) fn public_key(&self) -> &[u8] {
        &self.public
    }

    /// Returns the secret a `ciphertext` encapsulates to this key pair.
    pub(crate) fn decapsulate(&self, ciphertext: &[u8]) -> Result<SharedSecret, PrimitiveError> {
        decapsulate(&self.secret, ciphertext)
    }
}

fn decapsulate(
    secret: &DecapsulationKey,
    ciphertext: &[u8],
) -> Result<SharedSecret, PrimitiveError> {
    if ciphertext.len() != CIPHERTEXT_BYTES {
        return Err(PrimitiveError::InvalidArgument);
    }
    // AWS-LC runs the FIPS 203 hash check of the private key when it
    // decapsulates; a well-sized ciphertext and key fail only that.
    let secret = secret
        .decapsulate(Ciphertext::from(ciphertext))
        .map_err(|_| PrimitiveError::InvalidArgument)?;
    shared_secret(secret.as_ref())
}

#[cfg(feature = "full")]
/// Returns the secret a `ciphertext` encapsulates to the decapsulation key
/// `private_key`. A ciphertext of the wrong size, or a key that fails the
/// FIPS 203 hash check, is an invalid argument.
pub(crate) fn decapsulate_with(
    private_key: &[u8; PRIVATE_KEY_BYTES],
    ciphertext: &[u8],
) -> Result<SharedSecret, PrimitiveError> {
    let secret = DecapsulationKey::new(&ML_KEM_1024, private_key)
        .map_err(|_| PrimitiveError::InvalidArgument)?;
    decapsulate(&secret, ciphertext)
}

#[cfg(feature = "full")]
/// The encapsulation key inside a decapsulation key, which FIPS 203 lays out
/// as dk_PKE || ek || H(ek) || z.
pub(crate) fn public_key_of(private_key: &[u8; PRIVATE_KEY_BYTES]) -> &[u8] {
    &private_key[PUBLIC_KEY_OFFSET..PUBLIC_KEY_OFFSET + PUBLIC_KEY_BYTES]
}

#[cfg(feature = "full")]
/// Whether `public_key` passes the encapsulation key check of FIPS 203,
/// section 7.2: the type check, its size, and the modulus check, that
/// ByteEncode12(ByteDecode12(ek[0:1536])) gives the same bytes back, which
/// holds exactly when each 12-bit coefficient is below q = 3329.
pub(crate) fn is_usable_public_key(public_key: &[u8]) -> bool {
    const Q: u16 = 3329;
    public_key.len() == PUBLIC_KEY_BYTES
        && public_key[..PUBLIC_KEY_OFFSET]
            .as_chunks::<3>()
            .0
            .iter()
            .all(|&[first, second, third]| {
                let low = u16::from(first) | (u16::from(second & 0x0f) << 8);
                let high = (u16::from(second) >> 4) | (u16::from(third) << 4);
                low < Q && high < Q
            })
}

#[cfg(feature = "full")]
/// FIPS 203 `ML-KEM.KeyGen_internal(d, z)` of a 64-byte `d || z`; returns an
/// encoded [`MlKemKeyGenerateResult`].
pub(crate) fn key_from_seed_op(seed: Vec<u8>) -> Result<Vec<u8>, PrimitiveError> {
    // The dispatcher moves the secret out of the protobuf request, so the
    // local must own it under a zeroizing guard before any early return.
    let seed = Zeroizing::new(seed);
    let pair = ml_kem_1024_key_pair_from_seed(primitives::fixed::<SEED_BYTES>(&seed)?)
        .map_err(|_| PrimitiveError::CryptoFailure)?;
    if pair.private_key.len() != PRIVATE_KEY_BYTES || pair.public_key.len() != PUBLIC_KEY_BYTES {
        return Err(PrimitiveError::CryptoFailure);
    }
    Ok(MlKemKeyGenerateResult {
        private_key: pair.private_key.to_vec(),
        public_key: pair.public_key,
    }
    .encode_to_vec())
}

/// Generates a key pair; returns an encoded [`MlKemKeyGenerateResult`].
#[cfg(feature = "full")]
pub(crate) fn key_generate() -> Result<Vec<u8>, PrimitiveError> {
    let pair = KeyPair::generate()?;
    let private_key = pair
        .secret
        .key_bytes()
        .map_err(|_| PrimitiveError::CryptoFailure)?;
    if private_key.as_ref().len() != PRIVATE_KEY_BYTES {
        return Err(PrimitiveError::CryptoFailure);
    }
    Ok(MlKemKeyGenerateResult {
        private_key: private_key.as_ref().to_vec(),
        public_key: pair.public,
    }
    .encode_to_vec())
}

/// Encapsulates a fresh secret to `public_key`; returns an encoded
/// [`MlKemEncapsulateResult`].
#[cfg(feature = "full")]
pub(crate) fn encapsulate_op(public_key: &[u8]) -> Result<Vec<u8>, PrimitiveError> {
    let (ciphertext, secret) = encapsulate(public_key)?;
    Ok(MlKemEncapsulateResult {
        ciphertext,
        shared_secret: secret.to_vec(),
    }
    .encode_to_vec())
}

/// Returns the secret `ciphertext` encapsulates to `private_key`, as an
/// encoded [`MlKemDecapsulateResult`].
#[cfg(feature = "full")]
pub(crate) fn decapsulate_op(
    private_key: Vec<u8>,
    ciphertext: &[u8],
) -> Result<Vec<u8>, PrimitiveError> {
    // The dispatcher moves the secret out of the protobuf request, so the
    // local must own it under a zeroizing guard before any early return.
    let private_key = Zeroizing::new(private_key);
    let shared = decapsulate_with(primitives::fixed(&private_key)?, ciphertext)?;
    Ok(MlKemDecapsulateResult {
        shared_secret: shared.to_vec(),
    }
    .encode_to_vec())
}

/// Encapsulates a fresh secret to `public_key`; returns the ciphertext and
/// the secret. A key of the wrong size, or one that fails the FIPS 203 check,
/// is an invalid argument.
pub(crate) fn encapsulate(public_key: &[u8]) -> Result<(Vec<u8>, SharedSecret), PrimitiveError> {
    if public_key.len() != PUBLIC_KEY_BYTES {
        return Err(PrimitiveError::InvalidArgument);
    }
    let key = EncapsulationKey::new(&ML_KEM_1024, public_key)
        .map_err(|_| PrimitiveError::InvalidArgument)?;
    // AWS-LC runs the FIPS 203 modulus check of the key when it encapsulates;
    // a well-sized key fails only that.
    let (ciphertext, secret) = key
        .encapsulate()
        .map_err(|_| PrimitiveError::InvalidArgument)?;
    let ciphertext = ciphertext.as_ref().to_vec();
    if ciphertext.len() != CIPHERTEXT_BYTES {
        return Err(PrimitiveError::CryptoFailure);
    }
    Ok((ciphertext, shared_secret(secret.as_ref())?))
}

fn shared_secret(bytes: &[u8]) -> Result<SharedSecret, PrimitiveError> {
    let mut secret = Zeroizing::new([0_u8; SHARED_SECRET_BYTES]);
    if bytes.len() != SHARED_SECRET_BYTES {
        return Err(PrimitiveError::CryptoFailure);
    }
    secret.copy_from_slice(bytes);
    Ok(secret)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_secret_round_trips() {
        let pair = KeyPair::generate().expect("generate");
        assert_eq!(pair.public_key().len(), PUBLIC_KEY_BYTES);
        let (ciphertext, sent) = encapsulate(pair.public_key()).expect("encapsulate");
        assert_eq!(ciphertext.len(), CIPHERTEXT_BYTES);
        let received = pair.decapsulate(&ciphertext).expect("decapsulate");
        assert_eq!(*sent, *received);
    }

    #[test]
    fn a_forged_ciphertext_yields_another_secret() {
        let pair = KeyPair::generate().expect("generate");
        let (mut ciphertext, sent) = encapsulate(pair.public_key()).expect("encapsulate");
        ciphertext[0] ^= 1;
        let received = pair.decapsulate(&ciphertext).expect("implicit rejection");
        assert_ne!(*sent, *received);
    }

    #[cfg(feature = "full")]
    #[test]
    fn the_operations_round_trip_through_the_protocol() {
        let pair = MlKemKeyGenerateResult::decode(key_generate().expect("generate").as_slice())
            .expect("generate result");
        assert_eq!(pair.private_key.len(), PRIVATE_KEY_BYTES);
        assert_eq!(pair.public_key.len(), PUBLIC_KEY_BYTES);
        let sent = MlKemEncapsulateResult::decode(
            encapsulate_op(&pair.public_key)
                .expect("encapsulate")
                .as_slice(),
        )
        .expect("encapsulate result");
        let received = MlKemDecapsulateResult::decode(
            decapsulate_op(pair.private_key.clone(), &sent.ciphertext)
                .expect("decapsulate")
                .as_slice(),
        )
        .expect("decapsulate result");
        assert_eq!(sent.shared_secret, received.shared_secret);
        assert!(matches!(
            decapsulate_op(pair.private_key[1..].to_vec(), &sent.ciphertext),
            Err(PrimitiveError::InvalidArgument)
        ));
    }

    #[test]
    fn sizes_are_checked() {
        let pair = KeyPair::generate().expect("generate");
        assert!(matches!(
            encapsulate(&pair.public_key()[1..]),
            Err(PrimitiveError::InvalidArgument)
        ));
        assert!(matches!(
            pair.decapsulate(&[0; CIPHERTEXT_BYTES - 1]),
            Err(PrimitiveError::InvalidArgument)
        ));
        // FIPS 203 rejects an encapsulation key whose coefficients are not
        // reduced modulo q.
        assert!(matches!(
            encapsulate(&[0xff; PUBLIC_KEY_BYTES]),
            Err(PrimitiveError::InvalidArgument)
        ));
    }

    #[cfg(feature = "full")]
    fn acvp(name: &str) -> Vec<u8> {
        crate::test_support::fixture(include_str!("../tests/fixtures/ml_kem_1024_acvp.hex"), name)
    }

    #[cfg(feature = "full")]
    #[test]
    fn a_seed_gives_the_acvp_key_pair() {
        let seed = [acvp("keygen_d"), acvp("keygen_z")].concat();
        let pair = MlKemKeyGenerateResult::decode(
            key_from_seed_op(seed.clone())
                .expect("from seed")
                .as_slice(),
        )
        .expect("result");
        assert_eq!(pair.public_key, acvp("keygen_ek"));
        assert_eq!(pair.private_key, acvp("keygen_dk"));
        let private_key = pair.private_key.as_slice().try_into().expect("size");
        assert_eq!(public_key_of(private_key), pair.public_key.as_slice());

        // The pair works with the operations that take keys.
        let (ciphertext, sent) = encapsulate(&pair.public_key).expect("encapsulate");
        let received = decapsulate_with(private_key, &ciphertext).expect("decapsulate");
        assert_eq!(*sent, *received);

        for length in [0, SEED_BYTES - 1, SEED_BYTES + 1] {
            assert!(matches!(
                key_from_seed_op(vec![0; length]),
                Err(PrimitiveError::InvalidArgument)
            ));
        }
    }

    #[cfg(feature = "full")]
    #[test]
    fn the_key_check_matches_the_acvp_vectors() {
        let valid = acvp("check_valid_ek");
        let invalid = acvp("check_invalid_ek");
        assert!(is_usable_public_key(&valid));
        assert!(!is_usable_public_key(&invalid));
        // AWS-LC refuses the same key when it encapsulates.
        assert!(encapsulate(&valid).is_ok());
        assert!(matches!(
            encapsulate(&invalid),
            Err(PrimitiveError::InvalidArgument)
        ));

        assert!(is_usable_public_key(&acvp("keygen_ek")));
        assert!(!is_usable_public_key(&valid[1..]));
        assert!(!is_usable_public_key(&[valid.as_slice(), &[0]].concat()));
        assert!(!is_usable_public_key(&[0xff; PUBLIC_KEY_BYTES]));
        // Each 12-bit half of a byte triple is checked: q - 1 passes, q fails.
        for (bytes, usable) in [
            ([0x00, 0x0d, 0xd0], true),  // 3328, 3328
            ([0x01, 0x0d, 0xd0], false), // 3329, 3328
            ([0x00, 0x1d, 0xd0], false), // 3328, 3329
        ] {
            let mut key = valid.clone();
            key[300..303].copy_from_slice(&bytes);
            assert_eq!(is_usable_public_key(&key), usable, "{bytes:02x?}");
        }
        // The 32 bytes of rho after the coefficients are not checked.
        let mut key = valid;
        key[PUBLIC_KEY_BYTES - 1] = 0xff;
        assert!(is_usable_public_key(&key));
    }
}
