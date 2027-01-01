// The extension's static key and its pairings (protocol/README.md §2 Keys and
// §8), kept where content scripts can't read them: the background passes the
// IndexedDB of the extension's origin (../storage/indexedDb.ts). One static
// key serves both transports; each transport has its own pinned app key, as
// the app pairs per origin and so per transport.
import type { NativeCryptoNoise, NoiseKeyPair } from "@keyguard/browser-shared/noise";
import { KEY_SIZE } from "@keyguard/browser-shared/noise";
import { SUITES, XX, RETIRED_GENERATION, type BrowserSuites } from "../protocol/suites";
import type { TransportKind } from "../transport/transport";
import { bytesEqual, fromBase64, randomBytes, toBase64 } from "@keyguard/browser-shared/bytes";
import { isObject } from "../util/json";
import { SerialQueue } from "../util/serial";
import type { Pairing } from "./pin";

const STORAGE_KEY = "keyguard";

/** The part of a `storage` area the store uses. */
export interface StorageArea {
  get(key: string): Promise<Record<string, unknown>>;
  set(items: Record<string, unknown>): Promise<void>;
}

/** Only an actual storage failure, never a rejected or damaged pairing record. */
export class PairingStorageError extends Error {
  constructor(
    readonly operation: "read" | "write",
    cause: unknown,
  ) {
    super("Failed to access pairing data", { cause });
    this.name = "PairingStorageError";
  }
}

/** Storage fields stay compatible with earlier releases. Only the codec sees the optional flags. */
interface StoredPin {
  appKey: string;
  minimumSecurityGeneration?: number;
  lastSuccessfulSuite?: number;
  identity?: string;
  pendingIdentity?: true;
  hybridRequired?: true;
}

/**
 * The stored record. A later format has a greater `version`. Earlier builds
 * stored a `pairingId` in `pairing` too: reads ignore it. `pairing` is the pin
 * of native messaging, `webSocketPairing` that of WebSocket; builds before
 * WebSocket keep the latter as they change the former.
 */
interface Stored {
  version: 1 | 2 | 3;
  signingSeed?: string;
  privateKey: string;
  publicKey: string;
  pairing?: StoredPin;
  webSocketPairing?: StoredPin;
}

/** The field of [Stored] with the pin of [transport]. */
const PAIRING_FIELD = { native: "pairing", websocket: "webSocketPairing" } as const satisfies Record<
  TransportKind,
  keyof Stored
>;

/**
 * A newer version of the extension stored the key and the pairing, in a
 * format this one can't read. The store neither uses nor replaces it, so a
 * downgrade keeps the newer version's key and pairing.
 */
export class UnsupportedStoreVersion extends Error {
  constructor(
    readonly version: number,
    generation?: number,
  ) {
    super(
      generation === undefined
        ? `Unsupported pairing format ${version}`
        : `Unsupported pairing generation ${generation}`,
    );
    this.name = "UnsupportedStoreVersion";
  }
}

export type IdentityDamage = "signing_seed" | "static_key" | "pin";

/** A known format with damaged key material. Never used for an unrecognized format. */
export class DamagedIdentity extends Error {
  constructor(
    readonly damage: IdentityDamage,
    readonly transport?: TransportKind,
  ) {
    super("Unreadable browser identity");
    this.name = "DamagedIdentity";
  }
}

function decodeKey(value: unknown): Uint8Array | null {
  const bytes = typeof value === "string" ? fromBase64(value) : null;
  return bytes?.length === KEY_SIZE ? bytes : null;
}

/**
 * The record, or `null` when there is none or it's unreadable: no version
 * writes such a record, and a new key replaces it. Throws
 * [UnsupportedStoreVersion] for a record of a later format.
 */
function parseStored(value: unknown): Stored | null {
  if (!isObject(value)) return null;
  const { version } = value;
  if (typeof version === "number" && version > 3) throw new UnsupportedStoreVersion(version);
  if ((version === 2 || version === 3) && (!decodeKey(value.privateKey) || !decodeKey(value.publicKey)))
    throw new DamagedIdentity("static_key");
  if (
    (version !== 1 && version !== 2 && version !== 3) ||
    decodeKey(value.privateKey) === null ||
    decodeKey(value.publicKey) === null
  )
    return null;
  return value as unknown as Stored;
}

