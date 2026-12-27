---
title: Keys and cryptography
description: The keys, labels, derivations, signatures and sealing that peer-to-peer accounts use, and how a device stores its secrets.
section: security
type: reference
toc: true
order: 50
platforms: all
stage: beta
related: [protocol/security, protocol/pairing, protocol/history, protocol/sync]
---

This reference describes the keys, algorithms and secret storage of peer-to-peer accounts in format 1.
The [Peer-to-peer security model](/docs/protocol/security/) explains which decisions each key authorizes.

## Algorithms

Format 1 fixes the algorithms for stored records. Pairing and live sessions
use separate handshake profiles.

| Purpose | Algorithm | Reference |
| --- | --- | --- |
| IDs and commitments | SHA-256 | [FIPS 180-4](https://csrc.nist.gov/pubs/fips/180-4/upd1/final) |
| Signatures | Ed25519, verified by the strict rules below | [RFC 8032](https://www.rfc-editor.org/rfc/rfc8032) |
| Second signature of people and devices | ML-DSA-65, pure, empty context, hedged | [FIPS 204](https://csrc.nist.gov/pubs/fips/204/final) |
| Key derivation | HKDF-SHA256, extract and expand | [RFC 5869](https://www.rfc-editor.org/rfc/rfc5869) |
| Encryption under a key | XChaCha20-Poly1305 with a 24-byte nonce and a 16-byte tag | [XChaCha20-Poly1305](https://doc.libsodium.org/secret-key_cryptography/aead/chacha20-poly1305/xchacha20-poly1305_construction) |
| Sealing to a public key | X25519 and ML-KEM-1024 together | [RFC 7748](https://www.rfc-editor.org/rfc/rfc7748), [FIPS 203](https://csrc.nist.gov/pubs/fips/203/final) |
| App password stretching | Argon2id, version 0x13 | [RFC 9106](https://www.rfc-editor.org/rfc/rfc9106.html) |
| Object encoding | Deterministic CBOR in a restricted subset | [RFC 8949](https://www.rfc-editor.org/rfc/rfc8949.html) |
| Random bytes | The operating system's generator | |

The [Noise](https://noiseprotocol.org/noise.html) profiles appear in
[Pairing and recovery protocol](/docs/protocol/pairing/) and [Sync and relay protocol](/docs/protocol/sync/).

An Ed25519 signature `R ‖ S` by public key `A` over message `M` is valid only if all three rules hold.

1. `S` is below the group order.
2. `A` and `R` are canonical encodings of curve points, and neither is a point of small order.
3. `[S]B = R + [k]A` holds without cofactor multiplication, where `k` is SHA-512(`R ‖ A ‖ M`) reduced by the group order.

A statement that carries a public key is checked when it arrives.
It is malformed if its Ed25519 key fails rule 2 or its X25519 key has small order.
The same holds if its ML-KEM-1024 key fails the check of FIPS 203, section 7.2.

## Notation and labels

Format 1 separates operations by purpose. For example, hashing the same
bytes as an entry and as a statement uses two different prefixes.
The notation below abbreviates `kg-native/v1/id/entry` as `"id/entry"`.

```text
H(label, data)               = SHA-256(label ‖ 0x00 ‖ data)                      32 bytes
Sign(key, label, data)       = Ed25519 signature of label ‖ 0x00 ‖ data           64 bytes
PSign(key, label, data)      = s ‖ ML-DSA-65 signature of label ‖ 0x00 ‖ data ‖ s,
                               where s = Sign(key, label, data)                   3,373 bytes
KDF(key, label, context, n)  = HKDF-SHA256(ikm = key, salt = empty,
                               info = label ‖ 0x00 ‖ context)                     n bytes
Aead(key, nonce, label, context, m)
                             = XChaCha20-Poly1305(key, nonce,
                               aad = label ‖ 0x00 ‖ context, m)                   m + 16 bytes
Box(key, label, context, m)  = nonce ‖ Aead(key, nonce, label, context, m)        m + 40 bytes
```

| Rule | Detail |
| --- | --- |
| Prefix | Each label is ASCII, begins with `kg-native/v1/` and contains no zero bytes. |
| Separator | One zero byte ends the label. The data or context follows it. |
| Joined bytes | `a ‖ b` carries no lengths. Each part has a fixed length, is a label, or comes last. |
| Integers | Big-endian outside CBOR. Record timestamps count milliseconds since 1970-01-01 UTC. |
| HKDF salt | Empty and always passed, so both HKDF steps run. Pairing digits are the one use with a salt. |
| Box nonce | 24 random bytes, written before the ciphertext. |
| `PSign` validity | Both parts must verify, the Ed25519 part under `signKey` and the ML-DSA-65 part under `pqSignKey`. |
| Signed records | The signature covers the encoded body bytes as received. A `deviceAdd` also binds the device's signature into the person's signature. |

[Signed vault history](/docs/protocol/history/) lists the object layouts and the rule for unknown map keys.

:::details[Label registry]{description="Format 1 labels by operation."}
| Label | Operation | Use |
| --- | --- | --- |
| `id/statement`, `id/entry`, `id/key`, `id/blob` | `H` | IDs |
| `name` | `H` | ID of a name record |
| `vault-icon` | `H` | ID of a salted shared vault icon record |
| `key-commit`, `key-after`, `keybox-holds` | `H` | Collection key commitment, its removal set and a keybox's key list |
| `hash/payload` | `H` | Payload hash in an entry header |
| `mark`, `tag` | `H` | IDs of a person's view of an item and of a tag |
| `kit/check`, `kit-key` | `H` | Recovery code check bytes and the kit commitment |
| `sas-commit` | `H` | Nonce commitment in pairing |
| `ends`, `person-statements` | `H` | Sync digests |
| `seal/keys` | `H` | Public values bound into a seal |
| `display/vault-fingerprint` | `H` | Vault fingerprint |
| `sig/statement`, `sig/device-add`, `sig/device-add-person`, `sig/kit-box`, `sig/join`, `sig/mailbox`, `sig/session-initiator`, `sig/session-responder` | `PSign` | Hybrid signatures |
| `sig/entry` | `Sign` | Entry header signature |
| `person/seal-x25519`, `person/seal-mlkem` | `KDF` | Sealing keys from a sealing or session secret |
| `person/sign-mldsa`, `device/sign-mldsa` | `KDF` | ML-DSA-65 seed from a signing seed |
| `key/header`, `key/payload` | `KDF` | Working keys of a collection key |
| `private-part` | `KDF` | Private-part key secret |
| `kit/sign`, `kit/sign-mldsa`, `kit/box` | `KDF` | Keys from a recovery code |
| `seal` | `KDF` | Seal encryption key |
| `wrap` | `KDF`, `Box` | Password wrapping |
| `room`, `mailbox-id`, `signal` | `KDF` | Relay names and the signaling key |
| `sas` | HKDF with a salt | Pairing digits |
| `keybox`, `person-keys`, `mailbox` | `Seal` | Hybrid seals |
| `what`, `payload`, `kit-box` | `Box` | Entry header fields, entry payload and recovery box |
| `blob` | `Aead` | Attachment pieces |
| `pair`, `session-hybrid` | Prologue | Noise handshake prologues |
:::

## Identifiers

Record IDs are 32-byte hashes. Item IDs are 16 bytes, so an item keeps its
identity as new edits change its contents.

| Object | ID |
| --- | --- |
| Statement, and so a person, device, collection or grant | `H("id/statement", statement bytes)`, signatures included |
| Account | The ID of its `genesis` statement. The owner's person ID is the same value. |
| Entry | `H("id/entry", header bytes)`, signature included |
| Collection key | `H("id/key", tag ‖ collection ‖ commit ‖ H("key-after", sorted removal ids))` |
| Private-part key | `H("id/key", 0x02 ‖ person)` |
| Attachment blob | `H("id/blob", blob bytes)` |
| Name record | `H("name", record bytes)` |
| Shared vault icon | `H("vault-icon", record bytes)` |
| Item | 16 random bytes drawn by its first writer. The all-zero ID holds the collection name in a collection and account metadata in a private part. |

The key ID's `tag` is 0x01 with the collection's ID.
In the `create` statement that makes the collection, `tag` is 0x00 and the collection is left out.

## Keys by role

Each account has its own personal and device keys. Network metadata
can still link activity across accounts.

| Key | Made from | Held by | Use | Lifetime |
| --- | --- | --- | --- | --- |
| Person signing key | 32 random bytes, the signing seed, drawn by the person's first device | Each of the person's devices, wrapped under the app password | Signs the person's statements and recovery box | The person's membership. Never renewed. |
| Person sealing key | 32 random bytes, the sealing secret, drawn by the same device | Each of the person's devices, inside the encrypted vault | Opens keyboxes. Derives the private-part key. | The person's membership. Never renewed. |
| Device signing key | 32 random bytes, the device's signing seed | That device | Signs entries, the device's enrollment, mailbox items and session proofs | From enrollment until removal |
| Device session key | 32 random bytes, the session secret | That device | Authenticates sessions. Opens what is sealed to the device. | From enrollment until removal |
| Collection key | 32 random bytes from an owner's device | The owner and each reader who receives it | Derives keys for the protected header fields and payloads | Readers retain earlier keys for old entries |
| Private-part key | Derived from the person's sealing secret | Each of the person's devices | Encrypts the person's private part | As long as the sealing secret |
| File key | 32 random bytes drawn by the device that adds a file | Readers of the entry payload that carries it | Encrypts one attachment blob | One blob |
| Recovery code | 32 random bytes drawn when the account is made or joined | That device, wrapped, until saved or discarded | Opens the person's recovery box | The person's membership |
| Seal key | One X25519 key pair and one ML-KEM encapsulation per seal | Nobody after sealing | Encrypts one sealed object | One ciphertext |
| Wrapping key | Argon2id and HKDF from the app password | The local device during use | Wraps the signing seed or a waiting recovery code | One wrapping operation |

- The device that invites a person never holds that person's secrets. The invited device draws them.
- A removed device does not return. Enrolling again creates a new device with new keys.
- Format 1 has no statement that renews a person's keys.

## Key derivation

Each seed or secret is 32 random bytes. Every other key in the table comes from one of them.

| Derived key | Formula |
| --- | --- |
| Person Ed25519 key | The key pair of the signing seed |
| Person ML-DSA-65 key | `KeyGen_internal(KDF(signing seed, "person/sign-mldsa", "", 32))` |
| Person X25519 sealing key | `KDF(sealing secret, "person/seal-x25519", "", 32)` |
| Person ML-KEM-1024 sealing key | Key generation from `KDF(sealing secret, "person/seal-mlkem", "", 64)`, read as `d ‖ z` |
| Device Ed25519 key | The key pair of the device's signing seed |
| Device ML-DSA-65 key | `KeyGen_internal(KDF(device signing seed, "device/sign-mldsa", "", 32))` |
| Device session keys | The two sealing-key derivations above, applied to the session secret |
| Header key | `KDF(collection key, "key/header", collection ‖ key id, 32)` |
| Payload key | `KDF(collection key, "key/payload", collection ‖ key id, 32)` |
| Private-part key secret | `KDF(sealing secret, "private-part", acct ‖ person, 32)` |

- A public sealing key is the X25519 public key followed by the ML-KEM-1024 encapsulation key, 1,600 bytes. A person's `sealKey` and a device's `sessionKey` share this form.
- An ML-DSA-65 public key, `pqSignKey`, is 1,952 bytes.
- No device stores an ML-DSA-65 private key. The native library derives it from the seed again for each signature.
- A signing seed and a sealing secret together encode a person's private keys in 64 bytes.

[Recovery code and box](/docs/protocol/pairing/#recovery-code-and-box)
describes how the recovery code derives a separate set of keys.

## Signatures

A person and a device each sign with `PSign`, which is Ed25519 followed by ML-DSA-65 over the same bytes and the Ed25519 signature.
Entry headers are the exception and carry Ed25519 alone.

| Signature | Label | Signer | Scheme | Signed bytes |
| --- | --- | --- | --- | --- |
| Statement `sig` | `sig/statement` | Person | `PSign` | The statement body |
| `deviceAdd` `deviceSig` | `sig/device-add` | The new device | `PSign` | The `deviceAdd` body, which carries the device's public keys |
| `deviceAdd` `sig` | `sig/device-add-person` | Person | `PSign` | `body ‖ deviceSig` |
| Recovery box | `sig/kit-box` | Person | `PSign` | The box body, which names the account and person |
| Join request | `sig/join` | The invited person's new key | `PSign` | `acct ‖ hh ‖ signKey ‖ sealKey ‖ kit ‖ pqSignKey` |
| Mailbox item | `sig/mailbox` | Giving device | `PSign` | The item body, with sender, receiver and the removal list |
| Session proof | `sig/session-initiator`, `sig/session-responder` | Each device | `PSign` | `hh`, the 32-byte handshake hash |
| Entry header | `sig/entry` | Writing device | `Sign` | The header body |

- A `genesis` statement is signed with the keys it carries.
- Every other statement is checked under the `signKey` and `pqSignKey` of the statement that made its signer.
- A `deviceAdd` carries two signatures. The device signs the body, and the person signs the body with the device's signature.
- An entry header binds the account, device, authorizing statement, key ID and encrypted fields. It also binds the previous entry and payload hash when present.

These values have no signature of their own.

| Value | What binds it |
| --- | --- |
| Entry payload | The header signs `H("hash/payload", payload bytes)`. |
| Attachment blob | Its ID is the hash of its bytes, and the ID sits inside an entry payload. |
| Name record | The signed statement carries the record's hash. |
| Shared vault icon | The owner's signed `settings` statement carries the record's hash. |
| Keybox | It sits inside a signed statement of the owner. |
| Sealed person keys in pairing | The seal's context names the account, person, new `deviceAdd` and `hh`. |

These parts of format 1 rest on a classical algorithm.

| Part | Algorithm |
| --- | --- |
| Entry header signatures | Ed25519 |
| Static keys of the pairing and session handshakes | X25519. Each handshake adds an ML-KEM-1024 exchange, and each session adds two `PSign` device proofs. |
| Relay room names, mailbox slot names and the signaling key | X25519 shared secret of two session keys |
| Vault fingerprint | Hashes the account ID and the owner's Ed25519 `signKey`. The account ID covers the whole `genesis`, `pqSignKey` included. |

## Hybrid seal

`Seal(key, label, context, plaintext)` encrypts to a public sealing key `X ‖ M`. It identifies no sender.

1. Generate an X25519 key pair `e`, `E`. Compute `sx = X25519(e, X)`. Stop if `sx` is all zeros.
2. Compute `(C, sm) = ML-KEM-1024.Encaps(M)`. `C` is 1,568 bytes and `sm` is 32 bytes.
3. Compute `k = KDF(sm ‖ sx, "seal", H("seal/keys", E ‖ C ‖ X ‖ M) ‖ label ‖ 0x00 ‖ context, 32)`.
4. Output `E ‖ C ‖ Aead(k, 24 zero bytes, label, context, plaintext)`.

A seal adds 1,616 bytes. The key `k` encrypts one message, so the nonce is fixed.
The recipient computes `sx = X25519(x, E)` and rejects an all-zero result.
It computes `sm = ML-KEM-1024.Decaps(C)`, derives `k` and checks the tag.
The two shared secrets stay inside the native library.

| Use | Sealed to | Label | Context |
| --- | --- | --- | --- |
| Keybox | The person's `sealKey` | `keybox` | `acct ‖ person ‖ H("keybox-holds", key ids)` |
| A person's keys for a new device | The device's `sessionKey` | `person-keys` | `acct ‖ person ‖ deviceAdd id ‖ hh` |
| Mailbox item | The receiving device's `sessionKey` | `mailbox` | `acct ‖ sender device id ‖ receiver device id` |

## Collection keys and keyboxes

Only a device of the owner makes a collection key, and only a statement of the owner declares one.
The statement publishes a commitment to the key and seals the secret to each reader in a keybox.

| Step | Rule |
| --- | --- |
| Generation | The owner's device draws 32 random bytes. The commitment is `H("key-commit", secret)`. |
| Declaration | A key record holds the collection, the commitment and `after`, the removals the key follows. Every device computes the key ID from the record. |
| First key | `create` declares one key and carries the owner's keybox for it. |
| Renewal on revoke | Each `revoke` declares a new key for its grant's collection. |
| Renewal on removal | A `personRemove` closes the old keys of all collections. The owner declares replacements in the removal or in later `rekey` statements. |
| `rekey` | Carries keyboxes and declarations that did not fit a removal. It also makes a key when the owner's device holds no open key of a collection. |
| Access | A `grant` seals as many missing collection keys as fit to the recipient. Later `rekey` statements carry the rest. |
| Sealing rule | The owner's device seals a key only when it holds every removal in the key's `after`. It seals only to a person with access once the statement counts. |
| Open and closed | A key is open while every removal of its collection that the device holds is in the key's `after` or declares the key. Otherwise it is closed. A device with no open key shows the collection read-only. |
| Retention | Readers keep earlier keys so they can open old entries. Key rotation leaves those entries unchanged. |
| Device removal | Removing a device declares no key. |
| Private vault | A collection has the one key its `create` declared. No `rekey` exists there. |

A device opens a keybox with its person's sealing secret.
It checks each secret against the declared commitment and drops one that does not match.
A statement still counts when its keybox does not open.

Entries name the key they use and bind their writer as associated data.

```text
what    = Box(header key,  "what",    acct ‖ dev ‖ auth, encoded fields)
payload = Box(payload key, "payload", acct ‖ dev ‖ auth, padded values)
```

Granting access again can reveal edits made while the reader had no
access. The new grant can carry keys for that interval.
File encryption uses a separate key per blob, as described in
[Attachment transfer](/docs/protocol/sync/#attachment-transfer).

:::details[Key and keybox layouts]{description="The keys part of a statement, as encoded maps."}
```text
keys   = { 1 after: [id], 2 new: [record], 3 boxes: [box] }
record = { 1 collection: id, 2 commit: 32 bytes, 3 after: [id] }
box    = { 1 person: id, 2 holds: [key id], 3 sealed: bytes }

sealed = Seal(person's sealKey, "keybox",
              acct ‖ person ‖ H("keybox-holds", key ids joined),
              secret1 ‖ secret2 ‖ …)
```

- A key's `after` is every ID in the statement's `after` and in the record's own, each once, sorted as bytes.
- A keybox names its keys in the clear in `holds`. Its plaintext is 32 bytes for each of them, in that order.
- A statement carries one keybox for each person. A device reads the first of two.
- A keybox for one key is 1,724 bytes. Each further key adds 66 bytes.
:::

## Private-part keys

A person's private part holds their personal icon, favorites, folders
and other item preferences.
Its key has no record and no keybox.

| Property | Value |
| --- | --- |
| Secret | `KDF(sealing secret, "private-part", acct ‖ person, 32)` |
| Key ID | `H("id/key", 0x02 ‖ person)` |
| Working keys | The header and payload derivations, with `person` in place of the collection |
| `person` | The ID of the `genesis` or `personAdd` that made the person |
| Declared by | No statement |
| Closed by | Nothing. No removal applies to it. |
| Stored | Never. Each device derives it from the sealing secret when needed. |
| Private entries | Exchanged only between two active devices of the same person |

## Keys at rest

Each device keeps its account secrets in the encrypted vault. The app password protects the personal signing seed and any waiting recovery code.

| Secret | Where | Protection |
| --- | --- | --- |
| Person signing seed | Account record in the vault | Wrapped under the app password, `purpose` 0x01 |
| Waiting recovery code | Account record in the vault, until saved or discarded | Wrapped under the app password, `purpose` 0x02 |
| Person sealing secret | Account record in the vault | Vault encryption |
| Device signing seed and session secret | Account record in the vault | Vault encryption |
| Collection keys | Vault database | Vault encryption |
| Private-part key | Not stored | Derived when needed |
| Wrapping key `K` | Not stored | Derived when you enter the app password, used and wiped |

```text
pw      = Argon2id(app password, salt, memory, passes, lanes)    32 bytes
K       = KDF(pw ‖ hw, "wrap", acct ‖ person ‖ purpose, 32)
wrapped = Box(K, "wrap", acct ‖ person ‖ purpose, secret)
```

| Parameter | Value |
| --- | --- |
| `salt` | 16 random bytes, drawn for each wrapping |
| Cost a device writes | 64 MiB of memory, 3 passes, 4 lanes. Wrapping refuses less. |
| Highest cost a device accepts | 1 GiB of memory, 64 lanes, and memory times passes up to 16 times that of the written cost |
| Stored with the wrapping | Salt, memory, passes and lanes |
| `hw` | Empty on every platform in format 1 |

- The app uses a separate salt for the local vault key. Each personal signing operation needs fresh approval.
- The personal sealing secret opens keyboxes. The device's session secret opens mailbox items.
- An unlocked device also signs entries and mailbox items with its device key.
- A change of the app password wraps the signing seed and a waiting recovery code again under the new password.
- Pairing keeps new device keys in memory until the account is stored. A retry after a crash draws new keys.
- Showing a waiting recovery code asks for the app password. After you save or discard it, the device removes the wrapping.

## Biometric approval

On supported Android devices you can enroll biometrics for one account.
This adds a second way to open the personal signing seed.
See [Approve changes](/docs/peer-to-peer/vaults/#approve-changes).

| Property | Protection |
| --- | --- |
| Enrollment | The app password opens the seed. A fresh strong biometric check authorizes encryption under a separate Android Keystore key. |
| Storage | A hardware-backed AES-256-GCM key protects the second copy. The encrypted file stays outside Android backups. |
| Binding | Authenticated data identifies the purpose, enrollment, local account, vault, person and device. |
| Approval | Each action requires a new biometric check. The resulting cipher opens the seed once for that decision. |
| Removal | Turning off approvals detaches the key and queues deletion. A missing or invalid key requires a new enrollment. |

Anyone who passes the biometric check can authorize adding another device.
An app password change keeps a working enrollment. A signing seed that needs
repair loses its enrollment. Showing a recovery code still needs the app password.

## Backup and restore limits

Format 1 binds no secret to device hardware. The table lists what follows for copies of the vault.

| Case | Result |
| --- | --- |
| A copy of the wrapped signing seed with its parameters | The holder can try app passwords offline, at the cost of one Argon2id run for each guess. |
| A copy of the full vault with the app password | It holds the device's signing seed and session secret, and can act as that device. |
| Two installations restored from one full vault | They can act as the same device and create branches in its history. |
| A waiting recovery code | A full vault copy can include its wrapping. Pairing a device does not carry it. |
| Losing the last copy of an unsaved recovery code | The kit is lost. |
| Importing items from an automatic backup | The items go into a destination account. The source device's identity is not restored. |
| A device paired as new | It gets a device identity of its own. |

[Recover from a lost device](/docs/peer-to-peer/recover-from-a-lost-device/) covers the steps after a loss.

## Vault fingerprint and pairing digits

The app shows two kinds of digits to compare. Each comes from its own inputs.

| | Vault fingerprint | Pairing digits |
| --- | --- | --- |
| Shown as | Six groups of five digits | Six digits |
| Input | The account ID and the owner's Ed25519 `signKey` | The pairing code's secret, the handshake hash, both handshake keys and both nonces |
| Changes | Never, for one account | With every pairing |
| Same on | Every device of every person in the account | The two devices of one pairing |
| Compared | Any time, from the account's settings | Once, before either device sends account data |
| Sent, signed or stored | No | No |
| What the comparison checks | The vault identity and the owner's signing key | The pairing secret and this handshake |

```text
hash    = H("display/vault-fingerprint", acct ‖ owner signKey)
group i = bytes [5i, 5i + 5) of hash as a big-endian integer, modulo 100,000,
          written with five digits, for i from 0 to 5
```

Matching fingerprints identify the same vault. Devices can still have different edits while sync is pending.

[Verify](/docs/peer-to-peer/vaults/#verify) shows where to find the fingerprint.
[Six-digit confirmation](/docs/protocol/pairing/#six-digit-confirmation)
describes how the two devices compute the pairing digits.
