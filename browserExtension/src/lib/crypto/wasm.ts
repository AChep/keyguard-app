// Loads util/crypto's Wasm once per background wake. The module is imported
// statically: Chromium's service worker forbids dynamic `import()`.
import * as wasm from "keyguard-crypto-wasm";
import type { InitializeOptions } from "keyguard-crypto-wasm";
import { NativeCryptoClient } from "./nativeCrypto";
import { NativeCryptoNoise } from "./noise";

let loading: Promise<NativeCryptoNoise> | undefined;

/**
 * The browser offers no WebAssembly, as when it runs the extension without a
 * JIT: Chromium's blocked "JavaScript optimization" in Brave's JIT-less mode,
 * or Firefox's `javascript.options.wasm` turned off.
 */
export class WasmUnavailable extends Error {
  constructor() {
    super("WebAssembly is unavailable");
    this.name = "WasmUnavailable";
  }
}

/**
 * Initializes the Wasm and returns its Noise client. In the extension, pass
 * [extensionWasmOptions]; in Node, the loader reads the file next to the module.
 * Rejects with [WasmUnavailable] when the browser offers no WebAssembly.
 */
export function loadNoise(options?: () => InitializeOptions | Promise<InitializeOptions>): Promise<NativeCryptoNoise> {
  // Checked on each call: the global doesn't come back within a worker.
  if (typeof WebAssembly !== "object") return Promise.reject(new WasmUnavailable());
  loading ??= Promise.resolve()
    .then(options)
    .then(wasm.initialize)
    .then(() => {
      const client = new NativeCryptoClient(wasm);
      client.ensureReady();
      return new NativeCryptoNoise(client);
    })
    .catch((error: unknown) => {
      loading = undefined;
      throw error;
    });
  return loading;
}

/** Loads the Wasm from the extension's own files, through `getURL(path)`. */
export async function extensionWasmOptions(
  getURL: (path: string) => string,
  safari: boolean,
): Promise<InitializeOptions> {
  const locateFile = (path: string) => getURL(`/${path}`);
  if (!safari) return { locateFile };

  // Safari can serve bundled Wasm with a MIME type that streaming compilation rejects.
  const response = await fetch(locateFile("keyguard_crypto.wasm"), { credentials: "same-origin" });
  if (!response.ok) throw new Error(`Failed to fetch extension Wasm (${response.status})`);
  return { locateFile, wasmBinary: await response.arrayBuffer() };
}
