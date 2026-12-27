//! Private operations of RFC 9980 composite keys.
//!
//! rPGP parses ML-KEM + ECDH and ML-DSA + EdDSA keys and runs their public
//! operations. Their private ML-KEM decapsulation and ML-DSA signing cross
//! AWS-LC here, which also hashes the key combiner and unwraps the session
//! key. The classical halves use the curve crates of rPGP's classical keys:
//! x25519-dalek and ed25519-dalek, and cx448 for X448 and Ed448.
//!
//! rPGP still expands the 64-byte ML-KEM and 32-byte ML-DSA seeds with
//! RustCrypto when it parses an unprotected or unlocked secret key. That
//! expansion is never used for a private operation: AWS-LC expands the seed
//! again, and the result must match the certificate's public key.
//!
//! SLH-DSA keys verify only; this module does not sign with them.

use aws_lc_rs::{
    kem::{Ciphertext, DecapsulationKey, ML_KEM_768, ML_KEM_1024},
    key_wrap::{AES_256, AesKek, KeyWrap},
    signature::{KeyPair, ML_DSA_65_SIGNING, ML_DSA_87_SIGNING, PqdsaKeyPair},
};
use keyguard_crypto_sensitive::ml_kem::{
    ML_KEM_SEED_BYTES, ml_kem_768_key_pair_from_seed, ml_kem_1024_key_pair_from_seed,
};
use keyguard_crypto_sensitive::{DigestAlgorithm, DigestContext};
use pgp::{
    composed::PlainSessionKey,
    crypto::{hash::HashAlgorithm, public_key::PublicKeyAlgorithm, sym::SymmetricKeyAlgorithm},
    ser::Serialize,
    types::{
        DecryptionKey, EskType, Fingerprint, KeyDetails, KeyId, KeyVersion, Password, PkeskBytes,
        PlainSecretParams, PublicParams, SignatureBytes, SigningKey, Timestamp,
    },
};
use zeroize::Zeroizing;

use super::secret::{SecretKeyAdapterError, SecretPacketRef};
use crate::ml_dsa::{ML_DSA_65, ML_DSA_87};

/// RFC 9980 sections 5.3.1 and 6.2.1: digests of at least 256 bits.
const MIN_PQ_SIGNATURE_DIGEST_BYTES: usize = 32;

const KEY_SHARE_BYTES: usize = 32;
const X25519_BYTES: usize = 32;
const X448_BYTES: usize = 56;
const ED25519_SECRET_BYTES: usize = 32;
const ED448_SECRET_BYTES: usize = 57;
const ML_DSA_SEED_BYTES: usize = 32;
/// RFC 9980 section 4.2.1.
const COMBINER_DOMAIN: &[u8] = b"OpenPGPCompositeKDFv1";
#[allow(clippy::cast_possible_truncation)]
const COMBINER_DOMAIN_BYTES: u8 = COMBINER_DOMAIN.len() as u8;
const _: () = assert!(COMBINER_DOMAIN.len() <= u8::MAX as usize);

/// RFC 9980 sections 5.3.1 and 6.2.1: a PQ signature's hash.
pub(crate) fn pq_signature_hash_acceptable(hash: HashAlgorithm) -> bool {
    hash.digest_size()
        .is_some_and(|size| size >= MIN_PQ_SIGNATURE_DIGEST_BYTES)
}

/// Composite ML-DSA + EdDSA signature algorithms.
pub(crate) fn is_ml_dsa_algorithm(algorithm: PublicKeyAlgorithm) -> bool {
    matches!(
        algorithm,
        PublicKeyAlgorithm::MlDsa65Ed25519 | PublicKeyAlgorithm::MlDsa87Ed448
    )
}

/// Composite ML-KEM + ECDH encryption algorithms.
pub(crate) fn is_ml_kem_algorithm(algorithm: PublicKeyAlgorithm) -> bool {
    matches!(
        algorithm,
        PublicKeyAlgorithm::MlKem768X25519 | PublicKeyAlgorithm::MlKem1024X448
    )
}

/// Every RFC 9980 algorithm, including the verify-only SLH-DSA ones.
pub(crate) fn is_pq_algorithm(algorithm: PublicKeyAlgorithm) -> bool {
    algorithm.is_pqc()
}

