import { describe, it, expect } from "vitest";
import { BrowserSuites, SUITES, XX, SIGNED, validOffer } from "../src/lib/protocol/suites";
import { prologue } from "../src/lib/protocol/session";
import { toHex } from "@keyguard/browser-shared/bytes";
import { suiteRegistry } from "./support/vectors";

const future = { ...SIGNED, id: 1, generation: 4, prefix: "test-only" };
const enabled = new BrowserSuites([SIGNED, future, XX]);
const hello = { protocol: 2, capabilities: [], paired: false, vault: "locked" as const };

describe("suite agility", () => {
  it("starts with compatible discovery and honors a signed pairing's minimum", () => {
    const start = SUITES.initial();
    expect(start).toBe(XX);
    expect(SUITES.negotiate(start, hello)?.suite).toBe(XX);
    expect(SUITES.negotiate(start, { ...hello, supported_suites: [5, 3], selected_suite: 5 })).toBeNull();
    expect(SUITES.negotiate(start, { ...hello, supported_suites: [6, 3], selected_suite: 6 })?.suite).toBe(SIGNED);
    const enrolled = SUITES.initial(SIGNED.generation);
    expect(enrolled).toBe(SIGNED);
    expect(SUITES.negotiate(enrolled, hello)).toBeNull();
  });

  it("matches the shared registry and upgrade frame", () => {
    expect(
      SUITES.enabled.map(({ id, generation, prefix, pattern, identity }) => ({
        id,
        generation,
        prefix,
        pattern,
        identity,
      })),
    ).toEqual(
      suiteRegistry.suites.map(({ id, generation, prefix, pattern, identity }) => ({
        id,
        generation,
        prefix,
        pattern,
        identity,
      })),
    );
    expect(toHex(SUITES.negotiate(XX, { ...hello, supported_suites: [6, 3], selected_suite: 6 })!.binding)).toBe(
      suiteRegistry.upgrade,
    );
  });

  it("selects a future generation independently of wire ID and offer order", () => {
    const reply = { ...hello, supported_suites: [3, 1, 6], selected_suite: 1 };
    const choice = enabled.negotiate(SIGNED, reply)!;
    expect(choice.suite).toBe(future);
    expect([...choice.binding]).toEqual([0, 1, 3, 6, 1, 3, 3, 3, 1, 6]);
    expect(enabled.negotiate(future, reply)).toEqual(choice);
    expect(enabled.initial(4, 1)).toBe(future);
    expect(enabled.initial(4, 6)).toBe(future);
    expect(enabled.negotiate(SIGNED, { ...reply, selected_suite: 6 })).toBeNull();
    expect(enabled.select([3, 6], 4)).toBeUndefined();
    expect(new BrowserSuites([SIGNED, XX]).select([1, 6], 2)).toBe(SIGNED);
  });

  it("binds both offers and the selected suite, including unknown IDs", () => {
    const reply = { ...hello, supported_suites: [8, 6, 3], selected_suite: 6 };
    const choice = SUITES.negotiate(XX, reply)!;
    expect([...choice.binding]).toEqual([0, 6, 2, 6, 3, 3, 8, 6, 3]);
    expect(prologue("origin", choice.suite, choice.binding)).toEqual(
      new Uint8Array([
        ...new TextEncoder().encode("keyguard-browser/v3\n"),
        ...choice.binding,
        ...new TextEncoder().encode("origin"),
      ]),
    );
    expect(SUITES.negotiate(SIGNED, hello)).toBeNull();
    expect(SUITES.negotiate(XX, { ...hello, selected_suite: 3 })).toBeNull();
    expect(SUITES.negotiate(XX, { ...hello, supported_suites: [3] })).toBeNull();
  });

  it("never uses a cached or disabled suite below policy", () => {
    expect(SUITES.initial(2, 5)).toBe(SIGNED);
    expect(SUITES.initial(2, 3)).toBe(SIGNED);
    expect(SUITES.initial(2, 99)).toBe(SIGNED);
    expect(new BrowserSuites([SIGNED]).initial(1, 3)).toBe(SIGNED);
    expect(() => new BrowserSuites([XX]).initial(2, 5)).toThrow();
    expect(() => SUITES.initial(99, 5)).toThrow();
  });

  it("allows a reply without offers only on the legacy suite", () => {
    const old = { ...hello, capabilities: ["noise_xx_hfs"] };
    expect(SUITES.negotiate(XX, old)).toEqual({ suite: XX, binding: new Uint8Array() });
    expect(SUITES.negotiate(SIGNED, old)).toBeNull();
    expect(enabled.negotiate(future, old)).toBeNull();
    expect(new BrowserSuites([SIGNED]).negotiate(XX, old)).toBeNull();
  });

  it("uses the extension order for tied suites and requires one identity profile per generation", () => {
    const replacement = { ...SIGNED, id: 9, prefix: "test-only" };
    const suites = new BrowserSuites([replacement, SIGNED]);
    const reply = { ...hello, supported_suites: [6, 9], selected_suite: 9 };
    expect(suites.negotiate(SIGNED, reply)?.suite).toBe(replacement);
    expect(suites.negotiate(SIGNED, { ...reply, selected_suite: 6 })).toBeNull();
    expect(() => new BrowserSuites([{ ...replacement, identity: XX.identity }, SIGNED])).toThrow();
  });

  it("rejects invalid offers", () => {
    for (const ids of [[], [0], [3, 3], [-1], [256], [1.5], Array.from({ length: 17 }, (_, i) => i + 1)]) {
      expect(validOffer(ids)).toBe(false);
    }
  });
});
