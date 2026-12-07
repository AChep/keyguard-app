//! OpenSSH `ssh-mldsa44-ed25519`: the ML-DSA-44 and Ed25519 composite of
//! draft-ietf-sshm-composite-sigs-01, as OpenSSH's `ssh-mldsa-eddsa.c`
//! implements it.
//!
//! - Public key: `mldsa44_pk[1312] || ed25519_pk[32]`, one SSH string.
//! - Private key: `mldsa44_seed[32] || ed25519_seed[32]`, one SSH string after
//!   the public key in an openssh-key-v1 record. Keyguard does not support
//!   the PKCS#8 or SPKI forms RFC 10073 defines for this pairing.
//! - Signature: `mldsa44_sig[2420] || ed25519_sig[64]`, one SSH string after
//!   the algorithm name.
//!
//! Both halves sign `M' = "CompositeAlgorithmSignatures2025" ||
//! "COMPSIG-MLDSA44-Ed25519-SHA512" || len(ctx) || ctx || SHA-512(M)`, where
//! SSH uses the empty `ctx`. ML-DSA signs `M'` hedged with the label as its
//! FIPS 204 context; Ed25519 signs `M'` itself.

use aws_lc_rs::{
    digest::{SHA512, digest},
    rand::{SecureRandom, SystemRandom},
    signature::{Ed25519KeyPair, KeyPair as _},
};
use keyguard_crypto_sensitive::ml_dsa::{
    ML_DSA_44_PUBLIC_KEY_BYTES, ML_DSA_44_SEED_BYTES, ML_DSA_44_SIGNATURE_BYTES,
    ml_dsa_44_is_public_key, ml_dsa_44_public_key_from_seed, ml_dsa_44_sign,
};
use zeroize::Zeroizing;

use crate::{ed25519, primitives::PrimitiveError};

/// The SSH name of the key and of its signatures.
pub(crate) const ALGORITHM: &str = "ssh-mldsa44-ed25519";
/// Length of a public key.
pub(crate) const PUBLIC_KEY_BYTES: usize = ML_DSA_44_PUBLIC_KEY_BYTES + ED25519_BYTES;
/// Length of a private key: both seeds.
pub(crate) const PRIVATE_KEY_BYTES: usize = ML_DSA_44_SEED_BYTES + ED25519_BYTES;
/// Length of a signature.
pub(crate) const SIGNATURE_BYTES: usize = ML_DSA_44_SIGNATURE_BYTES + ED25519_SIGNATURE_BYTES;

const ED25519_BYTES: usize = 32;
const ED25519_SIGNATURE_BYTES: usize = 64;
const PREFIX: &[u8] = b"CompositeAlgorithmSignatures2025";
const LABEL: &[u8] = b"COMPSIG-MLDSA44-Ed25519-SHA512";

/// A key pair whose public key was derived from its seeds.
///
/// The seeds live on the heap and are filled in place, so moving the key pair
/// leaves no unwiped copies of them behind.
pub(crate) struct Keypair {
    ml_dsa_seed: Seed<ML_DSA_44_SEED_BYTES>,
    ed25519_seed: Seed<ED25519_BYTES>,
    public: Vec<u8>,
}

type Seed<const N: usize> = Box<Zeroizing<[u8; N]>>;

fn empty_seed<const N: usize>() -> Seed<N> {
    Box::new(Zeroizing::new([0_u8; N]))
}

impl Keypair {
    /// A key pair from fresh random seeds.
    pub(crate) fn generate() -> Result<Self, PrimitiveError> {
        let mut ml_dsa_seed = empty_seed::<ML_DSA_44_SEED_BYTES>();
        let mut ed25519_seed = empty_seed::<ED25519_BYTES>();
        let random = SystemRandom::new();
        random
            .fill(&mut ml_dsa_seed[..])
            .and_then(|()| random.fill(&mut ed25519_seed[..]))
            .map_err(|_| PrimitiveError::CryptoFailure)?;
        Self::from_seeds(ml_dsa_seed, ed25519_seed)
    }