/// RFC 9980 section 3.5: PQ algorithms need v6 keys, except that
/// ML-KEM-768+X25519 may also be a v4 encryption subkey.
pub(crate) fn pq_key_version_acceptable(
    algorithm: PublicKeyAlgorithm,
    version: KeyVersion,
) -> bool {
    match algorithm {
        PublicKeyAlgorithm::MlKem768X25519 => matches!(version, KeyVersion::V4 | KeyVersion::V6),
        algorithm if is_pq_algorithm(algorithm) => version == KeyVersion::V6,
        _ => true,
    }
}

/// Whether a composite ML-DSA signature, in its OpenPGP encoding, has a
/// canonical hint; signatures of other algorithms pass. FIPS 204 Algorithm 21
/// requires each polynomial's hint indices to strictly increase, but ml-dsa
/// 0.0.4, which verifies for rPGP, also accepts repeated ones, so one
/// signature would have several valid encodings.
pub(crate) fn ml_dsa_signature_canonical(algorithm: PublicKeyAlgorithm, signature: &[u8]) -> bool {
    // ECC signature, ML-DSA signature, hint indices (omega) and the number
    // of polynomials (k), per FIPS 204 table 1 and table 2.
    let (ecc_bytes, ml_dsa_bytes, omega, polynomials) = match algorithm {
        PublicKeyAlgorithm::MlDsa65Ed25519 => (64, ML_DSA_65.signature_bytes, 55, 6),
        PublicKeyAlgorithm::MlDsa87Ed448 => (114, ML_DSA_87.signature_bytes, 75, 8),
        _ => return true,
    };
    if signature.len() != ecc_bytes + ml_dsa_bytes {
        return false;
    }
    let (indices, ends) = signature[signature.len() - omega - polynomials..].split_at(omega);
    let mut start = 0;
    for &end in ends {
        let end = usize::from(end);
        if end < start
            || end > omega
            || indices[start..end]
                .windows(2)
                .any(|pair| pair[0] >= pair[1])
        {
            return false;
        }
        start = end;
    }
    indices[start..].iter().all(|&index| index == 0)
}

/// RFC 9980 section 7.2: a subkey binding signature over a PQ subkey made
/// with MD5, SHA-1 or RIPEMD-160 is invalid, whatever the primary key is.
pub(crate) fn pq_subkey_binding_hash_acceptable(
    subkey_algorithm: PublicKeyAlgorithm,
    hash: Option<HashAlgorithm>,
) -> bool {
    !is_pq_algorithm(subkey_algorithm)
        || !matches!(
            hash,
            None | Some(HashAlgorithm::Md5 | HashAlgorithm::Sha1 | HashAlgorithm::Ripemd160)
        )
}

/// RFC 9980 section 3.4 and RFC 7748: the ECDH half of a composite
/// recipient key must not be a low-order point. rPGP encapsulates to it
/// without this check. A scalar multiplication by a fixed clamped scalar
/// gives zero exactly for the low-order points, in any encoding.
pub(crate) fn ml_kem_ecdh_public_acceptable(params: &PublicParams) -> bool {
    match params {
        PublicParams::MlKem768X25519(params) => x25519_dalek::StaticSecret::from([9; X25519_BYTES])
            .diffie_hellman(&params.x25519_key)
            .was_contributory(),
        PublicParams::MlKem1024X448(params) => x448_key_share(
            &cx448::x448::Secret::from([9; X448_BYTES]),
            params.x448_key.as_bytes(),
        )
        .is_ok(),
        _ => true,
    }
}

/// rPGP signing/decryption-key adapter that routes ML-DSA signing and ML-KEM
/// decapsulation of RFC 9980 composite keys to AWS-LC.
#[derive(Clone, Copy, Debug)]
pub(crate) struct AwsLcPqSecretKey<'a> {
    packet: SecretPacketRef<'a>,
}

