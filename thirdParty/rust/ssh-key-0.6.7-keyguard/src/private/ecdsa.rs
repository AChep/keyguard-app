//! Elliptic Curve Digital Signature Algorithm (ECDSA) private keys.

use crate::{public::EcdsaPublicKey, Algorithm, EcdsaCurve, Error, Result};
use core::fmt;
use encoding::{CheckedSum, Decode, Encode, Reader, Writer};
use sec1::consts::{U32, U48, U66};
use subtle::{Choice, ConstantTimeEq};
use zeroize::Zeroize;

#[cfg(feature = "rand_core")]
use rand_core::CryptoRngCore;

/// Elliptic Curve Digital Signature Algorithm (ECDSA) private key.
#[derive(Clone)]
pub struct EcdsaPrivateKey<const SIZE: usize> {
    /// Byte array containing serialized big endian private scalar.
    bytes: [u8; SIZE],
}

impl<const SIZE: usize> EcdsaPrivateKey<SIZE> {
    /// Borrow the inner byte array as a slice.
    pub fn as_slice(&self) -> &[u8] {
        self.bytes.as_ref()
    }

    /// Convert to the inner byte array.
    pub fn into_bytes(self) -> [u8; SIZE] {
        self.bytes
    }

    /// Keyguard: the scalar without its leading zero bytes, as a minimal
    /// mpint holds it.
    fn magnitude(&self) -> &[u8] {
        let start = self
            .bytes
            .iter()
            .position(|byte| *byte != 0)
            .unwrap_or(SIZE);
        &self.bytes[start..]
    }

    /// Does this private key need to be prefixed with a leading zero?
    fn needs_leading_zero(&self) -> bool {
        matches!(self.magnitude().first(), Some(byte) if *byte >= 0x80)
    }
}

impl<const SIZE: usize> Decode for EcdsaPrivateKey<SIZE> {
    type Error = Error;

    /// Keyguard: OpenSSH writes the scalar as a minimal mpint (RFC 4251),
    /// which can be shorter than `SIZE`. A canonical mpint of 1 to `SIZE`
    /// bytes is left-padded to `SIZE`: it starts with `0x00` only as the sign
    /// byte of a set high bit. `SIZE + 1` bytes need that sign byte. `SIZE`
    /// bytes may also start with superfluous zeros, as older versions of this
    /// crate wrote every scalar at that width, unless they are all zero:
    /// zero would encode as an empty mpint. Other lengths, other superfluous
    /// zeros and negative values are refused.
    fn decode(reader: &mut impl Reader) -> Result<Self> {
        reader.read_prefixed(|reader| {
            let len = reader.remaining_len();
            // Zeroized on drop, including on the error paths below.
            let mut key = Self { bytes: [0u8; SIZE] };
            if len == SIZE.checked_add(1).ok_or(encoding::Error::Length)? {
                if u8::decode(reader)? != 0 {
                    return Err(Error::FormatEncoding);
                }
                reader.read(&mut key.bytes)?;
                if key.bytes[0] < 0x80 {
                    return Err(Error::FormatEncoding);
                }
            } else if (1..=SIZE).contains(&len) {
                let start = SIZE.checked_sub(len).ok_or(encoding::Error::Length)?;
                let value = &mut key.bytes[start..];
                reader.read(value)?;
                let canonical = match *value {
                    // Negative.
                    [0x80..=0xff, ..] => false,
                    // Older versions of this crate, but not zero.
                    _ if len == SIZE => value.iter().any(|byte| *byte != 0),
                    // A zero byte only as the sign of a set high bit.
                    [0x00, next, ..] => next >= 0x80,
                    [0x00] => false,
                    _ => true,
                };
                if !canonical {
                    return Err(Error::FormatEncoding);
                }
            } else {
                return Err(encoding::Error::Length.into());
            }
            Ok(key)
        })
    }
}

/// Keyguard: the scalar is written as a minimal mpint, as OpenSSH writes it:
/// without leading zeros, and with a `0x00` sign byte only in front of a set
/// high bit. PuTTY refuses superfluous zeros.
impl<const SIZE: usize> Encode for EcdsaPrivateKey<SIZE> {
    fn encoded_len(&self) -> encoding::Result<usize> {
        [4, self.needs_leading_zero().into(), self.magnitude().len()].checked_sum()
    }

    fn encode(&self, writer: &mut impl Writer) -> encoding::Result<()> {
        let magnitude = self.magnitude();
        [self.needs_leading_zero().into(), magnitude.len()]
            .checked_sum()?
            .encode(writer)?;

        if self.needs_leading_zero() {
            writer.write(&[0])?;
        }

        writer.write(magnitude)?;
        Ok(())
    }
}