    /// The key pair of a stored private key, which must match the stored
    /// public key.
    pub(crate) fn from_private_and_public(
        private: &[u8],
        public: &[u8],
    ) -> Result<Self, PrimitiveError> {
        if private.len() != PRIVATE_KEY_BYTES {
            return Err(PrimitiveError::InvalidArgument);
        }
        let (ml_dsa_private, ed25519_private) = private.split_at(ML_DSA_44_SEED_BYTES);
        let mut ml_dsa_seed = empty_seed::<ML_DSA_44_SEED_BYTES>();
        let mut ed25519_seed = empty_seed::<ED25519_BYTES>();
        ml_dsa_seed.copy_from_slice(ml_dsa_private);
        ed25519_seed.copy_from_slice(ed25519_private);
        let keypair = Self::from_seeds(ml_dsa_seed, ed25519_seed)?;
        if keypair.public != public {
            return Err(PrimitiveError::InvalidArgument);
        }
        Ok(keypair)
    }

    fn from_seeds(
        ml_dsa_seed: Seed<ML_DSA_44_SEED_BYTES>,
        ed25519_seed: Seed<ED25519_BYTES>,
    ) -> Result<Self, PrimitiveError> {
        let mut public = ml_dsa_44_public_key_from_seed(&ml_dsa_seed)
            .map_err(|_| PrimitiveError::CryptoFailure)?;
        public.extend_from_slice(ed25519_key_pair(&ed25519_seed)?.public_key().as_ref());
        if public.len() != PUBLIC_KEY_BYTES {
            return Err(PrimitiveError::CryptoFailure);
        }
        Ok(Self {
            ml_dsa_seed,
            ed25519_seed,
            public,
        })
    }

    pub(crate) fn public_key(&self) -> &[u8] {
        &self.public
    }

    /// The private key as OpenSSH stores it: both seeds.
    pub(crate) fn private_key(&self) -> Zeroizing<Vec<u8>> {
        let mut private = Zeroizing::new(Vec::with_capacity(PRIVATE_KEY_BYTES));
        private.extend_from_slice(&self.ml_dsa_seed[..]);
        private.extend_from_slice(&self.ed25519_seed[..]);
        private
    }

    /// The composite signature of `message`.
    pub(crate) fn sign(&self, message: &[u8]) -> Result<Vec<u8>, PrimitiveError> {
        let m_prime = m_prime(message);
        let mut signature = ml_dsa_44_sign(&self.ml_dsa_seed, &m_prime, LABEL)
            .map_err(|_| PrimitiveError::CryptoFailure)?;
        signature.extend_from_slice(
            ed25519_key_pair(&self.ed25519_seed)?
                .try_sign(&m_prime)
                .map_err(|_| PrimitiveError::CryptoFailure)?
                .as_ref(),
        );
        if signature.len() != SIGNATURE_BYTES {
            return Err(PrimitiveError::CryptoFailure);
        }
        Ok(signature)
    }
}

/// `true` if `signature` is a valid composite signature of `message` by
/// `public_key`: both halves must verify.
#[cfg(test)]
pub(crate) fn verify(public_key: &[u8], message: &[u8], signature: &[u8]) -> bool {
    use keyguard_crypto_sensitive::ml_dsa::ml_dsa_44_verify;

    let (Some((ml_dsa_public, ed25519_public)), Some((ml_dsa_signature, ed25519_signature))) = (
        public_key
            .split_at_checked(ML_DSA_44_PUBLIC_KEY_BYTES)
            .filter(|_| public_key.len() == PUBLIC_KEY_BYTES),
        signature
            .split_at_checked(ML_DSA_44_SIGNATURE_BYTES)
            .filter(|_| signature.len() == SIGNATURE_BYTES),
    ) else {
        return false;
    };
    let Ok(ed25519_public) = <&[u8; ED25519_BYTES]>::try_from(ed25519_public) else {
        return false;
    };
    let m_prime = m_prime(message);
    ml_dsa_44_verify(ml_dsa_public, &m_prime, LABEL, ml_dsa_signature)
        && ed25519::verify_strict(ed25519_public, &m_prime, ed25519_signature)
}

