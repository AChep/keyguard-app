---
title: Multiple accounts
description: "See items from peer-to-peer accounts, Bitwarden accounts and KeePass databases in one merged vault."
section: accounts
type: concept
order: 80
platforms: all
premium: true
related: [peer-to-peer/vaults, bitwarden/self-hosted, keepass, sync-and-conflicts, premium]
---

Keyguard shows items from [private and shared vaults](/docs/peer-to-peer/vaults/),
Bitwarden accounts and KeePass databases in one vault.

## The merged vault

The vault list shows the items of every account together, and
[Search](/docs/search/) covers all of them. Filters narrow the list to one
account, folder or item type. [Bulk actions](/docs/bulk-actions/) work across
accounts.

## The account screen

**Settings** lists your accounts, and selecting one opens its screen. The
account screen shows only that account's items, folders and settings.

## Account name and color

Open the account's three-dot menu and select **Change name** or **Change color**.
The color identifies the account when it has no image.

For a private or shared vault, select **Change icon** from the same menu.
Under **My icon**, choose an image, check the preview and select **Save**.

Keyguard syncs a small PNG copy only to your devices in that vault.
The original file stays on your device.

The vault owner can set or remove the **Shared vault icon**. Keyguard
asks the owner to approve the change. Everyone in the vault can see the
shared icon, including people without access to any collection. If the
image doesn't fit in a relay message, it syncs when your device connects
to another device that has it.

Your personal icon takes priority. Select **Remove** under **My icon**
and select **Save** to use the current shared icon or the default appearance.

## Hiding an account

The **Hide items** switch on the account screen removes the account's items
from the main screens of the app. The account stays signed in, keeps syncing,
and stays in the account list. Its own screen still lists its items.

Hiding suits accounts you rarely open, such as an archive or a shared family
vault.

## Copying items between accounts

The **Copy to…** item action copies items into another account and folder.
For a shared vault, choose one collection you can edit. On Bitwarden, you
can choose an organization and its collections.

The copy is a new, independent item: the original stays in its account, and
editing one doesn't change the other. Attachments stay in the original
account. Copies from a peer-to-peer account also leave out password history.