impl<'a> AwsLcPqSecretKey<'a> {
    pub(crate) fn new(packet: SecretPacketRef<'a>) -> Result<Self, SecretKeyAdapterError> {
        let algorithm = packet.algorithm();
        if !is_ml_dsa_algorithm(algorithm) && !is_ml_kem_algorithm(algorithm) {
            return Err(SecretKeyAdapterError::InvalidArgument);
        }
        // RFC 9980 section 3.5 limits v4 keys to ML-KEM-768+X25519, and RFC
        // 9580 section 10.1.5 requires a primary key that signs, so ML-KEM is
        // only ever a subkey.
        let ml_kem_primary =
            is_ml_kem_algorithm(algorithm) && matches!(packet, SecretPacketRef::Primary(_));
        if !pq_key_version_acceptable(algorithm, packet.version()) || ml_kem_primary {
            return Err(SecretKeyAdapterError::InvalidArgument);
        }
        Ok(Self { packet })
    }
}

impl KeyDetails for AwsLcPqSecretKey<'_> {
    fn version(&self) -> KeyVersion {
        self.packet.version()
    }

    fn legacy_key_id(&self) -> KeyId {
        self.packet.legacy_key_id()
    }

    fn fingerprint(&self) -> Fingerprint {
        self.packet.fingerprint()
    }

    fn algorithm(&self) -> PublicKeyAlgorithm {
        self.packet.algorithm()
    }

    fn created_at(&self) -> Timestamp {
        self.packet.created_at()
    }

    fn legacy_v3_expiration_days(&self) -> Option<u16> {
        self.packet.legacy_v3_expiration_days()
    }

    fn public_params(&self) -> &PublicParams {
        self.packet.public_params()
    }
}

impl SigningKey for AwsLcPqSecretKey<'_> {
    fn sign(
        &self,
        key_password: &Password,
        hash: HashAlgorithm,
        digest: &[u8],
    ) -> pgp::errors::Result<SignatureBytes> {
        if !is_ml_dsa_algorithm(self.packet.algorithm()) {
            return Err(crypto_error("RFC 9980 key cannot sign"));
        }
        if !pq_signature_hash_acceptable(hash) || hash.digest_size() != Some(digest.len()) {
            return Err(crypto_error(
                "RFC 9980 signatures need a digest of at least 256 bits",
            ));
        }
        self.packet.unlock(key_password, |public, private| {
            let public = public.to_bytes()?;
            let signature = match private {
                PlainSecretParams::MlDsa65Ed25519(key) => {
                    let (ed25519, seed) = key.as_bytes();
                    let (ed25519_public, ml_dsa_public) =
                        split_public_key(&public, ed25519_dalek::PUBLIC_KEY_LENGTH)?;
                    [
                        sign_ed25519(ed25519, ed25519_public, digest)?,
                        sign_ml_dsa(&ML_DSA_65_SIGNING, seed, ml_dsa_public, digest)?,
                    ]
                    .concat()
                }
                PlainSecretParams::MlDsa87Ed448(key) => {
                    let (ed448, seed) = key.as_bytes();
                    let (ed448_public, ml_dsa_public) =
                        split_public_key(&public, ED448_SECRET_BYTES)?;
                    [
                        sign_ed448(ed448, ed448_public, digest)?,
                        sign_ml_dsa(&ML_DSA_87_SIGNING, seed, ml_dsa_public, digest)?,
                    ]
                    .concat()
                }
                _ => return Err(crypto_error("inconsistent ML-DSA private parameters")),
            };
            Ok(SignatureBytes::Native(signature.into()))
        })?
    }

    fn hash_alg(&self) -> HashAlgorithm {
        self.packet.public_params().hash_alg()
    }
}

