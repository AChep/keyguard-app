# Import corpus

Export files written by the real exporters of other apps, and by Keyguard
itself, frozen so that `ImportCorpusTest` checks the importers against them
without Docker, servers or accounts. Every value in them is synthetic. The
passwords in `manifest.tsv` and the private keys in `pass-keys/` are public
test material and must never be reused.

## Files

| Resource | Written by | Notes |
| --- | --- | --- |
| `bitwarden/vault.csv` | Bitwarden CLI, `--format csv` | Logins and notes only, as the format allows. |
| `bitwarden/vault.json` | Bitwarden CLI, `--format json` | Every item type of the seed. |
| `bitwarden/vault-protected-pbkdf2.json` | Bitwarden CLI, `--format encrypted_json --password` | PBKDF2 account. |
| `bitwarden/vault-protected-argon2id.json` | the same, Argon2id account | Present only if the export follows the account KDF. |
| `bitwarden/vault-account-encrypted.json` | Bitwarden CLI, `--format encrypted_json` | Locked to the account: the import must refuse it. |
| `keepassxc/database.csv` | `keepassxc-cli export --format csv` | From `seed/keepassxc.xml`. |
| `keepassxc/database.kdbx` | `keepassxc-cli import`, then `attachment-import` | The database the CSV comes from, with one attachment. |
| `keyguard/export.zip` | Keyguard's exporter | Password-protected, with one attachment. |
| `pass/pass-cli.zip` | `pass` 1.7.4 and GnuPG 2.5 | From `seed/pass.json`; `zip -r <out> . -x '.git/*'` inside the store. |
| `pass/pass-cli-wrapped.zip` | the same store | `zip -r <out> .password-store`: keeps the folder and its `.git`. |
| `pass/gopass.zip` | `gopass` 1.17 and GnuPG 2.4 | From `seed/gopass.json`; `zip -r <out> root -x 'root/.git/*'`. |
| `pass/pass-import.zip` | `pass-import` 3.5, `pass` and GnuPG 2.4 | From `seed/pass-import.csv`. |

- `manifest.tsv` holds what each file must import as. It is written by hand:
  the expectations come from the seeds, not from the importer.
- `provenance.tsv` records the exporter and version of every file. The
  generators write it. For the pass stores, `server` names the GnuPG (and
  pass) that wrote the files.
- `checksums.sha256` pins the bytes of every export.
- `pass-keys/` holds the passphrase-less private keys that decrypt the pass
  stores, armored, and `keys.tsv` their fingerprints. `ed25519.asc`
  (ed25519/cv25519) has GnuPG 2.5's default preferences, AEAD included;
  `rsa3072.asc` has none, like a key made before GnuPG 2.3. The stores also
  hold files for a third key that is thrown away, so they cannot be
  decrypted.

## What the real exporters do

Behavior observed in these files that hand-written fixtures would not show:

- Bitwarden's JSON export lists no attachments at all, not even their
  names, so nothing in it is counted as a skipped attachment.
- Bitwarden keeps archived items in every export, with the date in
  `archivedDate`; the CSV has that column only since item archiving.
- Bitwarden's CSV export writes a linked custom field as `Login: undefined`,
  leaves out cards, identities and SSH keys, and ends records with CRLF while
  line breaks inside a quoted cell stay LF.
- A password-protected Bitwarden export uses the KDF of the account that
  made it, Argon2id included.
- KeePassXC writes the entries of the Recycle Bin as an ordinary
  `<root>/Recycle Bin` group, so they import as live items in a
  `Recycle Bin` folder.
- KeePassXC writes neither custom attributes nor entry history to CSV, and
  keeps an empty title empty.
- GnuPG 2.5 encrypts to the ed25519 key with the LibrePGP OCB packet
  (tag 20). Files for the RSA key, and files for both keys, use SEIPD v1
  (tag 18). Debian's GnuPG 2.4.7, under gopass and pass-import, writes
  SEIPD v1 even for the ed25519 key.
- pass writes binary OpenPGP; only `PASSWORD_STORE_GPG_OPTS=--armor` makes
  it armor a file. With `--throw-keyids` the recipient's key ID is zero.
