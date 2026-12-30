// The way the background reaches the app, protocol/README.md §1: it carries
// the host's status and the Noise frames of one session at a time, and
// reconnects with backoff when it drops.
import { isObject } from "../util/json";

/** Native messaging, §1.1, or WebSocket, §1.2. A session uses one. */
export type TransportKind = "native" | "websocket";

export type HostStatus =
  "ready" | "app_unavailable" | "update_required" | "integration_disabled" | "unverified_host" | "too_many_sessions";

const HOST_STATUSES: ReadonlySet<string> = new Set<HostStatus>([
  "ready",
  "app_unavailable",
  "update_required",
  "integration_disabled",
  "unverified_host",
  "too_many_sessions",
]);

export interface Disconnect {
  /**
   * Why it closed: `connector_missing` when the browser has no connector
   * manifest for the host, or it isn't allowed; `unreachable` when nothing
   * answered; `status` after a status other than `ready`, which still
   * applies; `closed` otherwise.
   */
  cause: "connector_missing" | "unreachable" | "status" | "closed";
  detail?: string;
}

export interface TransportListener {
  /** A host status; `null` for an unknown one, which means not connected. */
  status(status: HostStatus | null): void;
  /** A Noise frame of the current session. */
  frame(frame: Uint8Array): void;
  /** The transport closed. It reconnects by itself unless stopped. */
  disconnected(reason: Disconnect): void;
}

export interface Transport {
  /** Opens the transport now, unless it's open. Later drops reconnect with backoff. */
  connect(): void;
  /**
   * Opens the transport now if it dropped and waits for its backoff. Does
   * nothing while it's open, or once stopped.
   */
  reconnectNow(): void;
  /** Sends one Noise frame; dropped while the transport is closed. */
  send(frame: Uint8Array): void;
  /** Ends the session by closing the transport, which opens again after the backoff. */
  restart(): void;
  /** The session started: the next drop reconnects after the initial backoff. */
  resetBackoff(): void;
  /** Closes the transport and stops reconnecting, without [TransportListener.disconnected]. */
  stop(): void;
}

/** How long a transport waits to reconnect: [initialMs] at first, doubling up to [maxMs]. */
export interface BackoffDelays {
  initialMs: number;
  maxMs: number;
}

/** The doublings the backoff counts, far past any [BackoffDelays.maxMs]. */
const MAX_ATTEMPTS = 16;

/**
 * The reconnect timer of a [Transport]: after each drop it calls [reconnect]
 * once the backoff passes, unless stopped.
 */
export class Reconnector {
  private timer: ReturnType<typeof setTimeout> | undefined;
  private attempts = 0;
  private stoppedState = true;

  constructor(
    private readonly reconnect: () => void,
    private readonly delays: BackoffDelays,
  ) {}

  /** Whether drops wait for the next [start]: before the first one, and after [stop]. */
  get stopped(): boolean {
    return this.stoppedState;
  }

  /** The transport connects: later drops reconnect, and a waiting reconnect is dropped. */
  start(): void {
    this.stoppedState = false;
    this.cancel();
  }

  /** Drops wait for the next [start]. */
  stop(): void {
    this.stoppedState = true;
    this.cancel();
  }

  /** The session started: the next drop reconnects after [BackoffDelays.initialMs]. */
  reset(): void {
    this.attempts = 0;
  }

  /** The transport dropped: reconnects after the backoff, unless stopped. */
  schedule(): void {
    if (this.stoppedState) return;
    const delay = Math.min(this.delays.maxMs, this.delays.initialMs * 2 ** this.attempts);
    this.attempts = Math.min(this.attempts + 1, MAX_ATTEMPTS);
    clearTimeout(this.timer);
    this.timer = setTimeout(() => {
      this.timer = undefined;
      if (!this.stoppedState) this.reconnect();
    }, delay);
  }

  private cancel() {
    clearTimeout(this.timer);
    this.timer = undefined;
  }
}

/**
 * Reads a host's `{"type": "status"}` message: its status, `null` for an
 * unknown one. Returns `undefined` for any other message.
 */
export function parseHostMessage(message: unknown): { status: HostStatus | null } | undefined {
  if (!isObject(message) || message.type !== "status") return undefined;
  const { status } = message;
  return { status: typeof status === "string" && HOST_STATUSES.has(status) ? (status as HostStatus) : null };
}