impl DecryptionKey for AwsLcPqSecretKey<'_> {
    fn decrypt(
        &self,
        key_password: &Password,
        values: &PkeskBytes,
        typ: EskType,
    ) -> pgp::errors::Result<pgp::errors::Result<PlainSessionKey>> {
        if !is_ml_kem_algorithm(self.packet.algorithm()) {
            return Ok(Err(crypto_error("RFC 9980 key cannot decrypt")));
        }
        self.packet.unlock(key_password, |public, private| {
            let public = public.to_bytes()?;
            let (key, sym_alg) = match (private, values) {
                (
                    PlainSecretParams::MlKem768X25519(key),
                    PkeskBytes::MlKem768X25519 {
                        ecdh_ciphertext,
                        ml_kem_ciphertext,
                        session_key,
                        sym_alg,
                    },
                ) => {
                    let (x25519, d, z) = key.as_bytes();
                    let key = decrypt_ml_kem(
                        MlKemSuite::MlKem768X25519,
                        &public,
                        &ml_kem_seed(d, z),
                        ecdh_ciphertext,
                        ml_kem_ciphertext.as_slice(),
                        session_key,
                        |ecdh_public| x25519_key_share(x25519, ecdh_public, ecdh_ciphertext),
                    )?;
                    (key, *sym_alg)
                }
                (
                    PlainSecretParams::MlKem1024X448(key),
                    PkeskBytes::MlKem1024X448 {
                        ecdh_ciphertext,
                        ml_kem_ciphertext,
                        session_key,
                        sym_alg,
                    },
                ) => {
                    let (x448, d, z) = key.as_bytes();
                    let ecdh_ciphertext = ecdh_ciphertext.as_bytes();
                    let key = decrypt_ml_kem(
                        MlKemSuite::MlKem1024X448,
                        &public,
                        &ml_kem_seed(d, z),
                        ecdh_ciphertext,
                        ml_kem_ciphertext.as_slice(),
                        session_key,
                        |ecdh_public| {
                            let secret = Zeroizing::new(cx448::x448::Secret::from(*x448));
                            if cx448::x448::PublicKey::from(&*secret).as_bytes().as_slice()
                                != ecdh_public
                            {
                                return Err(crypto_error(
                                    "X448 secret does not match its public key",
                                ));
                            }
                            Ok(Zeroizing::new(
                                x448_key_share(&secret, ecdh_ciphertext)?.to_vec(),
                            ))
                        },
                    )?;
                    (key, *sym_alg)
                }
                _ => return Err(crypto_error("inconsistent ML-KEM PKESK")),
            };
            plain_session_key(key, sym_alg, typ)
        })
    }
}

fn ml_kem_seed(d: &[u8; 32], z: &[u8; 32]) -> Zeroizing<[u8; ML_KEM_SEED_BYTES]> {
    let mut seed = Zeroizing::new([0_u8; ML_KEM_SEED_BYTES]);
    seed[..32].copy_from_slice(d);
    seed[32..].copy_from_slice(z);
    seed
}

fn crypto_error(message: &str) -> pgp::errors::Error {
    pgp::errors::Error::from(message.to_owned())
}

/// Splits a composite public key after its `classical_bytes`-byte half.
fn split_public_key(public: &[u8], classical_bytes: usize) -> pgp::errors::Result<(&[u8], &[u8])> {
    public
        .split_at_checked(classical_bytes)
        .ok_or_else(|| crypto_error("invalid RFC 9980 public key"))
}

/// The Ed25519 half of an ML-DSA-65+Ed25519 signature, RFC 9980 section
/// 5.2.2.
fn sign_ed25519(
    secret: &[u8; ED25519_SECRET_BYTES],
    public: &[u8],
    digest: &[u8],
) -> pgp::errors::Result<Vec<u8>> {
    use ed25519_dalek::Signer as _;

    let secret = ed25519_dalek::SigningKey::from_bytes(secret);
    if secret.verifying_key().as_bytes().as_slice() != public {
        return Err(crypto_error("Ed25519 secret does not match its public key"));
    }
    Ok(secret.sign(digest).to_bytes().to_vec())
}

/// The Ed448 half of an ML-DSA-87+Ed448 signature: PureEdDSA with an empty
/// context, RFC 9980 section 5.1.1.
fn sign_ed448(
    secret: &[u8; ED448_SECRET_BYTES],
    public: &[u8],
    digest: &[u8],
) -> pgp::errors::Result<Vec<u8>> {
    let secret = cx448::SigningKey::from(cx448::SecretKey::from_slice(secret));
    if secret.verifying_key().as_bytes().as_slice() != public {
        return Err(crypto_error("Ed448 secret does not match its public key"));
    }
    Ok(secret.sign_raw(digest).to_bytes().to_vec())
}

