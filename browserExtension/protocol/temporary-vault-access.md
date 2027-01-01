# Temporary access to selected vault items

The vault stays on the Android or iOS device.
The extension supports Chromium, Firefox and Safari on macOS. The [desktop
protocol](README.md) and its saved pairings stay unchanged.

Let the phone grant a second device permission to **ask to use a fixed set of
items**. The phone keeps the set, checks each request and releases just the
approved fields over a live encrypted channel. The extension works without
Keyguard desktop. When desktop is connected, it remains available alongside
the phone.

For example, a laptop already fills personal logins from desktop. On the
payroll site I connect my phone, approve my work login and allow requests for
three work logins for five minutes. The browser receives only the payroll
username and password. I can use the other logins on their sites without
scanning again. When I lock the vault, the work option disappears and the
personal logins still work.

**Expiry stops further releases.** It cannot erase a delivered password, stop a
browser from saving it or sign the user out of a website. Use a computer you
trust. The phone must stay online and the vault must stay unlocked. On Android,
keep the sharing screen open until the vault sharing notification appears.
Tap it to return to the session or review a request. Without that notification,
and on iOS, keep the sharing screen open.

## What the user does

1. Select **Use phone** in the toolbar popup or in the inline suggestions
   for a login field. In suggestions, the action beside **New login** opens
   the same side panel as login details. If there is no room beside the menu,
   the controls replace the list until **Back to logins** or Escape. In the
   unlocked toolbar, **Use phone** opens the same explanation. **Show QR code**
   opens the dedicated extension tab. The embedded panel never receives an invitation or a
   verification code. Offer phone access even when the connector
   is missing or no browser has been paired. When desktop is locked, offer it
   only in the suggestions. Show that this
   action contacts the Keyguard relay. Open an extension-only page with a single-use QR code, a two-minute
   countdown, Cancel and New code. An ordinary
   [toolbar popup closes on loss of focus](https://developer.chrome.com/docs/extensions/develop/ui/add-popup).
2. In the unlocked phone app, choose **Share with a browser** and scan with
   the live camera. You can also use **Scan QR code** in the vault.
   Check that you opened **Use phone** in the extension and select **Continue**.
   Type the six digits shown on the phone into the extension
   page. Confirm on the phone that the page accepted them. Closing the tab
   after connection leaves access active. **End access** stops it. A mismatch cancels
   the invitation. Never ask the user to scan a code sent in a message or
   displayed by a website.
3. Open the login tab and choose **Fill from phone** in the toolbar or in
   the suggestions panel. The panel shows the site and time remaining.
   Opening the panel alone sends no request. Confirm the fill there to target
   the form that opened suggestions. Closing the panel cancels a pending
   request. Each explicit fill is bound to the active document. Send its
   HTTPS page address and requested field types to the phone. Check the
   document and exact address again before filling. Never send other tabs.
4. On the phone, show the claimed origin, with the full address available
   on demand. Separate matching logins from other suggestions. Warn when
   the selected login has no matching saved URI. Show the account, item
   and requested fields. Default to **Fill once**. To keep using the account,
   choose **Allow requests for five minutes** and select specific logins or all eligible logins in
   that account. Review the count and approve the first fill and scope together.
   For a login with **Auth re-prompt**, confirm access separately on the phone.
   The browser fills without submitting. If the user
   declines or nothing matches, the form stays untouched.
5. For a timed grant, show a countdown and **End access** on both devices.
   Each later **Fill from phone** opens the phone's chooser within the approved
   set and requires fresh approval. No browsing activity goes to the phone
   between actions.

## Why use a live session

- [QR Password Manager](https://www.qrpasswordmanager.com/en/features/) shows
  the basic scan-to-fill workflow. [Bitwarden's device login](https://bitwarden.com/help/log-in-with-device/)
  uses a comparison phrase and a recognized device. Keyguard should also work
  on a fresh installation of the extension.
- [1Password item sharing](https://support.1password.com/share-items/) and
  [Bitwarden Send](https://bitwarden.com/help/sharing/) share copies. A copy
  would work after the phone goes offline, but the recipient could keep every
  secret it received. A live session limits that exposure to approved uses.
  Treat a future offline transfer as a separate, explicit **send a copy** action.
- Keyguard's [linked devices](../../feature/p2p-sync/README.md) enroll a
  member, exchange a group bundle and synchronize records. A temporary
  recipient needs none of that authority. Leave the reserved vault sync scope,
  roster, account credentials and sync storage alone.

## Reusable foundation

The Kotlin Multiplatform module is `:feature:vault-sharing`, with `keyguard.compose-free`.
It is independent of `common`, browser APIs, Koin, sockets and vault models.
It owns the invitation codec, session state, request IDs, expiry, cancellation
and the rules for what a recipient can request. The extension uses `browser-fill/v1`.
The [app and website receivers](../../feature/vault-sharing/web-item-transfer.md) use
`web-item/v1`. Each profile has its own invitation, allowed messages and
consent screen.

| Owner                                           | Responsibility                                                                                                                                                           |
| ----------------------------------------------- | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------ |
| Sharing module                                  | Model the two roles, a verified channel, a grant, one pending request and terminal reasons. Reject unknown profiles, operations and out-of-order events.                 |
| Vault adapter in `common`                       | Resolve the local selection, check permissions, prompt, re-read the item and produce the smallest approved result. Bind the adapter to the current unlocked vault scope. |
| Browser profile in `:feature:browser-extension` | Define the page and field request and login response. Share the desktop login matcher in the app. Keep authorization separate.                                           |
| Transport adapters                              | Connect one requester and one owner through the relay. Share protocol fixtures between Kotlin and TypeScript. Keep session keys in memory.                               |

### The phone enforces the grant

- Resolve the selection once into local references keyed by account ID, item
  ID and revision. Start with one account and an optional item selection.
  A future folder or [filter](../../common/src/commonMain/kotlin/com/artemchep/keyguard/common/model/DFilter.kt)
  picker can produce the same set. The receiver never submits filters or stable IDs.
  New items cannot enter an existing grant. Adding items or time requires
  fresh consent.
- Bind the set, allowed operations, expiry and use limit to this channel and
  vault session. Report only the allowed action and remaining lifetime when
  granting access. No bearer token, vault index, account list or vault
  decryption key leaves the owner.
- Before matching, intersect that set with current permissions. Recheck after
  approval and immediately before sending. Drop changed, hidden, archived,
  deleted or newly restricted items. End on account removal, hiding or vault
  replacement. Serialize revocation with final authorization and consume a
  one-use grant before writing. A lost response never triggers a resend.
- A future device-to-device client can reuse selection, verification,
  cancellation and expiry with a different operation. Keep the browser's URL
  rules and field types out of the shared state machine. Defer a general
  query language, persistent recipients and offline delivery.

## Connection and trust

1. **Invite.** Generate a fresh key pair and random 32-byte secret per attempt.
   Use a distinct, versioned QR format with the purpose, receiver public key,
   secret, relay identifier and short expiry. Derive the room ID from the
   secret with a dedicated sharing label. Send the resulting ID to the relay
   and keep the secret on the two endpoints. Use the built-in secure relay in
   v1. Reject arbitrary endpoints, expired invitations, unknown versions,
   `KGP:` and `FIDO:/` codes.
   Never put invite bytes in a URL, logs, analytics or persisted screen state.
2. **Meet.** The extension joins an empty room at
   `wss://relay.keyguard.dev/v1/ws` before displaying the QR. The phone uses
   a dedicated connection, separate from sync. Require `room-forward` and
   unicast to one peer. Treat peer IDs as routing information only. Abort on
   extra peers, peer replacement or failed negotiation. Consume the invitation
   on the first attempt. Generating a new code destroys the previous keys and
   leaves the room.
3. **Verify.** Start with Keyguard's existing Noise `XXhfs+psk3` pattern.
   The scanning phone initiates and pins the extension's one-time key before
   sending its third message. Bind version, roles, profile, suite and invitation
   context to a separate prologue. Require encrypted key confirmation and adapt
   the [enrollment comparison](../../feature/p2p-sync/README.md#enrollment)
   with distinct commitment and verification labels. Verify the typed digits
   locally. Grant nothing until both sides confirm and the owner approves.
   End setup if no grant is approved within two minutes of showing the QR.
4. **Use.** The first encrypted fill request opens the grant review. Only
   approval can create a grant and release a result. Allow a single pending
   prompt, fresh request IDs, cancellation, authenticated heartbeats and an end
   notice. Limit each prompt to 60 seconds or the remaining session lifetime,
   whichever is shorter. Rate-limit prompts. Give the browser the same
   unavailable result for an empty match or refusal. Keep detailed reasons on
   the phone. End on initial denial or after one fill unless the user chose a
   timed grant.
5. **End.** Invalidate locally first. Cancel pending decisions, discard late
   results, close the socket and crypto handles, and clear sensitive buffers
   where possible. A final encrypted notice is best effort. End on explicit
   stop, expiry, vault lock, lost peer heartbeat, disconnect, extension
   restart or update. Leaving the screen or backgrounding the app also ends
   the session unless Android has confirmed foreground service startup. Require a
   fresh scan after termination. Enforce fixed deadlines locally on both
   devices with elapsed time, including across sleep. Traffic cannot extend them.

On Android, the unlocked vault owns at most one live browser session, shared
between browser fill and Send to another device. After code confirmation and before sending
`ready`, both try to start a `dataSync` foreground service. The notification
shows time remaining and when a fill needs review. For Send to another device, it switches
to transfer progress after **Send once**. Every fill and transfer still
requires approval in Keyguard. Stop or dismiss the notification
to end sharing. The service never extends the vault lock timer. Service loss,
task removal or process death ends sharing. No session is persisted or restarted.

### The main security decision

[FIDO hybrid transport, section 11.5](https://fidoalliance.org/specs/fido-v2.2-ps-20250714/fido-client-to-authenticator-protocol-v2.2-ps-20250714.html)
uses Bluetooth to check proximity. A passkey sign-in returns a
[one-time signature](https://developers.google.com/identity/passkeys/use-cases).
Here a malicious requester could display its own valid QR on a fake page,
claim a legitimate origin and receive a reusable password if the user approves.
Encryption and matching digits cannot establish proximity, verify the installed
extension or prove which page a remote browser has open.

Use an extension-only, non-embeddable QR page, live scanning, explicit
per-release approval and a warning to check the browser toolbar and address
bar. Treat the browser name and destination as claims on the phone. Before
enabling unpaired access for release, review forwarded QR codes and
misleading prompts under [RFC 10027](https://www.rfc-editor.org/rfc/rfc10027.html#section-6.1).
Test a proximity check where feasible. [Web Bluetooth](https://developer.mozilla.org/en-US/docs/Web/API/Web_Bluetooth_API)
has limited browser support and is unavailable in workers. If review requires
proximity or a previously verified recipient, enforce that requirement and
withhold the unpaired flow on unsupported platforms. A future truly remote
use case needs its own recipient verification policy.

## Browser fill v1 wire format

- The default canonical ASCII QR string is
  `KGS1:B1:<expires>:<receiver>:<secret>`. B1 fixes the profile and
  Keyguard relay. Expiry is a 13-digit Unix timestamp in milliseconds, at most
  120 seconds ahead. Receiver is the one-time X25519 public key. Secret is
  the pre-shared key. Both are 32 bytes in padded standard Base64.
  The [shared session protocol](../../feature/vault-sharing/protocol/README.md)
  defines an optional bounded QR extension suffix and binds it to the prologue.
- Room is lowercase hex of HMAC-SHA256 keyed by the secret over the UTF-8
  string `keyguard-share-room/v1`. The [relay](../../server/relay/README.md#protocol)
  must support room forwarding and 16,433 bytes per message. Each unicast
  carries a single record of at most 16,384 bytes including any Noise tag.
  Handshake and transport use separate instances from desktop and sync.
- The phone sends the byte `04`, followed by the first Noise message.
  Use XXhfs+psk3 with empty handshake payloads and the UTF-8 prologue
  `keyguard-share/browser-fill/v1/4/phone-initiator/<expires>/<room>`.
  Pin the QR public key before the third message.
- All following records are encrypted. The browser sends the 32-byte
  commitment, the phone sends its 32-byte nonce, and the browser reveals
  its own 32-byte nonce. Use the [desktop comparison algorithm](README.md)
  with commit label `keyguard-share-commit/v1` followed by LF, and HKDF
  label `keyguard-share-sas/v1`. After the reveal, exchange encrypted
  `hello` and `hello_ack` for B1 as described in the shared session protocol.
  The six digits stay out of the channel.
  The browser checks them locally, then sends the JSON command `verified`. The phone sends
  `ready` after confirmation. From the code step, the browser sends `ping`
  every ten seconds and expects `pong`. End after 30 seconds of silence.
  The browser sends `end` on close when possible. Disconnect ends both sides.
- Send one UTF-8 JSON object per operation. IDs start at 1 and increase by
  one. Only one request may be pending. Allow two seconds between requests.
  An example request and response follow.

```json
{
  "type": "fill",
  "id": 1,
  "url": "https://payroll.example/sign-in?work=1#user",
  "fields": ["username", "password"]
}
```

```json
{ "type": "fill_result", "id": 1, "remaining": 0, "values": { "username": "alice", "password": "synthetic" } }
```

Unrequested and unavailable values are null. Both null means unavailable.
Remaining time in milliseconds is zero for a terminal response. A positive
value cannot extend an existing grant. Each request requires explicit
approval on the unlocked phone, including during a timed grant.
If the chosen login has **Auth re-prompt** enabled, require a fresh
**Confirm access** step after each approval. The phone verifies the app
password or a configured unlock method such as biometrics locally.
Dismissing verification returns to review without extending the deadline
or releasing any values.

Only top-level login forms in ordinary HTTPS tabs are eligible. The
[shared protocol](../../feature/vault-sharing/protocol/README.md) requires
the full HTTPS page URL, including the path, query and fragment. Send it
only on an explicit fill. Never log or persist it. Derive the origin for
review from that URL. Treat the address as a claim by the browser.

Use the desktop login suggestions, last-use order,
URI match modes and account-specific equivalent domains. Suggestions based
on other signals require an unmatched-site warning. Apply the owner's
fill blocks, exclude hidden accounts, archived or deleted items, missing
collections and hidden passwords, and restrict timed requests to the
approved revisions before ranking. The list of logins eligible for a
timed grant is independent of the suggestion limit. Check the choice,
Auth re-prompt setting, permissions, blocks and URL match again after approval.

There is no search, automatic submission, clipboard write, passkey export,
OTP, follow-up fill, account credential transfer or sync enrollment.

## Testing

After [shared browser setup](../../browserShared/README.md#build), run
`pnpm --filter @keyguard/browser-shared test` to exercise the Wasm handshake in memory.
The optional interop test needs a local Rust relay. From the repository root, start
`RELAY_BIND=127.0.0.1:17400 cargo run --manifest-path server/relay/Cargo.toml`.
In another terminal run

```sh
KEYGUARD_TEST_RELAY_PORT=17400 ./gradlew :common:desktopTest --tests '*PhoneShareInteropTest'
```

The test passes a synthetic invitation and verification code through a
separate loopback control socket in place of the camera and keyboard.
The Kotlin owner and [fill client](../../browserShared/src/sharing/fill.ts) exchange a test login through the
relay. A second test checks that a five-minute grant excludes an unselected
login and that locking the vault cancels a pending approval. Neither test
needs production data or an account.

## Release checks

| Test                                                                                        | Acceptance criterion                                                                                                                                      |
| ------------------------------------------------------------------------------------------- | --------------------------------------------------------------------------------------------------------------------------------------------------------- |
| Fresh extension and no desktop app                                                          | One scan and approval fill one test login. Restarting needs a new scan.                                                                                   |
| Desktop personal account and phone work account, including duplicate logins                 | The chosen source alone receives the action. Ending phone access leaves desktop pins, run token and approvals intact.                                     |
| Subset of a Bitwarden or KeePass account                                                    | An unselected login, a later addition and an edited or removed item never appear or fill. No index, item count or account identifier crosses the channel. |
| Wrong code, copied or expired invite, third peer, tampered frame, replay or lost connection | A mismatch or invalid session ends without release. A copied genuine QR can still mislead a user. Evaluate that risk separately before rollout.           |
| Lock, revoke, expire, change permission, navigate or restart during a prompt                | No further authorized release or stale fill. Repeat with a delayed response and a missing end notice.                                                     |
| Normal browsing, updates and crash recovery                                                 | Zero sharing traffic before opt-in. No invitations, grants, secrets or site lists in extension storage, saved UI state, telemetry or logs.                |

Run this matrix with Android and iOS against Chromium, Firefox and Safari on
macOS. Include both development and release builds. Keep existing desktop tests
green. Check Wi-Fi, cellular networks and denied camera access on real devices.

Allow only the designated WSS host in [the extension CSP](../wxt.config.ts).
The relay observes IP addresses, random room and peer IDs, timing and sizes.
Keep [privacy disclosures](../../server/web/src/pages/privacy.md),
[setup docs](../../server/web/src/content/docs/browser-extension.md),
[Firefox review notes](../amo-metadata.json) and [Edge review notes](../edge-certification-notes.txt) in sync.
Review [Chrome disclosures](https://developer.chrome.com/docs/webstore/program-policies/disclosure-requirements)
and [Firefox data consent](https://extensionworkshop.com/documentation/develop/firefox-builtin-data-consent/).
Localize prompts through the base strings and extension allowlist.

**Next candidates** are a separately approved current one-time password and
an explicit second step for split login forms. Leave individual login suggestions
from the phone, custom relay configuration, pricing and other recipient types for separate
decisions. Existing cross-device passkeys continue through the browser's
native passkey flow.
