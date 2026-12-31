---
title: Shared collections
description: Invite someone to a shared vault, choose which passwords they can view or edit and revoke access when needed.
section: accounts
type: feature
toc: true
order: 20
platforms: all
stage: beta
related: [peer-to-peer/vaults, peer-to-peer/recover-from-a-lost-device, troubleshoot-peer-to-peer-sync, protocol/history]
---

In a shared vault, the owner chooses who can view or edit each collection.
For example, you can share a streaming login with everyone in the Family
collection and keep work logins in a separate collection.

### Before you begin

- Check the invitation requirements and account limit in [Premium](/docs/premium/#features).
  If you plan to [self-host a relay server](/docs/self-host-relay/), set it up
  before sending an invitation.
- If you're the owner, start with [Create a vault](/docs/peer-to-peer/vaults/#create-a-vault)
  and choose **Shared vault**. Open the account in **Settings**. Everyone
  sees their collections there. Only the owner sees the card with the
  number of people.
- If you have an invitation, go to [Join a shared vault](#join-a-shared-vault).
- During the invitation, keep Keyguard open and unlocked on both devices.
  The guest needs their app password. For the owner's options, see
  [Approve changes](/docs/peer-to-peer/vaults/#approve-changes).

## Save your recovery code

Save your own code before inviting anyone or as soon as you join.

1. In **Settings**, open the shared account.
2. Under **Security**, select **Recovery code**. The row shows **Not saved yet**.
3. Enter your app password. The code appears.
4. Write the code down or select **Copy code** and save it somewhere private.
5. Select **I have saved it**. The row shows the date you saved it.

:::caution
Keyguard can't show the code again after you select **I have saved it** or
**Discard code**. You'll need it if you lose your last device.
:::

[Recover from a lost device](/docs/peer-to-peer/recover-from-a-lost-device/) explains how
to use the code.

## Create a collection

A new shared vault starts empty. The owner creates its first collection.

1. On the account screen, select **New collection**. If the vault already
   has collections, select the add (plus) icon above them.
2. Enter a **Name**, such as Family.
3. For each guest who needs access, open the menu next to their name and
   choose **Can view** or **Can edit**. The others stay at **No access**.
4. Review the name and permissions, then select **Continue**.
5. Approve the change. If you cancel, you can edit your choices.

To see a collection's items and who has access to it, select the collection
on the account screen.

## Add an item

Anyone who can edit the collection can add items to it. Each item belongs
to one collection and everyone with access can read it.

1. Create an item and open **Save to**.
2. Under **Accounts**, select the shared vault.
3. Under **Collections**, select one collection, such as Family. The names
   of everyone who can read it appear below.
4. Select **OK**.
5. Select **Save**.

If you can edit only one collection, Keyguard selects it for you. If you
can't save to any collection, **Collections** says why.

## Invite a person

An invitation lets someone join the vault. The owner chooses which
collections to share after the guest joins.

1. On the account screen, select the card with the number of people.
   The **People** screen opens.
2. Select **Invite a person**.
3. Enter the guest's **Name** and select **Continue**. A pairing code appears.
4. Show the code to your guest or use **Copy code** to send it privately.
5. Keep the screen open while you both follow [Join a shared vault](#join-a-shared-vault).

The invitation ends when you close the screen. If the code expires,
select **New code**.

On **People**, the owner can select a guest and choose **Rename**, or
select their own row and choose **Change my name**. Enter the new name,
select **Continue** and enter your app password. Everyone in the vault
can see the owner's name. The owner and people who share a collection
with a guest can see that guest's name. A custom account name in
**Settings** stays on that device and doesn't change the name in **People**.

## Join a shared vault

If you're the guest, start on your device with the owner's invitation.

1. In **Settings > Add account**, select **Shared vault**.
2. Select **Accept an invitation**.
3. Scan the code. If you paste it into **Pairing code**, select **Continue**.
4. Enter your app password. If asked for a relay access token,
   verify the relay address before entering it. Your device shows six digits.
5. Read the digits to the owner in person or on a call. The owner enters them
   into **Digits** and selects **Continue**.
6. When the owner sees **The digits match**, select **Yes, they match**.
   If the owner's device rejects the correct digits, select **No** and stop.
7. The owner approves the invitation on their device.
8. On both devices, select **Done**.

[Save your recovery code](#save-your-recovery-code). The owner can now
[give access](#give-access) to the collections you need.

For missing items, see
[A shared vault is empty after joining](/docs/troubleshoot-peer-to-peer-sync/#a-shared-vault-is-empty-after-joining).

## Give access

A new guest starts with **No access**. The owner shares a collection from
its screen:

1. On the account screen, select the collection, then **Give access**.
2. Choose **Can view** or **Can edit** for each person who needs the
   collection. See [Access levels](#access-levels).
3. Select **Continue**, then approve the permissions together.

The guest receives the items at the next sync. If everyone in the vault can
already read the collection, the screen shows **Invite a person** instead.

To share several collections with one guest, select the card with the number
of people. Select the guest, then **Give access**.

## Change an access level

1. On the account screen, select the collection.
2. Select the level next to the person's name, then choose another one.
3. Check the old and new levels. Select **Continue**, then approve the change.

Before you lower a level, Keyguard syncs to pick up the person's recent
edits. Edits that don't reach your device can disappear from the vault.

You can also open a collection from the **People** screen. Select the guest,
then the collection.

## Revoke access

1. On the account screen, select the collection.
2. Select the level next to the person's name, then **Revoke access**.
   Keyguard syncs first to pick up their recent edits.
3. Check the latest change from each device and who will still have access.
4. Select **Continue**, then approve the change.

Edits that don't reach your device can disappear from the vault. The guest
keeps access to their other collections.

:::caution
When access ends, the guest keeps a read-only copy. Change shared passwords
on the affected sites if the guest should no longer use them.
:::

## Rename or delete a collection

Anyone who can edit a collection can rename it. On its screen, open the menu
and select **Rename**.

Only the owner can delete a collection. You can't undo this.

1. On the collection's screen, open the menu and select **Delete**.
   Keyguard syncs first to count the latest items.
2. Check the number of items and who may keep a read-only copy.
3. Select **Continue**, then approve the change.

## Remove a person

Removing a guest ends their access to all collections and stops their
devices from syncing. As with [Revoke access](#revoke-access), the guest
keeps a read-only copy.

1. On the **People** screen, select the person.
2. Select **Remove from the vault**.
   Keyguard syncs first to pick up their recent edits.
3. Read the summary, select **Continue**, then approve the removal.

The person moves to **Removed people**. To bring them back, start a new
invitation. See [Invite a person](#invite-a-person). Nobody can remove the
owner.

If a guest loses one device, see
[Cut off a guest's device](/docs/peer-to-peer/recover-from-a-lost-device/#cut-off-a-guests-device).

## Review excluded changes

If you lose access while offline, some of your edits may exist only on
this device. Review them before discarding your copy.

1. On the account screen, find your collection under **Kept copies**.
   Select **Review excluded changes**.
2. Confirm access. **Your excluded changes** lists each change with its time.
3. Select **Show changes** to see the values, and copy what you need.

To delete the local copy, select **Discard copy** under that collection
and confirm. This permanently deletes the copy and any excluded edits
on this device.

## Access levels

| Level | Read items | Change items, rename the collection | Create and delete collections, invite people and change access |
| --- | --- | --- | --- |
| **Owner** | Every collection | Every collection | Yes |
| **Can edit** | That collection | That collection | No |
| **Can view** | That collection | No | No |
| **No access** | No | No | No |

## Limitations

- An item can't move to another collection.
- Only an active device of the owner can create and delete collections,
  invite people and change access. While the owner is unavailable, guests
  still sync with each other.