/// Hedged pure ML-DSA with an empty context, RFC 9980 section 5.2.2. The
/// key pair AWS-LC expands from `seed` must have the certificate's public key.
fn sign_ml_dsa(
    algorithm: &'static aws_lc_rs::signature::PqdsaSigningAlgorithm,
    seed: &[u8; ML_DSA_SEED_BYTES],
    public: &[u8],
    digest: &[u8],
) -> pgp::errors::Result<Vec<u8>> {
    let key_pair = PqdsaKeyPair::from_seed(algorithm, seed)
        .map_err(|_| crypto_error("AWS-LC rejected the ML-DSA seed"))?;
    if key_pair.public_key().as_ref() != public {
        return Err(crypto_error("ML-DSA seed does not match its public key"));
    }
    let mut signature = vec![0_u8; algorithm.signature_len()];
    let length = key_pair
        .sign(digest, &mut signature)
        .map_err(|_| crypto_error("AWS-LC ML-DSA signing failed"))?;
    if length != signature.len() {
        return Err(crypto_error("AWS-LC ML-DSA signature has the wrong size"));
    }
    Ok(signature)
}

#[derive(Clone, Copy)]
enum MlKemSuite {
    MlKem768X25519,
    MlKem1024X448,
}

impl MlKemSuite {
    fn algorithm(self) -> PublicKeyAlgorithm {
        match self {
            Self::MlKem768X25519 => PublicKeyAlgorithm::MlKem768X25519,
            Self::MlKem1024X448 => PublicKeyAlgorithm::MlKem1024X448,
        }
    }

    fn ecdh_bytes(self) -> usize {
        match self {
            Self::MlKem768X25519 => X25519_BYTES,
            Self::MlKem1024X448 => X448_BYTES,
        }
    }
}

/// AWS-LC decapsulations so far, per [`MlKemSuite`]. Tests run in parallel,
/// so a test can only rely on its own calls raising the count.
#[cfg(test)]
static AWS_LC_DECAPSULATIONS: [std::sync::atomic::AtomicUsize; 2] = [
    std::sync::atomic::AtomicUsize::new(0),
    std::sync::atomic::AtomicUsize::new(0),
];

/// How many times AWS-LC has decapsulated for `algorithm` in this process.
#[cfg(test)]
pub(crate) fn aws_lc_decapsulations(algorithm: PublicKeyAlgorithm) -> usize {
    [MlKemSuite::MlKem768X25519, MlKemSuite::MlKem1024X448]
        .into_iter()
        .find(|suite| suite.algorithm() == algorithm)
        .map_or(0, |suite| {
            AWS_LC_DECAPSULATIONS[suite as usize].load(std::sync::atomic::Ordering::SeqCst)
        })
}

/// RFC 9980 section 4.2.4, decryption with a composite ML-KEM key. `public`
/// is the certificate's ECDH public key followed by its ML-KEM encapsulation
/// key; `ecdh_key_share` checks the ECDH secret against the former and
/// returns the ECDH key share.
fn decrypt_ml_kem(
    suite: MlKemSuite,
    public: &[u8],
    seed: &[u8; ML_KEM_SEED_BYTES],
    ecdh_ciphertext: &[u8],
    ml_kem_ciphertext: &[u8],
    wrapped: &[u8],
    ecdh_key_share: impl FnOnce(&[u8]) -> pgp::errors::Result<Zeroizing<Vec<u8>>>,
) -> pgp::errors::Result<Zeroizing<Vec<u8>>> {
    let (ecdh_public, ml_kem_public) = split_public_key(public, suite.ecdh_bytes())?;
    let ecdh_key_share = ecdh_key_share(ecdh_public)?;
    let ml_kem_key_share = decapsulate(suite, seed, ml_kem_public, ml_kem_ciphertext)?;
    let kek = combine(
        &ml_kem_key_share,
        &ecdh_key_share,
        ecdh_ciphertext,
        ecdh_public,
        suite.algorithm(),
    )?;
    unwrap_session_key(&kek, wrapped)
}

/// X25519 with the sender's ephemeral key, once the secret matches the
/// certificate's `public` key.
fn x25519_key_share(
    secret: &[u8; X25519_BYTES],
    public: &[u8],
    ephemeral: &[u8; X25519_BYTES],
) -> pgp::errors::Result<Zeroizing<Vec<u8>>> {
    let secret = x25519_dalek::StaticSecret::from(*secret);
    if x25519_dalek::PublicKey::from(&secret).as_bytes().as_slice() != public {
        return Err(crypto_error("X25519 secret does not match its public key"));
    }
    let shared = secret.diffie_hellman(&x25519_dalek::PublicKey::from(*ephemeral));
    // RFC 7748 section 6.1: a low-order point gives the all-zero secret.
    if !shared.was_contributory() {
        return Err(crypto_error("X25519 ephemeral key has low order"));
    }
    Ok(Zeroizing::new(shared.as_bytes().to_vec()))
}