/// Whether `public_key` has the composite's length, an ML-DSA-44 half AWS-LC
/// loads, and an Ed25519 half that is a canonical point not of small order.
/// An AWS-LC failure is a [`PrimitiveError::CryptoFailure`], not an unusable
/// key.
pub(crate) fn is_usable_public_key(public_key: &[u8]) -> Result<bool, PrimitiveError> {
    let Some((ml_dsa_public, ed25519_public)) = public_key
        .split_at_checked(ML_DSA_44_PUBLIC_KEY_BYTES)
        .filter(|_| public_key.len() == PUBLIC_KEY_BYTES)
    else {
        return Ok(false);
    };
    let ml_dsa =
        ml_dsa_44_is_public_key(ml_dsa_public).map_err(|_| PrimitiveError::CryptoFailure)?;
    Ok(ml_dsa && ed25519::is_usable_public_key(ed25519_public))
}

fn ed25519_key_pair(seed: &[u8; ED25519_BYTES]) -> Result<Ed25519KeyPair, PrimitiveError> {
    Ed25519KeyPair::from_seed_unchecked(seed).map_err(|_| PrimitiveError::CryptoFailure)
}

/// `M'` of the composite with an empty context string.
fn m_prime(message: &[u8]) -> Vec<u8> {
    let hash = digest(&SHA512, message);
    let mut m_prime = Vec::with_capacity(PREFIX.len() + LABEL.len() + 1 + hash.as_ref().len());
    m_prime.extend_from_slice(PREFIX);
    m_prime.extend_from_slice(LABEL);
    m_prime.push(0);
    m_prime.extend_from_slice(hash.as_ref());
    m_prime
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_signature_verifies_with_both_halves_only() {
        let keypair = Keypair::generate().expect("key pair");
        assert_eq!(keypair.public_key().len(), PUBLIC_KEY_BYTES);
        assert_eq!(is_usable_public_key(keypair.public_key()), Ok(true));
        let signature = keypair.sign(b"message").expect("signature");
        assert!(verify(keypair.public_key(), b"message", &signature));
        assert!(!verify(keypair.public_key(), b"other", &signature));

        // Each half alone is load-bearing.
        for index in [0, ML_DSA_44_SIGNATURE_BYTES] {
            let mut tampered = signature.clone();
            tampered[index] ^= 1;
            assert!(!verify(keypair.public_key(), b"message", &tampered));
        }
        assert!(!verify(keypair.public_key(), b"message", &signature[1..]));
        assert!(!verify(&keypair.public_key()[1..], b"message", &signature));

        let restored =
            Keypair::from_private_and_public(&keypair.private_key(), keypair.public_key())
                .expect("restored key pair");
        assert_eq!(restored.public_key(), keypair.public_key());
        let other = Keypair::generate().expect("other key pair");
        assert!(
            Keypair::from_private_and_public(&keypair.private_key(), other.public_key()).is_err()
        );
        assert!(Keypair::from_private_and_public(&[0; 63], keypair.public_key()).is_err());
    }

    #[test]
    fn m_prime_follows_the_composite_layout() {
        let m_prime = m_prime(b"abc");
        assert_eq!(m_prime.len(), 32 + 30 + 1 + 64);
        assert!(
            m_prime
                .starts_with(b"CompositeAlgorithmSignatures2025COMPSIG-MLDSA44-Ed25519-SHA512\0")
        );
        assert_eq!(&m_prime[63..], digest(&SHA512, b"abc").as_ref());
    }
}

/// Interoperability with OpenSSH 10.6p1. The fixtures were made with
/// `ssh-keygen -t mldsa44-ed25519`; see the provenance record of the
/// vendored `ssh-key` fork that holds them.
#[cfg(test)]
mod openssh_tests {
    use std::process::Command;

    use prost::Message as _;
    use ssh_key::{
        Algorithm, Certificate, HashAlg, LineEnding, PrivateKey, PublicKey, Signature, SshSig,
        private::{KeypairData, OpaqueKeypair},
        public::OpaquePublicKey,
    };

