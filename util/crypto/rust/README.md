# Keyguard Native Crypto

This Rust workspace is the dependency leaf behind Keyguard's Kotlin
Multiplatform `:util:crypto` module.

- `keyguard-crypto-core` is safe Rust and owns the protobuf protocol,
  primitives, policy limits, and generation-tagged session registry.
- `keyguard-crypto-sensitive` owns heap-stable AWS-LC digest/HMAC contexts and
  the narrowly audited, volatile-wipe adapter for pinned RustCrypto BLAKE2
  state, plus PKCS#12 client-identity parsing and normalization, ML-KEM-1024
  key generation from a seed, and ML-DSA-44 signing and verification with a
  context string. It is the only non-FFI crate that contains
  reviewed unsafe code.
- `keyguard-crypto-jni` exports the nine methods on
  `com.artemchep.keyguard.nativecrypto.NativeCryptoJni`.
- `keyguard-crypto-c` exports the Apple C ABI declared in
  `crates/keyguard-crypto-c/include/keyguard_crypto.h`.

PKCS#12 uses AWS-LC full bindings. Mobile builds generate them with libclang
(Xcode on Apple hosts, `libclang-dev` on Linux); desktop uses pregenerated bindings.
Imported bundles contain
one private key and a matching certificate, retain the chain, and are normalized
with an empty password for encrypted account storage. Existing MACs must verify;
MAC-less bundles are handled separately and never repair a failed MAC.
Apple importers receive a temporary password wrapper in memory. macOS also
imports the private key separately to create an identity without a keychain.

The wire source of truth is `../schema/native_crypto.proto`. ABI version 1 and
protocol version 3 are independent. Calls fail closed on an ABI/capability
mismatch, malformed request, resource limit, stale session, or contained panic.
Rust-owned request/response byte buffers and Argon2 memory blocks are
zeroized, and the FFI panic hook never prints panic payloads. Digest/HMAC
contexts are allocated on the AWS-LC heap before secret input and cleansed on
drop. Argon2's BLAKE2 state is likewise boxed before input and volatile-wiped
on every exit. The dependency/layout assumptions for that unsafe operation are
exact-pinned and mechanically checked; see the
[sensitive-context security record](../../../docs/security/native-crypto-sensitive-contexts.md)
and architecture acceptance ledger.

User ID mutation workflows share `mutation/user_id` contracts and operation-specific
policy authorization with read metadata. Revocation capability and execution share
the same timing and revocability plan. Signing still checks secret material and
template support. Every certificate mutation, including revocation and expiration
renewal, either takes effect at the request time or returns an exact retry
timestamp at most five seconds ahead; a later conflict is terminal. New signatures
are never dated in the future, and status is read at the request time only, as in
Sequoia. No-op requests do not wait. Kotlin bounds automatic retries to five
seconds, then shows the retry time and a manual Retry action; Rust never sleeps.
Architecture checks parse production Rust paths recursively.

OpenPGP designated-revoker evidence also fails closed for new-data use and
certificate mutation. When a structurally relevant revocation names an
authenticated Revocation Key declaration but that authority key is absent,
the component is `Indeterminate`: it is not reported as cryptographically
revoked, yet it cannot encrypt, sign, appear as an authorized agent key, or
emit new certificate statements. An authorized primary can still self-revoke an
indeterminate User ID. Issuer identifiers are lookup hints rather
than authentication, so forged hints can temporarily quarantine a component;
supplying the exact declared authority key resolves that availability tradeoff
by either verifying or disproving the revocation. Historical verification and
decryption remain separately governed read operations.

OpenPGP agent `PKSIGN` is authorized only for components that the current
policy permits to sign new data. Renewal authorization, including the
`TemplateOnly` legacy-rescue tier, is consumed only by the dedicated expiration
mutation. This separation prevents a digest-only Assuan request from presenting
an arbitrary signature as certificate maintenance. Consequently, external
`gpg --quick-set-expire` cannot use Keyguard's generic agent to renew an expired,
certify-only, or template-only primary; use Keyguard's expiration mutation for
those renewals.

