// The static key and the pairing in the IndexedDB of the extension's origin,
// where content scripts can't read them.
import { IDBFactory } from "fake-indexeddb";
import { beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import type { NativeCryptoNoise } from "@keyguard/browser-shared/noise";
import { loadNoise } from "@keyguard/browser-shared/wasm";
import { RunTokenStore } from "../src/lib/pairing/runToken";
import { PairingStore, UnsupportedStoreVersion } from "../src/lib/pairing/store";
import { IndexedDbArea } from "../src/lib/storage/indexedDb";
import { toBase64 } from "@keyguard/browser-shared/bytes";

function classical(appKey: Uint8Array, minimumSecurityGeneration = 1) {
  return { kind: "classical", appKey, minimumSecurityGeneration } as const;
}

let noise: NativeCryptoNoise;
let factory: IDBFactory;

beforeAll(async () => {
  noise = await loadNoise();
});

beforeEach(() => {
  factory = new IDBFactory();
});

describe("IndexedDbArea", () => {
  it("gets, sets and removes values, across connections", async () => {
    const area = new IndexedDbArea(factory);
    expect(await area.get("a")).toEqual({});
    await area.set({ a: { nested: [1, 2] }, b: "text" });
    expect(await area.get("a")).toEqual({ a: { nested: [1, 2] } });
    expect(await new IndexedDbArea(factory).get("b")).toEqual({ b: "text" });
    await area.remove("a");
    expect(await area.get("a")).toEqual({});
    expect(await area.get("b")).toEqual({ b: "text" });
  });

  it("keeps databases of other names apart", async () => {
    await new IndexedDbArea(factory, "one").set({ a: 1 });
    expect(await new IndexedDbArea(factory, "two").get("a")).toEqual({});
  });
});

describe("PairingStore", () => {
  it("keeps the key pair and the pairing in IndexedDB", async () => {
    const secrets = new IndexedDbArea(factory);
    const store = new PairingStore(secrets);
    const keys = await store.staticKey(noise);
    expect(await new PairingStore(secrets).staticKey(noise)).toEqual(keys);
    const appKey = noise.generateKeyPair().publicKey;
    await store.setPairing(classical(appKey), "native");
    expect(await new PairingStore(secrets).pairing("native")).toEqual(classical(appKey));
    await store.forgetPairing("native");
    expect(await new PairingStore(secrets).pairing("native")).toBeNull();
  });

  it("reads a pairing that an earlier build stored with a pairing ID, and stores none", async () => {
    const secrets = new IndexedDbArea(factory);
    const store = new PairingStore(secrets);
    const keys = await store.staticKey(noise);
    const appKey = noise.generateKeyPair().publicKey;
    const record = { version: 1, privateKey: toBase64(keys.privateKey), publicKey: toBase64(keys.publicKey) };
    await secrets.set({ keyguard: { ...record, pairing: { appKey: toBase64(appKey), pairingId: "pairing-9" } } });
    expect(await store.load(noise, "native")).toEqual({ keys, pairing: classical(appKey) });
    await store.setPairing(classical(appKey), "native");
    expect((await secrets.get("keyguard")).keyguard).toEqual({ ...record, pairing: { appKey: toBase64(appKey) } });
  });

  it("keeps a pin per transport, in the same record and version", async () => {
    const secrets = new IndexedDbArea(factory);
    const store = new PairingStore(secrets);
    const keys = await store.staticKey(noise);
    const nativeKey = noise.generateKeyPair().publicKey;
    const webSocketKey = noise.generateKeyPair().publicKey;
    await store.setPairing(classical(nativeKey), "native");
    expect(await store.pairing("websocket")).toBeNull();
    await store.setPairing(classical(webSocketKey), "websocket");
    expect(await store.load(noise, "native")).toEqual({ keys, pairing: classical(nativeKey) });
    expect(await store.load(noise, "websocket")).toEqual({ keys, pairing: classical(webSocketKey) });
    expect((await secrets.get("keyguard")).keyguard).toEqual({
      version: 1,
      privateKey: toBase64(keys.privateKey),
      publicKey: toBase64(keys.publicKey),
      pairing: { appKey: toBase64(nativeKey) },
      webSocketPairing: { appKey: toBase64(webSocketKey) },
    });

    // Forgetting one transport's pin keeps the other's.
    await store.forgetPairing("websocket");
    expect(await store.pairing("websocket")).toBeNull();
    expect(await store.pairing("native")).toEqual(classical(nativeKey));
    await store.setPairing(classical(webSocketKey), "websocket");
    await store.forgetPairing("native");
    expect(await store.pairing("native")).toBeNull();
    expect(await store.pairing("websocket")).toEqual(classical(webSocketKey));

    // A legacy reconnect can only replace a key once the last pin is gone.
    expect(await store.rotateIfUnpaired(noise)).toBe(false);
    expect(await store.staticKey(noise)).toEqual(keys);
    await store.forgetPairing("websocket");
    expect(await store.rotateIfUnpaired(noise)).toBe(true);
    expect(await store.pairing("native")).toBeNull();
    expect(await store.pairing("websocket")).toBeNull();
    expect(await store.staticKey(noise)).not.toEqual(keys);
  });

  it("reads a record of a build before WebSocket as the native pin", async () => {
    const secrets = new IndexedDbArea(factory);
    const keys = noise.generateKeyPair();
    const appKey = noise.generateKeyPair().publicKey;
    const record = {
      version: 1,
      privateKey: toBase64(keys.privateKey),
      publicKey: toBase64(keys.publicKey),
      pairing: { appKey: toBase64(appKey) },
    };
    await secrets.set({ keyguard: record });
    const store = new PairingStore(secrets);
    expect(await store.load(noise, "native")).toEqual({ keys, pairing: classical(appKey) });
    expect(await store.load(noise, "websocket")).toEqual({ keys, pairing: null });
  });

  it("neither uses nor replaces the record of a newer version", async () => {
    const secrets = new IndexedDbArea(factory);
    const newer = { version: 4, identity: { key: "opaque" } };
    await secrets.set({ keyguard: newer });
    const store = new PairingStore(secrets);
    const appKey = noise.generateKeyPair().publicKey;
    for (const call of [
      () => store.load(noise, "native"),
      () => store.staticKey(noise),
      () => store.pairing("native"),
      () => store.setPairing(classical(appKey), "native"),
      () => store.forgetPairing("native"),
      () => store.setPairing(classical(appKey), "websocket"),
      () => store.forgetPairing("websocket"),
      () => store.rotateIfUnpaired(noise),
      () => store.resetDamagedIdentity("pin", "native", noise),
      () => store.resetDamagedIdentity("signing_seed", "native", noise),
      () => store.resetDamagedIdentity("static_key", "native", noise),
    ]) {
      await expect(call()).rejects.toBeInstanceOf(UnsupportedStoreVersion);
    }
    expect(await secrets.get("keyguard")).toEqual({ keyguard: newer });
  });

  it("keeps both pins, enforces the saved minimum and rejects unknown policies", async () => {
    const area = new IndexedDbArea(factory);
    const store = new PairingStore(area);
    const keys = await store.staticKey(noise);
    const appKey = noise.generateKeyPair().publicKey;
    const record = { version: 2, privateKey: toBase64(keys.privateKey), publicKey: toBase64(keys.publicKey) };
    const pin = { ...classical(appKey, 2), lastSuccessfulSuite: 5 };
    await expect(store.setPairing(pin, "native")).rejects.toThrow();
    await area.set({
      keyguard: {
        ...record,
        pairing: { appKey: toBase64(appKey), minimumSecurityGeneration: 2, lastSuccessfulSuite: 5 },
        webSocketPairing: { appKey: toBase64(appKey), minimumSecurityGeneration: 1 },
      },
    });
    const restarted = new PairingStore(area);
    expect(await restarted.load(noise, "native")).toEqual({ keys, pairing: pin });
    expect(await restarted.pairing("websocket")).toEqual(classical(appKey));
    await expect(restarted.setPairing(classical(appKey), "native")).rejects.toThrow();
    for (const minimumSecurityGeneration of [null, false, 0, 99, "2", undefined]) {
      const pairing = { appKey: toBase64(appKey), minimumSecurityGeneration, lastSuccessfulSuite: 5 };
      await area.set({ keyguard: { ...record, pairing } });
      await expect(store.load(noise, "native")).rejects.toThrow();
    }
    const legacy = { appKey: toBase64(appKey), hybridRequired: true };
    await area.set({ keyguard: { ...record, version: 1, pairing: legacy } });
    expect(await store.pairing("native")).toEqual(classical(appKey, 2));
  });

  it.each([2, 3])("preserves a damaged WebSocket pin across native writes from schema %i", async (version) => {
    const area = new IndexedDbArea(factory);
    const store = new PairingStore(area);
    const keys = await store.staticKey(noise);
    const webSocketPairing = { appKey: "broken", minimumSecurityGeneration: 2, lastSuccessfulSuite: 5 };
    await area.set({
      keyguard: {
        version,
        privateKey: toBase64(keys.privateKey),
        publicKey: toBase64(keys.publicKey),
        ...(version === 3 && { signingSeed: toBase64(new Uint8Array(32)) }),
        webSocketPairing,
      },
    });
    const appKey = noise.generateKeyPair().publicKey;
    await store.setPairing(classical(appKey), "native");
    await store.signingSeed();
    const signed = {
      kind: "verified" as const,
      appKey,
      minimumSecurityGeneration: 3,
      lastSuccessfulSuite: 6,
      identity: toBase64(new Uint8Array(32)),
    };
    await store.setPairing(signed, "native");
    expect((await area.get("keyguard")).keyguard).toMatchObject({ webSocketPairing });
    await expect(store.load(noise, "websocket")).rejects.toMatchObject({ damage: "pin", transport: "websocket" });
    await store.resetDamagedIdentity("pin", "websocket", noise);
    expect(await store.load(noise, "native")).toEqual({ keys, pairing: signed });
  });

  it("rechecks a mismatched static public key before resetting both transports", async () => {
    const area = new IndexedDbArea(factory);
    const store = new PairingStore(area);
    const keys = await store.staticKey(noise);
    const good = await area.get("keyguard");
    const broken = {
      version: 1,
      privateKey: toBase64(keys.privateKey),
      publicKey: toBase64(noise.generateKeyPair().publicKey),
    };
    await area.set({ keyguard: broken });
    await expect(store.load(noise, "native")).rejects.toMatchObject({ damage: "static_key" });
    await area.set(good);
    await expect(store.resetDamagedIdentity("static_key", "native", noise)).rejects.toThrow("Identity changed");
    expect(await store.staticKey(noise)).toEqual(keys);
    await area.set({ keyguard: broken });
    expect(await store.resetDamagedIdentity("static_key", "native", noise)).toEqual(["native", "websocket"]);
    expect((await store.staticKey(noise)).publicKey).not.toEqual(keys.publicKey);
  });

  it("preserves pending and verified signing pins across worker restarts", async () => {
    const area = new IndexedDbArea(factory);
    const store = new PairingStore(area);
    await store.staticKey(noise);
    const appKey = noise.generateKeyPair().publicKey;
    await store.setPairing(classical(appKey), "websocket");
    const pending = { appKey, minimumSecurityGeneration: 3, kind: "pending" as const };
    await store.setPairing(pending, "native");
    expect((await area.get("keyguard")).keyguard).toMatchObject({
      pairing: { appKey: toBase64(appKey), minimumSecurityGeneration: 3, pendingIdentity: true },
    });
    const seed = await store.signingSeed();
    const restarted = new PairingStore(area);
    expect(await restarted.signingSeed()).toEqual(seed);
    expect(await restarted.pairing("native")).toEqual(pending);
    expect(await restarted.pairing("websocket")).toEqual(classical(appKey));
    const pin = {
      kind: "verified" as const,
      appKey,
      minimumSecurityGeneration: 3,
      identity: toBase64(new Uint8Array(32)),
      lastSuccessfulSuite: 6,
    };
    await restarted.setPairing(pin, "native");
    await expect(restarted.setPairing(pending, "native")).rejects.toThrow();
    await expect(restarted.setPairing(classical(appKey), "native")).rejects.toThrow();
    expect(await store.pairing("native")).toEqual(pin);
    const record = (await area.get("keyguard")).keyguard as Record<string, unknown>;
    expect(record.pairing).toEqual({
      appKey: toBase64(appKey),
      minimumSecurityGeneration: 3,
      identity: pin.identity,
      lastSuccessfulSuite: 6,
    });
    await area.set({ keyguard: { ...record, signingSeed: null } });
    await expect(store.load(noise, "native")).rejects.toThrow();
    await expect(store.signingSeed()).rejects.toThrow();
    expect((await store.load(noise, "websocket")).pairing).toEqual(classical(appKey));
    await expect(store.resetDamagedIdentity("signing_seed", "native", noise)).resolves.toEqual(["native"]);
    expect(await store.pairing("native")).toBeNull();
    expect(await store.signingSeed()).not.toEqual(seed);
    expect(await store.pairing("websocket")).toEqual(classical(appKey));
    await expect(store.resetDamagedIdentity("signing_seed", "native", noise)).rejects.toThrow();
  });

  it("replaces an unreadable record with a new key", async () => {
    const secrets = new IndexedDbArea(factory);
    for (const record of [
      "text",
      { privateKey: "AA==" },
      { version: 1, privateKey: "AA==", publicKey: "AA==" },
      { version: 0 },
    ]) {
      await secrets.set({ keyguard: record });
      const keys = await new PairingStore(secrets).staticKey(noise);
      expect((await secrets.get("keyguard")).keyguard, JSON.stringify(record)).toMatchObject({
        version: 1,
        publicKey: toBase64(keys.publicKey),
      });
    }
  });
});

describe("RunTokenStore", () => {
  it("isolates transports and rotating keys even without a usable session area", async () => {
    const key = new Uint8Array(32);
    const other = key.slice().fill(1);
    const token = toBase64(key);
    for (const area of [null, Promise.reject(new Error("unavailable"))]) {
      const store = new RunTokenStore(area);
      await store.save("native", key, token);
      expect(await store.load("native", key)).toBe(token);
      expect(await store.load("websocket", key)).toBeNull();
      expect(await store.load("native", other)).toBeNull();
      expect(await store.load("native", key)).toBeNull();
    }
  });

  it("keeps a validated session token in the resumed worker", async () => {
    const key = new Uint8Array(32);
    const token = toBase64(key.slice().fill(1));
    const get = vi
      .fn()
      .mockResolvedValueOnce({
        keyguardRun: { version: 1, publicKey: toBase64(key), token },
      })
      .mockRejectedValue(new Error("session storage unavailable"));
    const store = new RunTokenStore({ get, set: vi.fn(), remove: vi.fn() });
    expect(await store.load("native", key)).toBe(token);
    expect(await store.load("native", key)).toBe(token);
    expect(get).toHaveBeenCalledTimes(1);
  });

  it("keeps a failed write or removal ahead of an older session record", async () => {
    const key = new Uint8Array(32);
    const old = toBase64(new Uint8Array(32).fill(1));
    const fresh = toBase64(new Uint8Array(32).fill(2));
    const area = {
      get: async (name: string) => ({ [name]: { version: 1, publicKey: toBase64(key), token: old } }),
      set: async () => {
        throw new Error("unavailable");
      },
      remove: vi.fn().mockRejectedValueOnce(new Error("unavailable")).mockResolvedValue(undefined),
    };
    const store = new RunTokenStore(area);
    const warn = vi.spyOn(console, "warn").mockImplementation(() => {});
    try {
      expect(await store.load("native", key)).toBe(old);
      await store.save("native", key, fresh);
      expect(await store.load("native", key)).toBe(fresh);
      await store.forget("native");
      expect(await store.load("native", key)).toBeNull();
      await store.forget("native");
      expect(area.remove).toHaveBeenCalledTimes(2);
    } finally {
      warn.mockRestore();
    }
  });
});