impl<const SIZE: usize> AsRef<[u8; SIZE]> for EcdsaPrivateKey<SIZE> {
    fn as_ref(&self) -> &[u8; SIZE] {
        &self.bytes
    }
}

impl<const SIZE: usize> ConstantTimeEq for EcdsaPrivateKey<SIZE> {
    fn ct_eq(&self, other: &Self) -> Choice {
        self.as_ref().ct_eq(other.as_ref())
    }
}

impl<const SIZE: usize> PartialEq for EcdsaPrivateKey<SIZE> {
    fn eq(&self, other: &Self) -> bool {
        self.ct_eq(other).into()
    }
}

impl<const SIZE: usize> Eq for EcdsaPrivateKey<SIZE> {}

impl<const SIZE: usize> fmt::Debug for EcdsaPrivateKey<SIZE> {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.debug_struct("EcdsaPrivateKey").finish_non_exhaustive()
    }
}

impl<const SIZE: usize> fmt::LowerHex for EcdsaPrivateKey<SIZE> {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        for byte in self.as_ref() {
            write!(f, "{byte:02x}")?;
        }
        Ok(())
    }
}

impl<const SIZE: usize> fmt::UpperHex for EcdsaPrivateKey<SIZE> {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        for byte in self.as_ref() {
            write!(f, "{byte:02X}")?;
        }
        Ok(())
    }
}

impl<const SIZE: usize> Drop for EcdsaPrivateKey<SIZE> {
    fn drop(&mut self) {
        self.bytes.zeroize();
    }
}

#[cfg(feature = "p256")]
impl From<p256::SecretKey> for EcdsaPrivateKey<32> {
    fn from(sk: p256::SecretKey) -> EcdsaPrivateKey<32> {
        EcdsaPrivateKey {
            bytes: sk.to_bytes().into(),
        }
    }
}

#[cfg(feature = "p384")]
impl From<p384::SecretKey> for EcdsaPrivateKey<48> {
    fn from(sk: p384::SecretKey) -> EcdsaPrivateKey<48> {
        EcdsaPrivateKey {
            bytes: sk.to_bytes().into(),
        }
    }
}

#[cfg(feature = "p521")]
impl From<p521::SecretKey> for EcdsaPrivateKey<66> {
    fn from(sk: p521::SecretKey) -> EcdsaPrivateKey<66> {
        // TODO(tarcieri): clean this up when migrating to hybrid-array
        let mut bytes = [0u8; 66];
        bytes.copy_from_slice(&sk.to_bytes());
        EcdsaPrivateKey { bytes }
    }
}

/// Elliptic Curve Digital Signature Algorithm (ECDSA) private/public keypair.
#[derive(Clone, Debug)]
pub enum EcdsaKeypair {
    /// NIST P-256 ECDSA keypair.
    NistP256 {
        /// Public key.
        public: sec1::EncodedPoint<U32>,

        /// Private key.
        private: EcdsaPrivateKey<32>,
    },

    /// NIST P-384 ECDSA keypair.
    NistP384 {
        /// Public key.
        public: sec1::EncodedPoint<U48>,

        /// Private key.
        private: EcdsaPrivateKey<48>,
    },

    /// NIST P-521 ECDSA keypair.
    NistP521 {
        /// Public key.
        public: sec1::EncodedPoint<U66>,

        /// Private key.
        private: EcdsaPrivateKey<66>,
    },
}

impl EcdsaKeypair {
    /// Generate a random ECDSA private key.
    #[cfg(feature = "rand_core")]
    #[allow(unused_variables)]
    pub fn random(rng: &mut impl CryptoRngCore, curve: EcdsaCurve) -> Result<Self> {
        match curve {
            #[cfg(feature = "p256")]
            EcdsaCurve::NistP256 => {
                let private = p256::SecretKey::random(rng);
                let public = private.public_key();
                Ok(EcdsaKeypair::NistP256 {
                    private: private.into(),
                    public: public.into(),
                })
            }
            #[cfg(feature = "p384")]
            EcdsaCurve::NistP384 => {
                let private = p384::SecretKey::random(rng);
                let public = private.public_key();
                Ok(EcdsaKeypair::NistP384 {
                    private: private.into(),
                    public: public.into(),
                })
            }
            #[cfg(feature = "p521")]
            EcdsaCurve::NistP521 => {
                let private = p521::SecretKey::random(rng);
                let public = private.public_key();
                Ok(EcdsaKeypair::NistP521 {
                    private: private.into(),
                    public: public.into(),
                })
            }
            #[cfg(not(all(feature = "p256", feature = "p384", feature = "p521")))]
            _ => Err(Error::AlgorithmUnknown),
        }
    }

