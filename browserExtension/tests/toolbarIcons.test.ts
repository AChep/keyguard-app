// The toolbar's state icons (src/lib/ui/toolbarIcons.ts, toolbarIconArt.ts):
// rendered at every size where the background looks for them, on tiles with the
// logo's gradient offsets.
import { readFileSync } from "node:fs";
import { describe, expect, it } from "vitest";
import { LOGO_GRADIENT_STOPS } from "../src/lib/ui/logo";
import { TOOLBAR_ICON_ART } from "../src/lib/ui/toolbarIconArt";
import { TOOLBAR_ICON_SIZES, TOOLBAR_ICONS, toolbarIconPaths } from "../src/lib/ui/toolbarIcons";

const PNG_SIGNATURE = [0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a];

/** The width and height of the PNG [file] under public/, from its IHDR chunk. */
function pngSize(file: string): { width: number; height: number } {
  const png = readFileSync(new URL(`../public/${file}`, import.meta.url));
  expect([...png.subarray(0, 8)], file).toEqual(PNG_SIGNATURE);
  expect(png.toString("latin1", 12, 16), file).toBe("IHDR");
  return { width: png.readUInt32BE(16), height: png.readUInt32BE(20) };
}

describe("toolbar icons", () => {
  it("has a file of every icon at every size", () => {
    for (const icon of TOOLBAR_ICONS) {
      for (const size of TOOLBAR_ICON_SIZES) {
        const file = toolbarIconPaths(icon)[size];
        expect(pngSize(file), file).toEqual({ width: size, height: size });
      }
    }
  });

  it("keeps the logo's gradient offsets on every tile", () => {
    const offsets = LOGO_GRADIENT_STOPS.map(([offset]) => offset);
    for (const icon of TOOLBAR_ICONS) {
      expect(
        TOOLBAR_ICON_ART[icon].gradient.map(([offset]) => offset),
        icon,
      ).toEqual(offsets);
    }
  });
});
