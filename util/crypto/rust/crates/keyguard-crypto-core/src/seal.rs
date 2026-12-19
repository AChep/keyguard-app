//! Sealing to a public key with X25519 and ML-KEM-1024 together, and opening.
//!
//! A public sealing key is `X || M`: an X25519 public key and an ML-KEM-1024
//! encapsulation key. `Seal(X || M, label, context, plaintext)`:
//!
//! 1. an ephemeral X25519 key pair `e`, `E`; `sx` = X25519(e, X), refused if
//!    all zeros;
//! 2. `(C, sm)` = ML-KEM-1024.Encaps(M);
//! 3. `k` = `KDF(sm || sx, "seal", H("seal/keys", E || C || X || M) || label
//!    || 0x00 || context, 32)`;
//! 4. `E || C || XChaCha20-Poly1305(k, 24 zero bytes, label || 0x00 ||
//!    context, plaintext)`.
//!
//! `label` is the full label of the use, which starts with the caller's
//! prefix; `"seal"` and `"seal/keys"` are joined to that prefix (see
//! [`crate::labeled`]). Both shared
//! secrets and `k` stay here in zeroizing buffers. Opening derives `X` from
//! the X25519 private key and `M` from the decapsulation key, so a seal opens
//! only under the key it was made for; anything wrong with what was sealed is
//! a failed tag.

use aws_lc_rs::rand::{SecureRandom, SystemRandom};
use x25519_dalek::{PublicKey, StaticSecret};
use zeroize::Zeroizing;

use crate::{
    labeled, ml_kem,
    primitives::{self, PrimitiveError},
    x25519,
    xchacha20_poly1305::{self, NONCE_BYTES, TAG_BYTES},
};

/// Length of a public sealing key, `X || M`.
pub(crate) const PUBLIC_KEY_BYTES: usize = x25519::KEY_BYTES + ml_kem::PUBLIC_KEY_BYTES;
/// What a seal adds to its plaintext: `E`, `C` and the tag.
pub(crate) const OVERHEAD_BYTES: usize = x25519::KEY_BYTES + ml_kem::CIPHERTEXT_BYTES + TAG_BYTES;
/// The largest plaintext.
pub(crate) const MAX_PLAINTEXT_BYTES: usize = xchacha20_poly1305::MAX_PLAINTEXT_BYTES;

/// What a seal is bound to besides its keys: the fixed labels under the
/// caller's prefix, and the checked label and context of the use.
struct Binding<'a> {
    seal: Vec<u8>,
    keys: Vec<u8>,
    label: &'a [u8],
    context: &'a [u8],
}

/// The public values that `k` binds: `E`, `C`, `X` and `M`.
struct Transcript<'a> {
    ephemeral: &'a [u8; x25519::KEY_BYTES],
    ciphertext: &'a [u8],
    x25519_public: &'a [u8; x25519::KEY_BYTES],
    ml_kem_public: &'a [u8],
}

impl<'a> Binding<'a> {
    /// Checks the labels and the context. The label of the use must start
    /// with the prefix, so that a build's seals all live under its prefix.
    fn new(prefix: &[u8], label: &'a [u8], context: &'a [u8]) -> Result<Self, PrimitiveError> {
        let binding = Self {
            seal: labeled::join(prefix, "seal")?,
            keys: labeled::join(prefix, "seal/keys")?,
            label,
            context,
        };
        labeled::check(label)?;
        if label.len() <= prefix.len() || !label.starts_with(prefix) {
            return Err(PrimitiveError::InvalidArgument);
        }
        labeled::check_context(context)?;
        Ok(binding)
    }

    /// The key `k` of a seal.
    fn key(
        &self,
        sm: &[u8; ml_kem::SHARED_SECRET_BYTES],
        sx: &[u8; x25519::KEY_BYTES],
        transcript: &Transcript<'_>,
    ) -> Result<Zeroizing<[u8; 32]>, PrimitiveError> {
        let mut ikm = Zeroizing::new([0_u8; ml_kem::SHARED_SECRET_BYTES + x25519::KEY_BYTES]);
        ikm[..ml_kem::SHARED_SECRET_BYTES].copy_from_slice(sm);
        ikm[ml_kem::SHARED_SECRET_BYTES..].copy_from_slice(sx);
        let keys = labeled::hash(
            &self.keys,
            &[
                transcript.ephemeral,
                transcript.ciphertext,
                transcript.x25519_public,
                transcript.ml_kem_public,
            ],
        )?;
        labeled::kdf32(
            ikm.as_slice(),
            &self.seal,
            &[&keys, self.label, &[0], self.context],
        )
    }

