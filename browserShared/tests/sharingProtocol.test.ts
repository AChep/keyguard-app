import { expect, it } from "vitest";
import { decodeText, hello, negotiate, prologue, qrExtensions, WEB_LIMITS } from "../src/sharing/protocol";

it("accepts a supported older session version and only offered capabilities", () => {
  const offer = { ...hello("B1"), version: 3, capabilities: ["future", "another"] };
  const reply = { type: "hello_ack", profile: "B1", version: 1, capabilities: ["future"] };
  expect(negotiate(offer, { ...reply, meta: { newHint: true } })).toEqual({ version: 1, capabilities: ["future"] });
  for (const change of [
    { version: 4 },
    { capabilities: ["future", "future"] },
    { capabilities: ["unknown"] },
    { capabilities: ["another", "future"] },
    { meta: 1 },
  ]) {
    expect(() => negotiate(offer, { ...reply, ...change })).toThrow();
  }
  expect(() => negotiate({ ...offer, min: 2 }, reply)).toThrow();
});

it("does not allow a phone to raise receiver limits or omit them", () => {
  const offer = hello("W1");
  const reply = { type: "hello_ack", profile: "W1", version: 1, capabilities: [] };
  expect(() => negotiate(offer, reply)).toThrow();
  for (const [key, value] of Object.entries(WEB_LIMITS)) {
    for (const invalid of [value + 1, 0, -1, 1.5, "1", null]) {
      expect(() => negotiate(offer, { ...reply, limits: { ...WEB_LIMITS, [key]: invalid } })).toThrow();
    }
    const limits = { ...WEB_LIMITS, [key]: 1 };
    expect(negotiate(offer, { ...reply, limits }).limits).toEqual(limits);
  }
});

it("uses the same bounded QR extension encoding and handshake context as the scanner", () => {
  expect(qrExtensions(new Map())).toBe("");
  const suffix = qrExtensions(new Map([[1, Uint8Array.of(42)]]));
  expect(suffix).toBe(":AQABKg==");
  expect(decodeText(prologue("B1", 1900000000000, "test", suffix))).toBe(
    "keyguard-share/browser-fill/v1/4/phone-initiator/1900000000000/test:AQABKg==",
  );
  expect(() => qrExtensions(new Map([[128, Uint8Array.of(42)]]))).toThrow();
  expect(() => qrExtensions(new Map([[1, new Uint8Array(254)]]))).toThrow();
});
