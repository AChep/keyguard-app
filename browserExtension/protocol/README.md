# Keyguard browser protocol, version 2

How the Keyguard browser extension talks to the Keyguard desktop app. This file is
the specification; the Rust, Kotlin and TypeScript implementations follow it, and
their tests read [`vectors/`](vectors/). The Kotlin and TypeScript tests also
read the messages of [`fixtures/`](fixtures/).

```
extension ⇄ native messaging ⇄ keyguard-browser-host ⇄ CLI agent socket ⇄ agent ⇄ app
extension ⇄ WebSocket (127.0.0.1) ⇄ agent ⇄ app
    └──────────────── Noise XX or XXhfs, end to end ────────────────┘
```

On both paths, the host and the agent relay Noise frames without reading them.
Only the extension and the app see plaintext.

Conventions:

- "Base64" is RFC 4648 section 4: standard alphabet, with `=` padding. WebAuthn
  JSON is the exception and keeps its base64url.
- Byte strings in this file are UTF-8. `||` is concatenation.
- Lengths are in bytes unless they say characters.

[Temporary phone access](temporary-vault-access.md) has a separate invitation,
connection, confirmation and lifetime. It never sends these desktop messages.

## 1. Transports

The extension reaches the app by native messaging by default. WebSocket is off
until the user turns it on in both the app and the extension. On Safari the
extension uses WebSocket only, so only the app's switch matters. A session uses
one transport.

### 1.1 Native messaging

The browser frames each message as a 32-bit native-endian length, then UTF-8 JSON.
The host accepts messages of at most 128 KiB from the extension, and browsers
accept at most 1 MB from the host. Every message below fits: a 65,535-byte frame
is 87,380 base64 characters.

Both directions carry Noise frames:

```json
{ "type": "noise", "data": "<base64>" }
```

`data` decodes to 1 to 65,535 bytes. The host relays it unchanged and in order.

The host also reports its connection to the app:

```json
{ "type": "status", "status": "ready" }
```

To connect, the host opens the CLI agent's socket, found as the `keyguard` CLI
finds it (`KEYGUARD_CLI_SOCKET`, then the platform default). A copy of the host
in a Flatpak sandbox first opens `keyguard-browser-host.sock` next to itself,
or `keyguard-browser-host-dev.sock` for the copy `keyguard-browser-host-dev`.
It waits up to 3 seconds for that socket to accept a connection. If it never
does, the release copy uses the CLI's lookup, and the development copy reports
`app_unavailable`. Once the socket accepts, the host doesn't fall back, whatever
the agent answers. A host under `/app`, which Keyguard's own Flatpak bundles,
uses only the CLI's lookup. Frames on that socket are a 32-bit big-endian
length, then the bytes. The host sends one JSON frame:

```json
{ "type": "browser", "origin": "<origin>", "hostRevision": 1 }
```