function pairingOf(suites: BrowserSuites, stored: Stored | null, transport: TransportKind): Pairing | null {
  if (!stored) return null;
  const pin = stored[PAIRING_FIELD[transport]];
  if (pin === undefined) return null;
  const appKey = decodeKey(pin?.appKey);
  if (!appKey) throw new DamagedIdentity("pin", transport);
  const { minimumSecurityGeneration: minimum, lastSuccessfulSuite: last, identity, pendingIdentity } = pin;
  const damaged = () => new DamagedIdentity("pin", transport);
  if (stored.version === 1) {
    if (minimum !== undefined || last !== undefined || identity !== undefined || pendingIdentity !== undefined)
      throw damaged();
    if (pin.hybridRequired !== undefined && pin.hybridRequired !== true) throw damaged();
    return {
      kind: "classical",
      appKey,
      minimumSecurityGeneration: pin.hybridRequired ? RETIRED_GENERATION : XX.generation,
    };
  }
  if (minimum === undefined || !Number.isSafeInteger(minimum) || minimum <= 0) throw damaged();
  if (!suites.profile(minimum)) throw new UnsupportedStoreVersion(stored.version, minimum);
  if (pin.hybridRequired !== undefined || (last !== undefined && (!Number.isInteger(last) || last <= 0 || last > 255)))
    throw damaged();
  const base = { appKey, minimumSecurityGeneration: minimum };
  const hint = last === undefined ? {} : { lastSuccessfulSuite: last };
  if (!suites.requiresPin(minimum)) {
    if (identity !== undefined || pendingIdentity !== undefined) throw damaged();
    return { ...base, ...hint, kind: "classical" };
  }
  if (stored.version !== 3) throw damaged();
  if (pendingIdentity === true && identity === undefined && last === undefined) return { ...base, kind: "pending" };
  if (pendingIdentity !== undefined || identity === undefined || !decodeKey(identity)) throw damaged();
  return { ...base, ...hint, kind: "verified", identity };
}

function storedPin(pairing: Pairing): StoredPin {
  const pin: StoredPin = {
    appKey: toBase64(pairing.appKey),
    minimumSecurityGeneration: pairing.minimumSecurityGeneration,
  };
  if (pairing.lastSuccessfulSuite !== undefined) pin.lastSuccessfulSuite = pairing.lastSuccessfulSuite;
  if (pairing.kind === "verified") pin.identity = pairing.identity;
  if (pairing.kind === "pending") pin.pendingIdentity = true;
  return pin;
}

/**
 * Every call reads the record first: one of a later format fails the call
 * with [UnsupportedStoreVersion], and nothing is written.
 */
export class PairingStore {
  // Serializes writes, so a key is never created twice.
  private readonly queue = new SerialQueue();

  constructor(
    private readonly area: StorageArea,
    private readonly suites = SUITES,
  ) {}

  /** The static key pair, created on first use. */
  staticKey(noise: NativeCryptoNoise): Promise<NoiseKeyPair> {
    return this.queue.run(async () => this.keysOf(await this.read(), noise));
  }

  /** The static key pair, created on first use, and the pairing of [transport], from one read. */
  load(noise: NativeCryptoNoise, transport: TransportKind): Promise<{ keys: NoiseKeyPair; pairing: Pairing | null }> {
    return this.queue.run(async () => {
      const stored = await this.read();
      const keys = await this.keysOf(stored, noise);
      const pairing = pairingOf(this.suites, stored, transport);
      if (pairing && pairing.kind !== "classical" && !decodeKey(stored?.signingSeed))
        throw new DamagedIdentity("signing_seed");
      return { keys, pairing };
    });
  }

  /** The pairing of [transport], or `null` when the extension isn't paired over it. */
  pairing(transport: TransportKind): Promise<Pairing | null> {
    return this.queue.run(async () => pairingOf(this.suites, await this.read(), transport));
  }

  /** A missing seed in schema 3 requires an explicit reset before signing. */
  signingSeed(): Promise<Uint8Array> {
    return this.queue.run(async () => {
      const stored = await this.read();
      if (!stored) throw new Error("Missing static key");
      if (stored.version === 3) {
        const existing = decodeKey(stored.signingSeed);
        if (!existing) throw new DamagedIdentity("signing_seed");
        return existing;
      }
      const seed = randomBytes(KEY_SIZE);
      await this.write(this.withSeed(stored, seed));
      return seed;
    });
  }

  /** Recheck the exact failure under the queue before touching the affected records. */
  resetDamagedIdentity(
    damage: IdentityDamage,
    transport: TransportKind,
    noise: NativeCryptoNoise,
  ): Promise<TransportKind[]> {
    return this.queue.run(async () => {
      let stored: Stored | null = null;
      try {
        stored = await this.read();
        if (stored) this.checkedKeys(stored, noise);
        if (damage === "pin") pairingOf(this.suites, stored, transport);
      } catch (error) {
        if (!(error instanceof DamagedIdentity) || error.damage !== damage) throw error;
        if (damage === "static_key") {
          await this.writeKey(noise);
          return ["native", "websocket"];
        }
        if (damage === "pin" && stored) {
          delete stored[PAIRING_FIELD[transport]];
          await this.write(stored);
          return [transport];
        }
        throw error;
      }
      if (damage !== "signing_seed" || stored?.version !== 3 || decodeKey(stored.signingSeed))
        throw new Error("Identity changed");
      const next = { ...stored, signingSeed: toBase64(randomBytes(KEY_SIZE)) };
      const removed: TransportKind[] = [];
      for (const kind of ["native", "websocket"] as const) {
        const pin = stored[PAIRING_FIELD[kind]];
        if (this.suites.requiresPin(pin?.minimumSecurityGeneration ?? XX.generation)) {
          delete next[PAIRING_FIELD[kind]];
          removed.push(kind);
        }
      }
      await this.write(next);
      return removed;
    });
  }