OpenPGP verification separates the payload-signature result from signing-key
policy. `VALID` is not by itself a caller acceptance decision. A revoked or
expired signing key therefore produces `VALID` together with `KEY_REVOKED` or
`KEY_EXPIRED`, and callers must apply those warnings. Signature-level rejection
remains distinct: an expired signature statement or a digest rejected by the
active verification policy produces `INVALID` with `SIGNATURE_EXPIRED` or
`WEAK_DIGEST` respectively.

Noise handshakes and transports of device-to-device sync and of the browser
extension run in the same session registry, at most 256 at once. `snow` 0.10
provides only the state machine: only its `hfs` feature is on, and the core
resolves `Noise_XXpsk3_25519_ChaChaPoly_SHA256`,
`Noise_KKhfs_25519+Kyber1024_ChaChaPoly_SHA256`,
`Noise_XXhfs+psk3_25519+Kyber1024_ChaChaPoly_SHA256` (the pairing of native
accounts), `Noise_XX_25519_ChaChaPoly_SHA256` and the hybrid browser suite
`Noise_XXhfs_25519+Kyber1024_ChaChaPoly_SHA256` to its own primitives.
ChaCha20-Poly1305, ML-KEM-1024 and random bytes come from AWS-LC, SHA-256 and
HMAC run in the cleansed AWS-LC contexts, and X25519 comes from
`x25519-dalek`. snow names its one KEM `Kyber1024`; the core backs it with
ML-KEM-1024, the FIPS 203 standard of that Kyber, with the same sizes. Cipher
keys live in zeroizing buffers, and a low-order peer key fails
authentication. snow's chaining key, handshake hash and stack copies stay out
of reach and are freed without a wipe. A read or write that fails past
argument validation ends its session. The Cacophony vectors check the
primitives byte for byte, through the XXpsk3, KK and XX patterns; Cacophony has
no ML-KEM vectors.

The browser extension's Noise vectors,
`browserExtension/protocol/vectors/noise_xx.json` and `noise_xx_hfs.json`, are generated by the core
and compared with a fresh run on every test. After a deliberate change,
rewrite them with
`cargo test -p keyguard-crypto-core --lib -- --ignored write_browser_vectors`.

The extension's Wasm builds `keyguard-crypto-c` without the default `full`
feature. It includes the envelope, session registry, Noise and the browser
identity operations. The browser can derive ML-DSA-87 public keys, sign
extension proofs and verify app proofs. Generic signing stays full-only.
The extension checks for Noise (bit 40) and browser identity (bit 57).
The full build also advertises generic ML-DSA-87 (bit 53) and ML-DSA-65
(bit 56). The app requires all four bits before using the library.
Other operations, the data-plane exports and KKhfs answer
`UNSUPPORTED_OPERATION` in the browser build. Browser XXhfs and XXhfs+psk3 include ML-KEM-1024
through AWS-LC without exposing standalone ML-KEM operations. Linking
AWS-LC’s `EVP_PKEY` for the hybrid handshake roughly triples the size of
the extension Wasm compared with the classical build. The tests of the core and of
`keyguard-crypto-c` also run without `full`; the ones that need it are gated
on it.

XChaCha20-Poly1305 is HChaCha20 of the pinned RustCrypto `chacha20`, then
AWS-LC's ChaCha20-Poly1305.

Bitwarden account encryption v2 lives in the `bitwarden` module of the core.
It opens and seals the COSE_Encrypt0 of a type 7 EncString and the
DataEnvelope of a sealed vault item, and verifies the signed state of an
account. `coset` frames the messages; the core builds and checks every header
and the associated data itself. AES-GCM and ChaCha20-Poly1305 come from
AWS-LC: XChaCha20-Poly1305 puts the HChaCha20 step of `chacha20` in front,
and XAES-256-GCM its own key derivation on `aes`. ML-DSA-44 comes from AWS-LC
and Ed25519 from `ed25519-dalek`. An encoded symmetric key is 64 raw bytes or
a COSE_Key padded to at least 65, and the core never returns or accepts an
unpadded COSE_Key. Symmetric and signing keys are read with the low-level CBOR
decoder into zeroizing buffers, in the one shape the official clients write;
the signing key of an account never leaves the core. The vectors of
a test account captured from an official client checks the formats byte for
byte, the draft vector checks XChaCha20-Poly1305, and the C2SP vectors check
XAES-256-GCM.

