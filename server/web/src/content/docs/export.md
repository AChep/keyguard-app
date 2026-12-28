---
title: Export your vault
description: "Export items from Keyguard as an encrypted ZIP archive or a KeePass database, with or without attachments."
section: backup
type: how-to
order: 20
platforms: all
related: [migrating, credential-exchange, backups]
---

To take a copy of your items out of Keyguard, export them as a
password-protected ZIP archive or KeePass database.

:::note
You may not need an export to leave Keyguard. Bitwarden accounts stay usable in
the official Bitwarden apps, and KeePass databases stay `.kdbx` files that other
KeePass apps open. To copy items into another app on the same Android device,
use [Credential Exchange](/docs/credential-exchange/).
:::

## Export items

1. Start the export from one of these places:
   - The account's screen: **Export individual vault** or **Export vault**.
   - An item's menu: **Export…**.
2. Confirm access with your app password or biometrics.
3. Select **ZIP archive**, **ZIP archive + age** or **KeePass database (KDBX)**.
   For either ZIP format, turn on **Bitwarden compatibility** if you plan to import
   `vault.json` into Bitwarden. This adds tags as custom fields and uses `---`
   for passwordless logins whose name is blank or `--`. SSH keys missing a private
   key, public key, or fingerprint become secure notes. Custom fields keep the
   available key data, with private keys in hidden fields. The export lists
   password history newest first because Bitwarden imports only the first five
   entries per item.
4. Select **Continue**.
5. To export only some of the items, narrow them with the filters.
6. To include attached files, turn on **Export attachments**.
7. Select **Continue**.
8. Enter a password for the file and confirm it.
9. Select **Continue**.
10. Review the export, then select **Export**. Keyguard saves the file to your
    Downloads folder.

**Export individual vault** appears when you have items outside an
organization. It exports only those items. **Export vault** appears when
you have items in an organization or a shared vault. It includes all
items you can access in that account.

## Verify

### ZIP archive

Open `keyguard_export_<DATE>.zip` with a ZIP tool that
supports AES-256 encryption. Enter the archive password.

For **ZIP archive + age**, import the file with Keyguard.
To open it elsewhere, decrypt it with [age](https://age-encryption.org/), then extract the ZIP:

```sh
age --decrypt --output export.zip keyguard_export_<DATE>.zip.age
```

Enter the export password when prompted. The decrypted `export.zip` contains plaintext vault data; remove it after use.
Both archive formats contain the same entries. The age format uses scrypt to make password guessing more expensive.

| Entry | Contents |
| --- | --- |
| `vault.json` | Items, folders, collections and organizations, in an extended version of Bitwarden's JSON export format |
| `attachments/` | Attached files, if you turned on **Export attachments** |

### KeePass database

Open `keyguard_export_<DATE>.kdbx` in a KeePass-compatible app.
Enter the database password. Folders become groups, and attached files are
stored in the database. Organizations and collections aren't exported.
