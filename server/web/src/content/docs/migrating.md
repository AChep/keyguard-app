---
title: Import from another password manager
description: "Move your passwords into Keyguard from an export file, through Credential Exchange, or through a Bitwarden account."
section: backup
type: how-to
order: 10
platforms: all
related: [bitwarden/self-hosted, keepass, credential-exchange, totp, export]
---

To move your items into Keyguard, import your old password manager's export
file into one of your accounts.

### Before you begin

- An account to import into. See [Private and shared vaults](/docs/peer-to-peer/vaults/),
  [Connect to a Bitwarden server](/docs/bitwarden/self-hosted/) or
  [KeePass databases](/docs/keepass/).
- Saving the items follows the [Premium](/docs/premium/) rules.

## Export from your old password manager

| App | Where to export | Format in Keyguard |
| --- | --- | --- |
| Chrome, Edge, Brave, Opera, Vivaldi | **Export passwords** in the browser's password settings | Chrome |
| Firefox | **Export passwords** in the menu of the **Passwords** page | Firefox |
| Safari | **File > Export > Passwords** | Safari |
| Passwords app | **File > Export All Passwords to File** | Safari |
| 1Password | **File > Export**, format **1PUX**. The **CSV** format holds only logins and passwords. | 1Password |
| Bitwarden | **Tools > Export vault**, file format **.json**, **.json (Encrypted)** with **Password protected**, or **.csv** | Bitwarden |
| Dashlane | **Export to CSV** in the settings. The phone apps save a folder of CSV files; import them one at a time. | Dashlane |
| Enpass | **File > Export**, format **.json** | Enpass |
| KeePass, KeePassXC, KeePassDX, Strongbox | The `.kdbx` file | KeePass |
| Keeper | **Export**, format **CSV** | Keeper |
| Keyguard | [Export your vault](/docs/export/) | Keyguard |
| Keyguard backup | [Automatic backups](/docs/backups/#recover-data-from-a-backup) | Keyguard backup |
| LastPass | **Export** in the advanced account options | LastPass |
| NordPass | **Export Items** in the settings | NordPass |
| pass, gopass | [Import a pass store](#import-a-pass-store) | pass |
| Proton Pass | **Export** in the settings, as **ZIP** or **CSV**, not **PGP-encrypted** | Proton Pass |

Dashlane, Proton Pass and 1Password 1PUX archives must be unencrypted.
Keyguard exports and backups, and Bitwarden password-protected JSON exports,
support password entry during import.

Unencrypted exports hold your passwords in plain text. Delete them after the import.

Keyguard exports and backups, KeePass databases and 1Password 1PUX files can
include attachments. Other formats import without them. The review lists
what was skipped.

Peer-to-peer accounts reject the entire import if a selected item includes
an attachment. A shared vault also needs exactly one collection you can edit
to receive the items.

Archived items stay archived, and items in the trash return to the trash.

A Keyguard export or backup also brings GPG keys and environments. An
environment's references to other items are unset; set them again after the
import.

## Import the export file

1. Open the destination account. From the toolbar menu, select
   **Import from another app**.
2. Under **Export file**, select the format of your old password manager.
3. Select the export file.
4. If the file is password-protected, enter its password or key file.
5. Review the items. All items are selected; clear the ones you don't want.
6. Select **Import**. Keyguard saves the selected items, and the folders they
   need, to the account.

Keyguard doesn't remove duplicates. Importing the same file twice creates two
copies of every item and folder.

## Import a pass store

Keyguard decrypts pass and gopass entries with the GPG keys in your vault.

1. Add the private key the store is encrypted for as a **GPG Key** item, as
   [GPG keys](/docs/gpg-keys/) describes.
2. Zip the store folder without its Git history:

   ```sh
   cd ~/.password-store && zip -r ~/pass.zip . -x '.git/*'
   ```

   gopass keeps its store in `~/.local/share/gopass/stores/root`.
3. Follow [Import the export file](#import-the-export-file) and select
   **pass**.

Line 1 of an entry becomes the password. Lines such as `login:`, `url:` and
`otpauth://` fill in the username, websites and one-time password. Other lines
become notes. Passkeys from gopass, Android Password Store and Passless become
passkeys of a login. Keyguard imports P-256 passkeys from all three apps.
For gopass entries, it also accepts P-384, ML-DSA-44 and ML-DSA-65 keys.
ML-DSA keys must include a seed. Keyguard checks any expanded key against
the seed and stores only the seed.

The review shows which entries, gopass files and passkeys Keyguard skips.
Keyguard skips entries no vault key can decrypt and passkeys with unsupported
keys, including keys held by a TPM. See
[How Keyguard handles passkeys](/docs/passkeys/#how-keyguard-handles-passkeys).

## Import from another Android app

If your old password manager is on the same Android device and supports
Credential Exchange, follow
[Importing from another app](/docs/credential-exchange/#importing-from-another-app).

## Import from Google Authenticator

To move one-time passwords out of Google Authenticator, follow
[From Google Authenticator](/docs/totp/#from-google-authenticator).

## Import other formats through Bitwarden

The Bitwarden web vault reads the export formats of most password managers.

1. In your old password manager, export your data.
2. Sign in to your server's web vault:
   [vault.bitwarden.com](https://vault.bitwarden.com),
   [vault.bitwarden.eu](https://vault.bitwarden.eu), or your self-hosted
   server.
3. Select **Tools > Import data**.
4. Select your old password manager's format.
5. Import the exported file.
6. In Keyguard, sync the account. The items appear in your vault.

## Switch from the official Bitwarden apps

In Keyguard, sign in to the same account and server. Your vault syncs, and
Keyguard runs side by side with the official apps.

## Verify

In Keyguard, search for one of the imported items. It appears in the results.
