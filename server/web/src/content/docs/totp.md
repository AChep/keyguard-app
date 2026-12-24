---
title: One-time passwords
description: "Store authenticator keys in login items and use TOTP, HOTP, Steam and mOTP codes."
section: vault
type: feature
order: 40
platforms: [android, wear-os, ios, linux, macos, windows]
related: [items, autofill, wear-os]
---

A login item can hold an authenticator key. Keyguard then shows the item's
current one-time password next to its username and password, and the key
syncs with the item to your other devices.

:::note
One vault unlock protects both the password and its second factor. For your
most critical accounts, keep the second factor in a separate app or on a
hardware key.
:::

## Add an authenticator key

In the vault, select **Scan QR code** above **Recents** on Android or in
the toolbar on iPhone. Scan the setup code. Choose a suggested login,
search for another login, or select an account under **New item**.
Review the destination before saving. Replacing an authenticator key
changes which codes Keyguard generates for that login.

If you have an image of the setup code, choose **Load from a file** in the
scanner. On Linux and Windows, select **Load from a file** above **Recents**
in the vault.

To enter the key manually, follow these steps.

1. Open the login item and select the edit (pencil) icon.
2. In **Authenticator key**, enter a full `otpauth://`, `steam://` or
   `motp://` URI, or only the secret key.
3. Select **Save**. The item shows the current code.

To read the key from a QR code instead, select the scan button in the
**Authenticator key** field:

| Option | Platforms | Reads the QR code from |
| --- | --- | --- |
| **Scan QR code** | Android, iOS | The camera |
| **Load from a file** | Android, Linux, macOS, Windows | An image file, such as a screenshot |

### From Google Authenticator

Keyguard supports the QR codes that Google Authenticator exports.

On Android, you can also start an import from **Scan QR code** in the vault.
On iPhone, choose an account from the scanned code and save its key. Repeat
for each account and each code.

To move several accounts at once on Android or desktop:

1. In Google Authenticator, start an export and select the accounts to move.
2. On the screen of the account the new items go to, select
   **Import from another app > Google Authenticator**.
3. Add every QR code that Google Authenticator shows: scan it, load a
   screenshot, or paste its `otpauth-migration://` link. Keyguard warns
   if a code of the export is missing.
4. Select an account to choose **New item** or **Existing item…**. Clear its
   check box to leave it out. Accounts already in the vault start cleared.
5. Select **Import**, then confirm.

A new item is a login named after the issuer, with the account name as its
username. Adding an account to an existing item replaces that item's
authenticator key.

To add a single account, scan the code in a login's **Authenticator key**
field. If the code holds several accounts, Keyguard asks which one to use.
A pasted `otpauth-migration://` link isn't converted there.

## Use a code

The item shows the current code, a countdown and the next code. The code's
menu has these actions:

- **Copy one-time password** copies the current code.
- **Copy secret key** copies the authenticator key.
- **Show as Barcode** shows the key as a QR code, so another authenticator
  app can scan it. See
  [QR codes and large type](/docs/items/#qr-codes-and-large-type).

When autofill fills a login, Keyguard copies its one-time password to the
clipboard. To stop this, turn off
**Auto-copy one-time passwords** in **Settings > Autofill**.

## Code types

| Type | Key format | Code |
| --- | --- | --- |
| TOTP | `otpauth://totp/…`, or a bare secret key | SHA-1 (default), SHA-256 or SHA-512; 1–9 digits (default 6); custom period (default 30 seconds) |
| HOTP | `otpauth://hotp/…` | Counter-based, with the same algorithms and digits as TOTP |
| Steam Guard | `steam://…` | 5 characters, every 30 seconds |
| mOTP | `motp://…` | 6 characters, every 10 seconds, with PIN support |
