import { readFileSync } from "node:fs";
import { describe, expect, it } from "vitest";
import { itemViewOf } from "../src/lib/page/messages";
import { parseResponse } from "../src/lib/protocol/messages";
import { entryIcon } from "../src/lib/ui/entryIcons";
import { fromBase64, toBase64 } from "@keyguard/browser-shared/bytes";
import { responseFields } from "./support/fixtures";

describe("item icons", () => {
  it("has a local path for every explicit choice in the app", () => {
    const source = new URL(
      "../../common/src/commonMain/kotlin/com/artemchep/keyguard/core/store/bitwarden/KeePassIcon.kt",
      import.meta.url,
    );
    const names = [...readFileSync(source, "utf8").matchAll(/^ {4}(\w+),$/gm)].map((match) => match[1]!);
    expect(names).toHaveLength(69);
    for (const name of names.slice(1)) expect(entryIcon(name)?.path, name).toBeTruthy();
    for (const name of ["Key", "__proto__", "constructor", "unknown"]) expect(entryIcon(name)).toBeNull();
  });

  it("keeps both the image and fallback in a login detail view", () => {
    const { response } = JSON.parse(
      readFileSync(new URL("../protocol/fixtures/suggest.json", import.meta.url), "utf8"),
    );
    const item = parseResponse("suggest", response).items[0]!;
    expect(item.icon).toEqual(responseFields("save_preview").icon);
    expect(itemViewOf(item, null, false).artwork).toEqual(item.icon);
  });

  it("accepts a desktop PNG with a standard sRGB chunk", () => {
    const { png } = parseResponse("save_preview", responseFields("save_preview")).icon!;
    const bytes = fromBase64(png!)!;
    const srgb = fromBase64("AAAAAXNSR0IArs4c6Q==")!;
    const image = toBase64(new Uint8Array([...bytes.slice(0, 33), ...srgb, ...bytes.slice(33)]));
    expect(parseResponse("save_preview", { icon: { png: image } }).icon?.png).toBe(image);
  });

  it("drops malformed, oversized and animated artwork without dropping the item", () => {
    const fields = responseFields("search");
    const [item] = fields.items as object[];
    const original = parseResponse("save_preview", responseFields("save_preview")).icon!;
    const bytes = fromBase64(original.png!)!;
    const oversized = bytes.slice();
    oversized[19] = 65;
    const animated = bytes.slice();
    animated.set(new TextEncoder().encode("acTL"), 37);
    for (const png of [
      "https://example.com/",
      "AAAA",
      "A".repeat(2736),
      toBase64(new Uint8Array(2049)),
      toBase64(oversized),
      toBase64(animated),
    ]) {
      const icon = { png, predefined: "World", uuid: "private" };
      const result = parseResponse("search", { ...fields, items: [{ ...item, icon }] });
      expect(result.items[0]?.icon).toEqual({ predefined: "World" });
    }
    for (const icon of [
      null,
      false,
      { predefined: 42 },
      { png: original.png!.slice(1) },
      { predefined: "__proto__" },
    ]) {
      expect(parseResponse("save_preview", { icon })).toEqual({});
    }
  });
});
