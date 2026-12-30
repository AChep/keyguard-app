# Add a vault to a linked device later

One device approves one private or shared vault for an already linked device.
The recipient joins as the same person, including when that person is a guest.
Either device can sleep through the other device's work. Both need access to
the relay used by Linked devices. The sender must wait for **Sent**.

## Trust and consent

**Sending authorizes access.** After password or configured device approval,
the sender entrusts the recipient with a sealed copy of the person's keys.
The recipient needs its own app password to open that copy. No relay-side
action can guarantee revocation after delivery. Expiry and withdrawal protect
cooperating clients. Neither protects against retention of a downloaded copy.
A signed history only establishes membership as of that snapshot.

The admitted Ed25519 link authority authenticates the receiving key. Its seed
is wrapped separately from the unlocked database. Resealing that seed during
an app password change preserves access to pending invitations. Hybrid
encryption of a grant does not change the trust placed in the link authority.

## Wire format

[LinkedVaultProtocol](../../common/src/commonMain/kotlin/com/artemchep/keyguard/provider/nativeaccount/pairing/LinkedVaultProtocol.kt)
defines the version 1 fields. Serialized bytes use Kotlin serialization's
default compact JSON in declaration order, UTF-8, omitted defaults, and padded
standard Base64 for binary fields. Link keys use the existing roster encoding.
Readers ignore unknown optional fields only on the outer packet. Nested
keys, grant headers and replies retain their exact schema. Incompatible versions
must use separate versioned inbox IDs and sealing contexts.
Times are epoch milliseconds. Direction includes the actual group nonce,
sender ID and receiver ID. The local database group key `app` never substitutes
for the group nonce.

- Derive separate directional state ID and sealing keys from the existing
  pair mailbox keys with HKDF-SHA256 and the respective info strings
  `keyguard/vault-inbox/id/v1` and `keyguard/vault-inbox/seal/v1`. Retain the
  recipient's mailbox KEM. Sign `keyguard/vault-inbox/v1`, a zero byte and
  the packet bytes with the sender's link signing key. Prefix the 64-byte
  signature to the JSON and seal as a mailbox item. Bound the sealed packet
  to 256 KiB or the relay's lower limit. Each direction owns one latest
  packet and an increasing revision. Packets carry independent receiving key,
  grant, reply, acknowledgement and consumed generation fields.
- While linking, on password unlock or on **Enable vault invitations**, fill
  the receiving key and its spare for each peer. Generate a separate 32-byte
  secret for each key. Derive a native X25519 and ML-KEM-1024 sealing key.
  Sign the native `linked-receive/v1` hash of the route, generation, expiry
  and public key with the receiver's link authority. This hash identifies
  the key. Derive a wrapping key from the authority seed with
  `linked-wrap-key/v1`, then box the secret with `linked-wrap/v1`. Both
  operations use the key ID as context. Only the signed public package
  travels. It expires after 90 days. Its presence signals support.
- Encrypt the ordered statements with a fresh 32-byte file key. Encode the
  count and each length as unsigned big-endian 32-bit integers, followed
  by the corresponding bytes. Pad the final piece with zero bytes. Use the
  existing 64 KiB blob framing and last-piece authentication. The live
  pairing bounds apply. Upload under a random 32-byte, lowercase hex ID.
  Include the ID and SHA-256 of the ciphertext in the header. No item
  payloads, attachments, passwords, recovery codes or bearer tokens travel.
- Seal the file key, personal signing seed and personal sealing secret
  (32 bytes each) with `linked-grant/v1` to that dedicated receiving key.
  The context is the `linked-header/v1` hash of the header. Sign the
  `linked-offer/v1` hash of the context and ciphertext with the native
  device using `sig/linked-offer/v1`. This digest identifies the grant.
  Publish only after uploading history. The deadline is bounded by seven
  days, the receiving key expiry and relay retention.

## Delivery and installation

The relay worker follows the active roster and all-device storage gate.
It can exchange invitations without a live peer or a native vault session.
The encrypted vault database persists the latest inbound and outbound
packets and local key wrapping. Acknowledged relay writes advance the
published revision. The transfer allows one pending grant per direction.
A decline, expiry or withdrawal retires the key. A sender may use the
signed spare for a new approval while the recipient is still offline.
The recipient retires skipped generations up to the sender’s consumed
generation, keeping the one matching a current grant. The private half of
the spare stays separately wrapped in the local database. Password unlock
fills missing keys without invalidating a pending grant. A successful
acceptance consumes the current key and refills the spare. It preserves
the previous spare because the sender may have already used it for a
different vault. The two supported clients that link directly
prepare automatically. Other devices in the group can use the next
password unlock or explicit setup.
Explicit setup is available in **Vault invitations**. No password is
persisted and biometric unlock does not open the authority.

The recipient verifies the current link and deadline, opens the grant with
local password approval, verifies the statement history and sender's proof,
and matches all derived personal public keys. It generates fresh device keys
and signs a normal `deviceAdd` as both the person and the new device. In one
transaction, it installs the account with `installedBeforePeer`, replaces
the receiving key and queues the statement and the new device signature over
the grant digest and statement ID under `sig/linked-reply/v1`.

The sender verifies the response against the grant and its current account
and applies normal statement intake before acknowledging the grant digest.
A relay write confirms publication only. The packet's `ack` names a processed
reply. An incomplete removal delays intake until the missing pages arrive.
The optional `rejected` flag defaults to false. Until first contact, a
fresh invitation for the same vault and person can introduce the existing
device again, even after relinking. It keeps local items and relay settings.

Expiry, withdrawal and relay eviction stop delivery. They never acknowledge
a reply. The sender keeps the digest, account, person, device and generation
for up to two closed offers while the peer still advertises those keys.
It handles an introduction before pruning those records because acceptance
and key replacement travel together. A valid delayed introduction can
therefore finish even after withdrawal. A later offer can supersede an
unconfirmed decline. An acceptance waits for its matching acknowledgement.

Both devices prioritize the other for mailbox delivery until first contact
or seven days, within the ordinary limit of two devices per person.
This preference does not count as contact.

This first response travels through Linked devices because native mailbox
discovery requires an already known device. Vault items follow through
ordinary native sync. QR pairing, guest invitations and recovery retain
their live handshake.

## Verification

[LinkedVaultE2eTest](../../integration/p2pE2eTest/src/p2pE2eTest/kotlin/com/artemchep/keyguard/integration/p2p/LinkedVaultE2eTest.kt)
uses a real relay, encrypted databases and non-overlapping clients after
linking. It covers the first native item transfer, relay restart, password
failure, duplicate acceptance, decline, key replacement, withdrawal, unlink,
a resend after eight days offline, delayed replies, password changes,
guest enrollment, reconnect after relinking, two vaults in flight and first
sync with a third device.
The protocol and implementation still need independent security review
before release.

## Research behind the design

[MLS key packages](https://www.rfc-editor.org/rfc/rfc9420.html#section-10) and [Welcome messages](https://www.rfc-editor.org/rfc/rfc9420.html#section-12.4.3.1) illustrate how an absent
recipient can publish an authenticated key in advance. [Signal’s PQXDH specification, section 4.2](https://signal.org/docs/specifications/pqxdh/) explains the replay risk of reusable initial
keys. [Sesame](https://signal.org/docs/specifications/sesame/) models message loss, duplication,
clock differences and device state rollback. These are design precedents. Keyguard retains its
own signed history and cryptographic primitives. This design does not assume the security
guarantees of those protocols.
