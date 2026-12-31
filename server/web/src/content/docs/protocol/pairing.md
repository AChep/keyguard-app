---
title: Pairing and recovery protocol
description: How two devices confirm a pairing, authorize a new device, invite a guest or restore a member's keys from a recovery box.
section: security
type: reference
toc: true
order: 60
platforms: all
stage: beta
related: [protocol/security, protocol/keys, protocol/history, protocol/sync]
---

Pairing adds one peer-to-peer account to a new device. This reference lists
the messages and checks for each of the three live pairing flows in format 1
and the separate invitation for [linked devices](/docs/linked-devices/).

## Pairing roles

The **existing device** has the account. The **new device** generates fresh
device keys and joins it. The **showing device** shows a temporary pairing
code and the **reading device** reads it. The purpose in the code determines
who shows it and whose personal keys the new device will use.

| Purpose | Who shows the code | Where the personal keys come from |
| --- | --- | --- |
| `1` [Add a device](/docs/peer-to-peer/vaults/#add-a-device) | Your active device in a private or shared vault | Your existing device seals your keys to your new device. |
| `2` [Invite a person](/docs/peer-to-peer/shared-collections/#invite-a-person) | The shared vault's owner | The guest's device generates a new identity. |
| `3` [Recover a shared vault](/docs/peer-to-peer/recover-from-a-lost-device/#recover-a-shared-vault) | Any active member, including a guest | Your new device opens a recovery box with your saved recovery code. |
| `4` [Add a device](/docs/peer-to-peer/vaults/#add-a-device) | Your new device | Your existing device seals your keys to your new device. |

In every flow the new device asks for its own app password before the
handshake. The password stays local. See [Keys and cryptography](/docs/protocol/keys/)
for key roles and [Keys at rest](/docs/protocol/keys/#keys-at-rest) for password wrapping.

## Pairing code

The pairing code contains a one-time secret. Its text form starts with
`KGP:` followed by uppercase RFC 4648 Base32 without padding. The reader
accepts either case and ignores surrounding whitespace.

| Field in wire order | Encoding |
| --- | --- |
| Header | `0x4B`, version `0x01`, flags `0x04`. Bits 1–3 of the flags give scope 2 for peer-to-peer accounts. All other bits are zero. |
| Secret | 32 random bytes used as the Noise pre-shared key and in the six-digit check |
| Showing device key | 32-byte X25519 public key from that device's `sessionKey` for this account |
| Expiry | Unsigned 32-bit Unix time in seconds |
| Relay URL, then ICE URL | Each has an unsigned 16-bit length followed by up to 1,024 UTF-8 bytes. Zero length selects the default. |
| Extensions | Up to 256 bytes total. Each has a one-byte type, an unsigned 16-bit length and the value. |

Integers in the code are big-endian. A reader rejects unknown extensions
with the high bit set and skips other unknown extensions.

- `0x81` carries exactly one purpose byte. Missing, duplicate, unknown or
  mismatched purposes stop pairing before the connection.
- `0x83` selects a profile with one byte. This build omits the extension and
  accepts only profile `0x04`, the default. Duplicate, zero or malformed
  profile values fail.
- `0x02` with a single zero byte turns off **Relay storage** on the new
  device. Otherwise storage defaults to on.

With purpose `4` the showing device doesn't know the account's relay yet. Its
code names only the relay for the pairing. The account's relay settings
arrive later. See [Adding your own device](#adding-your-own-device).

The first completed handshake consumes the code, even if someone rejects
the digits. The showing device must keep the pairing open. For the
expiry times, see [The devices won't pair](/docs/troubleshoot-peer-to-peer-sync/#the-devices-wont-pair).

## Noise handshake

Pairing uses relay forwarding only. Both devices join a temporary room
derived from the code secret. With purposes `1` to `3`, the ICE URL and
storage preference apply to later sync.

The reading device starts the stream with byte `0x04` to select the Noise
`XXhfs+psk3` profile. Keyguard uses ML-KEM-1024 for the exchange named
`Kyber1024` in the profile.

| Sender | Bytes | Handshake |
| --- | ---: | --- |
| Reading device | 1,632 | Starts the exchange with fresh X25519 and ML-KEM-1024 public keys. |
| Showing device | 1,680 | Returns the ML-KEM ciphertext and its ephemeral and encrypted static X25519 public keys. |
| Reading device | 64 | Sends its static key under encryption after checking the showing device's static key against the code. |

All three messages have empty application payloads. Each device uses the
X25519 part of its account-specific session key as its Noise static key.
Both retain the final 32-byte handshake hash, `hh`, for this pairing.

:::details[Room and handshake inputs]
`‖` concatenates bytes. The relay room ID is the hexadecimal encoding of
the HMAC result. Within the room the showing device uses name `0` and
the reading device uses `1`.

```text
profile = Noise_XXhfs+psk3_25519+Kyber1024_ChaChaPoly_SHA256
room = HMAC-SHA256(secret, "keyguard-invite-room")
prologue = "kg-native/v1/pair" ‖ 0x00 ‖ purpose ‖ 0x04
```
:::

## Six-digit confirmation

The digits let you compare the two ends of a handshake.
Each device generates a fresh 32-byte random value called a nonce.
The showing device commits to its nonce before learning the other one.

| Type | Sender | Content |
| --- | --- | --- |
| `0x40` Commit | Showing | Hash of its nonce with the label `sas-commit` |
| `0x41` Nonce | Reading | Its own nonce |
| `0x42` Reveal | Showing | The nonce it committed to |
| `0x43` Confirm | New | Empty message after local approval |

The reading device checks the revealed nonce against the commitment.
It then shows six digits. You enter them on the showing device, or read
them to the other person over a separate channel. The showing device can't
know who read its code, so it approves only when the entered digits match its
own. On the reading device, you confirm that the digits match.

The existing device waits for both local approval and `Confirm`, in either
order, before releasing account records. Its first response signals that
both sides approved. For the separate check of vault identity, see
[Vault fingerprint and pairing digits](/docs/protocol/keys/#vault-fingerprint-and-pairing-digits).

:::details[Digit derivation]
`low` and `high` are the two static X25519 public keys in ascending byte
order. The reading device's nonce comes first. The purpose occupies one byte.

```text
commit = SHA-256("kg-native/v1/sas-commit" ‖ 0x00 ‖ showingNonce)
info   = "kg-native/v1/sas" ‖ 0x00 ‖ purpose ‖ low ‖ high
         ‖ readingNonce ‖ showingNonce
output = HKDF-SHA256(ikm=secret, salt=hh, info=info, length=4)
digits = unsignedBigEndian(output) mod 1000000
```

The display pads the decimal result on the left with zeros to six digits.
:::

## Account messages

All messages after the handshake use the encrypted, padded frames in
[Sync and relay protocol](/docs/protocol/sync/). Pairing skips the sync
`Hello` message. The version and purpose in the pairing code fix the layouts.

| Type | CBOR payload |
| --- | --- |
| `0x44` Statements | A nonempty array of encoded statements, each a byte string |
| `0x45` Boxes | A nonempty array of recovery boxes, each a byte string |
| `0x46` Flow | An array starting with the message number for this flow |

The sender splits large batches across messages. The next numbered
`Flow` message marks the end of the batches. The numbers below refer to
these arrays, independently of the frame sequence.

The account history starts with `genesis`, whose ID identifies the vault.
The new device checks the account, signatures and minimum version.
An active `deviceAdd` in that history must contain the existing device's
handshake key.

[Signed vault history](/docs/protocol/history/) describes the statement rules.
The formulas below use [Notation and labels](/docs/protocol/keys/#notation-and-labels).
Each `PSign` combines an Ed25519 signature and an ML-DSA-65 signature.

### Adding your own device

Purposes `1` and `4` use these messages.
Both devices act for the same person. The existing device supplies
the next statement number `n` and the previous statement IDs `prev`.
The new device signs a `deviceAdd` body containing those values, its public
keys and any device label and platform.

| Sender | Messages in order | Receiver checks |
| --- | --- | --- |
| Existing | Statements, then `[1, n, prev]` | The new device checks the history and identifies the person behind the existing device. |
| New | `[2, body, deviceSig]` | The existing device reconstructs the proposed `deviceAdd` body byte for byte. It checks the keys, device signature and match to the new device's Noise key. |
| Existing | `[3, deviceAdd, sealed]` | The new device checks its original body and signature, then the person's signature. It opens the sealed keys and checks them against the person's public keys. |

With purpose `4`, message 1 is `[1, n, prev, relay, ice, storage]`. `relay`
and `ice` are the account's URLs as text, each up to 1,024 UTF-8 bytes and
empty for the default. `storage` is the **Relay storage** setting as a boolean.
The new device learns only now which account it joins. Before it sends
message 2, it stops if it already has the account or can't use the relay.
The existing device has signed nothing by then.

After checking message 2, the existing device asks for approval.
It signs and stores the enrollment before sending message 3.
The seal binds the personal keys to this enrollment and handshake.

```text
context = accountID ‖ personID ‖ deviceAddID ‖ hh
keys    = CBOR({1: signingSeed, 2: sealingSecret})
sealed  = Seal(newDevice.sessionKey, "person-keys", context, keys)
```

**Linked devices** can instead exchange an invitation through relay storage.
The receiving device publishes two single-use hybrid encryption keys
signed by its link authority for the pair. One is a spare for an offline
retry. The existing device approves one vault and signs a grant sealed to
one unused key. It includes the personal keys
and a file key for the encrypted statement history. The grant expires within
seven days. No recovery code or relay access token travels with it.

The receiving device opens its key with its app password. It checks the
grant, account history, personal keys and sending device before signing its
own `deviceAdd`. It saves the vault and queues that statement for the
sender in one transaction. The sender acknowledges the reply after
processing it. A device that accepted before expiry or withdrawal can
still finish joining when its reply arrives later.

Linked devices carry this first statement
because the sender doesn't know the new vault device yet. After that,
the vault uses the [Sync and relay protocol](/docs/protocol/sync/).

### Guest invitation

The owner authorizes a new person. The guest's device generates its
personal keys and recovery code locally. Its join request contains
public keys, a recovery commitment and a signed proof.

| Sender | Messages in order | Receiver checks |
| --- | --- | --- |
| Owner | `[1, genesis]` | The guest verifies the founding signatures, vault type and minimum version. |
| Guest | `[2, signKey, sealKey, kit, pqSignKey, sig]` | The owner verifies the guest's proof against this account and handshake. |
| Owner | Statements, then `[3, personAdd, nameRecord]` | The guest checks the same `genesis`, an active owner device, the owner's signature, all four guest values, the name hash and active membership. |
| Guest | `[4, deviceAdd]` | The owner checks that the new person and device signed the enrollment and that its session key matches the guest's handshake key. |

The guest signs the following bytes with both personal signing keys.
`kit` is the recovery commitment.

```text
proof = accountID ‖ hh ‖ signKey ‖ sealKey ‖ kit ‖ pqSignKey
sig   = PSign(guest, "sig/join", proof)
```

After the owner approves, the existing device reads the
current statements again to check its authority. It signs and stores
`personAdd` with the name record before sending message 3.

The guest creates a recovery box and stores the account before sending
message 4. Collection access requires a separate grant.

### Recovery with a helper

An active member of the shared vault can help another member recover.
The helper confirms the pairing without unlocking a personal signing key.

| Sender | Messages in order | Receiver checks |
| --- | --- | --- |
| Helper | Statements, then Boxes, then `[1]` | The new device checks the shared vault and the helper's active device. It tries the boxes in order with the saved code and checks that the recovered person remains active. |
| New | `[2, deviceAdd]` | The helper checks the active person, both signatures, the handshake key and whether the account accepts the enrollment. |

After both approvals the helper rechecks its membership and sends every
recovery box it holds. The new device sees the account statements and
encrypted boxes before it proves it holds any personal keys.

The new device opens the matching box locally. It signs with its fresh
device keys and recovered personal keys, then stores the account before
sending message 2.

The helper never receives the recovery code. The final enrollment
identifies the recovered person. Items and attachments arrive later from
devices that hold them.

## Recovery code and box

The recovery code belongs to one person in one vault. It stays valid
after recovery. Anyone with the code and its matching box can recover
that person's keys.

Keyguard creates a recovery box for both vault types. Only a shared
vault can have another member who can supply that box after you lose
all your devices. A private vault has no recovery flow. For instructions, see
[Save your recovery code](/docs/peer-to-peer/shared-collections/#save-your-recovery-code).

| Value | Format |
| --- | --- |
| Saved code | 32 random bytes with a version byte and a two-byte checksum. The display groups 56 unpadded Base32 characters into 14 groups of four separated by dashes. |
| `kit` | A 32-byte commitment in the owner's `genesis` or the guest's `personAdd`. Format 1 uses the kit signing keys only for this commitment. |
| Recovery box | A signed record containing the account and person IDs in cleartext and the two encrypted 32-byte personal secrets. |

The device that generates the personal keys creates the box once the
person's ID exists. Devices keep the first validly signed box per person.
The new device checks the signed IDs and both signatures against the
founding or membership record before opening the box.

It then checks that the recovered signing seed reproduces both public
signing keys and that the sealing secret reproduces the public sealing key.
A removed member can't rejoin with the old code.

:::details[Recovery encodings]
The reader ignores dashes, whitespace and case. It checks the version,
length and checksum before starting a pairing. `code` below means the
original 32 random bytes.

```text
check = firstTwoBytes(H("kit/check", 0x01 ‖ code))
paper = Base32(0x01 ‖ code ‖ check)

edSeed  = KDF(code, "kit/sign", "", 32)
pqSeed  = KDF(code, "kit/sign-mldsa", "", 32)
boxKey  = KDF(code, "kit/box", "", 32)
kit     = H("kit-key", Ed25519Public(edSeed) ‖ ML-DSA-65Public(pqSeed))

secrets = CBOR({3: signingSeed, 4: sealingSecret})
sealed  = Box(boxKey, "kit-box", accountID ‖ personID, secrets)
body    = CBOR({1: 1, 2: accountID, 3: personID, 4: sealed})
box     = CBOR([body, PSign(person, "sig/kit-box", body)])
```

`Box` prepends a 24-byte random nonce to the XChaCha20-Poly1305 ciphertext
and tag. The label and both IDs form the associated data. The person
signs the encoded body, which the outer array carries as a byte string.
:::

## Limits and failures

| Limit | Scope |
| --- | --- |
| 256 KiB | Each encoded statement or box |
| 1 MiB | Each padded message |
| 16,384 statements and 16 MiB | All Statements batches together, in every flow |
| 16,384 boxes and 16 MiB | All Boxes batches together, separately, during recovery |

The totals count encoded object bytes only. Array headers, byte string
prefixes, frames, padding and numbered Flow messages don't count.
The reader rejects the first batch that exceeds either limit.

- The reading device stops if the showing device's key differs from the code.
  A failed handshake can leave the code available for another attempt
  until expiry.
- An invalid commitment, rejected digits, malformed message, unknown type
  or out-of-order message ends the exchange.
- A device below the account's minimum version can't pair. A removal that
  takes away a participant's authority can stop a pairing in progress.
- The existing device checks the limits before it connects to your own new
  device, signs an invitation or sends recovery data.
- A failed recovery can mean the helper lacks the matching box or the
  person lost access. The app gives the same message for both.
- A disconnect doesn't undo a local transaction. One device can retain a
  signed enrollment or membership even if its peer never received it.
- After an invitation or recovery, the first sync confirms that a peer
  knows the new device. See [The new device is waiting for confirmation](/docs/troubleshoot-peer-to-peer-sync/#the-new-device-is-waiting-for-confirmation).
