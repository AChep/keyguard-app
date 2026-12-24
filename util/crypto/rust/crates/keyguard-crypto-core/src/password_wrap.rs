//! Wrapping a secret under the app password, and opening it.
//!
//! ```text
//! pw      = Argon2id(password, salt, memory, passes, lanes) -> 32 bytes
//! K       = KDF(pw || hw, "wrap", context, 32)
//! wrapped = Box(K, "wrap", context, secret)
//!         = nonce || XChaCha20-Poly1305(K, nonce, "wrap" || 0x00 || context, secret)
//! ```
//!
//! with Argon2 v1.3, `hw` empty or 32 bytes, and a 16-byte salt and a 24-byte
//! nonce that wrapping draws, so that no two wrappings share a salt. `"wrap"`
//! is joined to the caller's prefix (see [`crate::labeled`]). `pw`,
//! `pw || hw` and `K` live only here, in zeroizing buffers.
//!
//! Wrapping refuses Argon2id below 64 MiB, 3 passes or 4 lanes. Opening does
//! not, so that a later build may raise that floor and still open what an
//! earlier one wrapped: parameters lowered by whoever can write the stored
//! wrapping give another key, and the box does not open. Both refuse a cost
//! above [`MAX_MEMORY_KIB`], [`MAX_ITERATIONS`], [`MAX_PARALLELISM`] or
//! [`MAX_COST`] before Argon2id runs, so stored parameters cannot stall or
//! exhaust the app, and memory below the 8 KiB per lane Argon2 needs, which
//! the Argon2 of this crate would raise to that minimum past the cost check.

use aws_lc_rs::rand::{SecureRandom, SystemRandom};
use prost::Message;
use zeroize::Zeroizing;

use crate::{
    labeled,
    primitives::{self, PrimitiveError},
    protocol::{Argon2Mode, PasswordUnwrapRequest, PasswordWrapRequest, PasswordWrapResult},
    xchacha20_poly1305::{self, NONCE_BYTES, TAG_BYTES},
};

/// Length of a salt.
pub(crate) const SALT_BYTES: usize = 16;
/// Length of `hw` when it is not empty.
pub(crate) const HW_BYTES: usize = 32;
/// The least Argon2id memory when wrapping, 64 MiB.
pub(crate) const MIN_MEMORY_KIB: u32 = 64 * 1024;
/// The least Argon2id passes when wrapping.
pub(crate) const MIN_ITERATIONS: u32 = 3;
/// The least Argon2id lanes when wrapping.
pub(crate) const MIN_PARALLELISM: u32 = 4;
/// The most Argon2id memory, 1 GiB.
pub(crate) const MAX_MEMORY_KIB: u32 = 1024 * 1024;
/// The most Argon2id passes, the limit of [`primitives::argon2`].
pub(crate) const MAX_ITERATIONS: u32 = 10_000;
/// The most Argon2id lanes.
pub(crate) const MAX_PARALLELISM: u32 = 64;
/// The least Argon2id memory per lane, in KiB, that Argon2 accepts.
const MIN_MEMORY_KIB_PER_LANE: u64 = 8;
/// The most Argon2id memory times passes, in KiB: 16 times the least cost.
pub(crate) const MAX_COST: u64 = 16 * MIN_MEMORY_KIB as u64 * MIN_ITERATIONS as u64;
/// The longest password.
pub(crate) const MAX_PASSWORD_BYTES: usize = 64 * 1024;
/// The largest secret.
pub(crate) const MAX_SECRET_BYTES: usize = xchacha20_poly1305::MAX_PLAINTEXT_BYTES;
/// What a box adds to its secret: the nonce and the tag.
pub(crate) const OVERHEAD_BYTES: usize = NONCE_BYTES + TAG_BYTES;

/// Argon2id parameters, as stored beside a wrapped secret.
#[derive(Clone, Copy)]
pub(crate) struct Argon2Params {
    pub(crate) memory_kib: u32,
    pub(crate) iterations: u32,
    pub(crate) parallelism: u32,
}

impl Argon2Params {
    /// Refuses a cost below the floor of a new wrapping.
    fn check_floor(self) -> Result<(), PrimitiveError> {
        if self.memory_kib < MIN_MEMORY_KIB
            || self.iterations < MIN_ITERATIONS
            || self.parallelism < MIN_PARALLELISM
        {
            return Err(PrimitiveError::InvalidArgument);
        }
        Ok(())
    }