/// X448 with the sender's ephemeral key. cx448 rejects only the canonical
/// encodings of the low-order points, so a non-canonical one, such as p for
/// zero, must fail here: RFC 9980 section 3.4 forbids the zero point.
fn x448_key_share(
    secret: &cx448::x448::Secret,
    ephemeral: &[u8; X448_BYTES],
) -> pgp::errors::Result<Zeroizing<[u8; X448_BYTES]>> {
    let low_order = || crypto_error("X448 ephemeral key has low order");
    let ephemeral = cx448::x448::PublicKey::from_bytes(ephemeral).ok_or_else(low_order)?;
    let shared = Zeroizing::new(secret.as_diffie_hellman(&ephemeral).ok_or_else(low_order)?);
    let key_share = Zeroizing::new(*shared.as_bytes());
    let contributory = key_share.iter().fold(0_u8, |acc, byte| acc | byte) != 0;
    if !contributory {
        return Err(low_order());
    }
    Ok(key_share)
}

/// ML-KEM decapsulation in AWS-LC. The key pair AWS-LC expands from `seed`
/// must have the certificate's encapsulation key.
fn decapsulate(
    suite: MlKemSuite,
    seed: &[u8; ML_KEM_SEED_BYTES],
    public: &[u8],
    ciphertext: &[u8],
) -> pgp::errors::Result<Zeroizing<[u8; KEY_SHARE_BYTES]>> {
    let (key_pair, algorithm) = match suite {
        MlKemSuite::MlKem768X25519 => (ml_kem_768_key_pair_from_seed(seed), &ML_KEM_768),
        MlKemSuite::MlKem1024X448 => (ml_kem_1024_key_pair_from_seed(seed), &ML_KEM_1024),
    };
    let key_pair = key_pair.map_err(|_| crypto_error("AWS-LC rejected the ML-KEM seed"))?;
    if key_pair.public_key != public {
        return Err(crypto_error("ML-KEM seed does not match its public key"));
    }
    let secret = DecapsulationKey::new(algorithm, &key_pair.private_key)
        .map_err(|_| crypto_error("AWS-LC rejected the ML-KEM key"))?;
    let shared = secret
        .decapsulate(Ciphertext::from(ciphertext))
        .map_err(|_| crypto_error("AWS-LC ML-KEM decapsulation failed"))?;
    #[cfg(test)]
    AWS_LC_DECAPSULATIONS[suite as usize].fetch_add(1, std::sync::atomic::Ordering::SeqCst);
    let shared: [u8; KEY_SHARE_BYTES] = shared
        .as_ref()
        .try_into()
        .map_err(|_| crypto_error("ML-KEM key share has the wrong size"))?;
    Ok(Zeroizing::new(shared))
}

/// The key combiner of RFC 9980 section 4.2.1:
/// `SHA3-256(mlkemKeyShare || ecdhKeyShare || ecdhCipherText ||
/// ecdhPublicKey || algId || domSep || len(domSep))`.
fn combine(
    ml_kem_key_share: &[u8; KEY_SHARE_BYTES],
    ecdh_key_share: &[u8],
    ecdh_ciphertext: &[u8],
    ecdh_public: &[u8],
    algorithm: PublicKeyAlgorithm,
) -> pgp::errors::Result<Zeroizing<[u8; KEY_SHARE_BYTES]>> {
    // The sensitive context finalizes into the wiped buffer and cleanses its
    // own state; aws-lc-rs would return the key in a plain `Copy` digest.
    let failure = |_| crypto_error("SHA3-256 failed");
    let mut context = DigestContext::new(DigestAlgorithm::Sha3_256).map_err(failure)?;
    for input in [
        ml_kem_key_share.as_slice(),
        ecdh_key_share,
        ecdh_ciphertext,
        ecdh_public,
        &[u8::from(algorithm)],
        COMBINER_DOMAIN,
        &[COMBINER_DOMAIN_BYTES],
    ] {
        context.update(input).map_err(failure)?;
    }
    let mut kek = Zeroizing::new([0_u8; KEY_SHARE_BYTES]);
    context.finalize_into(kek.as_mut_slice()).map_err(failure)?;
    Ok(kek)
}

