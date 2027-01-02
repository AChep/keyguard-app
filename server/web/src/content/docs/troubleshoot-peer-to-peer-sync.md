---
title: Troubleshoot peer-to-peer sync
description: Fix pairing problems, missing changes and attachments that won't download in private and shared vaults.
section: sync
type: troubleshooting
toc: true
order: 40
platforms: all
stage: beta
related: [peer-to-peer/vaults, peer-to-peer/shared-collections, peer-to-peer/recover-from-a-lost-device, self-host-relay]
---

Use these fixes for pairing and sync problems with [private and shared vaults](/docs/peer-to-peer/vaults/).

## The devices won't pair

Each pairing code works once and for only one kind of pairing.

Use a code from the vault. [Linked devices](/docs/linked-devices/) uses
a separate code to sync app settings.

| Where the code comes from | Select on the new device | Code expires after |
| --- | --- | --- |
| Your device that has the vault ([Add a device](/docs/peer-to-peer/vaults/#add-a-device)) | **Add from another device > Scan a code** | 3 minutes |
| Your new device ([Add a device](/docs/peer-to-peer/vaults/#add-a-device)) | **Add from another device > Show a code** | 3 minutes |
| The vault owner ([Invite a person](/docs/peer-to-peer/shared-collections/#invite-a-person)) | **Accept an invitation** | 1 hour |
| A member who selects **Help someone recover** ([Recover a shared vault](/docs/peer-to-peer/recover-from-a-lost-device/#recover-a-shared-vault)) | **Use a recovery code** | 3 minutes |

- If Keyguard asks for [Premium](/docs/premium/#features), check the account
  limit on the joining device. For a device addition or invitation through
  Keyguard's relay, also check the purchase on both devices. A code from the
  new device uses the relay chosen in **Relay server** on that device.
- If the code expires or password confirmation times out, select **New code**
  on the device that showed it.
- If the device that showed the code rejects the correct digits, select **No**
  on the other device. Check who showed the code before you try again.
- If Keyguard warns that the account history is close to the pairing limit,
  add a device soon. If it's already too large, try another active device
  of yours with less history.

## The new device is waiting for confirmation

After an invitation or recovery, the new device can show the account before
another device confirms it.

1. Keep Keyguard open and unlocked on both devices while they're online.
2. On the new device, open the account in **Settings**.
3. Select **Sync now**.

If the warning stays and the other device reported a failure, you may need
to join or recover again. **Signing out deletes the local copy.**

1. Check that you can get another invitation or still have your recovery code and a helper.
2. Save any unsynced changes elsewhere.
3. On the new device, select **Sign out** from the account's menu.
4. Follow [Join a shared vault](/docs/peer-to-peer/shared-collections/#join-a-shared-vault)
   or [Recover a shared vault](/docs/peer-to-peer/recover-from-a-lost-device/#recover-a-shared-vault).

## A shared vault is empty after joining

The owner grants access to each collection separately from the invitation.

Ask the owner to follow [Give access](/docs/peer-to-peer/shared-collections/#give-access)
for the collection you need.

## A password is out of date on another device

A device can show **In sync** after handing a change to the relay, before
the other device receives it.

1. Keep Keyguard open and unlocked on both devices while they're online.
2. On the device with the old password, open the account in **Settings**.
3. Select **Sync now**.

If the password still differs, [check sync](/docs/peer-to-peer/vaults/#check-sync)
on both devices.

| What you see | What to do |
| --- | --- |
| **Sync failed** | Select **Sync now** to try again. |
| **Sync versions didn’t match** | Update Keyguard on both devices. Open and unlock the vault on each device. |
| **Live sync only** | Relay storage is off on this device. Keep Keyguard open and unlocked on both devices while they're online. |
| **Waiting for changes** | On Android and desktop, open **Items waiting** and check **Missing values** first. You can still use the values under **Earlier changes**. |
| **Password unavailable** | Unlock Keyguard on another device that has the password. Select **Sync now** on this device. |
| **Other changes pending** | Some vault changes have no item to show. Keep Keyguard open and unlocked on both devices. |
| **Sync paused** or **The last sync didn’t finish exchanging data** | Keep Keyguard open and unlocked on both devices until they connect. |
| **Only on this device** | [Add a device](/docs/peer-to-peer/vaults/#add-a-device) to this account. |
| A number of changes next to a device, such as **12 changes** | On Android and desktop, select the device, then **Waiting to send**. Several changes can belong to one item. Unlock Keyguard on the receiving device. |
| **Relay size limit** next to a device | A message for that device is too large for relay storage. Keep Keyguard open and unlocked on both devices while they're online so they can sync live. |
| **Last mailbox check** reports a size limit or no storage | Keep both devices online together. Large changes and changes that expired on the relay need a live connection. |
| **Last mailbox check** says the relay asked Keyguard to wait | Wait until the time shown, if any. Keyguard can check again later. |
| **Waiting for a key**, **Waiting for a removal** or **Waiting for earlier changes** | Read the explanation under **Sync > Waiting on this device** or **Device details > Received changes**. Sync with a device that has the missing key, removal or earlier edit. If no device has it, the change can't sync. |
| **Waiting for the next sync** | Select **Sync now** to check again. |
| **Daily limit reached** | Limits reset at midnight UTC. When live sync pauses for a device, **Device details** on Android and desktop shows the local reset time. Shared vault owners can select **Transfer limits** for usage by person. |
| **Review conflicts** on the item or in **Sync** | [Resolve a conflict](/docs/peer-to-peer/vaults/#resolve-a-conflict) to choose the working password. |

## "Can't reach the relay"

The devices need the relay to find each other, even on the same network.

1. Check the network connection on both devices.
2. Select the sync status at the top of the account to see why the relay connection failed.
3. Open **Relay server** and check that both devices use the same **Relay URL**.

If the relay is busy or closed the connection, keep Keyguard open and
unlocked while it retries.

If your own relay refuses the connection, open **Sync > Relay server > Access token**
on each device. Enter the server's `RELAY_TOKEN` or leave the field empty
if the server has no token. Select **Save**. See
[Self-host a relay server](/docs/self-host-relay/).

## An attachment is only on another device

Files transfer separately from items and need a live connection to a device
that has the file.

1. Keep Keyguard open and unlocked on both devices at the same time.
2. On the device missing the file, open the attachment to download it.

Check **Sync > Auto-download attachments** for this device's
limit. In a shared vault, an automatic download can also exceed the daily
allowance. Open the file to download it by hand even when the daily
allowance is spent.

If copying the item failed, try again after the download finishes.

## "This vault needs a newer Keyguard"

This version of Keyguard can show the local copy but can't edit the vault.

Update Keyguard on this device. During pairing, the message tells you which
device to update before you pair again.