`origin` is the extension origin of [section 2](#2-noise). The host then waits for
the agent's JSON answer and writes nothing until it arrives. After `{"ok": true}`,
each frame in either direction is one Noise frame of 1 to 65,535 bytes. The
agent's answer sets the status:

| `status`               | Agent answer                                                                                                                   | Meaning                                                                               |
| ---------------------- | ------------------------------------------------------------------------------------------------------------------------------ | ------------------------------------------------------------------------------------- |
| `ready`                | `{"ok": true}`                                                                                                                 | Connected to the app. A new session starts.                                           |
| `app_unavailable`      | No socket, no answer within 30 seconds, `unavailable`, or any error not listed here. Also sent when an open connection closes. | The app isn't running, or it closed the connection.                                   |
| `update_required`      | `unsupported_command` (the app predates browser connections), or `update_required` (the app doesn't accept `hostRevision`)     | The app and the host don't match. Update the app, or reinstall the connector from it. |
| `integration_disabled` | `integration_disabled`                                                                                                         | The browser integration is off in the app.                                            |
| `unverified_host`      | `unverified_host`                                                                                                              | The app refused the host: it isn't the binary bundled with the app.                   |
| `too_many_sessions`    | `too_many_sessions`                                                                                                            | The app already serves as many browser sessions as it allows.                         |

A refusal is `{"ok": false, "error": "<code>"}`.

Rules:

- A session lasts from `ready` until the next status message or until the port
  disconnects. Each `ready` needs a new handshake.
- While not connected, the host retries every 2 seconds, except after reporting
  `update_required` or `unverified_host`. It sends `ready` for every new
  connection, and any other status when it changes.
- The host drops `noise` messages that arrive while it isn't connected.
- The extension ends a session by disconnecting the port. The browser then stops
  the host, which closes the connection to the app.
- Each side ignores messages with an unknown `type`. The extension treats an
  unknown `status` as not connected.
- The host exits when the browser closes its input, after reporting
  `update_required` or `unverified_host` (so the extension's reconnect starts a
  fresh connector binary), or when it can't write to the app. It also exits on a
  message it can't read: one over 128 KiB, one that isn't a JSON object, or a
  `noise` message whose `data` isn't Base64 of 1 to 65,535 bytes.
- The host refuses to start without the arguments a browser passes: a Chromium
  origin, optionally followed by flags such as Windows' `--parent-window=<handle>`,
  or the absolute path of a Firefox manifest followed by the add-on ID.

### 1.2 WebSocket

The extension connects to the CLI agent at `ws://127.0.0.1:<port>/v1`, with no
subprotocol. It never dials `localhost`.

| Channel     | Port  | Allowed `Origin`                                                                                                                               |
| ----------- | ----- | ---------------------------------------------------------------------------------------------------------------------------------------------- |
| Production  | 27584 | `chrome-extension://pbgoonibllaljhcpadklliddccmhdehh` (Chrome Web Store), `chrome-extension://jmiinenokkmkljkgaahelgacgkjemebb` (Edge Add-ons) |
| Development | 27585 | `chrome-extension://ngjnjkolmoemeghbpilkeiimhacfmkdp`                                                                                          |
| Both        |       | `moz-extension://<host>`, where `<host>` is 1 to 64 characters of `0`–`9`, `a`–`z` and `-`                                                     |
| Both        |       | `safari-web-extension://<host>`, where `<host>` is 1 to 64 characters of `0`–`9`, `a`–`f`, `A`–`F` and `-`                                     |

Firefox picks the `moz-extension` host at random per profile. Safari picks a
new `safari-web-extension` host on every launch. Neither names an extension:
the agent checks only their form.

The agent:

- Listens only while WebSocket is on in the app, and frees the port once it
  turns off.
- Binds `127.0.0.1` only: no `::1`, no wildcard address. On Windows it binds
  with `SO_EXCLUSIVEADDRUSE`; on Unix it sets no `SO_REUSEPORT`. It tries no
  other port. If the bind fails, the app shows it in its settings, and the agent
  retries while WebSocket is on.
- Reads a request head of at most 8 KiB, and gives an upgrade 5 seconds to
  finish. It holds at most 16 WebSocket connections, from the start of the
  upgrade to the end of the session, in slots apart from the CLI's and the
  connectors'. It closes connections beyond these limits.
- Checks each upgrade in this order:
  1. `Origin` is allowed for the channel, compared as written; otherwise
     HTTP 403.
  2. The request target is `/v` followed by digits, with no query; otherwise
     HTTP 404. A fragment is dropped before this check. For `/v1` the session
     goes on. For any other version, the agent
     completes the upgrade, sends `update_required` and closes.

  A request with no `Origin`, or with more than one, gets 403. The agent
  doesn't check `Host`: the `Origin` allowlist already refuses DNS-rebound
  pages, and a local program can send any `Host`.

- Answers 403 and 404 with plain HTTP: no body, no CORS headers.
- Tells the app that the session came over WebSocket, with its origin, and
  waits up to 30 seconds for it to open the session. For a
  `safari-web-extension` origin, it passes `safari-web-extension://`, with no
  host, see [Noise](#2-noise). With no answer, it sends
  `app_unavailable`.
- Relays the app's refusals as over native messaging. The app serves at most 4
  WebSocket sessions, counted apart from native messaging, and refuses another
  with `too_many_sessions`. It refuses an origin whose form doesn't match the
  transport with `invalid_request`, which the agent sends as `app_unavailable`.

Messages:

- A binary message is one Noise frame of 1 to 65,535 bytes, in either
  direction. The suite selection frame comes first, as over native messaging.
- A text message is a JSON control message. The agent ignores every text
  message from the extension.
- No message is over 65,535 bytes.
- The agent's first message is always a status:

  ```json
  { "type": "status", "status": "ready" }
  ```

  `status` is one of the [native messaging](#11-native-messaging) statuses
  except `unverified_host`. After any status but `ready`, the agent closes with 1000.

- While the connection is open, the extension sends `{"type": "ping"}` every 20
  seconds. The agent ignores it.
- The extension ignores a text message with an unknown `type`.

Close codes:

| Code | Sent by   | When                                                                                 |
| ---- | --------- | ------------------------------------------------------------------------------------ |
| 1000 | extension | It ends the session.                                                                 |
| 1000 | agent     | After a status other than `ready`.                                                   |
| 1001 | agent     | The app closes the stream, or the user turns WebSocket off in the app.               |
| 1002 | agent     | An empty binary message, a binary message before `ready`, or another protocol error. |
| 1009 | agent     | A message over 65,535 bytes.                                                         |

The extension reads the connection as follows:

| Connection                                         | The extension                                           |
| -------------------------------------------------- | ------------------------------------------------------- |
| Refused, failed upgrade, or closed before a status | Not connected.                                          |
| Not open within 5 seconds                          | Not connected.                                          |
| No status within 35 seconds of opening             | Not connected.                                          |
| A status                                           | As over native messaging. `ready` starts a new session. |
| Closed after `ready`                               | The session ended.                                      |

An `error` event ends the connection as a close does: a browser may fire it
without `close`, as Chromium does when its content security policy blocks the
socket. The extension ignores a text message that isn't JSON, and closes the
connection on a binary message outside 1 to 65,535 bytes.

While not connected, the extension retries no sooner than 2 seconds later,
backing off to 30 seconds. It also reconnects at once when it starts, when a
browser window gains focus, and when the user selects Retry. Each `ready` needs a new handshake. Turning
WebSocket off in the app ends the WebSocket sessions only.

## 2. Noise

The frames of a session, in order:

1. Extension → app: the [suite selection frame](#selection).
2. The three handshake messages.
3. Noise transport messages, in both directions.

### Suite ID

| ID     | Noise protocol                                  | Prologue prefix           |
| ------ | ----------------------------------------------- | ------------------------- |
| `0x03` | `Noise_XX_25519_ChaChaPoly_SHA256`              | `"keyguard-browser/v1\n"` |
| `0x06` | `Noise_XXhfs_25519+Kyber1024_ChaChaPoly_SHA256` | `"keyguard-browser/v3\n"` |

The app closes on an unknown selection without a reply. Suite `0x06`
adds ephemeral ML-KEM-1024 to X25519. The Noise library calls the KEM
`Kyber1024` in the protocol name. This hybrid exchange protects recorded
sessions against future quantum decryption. All suites authenticate
static X25519 keys. Suite `0x06` also requires mutual ML-DSA-87 proofs
and a verified signing-key pin before run authorization.

#### Selection

The `suites` list in the [registry](vectors/suites.json) defines the browser
suites in preference order. The `replacements` cases use a test-only suite
to check offer ordering and upgrade frames. IDs are opaque. Generation 1
is classical. Generation 3 combines hybrid key exchange with signed
identities. Only enabled suites may be offered or used. Browser ID `0x05`
is reserved for the retired generation 2 prototype. Native Noise pattern 5
(`XX_HFS`) remains the key exchange for browser suite `0x06`.

Each suite names an identity profile. All suites at one generation must
use the same profile. A replacement can reuse an enrolled identity only
when the profile and pinned keys match. Both peers still verify fresh
proofs. A new profile requires explicit enrollment before access.

1. Start on the last successful suite if enabled and at or above the
   pairing's minimum. Otherwise use an enabled suite at the minimum, or a
   stronger one if necessary. New pairings start discovery on generation 1
   and select the strongest mutually supported suite before pairing.
2. Exchange `supported_suites` in the encrypted [hello](#hello) on **every**
   connection. Each list contains 1 to 16 distinct integer IDs in 1..255,
   including the current suite. Ignore unknown IDs for selection. Choose the
   highest common generation at least as strong as the current suite. Break
   ties in the order of the extension's offer, even if the app lists them
   differently. The extension independently checks the
   app's `selected_suite`. A disagreement or incomplete reply ends the session.
3. If the choice differs, this connection is discovery-only. The app skips
   pairing lookup, reports `paired: false` and `vault: "locked"`, and refuses
   all further operations. The extension ignores these placeholders and
   reconnects on the same transport and origin, checking the same app key.
   No token, pairing request or vault operation goes over discovery.
4. A direct connection sends one suite byte. An upgrade reconnect sends
   `00 || selected || N || extension IDs || M || app IDs`, one byte per
   field or ID, where N and M count the IDs. Preserve both offers exactly.
   For example, upgrading from XX with both lists [6, 3] sends
   `00 06 02 06 03 02 06 03`. Both peers bind that entire frame between
   the suite prefix and origin in the new Noise prologue. The frame is
   visible to relays. The app checks its own list and recomputes the choice.
   The final encrypted hello must repeat both lists and the choice. There is
   at most one upgrade reconnect per discovery.
5. A peer predating lists omits both response fields. Only suite `0x03`
   permits this, subject to the pairing's stored minimum. A client without
   a list gets no list or selection in the reply.

A failed handshake, changed key, timeout or invalid negotiation never lowers
the minimum. For a pinned app, persist the higher minimum before reconnecting.
If storage fails, the running worker retains the agreement and retries the
write before opening another session for that pin. An unpaired key remains
provisional until the user confirms the final code. The offer binding ends
after the agreed hello. Retry after a negotiation failure can refresh stale
offers at the same minimum with the same key. After a provisional key
mismatch, explicit Retry restarts discovery only on that transport.

### Parameters

|                       |                                                    |
| --------------------- | -------------------------------------------------- |
| Protocol name         | See [Suite ID](#suite-id).                         |
| Initiator             | the extension                                      |
| Responder             | the app                                            |
| Prologue              | Suite prefix, optional upgrade frame, then origin. |
| Handshake payloads    | empty                                              |
| Largest Noise message | 65,535 bytes                                       |

The 20-byte prefix ends in `0x0a`. After any upgrade frame comes the extension
origin, with no terminator. Over native messaging:

- **Chromium browsers:** `chrome-extension://<id>/`, where `<id>` is 32 letters
  `a` to `p`. The browser passes it to the host as its first argument. The
  extension gets it from `chrome.runtime.getURL("")`.
- **Firefox:** the add-on ID, 1 to 255 printable ASCII characters without spaces
  or `/`. Firefox passes it to the host as its second argument. The extension
  gets it from `browser.runtime.id`.

Over WebSocket, the origin is the upgrade's `Origin` header as written, with no
trailing slash: `chrome-extension://<id>` or `moz-extension://<host>`. Firefox's
host is random per profile and names no extension. The extension gets the
origin from `self.location.origin`.

On Safari, the origin is the constant `safari-web-extension://`, with no host.
Safari changes the host on every launch, and a pairing belongs to its origin;
without the host, the pairing outlives the launch. The agent passes this
constant for any `safari-web-extension` header.

The app takes the origin from the host or the agent, which take it from the
browser. If the two sides disagree, the initiator fails to decrypt message 2.

### Signed identities (suite `0x06`)

Both sides complete XXhfs with empty payloads. Before any JSON messages,
exchange three encrypted Noise transport records. Each occupies exactly
one frame without a fragmentation byte. Preserve X25519 pin checks before
message 3. The extension keeps its handshake timer running through the
app proof. The app allows at most 20 seconds for this exchange.

1. Extension → app sends `E = mode || extension_signing_key || extension_ids`.
   The mode byte is 0 for new, 1 for migrating and 2 for an enrolled pin.
2. App → extension sends `A || app_signature`, where
   `A = app_signing_key || app_ids`.
3. Extension → app sends `extension_signature` after checking the app's
   proof and any existing pin. The app verifies it before reading JSON.

Keys are 2,592 bytes and signatures are 4,627 bytes
([FIPS 204, Table 2](https://nvlpubs.nist.gov/nistpubs/fips/nist.fips.204.pdf#page=26)).
Each list takes the remaining 1–16 bytes of its identity hello. Check
the same offer rules as discovery. The JSON `hello` must repeat both
lists, and the extension checks the selection before any further request.
Missing, invalid or out-of-order proof records end the session.

Let `h` be the completed [Noise handshake hash](https://noiseprotocol.org/noise.html#channel-binding).
Use the exact origin bytes of the prologue. The transport byte is 0 for
native messaging and 1 for WebSocket. All numbers occupy one byte except
the unsigned big-endian origin length. N and M count the IDs in E and A.

```
T   = SHA-256("keyguard-browser-identity/v1\n" || 06 || 02 || transport ||
              uint16be(origin_length) || origin || h ||
              extension_static || app_static || N || E || M || A)
msg = "keyguard-browser-proof/v1\n" || role || T
pin = SHA-256("keyguard-browser-keys/v1\n" || extension_signing_key || app_signing_key)
```

Use pure ML-DSA-87 with empty context and hedged signing. Sign `msg` with
role 0 for the app and 1 for the extension. The [shared vector](vectors/identity.json)
uses mode 1, native messaging and lists [6, 3]. Its example app signature
is for verification. Fresh signatures vary.

In modes 0 and 1, or without a confirmed record, answer `hello` with
`paired: false` and `vault: "locked"`. Allow only pairing and cancellation.
Mode 2 can resume only with matching keys. Changed pins block access.
Each reconnect requires fresh proofs even with a live run token.

### Keys

- The extension creates one X25519 static key pair on install. It keeps the key
  pair and the pinned app key in the IndexedDB of its extension origin. Content
  scripts run in the page's origin and can't open it; browsers expose
  `storage.local` to them. Safari keeps the extension origin's IndexedDB across
  launches, though it changes the origin on every launch.
- An extension keeps a stored record of a later format as it is: it neither
  uses nor replaces it, and starts no session.
- The app has one static key pair, shared by all extensions.
- Each installation creates an independent random 32-byte browser signing
  seed when first using suite `0x06`. The extension stores it in its
  IndexedDB. The desktop app stores it alongside the local X25519 private
  key so it can authenticate while locked. Both are readable to a process
  with access to the corresponding files. These keys never sync.
- The extension keeps the [run token](#run-tokens) of each transport in
  `storage.session`, restricted to its own pages, never in the profile. The
  app keeps only a digest, in memory.

### Security scope

- A read-only copy of the browser profile contains the pairing key but no run
  token. It cannot resume an authorized run. Code controlling the running
  browser or desktop app is outside this protection. Same-user code may change the
  browser's environment and native messaging manifest, the extension's
  IndexedDB and the app's files. The app's files hold its static private key
  unencrypted.
- The vault's record of a pairing guards vault data: while the vault is
  unlocked, every request of a paired session but `cancel` checks it, see
  [Storage](#storage).
- The static key of a pairing alone reaches nothing of the vault. Every
  request but `hello`, `cancel` and those of pairing and
  [run tokens](#run-tokens) needs the run token of the browser's current run.
- While the vault is locked, the outside record alone pairs a session. With a
  run token, the session can send only `hello`, `cancel`, `unlock`, `generate`
  and the passkey requests. A passkey request shows the unlock prompt, then
  checks the vault's record.
- An outside store that fails to parse reads as empty. The app makes a new
  static key, and paired extensions report a changed key.
- Over WebSocket, the agent can't tell who connects. Any local program, of any
  user or sandbox with loopback access, can open a session and send any
  `Origin`. The header check stops web pages only.
- Any Firefox or Safari extension passes the WebSocket `Origin` check. Vault
  requests require a pairing and the [run token](#run-tokens) for the current
  browser run. Safari extensions share one origin. Keyguard distinguishes
  their pairings by the extension's static key.
- A program can listen on the port while Keyguard doesn't. The pinned key
  protects a paired extension. An unpaired one relies on the browser-side
  confirmation of [Pairing](#8-pairing).

Threats to the WebSocket transport:

| Threat                                 | Mitigation                                                                                           | Residual risk                                                                            |
| -------------------------------------- | ---------------------------------------------------------------------------------------------------- | ---------------------------------------------------------------------------------------- |
| Web page                               | The `Origin` allowlist. Browsers set a page's `Origin`.                                              | None known.                                                                              |
| DNS rebinding                          | The `Origin` allowlist. A rebound page keeps its own `Origin`.                                       | None known.                                                                              |
| Port probing                           | 403 and 404 have no body and no CORS headers.                                                        | A page may learn that something listens, so Keyguard runs.                               |
| Another Chromium extension             | Only Keyguard's IDs pass the origin check.                                                           | Vault access still requires pairing and a current run token if this check is bypassed.   |
| Another Firefox extension              | An open pairing window and confirmation on both sides. Vault access also requires a run token.       | During the window, it can ask to pair and show its own copy of the code.                 |
| Another Safari extension               | As for a Firefox extension.                                                                          | As above. It shares the origin of Keyguard's pairing, but not its static key.            |
| Program of the same user, or sandboxed | As for a Firefox extension, and the pinned key.                                                      | It can open sessions with any `Origin` and ask to pair during the window.                |
| Program of another OS user             | As above. The agent doesn't look up the peer process.                                                | As above: loopback has no per-user access control.                                       |
| Pairing prompt spam                    | The pairing window, one prompt per session, and a count of 3 unseen attempts.                        | During the window, a program can show a prompt from each of its sessions.                |
| Session slot exhaustion                | 4 WebSocket sessions and 16 WebSocket connections, counted apart from native messaging.              | A local program can block WebSocket sessions. Native messaging still works.              |
| Port squatting                         | Exclusive bind. The app shows a port in use. The pinned key, and the browser-side code confirmation. | A program on the port blocks WebSocket and can pose as the app to an unpaired extension. |
| No bundled-connector check             | The prompts say Keyguard can't verify the browser.                                                   | The app can't check the browser or its connector. One app switch covers all browsers.    |
| Loopback sniffing                      | Noise, end to end.                                                                                   | A program that can capture loopback sees frame sizes and timing.                         |

### Handshake

| Message            | XX tokens      | Bytes | XXhfs tokens          | Bytes |
| ------------------ | -------------- | ----- | --------------------- | ----- |
| 1, extension → app | `e`            | 32    | `e, e1`               | 1600  |
| 2, app → extension | `e, ee, s, es` | 96    | `e, ee, ekem1, s, es` | 1680  |
| 3, extension → app | `s, se`        | 64    | `s, se`               | 64    |

- A handshake message with a payload ends the session.
- **Pinned app key.** A paired extension compares the app's static key with the
  key it pinned. It does this after reading message 2 and before writing
  message 3. On a mismatch, it doesn't send message 3, ends the session and tells
  the user. It pairs again only when the user asks.
- An unpaired extension checks the provisional key from [discovery](#selection)
  before message 3 on the upgraded connection. Pairing confirms the key.
- A pairing belongs to its origin, so to its transport.
- On suite `0x03`, if [`hello`](#hello) reports a paired session but the extension pinned no app
  key over its transport, the extension replaces its static key once and starts
  over unpaired only if neither transport has a saved pin. If the other
  transport has a pin, even an unreadable one, the extension keeps the shared
  key and asks the user to remove the stale desktop pairing before retrying.
- At the final `hello`, the app looks up the extension's authenticated static key in its pairings.
  A known key makes a paired session. An unknown key makes an unpaired session,
  which allows only `hello`, `pair_commit`, `pair_reveal` and the signed suite’s `pair_confirm`.
- While the vault is unlocked, a session is paired only if the vault confirms
  its pairing, see [Storage](#storage). Otherwise it is unpaired, and the
  extension pairs again.
- The app ends a session whose handshake doesn't finish within 20 seconds.
- The handshake hash `h` is 32 bytes. Pairing uses it.

### Transport

- Each frame after the handshake is one transport message of at most 65,535
  bytes. Its plaintext is at most 65,519 bytes.
- Each direction counts nonces from 0. There's no rekey. A new session starts a
  new handshake.
- A message that fails to decrypt ends the session.

## 3. Plaintext framing

The plaintext of each transport message is a flags byte followed by data.

| Flags bit  | Meaning                                |
| ---------- | -------------------------------------- |
| 0 (`0x01`) | More fragments of this message follow. |
| 1 to 7     | Reserved, must be 0.                   |

- A message is the data of consecutive fragments, up to and including the first
  fragment with bit 0 clear. The fragments of one message are never interleaved
  with another message in the same direction.
- A fragment carries 1 to 65,518 bytes of data.
- A message is a UTF-8 JSON object of at most 1,048,576 bytes (1 MiB), in at most
  32 fragments. A sender may split it at any byte, even inside a UTF-8 sequence.
  Its arrays and objects nest at most 64 deep.
- The receiver ends the session on a reserved bit, an empty fragment, an
  oversized message, a 33rd fragment, or a message that isn't a UTF-8 JSON object.
  The app also ends it on a message that nests deeper than 64.

## 4. Messages

| Kind           | Direction       | Shape                                          |
| -------------- | --------------- | ---------------------------------------------- |
| Request        | extension → app | `{"id": <id>, "type": "<request>", ...fields}` |
| Response       | app → extension | `{"id": <id>, "ok": true, ...fields}`          |
| Error response | app → extension | `{"id": <id>, "ok": false, "error": "<code>"}` |
| Event          | app → extension | `{"event": "<event>", ...fields}`              |

- `id` is an integer from 1 to 2^53 − 1, unique among the session's requests in
  flight. The extension counts up from 1. A request or response without a valid
  `id`, or a request with the `id` of one in flight, ends the session.
- Each request gets one response, unless the session ends first. Responses may
  come in any order, since a request can wait for a prompt.
- At most 8 requests per session are in flight. The app answers more with `busy`.
  A request stops counting before its response is sent. `hello` and `cancel`
  don't count: the app answers them before it reads the next message.
- The extension sends `hello` first and waits for its response.
- After the checks that end the session, `hello` and `cancel` are answered as
  their sections say. Any other request gets the first of these that applies:
  1. No successful `hello` yet: `invalid_request`.
  2. 8 requests in flight: `busy`.
  3. No `type`, or one that isn't a string: `invalid_request`.
  4. An unknown `type`: `not_supported`.
  5. A capability the session didn't agree on: `not_supported`.
  6. An `authorize`, `authorize_commit`, or `authorize_reveal` request while
     any of those three or `pair_reveal` is in flight on this session: `busy`.
  7. The [gate](#gates).
  8. The request's fields: `invalid_request`. Then the request's own checks.
- Both sides ignore unknown fields and unknown events.
- The extension treats an unknown vault state, in a response or a `vault` event,
  as `"locked"`.
- Optional fields (marked `?`) are omitted when absent.
- [`cancel`](#cancel) stops one request in flight. Ending the session stops all
  of them, without answers.

### Gates

| Gate       | Requirement                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                             |
| ---------- | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| none       | Any session.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                            |
| unpaired   | An unpaired session; a paired one gets `invalid_request`.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                               |
| paired     | A paired session; an unpaired one gets `unpaired`.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                      |
| authorized | Paired, and the session holds the current [run token](#run-tokens) of its pairing; otherwise `unauthorized`.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                            |
| unlocked   | Authorized, and the vault is unlocked; otherwise `vault_locked`.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                        |
| approval   | Unlocked, and the user approves the release. An approval window may cover later releases of the same item on the same site to the same run token; locking the vault or a new run token ends it. Items with master-password re-prompt always ask, and the user confirms their identity. A `totp_step` never asks and returns `not_allowed` if approval is needed. Both `fill_card` and `fill_identity` always ask. A `fill` or `totp` of a handle that isn't matched, or in a frame of another site, always asks, see [`fill`, `totp`](#fill-totp). A `fill_key` in a frame of another site always asks. |

Before the app starts writing a successful listing, save preview, fill, TOTP
or passkey assertion, it checks that the vault session that supplied the
data is still current. Otherwise it answers `vault_locked`. This includes
`list_email_alias_providers`. A later lock preserves errors and the results
of completed changes such as creating an alias or saving a login.

### Pages and sites

A request names a page by its `url`: an absolute `http` or `https` URL with a
host. Any other `url` gets `invalid_request`. The site of a page is its scheme
and registrable domain, such as `https://example.com` for
`https://login.example.com/`. An IP address, or a host without a registrable
domain, is a site of its own. The port doesn't count.

### Private windows

A request that names a page carries `private_window: true` when the page is in
a private window, such as an incognito one. The extension omits the field
otherwise. An app that doesn't know the field ignores it. The app stores no
browsing data of such a request:

- The app's request log keeps nothing of it.
- A release by `fill`, `totp`, `totp_step` or `passkey_get` isn't a use, see
  [`suggest`](#suggest).

What the user saves is stored as usual: the login of `save`, the rule of
`never_save`, the passkey of `passkey_create`, and the URI that the prompt of
`fill` or `totp` adds.

Requests that carry it: `suggest_cards`, `fill_card`, `suggest_identities`, `fill_identity`, `suggest_keys`, `fill_key`, `suggest`, `search`, `fill`, `totp`, `totp_step`, `generate`,
`list_email_alias_providers`, `create_email_alias`, `save_preview`, `save`, `never_save`, `passkey_get`
and `passkey_create`.

### Blocked URIs

Blocked URIs are the user's rules in the app that keep Keyguard away from
some pages. A rule blocks autofill and saving, or saving only. A page is
_blocked_ when an enabled rule of autofill and saving matches it. _Saving is
blocked_ on a page when any enabled rule matches it, so on every blocked page
too. A rule of saving only never applies to passkeys. Check the scheme and
host, the origin including any nondefault port, and the page URL. This
preserves host-wide rules and also allows page-specific rules.

## 5. Requests

### `hello`

Gate: none.

| Request field      | Type      |                                                                      |
| ------------------ | --------- | -------------------------------------------------------------------- |
| `protocol`         | integer   | Highest protocol version the extension speaks. This document is `2`. |
| `capabilities`     | string[]  | Optional features the extension uses.                                |
| `supported_suites` | integer[] | Optional enabled IDs for [suite selection](#selection).              |

| Response field     | Type                       |                                                             |
| ------------------ | -------------------------- | ----------------------------------------------------------- |
| `protocol`         | integer                    | The version of this session.                                |
| `capabilities`     | string[]                   | The requested capabilities that the app supports.           |
| `supported_suites` | integer[]                  | Enabled IDs when the request offered suites.                |
| `selected_suite`   | integer                    | Agreed ID when the request offered suites.                  |
| `paired`           | boolean                    | Whether the session is paired, see [Handshake](#handshake). |
| `vault`            | `"locked"` \| `"unlocked"` |                                                             |

Each side speaks a range of versions, from its lowest to its highest. The app
answers the lower of the two highest versions, or `not_supported` when that is
below its lowest. The session uses the answered version until it ends.

| Answer            | The extension                                   |
| ----------------- | ----------------------------------------------- |
| Within its range  | Uses it.                                        |
| Below its lowest  | Asks the user to update the app.                |
| Above its highest | Ends the session: the app broke this rule.      |
| `not_supported`   | Asks the user to update the extension.          |
| `security`        | Reports a pairing conflict and waits for Retry. |

A new version is only for a change that an older side would misread. New
requests, fields and events go behind a capability or as optional fields.
Desktop apps update later than extensions, so the extension keeps old versions
longer than the app does.

The app answers a `hello` after a successful one with `invalid_request` and
changes nothing; a failed `hello` may be retried.

Version 2 added [run tokens](#run-tokens). The app speaks only version 2: a
version 1 extension, which a pairing alone serves, gets `not_supported` and
asks the user to update it. An extension may still speak version 1 with an
older app; such a session needs no run token.

Capabilities:

| Capability      | Requests                                           |
| --------------- | -------------------------------------------------- |
| `passkeys`      | `passkey_get`, `passkey_create`                    |
| `save`          | `save`, `never_save`                               |
| `save_preview`  | `save_preview`                                     |
| `email_aliases` | `list_email_alias_providers`, `create_email_alias` |
| `cards`         | `suggest_cards`, `fill_card`                       |
| `identities`    | `suggest_identities`, `fill_identity`              |
| `totp_step`     | `totp_step`                                        |
| `keys`          | `suggest_keys`, `fill_key`                         |
| `links`         | `list_links`                                       |

A request of a capability missing from the response gets `not_supported`.

After [suite selection](#selection), `paired: false` on generation 1
makes the extension forget the pairing and run token. On generation 3 it
can also mean enrollment is incomplete or the unlocked vault no longer
confirms the pairing. Forget the run token, retain the pin and minimum,
and offer a new comparison. An `unpaired` response mid-session requires a
new signed handshake so both sides agree on the comparison purpose.
An explicit `revoked` event also removes the local pairing.

If `paired` is `true`, the extension sends [`authorize`](#authorize) with the
run token it kept in this run of the browser. Without one, or after
`unauthorized`, it waits for the user to confirm the run, and sends nothing
that prompts until they do.

If the app cannot read the format of its pairing records, it answers `hello`
with `update_required`. The extension keeps its key and its pinned app key and
asks the user to update the desktop app. The same error applies if a session
first encounters the format when the vault unlocks.

### `pair_commit`, `pair_reveal`, `pair_confirm`

Gate: unpaired. The app always prompts, see [Pairing](#8-pairing).

For suite `0x06`, while `pair_reveal` is outstanding, the extension sends
`pair_confirm {nonce: app_nonce}` once the user confirms the matching
code in the browser. The app accepts the exact pending app nonce once,
responding without fields. It commits only after both confirmations,
waiting up to one minute after desktop approval for the browser. Other
suites reject this request.

| `pair_commit` field | Type                       |                                             |
| ------------------- | -------------------------- | ------------------------------------------- |
| `commit`            | base64, 32 bytes           | The commitment to the extension's nonce.    |
| `name`              | string, 1 to 64 characters | The name the extension suggests for itself. |

Response: `nonce`, base64, 32 bytes: the app's nonce.

| `pair_reveal` field | Type             |                        |
| ------------------- | ---------------- | ---------------------- |
| `nonce`             | base64, 32 bytes | The extension's nonce. |

Response: `vault`, `"locked"` or `"unlocked"`, and `token`, base64 of the
32-byte [run token](#run-tokens) of the browser's run. The session is paired
and authorized from then on: the user approved both with one prompt.

### `authorize_commit`, `authorize_reveal`

Gate: paired. A session that holds the current run token gets
`invalid_request`. The app always prompts, see [Run tokens](#run-tokens).

| `authorize_commit` field | Type             |                                          |
| ------------------------ | ---------------- | ---------------------------------------- |
| `commit`                 | base64, 32 bytes | The commitment to the extension's nonce. |

Response: `nonce`, base64, 32 bytes: the app's nonce.

| `authorize_reveal` field | Type             |                        |
| ------------------------ | ---------------- | ---------------------- |
| `nonce`                  | base64, 32 bytes | The extension's nonce. |

Response: `vault` and `token`, as for `pair_reveal`. The token replaces the
pairing's earlier one.

### `authorize`

Gate: paired. A session that holds the current run token gets
`invalid_request`. Never prompts.

| Request field | Type             |                                               |
| ------------- | ---------------- | --------------------------------------------- |
| `token`       | base64, 32 bytes | The run token the extension kept in this run. |

Response: `vault`. A token that isn't the current one of the session's
pairing, key and origin gets `unauthorized`; one that isn't base64,
`invalid_request`.

### `cancel`

Gate: none.

| Request field | Type    |                                  |
| ------------- | ------- | -------------------------------- |
| `target`      | integer | The `id` of the request to stop. |

Response: no fields. The app answers at once, whatever `target` names.

- If `target` is in flight, the app stops serving it: it takes its prompt or
  window off the screen and answers it with `cancelled`. A `passkey_create`
  stopped before the app starts to store the passkey stores nothing, and a
  stopped `save` closes its window before it shows.
- Once the app commits an approved pairing or run confirmation, `pair_reveal`
  or `authorize_reveal` answers `{vault, token}` even if a `cancel` arrives.
  If another confirmation replaces that token before the app writes the reply,
  the app answers `unauthorized`.
- If `target` names no request in flight, unknown or already answered, nothing
  happens.
- A `cancel` sent before `hello`, or without an integer `target`, gets
  `invalid_request`.

The extension sends `cancel` when it stops waiting for an answer: the page
aborts a passkey call, its frame navigates or closes, the inline menu or the
save bar that asked closes, or the tab of a fill without either closes or
leaves the page's origin. It fails the request at once and ignores the late
answer.

### `unlock`

Gate: authorized. No fields.

Response: `vault`, `"locked"` or `"unlocked"`.

`unlock` shows the app's unlock prompt and answers once the vault is unlocked. It
answers at once if the vault is already unlocked. If the user closes the prompt,
it answers `user_denied`; if the prompt times out, `approval_timeout`. If the
user approves but the vault is still locked, it answers `{vault: "locked"}`. If
the unlocked vault doesn't confirm the session's pairing, `unpaired`. A second
`unlock` while the prompt is open gets `busy`. The session's passkey requests
that wait for the vault share this prompt.

### Item icons

`suggest`, `search`, `list_links`, `suggest_cards` and `suggest_keys` accept
`include_icons` (optional boolean, default false). When true, each item may
carry an `icon` object with either or both of these fields.

- `predefined` is the case-sensitive KeePass icon name, such as `World`.
  The automatic choice (`Key`) is omitted.
- `png` is a static PNG, at most 64 × 64 pixels and 2,048 bytes, in standard
  padded Base64. Only the portable preview travels, never a database UUID.

Use the image first, then the predefined icon, then the usual site or type
fallback. Ignore invalid images and unknown names. Older apps may ignore
the request flag. If a response exceeds the message limit, the app retries
encoding without icons. Icons stay in extension UI and need no remote lookup.

### `suggest`

Gate: unlocked. No prompt.

| Request field    | Type      |                                                                                                                                                                  |
| ---------------- | --------- | ---------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| `url`            | string    | Absolute URL of the frame that holds the field. The background takes it from the sender, not from page content.                                                  |
| `kinds`          | string[]? | `"login"`, `"passkey"`. Default: `["login"]`. Unknown kinds are ignored.                                                                                         |
| `rp_id`          | string?   | The relying party ID. Required with `"passkey"`. It must be valid for the origin of `url`, as for [passkeys](#passkey_get-passkey_create); otherwise `security`. |
| `private_window` | boolean?  | `true` for a page of a [private window](#private-windows).                                                                                                       |

| Response field | Type    |                                                                               |
| -------------- | ------- | ----------------------------------------------------------------------------- |
| `blocked`      | boolean | The page is [blocked](#blocked-uris); `items` is empty.                       |
| `save_blocked` | boolean | Saving is [blocked](#blocked-uris) on the page. `true` whenever `blocked` is. |
| `truncated`    | boolean | More than 50 items matched.                                                   |
| `items`        | item[]  | At most 50, in the order below.                                               |

The items are the logins that match the page by a URI, or whose name or
username looks like the page's site; `matched` tells which. The app ranks
them as its autofill does: next to a login that matches by a URI, a login
alike by name alone may score too low to be listed. They are of the
accounts the user didn't hide, and not in the trash or the archive. With
`"passkey"`, the logins with a passkey for `rp_id` follow, whether they match
the page or not. With only `"passkey"`, the items are those logins alone. With
empty `kinds`, `items` is empty: the response tells only `blocked` and
`save_blocked`.

Items used on this device come first, most recent use first. A use is a
release by `fill`, `totp` or `totp_step`, another autofill by the app, or a passkey
sign-in. A request of a [private window](#private-windows) makes no use. The
other items follow: the best match first, then the logins of `"passkey"`. The
50 are taken after this order.

| Item field        | Type       |                                                                                                                                            |
| ----------------- | ---------- | ------------------------------------------------------------------------------------------------------------------------------------------ |
| `handle`          | string     | See [Handles](#7-handles).                                                                                                                 |
| `name`            | string     |                                                                                                                                            |
| `username`        | string?    | Absent when empty.                                                                                                                         |
| `account`         | string     | The account the item belongs to, for display.                                                                                              |
| `has_password`    | boolean    |                                                                                                                                            |
| `has_totp`        | boolean    | The item has a time-based one-time password.                                                                                               |
| `reprompt`        | boolean    | Releasing it always prompts.                                                                                                               |
| `passkeys`        | passkey[]? | With `"passkey"`: the item's discoverable passkeys for `rp_id`, which answer a request without `allowCredentials`. May be empty.           |
| `last_used`       | boolean?   | `true` on the first item when it has a use on this device. Absent otherwise.                                                               |
| `password_hidden` | boolean?   | `true` when the item's collections hide its password. Absent otherwise. The extension doesn't copy the password; `fill` still releases it. |
| `favorite`        | boolean?   | `true` when the item is a favorite. Absent otherwise.                                                                                      |
| `matched`         | boolean?   | A URI of the item matches the page, as for [`search`](#search). Absent from older apps: the extension treats it as `true`.                 |
| `uris`            | string[]?  | The item's URIs, in order, at most 5. The app leaves out URIs over 1024 characters. Absent when it lists none.                             |
| `uri_count`       | integer?   | How many URIs the item has, when more than `uris` lists. Absent otherwise.                                                                 |
| `regex_uris`      | integer[]? | Zero-based indices in `uris` of regular expression rules. The popup only copies these. Absent when none or on older apps.                  |
| `folder`          | string?    | The name of the item's folder. Absent when it has none.                                                                                    |
| `revision_date`   | string?    | When the item last changed, as an ISO-8601 instant.                                                                                        |

| Passkey field       | Type    |                                      |
| ------------------- | ------- | ------------------------------------ |
| `handle`            | string  | A passkey handle, for `passkey_get`. |
| `user_name`         | string  |                                      |
| `user_display_name` | string? |                                      |

### `search`

Gate: unlocked. No prompt.

| Request field    | Type     |                                                                 |
| ---------------- | -------- | --------------------------------------------------------------- |
| `query`          | string   | 2 to 100 code points once trimmed; otherwise `invalid_request`. |
| `url`            | string   | As for `suggest`.                                               |
| `private_window` | boolean? | `true` for a page of a [private window](#private-windows).      |

| Response field | Type    |                                                         |
| -------------- | ------- | ------------------------------------------------------- |
| `blocked`      | boolean | The page is [blocked](#blocked-uris); `items` is empty. |
| `truncated`    | boolean | More than 20 items matched.                             |
| `items`        | item[]  | At most 20.                                             |

The items are the logins that `suggest` could list, on any site, whose name,
username or URI host holds `query`, ignoring case. Those that match the page
come first, then those whose name starts with `query`, then the rest. Each
group is sorted by name.

An item is a `suggest` item without `passkeys`, `last_used`, `folder` or
`revision_date`. The same limits apply to `uris` and `uri_count`. Older apps
omit both fields from search results. `matched` is always present.

| Item field | Type    |                                                                                                                                                     |
| ---------- | ------- | --------------------------------------------------------------------------------------------------------------------------------------------------- |
| `matched`  | boolean | A URI of the item matches the page by the app's URI match rules. A name alike the page doesn't count. On an `http` page, see [Handles](#7-handles). |

### `list_links`

Gate: unlocked. Capability: `links`.

The toolbar popup requests links independently of a page, including from a
new tab. It sends no page URL. This read issues no handles and records no use.

| Request field | Type     |                                                            |
| ------------- | -------- | ---------------------------------------------------------- |
| `query`       | string?  | As for `search`. Omit to list favorites.                   |
| `offset`      | integer? | Number of results to skip, starting at zero. Default is 0. |

| Response field | Type    |                                                      |
| -------------- | ------- | ---------------------------------------------------- |
| `items`        | link[]  | Up to 50 logins, sorted by name, ignoring case.      |
| `truncated`    | boolean | More results follow. Add the item count to `offset`. |

Each link contains `name` (string), `uris` (string array) and an optional
[`icon`](#item-icons). The app
lists up to five distinct HTTP or HTTPS addresses in saved order, skipping
regular expressions, addresses with embedded credentials and addresses over
1024 characters. Only logins with a destination are listed. The same
visibility rules as `search` apply. With a query, the name, username or URI
host must match as in `search`, including logins outside favorites.

### `suggest_cards`, `fill_card`

Both require the `cards` capability. The request carries the top page's
`origin`, a `targets` object, and optionally [`private_window`](#private-windows).
The keys of `targets` are the fields requested. Each value is the exact HTTPS
origin receiving that field, identified by the browser. The top page and
all recipients must use HTTPS and pass the [blocked URI](#blocked-uris) check.

- `number` is required. It may go to the merchant or its payment provider.
- `month` and `year` must share one origin. A combined expiry requests both.
  The merchant may host expiry even when the provider hosts the number.
- Expiry and `code` (security code) may go to the number's origin or a
  provider frame on the same registrable domain and port. The merchant
  may receive the code only if it also receives the number. For expiry or
  code on a different origin from the number, the extension requires explicit
  card autocomplete tokens on both the number and those fields.
- `name` (cardholder) and `brand` (network) may go to the merchant or the
  number's origin. The extension splits names and segmented numbers only
  within the document receiving that value.

`suggest_cards` requires an unlocked vault. The optional integer `offset`
defaults to zero and must be nonnegative. The response lists up to 50
`items`, with `truncated` set when more remain. Each item has an opaque
`handle`, the four digits `last4` and an optional `brand`. The app lists
vault favorites first.

The toolbar popup sends `include_details: true` to request an optional
`details` object with the vault item's `title`, display name of the
`account`, optional `folder` and ISO-8601 `revision_date`. The inline menu
omits this flag and never receives these labels. Neither suggestion includes
the full number, cardholder name, expiry or security code. The popup
filters loaded results by brand, final digits and, when available, title.

Cards are independent of login URI matches. The app excludes hidden profiles,
archived and deleted items, collections that hide passwords, and cards without
a 12–19 digit number after removing spaces and hyphens. Before pagination
and again before and after fill approval, the app requires a valid expiry
month and year. Cards are valid through the end of that month in the
desktop's local time. If present, the start date must also be valid and
its month must have begun. Two-digit years represent 2000–2099.

`fill_card` requires approval and the selected `handle`. The app asks for
each fill, showing the merchant and the fields available for each recipient.
After approval it rechecks the vault, item and sites. The response contains
`number` as digits and only the other requested, available fields, all strings.
The extension rechecks the documents and controls, sends each document only
its fields, and never submits the form. It checks up to six levels of visible
frames. Each ancestor must belong to the merchant or the payment provider.
Replacing an ancestor invalidates the fill. Card fills follow the private-window
request log rule and don't update login usage.

### `suggest_identities`, `fill_identity`

Both requests require the `identities` capability. They describe one section
of a top-level HTTPS document. The app checks the `origin` against blocked
URIs. The extension is responsible for checking the document and controls.
Both requests take the same page fields.

| Field            | Type     | Meaning                                                         |
| ---------------- | -------- | --------------------------------------------------------------- |
| `origin`         | string   | The top page's HTTPS origin.                                    |
| `mode`           | string?  | `shipping` or `billing`. Omit when unspecified.                 |
| `fields`         | string[] | Nonempty set of distinct identity fields. Order has no meaning. |
| `private_window` | boolean? | Follows the [private window rules](#private-windows).           |

The only field names are `honorific-prefix`, `given-name`, `additional-name`,
`family-name`, `name`, `organization`, `email`, `tel`, `street-address`,
`address-line1`, `address-line2`, `address-line3`, `address-level2` (city),
`address-level1` (state or region), `postal-code`, `country` and `country-name`.
The two country fields use the same saved text. The extension must check that
it fits the control. A full name joins nonblank name parts with spaces. A
street joins nonblank address lines with line feeds. Numbered lines keep
their original positions.

`suggest_identities` requires an unlocked vault. It lists favorites first,
excluding hidden profiles, archived or deleted items, collections that hide
passwords and identities with no requested values. `offset` defaults to zero
and must be nonnegative. The response carries up to 50 `items` and a
`truncated` flag. Each item has a `handle`, vault item `title` and `available`,
the requested field names with nonblank answers. The toolbar popup may send
`include_details: true` for `details` containing `account` and optional `folder`.
Keep these labels within extension UI. Suggestions contain no field values.

`fill_identity` also takes the selected `handle`. The app always asks for
approval, showing the site, item, section mode and available fields. It
honors Auth re-prompt and rechecks the vault, site and item after approval.
The response contains a `values` object mapping only approved fields to
nonblank strings. Requesting a composite alone never releases its parts
separately. A fill follows the private-window request log rule and does
not update login usage. The extension must check the section again before
writing any values. It must never submit the form.

### `suggest_keys`, `fill_key`

Capability: `keys`. Public keys of SSH and GPG key items, for the forms that
register a key, such as GitHub's "Add new SSH key".

`suggest_keys`: gate unlocked. No prompt.

| Request field    | Type               |                                                              |
| ---------------- | ------------------ | ------------------------------------------------------------ |
| `url`            | string             | As for `suggest`.                                            |
| `kind`           | `"ssh"` \| `"gpg"` | The key the field takes. Any other value: `invalid_request`. |
| `private_window` | boolean?           | `true` for a page of a [private window](#private-windows).   |

| Response field | Type    |                                                         |
| -------------- | ------- | ------------------------------------------------------- |
| `blocked`      | boolean | The page is [blocked](#blocked-uris); `items` is empty. |
| `truncated`    | boolean | There are more than 50 keys.                            |
| `items`        | key[]   | At most 50.                                             |

The items are the SSH key items with a public key, or the GPG key items with
an armored public key, of the accounts the user didn't hide, and not in the
trash or the archive. Keys match no page: every page that isn't blocked gets
the same list. Favorites come first, then the rest, each sorted by name,
ignoring case.

| Key field     | Type     |                                                                                         |
| ------------- | -------- | --------------------------------------------------------------------------------------- |
| `handle`      | string   | See [Handles](#7-handles).                                                              |
| `name`        | string   |                                                                                         |
| `account`     | string   | The account the item belongs to, for display.                                           |
| `fingerprint` | string?  | The key's fingerprint as the app shows it, such as `SHA256:…`. Absent when it has none. |
| `reprompt`    | boolean  | Releasing it always prompts.                                                            |
| `favorite`    | boolean? | `true` when the item is a favorite. Absent otherwise.                                   |

`fill_key`: gate approval. The request has the fields of [`fill`](#fill-totp),
without `totp`, and a `handle` from `suggest_keys`. Its `url` must be on the
site of the request that issued the handle, and not be blocked; otherwise
`not_allowed`.

The prompt treats a key as a login that matches the page: an approval window
may cover later fills of the same key on the same site. A frame of another
site, and an item with master-password re-prompt, always ask.

| Response field | Type   |                                                                     |
| -------------- | ------ | ------------------------------------------------------------------- |
| `public_key`   | string | The OpenSSH public key line, or the ASCII-armored public key block. |
| `name`         | string | The item's name, for the form's title field.                        |

An item that is gone, that moved to the trash, the archive or a hidden
account, or that has no public key any more gets `invalid_request`. If the
public key changed, or the item got master-password re-prompt, while the user
was asked: `not_allowed`.

The extension writes `public_key` into the field of the inline menu, and
`name` into an empty title field of its form. It never submits the form. A key
fill follows the private-window rule of the request log and isn't a use, see
[`suggest`](#suggest).

### `fill`, `totp`

Gate: approval.

| Request field    | Type     |                                                                                                                                                                                                                                                                                                                                                                                                                                                                         |
| ---------------- | -------- | ----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| `handle`         | string   | An item handle from `suggest` or `search`.                                                                                                                                                                                                                                                                                                                                                                                                                              |
| `url`            | string   | The URL to fill, from the sender. It must be on the same [site](#pages-and-sites) as the URL of the request that issued the handle, and not be [blocked](#blocked-uris); otherwise `not_allowed`.                                                                                                                                                                                                                                                                       |
| `top_origin`     | string?  | The origin of the tab's top frame, such as `https://example.com`, when the frame of `url` has another origin. The background takes it from the browser, never from page content: from the tab's URL or, when that isn't `http` or `https`, from the sender of a message of the top frame's content script, as for an `about:blank` popup. It sends no `fill`, `totp` or `fill_key` when neither tells. Anything but an `http` or `https` origin gets `invalid_request`. |
| `private_window` | boolean? | `true` for a page of a [private window](#private-windows).                                                                                                                                                                                                                                                                                                                                                                                                              |
| `totp`           | boolean? | `fill` only: `true` asks for the item's current one-time password too, see the `fill` response. The `totp` request ignores it.                                                                                                                                                                                                                                                                                                                                          |

A frame of another site, whose `top_origin` isn't on the site of `url`:

- Always prompts, even when an approval window covers the item on the site.
  The approval is never remembered.
- The prompt warns and names both sites.

An approval window covers a frame of the same site, such as
`https://login.example.com` in `https://example.com`, as it covers a top frame.

A handle that isn't matched, see [Handles](#7-handles):

- Always prompts, even when an approval window covers the item on the site.
  The approval is never remembered. Items with master-password re-prompt still
  need the user's identity.
- The prompt warns that the item isn't saved for the site. It offers to add the
  scheme and host of `url` to the item, unchecked, unless the user can't edit
  the item.
- If the user checks it and approves, the app adds the URI once the release
  succeeds. A failure to add it doesn't fail the release. The extension never
  writes to the vault.

`fill` response, with each field absent when empty:

| Field      | Type    |                                                                                                                                                                                                                |
| ---------- | ------- | -------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| `username` | string? |                                                                                                                                                                                                                |
| `password` | string? |                                                                                                                                                                                                                |
| `totp`     | string? | The item's current one-time password, when the request has `totp: true`, the item has a TOTP and the user turned on **Auto-copy one-time passwords**. The extension copies it to the clipboard after the fill. |

The optional `totp_step` request uses the same fields and response as `totp`.
It follows a successful password fill in the same tab and HTTPS origin
within 2 minutes, once, in the top frame only. The extension requests it
only with the `totp_step` capability and the option enabled. The app
requires HTTPS, no `top_origin`, a matching item and existing approval
coverage. It returns `not_allowed` if a prompt would be needed. If the
code expires within 3 seconds or the generator has already rounded into
the next period, the app waits for the boundary and rechecks approval.
If the final code would require another wait, the app returns `not_allowed`.
The extension never retries a failed step with an interactive request.
The request log groups these requests with manual one-time password fills.

`totp` response: `code`, string.

The item must have a time-based one-time password; otherwise `invalid_request`.
A counter-based one (HOTP) isn't a TOTP.

An item that is gone, or that moved to the trash, the archive or a hidden
account, gets `invalid_request`. The app answers with the item as it is once the
user approves. If, while the user was asked, the item got master-password
re-prompt or stopped matching the page, the approval no longer covers it:
`not_allowed`.

### `generate`

Gate: authorized.

| Request field    | Type     |                                                            |
| ---------------- | -------- | ---------------------------------------------------------- |
| `url`            | string?  | The page the password is for.                              |
| `private_window` | boolean? | `true` for a page of a [private window](#private-windows). |

Response: `password`, string, made with the settings of the app's password
generator. The vault may be locked.

### `list_email_alias_providers`, `create_email_alias`

Gate: unlocked. Capability: `email_aliases`.

| Request field    | Type     | Meaning                                                    |
| ---------------- | -------- | ---------------------------------------------------------- |
| `url`            | string   | The page the alias is for.                                 |
| `private_window` | boolean? | `true` for a page of a [private window](#private-windows). |
| `handle`         | string   | Only for `create_email_alias`. The provider to use.        |

Both requests refuse a blocked page with `not_allowed`. Saving-only rules
do not apply. The app sends no site information to the provider.

- `list_email_alias_providers` reads the vault without contacting any provider.
  It answers with `providers`, an array of objects with strings `handle`,
  `name` (the user's label) and `service` (the service name). The handle
  belongs to this session, unlocked vault, page origin and configuration.
  A different origin, a changed or deleted provider or a new unlock
  invalidates it. No configuration fields cross the connection.
- `create_email_alias` creates one address on explicit selection and answers
  with `alias`, a string. The app adds the address to generator history
  except in a private window. A provider failure returns `not_allowed`
  without the provider's message. Never automatically retry creation.
  Cancellation or a lost reply cannot undo an address the provider created.

Closing the inline menu stops the fill. The extension still awaits a creation
already sent while the tab remains on the origin, so it can offer that
address again. It keeps the address in memory for up to five minutes in
that tab and origin, until lock or disconnect.

### `save_preview`

Gate: unlocked. Capability: `save_preview`.

The save bar sends the submitted page's `url` and `username` (strings) and
optional `private_window`. It sends neither password. The response contains
only an optional [`icon`](#item-icons) for a single eligible update match,
using the same URI and username rules as `save`. A blocked page, empty
username or ambiguous match gets no icon. This read opens no window, issues
no handle and does not select the target of a later `save`.

### `save`

Gate: unlocked.

| Request field       | Type     |                                                            |
| ------------------- | -------- | ---------------------------------------------------------- |
| `url`               | string   |                                                            |
| `username`          | string?  |                                                            |
| `password`          | string?  |                                                            |
| `previous_password` | string?  |                                                            |
| `private_window`    | boolean? | `true` for a page of a [private window](#private-windows). |

Response: no fields, once the window is on screen. The app opens a window with a
new item, or with the matching item and the new password. The user saves in the
app; the extension never writes to the vault.

- The matching item is a login with a URI that matches the page and the same
  `username`. An absent or empty `username` matches nothing, so the window opens
  a new item.
- Of several, the one whose password is `previous_password` wins, or else the
  page's best match. An absent or empty `previous_password` doesn't pick between
  them.
- An item with master-password re-prompt, or one the user can't edit, never
  matches.
- A session has one save window at a time. Another `save` while it is open gets
  `busy`.
- A page where saving is [blocked](#blocked-uris) gets `not_allowed`.
- If the window closes before it shows, the app answers `user_denied`; if it
  doesn't show within the prompt timeout, `approval_timeout`.

### `never_save`

Gate: unlocked. Capability: `save`.

| Request field    | Type     |                                                            |
| ---------------- | -------- | ---------------------------------------------------------- |
| `url`            | string   | The page, as for `save`.                                   |
| `private_window` | boolean? | `true` for a page of a [private window](#private-windows). |

Response: no fields. The app doesn't prompt. It adds a rule that blocks saving
only, for the registrable domain of `url`:

| Rule field  | Value                                                              |
| ----------- | ------------------------------------------------------------------ |
| Name        | The host of `url`.                                                 |
| Description | Empty.                                                             |
| URI         | The scheme and host of `url`, such as `https://login.example.com`. |
| Match       | Base domain.                                                       |
| Enabled     | Yes.                                                               |
| Exposed     | Yes: the rule applies while the vault is locked.                   |

- If saving is already [blocked](#blocked-uris) on the page, the app adds
  nothing and answers the same.
- If the app can't store the rule, it answers `not_allowed`.

### `passkey_get`, `passkey_create`

Gate: authorized, then as for approval. Capability: `passkeys`.

While the vault is locked, the app first shows its unlock prompt, as `unlock`
does: closing it answers `user_denied`, and a timeout `approval_timeout`. Once
the vault is unlocked, a session whose pairing it doesn't confirm gets
`unpaired`. If the vault locks before the app answers, `vault_locked`.

| `passkey_get` field          | Type     |                                                                                                                     |
| ---------------------------- | -------- | ------------------------------------------------------------------------------------------------------------------- |
| `origin`                     | string   | The page's origin, such as `https://example.com`. The background takes it from the sender, never from page content. |
| `options`                    | object   | `PublicKeyCredentialRequestOptionsJSON` (WebAuthn Level 3).                                                         |
| `mediation`                  | string   | `"silent"`, `"optional"`, `"conditional"` or `"required"`.                                                          |
| `same_origin_with_ancestors` | boolean  |                                                                                                                     |
| `handle`                     | string?  | A passkey handle from `suggest`, the user's pick in the inline menu.                                                |
| `private_window`             | boolean? | `true` for a page of a [private window](#private-windows).                                                          |

Response: `credential`, an `AuthenticationResponseJSON`.

| `passkey_create` field       | Type     |                                                            |
| ---------------------------- | -------- | ---------------------------------------------------------- |
| `origin`                     | string   | As for `passkey_get`.                                      |
| `options`                    | object   | `PublicKeyCredentialCreationOptionsJSON`.                  |
| `same_origin_with_ancestors` | boolean  |                                                            |
| `private_window`             | boolean? | `true` for a page of a [private window](#private-windows). |

Response: `credential`, a `RegistrationResponseJSON`, with `"none"` attestation.

The app builds `clientDataJSON` itself, with `origin`. Before it prompts, it
checks:

1. `same_origin_with_ancestors: false` gets `not_supported`: this version doesn't
   serve cross-origin calls.
2. `options` must parse as WebAuthn JSON; otherwise `invalid_request`.
3. `origin` must be `https`, or `http://localhost` with an optional port. It
   must be written as a browser serializes an origin: a lowercase scheme, a
   lowercase ASCII host (Punycode), no default port, no path, not even a
   trailing `/`.
4. The RP ID is `rpId` of `passkey_get`, or `rp.id` of `passkey_create`, or
   else the host of `origin`. It must be that host or a registrable domain
   suffix of it. Otherwise `https://<RP ID>/.well-known/webauthn` must list
   `origin` among its related origins (WebAuthn Level 3, section 5.11).
5. If 3 or 4 fails, `security`.
6. Once the vault is unlocked, a [blocked](#blocked-uris) page gets
   `not_supported`. A rule that blocks saving only doesn't apply. The app
   checks again after the user picks or approves, before it signs or stores.

`passkey_get`:

- `mediation: "silent"`, or an unknown value, gets `not_supported`.
  `"conditional"` needs a `handle`; without one, `invalid_request`.
- With a `handle`, its passkey must still be in its item; otherwise
  `invalid_request`, as for `fill`. It must be for the RP ID of the request and
  allowed by `allowCredentials`; otherwise `not_allowed`. The approval gate
  applies to the item on the [site](#pages-and-sites) of `origin`, as for `fill`.
- Without a `handle`, the candidates are the passkeys for the RP ID that
  `allowCredentials` names, or without it, the discoverable ones. With none, the
  app answers `not_supported`. Otherwise it shows a prompt that lists them, the
  most recently used first, where the user picks one. Approving it approves the
  release, as the prompt of `fill` does. The prompt always asks: no approval
  window covers a pick.
- If, while the user was asked, the item got master-password re-prompt and
  the user didn't confirm their identity, `not_allowed`.

`passkey_create`:

- An empty `pubKeyCredParams` means ES256 (`-7`) and RS256 (`-257`), as
  WebAuthn says. If the app supports none of the resulting list, it answers
  `not_supported`. This build creates ES256 passkeys. It can also sign in
  with existing ES384 (`-35`), ML-DSA-44 (`-48`) and ML-DSA-65 (`-49`)
  passkeys. ML-DSA requires a PKCS#8 seed, optionally accompanied by the
  matching expanded key. The app encodes raw ML-DSA signatures and DER
  ECDSA signatures as base64url.
- The app opens a window where the user picks the login that stores the
  passkey. The user can add a login there first.
- An `attestation` that WebAuthn doesn't know counts as `"none"`, the default.
- After the pick, a passkey of `excludeCredentials` in the vault gets
  `invalid_state`. As WebAuthn requires, the app reveals it only after the user
  consents.
- A login the user can't edit gets `not_allowed`, before the app asks for the
  user's identity.

The pick prompt of `passkey_get` and the window of `passkey_create`:

- Denying the prompt or closing the window answers `user_denied`; if the user
  doesn't pick within the prompt timeout, `approval_timeout`.
- "Use another device" answers `not_supported`.
- A session has one of them at a time. Another request that needs one gets
  `busy`.
- Ending the session closes it.

User verification:

- Unless `userVerification` (of `options`, or of `authenticatorSelection` for
  `passkey_create`) is `discouraged`, the user confirms their identity: in the
  prompt of `passkey_get`, or for `passkey_create` in a prompt after the pick
  in the window. An approval window that covers the item doesn't skip it; a
  recent identity check does. Without `userVerification`, it is `preferred`,
  as in WebAuthn. An unlock during the request counts, and then the app doesn't
  ask again.
- An identity check lasts for the approval window, at most 30 seconds, for the
  requests using the same run token. Unlocking the vault or confirming the identity
  in a prompt starts it. Locking the vault, replacing the token or turning the
  integration off ends it. Meanwhile, an approval window that covers the item asks nothing, and a
  prompt doesn't ask for the identity.
- The authenticator data reports a verified user when the user unlocked the
  vault during the request, confirmed their identity, or has a recent identity
  check, unless `userVerification` is `discouraged`.
- An item with master-password re-prompt always prompts for `passkey_get`, and
  the user confirms their identity; an identity check never covers it. In the
  pick prompt, the identity is confirmed for the picked passkey: picking
  another one asks again.

The extension sends the request while the vault is locked too: the app's unlock
prompt comes first.

The extension answers the page:

| Code                            | The extension                                                                |
| ------------------------------- | ---------------------------------------------------------------------------- |
| `not_supported`, `unauthorized` | Lets the browser handle the call.                                            |
| `invalid_state`                 | Rejects with `InvalidStateError`.                                            |
| `security`                      | Rejects with `SecurityError`.                                                |
| Any other                       | Rejects with `NotAllowedError`, also when the user closes the unlock prompt. |

A conditional `passkey_get` is the exception: after a failed pick, the page's call
stays pending and the inline menu shows the error. A `not_supported` or
`unauthorized` reply hands the call to the browser. The browser also takes over
if the session ends or loses `passkeys` while the call waits.

The extension also lets the browser handle the call when:

- the user turned passkeys off in the extension, or the session lacks `passkeys`;
- the extension is unpaired, its run is unconfirmed, or the app is unavailable;
- the frame has an ancestor of another origin. The extension doesn't send
  `same_origin_with_ancestors: false`;
- `mediation` is `"silent"`, which allows no prompt. The extension doesn't send
  it;
- the session ends before the app answers.

A page that aborts the call, or a frame that navigates or closes, makes the
extension send `cancel` for the request.

## 6. Events

The app sends `vault` to an authorized session after its authorization reply.
When authorization finishes with the vault locked, the reply reports
`locked` even if the vault unlocks before the app sends it. A subsequent
`vault` event reports
`unlocked` only after the vault confirms the pairing and any required
suite upgrade. A replacement of one unlocked vault session by another
invalidates outstanding work even on the same connection. The app reports
`locked` before it reports the new `unlocked` state, even when both changes
happened while the writer was busy. The other events go to paired sessions.

| Event      | Fields                              |                                                                                                  |
| ---------- | ----------------------------------- | ------------------------------------------------------------------------------------------------ |
| `vault`    | `state`: `"locked"` \| `"unlocked"` | The vault's state changed.                                                                       |
| `revoked`  | none                                | The user removed this pairing. The app ends the session next; the extension forgets the pairing. |
| `disabled` | none                                | The user turned the integration off. The app ends the session next.                              |

## 7. Handles

- A handle is an opaque string of at most 64 characters.
- The app creates handles at random for each session. They die with the session.
- A card handle binds the account, item and revision to the merchant origin,
  exact field-to-origin mapping and private-window flag. Only `fill_card` accepts it.
- An identity handle binds the account, item and revision to the top origin,
  section mode, requested field set and private-window flag. Only
  `fill_identity` accepts it.
- A key handle binds the account, item and kind to the [site](#pages-and-sites)
  of the request that issued it. Only `fill_key` accepts it.
- An item handle is bound to its account, item and [site](#pages-and-sites),
  and to whether the item matched the page. A handle from `suggest` or
  `search` is matched when its item's `matched` is `true`. A `fill` or `totp`
  treats a matched handle as not matched when no URI of its item matches `url`
  any more, such as after an edit of its URIs. A passkey handle is bound to
  its account, item, credential and RP ID.
- On an `http` page, an item is matched only by a URI that matches the page
  and starts with `http://`. So an `https` login isn't matched on the `http`
  page of its host: its release always prompts and warns. Adding the page adds
  `http://` and the host, and the item is matched there from then on.
- An item keeps its handles on a site for the whole session: one matched, one
  not. The app may forget the oldest handles of a long session.
- An unknown or expired handle gets `invalid_request`.

## 8. Pairing

Pairing runs in an unpaired session. The extension commits to its nonce before it
learns the app's, and the app sends its nonce before it learns the extension's.
A party in the middle runs two handshakes with different hashes. It can't choose
nonces that make both codes match, so it succeeds with a chance of 1 in 10^6.

1. The extension picks a random 32-byte `extension_nonce` and sends
   `pair_commit {commit, name}`, where:

   ```
   commit = SHA-256("keyguard-browser-commit/v1\n" || extension_nonce)
   ```

2. The app picks a random 32-byte `app_nonce` and answers `{nonce: app_nonce}`.
3. The extension sends `pair_reveal {nonce: extension_nonce}` and shows the code.
4. The app checks `commit` in constant time. On a mismatch it answers `security`
   and drops the attempt. Otherwise it shows the code and asks the user to
   compare it with the browser and to name the browser. The name is prefilled
   from the verified browser process, or else from `name`. Over WebSocket, it
   comes from `name`, and the prompt says the session came over WebSocket. For
   a `moz-extension` or `safari-web-extension` origin, it also says that
   Keyguard can't identify the extension.
5. The app answers:
   - `{vault, token}` once the user confirms. It stores the extension's static key and
     the name under an ID of its own, see [Storage](#storage). The extension
     pins the app's static key. Over WebSocket, it pins it only after the user
     confirms in the browser that Keyguard shows the same code.
   - `not_allowed` if it can't store the pairing.
   - `user_denied` if the user declines.
   - `approval_timeout` if the prompt times out.

The code:

```
first, second = the two static public keys, sorted as unsigned bytes
info = "keyguard-browser-sas/v1" || first || second || app_nonce || extension_nonce
okm  = HKDF-SHA256(salt = h, ikm = "" (0 bytes), info = info, length = 4)
code = big-endian uint32(okm) mod 1,000,000, as 6 decimal digits with leading zeros
```

On suite `0x06`, substitute `T` for `h` in all codes, including run
confirmation. For a new pairing insert `enroll-` after `keyguard-browser-`
in both pairing domain strings. For an existing pairing use `migrate-`
instead. Both transports require `pair_confirm` and desktop approval.
Migration preserves the pairing ID and name and issues a new token.
The user's comparison establishes trust in the signing keys. Possession
of the old X25519 key or run token alone cannot enroll a new key.

HKDF is RFC 5869. This is the derivation of
`feature/p2p-sync/.../enroll/SasDerivation.kt` with an empty PSK and the browser's
own domain strings; as there, the committing side's nonce comes last. The
commitment domain ends in `\n`; the info prefix doesn't.

Rules:

- Each `pair_commit` takes fresh nonces on both sides. A failed attempt can be
  retried in the same session with a new `pair_commit`.
- Pairing needs an unlocked vault. While the vault is locked, `pair_commit` and
  `pair_reveal` get `vault_locked`, and a lock during the prompt answers
  `user_denied`. The extension asks the user to unlock the app and retries.
- `pair_reveal` without a pending `pair_commit` gets `invalid_request`.
- The app shows one pairing prompt per session at a time. A `pair_commit` while
  a `pair_reveal` is unanswered gets `busy`.
- Over WebSocket, the app accepts `pair_commit` only within 5 minutes after the
  user chooses "Pair over WebSocket" in the app. Otherwise it answers
  `not_allowed`, even while the vault is locked. A paired extension connects at
  any time while WebSocket is on.
- The prompt is never remembered.
- A session whose pairing the vault doesn't confirm pairs again the same way. The
  new pairing replaces the old one.

A party in the middle could retry `pair_commit` until the app's code matches,
and drop each miss before `pair_reveal`. So across all sessions, at most 3
`pair_commit`s whose prompt the user hasn't seen count at a time; the app
answers more with `busy`. A `pair_commit` counts for an hour, or until its
`pair_reveal` shows a prompt that the user answers, that times out, or that a
vault lock ends. An attempt that is replaced, abandoned, revealed with a wrong
nonce or while locked, or whose session ends, counts for the full hour.
WebSocket `pair_commit`s have their own count of 3.

### Storage

The app stores each pairing twice:

- Outside of the vault: the ID, name, static key and origin. Sessions use it
  while the vault is locked.
- In the vault: the ID, static key and origin. The vault keeps it on this
  device only: it isn't synced or exported.

While the vault is unlocked, a pairing counts only if both records match on ID,
static key and origin. A process that can write the user's files can add an
outside record, but while the vault is unlocked, that record pairs nothing. A
new or reset vault confirms no pairing, so each extension pairs again.

Each record carries a `minimumSecurityGeneration`. A missing legacy policy
means 1. Read the prototype's `hybridRequired: true` and explicit generation
2 records as a minimum of 2. A browser with this minimum starts directly
on suite `0x06` and requires verification before access. Never offer the
retired suite or lower the minimum. Schemas 2 and 3 require an explicit
recognized generation on each pairing. An unreadable policy blocks access.
The extension's `lastSuccessfulSuite` is a hint and cannot override the
minimum. Update it after enrollment or a successful paired `hello` on
a replacement suite. Keep it unchanged during discovery.

For a stronger suite using the same verified identity, the extension saves
the higher minimum before reconnecting and retains the pin. The desktop
raises the outside minimum when authorizing the run, then reconciles
the vault before reporting it unlocked. A run authorized while locked
reconciles the vault on its first unlocked check.

Only a verified enrollment can upgrade the desktop pairing to generation 3.
A run token alone cannot authorize the upgrade. Both records constrain the
session. Raising the minimum retires sessions below it for that pairing.
An outside write can report failure after reaching disk. Before serving
another request, check the published minimum again. If the pairing list
is unreadable, refuse access and preserve both copies until it can be read.

Generation 3 uses schema 3. The first use of the extension signing seed
upgrades the shared record for both transports, even before confirmation.
The desktop versions each pairing list as a whole. An earlier build that
rejects the schema loses access to the entire list on rollback.

Each side stores the Base64 signing pin
alongside the existing X25519 binding. The extension stores a pending
minimum before reconnecting for migration. Only a confirmed code and
successful desktop commit let it replace that pending state with a pin.
The app writes a pending outside record after approval, then the vault
record, then finalizes the outside record. Pending records block weaker
suites and cannot authorize runs. On interruption, compare a fresh code
with the same keys. A different signing pin, including for a pending record,
gets `security` at `hello`. Never rotate a shared key to repair this state.
Bind the grant to the pin as well as the extension static key and origin.
The signed approval is valid only for the vault session and pairing records
present before the prompt. Recheck both under the pairing lock. A pending
row remains removable in settings without authorizing any session. Records
with the same extension key and origin but conflicting IDs or signing pins
also appear as removable conflicts while unlocked. If the
desktop signing key is unavailable, remove all affected pairings before
creating another key. If the extension loses its signing seed, an explicit
reset replaces it and removes its signed and pending pins in one write.
It preserves the X25519 key and other pairings. Resetting a damaged pin
removes only its transport's record. The extension checks the stored X25519
public key against the private key on load. Replacing an unreadable or
inconsistent X25519 key pair resets both transports. The extension explains the scope before each reset,
rechecks the damage before writing, and never resets an unknown schema.
Remove the corresponding desktop records before comparing new codes.

No field stores the transport: the form of the origin tells it.

- On generation 1, pairing writes the vault's record first. If either write fails, pairing fails.
- Removing a pairing needs an unlocked vault. It deletes the vault's record
  first, then the outside one. If a delete fails and the outside record is
  still there or can't be read, the app keeps the vault's record and removal
  fails.
- A record of a newer schema is read-only: the app reads no pairings from it and
  never overwrites it. It reports `update_required` when checking a pairing
  against that store. Only a confirmed removal sends `revoked`.

### Run tokens

A pairing lives as long as the extension's static key. A run token lives for
one run of the browser: the extension keeps it in `storage.session`, which the
browser clears when it quits. A session reaches the vault only with the
current token of its pairing.

- The app makes a token of 32 random bytes when the user approves a pairing,
  or the confirmation of a new run. It never makes one without that prompt.
- The app keeps `SHA-256("keyguard-browser-run-token/v1\n" || token)` in
  memory, bound to the pairing, the extension's static key and its origin, so
  to the transport. One token per pairing: a new one replaces the old one,
  closes sessions holding the old one, and cancels their pending requests.
  Presenting the old token on a new connection returns `unauthorized`.
- A restart of the app, the removal of the pairing, a new pairing of the key,
  or turning the integration off ends the token. Locking the vault doesn't:
  it ends the approval windows and identity checks only, which belong to the
  token, so a new run starts without any.
- The extension sends `authorize` with its token after `hello`, also when its
  background restarts. Without a token it shows the user that the browser
  needs confirming, and starts `authorize_commit` only once they ask.
- The extension never writes the token to the profile, a log or a content
  script. Without `storage.session`, it keeps the token in memory only.

The confirmation of a new run is a [pairing](#8-pairing) of the same
connection, with its own domain strings: `"keyguard-browser-authorize-commit/v1\n"`
in place of the commitment's, and `"keyguard-browser-authorize-sas/v1"` in
place of the code's info prefix. The code binds the handshake hash `h` of the
session that receives the token. The app's prompt names the pairing and shows
the code; the user approves it if the browser shows the same code. Attempts
count with the transport's pairing attempts. Unlike pairing, it needs neither
an unlocked vault nor the WebSocket pairing window, and the browser doesn't ask
to compare the code, since the app's key is pinned.

## 9. Errors

| Code               | Meaning                                                                                                                                                                                                                                                                                        |
| ------------------ | ---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| `vault_locked`     | The request needs an unlocked vault.                                                                                                                                                                                                                                                           |
| `update_required`  | The desktop app cannot read its browser pairing format. Keep the pairing and retry after updating the app.                                                                                                                                                                                     |
| `unpaired`         | The session isn't paired.                                                                                                                                                                                                                                                                      |
| `unauthorized`     | The session is paired, but holds no current [run token](#run-tokens). The extension forgets its token and waits for the user to confirm the run.                                                                                                                                               |
| `user_denied`      | The user declined.                                                                                                                                                                                                                                                                             |
| `approval_timeout` | The prompt timed out.                                                                                                                                                                                                                                                                          |
| `not_allowed`      | A valid request that the app refuses, such as a handle used on another site, a [blocked](#blocked-uris) page, a `save` where saving is blocked, a pairing or rule it can't store, or a WebSocket `pair_commit` outside the pairing window. Also an unexpected failure in the app.              |
| `security`         | A security check failed: a commitment mismatch, or an origin or RP ID that fails validation.                                                                                                                                                                                                   |
| `not_supported`    | An unknown request, a capability or protocol version the app lacks, or an unsupported case such as a cross-origin passkey call. For a passkey request, the app hands the call back to the browser: no passkey matches, the user chose another device, or the page is [blocked](#blocked-uris). |
| `invalid_state`    | A passkey of `excludeCredentials` is already in the vault.                                                                                                                                                                                                                                     |
| `invalid_request`  | A missing or mistyped field, an unknown handle, a request out of order.                                                                                                                                                                                                                        |
| `too_large`        | The response would exceed 1 MiB.                                                                                                                                                                                                                                                               |
| `busy`             | 8 requests are in flight; the session's `unlock` prompt is open, an authorization request overlaps another, its `pair_reveal` is unanswered, or its save window, passkey pick prompt or passkey window is open; or 3 pairing attempts of the transport are unseen. See [Pairing](#8-pairing).  |
| `cancelled`        | The extension cancelled the request.                                                                                                                                                                                                                                                           |

The extension treats an unknown code as a failure without retrying.

## 10. Vectors and fixtures

[`fixtures/`](fixtures/) holds complete messages of [section 4](#4-messages), with
realistic values:

- `<type>.json`, one per request type: `request` and its `response`.
- `events.json`: each event.
- `errors.json`: an error response of each code.

The app's tests read each request as the app does, write each response, event
and error, and compare them with the files as JSON values. The extension's tests
type-check each file against its TypeScript types, excess properties included,
and run it through the extension's checks. They catch a missing or unread file,
and a disagreement on the shapes the files hold. An optional field is covered
only when one file holds it and another omits it.

[`compatibility/v1.json`](compatibility/v1.json) and
[`compatibility/v2.json`](compatibility/v2.json) freeze the requests,
responses, events and errors. Keep these snapshots unchanged when updating the
current fixtures. For each supported version the app tests decode the frozen
requests and check that replies retain the frozen fields. The extension tests replay its responses, events
and errors through a protocol session. Add a separate snapshot for each later
protocol version. Each side's tests replay the snapshot of every version in its
range; a version in the range without a snapshot fails them.

[`vectors/noise_xx_hfs.json`](vectors/noise_xx_hfs.json) fixes the hybrid
suite ID, origin, prologue and first message using the NIST ACVP test 51
ML-KEM-1024 public key. Each responder uses fresh randomness and checks
the length of message 2. Full exchanges check both static keys, the handshake
hash and encrypted transport in both directions.

[`vectors/noise_xx.json`](vectors/noise_xx.json) holds:

- `cacophony`: the Cacophony vector of `Noise_XX_25519_ChaChaPoly_SHA256`, as
  shipped with snow 0.10.0. Senders alternate, starting with the initiator.
- `keyguard`: a session of this profile with fixed keys and ephemerals: the
  prologue of `chrome-extension://abcdefghijklmnopabcdefghijklmnop/`, the three
  handshake messages, then `hello` and `pair_commit` with their responses, of
  protocol version 1. Each
  message names its `sender`, since the extension sends twice in a row after the
  handshake. Framed messages also carry their JSON as `text`. `pairing` holds the
  nonces, the commitment, the code's `info` and HKDF output, and the code.
  `authorization` holds the same for the confirmation of a new run, see
  [Run tokens](#run-tokens), with the nonces of `pairing`.
- `keyguard_websocket`: the handshakes of two WebSocket origins,
  `chrome-extension://abcdefghijklmnopabcdefghijklmnop` and
  `moz-extension://01234567-89ab-4cde-8f01-23456789abcd`, with the keys and
  ephemerals of `keyguard`: the prologue, the three handshake messages and the
  handshake hash.

Direct handshakes use the one-byte ID outside the Noise transcript. Bytes are lowercase hex. Nothing in
the file is a real key.

`util/crypto` generates the file through the app's Noise code, and its tests fail
if the file is stale. To rewrite it after a deliberate change, run from
`util/crypto/rust`:

```sh
cargo test -p keyguard-crypto-core --lib -- --ignored write_browser_vectors
```

[`vectors/websocket.json`](vectors/websocket.json) is written by hand. It holds
the cases of [section 1.2](#12-websocket):

- `origins`: for each channel, `Origin` headers that pass and that fail.
- `session_origins`: the origin the agent passes the app for a header that
  passes, where it isn't the header as written.
- `upgrades`: an upgrade's channel, `Origin` and path, and its result:
  `accept`, `403`, `404` or `update_required`. A `null` header is absent.
- `control`: the status messages and the close each one brings, the ping, text
  messages the agent ignores, and the close codes.
- `pairing_window_seconds`: how long the app accepts a WebSocket `pair_commit`
  after the user chooses "Pair over WebSocket", see [Pairing](#8-pairing).
