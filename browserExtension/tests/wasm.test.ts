import { readFile } from "node:fs/promises";
import { afterEach, expect, it, vi } from "vitest";
import { extensionWasmOptions } from "../src/lib/crypto/wasm";
import { loadNoise, WasmUnavailable } from "@keyguard/browser-shared/wasm";

const getURL = (path: string) => `safari-web-extension://fixture${path}`;

afterEach(() => {
  vi.unstubAllGlobals();
});

it("lets Emscripten locate the packaged Wasm on browsers that support streaming it", async () => {
  const fetch = vi.fn();
  vi.stubGlobal("fetch", fetch);

  const options = await extensionWasmOptions(getURL, false);

  expect(options.locateFile?.("keyguard_crypto.wasm", "")).toBe(getURL("/keyguard_crypto.wasm"));
  expect(fetch).not.toHaveBeenCalled();
});

it("does not fetch the packaged Wasm if the browser has disabled WebAssembly", async () => {
  const fetch = vi.fn();
  vi.stubGlobal("fetch", fetch);
  vi.stubGlobal("WebAssembly", undefined);

  await expect(loadNoise(() => extensionWasmOptions(getURL, true))).rejects.toBeInstanceOf(WasmUnavailable);
  expect(fetch).not.toHaveBeenCalled();
});

it("retries a failed Safari fetch and shares byte initialization across callers", async () => {
  const file = new URL("../../util/crypto/build/wasm/npm-noise/keyguard_crypto.wasm", import.meta.url);
  const wasm = new Uint8Array(await readFile(file));
  const fetch = vi
    .fn()
    .mockResolvedValueOnce(new Response(null, { status: 503 }))
    .mockResolvedValueOnce(new Response(wasm, { headers: { "Content-Type": "application/octet-stream" } }));
  vi.stubGlobal("fetch", fetch);
  const options = () => extensionWasmOptions(getURL, true);

  await expect(loadNoise(options)).rejects.toThrow("503");
  const retry = loadNoise(options);
  expect(loadNoise(options)).toBe(retry);
  await retry;
  expect(loadNoise(options)).toBe(retry);

  expect(fetch).toHaveBeenCalledTimes(2);
  expect(fetch).toHaveBeenLastCalledWith(getURL("/keyguard_crypto.wasm"), { credentials: "same-origin" });
});