    /// Get the [`Algorithm`] for this public key type.
    pub fn algorithm(&self) -> Algorithm {
        Algorithm::Ecdsa {
            curve: self.curve(),
        }
    }

    /// Get the [`EcdsaCurve`] for this key.
    pub fn curve(&self) -> EcdsaCurve {
        match self {
            Self::NistP256 { .. } => EcdsaCurve::NistP256,
            Self::NistP384 { .. } => EcdsaCurve::NistP384,
            Self::NistP521 { .. } => EcdsaCurve::NistP521,
        }
    }

    /// Get the bytes representing the public key.
    pub fn public_key_bytes(&self) -> &[u8] {
        match self {
            Self::NistP256 { public, .. } => public.as_ref(),
            Self::NistP384 { public, .. } => public.as_ref(),
            Self::NistP521 { public, .. } => public.as_ref(),
        }
    }

    /// Get the bytes representing the private key.
    pub fn private_key_bytes(&self) -> &[u8] {
        match self {
            Self::NistP256 { private, .. } => private.as_ref(),
            Self::NistP384 { private, .. } => private.as_ref(),
            Self::NistP521 { private, .. } => private.as_ref(),
        }
    }
}

impl ConstantTimeEq for EcdsaKeypair {
    fn ct_eq(&self, other: &Self) -> Choice {
        let public_eq =
            Choice::from((EcdsaPublicKey::from(self) == EcdsaPublicKey::from(other)) as u8);

        let private_key_a = match self {
            Self::NistP256 { private, .. } => private.as_slice(),
            Self::NistP384 { private, .. } => private.as_slice(),
            Self::NistP521 { private, .. } => private.as_slice(),
        };

        let private_key_b = match other {
            Self::NistP256 { private, .. } => private.as_slice(),
            Self::NistP384 { private, .. } => private.as_slice(),
            Self::NistP521 { private, .. } => private.as_slice(),
        };

        public_eq & private_key_a.ct_eq(private_key_b)
    }
}

impl Eq for EcdsaKeypair {}

impl PartialEq for EcdsaKeypair {
    fn eq(&self, other: &Self) -> bool {
        self.ct_eq(other).into()
    }
}

impl Decode for EcdsaKeypair {
    type Error = Error;

    fn decode(reader: &mut impl Reader) -> Result<Self> {
        match EcdsaPublicKey::decode(reader)? {
            EcdsaPublicKey::NistP256(public) => {
                let private = EcdsaPrivateKey::<32>::decode(reader)?;
                Ok(Self::NistP256 { public, private })
            }
            EcdsaPublicKey::NistP384(public) => {
                let private = EcdsaPrivateKey::<48>::decode(reader)?;
                Ok(Self::NistP384 { public, private })
            }
            EcdsaPublicKey::NistP521(public) => {
                let private = EcdsaPrivateKey::<66>::decode(reader)?;
                Ok(Self::NistP521 { public, private })
            }
        }
    }
}

impl Encode for EcdsaKeypair {
    fn encoded_len(&self) -> encoding::Result<usize> {
        let public_len = EcdsaPublicKey::from(self).encoded_len()?;

        let private_len = match self {
            Self::NistP256 { private, .. } => private.encoded_len()?,
            Self::NistP384 { private, .. } => private.encoded_len()?,
            Self::NistP521 { private, .. } => private.encoded_len()?,
        };

        [public_len, private_len].checked_sum()
    }

    fn encode(&self, writer: &mut impl Writer) -> encoding::Result<()> {
        EcdsaPublicKey::from(self).encode(writer)?;

        match self {
            Self::NistP256 { private, .. } => private.encode(writer)?,
            Self::NistP384 { private, .. } => private.encode(writer)?,
            Self::NistP521 { private, .. } => private.encode(writer)?,
        }

        Ok(())
    }
}

impl From<EcdsaKeypair> for EcdsaPublicKey {
    fn from(keypair: EcdsaKeypair) -> EcdsaPublicKey {
        EcdsaPublicKey::from(&keypair)
    }
}

impl From<&EcdsaKeypair> for EcdsaPublicKey {
    fn from(keypair: &EcdsaKeypair) -> EcdsaPublicKey {
        match keypair {
            EcdsaKeypair::NistP256 { public, .. } => EcdsaPublicKey::NistP256(*public),
            EcdsaKeypair::NistP384 { public, .. } => EcdsaPublicKey::NistP384(*public),
            EcdsaKeypair::NistP521 { public, .. } => EcdsaPublicKey::NistP521(*public),
        }
    }
}

