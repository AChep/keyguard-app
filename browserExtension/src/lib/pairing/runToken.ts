// The run token of protocol/README.md §8: what the app gave this run of the
// browser, kept in `storage.session` so it survives the background's restarts
// (MV3 suspension, reconnects) and dies with the browser. Never in the
// profile (`storage.local`, IndexedDB, `storage.sync`), and never in logs.
// The background restricts `storage.session` to the extension's own pages,
// see entrypoints/background.ts; content scripts can't read it.
import { isRunToken } from "../protocol/messages";
import type { StorageArea } from "./store";
import type { TransportKind } from "../transport/transport";
import { toBase64 } from "@keyguard/browser-shared/bytes";
import { isObject } from "../util/json";
import { SerialQueue } from "../util/serial";

/** The part of `storage.session` the store uses. */
export interface SessionArea extends StorageArea {
  remove(key: string): Promise<void>;
}

/** One token per transport: the app pairs per origin, so per transport. */
const KEYS = { native: "keyguardRun", websocket: "keyguardRunWebSocket" } as const satisfies Record<
  TransportKind,
  string
>;

/** The stored record: the token, bound to the static key it was given to. */
interface Stored {
  version: 1;
  /** Base64 of the extension's static public key. */
  publicKey: string;
  /** Base64 of the run token. */
  token: string;
}

function parseStored(value: unknown): Stored | null {
  if (!isObject(value)) return null;
  const { version, publicKey, token } = value;
  if (version !== 1 || typeof publicKey !== "string" || !isRunToken(token)) return null;
  return { version, publicKey, token };
}

/**
 * Serializes its reads and writes. A browser without `storage.session`, or
 * one whose area fails, keeps the token in the background's memory only: the
 * next start of the background asks the user to confirm the browser again.
 * A failure never surfaces as an error, and its report holds no token.
 */
export class RunTokenStore {
  private readonly queue = new SerialQueue();
  /** Local writes take precedence even when the session area failed to save or remove a token. */
  private readonly memory = new Map<TransportKind, Stored | null>();

  private readonly area: Promise<SessionArea | null>;

  constructor(area: SessionArea | null | Promise<SessionArea | null>) {
    this.area = Promise.resolve(area).catch(() => null);
  }

  /** The token of [transport] given to the static key [publicKey], or `null`. */
  load(transport: TransportKind, publicKey: Uint8Array): Promise<string | null> {
    return this.queue.run(async () => {
      const cached = this.memory.get(transport);
      const stored = cached === undefined ? await this.read(transport) : cached;
      if (stored === null) return null;
      // Another static key: the token belongs to a pairing that ended.
      if (stored.publicKey !== toBase64(publicKey)) {
        await this.remove(transport);
        return null;
      }
      if (cached === undefined) this.memory.set(transport, stored);
      return stored.token;
    });
  }

  /** Keeps [token] of [transport], given to the static key [publicKey]. */
  save(transport: TransportKind, publicKey: Uint8Array, token: string): Promise<void> {
    return this.queue.run(async () => {
      const stored: Stored = { version: 1, publicKey: toBase64(publicKey), token };
      this.memory.set(transport, stored);
      const area = await this.area;
      if (area === null) return;
      try {
        await area.set({ [KEYS[transport]]: stored });
      } catch (error) {
        console.warn("Keyguard: failed to keep the run token for this browser session", describe(error));
      }
    });
  }

  /** Forgets the token of [transport]. */
  forget(transport: TransportKind): Promise<void> {
    return this.queue.run(() => this.remove(transport));
  }

  private async read(transport: TransportKind): Promise<Stored | null> {
    const area = await this.area;
    if (area === null) return null;
    try {
      return parseStored((await area.get(KEYS[transport]))[KEYS[transport]]);
    } catch (error) {
      console.warn("Keyguard: failed to read the run token of this browser session", describe(error));
      return null;
    }
  }

  private async remove(transport: TransportKind): Promise<void> {
    this.memory.set(transport, null);
    const area = await this.area;
    if (area === null) return;
    try {
      await area.remove(KEYS[transport]);
    } catch (error) {
      console.warn("Keyguard: failed to forget the run token of this browser session", describe(error));
    }
  }
}

/** The error's name only: a message may quote what failed to store. */
function describe(error: unknown): string {
  return error instanceof Error ? error.name : typeof error;
}
