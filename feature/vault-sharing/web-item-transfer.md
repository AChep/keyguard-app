# Send selected item data to another device

**Send to another device** lets you send a one-time copy of selected fields
and attachments from Keyguard on Android or iOS to the
[website receiver](../../server/web/receiver/main.ts) or another unlocked
Keyguard app. Both devices need to be online. The receiver cannot browse
the vault or request more data.

For example, I open my passport item on my phone and send its number, expiry date and a scan to my laptop. The title, date of birth, notes, national ID and other attachments stay on the phone. I can also send only the scan.

## What the user does

1. Display a two-minute invitation on the receiving device.
   - In Keyguard on Android, iOS, macOS or desktop, unlock the vault and choose **Vault → More → Receive from another device**. Receiving requires no camera.
   - In a browser, check `https://keyguard.dev/receive/` in the address bar and choose **Show QR code**. The page needs no app, extension or account.
2. On the sending phone, choose **Vault → More → Send to another device** or **Scan QR code**. Scan the code directly from the other device. Never scan a forwarded code. Check the receiving app or website before continuing. Enter the six digits from the phone on the receiving device, then confirm on the phone.
3. On the phone, choose one item. If the item has **Auth re-prompt** enabled, confirm access in a separate step with the app password or configured biometrics before showing its fields. This does not authorize sending. Select individual fields and attachments. Start empty. Show outgoing labels, value previews, filenames, reported sizes and a selection count. Mask sensitive previews. Any one field or file suffices. The receiver waits without learning what the user browses or selects.
4. Review the selection and press **Send once** on the phone. Show preparation and transfer progress with **Cancel** on both devices. A failed file stops the transfer. Changing the selection requires fresh approval.
5. Once the entire transfer is verified, the connection closes. Reveal or copy individual fields and save files one at a time. Choose **Clear** in the app or **Clear now** on the website to remove the temporary copy. The app also clears it when you leave the screen or lock the vault. The website clears it after five minutes. Clipboard copies and saved files can remain. A new transfer requires a new QR code.

The [native receiver](../../common/src/commonMain/kotlin/com/artemchep/keyguard/common/service/browser/ItemReceive.kt) keeps the temporary result in memory. It masks revealed fields when the window loses focus. Closing the screen or sending the mobile app to the background while waiting or transferring cancels the session. **Retry** starts from a fresh invitation.

Saving a file uses a sanitized filename and the system file picker. On desktop the file writer can use a temporary file in the chosen directory before replacing the destination. An interrupted export can leave that file behind.

With write access, choose **Save to vault** to review a new item. Choose its account and folder, edit the fields or remove attachments, then select **Save**. Cancel returns to the temporary result. Neither the result nor the review has a time limit in the app. Locking the vault closes the review. Keyguard keeps no recoverable draft. Only **Save** passes the remaining files from memory to the destination’s encrypted storage. Keyguard prefixes reserved custom field names with `# ` to keep them separate from built-in fields such as KeePass notes.

When both apps support `typed_fields`, the [sender](../../common/src/commonMain/kotlin/com/artemchep/keyguard/common/service/browser/WebCatalog.kt) can identify selected fields by kind. The [editor](../../common/src/commonMain/kotlin/com/artemchep/keyguard/feature/home/vault/add/ReceivedVaultItem.kt) recognizes login, card, identity, bank account, driver’s license and passport fields. Received login URLs start with matching set to **Never**. A selection with no type-specific fields becomes a secure note. A shared title or notes can still fill the corresponding controls. Older senders, conflicting types and duplicate single-value fields produce a secure note with concealed custom fields. Unsupported fields stay concealed, in order, including repeated labels. Keyguard never guesses from a translated label.

On the sending phone, **Back** from review restores the selected fields and files. Go back again to choose another item. Keyguard keeps the search and scroll position, clears the selection and forgets the previous item's unlock. The three-minute selection timer keeps running. Only **Send once** approves the current selection.

**Starting from an item** skips the picker. Select fields and files, then choose **Connect device**. Until you scan, you can go back to edit without a timer. Once connected, you can still go back from review to edit the selection for that item without scanning again.

The phone reports **Item delivered**, **Canceled** or **Delivery unconfirmed**. After a receipt, the phone shows field and attachment counts and the size of the manifest plus file contents. This screen closes after ten seconds or when you tap **Done**. A lost receipt never triggers a resend. Expiry stops future sends. A receiver can keep any bytes it already has, including clipboard copies and downloads.