  /** Only schema 1 needs pin conversion. A write must leave unrelated modern pins untouched. */
  private withSeed(stored: Stored, seed: Uint8Array): Stored {
    const next: Stored = { ...stored, version: 3, signingSeed: toBase64(seed) };
    for (const kind of ["native", "websocket"] as const) {
      const field = PAIRING_FIELD[kind];
      const pin = stored[field];
      if (stored.version === 1) {
        const legacy = pairingOf(this.suites, stored, kind);
        if (legacy) next[field] = storedPin(legacy);
      } else if (this.suites.requiresPin(pin?.minimumSecurityGeneration ?? XX.generation)) {
        // A signing pin was invalid in schema 2. Never make it valid by adding a seed.
        throw new DamagedIdentity("pin", kind);
      }
    }
    return next;
  }

  /** Pins the app's key after a confirmed pairing over [transport]. */
  setPairing(pairing: Pairing, transport: TransportKind): Promise<void> {
    return this.queue.run(async () => {
      const stored = await this.read();
      if (stored === null) throw new Error("No static key to pair");
      const minimum = pairing.minimumSecurityGeneration;
      const previous = pairingOf(this.suites, stored, transport);
      if (minimum < (previous?.minimumSecurityGeneration ?? XX.generation)) throw new Error("Pairing downgrade");
      if (
        previous?.kind === "verified" &&
        (pairing.kind !== "verified" ||
          previous.identity !== pairing.identity ||
          !bytesEqual(previous.appKey, pairing.appKey))
      )
        throw new Error("Identity changed");
      if (!this.suites.profile(minimum)) throw new Error("Unknown pairing generation");
      if (minimum === RETIRED_GENERATION) throw new Error("Retired pairing generation");
      const next =
        this.suites.requiresPin(minimum) && stored.version !== 3
          ? this.withSeed(stored, randomBytes(KEY_SIZE))
          : { ...stored };
      next[PAIRING_FIELD[transport]] = next.version >= 2 ? storedPin(pairing) : { appKey: toBase64(pairing.appKey) };
      pairingOf(this.suites, next, transport);
      await this.write(next);
    });
  }

  /** Forgets the pairing of [transport]; the other transport's stays. */
  forgetPairing(transport: TransportKind): Promise<void> {
    return this.queue.run(async () => {
      const stored = await this.read();
      const field = PAIRING_FIELD[transport];
      if (stored?.[field] === undefined) return;
      const { [field]: _, ...rest } = stored;
      await this.write(rest);
    });
  }

  /** A legacy app knows this key without a local pin. Preserve even unreadable pins on either transport. */
  rotateIfUnpaired(noise: NativeCryptoNoise): Promise<boolean> {
    return this.queue.run(async () => {
      const stored = await this.read();
      if (stored?.pairing !== undefined || stored?.webSocketPairing !== undefined) return false;
      await this.writeKey(noise);
      return true;
    });
  }

  /** The key pair of [stored], or a new one when there's none. */
  private async keysOf(stored: Stored | null, noise: NativeCryptoNoise): Promise<NoiseKeyPair> {
    if (stored === null) return this.writeKey(noise);
    return this.checkedKeys(stored, noise);
  }

  private checkedKeys(stored: Stored, noise: NativeCryptoNoise): NoiseKeyPair {
    const keys = noise.keyPairOf(fromBase64(stored.privateKey)!);
    if (!bytesEqual(keys.publicKey, fromBase64(stored.publicKey)!)) throw new DamagedIdentity("static_key");
    return keys;
  }

  private async writeKey(noise: NativeCryptoNoise): Promise<NoiseKeyPair> {
    const keys = noise.generateKeyPair();
    await this.write({ version: 1, privateKey: toBase64(keys.privateKey), publicKey: toBase64(keys.publicKey) });
    return keys;
  }

  private async read(): Promise<Stored | null> {
    let items;
    try {
      items = await this.area.get(STORAGE_KEY);
    } catch (cause) {
      throw new PairingStorageError("read", cause);
    }
    return parseStored(items[STORAGE_KEY]);
  }

  private async write(stored: Stored): Promise<void> {
    try {
      await this.area.set({ [STORAGE_KEY]: stored });
    } catch (cause) {
      throw new PairingStorageError("write", cause);
    }
  }
}