- `pass insert -m` stores the bytes as given: CRLF, no final newline, or
  an empty file. `pass generate --in-place` replaces line 1 only, with
  punctuation such as `\` and a backtick.
- `pass git init` adds `.gitattributes` next to `.gpg-id`, so a store
  zipped without `.git/` still holds a dot file at its root.
- The `zip` of macOS stores UTF-8 names without the UTF-8 flag or a Unicode
  path field. A reader that follows the ZIP spec decodes them as CP437:
  `Persönlich/Bücherei.gpg` reads as `Pers├╢nlich/B├╝cherei.gpg`. Keyguard's
  readers take such a name as UTF-8 when its bytes are valid UTF-8.
- gopass writes the long key ID, `0x…`, to `.gpg-id`, even when given a
  fingerprint. It exports armored public keys to `.public-keys/`, and
  `gopass create` copies its templates to `.gopass/create/`.
- gopass appends a newline to a one-line `insert`. `insert <secret> <key>`
  appends `key: value` and leaves every other line as it was. Given the
  key `otpauth`, it writes `otpauth: otpauth://…`. It keeps a YAML body
  after `---` byte for byte.
- `gopass fscopy` keeps the file name, `recovery.bin.gpg`, without `.b64`.
  Line 1 is empty, then `Content-Disposition: attachment; filename="…"`,
  `Content-Transfer-Encoding: Base64` and the base64 on one line.
- `gopass passkey create` writes `passkeys/<rp-id>/<user>` with an empty
  line 1 and one `passkey: {…}` line, which holds the private key.
- The website wizard of `gopass create` writes
  `websites/<host>/<username>` with `url:` before `username:`.
- pass-import writes `login:`, `email:`, `url:`, `comments:`, then the
  bare otpauth URI. A multi-line comment goes on as plain lines after
  `comments:`, and a title keeps its spaces.

## Regenerating

The seeds and generators live in
`common/src/desktopTest/fixtures/import-corpus/`, outside any source set.
Regeneration changes bytes even when nothing else changed (identifiers,
dates, random salts), so review the diff, then commit the files, the
provenance and the checksums together. The tests check what the files
import as, not their bytes.

1. Keyguard, with Gradle only:

   ```bash
   ./gradlew :common:importCorpusKeyguard
   ```

2. Bitwarden and KeePassXC, with Docker only. The compose file pins
   Vaultwarden and the generator image pins the Bitwarden CLI and
   KeePassXC; `all` also rewrites `checksums.sha256`:

   ```bash
   docker compose -f common/src/desktopTest/fixtures/import-corpus/compose.yaml run --rm --build generator all
   docker compose -f common/src/desktopTest/fixtures/import-corpus/compose.yaml down -v
   ```

3. The pass stores, with `pass`, GnuPG and `zip` on the host for
   `pass-cli`, and Docker for the rest. `pass.Dockerfile` pins gopass by
   version and digest, and pass-import by version; the tools run there
   without network. `all` also rewrites `checksums.sha256`:

   ```bash
   python3 common/src/desktopTest/fixtures/import-corpus/generate_pass.py all
   ```

   Each tool runs with a temporary `HOME`, GnuPG home, password store and
   git configuration, never the user's. pass prefers a `gpg2` on `PATH`,
   such as GPG Suite's GnuPG 2.2, so the generator points `gpg2` at the
   first `gpg`. `generate_pass.py keys` makes new keys; regenerate every
   store after it. The image stays as `keyguard-import-corpus-pass` until
   `docker rmi` removes it.

4. After regenerating only the Keyguard file, refresh the checksums; this
   needs nothing but Python 3:

   ```bash
   python3 common/src/desktopTest/fixtures/import-corpus/generate.py checksums
   ```

The Bitwarden CLI cannot create accounts, so `generate.py` signs up on the
throwaway Vaultwarden the way the web vault does, and a successful
`bw login` confirms it. The CLI only talks to HTTPS servers, so a `certs`
step creates a throwaway CA for the `vaultwarden` host first.
