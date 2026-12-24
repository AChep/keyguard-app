// Safari's app extension: the popover where `action.openPopup()` can't open the popup.
import { describe, expect, it } from "vitest";
import { openActionPopup, openPopupOrPopover, type AppexMessage } from "../src/lib/native/appex";

function fakeAppex(reply: unknown = { ok: true }) {
  const sent: AppexMessage[] = [];
  const send = async (application: string, message: AppexMessage) => {
    expect(application).toBe("com.artemchep.keyguard");
    sent.push(message);
    return reply;
  };
  return { sent, send };
}

describe("openPopupOrPopover", () => {
  it("opens the popup where the browser can", async () => {
    const { sent, send } = fakeAppex();
    let opened = 0;
    await openPopupOrPopover({ openPopup: async () => void opened++ }, send);
    expect(opened).toBe(1);
    expect(sent).toEqual([]);
  });

  it("opens the popover without `openPopup`, or when it fails", async () => {
    const { sent, send } = fakeAppex();
    await openPopupOrPopover({}, send);
    await openPopupOrPopover({ openPopup: () => Promise.reject(new Error("No active window")) }, send);
    expect(sent).toEqual([{ command: "showPopover" }, { command: "showPopover" }]);
  });

  it("fails when the popover didn't open either", async () => {
    await expect(openPopupOrPopover({}, fakeAppex({ ok: false, error: "no_window" }).send)).rejects.toThrow();
    await expect(openPopupOrPopover({}, () => Promise.reject(new Error("No handler")))).rejects.toThrow();
  });
});

describe("openActionPopup", () => {
  function fakeBrowser(openPopup: (...args: unknown[]) => Promise<void>) {
    const { sent, send } = fakeAppex();
    return { sent, api: { action: { openPopup }, runtime: { sendNativeMessage: send } } };
  }

  it("opens the popup, and never messages the handler outside Safari", async () => {
    const { sent, api } = fakeBrowser(() => Promise.reject(new Error("No active window")));
    await expect(openActionPopup(api, false)).rejects.toThrow();
    expect(sent).toEqual([]);
  });

  it("opens the popup in the given window, on Safari too", async () => {
    for (const safari of [false, true]) {
      const options: unknown[] = [];
      const { sent, api } = fakeBrowser(async (...args: unknown[]) => void options.push(...args));
      await openActionPopup(api, safari, 7);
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
});
