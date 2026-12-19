# SSH private-key import compatibility corpus

This directory freezes the JDK 21 importer boundary that the native SSH
implementation must preserve after SSHJ is removed. Every private key is
synthetic, public test material. The passphrases in `manifest.tsv` are
intentionally public and must never be reused.

## Executable inventories

- `manifest.tsv` records every checked-in import fixture, its container,
  algorithm, cipher/KDF, passphrase flow, expected domain result, golden ID,
  provenance, and coverage state.
- `public-key-goldens.tsv` stores exact normalized OpenSSH public keys and
  SHA-256 fingerprints. Both were checked independently with OpenSSH
  `ssh-keygen`; fingerprints use its unpadded Base64 spelling.
- `legacy-pem-dek-matrix.tsv` freezes all 42 BC 1.84 legacy `DEK-Info`
  spellings: AES/DES/DES-EDE/DES-EDE3/Blowfish/RC2 across every reachable
  CBC/CFB/OFB/ECB spelling, including the bare EDE aliases.
- `pkcs8-pbe-matrix.tsv` freezes the exact JDK 21 + SSHJ 0.40.0 PKCS#8
  boundary: 14 accepted PBES2 combinations (seven PBKDF2 HMAC PRFs times
  AES-128/256-CBC) and seven classic-PBE candidates that resolve to
  `MalformedKey` before key import.
- `checksums.sha256` makes all 103 private/public fixture files immutable.

## Container coverage

- `openssh/` covers RSA, Ed25519, ML-DSA-44 + Ed25519 and ECDSA P-256,
  P-384 and P-521 success, valid DSA rejection, and SSHJ's complete OpenSSH-v1
  bcrypt/cipher matrix: 3DES-CBC, AES CBC/CTR/GCM, and ChaCha20-Poly1305.
- `pem/` contains upstream PKCS#1/PKCS#8 RSA and PKCS#8 ECDSA success
  fixtures, a valid DSA rejection fixture, and SEC1 and PKCS#8 ECDSA fixtures:
  plain, encrypted, explicit curve parameters, and explicit parameters that
  name no supported curve.
- `legacy-pem/` contains the deterministic 42-row decrypt-only legacy PEM
  matrix. Weak algorithms are compatibility inputs and must never be emitted
  by production code.
- `pkcs8-pbe/` contains the deterministic 14-row accepted PBES2 matrix.
- `ppk/` covers PPK v1-v3, RSA, Ed25519 and ECDSA success, AES-256-CBC, and
  PPK v3 Argon2d/i/id. The PPK v1 header cases deliberately exercise SSHJ's historic,
  header-compatible reader behavior, with mandatory v2-style MAC verification.
  Rust tests additionally check historical v1 `Private-Hash` and private-only
  MAC known answers, including RSA public/private consistency. The verbatim
  upstream v3 ECDSA file independently checks the empty-key MAC.

`FROZEN_UPSTREAM` means a fixture is copied verbatim from an independently
maintained upstream corpus. `FROZEN_DERIVED` identifies a byte-stable
compatibility derivative. `FROZEN_GENERATED` identifies deterministic bytes
from the checked-in test-only generator.

## Provenance and regeneration

OpenSSH fixtures originate in the repository's pinned, patched `ssh-key`
0.6.7 test corpus at
`thirdParty/rust/ssh-key-0.6.7-keyguard/tests/examples`. The
encrypted RSA case is a fixed `ssh-keygen` AES-256-CTR conversion of that
upstream RSA key. Its test passphrase is `hunter42`. The
`id_mldsa44_ed25519*` keys come from the same corpus and were generated with
OpenSSH 10.6p1 `ssh-keygen -t mldsa44-ed25519`; the AES-256-CTR copy uses the
passphrase `keyguard`.

The ECDSA rows whose provenance is `keyguard-crypto-core-ssh-ecdsa` are
verbatim copies from
`util/crypto/rust/crates/keyguard-crypto-core/tests/fixtures/ssh-ecdsa`,
renamed to this layout. Its README records the OpenSSH 10.6p1, OpenSSL 4.1.0
and PuTTY 0.85 commands that generated them. Their passphrase is
`keyguard-test`. The ECDSA goldens come from `ssh-keygen -y` and
`ssh-keygen -l -E sha256` (OpenSSH_10.6p1), and from
`puttygen -O public-openssh` (PuTTY 0.85) for the upstream PPK file.

The representative PEM and PuTTY fixtures originate in SSHJ tag `v0.40.0`
under `src/test/resources/keyformats`, `src/test/resources/keytypes`, and
`PuTTYKeyFileTest`. SSHJ is Apache-2.0 licensed. The PPK v1 files are
explicitly marked derivatives of v2 payloads; changing the version header is
the compatibility behavior under test. The unencrypted PPK v3 derivatives
have a valid v3 HMAC-SHA256 recomputed over the canonical PPK fields with an
empty MAC key. The generator uses an equivalent zero-filled HMAC block because
JCE rejects empty `SecretKeySpec` keys.

`common/src/desktopTest/fixtures/ssh-import-corpus/GenerateSshImportCorpus.java`
is not part of a Gradle source set. With JDK 21 and BC 1.84 `bcprov`,
`bcpkix`, and `bcutil` on the classpath, it deterministically regenerates
the 42 legacy PEM files, 14 PBES2 files, two unencrypted PPK v3 files, and the
encrypted PPK v1 header-compatibility file. Run it twice into separate
temporary directories and require a byte-for-byte diff before replacing any
fixture or checksum.

BC is intentionally permitted here as a test oracle and deterministic fixture
encoder. No production source or generated runtime package may depend on it.
The corpus and compatibility test contain no SSHJ imports or helpers, so SSHJ
can be removed from both production and test dependency graphs.
