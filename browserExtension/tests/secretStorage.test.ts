// The static key and the pairing in the IndexedDB of the extension's origin,
// where content scripts can't read them.
import { IDBFactory } from "fake-indexeddb";
import { beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import type { NativeCryptoNoise } from "../src/lib/crypto/noise";
import { loadNoise } from "../src/lib/crypto/wasm";
import { RunTokenStore } from "../src/lib/pairing/runToken";
import { PairingStore, UnsupportedStoreVersion } from "../src/lib/pairing/store";
import { IndexedDbArea } from "../src/lib/storage/indexedDb";
import { toBase64 } from "../src/lib/util/bytes";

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
    await store.setPairing({ appKey }, "native");
    expect(await new PairingStore(secrets).pairing("native")).toEqual({ appKey });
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
    expect(await store.load(noise, "native")).toEqual({ keys, pairing: { appKey } });
    await store.setPairing({ appKey }, "native");
    expect((await secrets.get("keyguard")).keyguard).toEqual({ ...record, pairing: { appKey: toBase64(appKey) } });
  });

  it("keeps a pin per transport, in the same record and version", async () => {
    const secrets = new IndexedDbArea(factory);
    const store = new PairingStore(secrets);
    const keys = await store.staticKey(noise);
    const nativeKey = noise.generateKeyPair().publicKey;
    const webSocketKey = noise.generateKeyPair().publicKey;
    await store.setPairing({ appKey: nativeKey }, "native");
    expect(await store.pairing("websocket")).toBeNull();
    await store.setPairing({ appKey: webSocketKey }, "websocket");
    expect(await store.load(noise, "native")).toEqual({ keys, pairing: { appKey: nativeKey } });
    expect(await store.load(noise, "websocket")).toEqual({ keys, pairing: { appKey: webSocketKey } });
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
    expect(await store.pairing("native")).toEqual({ appKey: nativeKey });
    await store.setPairing({ appKey: webSocketKey }, "websocket");
    await store.forgetPairing("native");
    expect(await store.pairing("native")).toBeNull();
    expect(await store.pairing("websocket")).toEqual({ appKey: webSocketKey });

    // A new key, which no app knows, forgets both.
    await store.setPairing({ appKey: nativeKey }, "native");
    await store.rotateKey(noise);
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
    expect(await store.load(noise, "native")).toEqual({ keys, pairing: { appKey } });
    expect(await store.load(noise, "websocket")).toEqual({ keys, pairing: null });
  });

  it("neither uses nor replaces the record of a newer version", async () => {
    const secrets = new IndexedDbArea(factory);
    const newer = { version: 2, identity: { key: "opaque" } };
    await secrets.set({ keyguard: newer });
    const store = new PairingStore(secrets);
    const appKey = noise.generateKeyPair().publicKey;
    for (const call of [
      () => store.load(noise, "native"),
      () => store.staticKey(noise),
      () => store.pairing("native"),
      () => store.setPairing({ appKey }, "native"),
      () => store.forgetPairing("native"),
      () => store.setPairing({ appKey }, "websocket"),
      () => store.forgetPairing("websocket"),
      () => store.rotateKey(noise),
    ]) {
      await expect(call()).rejects.toBeInstanceOf(UnsupportedStoreVersion);
    }
    expect(await secrets.get("keyguard")).toEqual({ keyguard: newer });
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
