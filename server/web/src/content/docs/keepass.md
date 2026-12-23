---
title: KeePass databases
description: "Open, create and edit KeePass (KDBX) databases in Keyguard, and how their entries map to items."
section: accounts
type: feature
order: 30
platforms: [android, wear-os, linux, macos, windows]
stage: beta
related: [multi-account, sync-and-conflicts, backups]
---

Keyguard opens, creates and edits KeePass (KDBX) databases. The database is a
single encrypted file that you store and sync yourself, on this device, a WebDAV
server, S3-compatible storage or Google Drive.

### Before you begin

- A verified backup of your database. Keyguard's KeePass support isn't yet
  fully compatible with other KeePass clients.

## Open a database

1. In **Settings**, select **Add account**, then **KeePass**.
2. Under **Database location**, select **Local file**, **WebDAV**, **S3** or
   **Google Drive**.
   For WebDAV and S3, fill in the form from
   [Storage locations](#storage-locations) and select **Save**.
3. Select **Open a database**. For a local file, choose the `.kdbx` file. For
   Google Drive, sign in and select the database. For a database that another
   app created, select **Choose from Google Drive** instead.
4. Enter the database password, select **Select a key file**, or do both, as
   your database requires.
5. Select **Sign in**. The database's items appear in the vault.

On Android, a sync app such as Syncthing can replace the file and revoke
Keyguard's access. In the sync status, select **Restore access** and then
**Choose file** to select the same database at its original location.
Keyguard can restore access only if the file provider still identifies it
as the same document. If the password or key file changed too, enter the
new credentials when prompted.

If Keyguard cannot match the database to your saved items, it asks you to
confirm before syncing. Continue only if you recognize the original database.
Sync may write your pending changes to it.

For a database in local storage, you can also open **Database access** in
the account menu and select **Choose folder** when available. Choose the
folder that contains the database. Access survives file replacement, but
extends to every file and subfolder there. Use a dedicated folder.

## Create a database

1. In **Settings**, select **Add account**, then **KeePass**.
2. Under **Database location**, select **Local file**, **WebDAV**, **S3** or
   **Google Drive**.
   For WebDAV and S3, fill in the form from
   [Storage locations](#storage-locations) and select **Save**.
3. Select **Create a database**. For a local file, choose where to save it.
   For Google Drive, sign in, enter a **Folder** and a **Database name**, and
   select **Save**.
4. Enter a password for the new database. Optionally, select a key file with
   **Select a key file**.
5. Select **Sign in**. Keyguard creates the file in the KDBX 4 format and opens
   the empty database.

## Edit a database

Add, edit and delete items and folders as in any other account. Editing follows
the [Premium](/docs/premium/) rules. Keyguard writes the changes back into the
`.kdbx` file.

If the file changed elsewhere, Keyguard merges both versions as described in
[Sync and conflict resolution](/docs/sync-and-conflicts/).

:::caution
Keyguard writes to the file directly, without a server in between. Let your
sync tool finish before you edit the database on another device, and set up
[Automatic backups](/docs/backups/).
:::

## Storage locations

| Location | What you enter |
| --- | --- |
| **Local file** | A file on this device. Sync it with your own tool, such as Syncthing. |
| **WebDAV** | **WebDAV URL** of the `.kdbx` file to open or create, plus a username and password if the server needs them. |
| **S3** | **Bucket**, **Object key** ending in `.kdbx`, **Access key ID** and **Secret access key**. Leave **Endpoint URL** empty for Amazon S3. Keep **Path-style URLs** on for most self-hosted servers. |
| **Google Drive** | A Google account. To create a database, a **Folder** and a **Database name**. Keyguard creates the folder at the top of My Drive. To open a database, select it from the list, or find it with **Choose from Google Drive**. |

In the WebDAV and S3 forms, **Browse** picks the location on the server. The
credentials are for the storage server. Don't enter your database password
there.

Keyguard sees only the files and folders it created in Google Drive, and the
databases you choose with **Choose from Google Drive**. A database you choose
there also appears in the list on your other devices.

Keyguard saves a WebDAV database to a temporary file, then moves it over the
database. If the server can't move files, Keyguard uploads the database
directly. If saving still fails, turn off **Prefer WebDAV transactions** in
**Settings > Other**. Keyguard then always uploads directly.

## KDBX mapping

| KDBX | Keyguard |
| --- | --- |
| Groups | Folders |
| Entries | Items |
| Tags | Item tags. A `Favorite` tag marks a favorite. |
| No equivalent | Organizations, collections and sends. KeePass accounts don't have them. |

## Limitations

| Platform | Limitation |
| --- | --- |
| Wear OS | The watch can't open a database itself. See [Wear OS](/docs/wear-os/#limitations). |