    use super::*;
    use crate::{
        protocol::{
            PemInspectResult, SshCertificateDescription, SshKeyDescription, SshKeyMaterial,
            SshKeyType, SshPrivateKeyImportErrorReason, SshPrivateKeyImportResult,
            SshPublicKeyDecodeResult, SshSignature, pem_block, ssh_private_key_import_result,
        },
        ssh_certificates, ssh_import, ssh_keys,
    };

    const EXAMPLES: &str = concat!(
        env!("CARGO_MANIFEST_DIR"),
        "/../../../../../thirdParty/rust/ssh-key-0.6.7-keyguard/tests/examples"
    );
    /// `ssh-keygen -l` of `id_mldsa44_ed25519.pub`.
    const FINGERPRINT: &str = "SHA256:jQ0CfGMIfRZ2mMB+7+CZEfZZnopZsiB6MrXQk1quaF4";
    const ENCRYPTED_FINGERPRINT: &str = "SHA256:9gAvxcYJWSNKvyG1AJKUyp4wMDSPtukSCb3/hN6bLyw";
    const ENCRYPTED_PASSPHRASE: &[u8] = b"keyguard";

    fn example(name: &str) -> String {
        std::fs::read_to_string(format!("{EXAMPLES}/{name}")).expect("example file")
    }

    /// The public key line without its comment, as Keyguard stores it.
    fn public_line(name: &str) -> String {
        let text = example(name);
        let mut fields = text.split_whitespace();
        format!(
            "{} {}",
            fields.next().expect("algorithm"),
            fields.next().expect("key")
        )
    }

    fn public_blob(line: &str) -> Vec<u8> {
        PublicKey::from_openssh(line)
            .expect("public key")
            .to_bytes()
            .expect("public blob")
    }

    fn material(payload: Vec<u8>) -> SshKeyMaterial {
        SshKeyMaterial::decode(payload.as_slice()).expect("SSH key material")
    }

