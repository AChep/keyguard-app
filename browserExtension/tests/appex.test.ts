// Safari's app extension: the popover where `action.openPopup()` can't open the popup.
import { describe, expect, it } from "vitest";
import { openActionPopup, type AppexMessage } from "../src/lib/native/appex";

const target = { windowId: 7, tabId: 3, current: () => true };

function fakeBrowser(openPopup?: (...args: unknown[]) => Promise<void>, reply: unknown = { ok: true }) {
  const sent: AppexMessage[] = [];
  const sendNativeMessage = async (application: string, message: AppexMessage) => {
    expect(application).toBe("com.artemchep.keyguard");
    sent.push(message);
    if (reply instanceof Error) throw reply;
    return reply;
  };
  const windows = {
    getLastFocused: async () => ({ id: 7, focused: true, tabs: [{ id: 3, active: true }] }),
  };
  return { sent, api: { action: { openPopup }, runtime: { sendNativeMessage }, windows } };
}

describe("openActionPopup", () => {
  it("opens the popover on Safari without openPopup", async () => {
    const { sent, api } = fakeBrowser();
    await openActionPopup(api, true);
    expect(sent).toEqual([{ command: "showPopover" }]);
  });

  it("fails when the popover didn't open either", async () => {
    for (const reply of [{ ok: false, error: "no_window" }, new Error("No handler")]) {
      await expect(openActionPopup(fakeBrowser(undefined, reply).api, true)).rejects.toThrow();
    }
  });

  it("never messages the handler outside Safari", async () => {
    for (const openPopup of [undefined, () => Promise.reject(new Error("No active window"))]) {
      const { sent, api } = fakeBrowser(openPopup);
      await expect(openActionPopup(api, false)).rejects.toThrow();
      expect(sent).toEqual([]);
    }
  });

  it("opens the popup in the given window, on Safari too", async () => {
    for (const safari of [false, true]) {
      const options: unknown[] = [];
      const { sent, api } = fakeBrowser(async (...args: unknown[]) => void options.push(...args));
      await openActionPopup(api, safari, target);
      await openActionPopup(api, safari);
      expect(options, String(safari)).toEqual([{ windowId: 7 }, undefined]);
      expect(sent).toEqual([]);
    }
  });

  it("opens the popover on Safari when the popup fails", async () => {
    const { sent, api } = fakeBrowser(() => Promise.reject(new Error("No active window")));
    await openActionPopup(api, true);
    expect(sent).toEqual([{ command: "showPopover" }]);
  });

  it("only falls back to Safari's active window if it is still the requested one", async () => {
    const { sent, api } = fakeBrowser(() => Promise.reject(new Error("Popup unavailable")));
    await openActionPopup(api, true, { ...target, windowId: 8 });
    expect(sent).toEqual([]);
    await openActionPopup(api, true, target);
    expect(sent).toEqual([{ command: "showPopover" }]);
  });

  it("skips Safari's popover if the requested window closed", async () => {
    const { sent, api } = fakeBrowser();
    api.windows.getLastFocused = async () => {
      throw new Error("No window with that id");
    };
    await openActionPopup(api, true, target);
    expect(sent).toEqual([]);
  });

  it.each(["menu closed", "tab switched", "window lost focus"])(
    "skips Safari's delayed fallback when the %s",
    async (change) => {
      const tab = { id: 3, active: true };
      const win = { id: 7, focused: true, tabs: [tab] };
      let current = true;
      const { sent, api } = fakeBrowser(async () => {
        if (change === "menu closed") current = false;
        else if (change === "tab switched") tab.active = false;
        else win.focused = false;
        throw new Error("Popup unavailable");
      });
      api.windows.getLastFocused = async () => win;
      await openActionPopup(api, true, { ...target, current: () => current });
      expect(sent).toEqual([]);
    },
  );
});
