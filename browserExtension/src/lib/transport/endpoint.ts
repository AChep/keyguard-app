// The address of the WebSocket transport, protocol/README.md §1.2, and its
// pairing window, §8. No browser imports: wxt.config.ts reads it for the CSP.

/**
 * The agent's port per channel. Development builds (WXT's `development` mode)
 * reach the DEV app, as they call the DEV native host (NATIVE_HOST_NAME in
 * ../native/connection.ts); other builds reach the release app.
 */
export const WEBSOCKET_PORTS = { release: 27584, dev: 27585 } as const;

/** The only remote WebSocket origin. A phone session starts on an explicit user action. */
export const PHONE_RELAY_ORIGIN = "wss://relay.keyguard.dev";

function webSocketPort(mode: string): number {
  return mode === "development" ? WEBSOCKET_PORTS.dev : WEBSOCKET_PORTS.release;
}

/** The source the CSP's `connect-src` allows for the build of [mode]: this channel's port only. */
export function webSocketCspSource(mode: string): string {
  return `ws://127.0.0.1:${webSocketPort(mode)}`;
}

/** The URL the extension dials in [mode]. Never `localhost`. */
export function webSocketUrl(mode: string): string {
  return `${webSocketCspSource(mode)}/v1`;
}

/**
 * How long the app accepts a WebSocket `pair_commit` after the user chooses
 * "Pair over WebSocket" there (protocol §8), as the app's
 * BrowserProtocol.WEBSOCKET_PAIRING_WINDOW_MS.
 */
export const WEBSOCKET_PAIRING_WINDOW_MINUTES = 5;
