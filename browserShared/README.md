# Keyguard shared browser code

The [extension](../browserExtension/BUILDING.md) and the [website](../server/web/CONTRIBUTING.md) import TypeScript from `@keyguard/browser-shared`. The [pnpm workspace](../pnpm-workspace.yaml) resolves it locally. Each application builds its own bundle. The package is private and has no publishing step.

## Build

Install the [toolchain prerequisites](../browserExtension/BUILDING.md#prerequisites), including cargo-about. Run these commands from the repository root to build the website and its dependencies.

```sh
(cd util/crypto && rustup target add wasm32-unknown-emscripten)
./gradlew :util:crypto:buildNativeCryptoWasmNoise
pnpm --filter 'keyguard-web...' install --frozen-lockfile
pnpm --filter @keyguard/browser-shared generate
pnpm --dir server/web build
```

The trailing dots in the filter include the website's workspace dependencies. The [receiver build](../server/web/scripts/build-receiver.mjs) writes `client.js`, split chunks, `keyguard_crypto.wasm` and `licenses.txt` to `server/web/public/receive/assets/`. Astro copies that directory into the static site. The website build requires no WXT installation or app translations.

For the extension, follow the [extension build instructions](../browserExtension/BUILDING.md#build). To work on both applications, build the Wasm package first, then run `pnpm install --frozen-lockfile` at the root and `pnpm --dir browserExtension generate`. This also generates the shared files.

The [CI setup action](../.github/actions/setup_browser_shared/action.yml) builds the Wasm package with Noise and browser identity, installs the chosen application and generates [protobuf bindings](buf.gen.yaml) and [Rust license notices](scripts/rust-licenses.ts). Regenerate after changes to the schema, Wasm or Rust license inputs. For TypeScript changes, rebuild the affected applications. Keep generated files out of Git.

## Public API

Import the [public entry points](package.json) needed by the host. Importing a module opens no connection.

- [`/receive`](src/sharing/receive.ts) implements [one-time item transfers (W1)](../feature/vault-sharing/web-item-transfer.md). `WebReceiver` validates the manifest and attachments, reports progress and acknowledges receipt. The [website](../server/web/receiver/main.ts) displays and masks fields, handles copying and downloads, and clears the result.
- [`/fill`](src/sharing/fill.ts) implements temporary login requests (B1). `PhoneSession` handles requests, review deadlines and grant expiry. On explicit fill, pass the full top-level HTTPS address to `request()`. The host checks the document and exact address again before filling and calls `delivered()` when the local attempt finishes. That call sends no delivery receipt. Timed grants allow another request two seconds after the last reply.
- [`/qr`](src/qr.ts) creates the invitation matrix. The host draws and clears the canvas.
- [`/wasm`](src/crypto/wasm.ts) loads the Noise client once per JavaScript realm and permits a retry after initialization fails. The extension supplies its [Safari loading fallback](../browserExtension/src/lib/crypto/wasm.ts).
- [`/noise`](src/crypto/noise.ts), [`/pairing`](src/crypto/pairing.ts) and [`/bytes`](src/bytes.ts) also support the desktop connector.

Both profiles use the internal [share channel](src/sharing/channel.ts) for the invitation, handshake, ordered messages and session lifetime. The host supplies the WebSocket factory, relay address and lifecycle callbacks. The [session protocol](../feature/vault-sharing/protocol/README.md) fixes the profile at invitation time and negotiates the version, capabilities and W1 limits before verification.

The [boundary tests](tests/boundaries.test.ts) check imports. The [bundle plugin](scripts/bundle-policy.ts) checks the packages each application ships. Keep browser permissions, tab selection and UI in the host.

## Verification

After setup, run these checks in `browserShared/`.

```sh
pnpm typecheck
pnpm lint
pnpm format:check
pnpm test
```

The tests use the [desktop protocol vectors](tests/support/vectors.ts) and replay the [sharing fixtures and compatibility snapshots](../feature/vault-sharing/protocol/README.md#evolution-and-tests). The two interop suites require a separate test driver and skip by default. Use synthetic data only.

Run the [receiver tests](../feature/vault-sharing/web-item-transfer.md#local-tests) for website changes and the [extension checks](../browserExtension/BUILDING.md#checks) for desktop integration changes.
