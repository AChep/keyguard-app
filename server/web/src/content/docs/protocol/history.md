---
title: Signed vault history
description: The signed statements, encrypted entries and rules that determine which changes count in a peer-to-peer vault.
section: security
type: reference
toc: true
order: 70
platforms: all
stage: beta
related: [protocol/pairing, peer-to-peer/vaults, peer-to-peer/recover-from-a-lost-device]
---

This reference lists the records in a format 1 vault and the rules each
device uses to reconstruct an item. It follows the Family collection from
the [Peer-to-peer security model](/docs/protocol/security/).

## Record encoding

A signed **statement** sets account rules, registers a device or records
an owner decision. A signed **entry** changes one item. A record ID is a
32-byte hash of the signed statement or signed entry header.

- Format 1 uses a subset of CBOR. Maps have unique unsigned integer keys
  in ascending order. Integers and lengths use the shortest encoding.
- Values can be unsigned integers, byte strings, UTF-8 text, booleans,
  arrays or maps. Readers reject indefinite lengths, trailing bytes
  and nesting beyond 16 levels.
- A statement, header or encrypted payload can occupy up to 256 KiB.
  Writers omit empty lists. Readers reject explicit empty lists.
- Readers preserve the received bytes. They skip unknown odd-numbered
  fields. An unknown even-numbered field makes an otherwise valid record
  wait for a reader that understands it.

[Keys and cryptography](/docs/protocol/keys/) defines the hash `H` and
the ID of each record type.

## Signed statements

Each person signs `deviceAdd` and `deviceRemove` for their own devices.
Only the owner signs the other kinds. A private vault rejects `personAdd`,
`personRemove`, `rename`, `grant`, `revoke` and `rekey`.

| Kind | Statement | Effect |
| --- | --- | --- |
| 1 | `genesis` | Establishes the vault type, owner's public keys, name record ID, minimum version and recovery kit commitment. The embedded keys verify the signature. |
| 2 | `settings` | Sets the minimum version and can reference the shared vault icon. The highest declared minimum applies. |
| 3 | `personAdd` | Registers a guest's public keys, name record ID and recovery kit commitment. The guest starts without collection access. |
| 4 | `personRemove` | Removes a guest and limits which device registrations and edits survive. The owner can't be removed. |
| 5 | `rename` | Points to a new name record for a person. The highest counter wins, then the highest statement ID. |
| 6 | `create` | Creates a collection with its first key and a keybox for the owner. |
| 7 | `grant` | Gives a guest view (`1`) or edit (`2`) permission and access to collection keys. The strongest active grant applies. |
| 8 | `revoke` | Ends one grant, sets cut-offs for its edits and changes the collection key. |
| 9 | `rekey` | Introduces or distributes collection keys. |
| 10 | `purge` | Permanently removes the listed item IDs. Moving an item to trash changes the `/deletedDate` field instead. |
| 11 | `collectionDelete` | Permanently removes a collection. |
| 12 | `deviceAdd` | Registers a device's signing and session keys, with an optional label and platform. |
| 13 | `deviceRemove` | Stops sync for a device. Can mark it lost. Carries no cut-off. |
| 14 | `deviceCut` | Lets the owner stop any device and limit which collection edits survive. |

The signed body starts with `1 v` (format), `2 kind`, `3 acct` (account)
and `4 by` (person signing). Fields `5 n` and `6 prev` hold the counter
and earlier statement IDs. The founding `genesis` starts at `n = 1` and
omits `acct`, `by` and `prev`.

- A signing device increments the highest counter it holds for that person.
  `prev` lists as many known ends of that person's statement history as
  fit. Two devices can sign at the same counter.
- A device can verify an owner's `revoke` before receiving the grant it
  names. It applies the revocation when the grant arrives. Missing `prev`
  records don't block verification.
- A guest's `deviceAdd` needs the guest's `personAdd` to verify the
  signature. A device missing that statement requests it from peers.

:::details[Statement signatures and field numbers]

