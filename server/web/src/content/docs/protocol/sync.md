---
title: Sync and relay protocol
description: How Keyguard devices find each other, authenticate live sessions, exchange signed changes and queue encrypted messages for offline peers.
section: security
type: reference
toc: true
order: 80
platforms: all
stage: beta
related: [protocol/security, protocol/keys, protocol/pairing, protocol/history, self-host-relay, troubleshoot-peer-to-peer-sync]
---

This reference describes the messages, access checks and delivery limits for
format 1 of [private and shared vaults](/docs/peer-to-peer/vaults/). A peer is
another device in the same vault.

## Delivery paths

A device can pass on a change written by another device. For example, a
laptop can deliver a phone's edit after the phone goes offline. The recipient
checks the phone's signature on the edit.

| Path | Requirements | What travels |
| --- | --- | --- |
| Live session | Both devices online with a connection to the relay | Signed history, encrypted values, dependency requests and file ranges |
| Relay mailbox | Both devices use **Relay storage** and the receiver knows the sender's device key | Changes that fit in one queue item, removal notices and requests for missing statements |

Keyguard holds connections while the app is open and unlocked. Locking the
vault closes them. Turning off **Relay storage** stops mailbox work on that
device and leaves live sessions available.

## Rendezvous

Each account uses its own WebSocket connection to `/v1/ws`. The relay's
`welcome` gives the connection a random peer ID. Two devices find each
other by joining the same room, even for a direct connection.

Let `acct` be the account ID and `lo` and `hi` the device IDs in byte order.
Each ID is 32 bytes. Each device computes `dh` with its X25519 private
session key and the X25519 public key in the peer's `deviceAdd`.

| Value | Derivation |
| --- | --- |
| Room name | `KDF(dh, "room", acct ‖ lo ‖ hi, 32)` |
| Signaling key | `KDF(dh, "signal", acct ‖ lo ‖ hi, 64)` |
| Mailbox slot from one device to the other | `KDF(dh, "mailbox-id", acct ‖ from ‖ to, 32)` |

