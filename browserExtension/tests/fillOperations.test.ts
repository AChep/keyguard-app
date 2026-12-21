import { describe, expect, it } from "vitest";
import type { ExtensionStatus } from "../src/lib/background/api";
import { FillOperations } from "../src/lib/background/fillOperations";
import type { SignInSelection } from "../src/lib/background/signIn";

function setup() {
  const app = { sessionId: 1, snapshot: { kind: "unlocked" } as ExtensionStatus };
  const fills = new FillOperations(app);
  const selection = (tabId = 7): SignInSelection => ({
    kind: "selection",
    tabId,
    sessionId: app.sessionId,
    abort: new AbortController(),
    allowOtp: true,
  });
  return { app, fills, selection };
}

describe("tab fill ownership", () => {
  it("keeps the owner while a shortcut might open a picker, until it claims the tab", () => {
    const { fills, selection } = setup();
    const login = selection();
    fills.activate(login);
    const shortcut = selection();
    fills.park(shortcut);
    expect(fills.current(login)).toBe(true);
    fills.activate(shortcut);
    fills.end(login);
    expect(login.abort.signal.aborted).toBe(true);
    expect(fills.current(shortcut)).toBe(true);
  });

  it("retires an earlier owner and pending shortcut on the selected tab only", async () => {
    const { fills, selection } = setup();
    const login = selection();
    const other = selection(8);
    const shortcut = selection();
    fills.activate(login);
    fills.activate(other);
    fills.park(shortcut);
    await fills.run(7, async (signal) => {
      expect(login.abort.signal.aborted).toBe(true);
      expect(shortcut.abort.signal.aborted).toBe(true);
      expect(signal.aborted).toBe(false);
      expect(fills.current(other)).toBe(true);
    });
    expect(fills.get(7)).toBeUndefined();
  });

  it("allows generating a password while locked without allowing a vault fill", async () => {
    const { app, fills } = setup();
    app.snapshot = { kind: "locked", unlocking: false };
    await expect(fills.run(7, async () => true)).rejects.toMatchObject({ code: "vault_locked" });
    expect(await fills.run(7, async (signal) => !signal.aborted, "generate")).toBe(true);
  });

  it.each(["lock", "session", "close"])("retires the active write on %s", async (reason) => {
    const { app, fills } = setup();
    await fills.run(7, async (signal) => {
      if (reason === "lock") app.snapshot = { kind: "locked", unlocking: false };
      if (reason === "session") app.sessionId++;
      if (reason === "close") fills.tabRemoved(7);
      fills.statusChanged();
      app.snapshot = { kind: "unlocked" };
      fills.statusChanged();
      expect(signal.aborted).toBe(true);
      expect(fills.get(7)).toBeUndefined();
    });
  });
});
