// The background's two transports, and the one it connects over: the user's
// option picks it, and may change it before the background starts. Safari has
// WebSocket only: its app extension can't reach the agent's socket.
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
  /** Connects over WebSocket whatever the option says, as on Safari. */
  webSocketOnly?: boolean;
  /** Gets the events of both transports. */
  listener: TransportListener;
  /** For tests: the first reconnect's wait of both transports. */
  initialBackoffMs?: number;
}

export class TransportSwitch {
  private readonly transports: Readonly<Record<TransportKind, Transport>>;
  private selected: TransportKind;
  private started = false;
  /** The transport [select] picked before [start]: newer than the one [start] gets. */
  private chosen: TransportKind | null = null;
  private readonly webSocketOnly: boolean;

  constructor(options: TransportSwitchOptions) {
    this.webSocketOnly = options.webSocketOnly === true;
    // Until [start]: so an early `current` is never native messaging on Safari.
    this.selected = this.allowed("native");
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
    this.selected = this.allowed(this.chosen ?? initial);
    this.chosen = null;
    this.started = true;
    this.current.connect();
  }

  /**
   * Switches to [wanted]: the current transport stops. Returns whether it
   * switched; the caller then connects [current]. Before [start], only picks
   * the transport it connects over.
   */
  select(wanted: TransportKind): boolean {
    const kind = this.allowed(wanted);
    if (!this.started) {
      this.chosen = kind;
      return false;
    }
    if (kind === this.selected) return false;
    this.current.stop();
    this.selected = kind;
    return true;
  }

  private allowed(kind: TransportKind): TransportKind {
    return this.webSocketOnly ? "websocket" : kind;
  }

  /** Sends a frame of a session over [kind], dropped unless it's open. */
  send(kind: TransportKind, frame: Uint8Array): void {
    this.transports[kind].send(frame);
  }
}
