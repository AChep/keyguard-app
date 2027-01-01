---
title: Recover from a lost device
description: Stop a lost device from syncing, recover a shared vault with another member and find out what a backup can restore.
section: accounts
type: how-to
order: 30
platforms: all
stage: beta
related: [peer-to-peer/vaults, peer-to-peer/shared-collections, troubleshoot-peer-to-peer-sync, backups, protocol/pairing]
---

To protect your peer-to-peer accounts, check each vault separately.

### Before you begin

- **If Keyguard was unlocked**, change exposed passwords on the affected sites now.
  Removing a device can't erase its copy.
- **If you're a guest**, report the loss and ask the owner to block edits. See
  [Cut off a guest's device](#cut-off-a-guests-device).
- **If you own the vault and have another device**, use it to
  [report a lost device](#report-a-lost-device).

If you lost your last device with this account, check the vault type.

- **Shared vault.** Use your saved code and another member's help to
  [recover a shared vault](#recover-a-shared-vault).
- **Private vault.** [Create a vault](/docs/peer-to-peer/vaults/#create-a-vault) and
  [recover data from a backup](/docs/backups/#recover-data-from-a-backup).
  A backup restores saved items but can't restore the account.
  Without another copy, the items are lost.

## Protect a compromised account

Treat the account as compromised if someone used biometric approval to add
a device. Someone with your device and its app password can add a device as you
even after removal. Your recovery code and the matching encrypted copy of
your keys give the same access.

- If you own the vault, move your items to a new vault. Nobody can remove the owner.
- If you're a guest, ask the owner to remove you and invite you back with new keys.
  See [Remove a person](/docs/peer-to-peer/shared-collections/#remove-a-person).

## Report a lost device

If you still control the old device, see
[Replace a device](/docs/peer-to-peer/vaults/#replace-a-device).

1. On your other device, open the account in **Settings**.
2. Select the card with your device count.
3. Open the three-dot menu next to the missing device.
4. Select **Report lost**.
5. Check the device ID and recent changes.
6. Select **Continue**, then approve the removal.

Each device stops syncing with the lost device when it receives the report.
If you own the vault, the report also blocks its new edits. Keyguard syncs
first. Edits it doesn't receive can disappear.

To sync a replacement, see [Add a device](/docs/peer-to-peer/vaults/#add-a-device).

## Cut off a guest's device

Only the owner can block new edits from a guest's device.
You can still do this after the guest reports the loss or replaces the device.

1. In **Settings**, open the shared account.
2. Select the card with the number of people.
3. In **People**, open the three-dot menu next to the guest's missing device.
4. Select **Cut off**. Keyguard syncs first.
5. Review the device ID and the latest change shown.
6. Select **Continue**, then approve the cut-off.

Reporting the loss stops sync. The owner sees
**Reported lost** when the report arrives. After the owner blocks edits,
the row shows **Cut off**. The guest keeps access on their other devices.

## Recover a shared vault

Any member with your encrypted keys on an active device can help, including
guests. Recovery skips the relay purchase requirement. See [Premium](/docs/premium/#features) for account limits.

**Keep your recovery code private.** Your helper doesn't need your code or password.

1. On your new device, in **Settings > Add account**, select **Shared vault**.
2. Select **Use a recovery code**.
3. In **Recovery code**, enter your saved code for this vault.
4. Your helper opens the account in **Settings** on their device.
5. In the three-dot menu, they select **Help someone recover**. A pairing code appears.
6. Scan the code or paste it into **Pairing code** and select **Continue**.
7. Enter your app password. Verify the relay address before entering any access token.
8. In person or by phone, give your helper the six digits to enter.
9. If they match, select **Yes, they match**. Otherwise, select **No** and stop.
10. When **Devices linked** appears, select **Done** on both devices.
11. Keep Keyguard open and unlocked on both devices until the first sync finishes.

If recovery stalls, see
[The new device is waiting for confirmation](/docs/troubleshoot-peer-to-peer-sync/#the-new-device-is-waiting-for-confirmation).

Your recovery code restores your keys and stays valid. You still need a device
or backup that holds each missing item or file. Your helper can't restore your
personal folders or favorites.

Without your code or a matching copy of your keys, you can't recover your membership.
Guests can ask the owner for a new invitation and access to their collections.
If the owner can't recover, members can copy items they can read into a new vault.

## Verify

Recovery doesn't remove the lost device.

1. In **Your devices**, check that the lost device appears under **Removed devices**.
2. If it's still active, contact the owner or follow [Report a lost device](#report-a-lost-device).
3. On the new device, [check sync](/docs/peer-to-peer/vaults/#check-sync).
4. Open a recent item and any attachments you need.

For missing changes or files, see
[Troubleshoot peer-to-peer sync](/docs/troubleshoot-peer-to-peer-sync/).
