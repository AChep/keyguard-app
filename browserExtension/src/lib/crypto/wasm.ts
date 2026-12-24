import type { InitializeOptions } from "@keyguard/browser-shared/wasm";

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
