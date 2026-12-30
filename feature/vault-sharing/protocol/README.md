# Keyguard sharing protocol

[Browser fill (B1)](../../../browserShared/src/sharing/fill.ts) and
[Send to another device (W1)](../web-item-transfer.md) use this session protocol. Each scan
fixes one profile. A phone never changes profiles, enrolls a device or grants access
because the peer advertised a capability. The [desktop browser protocol](../../../browserExtension/protocol/README.md)
uses separate connections, messages and identities.

## Invitation and transport

The canonical QR is `KGS1:<profile>:<expires>:<receiver>:<secret>` with an
optional suffix described below. The expiry is a 13-digit Unix timestamp in
milliseconds, at most 120 seconds ahead. The receiver's one-time X25519 public
key and the pre-shared secret are each 32 bytes in padded standard Base64.

The receiver (a browser or, for W1, the Keyguard app) joins an empty room on the [relay](../../../server/relay/README.md#protocol)
at `wss://relay.keyguard.dev/v1/ws` and accepts one peer. The room ID is the
lowercase hex encoding of HMAC-SHA256 over the profile's UTF-8 room label,
keyed by the secret. Each binary relay message carries a 49-byte header and
one record of at most 16,384 bytes including any Noise tag.

The phone sends the suite byte `04`, then initiates the handshake. It pins the
receiver key from the invitation before sending the third message. Over the
encrypted channel, the receiver sends its nonce commitment, the phone sends
its nonce and the receiver reveals its nonce. Each value is 32 bytes. See
[profile labels and prologues](../../../browserShared/src/sharing/protocol.ts)
and [commitment and code derivation](../../../browserShared/src/crypto/pairing.ts).

KGS1 accepts exactly suite 4, XXhfs+psk3. A replacement handshake needs a
separately reviewed invitation format and handshake context. No discovery
reconnect, retry with weaker parameters or fallback on a failed exchange.
The relay's version and features describe forwarding only.

A QR may end in one colon and the canonical padded standard Base64 of 1–256
bytes of extensions. Entries are u8 type, u16 big-endian length, then that
many bytes. Types are nonzero and strictly increasing. Skip unknown optional
entries and reject unknown entries with the high bit set, malformed lengths
and noncanonical encodings. Append the exact suffix including its colon to
the Noise prologue. No types are assigned yet. Send no suffix by default.

## Negotiation

After the encrypted nonce reveal, the receiver sends `hello`. The phone checks
the profile and version range and answers `hello_ack` before either device
shows a verification code. There is one negotiation per connection. All
commands below are UTF-8 JSON objects, one per encrypted record. The only
binary application records are the W1 manifest and file chunks.

```json
{"type":"hello","profile":"B1","min":1,"version":1,"capabilities":[]}
{"type":"hello_ack","profile":"B1","version":1,"capabilities":[]}
```

- The session version is independent of KGS1, profile, suite and relay versions.
  Both peers currently support 1 through 1. The phone chooses the lower
  maximum if it is at least the higher minimum. Otherwise send
  `unsupported_version` and stop. The receiver checks that the answer falls
  within its offer. Versions are positive 32-bit signed integers.
- A capability list contains up to 32 distinct strings matching
  `[a-z][a-z0-9_]{0,47}`. Return the intersection in offer order. Ignore
  unknown offers and reject duplicate or unsolicited selections. B1 and the
  W1 website offer no capabilities. Native W1 receivers offer `typed_fields`.
  An empty acknowledgement keeps the original format.
- W1 requires `limits` in both messages. The [W1 fixture](fixtures/W1.json)
  gives the four positive integer ceilings. Take each minimum independently.
  Enforce the negotiated values on both sides. Never raise a local limit,
  silently drop approved data or truncate a file. B1 omits `limits`.
- Agreement carries no vault information. The receiver still checks the typed
  digits before sending `{"type":"verified"}`. The phone still requires
  confirmation before replying `{"type":"ready"}`. Negotiation and heartbeats
  never reset the two-minute setup window.

## Active session

Send `ping` every 10 seconds from the receiver starting at the code step.
The phone answers `pong`, including during approval. End on 30 seconds of
peer inactivity, any unexpected message, a lost connection or vault lock.
The browser sends `end` on close when possible. A close is never a receipt.

- B1 allows a single outstanding `fill` with a positive sequential ID, the
  full top-level HTTPS `url` and a nonempty, duplicate-free subset of
  `username` and `password`. Use the browser's serialized address, including
  the path, query and fragment. The phone derives the origin from this URL.
  Reject user information, spaces, double quotes, backslashes and addresses
  over 8,192 printable ASCII characters. Never truncate a URL.
  A `fill_result` contains the same ID, remaining
  grant milliseconds and both nullable values. Never disclose an unrequested
  field or distinguish rejection from no match. See [B1 messages](fixtures/B1.json).
- W1 sends `preparing`, then `transfer_start` with `manifestBytes`, followed by
  the ordered binary parts. The receiver acknowledges cumulative bytes via
  `ack`. Only `finish` followed by `received` completes the transfer. Preserve
  the existing four-chunk window, empty-file handling, digest checks and
  one-use authorization. See [W1 messages](fixtures/W1.json) for the website
  exchange and the native app's optional field types under `native`.
- When both W1 peers select `typed_fields`, each approved manifest field may
  also carry a `kind` string matching `[a-z][A-Za-z0-9.]{0,63}`, for example
  `{"label":"Username","value":"alice","kind":"login.username"}`. Reject
  this key without agreement. The hint describes just that value. No item
  type, account, IDs or match rules are added to the manifest. If hints would
  exceed the manifest limit, omit them all. Unknown hints preserve the
  literal field. See [item selection and import](../web-item-transfer.md).
- A terminal `error` may carry one code from the [control fixture](fixtures/control.json).
  Send errors best effort without a reason string, vault details, request
  contents or automatic retries. Peer errors are terminal. Ordinary denial
  still uses the B1 unavailable response. Cancellation may simply close the
  connection, particularly after lock or process loss.

## Evolution and tests

Only a JSON object named `meta` on a command, manifest, field or file may
contain unrecognized optional display metadata. Discard it before delivery.
Never use it for permissions, secrets, required behavior or changing limits.
Reject other unknown properties, unknown fields requested for release,
out-of-order messages, mismatched profiles and malformed data. New optional
operations use capabilities. Incompatible application semantics require a new
session version. A different consent model needs a separate profile.

Update [current examples](fixtures) when changing the protocol. Keep
[compatibility snapshots](compatibility) frozen. Add a snapshot for every new
supported version. Run `pnpm --filter @keyguard/browser-shared test` and the
[website receiver tests](../web-item-transfer.md#local-tests).
Use synthetic examples only.

The [browser fill specification](../../../browserExtension/protocol/temporary-vault-access.md#browser-fill-v1-wire-format)
describes the phone's side of B1. Kotlin also reads the fixtures. Run
`./gradlew :feature:vault-sharing:desktopTest` and the
[relay interop tests](../web-item-transfer.md#native-interop-tests).
