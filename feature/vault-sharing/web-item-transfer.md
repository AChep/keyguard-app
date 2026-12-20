# Send selected item data to a web page

The [website receiver](../../server/web/receiver/main.ts) accepts a one-time copy
of selected fields and attachments over a live W1 session. The receiving
browser needs no Keyguard installation, account or extension.

Choose **Show QR code** on a computer you trust. Scan the invitation with
a compatible sender. Enter only the six digits shown on the phone and
confirm on the phone. The browser cannot browse the vault or request
additional data.

After receipt, the page masks each field and offers **Reveal**, **Copy** and
individual file downloads. **Clear now** or five minutes of elapsed time
clears the result. Clipboard copies and downloaded files can remain on the
computer. A new transfer requires a fresh invitation.

## Static delivery and trust

The [GitHub Pages workflow](../../.github/workflows/new_release_deploy_website.yml) serves the [receiver](../../server/web/src/pages/receive/index.astro) at `https://keyguard.dev/receive/`. Astro renders the page with the site header and homepage background. It copies the separately bundled receiver, QR encoder and Noise-only Wasm into the static site. Opening the page requires no camera, account or extension. The site host sees the asset requests. The tab connects to the relay on **Show QR code**. It sends handshake messages and receipts. Neither the QR nor the selected data appears in a URL or an HTTP upload to Pages.

The receiver reads only the website’s `theme` preference from local storage. It follows the system theme if the preference is missing, invalid or unavailable. It writes nothing to local or session storage and omits the main layout, analytics, third-party scripts and service workers. Its content security policy denies loads by default and permits local scripts, styles, fonts, images, Wasm compilation and a connection to the fixed relay. The page sets no-referrer and only enables setup in a secure top-level tab on the canonical origin or loopback for tests. It renders literal text and offers explicit binary downloads with sanitized names and short-lived blob URLs. Hidden tabs mask values. Clearing, expiry, navigation and history restoration release the view and revoke download URLs. A browser can delay timers or retain data in memory.

**Hosting tradeoff.** This route shares an origin with the rest of the site. The host, code delivery pipeline, any scripts able to access this page and the receiving computer must be trusted. Encryption protects the contents from the relay. It cannot protect against a replaced client. [GitHub cautions against sensitive transactions on Pages](https://docs.github.com/en/pages/getting-started-with-github-pages/github-pages-limits). The in-page framing check cannot provide the guarantees of [a frame-ancestors response header](https://developer.mozilla.org/en-US/docs/Web/HTTP/Reference/Headers/Content-Security-Policy/frame-ancestors). This setup also cannot impose per-route no-store or opener isolation headers. Revisit the hosting decision before wider release.

**Important limitation.** The code identifies a session. It cannot prove the website origin, the recipient's identity or physical proximity. [FIDO cross-device authentication](https://fidoalliance.org/passkeys-2/) also uses Bluetooth to check proximity. A copied QR or a malicious page can still mislead someone into sending real data. Only support a browser the sender can inspect. Do not label the site verified on the phone. Review that risk separately before public rollout.

## W1 protocol

[ShareChannel](../../browserShared/src/sharing/channel.ts) implements the
[shared session protocol](protocol/README.md). The invitation fixes W1.
The peers negotiate a session version, capabilities and limits within that
profile. See the [W1 messages](protocol/fixtures/W1.json) for examples.

- The default QR is `KGS1:W1:<expires>:<public key>:<secret>` with the timestamp and encodings defined by the shared protocol. The room label is `keyguard-web-room/v1`. The prologue is `keyguard-share/web-item/v1/4/phone-initiator/<expires>/<room>`. Verification uses `keyguard-web-commit/v1` followed by LF and `keyguard-web-sas/v1`.
- After the nonce reveal exchange encrypted JSON commands `hello` and `hello_ack`. Within the two-minute setup window the page sends `verified` after matching the digits. After local confirmation the phone replies `ready`. The user has three minutes to select, review and authenticate. The phone sends `preparing` and starts a separate three-minute preparation and transfer period. Heartbeats use encrypted `ping` and `pong` with a 30-second idle limit.
- `transfer_start` declares the UTF-8 JSON manifest length in `manifestBytes`. The manifest contains ordered `fields` with `label` and `value`, and ordered `files` with `name`, plaintext `size` and lowercase hex `sha256`. The negotiated limits cannot exceed 512 fields, 256 KiB for the manifest, five attachments and 10 MiB of combined file data. At least one field or file is required.
- Each encrypted binary record carries a one-byte ordinal, a three-byte big-endian offset and up to 15 KiB of data. Ordinal zero carries the manifest. Ordinals one through five carry files in order. Each chunk fills the available payload unless it ends that part. Empty files have no chunks. The receiver checks each digest, including those of empty files. After every four chunks or at the end of a nonempty part, the page sends `ack` with the cumulative manifest and file byte count in `bytes`. Writes respect the relay's advertised pace.
- [WebReceiver](../../browserShared/src/sharing/receive.ts) accepts `finish` only after validating the entire selection. It replies `received`, ends the session and displays the item. Invalid state, extra peers, disconnection or timeout end the session. There is no browsing, fetch, retry, mailbox or resume operation. The browser may retain bytes it has received even if the phone never gets a receipt.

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
