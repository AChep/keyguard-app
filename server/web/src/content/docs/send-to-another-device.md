---
title: Send to another device
description: Send selected fields and attachments from one vault item on your phone to a browser or another Keyguard app.
section: vault
type: feature
toc: true
order: 80
platforms: [android, ios]
related: [vault-sharing, attachments, items, bitwarden/sends]
---

**Send to another device** copies selected fields and attachments from
one vault item to a browser or another Keyguard app. For example, you can
send a passport number and a scan while leaving the other fields on your phone.

### Before you begin

- Use a receiving device you trust and keep both devices online.
- Unlock the vault on your phone and allow Keyguard to use the camera.
  The receiving device doesn't need a camera.
- A browser can receive without a Keyguard account, app or extension.

| Action | Platforms |
| --- | --- |
| **Send to another device** | Android, iOS |
| **Receive from another device** | Android, iOS, Linux, macOS, Windows |

:::caution
Never scan a QR code someone sends you or enter your app password on a
webpage. In a browser, check for `https://keyguard.dev/receive/` in the
address bar. The six digits confirm the encrypted connection but can't
verify the website.
:::

## Connect the devices

1. On your phone, open **Vault > More > Send to another device**.
2. On the receiving device, display a QR code.
   - In a browser, open [Receive from your phone](/receive/) and select
     **Show QR code**.
   - In Keyguard, unlock the vault and select
     **Vault > More > Receive from another device**.
3. On your phone, select **Scan QR code** and scan the code within 2 minutes.
4. On the receiving device, enter the six digits shown on your phone.
5. Select **Verify code** in the browser or **Verify** in Keyguard.
6. Wait for "Code accepted" in the browser or **Confirm on the sending phone**
   in Keyguard.
7. On your phone, select **Yes, continue**.

Keep both screens open until the transfer finishes. If you started with
**Scan QR code** in the vault, check the receiving device and select
**Continue** before entering the digits.

## Send fields and attachments

1. On your phone, select an item. If **Auth re-prompt** is on, confirm
   your identity when prompted.
2. Under **Choose what to send**, select the fields and attachments you need.
   You can send a file on its own.
3. Select **Review selection**.
4. Check the fields and filenames. Make sure you're sending them to the
   right device. Use **Back** to change your selection.
5. Select **Send once**. Your phone shows **Item delivered** when the
   other device confirms receipt.

To stop a transfer, select **Cancel** on either device. If prompted,
select **End transfer**. The other device can keep data it already received.

:::platform{android}
If **Continue in background** appears, you can leave the transfer screen.
Select the **Sharing with another device** notification to return or **Stop**
to cancel. Locking your vault still stops the transfer.
:::

## Start from an open item

You can choose what to send before the timer starts.

1. In the item's menu, select **Send to another device**.
2. Select the fields and attachments.
3. Select **Connect device**.
4. Follow [Connect the devices](#connect-the-devices) from step 2.
   Keyguard opens **Review selection** for the item.
5. Check your selection and the receiving device, then select **Send once**.

## Use and clear the copy

When the transfer finishes, the receiving device shows **Item received**.
Clearing the temporary copy leaves clipboard contents, saved files and
saved vault items intact.

### In a browser

1. Select **Reveal** or **Copy** for a field, or **Download** for a file.
2. Select **Clear now** when you're done. The page clears the result
   automatically after 5 minutes.

### In Keyguard

You can copy individual fields or save files. If you have write access,
you can also save the selection as a new vault item.

1. Select **Save to vault**.
2. Review the fields, attachments, account and folder.
3. Select **Save**.

To clear the temporary copy, select **Clear**, leave the screen or lock
the vault.

## What you can send

Nothing is selected by default. Your phone encrypts each selected field's
label and value, and each selected file's name and contents. The item name
is a separate choice.

Keyguard's relay forwards the encrypted transfer without storing it. The
receiving device decrypts the copy locally and can't browse your vault or
request more data. To send another item, start with a new QR code.

| Item | Available data |
| --- | --- |
| Any item | Name, notes, URIs, custom fields other than linked fields, and synced attachments |
| Login | Username and password |
| Card, bank account, identity, driver's license or passport | Individual details, such as a card number, address line or expiration date |
| SSH or GPG key | Public key and fingerprint, plus the certificate for an SSH key |
| Environment | Variables with a literal value |

Keyguard leaves out passkeys, one-time passwords and their keys, password
history and private keys. It sends placeholders as stored text. Check notes,
custom fields and files for other secrets before sending.

## Transfer limits

| Per transfer | Maximum |
| --- | --- |
| Fields | 512 |
| Attachments | 5 files totaling 10 MiB |
| Field data and file details, including labels and filenames | 256 KiB combined after encoding |
| Selection and review after connecting | 3 minutes |
| Preparation and transfer after **Send once** | 3 minutes |

## Troubleshooting

### The QR code doesn't work

Use the camera in Keyguard to scan the other device's screen. Keyguard
won't accept a saved image for this transfer. If the code expires, select
**Show QR code** in the browser or **Retry** in Keyguard.

### An item or attachment is missing

Check whether the account is hidden or the item is archived or in the
trash. Collection permissions that hide passwords also prevent sharing.

For files marked **Pending upload**, sync the account and start again.
See [Attachments](/docs/attachments/).

### "Could not send this item"

An item change, a failed download or a size limit can stop the whole
transfer. Check the item and connection, then try a smaller selection
with a new QR code.

### "Delivery unconfirmed"

The phone sent data but didn't receive a confirmation. Check the receiving
device before trying again. Keyguard never resends automatically.