Native accounts get one-call operations, so that their keys stay here: the
Ed25519 public key of a seed; ML-KEM-1024 key pairs from a 64-byte seed, FIPS
203 `KeyGen_internal`, through AWS-LC's `EVP_PKEY_keygen_deterministic`;
ML-DSA-65 of a 32-byte seed, FIPS 204 `KeyGen_internal`, through `aws-lc-rs`'s
`PqdsaKeyPair::from_seed`: its public key, a hedged signature with an empty
context, made with a key pair that lives for the one call, and verification;
checks of Ed25519, X25519 and ML-KEM-1024 public keys; a seal to an X25519 +
ML-KEM-1024 key and its opening; and a secret wrapped under an app password
(Argon2id at no less than 64 MiB, 3 passes and 4 lanes, then HKDF-SHA256 and
XChaCha20-Poly1305, with a salt and a nonce drawn here) and its opening, which
refuses more than 1 GiB, 10,000 passes, 64 lanes or 16 times the least cost
before Argon2id runs but not less than the floor, so that the floor can rise. Their labels
follow a prefix the caller gives, and a seal's label starts with it. Ed25519
verification also refuses a public key that is not encoded canonically, which
`verify_strict` alone accepts.

Streaming digest, HMAC, AES-CBC-PKCS#7, and fused AES-CBC/HMAC sessions accept
raw chunks of at most 64 KiB. Registry lookup is short-lived and each handle
has its own lock, so unrelated sessions can progress concurrently. AES
decryption retains only the final block/tail for padding validation;
application one-shot adapters stage update output until `finish` succeeds.

Hostile-wire work factors are bounded before backend work: PBKDF2 preserves
the public Kotlin contract of every positive `Int` iteration count
(1..2,147,483,647) and rejects larger protobuf-only values. The application's
2,000,000-iteration login policy remains a caller-level policy, not a primitive
ABI restriction. Argon2 follows the repository's 10,000-iteration, 1 GiB, and
parallelism-64 limits, and the repeated KDBX AES transform accepts at most
100,000,000 rounds and 200,000,000 total block transforms.

## Local checks

Install `protoc`, then verify that the checked-in Rust protocol still matches
the wire schema before running the workspace checks:

```sh
python3 ../../../scripts/native_protocol.py check crypto
cargo fmt --all -- --check
cargo clippy --workspace --all-targets --locked --no-deps -- -D warnings
cargo clippy -p keyguard-crypto-core -p keyguard-crypto-c --no-default-features \
  --lib --tests --locked --no-deps -- -D warnings
cargo test --workspace --all-targets --locked
cargo test -p keyguard-crypto-core --no-default-features --locked
cargo check --manifest-path fuzz/Cargo.toml --all-targets
cargo deny --config ../../../.github/native-crypto-deny.toml check
cargo run --manifest-path ../tools/native-crypto-policy/Cargo.toml --locked -- \
  --repository ../../..
```

After changing `../schema/native_crypto.proto`, regenerate the Rust protocol
with:

```sh
python3 ../../../scripts/native_protocol.py generate crypto
```

Run the bounded fuzz targets with `cargo fuzz run dispatch`,
`cargo fuzz run session_lifecycle`, `cargo fuzz run ssh_private_key_import`,
`cargo fuzz run ssh_certificate_describe`, `cargo fuzz run ed25519_verify`,
`cargo fuzz run noise_session`, `cargo fuzz run bitwarden_v2`, and
`cargo fuzz run openpgp_read`.
`bitwarden_v2` enables the core's `fuzzing` feature to encrypt and sign inputs
before exercising the signing-key and signed-document parsers. Its padding
regression test runs with `cargo test -p keyguard-crypto-fuzz --bin bitwarden_v2`.
Release performance baselines are
`cargo bench -p keyguard-crypto-core --bench argon2` and
`cargo bench -p keyguard-crypto-core --bench bulk_primitives`. The diagnostic
`small_primitives` bench separates fused protobuf encode/dispatch cost from the
caller-owned-output AES-CBC/HMAC data plane; pair it with
`:util:crypto:nativeCryptoLayerBenchmark` for Kotlin serialization and JNI/C
boundary attribution.
