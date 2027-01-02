//! SSH view of OpenPGP key material.
//!
//! An authentication key does the same job in both formats, and the key pairs
//! are the same: only their encodings differ. This module names the SSH key
//! type of a public key and takes the key pair out of an unlocked one. The
//! adapter encodes it.

use keyguard_crypto_sensitive::{
    RsaPrimeComponents, RsaPrivateComponents, check_rsa_private_key_support, complete_rsa_pkcs1_der,
};
use pgp::{
    crypto::{ecc_curve::ECCCurve, eddsa_legacy},
    types::{EcdsaPublicParams, EddsaLegacyPublicParams, PlainSecretParams, PublicParams},
};
use zeroize::Zeroizing;

use crate::{
    openpgp::packet::serialize_params,
    ssh_ecdsa::{Curve, Keypair},
};

use super::{keygrip::serialized_ecc_point, secret::rsa_public_components};

/// An SSH key type that OpenPGP keys can have.
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub(crate) enum SshKeyKind {
    Rsa,
    Ed25519,
    Ecdsa(Curve),
}

/// A private key for an SSH key, checked against its OpenPGP public key.
pub(crate) enum SshPrivateKey {
    /// PKCS#1 DER that AWS-LC has validated.
    Rsa(Zeroizing<Vec<u8>>),
    /// The seed.
    Ed25519(Zeroizing<[u8; 32]>),
    Ecdsa(Keypair),
}

/// The SSH type of a public key, or `None` when Keyguard's SSH keys do not
/// support it: Ed448, secp256k1, the Brainpool curves, DSA and the post-quantum
/// composites. An RSA key also needs a size that the signing backend accepts.
pub(crate) fn ssh_key_kind(params: &PublicParams) -> Option<SshKeyKind> {
    match params {
        PublicParams::RSA(_) => {
            let (modulus, public_exponent) = rsa_public_components(params).ok()?;
            check_rsa_private_key_support(&modulus, &public_exponent).ok()?;
            Some(SshKeyKind::Rsa)
        }
        PublicParams::Ed25519(_)
        | PublicParams::EdDSALegacy(EddsaLegacyPublicParams::Ed25519 { .. }) => {
            Some(SshKeyKind::Ed25519)
        }
        PublicParams::ECDSA(params) => ssh_curve(params).map(SshKeyKind::Ecdsa),
        _ => None,
    }
}

fn ssh_curve(params: &EcdsaPublicParams) -> Option<Curve> {
    match params.curve() {
        ECCCurve::P256 => Some(Curve::P256),
        ECCCurve::P384 => Some(Curve::P384),
        ECCCurve::P521 => Some(Curve::P521),
        _ => None,
    }
}

/// Copies the key pair of an unlocked key for an SSH encoder. Fails when the
/// two halves of the packet are not one key pair.
pub(in crate::openpgp) fn ssh_private_key(
    public: &PublicParams,
    private: &PlainSecretParams,
) -> pgp::errors::Result<SshPrivateKey> {
    match (public, private) {
        (PublicParams::RSA(_), PlainSecretParams::RSA(private)) => {
            let (modulus, public_exponent) = rsa_public_components(public)?;
            let (private_exponent, prime_p, prime_q, coefficient) = private.to_bytes();
            let components =
                RsaPrivateComponents::new(modulus, public_exponent, private_exponent, None);
            // OpenPGP's `u` is p^-1 mod q and PKCS#1's coefficient is
            // q^-1 mod p, so the factors change places.
            let primes = RsaPrimeComponents::new(prime_q, prime_p, coefficient);
            complete_rsa_pkcs1_der(&components, &primes)
                .map(SshPrivateKey::Rsa)
                .map_err(|_| "inconsistent RSA key pair".to_owned().into())
        }
        (PublicParams::Ed25519(public), PlainSecretParams::Ed25519(private)) => {
            ed25519_key(&public.key, private.as_bytes())
        }
        (
            PublicParams::EdDSALegacy(EddsaLegacyPublicParams::Ed25519 { key }),
            PlainSecretParams::EdDSALegacy(eddsa_legacy::SecretKey::Ed25519(private)),
        ) => ed25519_key(key, private.as_bytes()),
        (PublicParams::ECDSA(public), PlainSecretParams::ECDSA(private)) => {
            ecdsa_key(public, &Zeroizing::new(private.to_bytes()))
                .ok_or_else(|| "inconsistent ECDSA key pair".to_owned().into())
        }
        _ => Err("unsupported SSH private key".to_owned().into()),
    }
}

fn ed25519_key(
    public: &ed25519_dalek::VerifyingKey,
    seed: &[u8; 32],
) -> pgp::errors::Result<SshPrivateKey> {
    if ed25519_dalek::SigningKey::from_bytes(seed).verifying_key() != *public {
        return Err("inconsistent Ed25519 key pair".to_owned().into());
    }
    Ok(SshPrivateKey::Ed25519(Zeroizing::new(*seed)))
}

fn ecdsa_key(public: &EcdsaPublicParams, scalar: &[u8]) -> Option<SshPrivateKey> {
    let serialized = serialize_params(public)?;
    let point = serialized_ecc_point(&serialized)?;
    Keypair::from_scalar(ssh_curve(public)?, scalar, &[Some(point)])
        .ok()
        .map(SshPrivateKey::Ecdsa)
}
