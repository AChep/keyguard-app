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
  it.each([
    ["storage", "browser_extension_pairing_storage_title"],
    ["private_browsing", "browser_extension_private_browsing_title"],
    ["crypto", "browser_extension_crypto_failed_title"],
    ["handshake", "browser_extension_handshake_failed_title"],
    ["handshake_timeout", "browser_extension_handshake_timeout_title"],
    ["identity_interrupted", "browser_extension_identity_interrupted_title"],
    ["suite", "browser_extension_suite_error_title"],
    [undefined, "browser_extension_error_disconnected"],
  ] as const)("uses the same %s error title in the popup and toolbar", (reason, title) => {
    const status = reason ? ({ kind: "protocol_error", reason } as const) : ({ kind: "protocol_error" } as const);
    expect(statusTitle(status)).toBe(title);
    expect(toolbarTitle(status)).toBe(title);
  });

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