    fn describe(mut material: SshKeyMaterial) -> SshKeyDescription {
        let payload = ssh_keys::describe(
            SshKeyType::try_from(material.r#type).expect("SSH key type"),
            std::mem::take(&mut material.private_key),
            std::mem::take(&mut material.public_key),
        )
        .expect("SSH key description");
        SshKeyDescription::decode(payload.as_slice()).expect("description payload")
    }

    fn import(document: &str, passphrase: Option<&[u8]>) -> ssh_private_key_import_result::Result {
        let payload =
            ssh_import::import(document.as_bytes().to_vec(), passphrase.map(<[u8]>::to_vec))
                .expect("import result");
        SshPrivateKeyImportResult::decode(payload.as_slice())
            .expect("import payload")
            .result
            .expect("import outcome")
    }

    fn imported(document: &str, passphrase: Option<&[u8]>) -> SshKeyMaterial {
        match import(document, passphrase) {
            ssh_private_key_import_result::Result::Success(success) => {
                success.key_material.expect("key material")
            }
            other => panic!("expected an imported key, got {other:?}"),
        }
    }

    fn agent_sign(private_key_pem: &str, public_key: Option<&str>, data: &[u8]) -> SshSignature {
        let payload = ssh_keys::sign(
            private_key_pem.to_owned(),
            public_key.map(str::to_owned),
            data.to_vec(),
            0,
        )
        .expect("agent signature");
        SshSignature::decode(payload.as_slice()).expect("signature payload")
    }

    #[test]
    fn an_openssh_key_parses_describes_and_signs() {
        let private_key_pem = example("id_mldsa44_ed25519");
        let public_key = public_line("id_mldsa44_ed25519.pub");
        let parsed = material(
            ssh_keys::parse(private_key_pem.clone(), public_key.clone()).expect("parsed key"),
        );
        assert_eq!(parsed.r#type, SshKeyType::Mldsa44Ed25519 as i32);
        assert_eq!(parsed.public_key, public_blob(&public_key));

        let description = describe(parsed);
        assert_eq!(description.public_key_openssh, public_key);
        assert_eq!(description.public_fingerprint, FINGERPRINT);
        assert!(
            description
                .private_key_pem
                .starts_with("-----BEGIN OPENSSH PRIVATE KEY-----\n")
        );
        assert_eq!(
            ssh_keys::private_key_rsa_bits(
                PrivateKey::from_openssh(&private_key_pem)
                    .expect("private key")
                    .to_bytes()
                    .expect("private bytes")
                    .to_vec()
            ),
            0,
        );

        for supplied_public in [None, Some(public_key.as_str())] {
            let signature = agent_sign(&private_key_pem, supplied_public, b"agent data");
            assert_eq!(signature.algorithm, ALGORITHM);
            assert_eq!(signature.signature.len(), SIGNATURE_BYTES);
            let public = PublicKey::from_openssh(&public_key).expect("public key");
            assert!(verify(
                public.key_data().other().expect("opaque key").as_ref(),
                b"agent data",
                &signature.signature,
            ));
        }

        // Another key's public half is refused.
        let other = public_line("id_mldsa44_ed25519.aes256-ctr.enc.pub");
        assert_eq!(
            ssh_keys::parse(private_key_pem.clone(), other.clone()).err(),
            Some(PrimitiveError::InvalidArgument),
        );
        assert_eq!(
            ssh_keys::sign(private_key_pem, Some(other), b"data".to_vec(), 0).err(),
            Some(PrimitiveError::InvalidArgument),
        );
    }

    #[test]
    fn an_openssh_signature_verifies() {
        let public = PublicKey::from_openssh(&example("id_mldsa44_ed25519.pub")).expect("public");
        let sshsig = SshSig::from_pem(example("sshsig_mldsa44_ed25519")).expect("SSHSIG");
        assert_eq!(sshsig.algorithm().as_str(), ALGORITHM);
        assert_eq!(sshsig.public_key(), public.key_data());
        let message = example("sshsig_mldsa44_ed25519.message");
        let signed_data =
            SshSig::signed_data(sshsig.namespace(), sshsig.hash_alg(), message.as_bytes())
                .expect("signed data");
        let public = public.key_data().other().expect("opaque key").as_ref();
        assert!(verify(public, &signed_data, sshsig.signature_bytes()));
        assert!(!verify(public, b"other data", sshsig.signature_bytes()));
    }

    #[test]
    fn a_tampered_private_record_is_refused() {
        let private_key = PrivateKey::from_openssh(example("id_mldsa44_ed25519")).expect("key");
        let keypair = private_key.key_data().other().expect("opaque keypair");
        let algorithm = Algorithm::new(ALGORITHM).expect("algorithm");
        let mut wrong_public = keypair.public.as_ref().to_vec();
        wrong_public[0] ^= 1;
        let short_private = keypair.private.as_ref()[1..].to_vec();
        for (private, public) in [
            (keypair.private.as_ref().to_vec(), wrong_public),
            (short_private, keypair.public.as_ref().to_vec()),
        ] {
            let tampered = PrivateKey::new(
                KeypairData::Other(OpaqueKeypair::new(
                    private,
                    OpaquePublicKey::new(public.clone(), algorithm.clone()),
                )),
                "",
            )
            .expect("tampered key")
            .to_openssh(LineEnding::LF)
            .expect("tampered PEM");
            let public = PublicKey::new(
                ssh_key::public::KeyData::Other(OpaquePublicKey::new(public, algorithm.clone())),
                "",
            )
            .to_openssh()
            .expect("tampered public key");
            assert_eq!(
                ssh_keys::parse(tampered.to_string(), public).err(),
                Some(PrimitiveError::InvalidArgument),
            );
            assert_eq!(
                ssh_keys::sign(tampered.to_string(), None, b"data".to_vec(), 0).err(),
                Some(PrimitiveError::InvalidArgument),
            );
            assert!(matches!(
                import(&tampered, None),
                ssh_private_key_import_result::Result::Error(error)
                    if error.reason == SshPrivateKeyImportErrorReason::MalformedKey as i32,
            ));
            assert!(matches!(
                pem_payload(&tampered),
                Some(pem_block::Payload::Malformed(_))
            ));
        }
        assert!(matches!(
            pem_payload(&example("id_mldsa44_ed25519")),
            Some(pem_block::Payload::PrivateKey(_))
        ));
    }

    /// The payload PEM inspection reports for a single-block `document`.
    fn pem_payload(document: &str) -> Option<pem_block::Payload> {
        let payload = crate::pem::inspect(document.as_bytes().to_vec(), 0).expect("PEM inspection");
        let mut blocks = PemInspectResult::decode(payload.as_slice())
            .expect("PEM payload")
            .blocks;
        assert_eq!(blocks.len(), 1);
        blocks.remove(0).payload
    }

    #[test]
    fn openssh_keys_import_with_and_without_a_passphrase() {
        let plain = imported(&example("id_mldsa44_ed25519"), None);
        assert_eq!(plain.r#type, SshKeyType::Mldsa44Ed25519 as i32);
        assert_eq!(
            plain.public_key,
            public_blob(&example("id_mldsa44_ed25519.pub"))
        );
        assert_eq!(describe(plain).public_fingerprint, FINGERPRINT);

        let encrypted = example("id_mldsa44_ed25519.aes256-ctr.enc");
        assert!(matches!(
            import(&encrypted, None),
            ssh_private_key_import_result::Result::NeedsPassphrase(prompt)
                if prompt.format_label == "OpenSSH",
        ));
        assert!(matches!(
            import(&encrypted, Some(b"wrong")),
            ssh_private_key_import_result::Result::Error(error)
                if error.reason == SshPrivateKeyImportErrorReason::InvalidPassphrase as i32,
        ));
        let decrypted = imported(&encrypted, Some(ENCRYPTED_PASSPHRASE));
        assert_eq!(decrypted.r#type, SshKeyType::Mldsa44Ed25519 as i32);
        assert_eq!(
            decrypted.public_key,
            public_blob(&example("id_mldsa44_ed25519.aes256-ctr.enc.pub")),
        );
        // The import stores an unencrypted openssh-key-v1 record.
        let description = describe(decrypted);
        assert_eq!(description.public_fingerprint, ENCRYPTED_FINGERPRINT);
        let stored = PrivateKey::from_openssh(&description.private_key_pem).expect("stored key");
        assert!(!stored.is_encrypted());
        assert_eq!(stored.comment(), "");
    }

    #[test]
    fn cxf_and_spki_forms_of_a_composite_key_are_unsupported() {
        let public_key = public_line("id_mldsa44_ed25519.pub");
        assert_eq!(
            ssh_keys::export_cxf(example("id_mldsa44_ed25519"), public_key.clone()).err(),
            Some(PrimitiveError::InvalidArgument),
        );
        assert_eq!(
            ssh_keys::public_key_decode(public_key)
                .map(|payload| SshPublicKeyDecodeResult::decode(payload.as_slice()).is_ok())
                .err(),
            Some(PrimitiveError::InvalidArgument),
        );
    }

    #[test]
    fn an_openssh_certificate_is_described() {
        let payload = ssh_certificates::describe(
            example("id_mldsa44_ed25519-cert.pub"),
            Some(example("id_mldsa44_ed25519.pub")),
        )
        .expect("certificate description");
        let description =
            SshCertificateDescription::decode(payload.as_slice()).expect("description payload");
        assert_eq!(description.key_id, "keyguard-mldsa44-ed25519-user");
        assert_eq!(description.serial, 7);
        assert_eq!(description.principals, ["test-user"]);
        // `ssh-keygen -L` prints the same CA fingerprint.
        assert_eq!(
            description.ca_fingerprint,
            "SHA256:ZPmYCF4rwN8emMFyy9IrhQCvcokSTsAF72UXWtApxJw"
        );
        assert!(description.public_key_matches);
    }

    #[test]
    fn a_certificate_over_a_malformed_composite_key_does_not_match() {
        let certificate = Certificate::from_openssh(example("id_mldsa44_ed25519-cert.pub").trim())
            .expect("certificate");
        let blob = certificate.to_bytes().expect("certificate blob");
        let public = certificate
            .public_key()
            .other()
            .expect("opaque key")
            .as_ref()
            .to_vec();
        let mut small_order = public.clone();
        small_order[ML_DSA_44_PUBLIC_KEY_BYTES..].copy_from_slice(&IDENTITY);
        for malformed in [public[..public.len() - 1].to_vec(), small_order] {
            // The same malformed key in the certificate and as the item key.
            // The CA signature is not verified, so the edited blob still parses.
            // The blob starts with the algorithm, the nonce and the key.
            let [algorithm, nonce, key] = ssh_strings(&blob);
            let rest = &blob[12 + algorithm.len() + nonce.len() + key.len()..];
            let mut edited = Vec::new();
            for field in [algorithm, nonce, &malformed] {
                edited
                    .extend_from_slice(&u32::try_from(field.len()).expect("length").to_be_bytes());
                edited.extend_from_slice(field);
            }
            edited.extend_from_slice(rest);
            let edited = Certificate::from_bytes(&edited)
                .expect("edited certificate")
                .to_openssh()
                .expect("certificate line");
            let algorithm = Algorithm::new(ALGORITHM).expect("algorithm");
            let key = PublicKey::new(
                ssh_key::public::KeyData::Other(OpaquePublicKey::new(malformed, algorithm)),
                "",
            )
            .to_openssh()
            .expect("public key line");

            let payload =
                ssh_certificates::describe(edited, Some(key)).expect("certificate description");
            let description =
                SshCertificateDescription::decode(payload.as_slice()).expect("description payload");
            assert!(!description.public_key_matches);
        }
    }

    #[test]
    fn a_certificate_with_a_truncated_composite_signature_is_refused() {
        let certificate = Certificate::from_openssh(example("id_mldsa44_ed25519-cert.pub").trim())
            .expect("certificate");
        let blob = certificate.to_bytes().expect("certificate blob");
        let signature = certificate.signature().as_bytes();
        assert_eq!(signature.len(), SIGNATURE_BYTES);
        // The blob ends with the signature: one SSH string holding the
        // algorithm and the signature bytes as two more SSH strings.
        let tail = 4 + 4 + ALGORITHM.len() + 4 + signature.len();
        let truncated = &signature[..signature.len() - 1];
        let mut edited = blob[..blob.len() - tail].to_vec();
        let outer = 4 + ALGORITHM.len() + 4 + truncated.len();
        edited.extend_from_slice(&u32::try_from(outer).expect("length").to_be_bytes());
        for field in [ALGORITHM.as_bytes(), truncated] {
            edited.extend_from_slice(&u32::try_from(field.len()).expect("length").to_be_bytes());
            edited.extend_from_slice(field);
        }
        // `ssh-key` takes any non-empty composite signature.
        let edited = Certificate::from_bytes(&edited)
            .expect("edited certificate")
            .to_openssh()
            .expect("certificate line");

        assert_eq!(
            ssh_certificates::describe(edited, Some(example("id_mldsa44_ed25519.pub"))).err(),
            Some(PrimitiveError::InvalidArgument),
        );
    }

    /// The small-order Ed25519 identity point.
    const IDENTITY: [u8; 32] = {
        let mut point = [0; 32];
        point[0] = 1;
        point
    };

    /// The first `N` SSH strings of `bytes`.
    fn ssh_strings<const N: usize>(mut bytes: &[u8]) -> [&[u8]; N] {
        std::array::from_fn(|_| {
            let (length, rest) = bytes.split_at(4);
            let length = u32::from_be_bytes(length.try_into().expect("length"));
            let (field, rest) = rest.split_at(usize::try_from(length).expect("length"));
            bytes = rest;
            field
        })
    }

    #[test]
    fn a_generated_key_round_trips() {
        let generated =
            material(ssh_keys::generate(SshKeyType::Mldsa44Ed25519, 0).expect("generated key"));
        assert_eq!(generated.r#type, SshKeyType::Mldsa44Ed25519 as i32);
        assert_eq!(
            ssh_keys::generate(SshKeyType::Mldsa44Ed25519, 2048).err(),
            Some(PrimitiveError::InvalidArgument),
        );
        let description = describe(generated);
        let reparsed = material(
            ssh_keys::parse(
                description.private_key_pem.clone(),
                description.public_key_openssh.clone(),
            )
            .expect("reparsed key"),
        );
        assert_eq!(reparsed.r#type, SshKeyType::Mldsa44Ed25519 as i32);
        let signature = agent_sign(&description.private_key_pem, None, b"data");
        assert!(verify(
            &reparsed.public_key[4 + ALGORITHM.len() + 4..],
            b"data",
            &signature.signature,
        ));
    }

    /// Whether the local OpenSSH knows the composite; older OpenSSH releases
    /// and machines without OpenSSH skip the cross-checks.
    fn openssh_supports_composite() -> bool {
        Command::new("ssh")
            .args(["-Q", "key"])
            .output()
            .is_ok_and(|output| {
                output.status.success()
                    && String::from_utf8_lossy(&output.stdout)
                        .lines()
                        .any(|line| line.trim() == ALGORITHM)
            })
    }

    #[test]
    fn ssh_keygen_accepts_generated_keys_and_signatures() {
        if !openssh_supports_composite() {
            eprintln!("OpenSSH without {ALGORITHM}; skipping");
            return;
        }
        let directory = tempfile::tempdir().expect("temporary directory");
        let description = describe(material(
            ssh_keys::generate(SshKeyType::Mldsa44Ed25519, 0).expect("generated key"),
        ));

        // OpenSSH reads the stored private key and derives the same public key.
        let key_path = directory.path().join("id");
        std::fs::write(&key_path, &description.private_key_pem).expect("key file");
        #[cfg(unix)]
        {
            use std::os::unix::fs::PermissionsExt as _;
            std::fs::set_permissions(&key_path, std::fs::Permissions::from_mode(0o600))
                .expect("key permissions");
        }
        let derived = Command::new("ssh-keygen")
            .arg("-y")
            .arg("-f")
            .arg(&key_path)
            .output()
            .expect("ssh-keygen -y");
        assert!(derived.status.success(), "{derived:?}");
        assert_eq!(
            String::from_utf8(derived.stdout).expect("UTF-8").trim(),
            description.public_key_openssh,
        );

        // OpenSSH verifies an SSHSIG made of an agent signature.
        let message = b"keyguard ssh-mldsa44-ed25519 signed message\n";
        let namespace = "file";
        let signed_data =
            SshSig::signed_data(namespace, HashAlg::Sha512, message).expect("signed data");
        let signature = agent_sign(&description.private_key_pem, None, &signed_data);
        let public = PublicKey::from_openssh(&description.public_key_openssh).expect("public");
        let sshsig = SshSig::new(
            public.key_data().clone(),
            namespace,
            HashAlg::Sha512,
            Signature::new(
                Algorithm::new(ALGORITHM).expect("algorithm"),
                signature.signature,
            )
            .expect("signature"),
        )
        .expect("SSHSIG")
        .to_pem(LineEnding::LF)
        .expect("SSHSIG PEM");
        let signature_path = directory.path().join("message.sig");
        let signers_path = directory.path().join("allowed_signers");
        std::fs::write(&signature_path, sshsig).expect("signature file");
        std::fs::write(
            &signers_path,
            format!("signer {}\n", description.public_key_openssh),
        )
        .expect("allowed signers");
        let verify = |message: &[u8]| {
            let mut child = Command::new("ssh-keygen")
                .args(["-Y", "verify", "-I", "signer", "-n", namespace, "-f"])
                .arg(&signers_path)
                .arg("-s")
                .arg(&signature_path)
                .stdin(std::process::Stdio::piped())
                .stdout(std::process::Stdio::null())
                .stderr(std::process::Stdio::null())
                .spawn()
                .expect("ssh-keygen -Y verify");
            std::io::Write::write_all(&mut child.stdin.take().expect("stdin"), message)
                .expect("message");
            child.wait().expect("ssh-keygen exit").success()
        };
        assert!(verify(message));
        assert!(!verify(b"another message\n"));
    }
}
