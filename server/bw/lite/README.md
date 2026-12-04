# Bitwarden Lite

The official Bitwarden server and web vault in Docker, with SQLite and a [Mailpit](https://mailpit.axllent.org/)
mail catcher. Use it to check Keyguard against the official server and clients. For fast API-only
tests, use [Vaultwarden](../vaultwarden/README.md).

```bash
server/bw/bw lite start
```

- Web vault: <https://localhost:8001>
- Keyguard server: `https://127.0.0.1:8001`. Keyguard rejects the single-label `localhost`; both
  reach the same server.
- Mailpit: <http://127.0.0.1:8026>

All ports listen on loopback only.

## Commands

| Command                   | Effect                                                                             |
|---------------------------|------------------------------------------------------------------------------------|
| `start [--env KEY=VALUE]` | Starts the server, or restarts it with new settings. Waits up to 180 s for the API. |
| `stop`                    | Deletes the server and every account on it.                                         |
| `status`                  | Shows the containers and checks that the API and Identity answer.                  |
| `logs [-f]`               | Prints the server and mail logs.                                                   |
| `desktop`                 | Runs this worktree's Keyguard Desktop, trusting the server's certificate.          |

## Settings

[`lite.env`](lite.env) holds the server settings, including feature flags. `--env KEY=VALUE`
overrides one for a start; the next start without it goes back to `lite.env`. Accounts and keys
are kept in a Docker volume until `stop`.

`start` creates `.session/` with the installation ID and key and a self-signed certificate for
`localhost` and `127.0.0.1`. It prints the certificate's fingerprint. Accept it in the browser:
the web vault needs HTTPS. `stop` deletes `.session/`, so a new server needs a new exception.

The installation is not registered with Bitwarden's cloud: no push notifications and no paid
features.

## Keyguard Desktop

`desktop` runs `:desktopApp:run` with a copy of the JVM trust store that also trusts the
server's certificate. Only that app run uses it. Quit a running development build first:
Keyguard would hand over to it, with its old trust settings.

Add the account with **Custom (self-hosted)** and `https://127.0.0.1:8001`.

## Accounts

Register in the web vault at <https://localhost:8001/#/signup>. Verification links and codes are
in Mailpit. A signup token expires after 15 minutes; start over from the signup page to get a new
one.

## Testing account encryption v2

`lite.env` turns on v2 for new accounts. To upgrade an existing account instead, start with
`--env Features__FlagValues__force-upgrade-v2-encryption=true`, then sign out of the web vault and
sign in again. Use a fresh password-based account: accounts with old attachments, account recovery
or emergency access may not be upgraded.

To check that an account is v2, look at `/api/sync` in the browser's Network panel:
`profile.accountKeys.securityState.securityVersion` is `2`.

### Test fixtures

The v2 test fixtures of Keyguard are captured from such an account. To capture them again, create
this account in the web vault, with these values exactly; the tests check them:

- Account `fixture@keyguard.test`, master password `Keyguard fixture password 1`.
- Folder `Fixture folder`.
- Login `Fixture login` in that folder: username `fixture-user`, password `fixture-password-1`,
  authenticator key `KEYGUARDFIXTURE2`, website `https://keyguard.test/login`, notes
  `Fixture notes`, a text field `fixture-text` = `text value`, a hidden field `fixture-hidden` =
  `hidden value` and a checkbox `fixture-flag`, checked. Save it, then change the password to
  `fixture-password-2`.
- Note `Fixture note` with the text `Fixture note body`.
- Card `Fixture card`: cardholder `Fixture Holder`, number `4111111111111111`, Visa, 12 / 2030,
  security code `123`.
- Identity `Fixture identity`: first name `Fixture`, last name `Person`, email
  `person@keyguard.test`.
- SSH key `Fixture SSH key`, with the key the web vault generates.

Then capture the account with Keyguard's own client:

```bash
./gradlew :integration:bitwardenE2eTest:captureBitwardenV2Fixture --args="\
  --url https://127.0.0.1:8001 --email fixture@keyguard.test \
  --password 'Keyguard fixture password 1' \
  --ca $PWD/server/bw/lite/.session/tls/server.pem --out /tmp/v2-capture.json"
```

It fails unless the account is v2. Update `BitwardenV2TestVectors.kt` and
`util/crypto/rust/crates/keyguard-crypto-core/tests/fixtures/bitwarden_v2.txt` from the JSON.

## Testing item sends

Item sends share one vault item. They need the server flag and Premium:

1. Start with `--env Features__FlagValues__pm-34203-temporary-item-sharing=true`. Add
   `--env Features__FlagValues__pm-27278-v2-password-registration=false` to register an account
   that is not v2.
2. Register the account and log in to the web vault once. That first login checks the account's
   Premium license, finds none, and turns Premium off; the server repeats the check only once a
   day.
3. Turn Premium on in the database:

   ```bash
   docker exec keyguard-bw-lite-bitwarden-1 sqlite3 /etc/bitwarden/vault.db \
     "UPDATE User SET Premium=1, PremiumExpirationDate=NULL WHERE Email='<email>';"
   ```

4. Reload the web vault. An item's menu now has **Share via link**.

### Test fixtures

`BitwardenItemSendTestVectors.kt` holds item sends of two accounts, `send-v1@keyguard.test` (not
v2) and `send-v2@keyguard.test`, both with the master password `Keyguard fixture password 1`. Each
holds the folder, login, note, card and identity of the v2 fixture above (the login without the
password change), each shared to `recipient@keyguard.test, second@keyguard.test`, the note as a
one-time share. Capture each account with:

```bash
./gradlew :integration:bitwardenE2eTest:captureBitwardenItemSendFixture --args="\
  --url https://127.0.0.1:8001 --email send-v1@keyguard.test \
  --password 'Keyguard fixture password 1' \
  --ca $PWD/server/bw/lite/.session/tls/server.pem --out /tmp/item-send-v1.json"
```

## Testing bank accounts, driver's licenses and passports

Bank accounts (cipher type 6), driver's licenses (7) and passports (8) need the server flag. Start
with `--env Features__FlagValues__pm-32009-new-item-types=true`. If the web vault's **New** menu
has no **Bank account**, the pinned image predates it: update the pin, see [Image pins](#image-pins).
Keyguard edits these types but doesn't create them; debug builds also offer them under
**New item**. In a v2 account and in one that is not v2,
check that editing, copying to another account, favorite, folder, archive, trash, restore and a
backup restore keep every field. For a license or a passport, also check that its dates stay
`YYYY-MM-DD`.

### Test fixtures

The sealed-document tests in `CipherBlobTest.kt` use a bank account captured from the pinned
server. To capture it again, start with the flag above and create it in the
`send-v2@keyguard.test` account of the item send fixtures, with these values exactly:

- Bank account `Fixture bank account`, notes `Fixture bank notes`.
- Bank name `Fixture Savings Bank`, name on account `Fixture Holder`, account type **Savings**.
- Account number `0012345678`, routing number `110000000`, branch number `0007`, PIN `4321`.
- SWIFT code `FIXTGB2LXXX`, IBAN `GB82WEST12345698765432`, phone `+1 555 0199`.

Then capture the account:

```bash
./gradlew :integration:bitwardenE2eTest:captureBitwardenV2Fixture --args="\
  --url https://127.0.0.1:8001 --email send-v2@keyguard.test \
  --password 'Keyguard fixture password 1' \
  --ca $PWD/server/bw/lite/.session/tls/server.pem --out /tmp/bank-capture.json"
```

Update the `bankAccount` entry of `BitwardenV2TestVectors.kt` from the JSON: the cipher's
`contentEncryptionKey` and the `envelope` of its `data`.

The driver's license tests in `CipherBlobTest.kt` and `CipherDecoderTest.kt` use a license
captured from the pinned server the same way. Create it in `send-v2@keyguard.test` (sealed) and in
`send-v1@keyguard.test` (sealed field by field), with these values exactly:

- Driver's license `Fixture driver's license`, notes `Fixture license notes`.
- First name `Fixture`, middle name `Middle`, last name `Holder`.
- Date of birth `1990-02-03`, license number `D0012345`.
- Issuing country `NL`, issuing state `Noord-Holland`, issuing authority `Fixture Licensing Office`.
- Issue date `2021-04-05`, expiration date `2031-04-05`, license class `B`.

Capture `send-v2@keyguard.test` with the command above, and update the `driversLicense` entry of
`BitwardenV2TestVectors.kt`. Capture `send-v1@keyguard.test`, which is not v2, with:

```bash
./gradlew :integration:bitwardenE2eTest:captureBitwardenCipherFixture --args="\
  --url https://127.0.0.1:8001 --email send-v1@keyguard.test \
  --password 'Keyguard fixture password 1' \
  --ca $PWD/server/bw/lite/.session/tls/server.pem --out /tmp/license-capture.json"
```

Update `CipherDecoderTest.kt` from the JSON: the type 7 cipher and its `key`.

The passport tests use a passport captured the same way. Create it in `send-v2@keyguard.test` and
in `send-v1@keyguard.test`, with these values exactly:

- Passport `Fixture passport`, notes `Fixture passport notes`.
- First name `Fixture`, last name `Holder`, sex `X`.
- Birth date `1988-07-09`, birth place `Fixture City`, nationality `Dutch`.
- Passport number `0F1234567`, passport type `P`, national identification number `000123456`.
- Issuing country `NL`, issuing authority `Fixture Passport Office`.
- Issue date `2022-06-07`, expiration date `2032-06-07`.

Capture both accounts with the commands above. Update the `passport` entry of
`BitwardenV2TestVectors.kt` from `send-v2@keyguard.test`, and the type 8 cipher and its `key` in
`CipherDecoderTest.kt` from `send-v1@keyguard.test`.

## Image pins

[`compose.yaml`](compose.yaml) pins Bitwarden Lite, which includes the server and web vault, and
Mailpit, by multi-architecture index digest. To update a pin:

```bash
docker buildx imagetools inspect ghcr.io/bitwarden/lite:<tag>
```

Then start a fresh server and register an account to check it.