    /// Refuses a cost above the ceiling, in both directions, and memory below
    /// what Argon2 needs for the lanes.
    fn check_ceiling(self) -> Result<(), PrimitiveError> {
        let cost = u64::from(self.memory_kib) * u64::from(self.iterations);
        if self.memory_kib > MAX_MEMORY_KIB
            || self.iterations > MAX_ITERATIONS
            || self.parallelism > MAX_PARALLELISM
            || cost > MAX_COST
        {
            return Err(PrimitiveError::ResourceLimit);
        }
        // The Argon2 of this crate raises less memory to 8 KiB per lane, which
        // would run more than the cost above counts.
        if u64::from(self.memory_kib) < MIN_MEMORY_KIB_PER_LANE * u64::from(self.parallelism) {
            return Err(PrimitiveError::InvalidArgument);
        }
        Ok(())
    }
}

/// The inputs that both directions share.
pub(crate) struct Inputs<'a> {
    pub(crate) prefix: &'a [u8],
    pub(crate) hw: &'a [u8],
    pub(crate) context: &'a [u8],
    pub(crate) params: Argon2Params,
}

impl<'a> From<&'a PasswordWrapRequest> for Inputs<'a> {
    fn from(request: &'a PasswordWrapRequest) -> Self {
        Self {
            prefix: &request.label_prefix,
            hw: &request.hw,
            context: &request.context,
            params: Argon2Params {
                memory_kib: request.memory_kib,
                iterations: request.iterations,
                parallelism: request.parallelism,
            },
        }
    }
}

impl<'a> From<&'a PasswordUnwrapRequest> for Inputs<'a> {
    fn from(request: &'a PasswordUnwrapRequest) -> Self {
        Self {
            prefix: &request.label_prefix,
            hw: &request.hw,
            context: &request.context,
            params: Argon2Params {
                memory_kib: request.memory_kib,
                iterations: request.iterations,
                parallelism: request.parallelism,
            },
        }
    }
}

impl Inputs<'_> {
    /// Checks the inputs that both directions share and returns the label
    /// `"wrap"`.
    fn check(&self, password: &[u8]) -> Result<Vec<u8>, PrimitiveError> {
        let label = labeled::join(self.prefix, "wrap")?;
        if !matches!(self.hw.len(), 0 | HW_BYTES) {
            return Err(PrimitiveError::InvalidArgument);
        }
        self.params.check_ceiling()?;
        labeled::check_context(self.context)?;
        if password.len() > MAX_PASSWORD_BYTES {
            return Err(PrimitiveError::ResourceLimit);
        }
        Ok(label)
    }

    /// `K`. The password moves into Argon2, which wipes it.
    fn key(
        &self,
        label: &[u8],
        salt: &[u8; SALT_BYTES],
        mut password: Zeroizing<Vec<u8>>,
    ) -> Result<Zeroizing<[u8; 32]>, PrimitiveError> {
        let params = self.params;
        let pw = Zeroizing::new(primitives::argon2(
            Argon2Mode::Id,
            argon2::Version::V0x13,
            std::mem::take(&mut *password),
            salt.to_vec(),
            None,
            None,
            params.iterations,
            params.memory_kib,
            params.parallelism,
            32,
        )?);
        let mut ikm = Zeroizing::new(Vec::with_capacity(pw.len() + self.hw.len()));
        ikm.extend_from_slice(&pw);
        ikm.extend_from_slice(self.hw);
        labeled::kdf32(&ikm, label, &[self.context])
    }
}

/// A wrapped secret and the salt it was wrapped with.
pub(crate) struct Wrapped {
    pub(crate) salt: [u8; SALT_BYTES],
    /// `nonce || ciphertext || tag`.
    pub(crate) wrapped: Vec<u8>,
}