/// AES-256 key unwrap, RFC 3394, which fails on a wrong integrity check.
fn unwrap_session_key(
    kek: &[u8; KEY_SHARE_BYTES],
    wrapped: &[u8],
) -> pgp::errors::Result<Zeroizing<Vec<u8>>> {
    // A wrapped key is at least one 64-bit block after the integrity block.
    let length = wrapped
        .len()
        .checked_sub(8)
        .filter(|length| *length >= 8 && length % 8 == 0)
        .ok_or_else(|| crypto_error("invalid wrapped session key"))?;
    let kek = AesKek::new(&AES_256, kek).map_err(|_| crypto_error("invalid key wrap key"))?;
    let mut output = Zeroizing::new(vec![0_u8; length]);
    let unwrapped = kek
        .unwrap(wrapped, &mut output)
        .map_err(|_| crypto_error("session key unwrap failed"))?
        .len();
    if unwrapped != length {
        return Err(crypto_error("session key unwrap failed"));
    }
    Ok(output)
}

/// RFC 9980 section 4.3.1: a v3 PKESK carries the symmetric algorithm in
/// clear, it must be AES, and the session key must fit it; a v6 PKESK has none.
fn plain_session_key(
    key: Zeroizing<Vec<u8>>,
    sym_alg: Option<SymmetricKeyAlgorithm>,
    typ: EskType,
) -> pgp::errors::Result<PlainSessionKey> {
    match (typ, sym_alg) {
        (EskType::V3_4, Some(sym_alg)) => {
            if !matches!(
                sym_alg,
                SymmetricKeyAlgorithm::AES128
                    | SymmetricKeyAlgorithm::AES192
                    | SymmetricKeyAlgorithm::AES256
            ) || key.len() != sym_alg.key_size()
            {
                return Err(crypto_error("invalid ML-KEM v3 session key"));
            }
            Ok(PlainSessionKey::V3_4 {
                sym_alg,
                key: key.into(),
            })
        }
        (EskType::V6, None) => Ok(PlainSessionKey::V6 { key: key.into() }),
        _ => Err(crypto_error("inconsistent ML-KEM PKESK version")),
    }
}

#[cfg(test)]
mod tests {
    #![allow(clippy::unwrap_used)]

    use super::*;

    #[test]
    fn ml_dsa_hints_must_be_canonical() {
        // ML-DSA-65: hint indices for polynomial 0 then 1, then the six ends.
        let signature = |indices: &[u8], ends: [u8; 6]| {
            let mut signature = vec![0_u8; 64 + 3_309];
            let hint = signature.len() - 55 - 6;
            signature[hint..hint + indices.len()].copy_from_slice(indices);
            signature[hint + 55..].copy_from_slice(&ends);
            signature
        };
        let algorithm = PublicKeyAlgorithm::MlDsa65Ed25519;
        let canonical = |bytes: &[u8]| ml_dsa_signature_canonical(algorithm, bytes);
        assert!(canonical(&signature(&[3, 7, 2], [2, 3, 3, 3, 3, 3])));
        assert!(canonical(&signature(&[], [0; 6])));
        // A repeated, a decreasing, an out-of-range end and a stray index.
        assert!(!canonical(&signature(&[3, 3, 2], [2, 3, 3, 3, 3, 3])));
        assert!(!canonical(&signature(&[7, 3, 2], [2, 3, 3, 3, 3, 3])));
        assert!(!canonical(&signature(&[3, 7, 2], [2, 1, 3, 3, 3, 3])));
        assert!(!canonical(&signature(&[3, 7, 2], [2, 3, 3, 3, 3, 56])));
        assert!(!canonical(&signature(&[3, 7, 2, 9], [2, 3, 3, 3, 3, 3])));
        assert!(!canonical(&[0_u8; 64 + 3_308]));
        // Other algorithms are not ML-DSA encodings.
        assert!(ml_dsa_signature_canonical(PublicKeyAlgorithm::Ed25519, &[]));
    }

