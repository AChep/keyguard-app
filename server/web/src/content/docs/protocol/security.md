---
title: Peer-to-peer security model
description: How a device decides which vault changes to trust, what other people and the relay can see, and where protection ends.
section: security
type: concept
order: 40
platforms: all
stage: beta
related: [peer-to-peer/vaults, peer-to-peer/shared-collections, peer-to-peer/recover-from-a-lost-device, security]
---

In a peer-to-peer account, each device builds its own view of the vault
from signed records. It can verify an edit even if a different device
delivers it days later.

## Technical specification

This specification covers Keyguard's implementation of format 1.
The protocol is in development and hasn't had an independent security audit.

| Question | Reference |
| --- | --- |
| Which keys protect the vault, and when does Keyguard need the app password? | [Keys and cryptography](/docs/protocol/keys/) |
| How does a new device establish who it's talking to? | [Pairing and recovery protocol](/docs/protocol/pairing/) |
| What makes an edit valid, even after someone loses access? | [Signed vault history](/docs/protocol/history/) |
| How do changes and files reach another device? What can the network see? | [Sync and relay protocol](/docs/protocol/sync/) |

## Who controls a vault

The first device signs a founding record called `genesis` with the owner's
keys. Its ID identifies the account and its owner. The vault type is permanent.

A private vault has one person and accepts only that person's devices.
A shared vault has one owner and can have guests. Each account uses fresh
keys, even for the same person on the same phone.

| Decision | Required authority |
| --- | --- |
| Who belongs to the shared vault, which collections exist and who can read or edit each one | The owner's personal signing keys |
| Which devices act for a person | That person's signing keys and proof from each new device |
| Who can change a shared item | The writing device's signature and a record authorizing its user to edit that collection |
| Which edits survive a cut-off | The owner's signed record of the history to keep |

The owner can read every shared collection. Each person's folders,
favorites and ignored alerts belong to a separate private part. Even the
owner doesn't receive a guest's private part.

## Trust between devices

When you pair devices, comparing the six digits checks that both screens
refer to the same connection. You still need to know who controls the
other device. Later connections use the public keys recorded at enrollment.

Keyguard combines X25519 and ML-KEM-1024 for key exchange. It checks both
Ed25519 and ML-DSA-65 signatures on enrollment and access changes. Individual
item edits carry an Ed25519 signature alone.

## A password change from phone to laptop

Suppose Alex owns the Family collection and Jordan can edit it. Jordan
changes the Streaming password on a phone while Alex's laptop is offline.

| Stage | What happens |
| --- | --- |
| Save | The phone checks Jordan's edit permission, encrypts the new value and signs a header that identifies the encrypted payload. |
| Commit | The phone saves the signed entry, the updated item and the list of changes to send in one local database transaction. |
| Delivery | The laptop can receive the entry from Jordan's phone, another authorized device or an encrypted relay message. |
| Verification | The laptop checks the account, the phone's enrollment and signature, Jordan's grant, the earlier entries and any applicable removals. |
| Display | The laptop checks the payload against the signed header and opens it with the collection key. It applies the change to the named field. |

If a required record is missing, the laptop waits for it. A **Can view**
grant lets Jordan decrypt the password, but the laptop won't accept an
edit signed under that grant.

Devices with the same evidence and keys apply the same rules in any
arrival order. They can disagree while one lacks a change or a removal.
A signature alone can't tell the laptop whether it has the latest password.

## What others can see

- **Other members** can see device labels, platforms and permissions by ID.
  Everyone receives the owner's name and the shared vault icon. Guests
  receive other guests' names when they share a collection. Only your
  devices receive your personal icon.
- **A collection reader** can copy an item's contents even with view-only access.
- **The relay** sees connection metadata and can link repeated exchanges.
  It can delay or discard messages. It has no vault keys and can't grant
  access or sign changes for a device.

## Limits of protection

| Situation | Consequence |
| --- | --- |
| A device hasn't heard of a removal | It can keep sharing under the old permissions. No deadline guarantees that a removal reaches every device. |
| A former guest has a copy | The old collection key can't open edits encrypted with its replacement. Passwords the guest already knows still work until you change them. |
| Someone has an unlocked device | They can read what the app can read and may be able to edit it. The [Security model](/docs/security/) covers local protection. |
| Someone obtains the owner's personal keys | They can act as the owner. Format 1 has no ownership transfer or replacement for those keys. |
| The last copy of a key, file or required record disappears | Sync and recovery can't recreate missing data. A recovery code restores access only with the matching encrypted keys. |
| A peer or the network exhausts resources | Message limits and quotas bound parts of the work. WebRTC receive buffers still lack a hard memory limit. |