The statement is a CBOR array `[body, sig]`. The byte string `body` holds
the encoded map. The person signs those bytes with `PSign`, Ed25519 and
ML-DSA-65 together. See [Signatures](/docs/protocol/keys/#signatures).

For `deviceAdd` the array is `[body, deviceSig, sig]`. The new device
signs the body first with both keys. The person signs the body followed
by the device signature.

| Kind | Additional fields by number |
| --- | --- |
| `genesis` | `10 type`, `11 signKey`, `12 sealKey`, `13 name`, `14 version`, `15 kit`, `30 pqSignKey` |
| `settings` | `14 version`, optional `31 icon` |
| `personAdd` | `11 signKey`, `12 sealKey`, `13 name`, `15 kit`, `30 pqSignKey` |
| `personRemove` | `16 person`, `17 last`, `18 cuts`, `19 keys` |
| `rename` | `13 name`, `16 person` |
| `create`, `rekey` | `19 keys` |
| `grant` | `16 person`, `19 keys`, `20 collection`, `21 level` |
| `revoke` | `18 cuts`, `19 keys`, `22 grant` |
| `purge` | `20 collection`, `23 items` |
| `collectionDelete` | `20 collection` |
| `deviceAdd` | `11 signKey`, `26 sessionKey`, `27 label`, `29 platform`, `30 pqSignKey` |
| `deviceRemove` | `24 device`, `25 lost` |
| `deviceCut` | `18 cuts`, `24 device` |

`type` is `1` for a private vault and `2` for a shared vault.
`name` identifies a separate record containing `1 salt` (16 random bytes)
and `2 name` (UTF-8 text). The signed statement commits to the record
with `H("name", encoded record)`.

:::

In a shared vault, the owner can sign `settings` at the current minimum
to set or remove the vault icon. Field 31 holds the 32-byte record ID
or an empty byte string to remove the icon. Among owner decisions the
highest counter wins, then the highest statement ID. A statement without
the field leaves the icon unchanged. Readers also ignore field 31 if it
has the wrong type or length. The minimum version still applies. Older
readers ignore the field entirely.

## Format versions

The account's minimum version controls which format devices can write.
Each record keeps the rules of the format it was written in.
The current app reads and writes format 1 only.

| Case | Result |
| --- | --- |
| The owner raises the minimum | The owner signs `settings` in the previous format so older devices can read the change. A lower setting can't undo it. |
| A device falls below the minimum | It shows its local vault read-only. It can receive records it understands, but can't serve vault data or pair devices. |
| A record uses a format above the minimum | It waits with the sender or on the relay until the minimum reaches that format and the receiver can read it. Relay expiry still applies. |
| An older edit arrives after an upgrade | The receiver checks it under its original format and the applicable grants and removals. |

The account minimum is separate from the [Sync and relay protocol](/docs/protocol/sync/)
version that two devices negotiate when they connect.

## Item entries

Alex owns Family and gives Jordan an edit grant `G`. Jordan's phone
changes the Streaming password. It signs a header and sends the encrypted
password in a separate payload.

The header is `[body, sig]`. The device signs the original encoded body
with Ed25519. The signature covers every field below, including the
encrypted description and the hash of the encrypted payload.

| Field | Contents |
| --- | --- |
| `1 v` | Format `1` |
| `2 acct` | Account ID |
| `3 dev` | ID of the phone's `deviceAdd` |
| `4 auth` | ID of the statement authorizing the edit, here `G` |
| `5 prev` | Previous entry ID in this chain, absent for its first entry |
| `6 gen` | ID of the key used to encrypt the entry |
| `7 what` | Encrypted description of the change |
| `9 hash` | `H("hash/payload", encrypted payload)`, present exactly when the entry sets values |

The description and payload use separate keys derived from the key named
by `gen`. Each encryption authenticates `acct`, `dev` and `auth` in that
order.

| Encrypted part | Field | Contents after decryption |
| --- | --- | --- |
| `what` | `1 item` | 16-byte ID of the Streaming login. The all-zero ID holds the collection name in `/name`. |
| `what` | `2 time` | Writer's clock in milliseconds since the Unix epoch |
| `what` | `3 set` | Paths to set, here `/login/password` |
| `what` | `4 del` | Paths to delete, disjoint from `set` |
| `what` | `5 replaces` | IDs of earlier entries the writer observed for the changed fields |
| Payload | `1 values` | One `[path, value]` pair per `set` path in the same order. Each value is JSON text. |
| Payload | `2 blobs` | Attachment references as `[blob ID, encrypted byte size]` pairs |

Keyguard pads the payload before encryption. A change that only deletes
fields has no payload. [Sync and relay protocol](/docs/protocol/sync/)
describes attachment data and record delivery.

:::details[Payload encoding and size]

- Paths use JSON Pointer escapes. A list segment names an element by
  stable ID. The order of that list has its own field.
- Writers sort paths by UTF-8 bytes and `replaces` by entry ID.
  Readers accept other orders if the paths in `values` still match `set`.
- A four-byte big-endian length precedes the encoded payload map. Zero
  bytes fill the smallest allowed size that fits. Sizes start at 256,
  320, 384 and 448 bytes, then double each of those sizes in turn.
- The largest map holds 229,372 bytes before padding. Writers split
  larger changes by field and reject a single value that can't fit.

:::

## Writer chains

Each pair `(dev, auth)` identifies a chain. A phone can write entries for
many items in that chain. Changing the encryption key keeps the chain
intact, while a new grant starts a separate chain.

Two entries can name the same predecessor. Both branches can count.

| Writer | Required `auth` |
| --- | --- |
| Owner editing a collection | The collection's `create` |
| Guest editing a collection | An edit `grant` for that guest and collection |
| Person changing private fields | Their `genesis` or `personAdd` |

To count an entry, a reader checks the device signature, authorization
and every applicable cut-off. It must open `what` and trace `prev` through
valid headers in the same chain back to the first entry. The earlier
payloads can be missing.

- **Pending** means the device lacks evidence, such as a predecessor
  or a header named by a cut-off. The entry contributes no fields yet.
- **Void** means a cut-off excludes the entry or a removal voids its
  device registration for collection edits. It can never count again.
- A bad signature or an edit under a view grant fails verification.
  Keeping the header as evidence of a replacement gives it no authority.

## Field replacements

Suppose Jordan's phone edits another login in entry `A`. Its next edit,
`B`, changes the Streaming password Alex wrote in `P`. The phone names
`A` in `prev` and `P` in `replaces`.

Keyguard applies these rules separately to each field of each item.

1. Gather the entries that count and set or delete the field.
2. Follow each candidate's `replaces` links for the same item, even
   through entries that no longer count. Drop every other candidate
   reached this way.
3. Among the remaining changes, use the latest `time`, then the higher
   entry ID if times match. Keep the other concurrent changes for review.

The clock only breaks ties. If the winning payload is missing or fails
validation, the value stays unavailable. Keyguard checks the payload hash,
decryption, padding and paths before showing it.

For the effect on the item, see
[Sync and conflict resolution](/docs/sync-and-conflicts/#peer-to-peer-accounts).

## Owner cut-offs

A cut-off names a chain with `1 dev` and `2 auth`. Field `3 entries`
lists entry IDs to keep on its branches. Each named entry and its valid
predecessors through `prev` fall inside the cut-off.

| Owner statement | Chains it covers |
| --- | --- |
| `revoke` | All chains written under the named grant |
| `deviceCut` | All collection chains written by the named device |
| `personRemove` | All collection chains written by the guest's devices |

If a removal omits a chain it covers, no entry in that chain survives.
An entry must fall inside every cut-off that covers its chain. To prove
exclusion, the device must trace all branches named by one cut-off and
find the entry on none of them.

Suppose Alex's laptop has received `A` and `B`. Jordan's phone changes the
password again in `C` while offline. Alex revokes `G` and names `B` in
the cut-off.

| Entry | `prev` | Result once the reader has the revocation and headers |
| --- | --- | --- |
| `A` | Absent | Counts as a predecessor of `B` |
| `B` | `A` | Counts because Alex named it. Its password still replaces `P`. |
| `C` | `B` | Void even if Jordan saved it before Alex revoked access |

For `personRemove`, `last` also lists the guest's device registrations
to keep for verifying history. A registration must appear in every
removal's list. It gives the removed guest no current access.

Revoking `G` changes the key even if Jordan has another grant. An
authorized writer unaware of the change can still produce a valid entry
under the old key. Earlier readers with that key can decrypt it if they
receive it.

A new grant starts a new chain for Jordan and leaves `C` void. Earlier
keys can give Jordan access to retained changes from the time between
grants. For key distribution, see
[Collection keys and keyboxes](/docs/protocol/keys/#collection-keys-and-keyboxes).

## Private parts

Each person has a private part in either vault type. Only active devices
of the same person exchange these entries.

- A view of an item holds `/favorite`, `/folderId` and ignored alerts.
  Its ID is the first 16 bytes of `H("mark", collection ID followed by item ID)`.
- The all-zero 16-byte item ID holds private account metadata. Its optional
  `/accountIcon` value uses standard Base64 with padding and no whitespace.
  Decoding and encoding it again must produce the same text. The PNG
  follows the same limits as the shared icon in [Bundle contents](/docs/protocol/sync/#bundle-contents).
  Deleting the field removes the personal override.
- A folder has its own random 16-byte ID. Removing its name deletes it.
- Collection cut-offs leave private chains unchanged. Once a device
  learns of a removal, it stops taking private entries from the removed device.
  Changes it already accepted still count.

## Payload retention and kept copies

An active device keeps headers so it can recognize earlier changes.
It can erase a payload after 30 days on its own clock. The payload must
remain eligible and be due on two consecutive UTC days.

| Condition | When the local timer starts |
| --- | --- |
| Every value in the payload was replaced | For every field, the device holds a replacement value or a change deleting the field, and each replacement counts. |
| The owner permanently deleted the item | The device receives `purge`. |
| Another person's entry is void | The device has enough evidence to establish that exclusion. |
| The owner deleted the collection | An active device of the owner receives `collectionDelete`. |

Losing a tie or having your own edit excluded doesn't start the timer.
A replacement by a device reported lost needs a cut-off on that chain
before it can trigger erasure in a collection.

A late cut-off can make an earlier value win after erasure. The device
asks peers for the payload. Recovery requires a peer that still holds it.

When a guest loses read access, each device keeps its own read-only copy
of the data it holds, excluding items already purged. A removed device
also keeps a copy. Later owner statements and automatic erasure leave
these copies unchanged.

Restored access leaves the kept copy separate. Discarding it affects only
that device. For excluded edits, see
[Review excluded changes](/docs/peer-to-peer/shared-collections/#review-excluded-changes).