/// Wraps `secret` under `password` with a fresh salt.
pub(crate) fn wrap(
    inputs: &Inputs<'_>,
    password: Vec<u8>,
    secret: Vec<u8>,
) -> Result<Wrapped, PrimitiveError> {
    let password = Zeroizing::new(password);
    let secret = Zeroizing::new(secret);
    let label = inputs.check(&password)?;
    inputs.params.check_floor()?;
    if secret.len() > MAX_SECRET_BYTES {
        return Err(PrimitiveError::ResourceLimit);
    }
    let random = SystemRandom::new();
    let mut salt = [0_u8; SALT_BYTES];
    let mut nonce = [0_u8; NONCE_BYTES];
    random
        .fill(&mut salt)
        .and_then(|()| random.fill(&mut nonce))
        .map_err(|_| PrimitiveError::CryptoFailure)?;
    let key = inputs.key(&label, &salt, password)?;
    let mut body = Zeroizing::new(Vec::with_capacity(secret.len() + TAG_BYTES));
    body.extend_from_slice(&secret);
    xchacha20_poly1305::seal_in_place(
        &key,
        &nonce,
        &labeled::associated_data(&label, inputs.context),
        &mut body,
    )?;
    let mut wrapped = Vec::with_capacity(NONCE_BYTES + body.len());
    wrapped.extend_from_slice(&nonce);
    wrapped.extend_from_slice(&body);
    Ok(Wrapped { salt, wrapped })
}

/// The `password_wrap` operation: an encoded [`PasswordWrapResult`].
pub(crate) fn wrap_op(
    inputs: &Inputs<'_>,
    password: Vec<u8>,
    secret: Vec<u8>,
) -> Result<Vec<u8>, PrimitiveError> {
    let Wrapped { salt, wrapped } = wrap(inputs, password, secret)?;
    Ok(PasswordWrapResult {
        salt: salt.to_vec(),
        wrapped,
    }
    .encode_to_vec())
}