`‖` joins bytes. For `KDF`, `H` and the `kg-native/v1/` prefix, see
[Notation and labels](/docs/protocol/keys/#notation-and-labels).

These three derivations use X25519 alone. The slot changes with direction.
Room and slot names stay the same across reconnects.

:::details[Room selection in large vaults]
Keyguard keeps up to 16 rooms per account. It considers your devices first,
then connections between owner and guest devices. Each guest device reserves a
place for the owner's device it met most recently.

For each collection, Keyguard orders the readers' active devices by ID in
a ring. It also considers the two devices on either side of this one.
If candidates outnumber places, devices take turns by the hour.
:::

## Connection selection

The device with the lower ID initiates the connection. It uses the name
`0` in signaling and its peer uses `1`. AES-256-CBC and HMAC-SHA256 protect
the signaling messages, including transport offers and ICE candidates.

| Transport | When it starts |
| --- | --- |
| WebRTC | First, if both devices support it. ICE can select a direct path or a TURN server. |
| WebSocket forwarding | After 2.5 seconds, or sooner if WebRTC fails. It starts immediately if WebRTC is unavailable. |

The initiator starts the handshake on the first stream to open. The responder
uses the stream that receives the first handshake message. Both close the
other streams.

Pairing uses forwarding alone. See [Pairing and recovery protocol](/docs/protocol/pairing/).

:::details[Relay messages]
The client sends `join` with a 64-character hexadecimal room name.
The relay returns `joined` with the other connections' IDs and sends
`presence` updates. The peers exchange encrypted signaling data through
`pub` and `msg`.

The `/v1/ice-servers` endpoint supplies STUN addresses and short-lived TURN
credentials when configured. Each forwarded binary WebSocket message
identifies a room, a connection and a stream.

```text
0x03 ‖ room ID (32 bytes) ‖ relay peer ID (16 bytes)
     ‖ type (1 byte) ‖ stream ID (8 bytes) ‖ data
```

The relay replaces the destination peer ID with the sender's.
`OPEN` and `ACCEPT` grant initial credits and each `DATA` message spends one.
`CREDIT` replenishes the count as the peer reads, and `CLOSE` ends the stream.
:::

## Device authentication

Each device checks that its peer is active and uses the keys from the
peer's signed `deviceAdd`. That statement's ID is the device ID.

| Exchange | Check |
| --- | --- |
| Suite | The initiator sends `0x02` for `Noise_KKhfs_25519+Kyber1024_ChaChaPoly_SHA256`. |
| Noise handshake | Both sides expect the enrolled X25519 keys. The handshake adds a fresh ML-KEM-1024 exchange. Both handshake messages have empty payloads. |
| Initiator proof | The initiator signs the final 32-byte handshake hash under `sig/session-initiator`. |
| Responder proof | After verifying the first proof, the responder signs the same hash under `sig/session-responder`. |

The Noise prologue is `"kg-native/v1/session-hybrid" ‖ 0x00 ‖ acct ‖ lo ‖ hi ‖ 0x02`.
The handshake hash covers the prologue and the fresh exchange.

Each proof is one encrypted Noise transport message with 3,373 plaintext
bytes, without framing or padding. Both the Ed25519 and ML-DSA-65 signatures
must verify before a device sends vault data or replaces an existing session.
A missing, late or invalid proof closes the stream.

## Session messages

Each message carries a deterministic CBOR map. The numbers in the last
column are its integer keys.

| Type | Message | Fields |
| --- | --- | --- |
| `0x01` | Hello | 1 transport versions, 2 readable formats, 3 digest of Ends, optional 5 future session profiles |
| `0x02` | Ends | 1 statement rows, 2 chain rows, 3 more |
| `0x03` | Bundle | Fields in [Bundle contents](#bundle-contents), 13 more |
| `0x04` | Blob ask | 1 blob ID, 2 transfer ID, 3 offset, 4 length |
| `0x05` | Blob data | 1 transfer ID, 2 offset, 3 bytes |
| `0x06` | Blob none | 1 transfer ID |
| `0x07` | Bye | 1 reason code |

Both sides send Hello first and select the highest common transport version.
If either list has no overlap, the device sends Bye and closes.
The current build offers transport 1 and format 1 and omits field 5.

A profile offer applies to a later connection to this peer. Only a
successful proof can raise the minimum profile. A failed handshake never
authorizes a weaker retry.

Each signed object keeps its own format. A device below the vault's signed
minimum can still receive readable changes and report what it holds.
It cannot write edits, serve vault objects or help with pairing.

:::details[Framing and size limits]
Each encrypted Noise record carries one frame of at most 32,768 plaintext
bytes, including its six-byte header. Integers outside CBOR are big-endian.

```text
message = u32(CBOR length) ‖ CBOR bytes ‖ zero padding
frame   = u8(type) ‖ u8(flags) ‖ u32(message number) ‖ message fragment
```

Padding rounds the message up in 32-byte steps through 256 bytes, then
four equal steps per doubling. The padded message can reach 1 MiB.
Each embedded object has its own 256 KiB limit.

Each direction numbers messages from 1. Fragments repeat the type and
number, with flag 2 until the last fragment, which uses 1.
The receiver reassembles up to four messages at once and delivers them in order.

Ends can span 64 messages and a Bundle can span 16. Each part except the
last sets `more` to true. The last omits it.

Unknown message types are skipped. Malformed frames close the session.
The app also closes a session after five minutes of silence or more than
256 refused objects.
:::

## History comparison

Each device summarizes the [signed vault history](/docs/protocol/history/)
it can share with this peer. A tip is the end of a branch.

| Ends row | Contents |
| --- | --- |
| `[person, [tips], count, digest]` | Tips of the person's statements, the total count of statements held for that person and a digest over all their IDs |
| `[device, auth, [entry IDs]]` | Accepted tips of the chain for this device and authorization, plus entries named by a cut-off |

Suppose statement B names A as its predecessor. A device holding only B
can report the same tip as one holding both. The count and digest reveal
the gap.

- The statement digest is `H("person-statements", sorted IDs joined)`.
- Hello carries `H("ends", CBOR([statement rows, chain rows]))`.
  Each absent set of rows hashes as an empty list.
- Rows sort by person or by device then authorization. IDs within each
  row sort by bytes and occur once.

Matching digests skip the initial Ends exchange. Both sides still request
missing dependencies. Otherwise they exchange Ends and send missing
statements first, prioritizing the owner's statements and removals.

For each chain, the sender walks back from missing tips until it reaches a
known entry, the start or a gap. It sends the entries oldest first.
For a chain with a cut-off, it sends them backwards from the named entries.

## Bundle contents

A live session authenticates the sender of each Bundle. The signed objects
inside keep their original signatures. Empty lists are omitted.

| Key | Field | Contents |
| --- | --- | --- |
| 5 | `removals` | Rows of `[signer, [removal IDs]]` |
| 6 | `statements` | Signed membership, access and other account statements |
| 7 | `entries` | Maps with 1 signed header, optional 2 encrypted payload and optional 4 referenced headers |
| 8 | `payloads` | Encrypted values for headers the receiver already holds |
| 9 | `asks` | Requests of the form `[kind, ID]` |
| 10 | `names` | Name records referenced by statements |
| 11 | `boxes` | Encrypted recovery boxes |
| 12 | `ends` | Statement and chain rows for this peer |
| 14 | `deviceAdds` | Writer registrations referenced by headers, each once in ascending ID order per part |
| 15 | `icons` | Optional shared vault icon records |

Each part carries its own writer registrations. The receiver joins all parts
before evaluating the Bundle, so it has the complete removal list.

The current shared icon record contains a fresh 16-byte random salt
followed by a PNG of at most 64 × 64 pixels and 2 KiB. The receiver checks
`H("vault-icon", record)` against the owner's current decision and validates
the image before displaying it. A mailbox item can include the image only
alongside the owner's current `settings` statement. If the image doesn't
fit, the statement still goes through. A live session can supply the
missing image later. An old record can't undo a removal. Statement history
alone carries no image.

Both personal and shared icons use static, non-interlaced PNGs. Use 8-bit
samples, or 1, 2 or 4 bits for grayscale or indexed images. After `IHDR`,
each of `sRGB`, `gAMA`, `pHYs` and `cHRM` can occur once. Indexed images
then require `PLTE`. Other types omit it. Only grayscale, RGB and indexed
images can include `tRNS`, before the consecutive `IDAT` chunks. The file
ends with `IEND`. Check chunk lengths, CRCs and the decompressed scanlines.
Reject other chunks and trailing data.

## Access checks

The sender uses its current account state to decide what it can hand to
each peer. A peer's requests and reported tips confer no access.

| Data | Eligible recipients |
| --- | --- |
| Account statements and current members' encrypted recovery boxes | Every active device in the vault |
| Owner's name and shared vault icon | Every active device |
| Guest's name | The guest, the owner and people sharing a collection with the guest |
| Collection headers, values and files | Active devices of people who can read the collection |
| A person's private data, including its chain tips and contribution to digests | Only that person's active devices |
| Removal notices for an inactive device | That device's mailbox, limited to removals naming it or its person |

With each set of entries, related headers or payloads, the sender lists
the removals it holds from the owner and each identifiable author.
These include `personRemove`, `deviceCut`, `revoke` and `deviceRemove`.

In a session the sender also supplies the removal statements before or
with the data, unless this peer already supplied them.
The receiver waits until it holds or has ruled out each named removal.

The receiver checks the writer's authority, signatures and payload hash.
It evaluates queued changes under current rules, even after the sender
loses access. A private part requires an active sender belonging to the
same person at receipt.

Before sending, Keyguard checks that the account state still matches the
plan. A removal closes affected sessions and cancels pending writes.
Bytes already accepted by the transport may still arrive.

## Missing dependencies

A device can request an object even when both sides report the same tips.

| Request kind | Missing object | Delivery |
| --- | --- | --- |
| 1 | A header referenced in `replaces` or a predecessor inside a cut-off | Live session |
| 2 | A payload identified by its entry ID | Live session |
| 3 | A statement identified by its ID, including a missing `personAdd` | Live session or mailbox |

A header reply includes its writer's `deviceAdd`. A mailbox reply to a
statement request can include the shared icon named by that statement.
Devices never serve a private part by ID.

If a change needs a key or an earlier change, Keyguard keeps it locally
and checks again when the dependency arrives.

A session can track 65,536 open requests. Later sessions can request the
next page. Header and payload repair beyond this window is best effort.

Keyguard requests up to 256 statements per Bundle or mailbox item and waits
24 hours before asking the same peer for the same statement again.

## Attachment transfer

The encrypted payload stores each attachment at `/attachments/<id>` with
`name`, original byte `size`, a fresh 32-byte `key` and a 32-byte `blob` ID.
The key and ID use lowercase hex. Only live sessions carry the encrypted
file's bytes.

| Property | Format 1 |
| --- | --- |
| Plaintext | Up to 100 MiB, split into 65,536-byte pieces. An empty file has one empty piece. |
| Nonce | 15 zero bytes, the zero-based piece number as a big-endian `u64`, then `0x01` for the last piece or `0x00` otherwise |
| Encryption | XChaCha20-Poly1305 per piece with `"kg-native/v1/blob" ‖ 0x00` as associated data |
| Blob | Each ciphertext followed by its 16-byte tag, in piece order. At most 104,883,200 bytes. |
| Blob ID | `H("id/blob", blob bytes)` |

Keyguard requests up to two 1 MiB ranges at a time for one file. Each
Blob ask has a random 16-byte transfer ID. The session allows up to 16
open range requests per direction.

The sender rechecks access before sending more bytes. It returns Blob none
if it lacks the file or cannot serve the range. Blob data must arrive at
the next requested offset and stay within the range.

The receiver verifies the blob ID before keeping the file and each piece's
tag before showing its contents. It can resume an interrupted download
from saved bytes.

By default, each device fetches files up to 4 MiB
automatically. The device can set a different limit for each account.

Offline pins retain the same encrypted file for reading and sharing with
authorized peers. Files fetched on demand can expire after 24 hours
without use unless the device keeps them for another reason.

## Relay mailbox

A receiver can derive the slot once it knows the sender's `deviceAdd`.
A sender normally queues changes for up to two active devices per person,
favoring recent contacts. The second normally needs contact within
three days. After a linked device accepts a vault invitation, both
devices prioritize each other until first contact or seven days.
The limit of two devices still applies.

The sender encodes the Bundle fields in a CBOR map with four additional
keys. The body is the byte string containing that encoded map.

| Key | Value |
| --- | --- |
| 1 | Format version 1 |
| 2 | Account ID |
| 3 | Sender device ID |
| 4 | Receiver device ID |

```text
sig  = PSign(sender device, "sig/mailbox", body)
item = 0x01 ‖ Seal(receiver session key, "mailbox",
                   acct ‖ from ‖ to, pad(CBOR([body, sig])))
```

`PSign` combines both device signatures. `Seal` uses X25519 and ML-KEM-1024
as described in [Keys and cryptography](/docs/protocol/keys/).

The receiver checks the clear version, opens the seal and checks the
account and direction. It then verifies both signatures against the
sender's `deviceAdd`.

An item carries one complete Bundle without compression or field 13.
The signed CBOR can reach 229,372 bytes before padding, which starts at
256 bytes. Entries too large to fit with all required headers and removal
IDs wait for a live session.

:::details[Queue requests and receipts]
A request uses the live connection's ticket in `X-Keyguard-Ticket` and
the slot's 64 lowercase hexadecimal characters in `X-Keyguard-Item`.
The base path is `/v1/mailbox/queue`.

| Request | Result |
| --- | --- |
| PUT | Adds the item. A 204 response gives the entry ID in `X-Keyguard-Entry` and expiry in Unix seconds in `X-Keyguard-Expires`. |
| GET | Lists live entries, lengths and expiries, oldest first. |
| GET with `/<entry>` | Fetches one sealed item. |
| DELETE with `/<entry>` | Removes one item. Repeating a delete succeeds. |

The queue entry ID is the first 16 bytes of SHA-256 over the sealed item,
in hex. Identical uploads share the original entry and expiry while it
remains live.

After a lost reply, finding the ID in the listing confirms storage. Its
absence leaves the outcome unknown.

Anyone with a live ticket and the slot name can use these operations.
The relay cannot distinguish the sender from the receiver by the slot.
:::

The receiver records what it accepted before deleting the queue item.
Missing keys or removals can keep a change waiting locally. An item
requiring a newer reader can stay on the relay until expiry.

## Delivery limits

These limits describe the current app and default relay. A self-hosted
relay can advertise lower limits. See [Self-host a relay server](/docs/self-host-relay/).

| Scope | Limit or behavior |
| --- | --- |
| Queue | 256 KiB per sealed item, 64 items and 4 MiB per slot. A full slot refuses new items. |
| Expiry | Up to seven days. As queue usage rises past half its allocation, the cap for new items falls toward two days. |
| Mailbox checks | On connection, on a sync request and roughly every 15 minutes while connected |
| History repair | Mailbox repair skips chains that need a walk past 512 entries. A live session can close the gap. |
| Manual sync | Initially 45 seconds. A live exchange making progress can extend the wait to 20 seconds after the last progress, up to 120 seconds total. |

:::details[Shared vault allowances per person per UTC day]
Each device counts the following separately for each shared vault.
Sessions and mailbox items share the incoming allowances.

| Traffic | Allowance |
| --- | --- |
| Incoming statements | 8 MiB for the owner, 1 MiB per guest |
| Incoming entries | 64 MiB, including reservations for automatic file downloads |
| Answers to requests | 64 MiB |
| File ranges served | 256 MiB |

Verified owner removals can exceed the statement allowance. Between your
own devices, your verified edits and statements, answers and file ranges
are exempt.

Automatic offline downloads count toward the same allowance as automatic
sync downloads. The full encrypted file must fit in the remaining allowance.

Opening a file or making it available offline by hand spends no incoming
allowance. Private vaults have no daily intake limits.
:::

A relay receipt confirms storage only. A live session has no acknowledgment
for individual Bundles. A sender can finish while the receiver still checks
the last change.

Manual sync waits for all eligible connected peers to finish exchanging
changes. With none present, only newly committed mail counts as success.
For the separate mailbox status, see [Check sync](/docs/peer-to-peer/vaults/#check-sync).

## Observable metadata

| Observer | What it can see |
| --- | --- |
| Relay | IP addresses, times, room membership, connection IDs, padded sizes and which queue operations use the same ticket or slot |
| TURN server | Network addresses, timing and traffic volume for connections it carries |
| Peer | Addresses offered during connection setup, account membership, device labels, permissions and the history and requests shared with it |

Stable room and slot names let the relay recognize repeat activity even
after an address changes. The names omit account and device IDs. The
relay cannot read the encrypted vault contents.

Sync and removal have no delivery deadline. If the last copy of a key,
header or file disappears, the protocol cannot reconstruct it.
See [Peer-to-peer security model](/docs/protocol/security/) and
[Troubleshoot peer-to-peer sync](/docs/troubleshoot-peer-to-peer-sync/).
