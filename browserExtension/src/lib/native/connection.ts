// The native messaging port to keyguard-browser-host, protocol/README.md §1.
// One port at a time for the background's lifetime, reconnected with backoff
// when it drops.
import { MAX_MESSAGE_SIZE } from "@keyguard/browser-shared/noise";
import {
  parseHostMessage,
  Reconnector,
  type BackoffDelays,
  type Disconnect,
  type Transport,
  type TransportListener,
} from "../transport/transport";
import { fromBase64, toBase64 } from "@keyguard/browser-shared/bytes";
import { errorDetail } from "../util/errorDetail";
import { isObject } from "../util/json";

/**
 * The native messaging host. The app registers one per channel, and each allows
 * only that channel's extension: release builds register
 * `com.artemchep.keyguard`, DEV builds `com.artemchep.keyguard.dev`. The Firefox
 * add-ons share one ID, so the name alone separates them. Development builds
 * (WXT's `development` mode, which also adds the public key in wxt.config.ts)
 * call the DEV host; store builds and tests call the release one.
 */
export const NATIVE_HOST_NAME =
  import.meta.env.MODE === "development" ? "com.artemchep.keyguard.dev" : "com.artemchep.keyguard";

/** The part of `runtime.Port` the connection uses. */
export interface NativePort {
  postMessage(message: unknown): void;
  disconnect(): void;
  onMessage: { addListener(callback: (message: unknown) => void): void };
  onDisconnect: { addListener(callback: (port: NativePort) => void): void };
  /** Firefox reports why a port closed here. */
  error?: { message?: string } | null;
}

export interface NativeConnectionOptions {
  connectNative(application: string): NativePort;
  /** Chromium's `runtime.lastError` message after a port closed. */
  lastError(): string | undefined;
  listener: TransportListener;
  initialBackoffMs?: number;
}

/** Native messaging reconnects after 1 s at first, backing off to a minute. */
const NATIVE_BACKOFF: Readonly<BackoffDelays> = { initialMs: 1_000, maxMs: 60_000 };

// Chromium: "Specified native messaging host not found." or "Access to the
// specified native messaging host is forbidden."; Firefox: "No such native
// application com.artemchep.keyguard".
const CONNECTOR_MISSING = /not found|forbidden|no such native application/i;

export class NativeConnection implements Transport {
  private port: NativePort | null = null;
  private readonly reconnector: Reconnector;

  constructor(private readonly options: NativeConnectionOptions) {
    this.reconnector = new Reconnector(() => this.connect(), {
      initialMs: options.initialBackoffMs ?? NATIVE_BACKOFF.initialMs,
      maxMs: NATIVE_BACKOFF.maxMs,
    });
  }

  /** Opens the port now, unless it's open. Later drops reconnect with backoff. */
  connect(): void {
    this.reconnector.start();
    if (this.port !== null) return;

    let port: NativePort;
    try {
      port = this.options.connectNative(NATIVE_HOST_NAME);
    } catch (error) {
      this.closed({ cause: "connector_missing", detail: `connectNative: ${errorDetail(error)}` });
      return;
    }
    this.port = port;
    port.onMessage.addListener((message) => {
      if (this.port === port) this.read(message);
    });
    port.onDisconnect.addListener((closed) => {
      // Reading lastError also keeps Chromium from logging it as unchecked.
      const message = closed.error?.message ?? this.options.lastError() ?? "";
      if (this.port !== port) return;
      this.port = null;
      this.closed({
        cause: CONNECTOR_MISSING.test(message) ? "connector_missing" : "closed",
        detail: nativeDisconnectDetail(message),
      });
    });
  }

  /**
   * Opens the port now if it dropped and waits for its backoff. Does nothing
   * while it's open, or once stopped.
   */
  reconnectNow(): void {
    if (this.reconnector.stopped || this.port !== null) return;
    this.connect();
  }

  /** Sends one Noise frame; dropped while the port is closed, as the host would. */
  send(frame: Uint8Array): void {
    this.port?.postMessage({ type: "noise", data: toBase64(frame) });
  }

  /** Ends the session by closing the port; a new one opens after the backoff. */
  restart(): void {
    const port = this.port;
    if (port === null) return;
    this.port = null;
    port.disconnect();
    this.closed({ cause: "closed" });
  }

  /** The session started: the next drop reconnects after the initial backoff. */
  resetBackoff(): void {
    this.reconnector.reset();
  }

  /** Closes the port and stops reconnecting. */
  stop(): void {
    this.reconnector.stop();
    const port = this.port;
    this.port = null;
    port?.disconnect();
  }

  private read(message: unknown) {
    const host = parseHostMessage(message);
    if (host !== undefined) {
      this.options.listener.status(host.status);
    } else if (isObject(message) && message.type === "noise") {
      const { data } = message;
      const frame = typeof data === "string" ? fromBase64(data) : null;
      if (frame === null || frame.length < 1 || frame.length > MAX_MESSAGE_SIZE) {
        this.restart();
        return;
      }
      this.options.listener.frame(frame);
    }
    // Other types are ignored.
  }

  private closed(reason: Disconnect) {
    this.options.listener.disconnected(reason);
    this.reconnector.schedule();
  }
}

// Browser messages may include the user's local installation path.
function nativeDisconnectDetail(message: string): string {
  if (/forbidden|denied/i.test(message)) return "connectNative: access denied";
  if (CONNECTOR_MISSING.test(message)) return "connectNative: host not found";
  if (/failed to start|failed to launch/i.test(message)) return "connectNative: launch failed";
  if (/exited/i.test(message)) return "connectNative: host exited";
  return "connectNative: port disconnected";
}
