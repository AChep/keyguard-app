import { expect, it, vi } from "vitest";
import { SuiteUpgrade } from "../src/lib/background/suiteUpgrade";
import { confirmedPin } from "../src/lib/pairing/pin";
import type { HelloResponse } from "../src/lib/protocol/messages";
import { SIGNED, SUITES, XX } from "../src/lib/protocol/suites";

const appKey = new Uint8Array(32);
const handshake = { remoteStaticKey: appKey, handshakeHash: new Uint8Array(32) };
const hello: HelloResponse = {
  protocol: 2,
  capabilities: [],
  paired: false,
  vault: "locked",
  supported_suites: [6, 3],
  selected_suite: 6,
};

it("keeps a provisional key on its own transport until pairing or an explicit reset", async () => {
  const store = { setPairing: vi.fn() };
  const upgrades = new SuiteUpgrade(SUITES, store);
  const probe = (await upgrades.prepare("native", null))!;
  expect(await upgrades.negotiate(probe, handshake, hello)).toEqual({ kind: "reconnect" });
  const next = (await upgrades.prepare("native", null))!;
  expect(next.suite).toBe(SIGNED);
  expect(next.pinnedAppKey).toEqual(appKey);
  expect(upgrades.isBound("native")).toBe(true);
  const signed = { ...handshake, identity: { pin: "pin", purpose: "enroll" as const, offer: [6, 3] } };
  expect(await upgrades.negotiate(next, signed, hello)).toEqual({ kind: "ready", pairing: null });
  upgrades.complete("native", null);
  expect(upgrades.isBound("native")).toBe(false);
  expect(await upgrades.prepare("native", null)).toMatchObject({ suite: SIGNED, pinnedAppKey: appKey });
  expect(await upgrades.prepare("websocket", null)).toMatchObject({ suite: XX, pinnedAppKey: null });
  upgrades.clear("native");
  expect(await upgrades.prepare("native", null)).toMatchObject({ suite: XX, pinnedAppKey: null });
  expect(store.setPairing).not.toHaveBeenCalled();
});

it("retries a failed minimum write before a new handshake, even after clearing the offer", async () => {
  const store = { setPairing: vi.fn().mockRejectedValueOnce(new Error("full")) };
  const upgrades = new SuiteUpgrade(SUITES, store);
  const pairing = confirmedPin(appKey, XX);
  const probe = (await upgrades.prepare("native", pairing))!;
  await expect(upgrades.negotiate(probe, handshake, hello)).rejects.toThrow("full");
  upgrades.renegotiate("native");
  const pending = { kind: "pending", appKey, minimumSecurityGeneration: 3 };
  expect(await upgrades.prepare("native", pairing)).toMatchObject({ suite: SIGNED, pairing: pending });
  expect(store.setPairing.mock.calls).toEqual([
    [pending, "native"],
    [pending, "native"],
  ]);
});
