---
title: Sync and conflict resolution
description: "How Keyguard syncs offline edits and handles conflicting changes in peer-to-peer accounts, Bitwarden and KeePass."
section: sync
type: concept
order: 10
platforms: all
related: [peer-to-peer/vaults, multi-account, keepass, backups, protocol/history]
---

Keyguard keeps a local copy of your vault, so you can view, add and edit items
without a connection. A conflict happens when the same item changes in two
places before they sync, such as on two devices while one is offline.

## Offline changes

Offline changes stay on the device. Peer-to-peer accounts sync them with
other devices, and Bitwarden syncs them with the server. KeePass writes
changes to the database file, which can be local or on a server.

## Changes while editing

While you edit an item or send, Keyguard applies changes to fields you left
untouched. If both versions change the same field, review it before saving.

Open **Review changes** and choose **Use latest** or, where available,
**Keep my change** for each conflict. **Apply choices** updates your draft.
Check the result and save it. **Cancel** keeps your draft and clears the
choices. If a value changes again during review, choose again for that field.

If the item changes while Keyguard is saving, check your draft and select
**Save again**. Keyguard tells you if your changes are already saved.

If the original is deleted while you edit it, **Save as new** creates a
separate item after you confirm. It leaves the original deleted. Existing
attachments and passkeys stay with the original. A new Send gets a new link.
Choose a future deletion date and, if you set an expiration date, make sure
it’s also in the future. Select the file again or enter a new password if required.

Keyguard only offers this action while it can verify your access. If a shared
item disappears, Keyguard may be unable to distinguish deletion from a loss
of access.

You can recover a draft on the same device within 24 hours of the last
autosave. Reopen the existing item or send. For a new item, open a blank
form of the same type with the same default account.

Keyguard keeps one new item draft per account and type in the encrypted
vault. Autosave for a new item requires a default account when the form opens.

**Draft restored** shows when Keyguard last saved the draft. Select newly
attached files again. Recovery excludes environments, new sends, copies and
merges.

Select **Discard draft** and confirm to clear the form for a new item or
load the latest saved version of an existing item or send. This removes all
unsaved changes, including edits made since you reopened the draft.

If Keyguard cannot match a saved change to a row, it leaves that change out
of the form. **Use latest** discards the unmatched changes.

## How merging works

The account type determines what happens when two devices edit the same item
before they sync.

### Peer-to-peer accounts

Keyguard keeps both edits when one device changes the username and another
changes the password. If both change the password before they sync, Keyguard
keeps both versions of that field.

The version with the later timestamp appears first. Device clocks can
disagree, so the first password may be out of date.
See [Resolve a conflict](/docs/peer-to-peer/vaults/#resolve-a-conflict).

### Bitwarden and KeePass

Bitwarden and KeePass accounts use a three-way merge. Keyguard keeps the last
synced version of each item as the merge base. Comparing both sides against
the base shows which side changed each field.

Keyguard merges the item field by field:

- A field edited on one side only, local or remote, keeps that change.
- A field edited on both sides takes the remote version.
- Entries added to or removed from a list, such as custom fields, are replayed
  onto the merged item.

Without a base version, the remote item wins. On Bitwarden accounts, a
password, authenticator key or hidden custom field that loses a merge moves to
the item's password history.

## Examples

These examples show how Bitwarden and KeePass merge edits.

| Device A | Device B | Result |
| --- | --- | --- |
| Edits the username | Edits the password | Both changes are kept |
| Edits the username | Edits the same username | The edit that reached the server first wins |
| Adds a custom field | Adds a different custom field | The item has both new fields |
