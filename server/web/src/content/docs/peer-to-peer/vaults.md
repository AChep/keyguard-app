---
title: Private and shared vaults
description: Set up a peer-to-peer account, pair your devices and check which changes still need to sync.
section: accounts
type: feature
toc: true
order: 10
platforms: all
stage: beta
related: [peer-to-peer/shared-collections, peer-to-peer/recover-from-a-lost-device, troubleshoot-peer-to-peer-sync, protocol/security, backups, self-host-relay]
---

Peer-to-peer accounts keep your vaults on your devices and sync changes
between them. You choose which devices to pair for each account.

- [Create a vault](#create-a-vault) for yourself or a group.
- [Add a device](#add-a-device) if you have the vault on another device.
- [Join a shared vault](/docs/peer-to-peer/shared-collections/#join-a-shared-vault) if the owner invited you.
- [Recover from a lost device](/docs/peer-to-peer/recover-from-a-lost-device/) if a device is missing or stolen.

To sync app settings, see [Linked devices](/docs/linked-devices/).

### Before you begin

- If **Add account** is missing or you plan to pair devices, check the
  account limit and relay requirements in [Premium](/docs/premium/#features).
- Have the app password ready on the device receiving the vault. It protects
  the keys that the device stores.
- To use your own relay, follow [Self-host a relay server](/docs/self-host-relay/).
  You can switch relays later.

## Peer-to-peer account types

| Vault type | Who can use it |
| --- | --- |
| **Private vault** | Only you, on your devices. |
| **Shared vault** | The owner invites guests and chooses which collections each guest can view or edit. |

For details on who can read your data and how each device checks changes,
see the [Peer-to-peer security model](/docs/protocol/security/).

Keep a separate backup. A deletion can sync to every device, and a private
vault has no recovery code. See [Automatic backups](/docs/backups/).

## Create a vault

Choose **Shared vault** if you might invite someone later. You can't turn
a private vault into a shared vault.

1. On the empty vault screen or in **Settings > Add account**, select
   **Private vault** or **Shared vault**.
2. Enter a **Name**. In a shared vault, guests see this name.
3. To change the defaults, open **Relay server**. Enter your relay URL and
   optional access token, or select **Copy settings from Linked devices**.
   This copies the relay and ICE URLs, access token and relay storage setting
   once. Select **Save**.
4. Select **Add**.
5. Enter this device's app password. The new account appears in **Settings**.

For a shared vault, [save your recovery code](/docs/peer-to-peer/shared-collections/#save-your-recovery-code)
before inviting anyone. [Create a collection](/docs/peer-to-peer/shared-collections/#create-a-collection)
to start adding items.

## Approve changes

Adding a device, changing access or permanently deleting items needs a
fresh approval. Review the change first. When asked, enter your app password
or confirm with biometrics. To switch methods, select **Use app password**
in the biometric prompt.

On supported Android devices, open the account in **Settings** and select
**Key protection**. Select **Approve changes with biometrics**, enter your
app password and confirm with biometrics. Anyone who can pass that biometric
check can add another device to your account.

This setting applies to one account on this device. You can turn it off
under **Key protection**. Changing the app password keeps it on. Unlocking
the app with biometrics is a separate setting.

If you see **Update key protection**, enter your current app password and
the earlier password that protected the affected key or recovery code.
Repeat if another secret needs a different password.

## Add a device

Add each vault separately. Use these steps only for your own devices.

If someone invited you,
follow [Join a shared vault](/docs/peer-to-peer/shared-collections/#join-a-shared-vault).
If you no longer have the original device, see
[Recover from a lost device](/docs/peer-to-peer/recover-from-a-lost-device/).

**For a linked device**, turn on relay storage for all
[linked devices](/docs/linked-devices/#how-syncing-works). The two devices
can connect at different times.

1. Open the vault in **Settings**. Select the device count, then
   **Add this account to another device**.
2. Check the target device and its fingerprint. Select **Send invitation**
   and approve access. Wait for **Sent** before closing Keyguard.
3. On that device, open the sync status and select **Review** beside
   **Vault invitations**, or open **Settings > Linked devices > Vault invitations**.
   Check the sender and relay. Select **Accept** before the invitation expires.
   If the vault uses a different relay, enter its access token if required.
   Enter this device's app password and keep Keyguard open until it shows
   **Acceptance sent**.
4. Open Keyguard again on the sending device so it learns about the new
   device. Vault items arrive through normal vault sync. Select **Waiting for
   first sync** to check progress or sync again. If vault relay storage is
   off, keep both devices online while syncing.

Invitations expire within seven days. Choose **Send again** to replace an
expired invitation or one the relay removed early. If the sender couldn't
confirm the new device, accept a fresh invitation for the same vault
and person. Your local items and relay settings stay on the new device.

If you deleted the vault on the receiving device, open **Your devices** on
the sender. Remove the old device from this vault before inviting it again.

Each prepared device has a spare receiving key for
one offline retry. If no key remains, unlock the receiving device with its
app password while online before trying again.

Sending authorizes the device to act as you. Withdrawing the invitation
can't revoke a copy the device already received. Manage enrolled devices
in the vault separately.

**To use a pairing code**, keep both devices online. Either device can show
the code. Let the one with a camera scan it.

1. On the device that has the vault, open the account in **Settings**.
2. Select the card with your device count.
3. Select **Add this account to another device**. If you have linked devices,
   then select **Use a pairing code**.
4. On the new device, in **Settings > Add account**, select the same vault type.
   If you use your own relay and will show the code here, set it in
   **Relay server** first.
5. Select **Add from another device**.
6. Select **Show a code** on one device and **Scan a code** on the other.
   The new device asks for its app password before it shows a code or
   after it scans one.
7. Scan the code. If you paste it into **Pairing code**, select **Continue**.
   If asked for a relay access token, verify the relay address before entering it.
8. The scanning device shows six digits. Enter them into **Digits** on the
   other device and select **Continue**.
9. When the other device shows **The digits match**, select **Yes, they match**
   on the scanning device. If it rejects the correct digits, select **No** and stop.
10. On the device that has the vault, approve the new device.
11. When **Devices linked** appears, select **Done** on both devices.

Keep Keyguard open and unlocked on both devices until the first sync finishes.
If pairing fails, see [The devices won't pair](/docs/troubleshoot-peer-to-peer-sync/#the-devices-wont-pair).

## Check sync

Keyguard syncs while open and unlocked. The relay helps devices find
each other and forwards encrypted changes when needed.

1. In **Settings**, open the account and select its sync status.
2. Select **Sync now**.

On Android and desktop, select a device in **Sync**. **Waiting to send**
lists queued changes. The relay may still hold sent changes.
**Received changes** shows when each group's oldest change arrived, if known.

**Items waiting** lists missing values and earlier edits.

Open **Change history** near the item's revision date. The latest edits
received appear first. Select one for the editing device's time.

With **Relay storage** on for both devices, Keyguard's relay can hold
encrypted changes for up to seven days. New devices inherit this setting.

To switch relays, open **Sync > Relay server**, enter the new URL and
access token if required, then select **Save**. Repeat on every device in
the vault. Clear **Relay URL** to return to Keyguard's relay.

To sync only while another device is online, turn off **Relay storage**
and select **Save**. Other devices keep their settings.

In **Sync > Auto-download attachments**, choose which files to
download on this device. The default is **Up to 4 MiB**. See
[Attachments](/docs/attachments/).

For missing items or files, see
[Troubleshoot peer-to-peer sync](/docs/troubleshoot-peer-to-peer-sync/).

## Resolve a conflict

Devices can be **In sync** and still have conflicting versions.
See [Sync and conflict resolution](/docs/sync-and-conflicts/#peer-to-peer-accounts).

1. On Android or desktop, select an item in **Sync > Review conflicts**.
   Or select **Review conflicts** on an item marked **Conflicting changes**.
2. Select **Show versions** to compare values, authors and devices.
3. Select **Keep this version** under the value you want, then confirm.
   Your choice syncs as a new edit to that field.

You need edit access and all versions to choose one. If a value hasn't
arrived, unlock another device with the change and select **Sync now**.
**Retry** checks this device again.

## Replace a device

Use **Remove as replaced** for a device you still control. For a missing or
stolen device, see
[Recover from a lost device](/docs/peer-to-peer/recover-from-a-lost-device/).

Repeat these steps for each account on the old device.

1. Follow [Add a device](#add-a-device) to pair the new device.
2. Check that your items and files are available on the new device.
3. On the new device, open the account in **Settings**.
4. Select the card with your device count.
5. Open the three-dot menu next to the old device.
6. Select **Remove as replaced**.
7. Check the device name, select **Continue**, then approve the removal.

The old device stops syncing this account. Its edits stay valid. If you own
the vault and later lose that device, find it under **Your devices > Removed devices**.
Open its three-dot menu and select **Cut off**. Review the latest edits
before you approve. Edits that haven't reached you may disappear.

**Remove this device** keeps a read-only copy on the device where you
select it. It doesn't notify your other devices.

## Verify

To check that both devices have the same vault, compare their fingerprints.

1. On each device, open the account in **Settings**.
2. Under **Security**, select **Fingerprint**.
3. Compare all six groups of digits. They should match.

## Limitations

| Build | Limitation |
| --- | --- |
| Native macOS app | Use the DMG build to add a peer-to-peer account. |