/// The `password_unwrap` operation: the secret.
pub(crate) fn unwrap(
    inputs: &Inputs<'_>,
    salt: &[u8],
    password: Vec<u8>,
    wrapped: &[u8],
) -> Result<Vec<u8>, PrimitiveError> {
    let password = Zeroizing::new(password);
    let label = inputs.check(&password)?;
    let salt = primitives::fixed::<SALT_BYTES>(salt)?;
    if wrapped.len() > OVERHEAD_BYTES + MAX_SECRET_BYTES {
        return Err(PrimitiveError::ResourceLimit);
    }
    // Checked before Argon2 runs: a short box opens under no password.
    if wrapped.len() < OVERHEAD_BYTES {
        return Err(PrimitiveError::AuthenticationFailed);
    }
    let (nonce, body) = wrapped.split_at(NONCE_BYTES);
    let nonce: &[u8; NONCE_BYTES] = nonce.try_into().map_err(|_| PrimitiveError::Internal)?;
    let key = inputs.key(&label, salt, password)?;
    let mut secret = Zeroizing::new(body.to_vec());
    xchacha20_poly1305::open_in_place(
        &key,
        nonce,
        &labeled::associated_data(&label, inputs.context),
        &mut secret,
    )?;
    Ok(std::mem::take(&mut *secret))
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::{
        protocol::{self, NativeErrorCode, native_request},
        test_support::{HkdfLength, bytes_value, invoke, invoke_counting_erasure, status},
    };
    use aws_lc_rs::hkdf;

    const PREFIX: &[u8] = b"kg-test/v1/";
    const SALT: [u8; SALT_BYTES] = [0x5a; SALT_BYTES];
    const HW: [u8; HW_BYTES] = [0x77; HW_BYTES];
    const CONTEXT: &[u8] = b"acct person \x01";
    const FLOOR: Argon2Params = Argon2Params {
        memory_kib: MIN_MEMORY_KIB,
        iterations: MIN_ITERATIONS,
        parallelism: MIN_PARALLELISM,
    };
    /// Below the floor of a new wrapping, which opening does not check, so
    /// that Argon2 stays fast.
    const FAST: Argon2Params = Argon2Params {
        memory_kib: 64,
        iterations: 1,
        parallelism: 1,
    };

    fn inputs(hw: &[u8], params: Argon2Params) -> Inputs<'_> {
        Inputs {
            prefix: PREFIX,
            hw,
            context: CONTEXT,
            params,
        }
    }

    fn password(value: &[u8]) -> Zeroizing<Vec<u8>> {
        Zeroizing::new(value.to_vec())
    }

    /// `K` by hand: the RustCrypto `argon2` crate, independent of the
    /// library's own Argon2, then AWS-LC's HKDF.
    fn hand_key(password: &[u8], salt: &[u8], hw: &[u8], params: Argon2Params) -> [u8; 32] {
        let mut pw = [0_u8; 32];
        argon2::Argon2::new(
            argon2::Algorithm::Argon2id,
            argon2::Version::V0x13,
            argon2::Params::new(
                params.memory_kib,
                params.iterations,
                params.parallelism,
                Some(32),
            )
            .expect("params"),
        )
        .hash_password_into(password, salt, &mut pw)
        .expect("argon2");
        let mut key = [0_u8; 32];
        hkdf::Salt::new(hkdf::HKDF_SHA256, &[])
            .extract(&[pw.as_slice(), hw].concat())
            .expand(&[b"kg-test/v1/wrap\0".as_slice(), CONTEXT], HkdfLength(32))
            .expect("expand")
            .fill(&mut key)
            .expect("fill");
        key
    }

    fn aad() -> Vec<u8> {
        [b"kg-test/v1/wrap\0".as_slice(), CONTEXT].concat()
    }

    /// A box made by hand under `key`.
    fn hand_box(key: &[u8; 32], secret: &[u8]) -> Vec<u8> {
        let nonce = [0x24_u8; NONCE_BYTES];
        let mut body = secret.to_vec();
        xchacha20_poly1305::seal_in_place(key, &nonce, &aad(), &mut body).expect("seal");
        [nonce.as_slice(), &body].concat()
    }

    #[test]
    fn the_key_matches_a_hand_composition() {
        for hw in [&[][..], &HW] {
            let inputs = inputs(hw, FAST);
            let key = inputs
                .key(b"kg-test/v1/wrap", &SALT, password(b"correct horse"))
                .expect("key");
            assert_eq!(*key, hand_key(b"correct horse", &SALT, hw, FAST));
        }
    }

    #[test]
    fn a_wrapping_at_the_floor_opens_by_hand_and_the_other_way_round() {
        let inputs = inputs(&HW, FLOOR);
        let Wrapped { salt, wrapped } =
            wrap(&inputs, b"correct horse".to_vec(), b"signing seed".to_vec()).expect("wrap");
        assert_eq!(wrapped.len(), b"signing seed".len() + OVERHEAD_BYTES);
        let key = hand_key(b"correct horse", &salt, &HW, FLOOR);

        let (nonce, body) = wrapped.split_at(NONCE_BYTES);
        let mut opened = body.to_vec();
        xchacha20_poly1305::open_in_place(
            &key,
            nonce.try_into().expect("nonce"),
            &aad(),
            &mut opened,
        )
        .expect("open by hand");
        assert_eq!(opened, b"signing seed");

        assert_eq!(
            unwrap(
                &inputs,
                &salt,
                b"correct horse".to_vec(),
                &hand_box(&key, b"kit code")
            ),
            Ok(b"kit code".to_vec()),
        );

        // A wrong password, salt, hw, context or prefix is an ordinary failure.
        let fails = |inputs: &Inputs<'_>, salt: &[u8], password: &[u8]| {
            assert_eq!(
                unwrap(inputs, salt, password.to_vec(), &wrapped),
                Err(PrimitiveError::AuthenticationFailed),
            );
        };
        fails(&inputs, &salt, b"correct horsE");
        let mut other_salt = salt;
        other_salt[0] ^= 1;
        fails(&inputs, &other_salt, b"correct horse");
        let mut other_hw = HW;
        other_hw[0] ^= 1;
        fails(
            &Inputs {
                hw: &other_hw,
                ..inputs
            },
            &salt,
            b"correct horse",
        );
        fails(&Inputs { hw: &[], ..inputs }, &salt, b"correct horse");
        fails(
            &Inputs {
                context: b"acct person \x02",
                ..inputs
            },
            &salt,
            b"correct horse",
        );
        fails(
            &Inputs {
                prefix: b"kg-other/",
                ..inputs
            },
            &salt,
            b"correct horse",
        );
        for index in [0, NONCE_BYTES, wrapped.len() - 1] {
            let mut forged = wrapped.clone();
            forged[index] ^= 1;
            assert_eq!(
                unwrap(&inputs, &salt, b"correct horse".to_vec(), &forged),
                Err(PrimitiveError::AuthenticationFailed),
            );
        }
    }

    #[test]
    fn each_wrapping_draws_its_own_salt_and_nonce() {
        let inputs = inputs(&[], FLOOR);
        let first = wrap(&inputs, b"pw".to_vec(), b"s".to_vec()).expect("first");
        let second = wrap(&inputs, b"pw".to_vec(), b"s".to_vec()).expect("second");
        assert_ne!(first.salt, second.salt);
        assert_ne!(first.wrapped[..NONCE_BYTES], second.wrapped[..NONCE_BYTES]);
    }

    #[test]
    fn opening_does_not_check_the_floor_of_a_new_wrapping() {
        // A wrapping below today's floor, as one made before a later build
        // raised it, still opens.
        let key = hand_key(b"pw", &SALT, &[], FAST);
        let inputs = inputs(&[], FAST);
        assert_eq!(
            unwrap(&inputs, &SALT, b"pw".to_vec(), &hand_box(&key, b"seed")),
            Ok(b"seed".to_vec()),
        );
        // Lowered parameters give another key.
        assert_eq!(
            unwrap(
                &inputs,
                &SALT,
                b"pw".to_vec(),
                &hand_box(&hand_key(b"pw", &SALT, &[], FLOOR), b"seed"),
            ),
            Err(PrimitiveError::AuthenticationFailed),
        );
    }

    #[test]
    fn weak_or_malformed_inputs_are_refused_before_argon2() {
        let below = [
            Argon2Params {
                memory_kib: MIN_MEMORY_KIB - 1,
                ..FLOOR
            },
            Argon2Params {
                iterations: MIN_ITERATIONS - 1,
                ..FLOOR
            },
            Argon2Params {
                parallelism: MIN_PARALLELISM - 1,
                ..FLOOR
            },
        ];
        for params in below {
            assert_eq!(
                wrap(&inputs(&HW, params), b"pw".to_vec(), b"s".to_vec()).map(|_| ()),
                Err(PrimitiveError::InvalidArgument),
            );
        }
        let floor = inputs(&HW, FLOOR);
        for changed in [
            Inputs {
                hw: &HW[1..],
                ..floor
            },
            Inputs {
                prefix: b"",
                ..floor
            },
            Inputs {
                prefix: b"kg\0",
                ..floor
            },
        ] {
            assert_eq!(
                wrap(&changed, b"pw".to_vec(), b"s".to_vec()).map(|_| ()),
                Err(PrimitiveError::InvalidArgument),
            );
        }
        assert_eq!(
            unwrap(&floor, &SALT[1..], b"pw".to_vec(), &[0; 64]),
            Err(PrimitiveError::InvalidArgument),
        );
        // Below 8 KiB per lane, which Argon2 would raise past the cost check:
        // 0 KiB at 10,000 passes and 64 lanes would run 512 KiB at 10,000.
        for params in [
            Argon2Params {
                memory_kib: 0,
                iterations: 10_000,
                parallelism: MAX_PARALLELISM,
            },
            Argon2Params {
                memory_kib: 8 * MAX_PARALLELISM - 1,
                iterations: 1,
                parallelism: MAX_PARALLELISM,
            },
        ] {
            assert_eq!(
                unwrap(&inputs(&[], params), &SALT, b"pw".to_vec(), &[0; 64]),
                Err(PrimitiveError::InvalidArgument),
            );
        }
        assert!(
            Argon2Params {
                memory_kib: 8 * MAX_PARALLELISM,
                iterations: 1,
                parallelism: MAX_PARALLELISM,
            }
            .check_ceiling()
            .is_ok()
        );
        let long_context = vec![0; labeled::MAX_CONTEXT_BYTES + 1];
        let changed = Inputs {
            context: &long_context,
            ..floor
        };
        assert_eq!(
            wrap(&changed, b"pw".to_vec(), b"s".to_vec()).map(|_| ()),
            Err(PrimitiveError::ResourceLimit),
        );
        assert_eq!(
            wrap(&floor, vec![0; MAX_PASSWORD_BYTES + 1], b"s".to_vec()).map(|_| ()),
            Err(PrimitiveError::ResourceLimit),
        );
        assert_eq!(
            wrap(&floor, b"pw".to_vec(), vec![0; MAX_SECRET_BYTES + 1]).map(|_| ()),
            Err(PrimitiveError::ResourceLimit),
        );
        assert_eq!(
            unwrap(
                &floor,
                &SALT,
                b"pw".to_vec(),
                &vec![0; OVERHEAD_BYTES + MAX_SECRET_BYTES + 1]
            ),
            Err(PrimitiveError::ResourceLimit),
        );
        assert_eq!(
            unwrap(&floor, &SALT, b"pw".to_vec(), &[0; OVERHEAD_BYTES - 1]),
            Err(PrimitiveError::AuthenticationFailed),
        );
    }

    #[test]
    fn a_cost_above_the_ceiling_is_refused_in_both_directions() {
        assert_eq!(MAX_COST, 3_145_728);
        let above = [
            Argon2Params {
                memory_kib: MAX_MEMORY_KIB + 1024,
                iterations: 1,
                parallelism: MIN_PARALLELISM,
            },
            Argon2Params {
                parallelism: MAX_PARALLELISM + 1,
                ..FLOOR
            },
            // 1 GiB at 4 passes, and the floor's memory at 49 passes.
            Argon2Params {
                memory_kib: MAX_MEMORY_KIB,
                iterations: 4,
                parallelism: MIN_PARALLELISM,
            },
            Argon2Params {
                iterations: 16 * MIN_ITERATIONS + 1,
                ..FLOOR
            },
            // Within the cost at 64 KiB, but above the passes Argon2 runs.
            Argon2Params {
                memory_kib: 64,
                iterations: MAX_ITERATIONS + 1,
                parallelism: 1,
            },
            Argon2Params {
                memory_kib: u32::MAX,
                iterations: u32::MAX,
                parallelism: u32::MAX,
            },
        ];
        for params in above {
            let inputs = inputs(&[], params);
            assert_eq!(
                wrap(&inputs, b"pw".to_vec(), b"s".to_vec()).map(|_| ()),
                Err(PrimitiveError::ResourceLimit),
            );
            assert_eq!(
                unwrap(&inputs, &SALT, b"pw".to_vec(), &[0; 64]),
                Err(PrimitiveError::ResourceLimit),
            );
        }
        // At the ceiling the parameters pass the check; the box itself fails.
        let at = Argon2Params {
            memory_kib: MAX_MEMORY_KIB,
            iterations: MIN_ITERATIONS,
            parallelism: MIN_PARALLELISM,
        };
        assert!(at.check_ceiling().is_ok());
        assert!(
            Argon2Params {
                iterations: 16 * MIN_ITERATIONS,
                ..FLOOR
            }
            .check_ceiling()
            .is_ok()
        );
    }

    #[test]
    fn dispatched_wrap_and_unwrap_report_their_codes() {
        let response = invoke_counting_erasure(native_request::Operation::PasswordWrap(
            PasswordWrapRequest {
                label_prefix: PREFIX.to_vec(),
                password: b"correct horse".to_vec(),
                hw: Vec::new(),
                context: CONTEXT.to_vec(),
                memory_kib: MIN_MEMORY_KIB,
                iterations: MIN_ITERATIONS,
                parallelism: MIN_PARALLELISM,
                secret: b"seed".to_vec(),
            },
        ));
        assert_eq!(
            status(&response),
            (NativeErrorCode::Ok as i32, "password_wrap"),
        );
        assert_eq!(protocol::zeroized_secret_request_drops(), 1);
        let result =
            PasswordWrapResult::decode(bytes_value(response).as_slice()).expect("wrap result");
        assert_eq!(result.salt.len(), SALT_BYTES);
        let unwrap_request = |password: &[u8]| PasswordUnwrapRequest {
            label_prefix: PREFIX.to_vec(),
            password: password.to_vec(),
            salt: result.salt.clone(),
            hw: Vec::new(),
            context: CONTEXT.to_vec(),
            memory_kib: MIN_MEMORY_KIB,
            iterations: MIN_ITERATIONS,
            parallelism: MIN_PARALLELISM,
            wrapped: result.wrapped.clone(),
        };
        let response = invoke(native_request::Operation::PasswordUnwrap(unwrap_request(
            b"correct horse",
        )));
        assert_eq!(bytes_value(response), b"seed");
        let response = invoke(native_request::Operation::PasswordUnwrap(unwrap_request(
            b"wrong",
        )));
        assert_eq!(
            status(&response),
            (
                NativeErrorCode::AuthenticationFailed as i32,
                "password_unwrap"
            ),
        );

        let mut request = unwrap_request(b"secret password");
        request.memory_kib = MAX_MEMORY_KIB + 1;
        let response = invoke_counting_erasure(native_request::Operation::PasswordUnwrap(request));
        assert_eq!(status(&response).0, NativeErrorCode::ResourceLimit as i32);
        assert_eq!(protocol::zeroized_secret_request_drops(), 1);
    }
}
