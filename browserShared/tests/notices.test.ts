import { mkdtempSync, mkdirSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { expect, it } from "vitest";
import { bundleNotices, RUST_LICENSES_FILE } from "../scripts/third-party-notices";

it("requires an allowed license for every part of a bundled package's SPDX expression", () => {
  const root = mkdtempSync(join(tmpdir(), "receiver-notices-"));
  try {
    mkdirSync(join(root, "src/generated"), { recursive: true });
    writeFileSync(join(root, RUST_LICENSES_FILE), "[]");
    writeFileSync(join(root, "LICENSE"), "Sample text");
    const notices = () => bundleNotices(root, "web receiver", [root]);
    const manifest = (license?: string) =>
      writeFileSync(join(root, "package.json"), JSON.stringify({ name: "sample", version: "1", license }));
    manifest();
    expect(notices).toThrow("Disallowed bundled license");
    manifest("MIT OR LicenseRef-Unknown");
    expect(notices).toThrow("Disallowed bundled license");
    manifest("(Apache-2.0 AND BSD-3-Clause)");
    expect(notices()).toContain("Sample text");
  } finally {
    rmSync(root, { recursive: true, force: true });
  }
});
