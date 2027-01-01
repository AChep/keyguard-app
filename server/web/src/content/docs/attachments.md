---
title: Attachments
description: "Attach files to vault items, download them, and preview images, text, GPG keys and ZIP archives without saving them to disk."
section: vault
type: feature
order: 90
platforms: [android, wear-os, linux, macos, windows]
related: [items]
---

Attach files such as a recovery code image or a key file to a vault item.
Keyguard previews common file types in memory, without saving them to disk.

## Add an attachment

1. Open the item and select the edit (pencil) icon.
2. In the **Attachments** section, select **Add more**.
3. Choose a file.
4. Select **Save**.

You can also drop files onto the edit screen to add them.

On Bitwarden and KeePass, the attachment shows **Pending upload** until
the next sync saves it to the account. [Private and shared vaults](/docs/peer-to-peer/vaults/)
save the file on this device. To transfer it, keep Keyguard open and
unlocked on both devices at the same time.

By default, each device downloads files up to 4 MiB. To change this for a
private or shared vault, select **Sync > Auto-download attachments**.

Raising the limit includes existing attachments.
Lowering it keeps files already downloaded. **On demand only** still lets
you open files and use the offline settings below.

## Download an attachment

1. Open the item and select the attachment.
2. Select **Download**.

You can also drag a synced attachment from Item details into another app.
Keyguard sends the file to the receiving app without a decrypted temporary copy.
The receiving app or the operating system may keep its own copy.

The **Downloads** screen in the vault's menu lists your downloads. Select
**Delete local file** to remove a downloaded copy.

| Platform | Saves to | Download |
| --- | --- | --- |
| Android | Keyguard's app storage | Continues in the background, and retries if it fails |
| Linux, macOS | `keyguard` in your Downloads folder | Runs while Keyguard is open |
| Windows | `ArtemChepurnyi\keyguard` in your Downloads folder | Runs while Keyguard is open |

On desktop, Keyguard adds a unique ID to each filename on disk so attachments
with the same name stay separate. The **Downloads** screen shows the original name.

After you restart Keyguard on desktop, the list clears and the files stay on
disk. Downloading the same attachment again creates another copy. Use your file
manager to delete earlier copies.

## Keep an attachment available offline

Keyguard can keep an encrypted copy of a synced attachment on this device.
Previews, drags, downloads, exports and backups then use the copy, so they work
without a network connection.

1. Open the item and select the attachment.
2. Select **Make available offline**. The attachment shows **Saving for offline
   use**, then **Available offline**.

The key stays in your vault, so the copy opens only while Keyguard is
unlocked. Each device updates its copies after sync. The **Downloads**
screen doesn't list them.

Keyguard stops keeping an attachment offline when you select **Remove
offline copy** or delete the attachment.

In private and shared vaults, offline access and sync use the same
encrypted file. Removing the offline copy keeps files you added or synced
automatically. Even after you delete an attachment, its file can stay
on the device while item history references it. Files opened on demand
can expire after 24 hours without use.

To clear temporary copies sooner, open the account in **Settings** and
select **Sync > Manage storage**. Open the menu next to a file and select
**Clear temporary copy**, or select **Clear cache** for all temporary copies.
To open a cleared file again, you need another device that still has it.

If the attachment shows **Couldn't save for offline use**, select **Retry**.

In **Settings > Other**, turn on **Make all attachments available offline** to
keep synced attachments offline, including new ones. Keyguard skips
attachments larger than **Maximum attachment size**, 8 MB by default.

**Download over** sets the networks the setting downloads on. By default,
**Unmetered networks only** skips networks the system reports as metered:
mobile data, hotspots, networks you mark as metered and Low Data Mode. Copies
you make by hand download on any network.

While the setting is on, attachments up to that size don't show
**Make available offline** or **Remove offline copy**. Turning it off, or
lowering the size, keeps attachments you made available offline by hand.

## Preview an attachment

1. Open the item and select the attachment.
2. Select **Preview**. Keyguard downloads the file into memory and shows it.

**Preview** appears once the attachment is uploaded, for files up to 8 MB of
the types below.

Markdown, CSV and TSV files open with **Source** and **Preview** tabs. Text,
Markdown and table previews have **Copy all** and **Wrap lines** buttons.

JSON (`.json`, `.jsonld`) opens as a collapsible **Tree**. Select an object or
array to expand it, or switch to **Source** to read the complete file. On Wear
OS, use the **Tree view** switch. **Copy all** copies the original source.
To copy one value, select it, or long-press its row. On desktop, you can also
select the row with the right mouse button. Objects and arrays copy as JSON.
Invalid JSON, duplicate property names, or files exceeding the tree limits
(1 MiB, 64 nested levels, or 10,000 values) open as source.

:::details[Preview file types]
| Kind | Files |
| --- | --- |
| GPG keys | `.asc`, `.gpg` and `.pgp` |
| Gzip | Any of these files compressed with Gzip, such as `.log.gz` or `.json.gz`, up to 8 MB uncompressed |
| Images | PNG, JPEG (including `.jfif` and `.jpe`), GIF, BMP, WebP, HEIC and HEIF |
| JSON | `.json` and `.jsonld`, with expandable objects and arrays |
| Markdown | `.md`, `.markdown`, `.mdown`, `.mdwn`, `.mkd`, `.mkdn` and `.mkdown` |
| PEM | `.pem` certificates, public keys and private key metadata |
| Tables | `.csv` and `.tsv` |
| Text | Plain text, code, configuration and data files, such as `.txt`, `.yaml`, `.env` and `.ovpn`, contacts (`.vcf`, `.vcard`), calendars (`.ics`, `.ifb`), and files named `Dockerfile`, `Makefile`, `README` or `LICENSE` |
| ZIP archives | `.zip`, `.jar`, `.apk`, `.epub` and `.cbz` |
:::

A GPG key preview lists each key's fingerprint, algorithm, expiry, subkeys and
user IDs. Secret keys open without their passphrase. Armored keys also have
**Source** and **Preview** tabs. An `.asc` file that is not a key, such as a
signature, opens as text.

A PEM preview inspects each block in `.pem` files, including X.509
certificates (subject, issuer, validity, serial number, SHA-256 fingerprint,
key type and CA status), public keys and private key metadata. Encrypted
private keys open without their passphrase. The **Preview** tab shows parsed
details and the **Source** tab shows the raw text, with copy available on the
**Source** tab. Wear OS shows the parsed details. A `.pem` text file with no
PEM blocks opens as text; binary data shows a decode error.

### Browse a ZIP archive

1. On a ZIP archive attachment, select **Preview**. Keyguard lists the archive's
   files and folders.
2. Select a folder to open it, or a file to preview it.
3. To save a file, select **Save file** next to it, and choose where to save
   it.

A file marked **Encrypted** asks for the **Archive password** first. Browsing
and previews stay in memory. Saving passes the file through temporary storage,
which Keyguard cleans up afterward.

JAR, APK, EPUB and CBZ files open as archives. Select their files to preview
supported images and text.

## Limitations

| Platform | Limitation |
| --- | --- |
| Wear OS | Attachments can't be kept available offline |