    /// The associated data, `label || 0x00 || context`.
    fn associated_data(&self) -> Vec<u8> {
        labeled::associated_data(self.label, self.context)
    }
}

/// The `x25519_ml_kem_seal` operation: `E || C || ciphertext || tag`.
pub(crate) fn seal(
    prefix: &[u8],
    label: &[u8],
    context: &[u8],
    public_key: &[u8],
    plaintext: Vec<u8>,
) -> Result<Vec<u8>, PrimitiveError> {
    let plaintext = Zeroizing::new(plaintext);
    let binding = Binding::new(prefix, label, context)?;
    if plaintext.len() > MAX_PLAINTEXT_BYTES {
        return Err(PrimitiveError::ResourceLimit);
    }
    if public_key.len() != PUBLIC_KEY_BYTES {
        return Err(PrimitiveError::InvalidArgument);
    }
    let (x25519_public, ml_kem_public) = public_key.split_at(x25519::KEY_BYTES);
    let x25519_public: [u8; x25519::KEY_BYTES] = x25519_public
        .try_into()
        .map_err(|_| PrimitiveError::Internal)?;
    // The receiver hashes the X it derives from its private key, which is
    // canonical, so a seal to other bytes for the same key would never open.
    if !x25519::is_usable_public_key(&x25519_public) {
        return Err(PrimitiveError::InvalidArgument);
    }

    let mut scalar = Zeroizing::new([0_u8; x25519::KEY_BYTES]);
    SystemRandom::new()
        .fill(scalar.as_mut())
        .map_err(|_| PrimitiveError::CryptoFailure)?;
    let ephemeral = StaticSecret::from(*scalar);
    let ephemeral_public = PublicKey::from(&ephemeral);
    let sx = ephemeral.diffie_hellman(&PublicKey::from(x25519_public));
    if !sx.was_contributory() {
        return Err(PrimitiveError::InvalidArgument);
    }
    let (ciphertext, sm) = ml_kem::encapsulate(ml_kem_public)?;
    let key = binding.key(
        &sm,
        sx.as_bytes(),
        &Transcript {
            ephemeral: ephemeral_public.as_bytes(),
            ciphertext: &ciphertext,
            x25519_public: &x25519_public,
            ml_kem_public,
        },
    )?;

    let mut sealed = Zeroizing::new(Vec::with_capacity(OVERHEAD_BYTES + plaintext.len()));
    sealed.extend_from_slice(ephemeral_public.as_bytes());
    sealed.extend_from_slice(&ciphertext);
    let mut body = Zeroizing::new(Vec::with_capacity(plaintext.len() + TAG_BYTES));
    body.extend_from_slice(&plaintext);
    xchacha20_poly1305::seal_in_place(
        &key,
        &[0; NONCE_BYTES],
        &binding.associated_data(),
        &mut body,
    )?;
    sealed.extend_from_slice(&body);
    Ok(std::mem::take(&mut *sealed))
}

