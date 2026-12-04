// The background's two transports, and the one it connects over: the user's
// option picks it, and may change it before the background starts.
import { NativeConnection, type NativePort } from "../native/connection";
import { webSocketUrl } from "./endpoint";
import type { Transport, TransportKind, TransportListener } from "./transport";
import { WebSocketConnection, type WebSocketLike } from "./webSocket";

export interface TransportSwitchOptions {
  connectNative(application: string): NativePort;
  lastError(): string | undefined;
  /** Opens a WebSocket, as `new WebSocket(url)`. */
  openWebSocket(url: string): WebSocketLike;
  /** Keeps the background alive while a WebSocket is open, see WebSocketConnectionOptions.keepAlive. */
  keepAlive?(): void;
  /** Gets the events of both transports. */
  listener: TransportListener;
  /** For tests: the first reconnect's wait of both transports. */
  initialBackoffMs?: number;
}

export class TransportSwitch {
  private readonly transports: Readonly<Record<TransportKind, Transport>>;
  private selected: TransportKind = "native";
  private started = false;
  /** The transport [select] picked before [start]: newer than the one [start] gets. */
  private chosen: TransportKind | null = null;

  constructor(options: TransportSwitchOptions) {
    const backoff = options.initialBackoffMs !== undefined ? { initialBackoffMs: options.initialBackoffMs } : {};
    // Both report to the listener: a stopped transport passes on no late
    // events, so only the current one's reach it.
    this.transports = {
      native: new NativeConnection({
        connectNative: options.connectNative,
        lastError: options.lastError,
        listener: options.listener,
        ...backoff,
      }),
      websocket: new WebSocketConnection({
        url: webSocketUrl(import.meta.env.MODE),
        open: options.openWebSocket,
        ...(options.keepAlive !== undefined ? { keepAlive: options.keepAlive } : {}),
        listener: options.listener,
        ...backoff,
      }),
    };
  }

  /** The transport of new sessions. */
  get kind(): TransportKind {
    return this.selected;
  }

  /** The transport of [kind]. */
  get current(): Transport {
    return this.transports[this.selected];
  }

  /** Connects over the transport [select] picked before, or else [initial]. */
  start(initial: TransportKind): void {
    this.selected = this.chosen ?? initial;
    this.chosen = null;
    this.started = true;
    this.current.connect();
  }

  /**
   * Switches to [kind]: the current transport stops. Returns whether it
   * switched; the caller then connects [current]. Before [start], only picks
   * the transport it connects over.
   */
  select(kind: TransportKind): boolean {
    if (!this.started) {
      this.chosen = kind;
      return false;
    }
    if (kind === this.selected) return false;
    this.current.stop();
    this.selected = kind;
    return true;
  }

  /** Sends a frame of a session over [kind], dropped unless it's open. */
  send(kind: TransportKind, frame: Uint8Array): void {
    this.transports[kind].send(frame);
  }
}