/// Keyguard: scalar mpint shapes.
#[cfg(all(test, feature = "alloc"))]
mod tests {
    use super::EcdsaPrivateKey;
    use alloc::vec::Vec;
    use encoding::{Decode, Encode};

    /// Decodes a P-256 scalar from an SSH string holding `value`.
    fn decode(value: &[u8]) -> crate::Result<EcdsaPrivateKey<32>> {
        let mut input = Vec::from((value.len() as u32).to_be_bytes());
        input.extend_from_slice(value);
        let mut reader = input.as_slice();
        let key = EcdsaPrivateKey::<32>::decode(&mut reader)?;
        assert!(reader.is_empty());
        Ok(key)
    }

    fn padded(value: &[u8]) -> [u8; 32] {
        let mut bytes = [0u8; 32];
        bytes[32 - value.len()..].copy_from_slice(value);
        bytes
    }

    /// The SSH string of `key`'s scalar.
    fn encode(key: &EcdsaPrivateKey<32>) -> Vec<u8> {
        let mut encoded = Vec::new();
        key.encode(&mut encoded).unwrap();
        assert_eq!(key.encoded_len().unwrap(), encoded.len());
        encoded
    }

    #[test]
    fn decodes_canonical_short_scalars() {
        for value in [&[0x01][..], &[0x7f; 31], &[0x40; 2]] {
            assert_eq!(decode(value).unwrap().into_bytes(), padded(value));
        }
        // A sign byte in front of a set high bit.
        let sign_short = [&[0x00][..], &[0xff; 30]].concat();
        assert_eq!(
            decode(&sign_short).unwrap().into_bytes(),
            padded(&[0xff; 30])
        );
        assert_eq!(decode(&[0x00, 0x80]).unwrap().into_bytes(), padded(&[0x80]));
    }

    #[test]
    fn decodes_full_width_scalars() {
        // With superfluous leading zeros, as older versions of this crate
        // wrote them.
        for value in [[0x01; 32], [0x7f; 32], padded(&[0x01])] {
            assert_eq!(decode(&value).unwrap().into_bytes(), value);
        }
        let mut signed = Vec::from([0x00]);
        signed.extend_from_slice(&[0x80; 32]);
        assert_eq!(decode(&signed).unwrap().into_bytes(), [0x80; 32]);
    }

    #[test]
    fn rejects_non_canonical_or_out_of_range_lengths() {
        let unneeded_sign = [&[0x00][..], &[0x7f; 32]].concat();
        let short_unneeded_sign = [&[0x00][..], &[0x7f; 30]].concat();
        let sign_before_zero = [&[0x00, 0x00][..], &[0x80; 31]].concat();
        let nonzero_prefix = [&[0x01][..], &[0x80; 32]].concat();
        for value in [
            &[][..],
            // A superfluous zero, or a negative value, below full width.
            &[0x00],
            // Zero at full width: it would encode as an empty mpint.
            &[0x00; 32],
            &[0x00, 0x01],
            &[0x00, 0x7f],
            short_unneeded_sign.as_slice(),
            &[0x80; 31],
            // A negative value at full width.
            &[0x80; 32],
            &[0xff; 32],
            unneeded_sign.as_slice(),
            sign_before_zero.as_slice(),
            nonzero_prefix.as_slice(),
            &[0x01; 34],
        ] {
            assert!(decode(value).is_err(), "{value:02x?}");
        }
    }

    #[test]
    fn encodes_minimal_mpints() {
        let mut signed = Vec::from([0x00]);
        signed.extend_from_slice(&[0x80; 32]);
        let sign_short = [&[0x00][..], &[0xff; 30]].concat();
        for (input, mpint) in [
            // Superfluous zeros are dropped.
            (&padded(&[0x01])[..], &[0x01][..]),
            (&[0x00, 0x80], &[0x00, 0x80]),
            (&sign_short, &sign_short),
            (&[0x01; 32], &[0x01; 32]),
            // A sign byte is added.
            (&signed, &signed),
        ] {
            let encoded = encode(&decode(input).unwrap());
            assert_eq!(encoded[..4], (mpint.len() as u32).to_be_bytes());
            assert_eq!(encoded[4..], *mpint);
            let mut reader = encoded.as_slice();
            assert_eq!(
                EcdsaPrivateKey::<32>::decode(&mut reader)
                    .unwrap()
                    .into_bytes(),
                decode(input).unwrap().into_bytes(),
            );
        }
    }
}