/// The `x25519_ml_kem_open` operation: the plaintext.
pub(crate) fn open(
    prefix: &[u8],
    label: &[u8],
    context: &[u8],
    x25519_private_key: Vec<u8>,
    ml_kem_private_key: Vec<u8>,
    sealed: &[u8],
) -> Result<Vec<u8>, PrimitiveError> {
    // The dispatcher moves the secrets out of the protobuf request, so the
    // locals must own them under a zeroizing guard before any early return.
    let x25519_private_key = Zeroizing::new(x25519_private_key);
    let ml_kem_private_key = Zeroizing::new(ml_kem_private_key);
    let binding = Binding::new(prefix, label, context)?;
    let scalar = primitives::fixed::<{ x25519::KEY_BYTES }>(&x25519_private_key)?;
    let ml_kem_private_key =
        primitives::fixed::<{ ml_kem::PRIVATE_KEY_BYTES }>(&ml_kem_private_key)?;
    if sealed.len() > OVERHEAD_BYTES + MAX_PLAINTEXT_BYTES {
        return Err(PrimitiveError::ResourceLimit);
    }
    if sealed.len() < OVERHEAD_BYTES {
        return Err(PrimitiveError::AuthenticationFailed);
    }
    let (ephemeral_public, rest) = sealed.split_at(x25519::KEY_BYTES);
    let (ciphertext, body) = rest.split_at(ml_kem::CIPHERTEXT_BYTES);
    let ephemeral_public: [u8; x25519::KEY_BYTES] = ephemeral_public
        .try_into()
        .map_err(|_| PrimitiveError::Internal)?;

    let secret = StaticSecret::from(*scalar);
    let x25519_public = PublicKey::from(&secret);
    let sx = secret.diffie_hellman(&PublicKey::from(ephemeral_public));
    if !sx.was_contributory() {
        return Err(PrimitiveError::AuthenticationFailed);
    }
    let sm = ml_kem::decapsulate_with(ml_kem_private_key, ciphertext)?;
    let key = binding.key(
        &sm,
        sx.as_bytes(),
        &Transcript {
            ephemeral: &ephemeral_public,
            ciphertext,
            x25519_public: x25519_public.as_bytes(),
            ml_kem_public: ml_kem::public_key_of(ml_kem_private_key),
        },
    )?;
    let mut plaintext = Zeroizing::new(body.to_vec());
    xchacha20_poly1305::open_in_place(
        &key,
        &[0; NONCE_BYTES],
        &binding.associated_data(),
        &mut plaintext,
    )?;
    Ok(std::mem::take(&mut *plaintext))
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::{
        protocol::{
            self, MlKemKeyGenerateResult, NativeErrorCode, X25519MlKemOpenRequest,
            X25519MlKemSealRequest, native_request,
        },
        test_support::{HkdfLength, bytes_value, fixture, invoke, invoke_counting_erasure, status},
    };
    use aws_lc_rs::{
        digest, hkdf,
        kem::{DecapsulationKey, EncapsulationKey, ML_KEM_1024},
    };
    use prost::Message;

    const PREFIX: &[u8] = b"kg-test/v1/";
    const LABEL: &[u8] = b"kg-test/v1/keybox";
    const CONTEXT: &[u8] = b"account and person";

    struct Receiver {
        x25519_private: [u8; 32],
        ml_kem_private: Vec<u8>,
        public_key: Vec<u8>,
    }

    fn new_receiver() -> Receiver {
        let mut x25519_private = [0_u8; 32];
        SystemRandom::new()
            .fill(&mut x25519_private)
            .expect("random");
        let pair =
            MlKemKeyGenerateResult::decode(ml_kem::key_generate().expect("generate").as_slice())
                .expect("pair");
        let x25519_public = PublicKey::from(&StaticSecret::from(x25519_private));
        Receiver {
            x25519_private,
            ml_kem_private: pair.private_key.clone(),
            public_key: [x25519_public.as_bytes().as_slice(), &pair.public_key].concat(),
        }
    }

    /// `k` composed by hand from AWS-LC's SHA-256 and HKDF.
    fn hand_key(sm: &[u8], sx: &[u8], e: &[u8], c: &[u8], x: &[u8], m: &[u8]) -> [u8; 32] {
        let keys = digest::digest(
            &digest::SHA256,
            &[b"kg-test/v1/seal/keys\0".as_slice(), e, c, x, m].concat(),
        );
        let mut key = [0_u8; 32];
        hkdf::Salt::new(hkdf::HKDF_SHA256, &[])
            .extract(&[sm, sx].concat())
            .expand(
                &[
                    b"kg-test/v1/seal\0".as_slice(),
                    keys.as_ref(),
                    LABEL,
                    &[0],
                    CONTEXT,
                ],
                HkdfLength(32),
            )
            .expect("expand")
            .fill(&mut key)
            .expect("fill");
        key
    }

    fn aad() -> Vec<u8> {
        [LABEL, &[0], CONTEXT].concat()
    }

    #[test]
    fn a_seal_opens_by_hand() {
        let receiver = new_receiver();
        let plaintext = b"the keys of a collection".to_vec();
        let sealed = seal(
            PREFIX,
            LABEL,
            CONTEXT,
            &receiver.public_key,
            plaintext.clone(),
        )
        .expect("seal");
        assert_eq!(sealed.len(), plaintext.len() + OVERHEAD_BYTES);
        assert_eq!(OVERHEAD_BYTES, 1616);

        let (e, rest) = sealed.split_at(32);
        let (c, body) = rest.split_at(1568);
        let sx = x25519_dalek::x25519(receiver.x25519_private, e.try_into().expect("E"));
        let sm = DecapsulationKey::new(&ML_KEM_1024, &receiver.ml_kem_private)
            .expect("dk")
            .decapsulate(c.into())
            .expect("decapsulate");
        let key = hand_key(
            sm.as_ref(),
            &sx,
            e,
            c,
            &receiver.public_key[..32],
            &receiver.public_key[32..],
        );
        let mut opened = body.to_vec();
        xchacha20_poly1305::open_in_place(&key, &[0; 24], &aad(), &mut opened).expect("open");
        assert_eq!(opened, plaintext);
    }

    #[test]
    fn a_hand_made_seal_opens() {
        let receiver = new_receiver();
        let x = &receiver.public_key[..32];
        let m = &receiver.public_key[32..];
        let e_secret = [0x11_u8; 32];
        let e = x25519_dalek::x25519(e_secret, x25519_dalek::X25519_BASEPOINT_BYTES);
        let sx = x25519_dalek::x25519(e_secret, x.try_into().expect("X"));
        let (c, sm) = EncapsulationKey::new(&ML_KEM_1024, m)
            .expect("ek")
            .encapsulate()
            .expect("encapsulate");
        let key = hand_key(sm.as_ref(), &sx, &e, c.as_ref(), x, m);
        let mut body = b"a person's keys".to_vec();
        xchacha20_poly1305::seal_in_place(&key, &[0; 24], &aad(), &mut body).expect("seal");
        let sealed = [e.as_slice(), c.as_ref(), &body].concat();

        let opened = open(
            PREFIX,
            LABEL,
            CONTEXT,
            receiver.x25519_private.to_vec(),
            receiver.ml_kem_private.clone(),
            &sealed,
        )
        .expect("open");
        assert_eq!(opened, b"a person's keys");
    }

    #[test]
    fn the_seals_of_the_format_vectors_open() {
        // Made by docs/native-accounts-v6-format/vectors.py from section 11,
        // with OpenSSL's ML-KEM-1024 and the script's own X25519, hash, key
        // derivation and XChaCha20-Poly1305.
        let field = |name: &str, case: usize| {
            fixture(
                include_str!("../tests/fixtures/x25519_ml_kem_seal.hex"),
                &format!("{name}_{case}"),
            )
        };
        for case in 0..2 {
            let pair = MlKemKeyGenerateResult::decode(
                ml_kem::key_from_seed_op(field("mlKemSeed", case))
                    .expect("from seed")
                    .as_slice(),
            )
            .expect("pair");
            let x25519_private = field("x25519Private", case);
            let x25519_public = PublicKey::from(&StaticSecret::from(
                <[u8; 32]>::try_from(x25519_private.as_slice()).expect("32 bytes"),
            ));
            assert_eq!(
                [x25519_public.as_bytes().as_slice(), &pair.public_key].concat(),
                field("publicKey", case),
            );
            let label = field("label", case);
            let opened = open(
                b"kg-native/v1/",
                &label,
                &field("context", case),
                x25519_private.clone(),
                pair.private_key.clone(),
                &field("sealed", case),
            );
            assert_eq!(opened, Ok(field("plaintext", case)), "case {case}");
            // Under another context it does not.
            assert_eq!(
                open(
                    b"kg-native/v1/",
                    &label,
                    b"another context",
                    x25519_private,
                    pair.private_key.clone(),
                    &field("sealed", case),
                ),
                Err(PrimitiveError::AuthenticationFailed),
            );
        }
    }

    #[test]
    fn a_change_anywhere_fails_authentication() {
        let receiver = new_receiver();
        let sealed = seal(
            PREFIX,
            LABEL,
            CONTEXT,
            &receiver.public_key,
            b"secret".to_vec(),
        )
        .expect("seal");
        let open_with = |prefix: &[u8], label: &[u8], context: &[u8], sealed: &[u8]| {
            open(
                prefix,
                label,
                context,
                receiver.x25519_private.to_vec(),
                receiver.ml_kem_private.clone(),
                sealed,
            )
        };
        assert_eq!(
            open_with(PREFIX, LABEL, CONTEXT, &sealed).expect("open"),
            b"secret"
        );
        // E, C, the ciphertext and the tag.
        for index in [0, 31, 32, 32 + 1567, 1600, sealed.len() - 1] {
            let mut forged = sealed.clone();
            forged[index] ^= 1;
            assert_eq!(
                open_with(PREFIX, LABEL, CONTEXT, &forged),
                Err(PrimitiveError::AuthenticationFailed),
                "byte {index}",
            );
        }
        // An E of small order fails the same way.
        let mut forged = sealed.clone();
        forged[..32].fill(0);
        assert_eq!(
            open_with(PREFIX, LABEL, CONTEXT, &forged),
            Err(PrimitiveError::AuthenticationFailed),
        );
        assert_eq!(
            open_with(PREFIX, b"kg-test/v1/mailbox", CONTEXT, &sealed),
            Err(PrimitiveError::AuthenticationFailed),
        );
        assert_eq!(
            open_with(PREFIX, LABEL, b"account and persoN", &sealed),
            Err(PrimitiveError::AuthenticationFailed),
        );
        assert_eq!(
            open_with(b"kg-other/v1/", b"kg-other/v1/keybox", CONTEXT, &sealed),
            Err(PrimitiveError::AuthenticationFailed),
        );
        assert_eq!(
            open_with(PREFIX, LABEL, CONTEXT, &sealed[..sealed.len() - 1]),
            Err(PrimitiveError::AuthenticationFailed),
        );
        assert_eq!(
            open_with(PREFIX, LABEL, CONTEXT, &sealed[..OVERHEAD_BYTES - 1]),
            Err(PrimitiveError::AuthenticationFailed),
        );
        // Another receiver's keys.
        let other = new_receiver();
        assert_eq!(
            open(
                PREFIX,
                LABEL,
                CONTEXT,
                other.x25519_private.to_vec(),
                other.ml_kem_private.clone(),
                &sealed,
            ),
            Err(PrimitiveError::AuthenticationFailed),
        );
    }

    #[test]
    fn unusable_public_keys_and_arguments_are_refused() {
        let receiver = new_receiver();
        let seal_to = |public_key: &[u8]| seal(PREFIX, LABEL, CONTEXT, public_key, Vec::new());
        // X of small order: u = 0 and u = 1.
        for u in [0_u8, 1] {
            let mut public_key = receiver.public_key.clone();
            public_key[..32].fill(0);
            public_key[0] = u;
            assert_eq!(seal_to(&public_key), Err(PrimitiveError::InvalidArgument));
        }
        // X not encoded canonically: the receiver's own X with the ignored top
        // bit set, and u = p + 9, which X25519 reduces to the base point.
        let mut public_key = receiver.public_key.clone();
        public_key[31] |= 0x80;
        assert_eq!(seal_to(&public_key), Err(PrimitiveError::InvalidArgument));
        let mut public_key = receiver.public_key.clone();
        public_key[..32].fill(0xff);
        public_key[0] = 0xed + 9;
        public_key[31] = 0x7f;
        assert_eq!(seal_to(&public_key), Err(PrimitiveError::InvalidArgument));
        // M that fails the FIPS 203 modulus check.
        let mut public_key = receiver.public_key.clone();
        public_key[32..].fill(0xff);
        assert_eq!(seal_to(&public_key), Err(PrimitiveError::InvalidArgument));
        assert_eq!(
            seal_to(&receiver.public_key[1..]),
            Err(PrimitiveError::InvalidArgument),
        );
        for (prefix, label) in [
            (&b""[..], LABEL),
            (b"kg\0", LABEL),
            (PREFIX, b""),
            (PREFIX, b"caf\xc3\xa9"),
            // The label must be the prefix followed by at least one byte.
            (PREFIX, PREFIX),
            (PREFIX, b"kg-other/v1/keybox"),
            (b"kg-test/v1/keybox/", LABEL),
        ] {
            assert_eq!(
                seal(prefix, label, CONTEXT, &receiver.public_key, Vec::new()),
                Err(PrimitiveError::InvalidArgument),
            );
        }
        assert_eq!(
            seal(
                PREFIX,
                LABEL,
                &vec![0; labeled::MAX_CONTEXT_BYTES + 1],
                &receiver.public_key,
                Vec::new(),
            ),
            Err(PrimitiveError::ResourceLimit),
        );
        assert_eq!(
            seal(
                PREFIX,
                LABEL,
                CONTEXT,
                &receiver.public_key,
                vec![0; MAX_PLAINTEXT_BYTES + 1],
            ),
            Err(PrimitiveError::ResourceLimit),
        );
        let largest = seal(
            PREFIX,
            LABEL,
            CONTEXT,
            &receiver.public_key,
            vec![7; MAX_PLAINTEXT_BYTES],
        )
        .expect("the largest plaintext");
        assert_eq!(
            open(
                PREFIX,
                LABEL,
                CONTEXT,
                receiver.x25519_private.to_vec(),
                receiver.ml_kem_private.clone(),
                &largest,
            ),
            Ok(vec![7; MAX_PLAINTEXT_BYTES]),
        );
        let open_with = |x: Vec<u8>, m: Vec<u8>| open(PREFIX, LABEL, CONTEXT, x, m, &largest);
        assert_eq!(
            open_with(vec![1; 31], receiver.ml_kem_private.clone()),
            Err(PrimitiveError::InvalidArgument),
        );
        assert_eq!(
            open_with(receiver.x25519_private.to_vec(), vec![1; 3167]),
            Err(PrimitiveError::InvalidArgument),
        );
        // A decapsulation key whose H(ek) does not match fails the FIPS 203
        // hash check.
        let mut corrupted = receiver.ml_kem_private.clone();
        corrupted[3104] ^= 1;
        assert_eq!(
            open_with(receiver.x25519_private.to_vec(), corrupted),
            Err(PrimitiveError::InvalidArgument),
        );
    }

    #[test]
    fn dispatched_seal_and_open_report_their_codes() {
        let receiver = new_receiver();
        let response = invoke(native_request::Operation::X25519MlKemSeal(
            X25519MlKemSealRequest {
                label_prefix: PREFIX.to_vec(),
                label: LABEL.to_vec(),
                context: CONTEXT.to_vec(),
                public_key: receiver.public_key.clone(),
                plaintext: b"secret".to_vec(),
            },
        ));
        assert_eq!(
            status(&response),
            (NativeErrorCode::Ok as i32, "x25519_ml_kem_seal"),
        );
        let sealed = bytes_value(response);
        let open_request = |sealed: Vec<u8>| X25519MlKemOpenRequest {
            label_prefix: PREFIX.to_vec(),
            label: LABEL.to_vec(),
            context: CONTEXT.to_vec(),
            x25519_private_key: receiver.x25519_private.to_vec(),
            ml_kem_private_key: receiver.ml_kem_private.clone(),
            sealed,
        };
        let response = invoke(native_request::Operation::X25519MlKemOpen(open_request(
            sealed.clone(),
        )));
        assert_eq!(bytes_value(response), b"secret");
        let mut forged = sealed;
        forged[1600] ^= 1;
        let response = invoke(native_request::Operation::X25519MlKemOpen(open_request(
            forged,
        )));
        assert_eq!(
            status(&response),
            (
                NativeErrorCode::AuthenticationFailed as i32,
                "x25519_ml_kem_open"
            ),
        );

        let mut request = open_request(Vec::new());
        request.x25519_private_key.pop();
        let response = invoke_counting_erasure(native_request::Operation::X25519MlKemOpen(request));
        assert_eq!(status(&response).0, NativeErrorCode::InvalidArgument as i32);
        assert_eq!(protocol::zeroized_secret_request_drops(), 1);
    }
}
