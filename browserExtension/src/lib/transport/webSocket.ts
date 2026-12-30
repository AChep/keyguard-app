// The WebSocket to the CLI agent, protocol/README.md §1.2: binary messages
// carry Noise frames, text messages JSON control. One socket at a time for the
// background's lifetime, reconnected with backoff when it drops.
import { errorDetail } from "../util/errorDetail";
import { MAX_MESSAGE_SIZE } from "@keyguard/browser-shared/noise";
import {
  parseHostMessage,
  Reconnector,
  type BackoffDelays,
  type Disconnect,
  type Transport,
  type TransportListener,
} from "./transport";

/** The part of `WebSocket` the connection uses. */
export interface WebSocketLike {
  binaryType: "arraybuffer" | "blob";
  readonly readyState: number;
  send(data: string | Uint8Array): void;
  close(code?: number): void;
  addEventListener(type: "open" | "error", listener: () => void): void;
  addEventListener(type: "message", listener: (event: { data: unknown }) => void): void;
  addEventListener(type: "close", listener: () => void): void;
}

export interface WebSocketConnectionOptions {
  url: string;
  /** Opens a socket, as `new WebSocket(url)`. */
  open(url: string): WebSocketLike;
  /**
   * Called with each ping. Firefox suspends an event page after 30 seconds
   * with only WebSocket traffic; an extension API call keeps it.
   */
  keepAlive?(): void;
  listener: TransportListener;
  initialBackoffMs?: number;
}

/** WebSocket reconnects no sooner than 2 s, backing off to 30 s (protocol §1.2). */
const WEBSOCKET_BACKOFF: Readonly<BackoffDelays> = { initialMs: 2_000, maxMs: 30_000 };

/** How long the socket may take to open. */
const OPEN_TIMEOUT_MS = 5_000;
/** How long the agent may take to send its first status once open. */
const STATUS_TIMEOUT_MS = 35_000;
/** How often the extension pings an open socket. */
export const PING_INTERVAL_MS = 20_000;

/** `WebSocket.OPEN`, without the global. */
const OPEN = 1;

/** The extension ends a session with a normal closure. */
const NORMAL_CLOSURE = 1000;
const PING = JSON.stringify({ type: "ping" });

export class WebSocketConnection implements Transport {
  private socket: WebSocketLike | null = null;
  /** Whether the socket got a status yet, and whether it was `ready`. */
  private status: "none" | "ready" | "other" = "none";
  /** The socket's deadline to open, then to send a status. */
  private deadline: ReturnType<typeof setTimeout> | undefined;
  private ping: ReturnType<typeof setInterval> | undefined;
  private readonly reconnector: Reconnector;

  constructor(private readonly options: WebSocketConnectionOptions) {
    this.reconnector = new Reconnector(() => this.connect(), {
      initialMs: options.initialBackoffMs ?? WEBSOCKET_BACKOFF.initialMs,
      maxMs: WEBSOCKET_BACKOFF.maxMs,
    });
  }

  connect(): void {
    this.reconnector.start();
    if (this.socket !== null) return;

    let socket: WebSocketLike;
    try {
      socket = this.options.open(this.options.url);
    } catch (error) {
      // A URL or port the browser refuses.
      this.closed({ cause: "unreachable", detail: `WebSocket: ${errorDetail(error)}` });
      return;
    }
    this.socket = socket;
    this.status = "none";
    socket.binaryType = "arraybuffer";
    this.deadline = setTimeout(() => this.dropped(socket, "open timeout"), OPEN_TIMEOUT_MS);
    socket.addEventListener("open", () => {
      if (this.socket !== socket) return;
      // The agent always sends a status first; it waits up to 30 seconds for the app.
      clearTimeout(this.deadline);
      this.deadline = setTimeout(() => this.dropped(socket, "status timeout"), STATUS_TIMEOUT_MS);
      this.ping = setInterval(() => {
        if (this.socket !== socket) return;
        this.write(PING);
        this.options.keepAlive?.();
      }, PING_INTERVAL_MS);
    });
    socket.addEventListener("message", (event) => {
      if (this.socket === socket) this.read(event.data);
    });
    // Chromium fires `error` without `close` when the CSP blocks the socket:
    // either one ends it.
    socket.addEventListener("error", () => this.dropped(socket, "error"));
    socket.addEventListener("close", () => this.dropped(socket, "close"));
  }

  reconnectNow(): void {
    if (this.reconnector.stopped || this.socket !== null) return;
    this.connect();
  }

  /** Sends one Noise frame; dropped while the socket isn't open. */
  send(frame: Uint8Array): void {
    if (this.socket?.readyState === OPEN) this.write(frame);
  }

  restart(): void {
    const socket = this.socket;
    if (socket === null) return;
    this.release();
    close(socket);
    this.closed({ cause: "closed" });
  }

  resetBackoff(): void {
    this.reconnector.reset();
  }

  stop(): void {
    this.reconnector.stop();
    const socket = this.socket;
    this.release();
    if (socket !== null) close(socket);
  }

  private read(data: unknown) {
    if (typeof data === "string") {
      let message: unknown;
      try {
        message = JSON.parse(data);
      } catch {
        return;
      }
      const host = parseHostMessage(message);
      // Other types are ignored.
      if (host === undefined) return;
      if (this.status === "none") clearTimeout(this.deadline);
      this.status = host.status === "ready" ? "ready" : "other";
      this.options.listener.status(host.status);
    } else if (data instanceof ArrayBuffer) {
      if (data.byteLength < 1 || data.byteLength > MAX_MESSAGE_SIZE) {
        this.restart();
        return;
      }
      this.options.listener.frame(new Uint8Array(data));
    }
  }

  private write(data: string | Uint8Array) {
    try {
      this.socket?.send(data);
    } catch {
      // Closing: its `close` event follows.
    }
  }

  /** The socket closed or failed, or missed its deadline. Its later events do nothing. */
  private dropped(socket: WebSocketLike, event: string) {
    if (this.socket !== socket) return;
    const status = this.status;
    this.release();
    close(socket);
    this.closed({
      cause: status === "none" ? "unreachable" : status === "ready" ? "closed" : "status",
      detail: `WebSocket: ${event} (status: ${status})`,
    });
  }

  /** Forgets the socket and its timers. */
  private release() {
    this.socket = null;
    clearTimeout(this.deadline);
    this.deadline = undefined;
    clearInterval(this.ping);
    this.ping = undefined;
  }

  private closed(reason: Disconnect) {
    this.options.listener.disconnected(reason);
    this.reconnector.schedule();
  }
}

function close(socket: WebSocketLike) {
  try {
    socket.close(NORMAL_CLOSURE);
  } catch {
    // Already closed.
  }
}