## Static delivery and trust

The [GitHub Pages workflow](../../.github/workflows/new_release_deploy_website.yml) serves the [receiver](../../server/web/src/pages/receive/index.astro) at `https://keyguard.dev/receive/`. Astro renders the page with the site header and homepage background. It copies the separately bundled receiver, QR encoder and Noise-only Wasm into the static site. Opening the page requires no camera, account or extension. The site host sees the asset requests. The tab connects to the relay on **Show QR code**. It sends handshake messages and receipts. Neither the QR nor the selected data appears in a URL or an HTTP upload to Pages.

The receiver reads only the website’s `theme` preference from local storage. It follows the system theme if the preference is missing, invalid or unavailable. It writes nothing to local or session storage and omits the main layout, analytics, third-party scripts and service workers. Its content security policy denies loads by default and permits local scripts, styles, fonts, images, Wasm compilation and a connection to the fixed relay. The page sets no-referrer and only enables setup in a secure top-level tab on the canonical origin or loopback for tests. It renders literal text and offers explicit binary downloads with sanitized names and short-lived blob URLs. Hidden tabs mask values. Clearing, expiry, navigation and history restoration release the view and revoke download URLs. A browser can delay timers or retain data in memory.

**Hosting tradeoff.** This route shares an origin with the rest of the site. The host, code delivery pipeline, any scripts able to access this page and the receiving computer must be trusted. Encryption protects the contents from the relay. It cannot protect against a replaced client. [GitHub cautions against sensitive transactions on Pages](https://docs.github.com/en/pages/getting-started-with-github-pages/github-pages-limits). The in-page framing check cannot provide the guarantees of [a frame-ancestors response header](https://developer.mozilla.org/en-US/docs/Web/HTTP/Reference/Headers/Content-Security-Policy/frame-ancestors). This setup also cannot impose per-route no-store or opener isolation headers. Revisit the hosting decision before wider release.

**Important limitation.** The code identifies a session. It cannot prove the website origin, the recipient's identity or physical proximity. [FIDO cross-device authentication](https://fidoalliance.org/passkeys-2/) also uses Bluetooth to check proximity. A copied QR or a malicious page can still mislead someone into sending real data. The sender must be able to inspect the receiving app or browser. Any W1 peer can claim support for `typed_fields`. Review that risk separately before public rollout.

## Selection and authorization

Build a local field catalog from [DSecret](../../common/src/commonMain/kotlin/com/artemchep/keyguard/common/model/DSecret.kt). Keep the item reference, revision and field selectors on the phone. Project selected values into a new transfer object using an explicit allowlist. Never serialize an item, export archive or screen model.

| Source | Individually selectable in the first version |
| --- | --- |
| All recognized types | Title, notes, each stored URI and each text, concealed or Boolean custom field. Each eligible attachment is independent. |
| Login and secure note | Username and password for logins. The note body is a separate choice. |
| Card, bank account, identity, driver's license and passport | Each stored component, including individual address lines, identifiers, dates, PIN and security code when permitted. |
| SSH and GPG keys | Public key, fingerprint and public certificate where available. |
| Environment | Each literal name and value pair. Skip unset, unsupported and referenced variables. |

- Treat names, labels and filenames as disclosures. Show them before approval. A negotiated field kind describes only the selected value. Sharing a file alone reveals no item type or title. Preserve duplicate custom labels using local indices bound to this revision. Reject stale or ambiguous selectors.
- Omit linked fields. Select an underlying value directly when available. Never resolve placeholders, [environment references](../environments/src/commonMain/kotlin/com/artemchep/keyguard/feature/environments/EnvironmentDefinition.kt), or links into other items. Display stored text literally. Exclude internal IDs, history, account metadata, keys used by the vault, passkey material, OTP seeds and SSH/GPG private keys. A current OTP or private key export would need separate explicit design. Arbitrary notes and files can still contain secrets.
- Reuse the visibility and collection checks in [PhoneShareVault](../../common/src/commonMain/kotlin/com/artemchep/keyguard/common/service/browser/PhoneShareVault.kt). Fail closed on unknown types, hidden accounts, missing collections, hidden passwords, deleted or archived items. Honor Auth re-prompt before revealing protected content. Each send needs explicit approval on the phone. The final review does not ask for the app password.
- Bind approval to the active vault session, channel, item revision, exact selected fields and files. Recheck the selection and Auth re-prompt setting after approval and again after preparing files. Abort on changes. Observe lock, account and permission changes and cancel the writer on revocation. Keep secrets out of saved state, diagnostics and clipboard automation.

On Android, after code confirmation and before sending `ready`, Keyguard tries to start the same foreground service as browser fill. The notification shows the time left to choose. Tap it to return or choose **Stop** to cancel. Switching apps keeps the connection open only while the service runs. Stay in Keyguard on iOS and when Android notifications or foreground startup are blocked.

Only **Send once** starts preparation and transfer progress. Both apps keep the display awake while the transfer screen is visible, including while waiting for the receipt. When the Android service is running, **Continue in background** closes the transfer screen. The notification stays until the session ends. Locking the vault always stops the transfer. If data was sent without a receipt, delivery remains unconfirmed. Keyguard never retries automatically.

## W1 protocol

[ShareChannel](../../browserShared/src/sharing/channel.ts) and the [native receiver channel](../../common/src/commonMain/kotlin/com/artemchep/keyguard/common/service/browser/ItemReceiveChannel.kt) implement the
[shared session protocol](protocol/README.md). The invitation fixes W1.
The peers negotiate a session version, capabilities and limits within that
profile. See the [W1 messages](protocol/fixtures/W1.json) for examples.

- The default QR is `KGS1:W1:<expires>:<public key>:<secret>` with the timestamp and encodings defined by the shared protocol. The room label is `keyguard-web-room/v1`. The prologue is `keyguard-share/web-item/v1/4/phone-initiator/<expires>/<room>`. Verification uses `keyguard-web-commit/v1` followed by LF and `keyguard-web-sas/v1`.
- After the nonce reveal exchange encrypted JSON commands `hello` and `hello_ack`. Within the two-minute setup window the receiver sends `verified` after matching the digits. After local confirmation the phone replies `ready`. The user has three minutes to select, review and approve. The phone sends `preparing` and starts a separate three-minute preparation and transfer period. Heartbeats use encrypted `ping` and `pong` with a 30-second idle limit.
- `transfer_start` declares the UTF-8 JSON manifest length in `manifestBytes`. The manifest contains ordered `fields` with `label` and `value`, and ordered `files` with `name`, plaintext `size` and lowercase hex `sha256`. The negotiated limits cannot exceed 512 fields, 256 KiB for the manifest, five attachments and 10 MiB of combined file data. At least one field or file is required.
- Only after both peers agree to `typed_fields` may a field include `kind`. Each name is a fixed wire identifier. For example, `login.username` identifies a login even if the sender calls the field “Benutzername”. `title` and `notes` apply to any type. `login.uri`, `custom.text`, `custom.hidden` and `custom.boolean` can repeat. Values without an editor control, including card start dates, travel without a hint and become concealed custom fields. The website continues to receive just `label` and `value`.
- Each encrypted binary record carries a one-byte ordinal, a three-byte big-endian offset and up to 15 KiB of data. Ordinal zero carries the manifest. Ordinals one through five carry files in order. Each chunk fills the available payload unless it ends that part. Empty files have no chunks. The receiver checks each digest, including those of empty files. After every four chunks or at the end of a nonempty part, the receiver sends `ack` with the cumulative manifest and file byte count in `bytes`. Writes respect the relay's advertised pace.
- [WebReceiver](../../browserShared/src/sharing/receive.ts) and [IncomingItem](src/commonMain/kotlin/com/artemchep/keyguard/feature/sharing/IncomingItem.kt) accept `finish` only after validating the entire selection. The receiver replies `received`, ends the session and displays the item. Invalid state, extra peers, disconnection or timeout end the session. There is no browsing, fetch, retry, mailbox or resume operation. The receiver may retain bytes it has received even if the phone never gets a receipt.

## Native sender

[ShareInvite](src/commonMain/kotlin/com/artemchep/keyguard/feature/sharing/ShareInvite.kt), [PhoneShareChannel](../../common/src/commonMain/kotlin/com/artemchep/keyguard/common/service/browser/PhoneShareChannel.kt) and [ShareChannel](../../browserShared/src/sharing/channel.ts) implement the connection shared with [B1](../../browserExtension/protocol/temporary-vault-access.md#browser-fill-v1-wire-format). Both use the existing room-forward service at `wss://relay.keyguard.dev/v1/ws`, an ephemeral Noise XXhfs+psk3 connection, a pinned receiver key and a six-digit check. Each scanner requires the correct profile. The [shared session protocol](protocol/README.md) negotiates the session version, capabilities and limits within W1. It never negotiates between profiles.

- [WebShareVault](../../common/src/commonMain/kotlin/com/artemchep/keyguard/common/service/browser/WebShareVault.kt) reads only approved synced files via [PrepareAttachmentContent](../../common/src/commonMain/kotlin/com/artemchep/keyguard/common/usecase/PrepareAttachmentContent.kt). Pending local uploads are excluded. The phone checks each verified snapshot against the remaining byte budget. Each snapshot keeps at most 64 KiB of plaintext in memory and spills larger files to encrypted temporary storage. The phone hashes one snapshot at a time for the manifest, rechecks the selection, then reopens each nonempty snapshot to stream it. It releases the file after its last acknowledgement and closes all remaining snapshots on exit. A failed preparation aborts the whole selection before `transfer_start`.
- [WebTransfer](src/commonMain/kotlin/com/artemchep/keyguard/feature/sharing/WebTransfer.kt) consumes approval before the first write.

## Local tests

Follow the [shared browser setup](../../browserShared/README.md#build).
From the repository root, run the [receiver tests](../../server/web/test/browser/receive.spec.ts).

```sh
pnpm --dir server/web exec playwright install chromium firefox webkit
pnpm --dir server/web test:browser test/browser/receive.spec.ts
```

These tests use a simulated relay to check connection timing, cancellation,
expiry and framing. The [shared tests](../../browserShared/README.md#verification)
cover protocol negotiation, chunk ordering, digests and receipts.

## Native interop tests

Follow the [shared browser setup](../../browserShared/README.md#build). For the optional UI test, run `pnpm build` and `pnpm exec playwright install chromium` in `server/web`. The [browser driver](../../server/web/test/webInterop.ts) uses the finished site in `dist/receive/`. From the repository root start a test relay in a separate terminal.

```sh
RELAY_BIND=127.0.0.1:17400 cargo run --manifest-path server/relay/Cargo.toml
```

The first command exercises both profiles. The second scans a screenshot of the built page's QR using Keyguard's JVM barcode reader. It verifies the field and downloaded bytes in Chromium before clearing the page. Use `firefox` or `webkit` instead of `chromium` in both the Playwright install command and the environment variable to exercise those engines.

```sh
KEYGUARD_TEST_RELAY_PORT=17400 ./gradlew :common:desktopTest --tests '*ShareInteropTest'
KEYGUARD_TEST_RECEIVER_UI=chromium KEYGUARD_TEST_RELAY_PORT=17400 ./gradlew :common:desktopTest --tests '*WebShareInteropTest'
```

## Release checks

| Release check | Required evidence |
| --- | --- |
| Profile isolation | Existing B1 fixtures and unpaired and paired fills remain green. Cross-profile codes, wrong digits, expired invitations, another peer and replays fail before disclosure. |
| Selection | For every item type, seed unique values for omitted fields and assert their absence in the decrypted payload. Include duplicate names, linked fields, changed revisions, restrictions, and file-only transfers. |
| End to end | Run the [local interop harness](../../common/src/desktopTest/kotlin/com/artemchep/keyguard/common/service/browser/WebShareInteropTest.kt) with the app and web receivers and the unmodified Rust relay. Check byte equality across a chunk boundary, empty and multiple files, exact limits, corrupted sources, slow consumers, lock mid-read, cancel and lost receipt. |
| Save to vault | Check that only an explicit save creates a new item. Verify selected fields, edited names and attachment contents, older senders, cancellation, write access and lock during review. Keep a review open for more than five minutes with the vault unlocked and confirm it still saves. |
| Browser and deployment | Playwright on Chromium, Firefox and WebKit. Check hostile labels and files, framing, reload, Back, expiry, headers, storage, logs and network destinations. Verify actual QR scans with Android and iOS over separate networks, including Safari downloads. |

Before enabling sending for release, review forwarded QR scenarios, receiver publishing permissions, relay bandwidth and abuse limits. Update setup and privacy disclosures at rollout. The web host sees page requests, and the relay sees IP addresses, room and peer IDs, timing and sizes. Neither needs a vault database or a file retrieval endpoint.