    #[test]
    fn only_ml_kem_768_x25519_may_be_a_v4_key() {
        for algorithm in [
            PublicKeyAlgorithm::MlDsa65Ed25519,
            PublicKeyAlgorithm::MlDsa87Ed448,
            PublicKeyAlgorithm::SlhDsaShake128s,
            PublicKeyAlgorithm::SlhDsaShake128f,
            PublicKeyAlgorithm::SlhDsaShake256s,
            PublicKeyAlgorithm::MlKem1024X448,
        ] {
            assert!(pq_key_version_acceptable(algorithm, KeyVersion::V6));
            assert!(!pq_key_version_acceptable(algorithm, KeyVersion::V4));
        }
        let ml_kem = PublicKeyAlgorithm::MlKem768X25519;
        assert!(pq_key_version_acceptable(ml_kem, KeyVersion::V4));
        assert!(pq_key_version_acceptable(ml_kem, KeyVersion::V6));
        assert!(!pq_key_version_acceptable(ml_kem, KeyVersion::V5));
        assert!(pq_key_version_acceptable(
            PublicKeyAlgorithm::Ed25519,
            KeyVersion::V4
        ));
    }

    #[test]
    fn x448_rejects_every_encoding_of_a_low_order_point() {
        let secret = cx448::x448::Secret::from([7_u8; X448_BYTES]);
        // p = 2^448 - 2^224 - 1, little-endian.
        let mut p = [0xff_u8; X448_BYTES];
        p[28] = 0xfe;
        let mut p_plus_one = [0_u8; X448_BYTES];
        p_plus_one[28..].fill(0xff);
        let mut one = [0_u8; X448_BYTES];
        one[0] = 1;
        let mut p_minus_one = p;
        p_minus_one[0] = 0xfe;
        for (label, point) in [
            ("0", [0_u8; X448_BYTES]),
            ("1", one),
            ("p - 1", p_minus_one),
            ("p", p),
            ("p + 1", p_plus_one),
        ] {
            assert!(x448_key_share(&secret, &point).is_err(), "{label}");
        }

        let peer = cx448::x448::Secret::from([9_u8; X448_BYTES]);
        let peer_public = *cx448::x448::PublicKey::from(&peer).as_bytes();
        assert!(x448_key_share(&secret, &peer_public).is_ok());
    }

    #[test]
    fn session_keys_follow_the_pkesk_version() {
        let key = |len: usize| Zeroizing::new(vec![7_u8; len]);
        for (sym_alg, len) in [
            (SymmetricKeyAlgorithm::AES128, 16),
            (SymmetricKeyAlgorithm::AES192, 24),
            (SymmetricKeyAlgorithm::AES256, 32),
        ] {
            assert!(plain_session_key(key(len), Some(sym_alg), EskType::V3_4).is_ok());
            assert!(plain_session_key(key(len + 8), Some(sym_alg), EskType::V3_4).is_err());
        }
        for sym_alg in [
            SymmetricKeyAlgorithm::Twofish,
            SymmetricKeyAlgorithm::Camellia256,
        ] {
            assert!(plain_session_key(key(32), Some(sym_alg), EskType::V3_4).is_err());
        }
        assert!(plain_session_key(key(32), None, EskType::V3_4).is_err());
        assert!(plain_session_key(key(32), None, EskType::V6).is_ok());
        assert!(
            plain_session_key(key(32), Some(SymmetricKeyAlgorithm::AES256), EskType::V6).is_err()
        );
    }

    #[test]
    fn wrapped_session_keys_need_whole_blocks() {
        let kek = [1_u8; KEY_SHARE_BYTES];
        let session_key = [7_u8; 32];
        let wrapped = pgp::crypto::aes_kw::wrap(&kek, &session_key).unwrap();
        assert_eq!(
            *unwrap_session_key(&kek, &wrapped).unwrap(),
            session_key.to_vec()
        );

        let error = |wrapped: &[u8]| unwrap_session_key(&kek, wrapped).unwrap_err().to_string();
        let mut longer = wrapped.clone();
        longer.push(0);
        for wrapped in [
            &[],
            &wrapped[..8],
            &wrapped[..15],
            &wrapped[..39],
            longer.as_slice(),
        ] {
            assert!(
                error(wrapped).contains("invalid wrapped session key"),
                "{}",
                wrapped.len()
            );
        }
        // Well-formed length, wrong integrity check.
        let mut damaged = wrapped.clone();
        damaged[0] ^= 1;
        for wrapped in [damaged.as_slice(), &wrapped[..32]] {
            assert!(error(wrapped).contains("session key unwrap failed"));
        }
    }
}
