import { describe, expect, it } from "vitest";
import { destinations, firstDestination, webLink, backgroundClick } from "../src/lib/ui/links";
import { isCopyAction, popupActions, popupKey } from "../src/lib/ui/popupKeys";

describe("links in the popup", () => {
  it("keeps saved order and exact paths, skipping patterns and duplicate destinations", () => {
    const item = {
      uris: [
        "androidapp://app",
        "https://example.org/.*",
        " https://example.org/mail?q=1#inbox ",
        "https://example.org/mail?q=1#inbox",
        "http://localhost:8080",
      ],
      regex_uris: [1],
    };
    expect(destinations(item).map((url) => url.href)).toEqual([
      "https://example.org/mail?q=1#inbox",
      "http://localhost:8080/",
    ]);
    expect(firstDestination(item)?.href).toBe("https://example.org/mail?q=1#inbox");
    expect(webLink(item, 1)).toBeNull();
    expect(webLink(item, 2)?.host).toBe("example.org");
  });
  it("only offers explicit web URLs without embedded credentials", () => {
    for (const value of [
      "javascript:void(0)",
      "data:text/plain,x",
      "mailto:a@b.com",
      "example.com",
      "file:///private",
      "//example.org",
      "http:foo",
      "https:///a",
      "https://.",
      "https://example.org:bad",
      "https://alice@example.org",
      "https://alice:pw@example.org",
    ]) {
      expect(webLink({ uris: [value] }, 0), value).toBeNull();
    }
    expect(destinations({})).toEqual([]);
    expect(firstDestination({})).toBeUndefined();
  });
  it("keeps opening separate from filling and copying", () => {
    const login = { has_password: true, has_totp: false };
    expect(popupActions({ ...login, uris: ["https://example.org"] })).toEqual(["fill", "open", "copy_password"]);
    expect(popupActions({ ...login, uris: ["androidapp://example"] })).toEqual(["fill", "copy_password"]);
    expect(isCopyAction("open")).toBe(false);
    const input = { key: "Enter", code: "Enter", shiftKey: true, ctrlKey: false, altKey: false, metaKey: false };
    const context = { mac: false, inField: true, hasSelection: false };
    expect(popupKey(input, context)).toEqual({ kind: "action", action: "open" });
    expect(popupKey(input, { ...context, inField: false })).toBeNull();
  });
  it("opens in the background only on a modified or middle click", () => {
    for (const event of [{ button: 1 }, { ctrlKey: true }, { metaKey: true }])
      expect(backgroundClick({ button: 0, metaKey: false, ctrlKey: false, ...event } as MouseEvent)).toBe(true);
    expect(backgroundClick({ button: 0, metaKey: false, ctrlKey: false } as MouseEvent)).toBe(false);
  });
});
