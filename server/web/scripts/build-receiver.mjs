import { access, writeFile } from "node:fs/promises";
import { resolve } from "node:path";
import { build } from "vite";

import { bundlePolicy } from "../../../browserShared/scripts/bundle-policy.ts";
import { bundleNotices } from "../../../browserShared/scripts/third-party-notices.ts";

const root = resolve(import.meta.dirname, "..");
const outDir = resolve(root, "public/receive/assets");
const packages = new Set();
await build({
  root,
  plugins: [bundlePolicy("website", packages)],
  configFile: false,
  publicDir: false,
  build: {
    outDir,
    emptyOutDir: true,
    target: "es2022",
    assetsInlineLimit: 0,
    rolldownOptions: {
      input: resolve(root, "receiver/main.ts"),
      output: { entryFileNames: "client.js", assetFileNames: "[name][extname]" },
    },
  },
});
await access(resolve(outDir, "keyguard_crypto.wasm"));
await writeFile(
  resolve(outDir, "licenses.txt"),
  bundleNotices(resolve(root, "../../browserShared"), "web receiver", packages),
);
