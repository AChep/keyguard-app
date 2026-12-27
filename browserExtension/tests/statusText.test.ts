// The texts of the statuses and of a refused popup (src/lib/ui/statusText.ts),
// and the toolbar button's title and icon.
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { fakeBrowser } from "wxt/testing/fake-browser";
import { errorText, statusTitle, toolbarIcon, toolbarTitle } from "../src/lib/ui/statusText";

beforeEach(() => {
  // The key as the message: the texts tell which key they are.
  vi.spyOn(fakeBrowser.i18n, "getMessage").mockImplementation(((name: string) => name) as never);
});

afterEach(() => {
  vi.restoreAllMocks();
});

describe("error texts", () => {
  it("shows toolbar instructions when the browser refuses to open the popup", () => {
    expect(errorText("popup_unavailable")).toBe("browser_extension_error_popup_unavailable");
  });
});

describe("status texts", () => {
  it.each([false, true])("distinguishes an existing pairing from first-time setup (WebSocket %s)", (webSocket) => {
    const pairing = { kind: "not_paired", pairing: { phase: "idle" }, webSocket, signed: true } as const;
    expect(statusTitle(pairing)).toBe("browser_extension_not_paired_title");
    const migration = { ...pairing, upgrading: true } as const;
    expect(statusTitle(migration)).toBe("browser_extension_verify_pairing_title");
    expect(toolbarTitle(migration)).toBe(statusTitle(migration));
  });
});

describe("toolbar icons", () => {
  it("identifies the key exchange only for connected browsers", () => {
    const message = vi.mocked(fakeBrowser.i18n.getMessage);
    toolbarTitle({ kind: "unlocked" }, "X25519 + ML-KEM-1024");
    expect(message).toHaveBeenLastCalledWith("browser_extension_key_exchange", ["X25519 + ML-KEM-1024"]);
    toolbarTitle({ kind: "locked", unlocking: false }, "X25519");
    expect(message).toHaveBeenLastCalledWith("browser_extension_key_exchange", ["X25519"]);
    expect(toolbarTitle({ kind: "connecting" }, "X25519 + ML-KEM-1024")).toBe(statusTitle({ kind: "connecting" }));
  });

  it("keeps the icon shown while starting and connecting", () => {
    expect(toolbarIcon({ kind: "starting" })).toBeNull();
    expect(toolbarIcon({ kind: "connecting" })).toBeNull();
  });
});
