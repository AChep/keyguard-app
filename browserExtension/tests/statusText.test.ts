// The texts of call errors (src/lib/ui/statusText.ts): each refusal of a
// page has its own. And the toolbar button's icon of each status.
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { fakeBrowser } from "wxt/testing/fake-browser";
import type { ExtensionStatus, PairingProgress } from "../src/lib/background/api";
import { FILL_REFUSALS, parseDocumentResult } from "../src/lib/page/messages";
import { errorText, statusTitle, toolbarIcon, toolbarTitle } from "../src/lib/ui/statusText";
import type { ToolbarIcon } from "../src/lib/ui/toolbarIcons";

beforeEach(() => {
  // The key as the message: the texts tell which key they are.
  vi.spyOn(fakeBrowser.i18n, "getMessage").mockImplementation(((name: string) => name) as never);
});

afterEach(() => {
  vi.restoreAllMocks();
});

describe("error texts", () => {
  it("has a text of its own for every page refusal, which a document's answer may carry", () => {
    for (const refusal of FILL_REFUSALS) {
      expect(errorText(refusal), refusal).not.toBe("error_failed_unknown");
      expect(parseDocumentResult({ ok: false, reason: refusal }, "no_form"), refusal).toEqual({
        ok: false,
        reason: refusal,
      });
    }
    // A parent to check that can't be read fails closed.
    expect(parseDocumentResult({ ok: true, parent: { frame: "top", x: 1, y: 1 } }, "origin")).toEqual({
      ok: false,
      reason: "frame_unchecked",
    });
    expect(errorText("something_else")).toBe("error_failed_unknown");
  });

  it("has a text for codes that don't match over WebSocket", () => {
    expect(errorText("pairing_mismatch")).toBe("browser_extension_error_pairing_mismatch");
  });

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

  it("titles an unreachable WebSocket and shows it off, as an app that isn't running", () => {
    expect(statusTitle({ kind: "websocket_unavailable" })).toBe("browser_extension_websocket_unavailable_title");
    expect(toolbarIcon({ kind: "websocket_unavailable" })).toBe("off");
    expect(toolbarIcon({ kind: "app_unavailable" })).toBe("off");
  });
});

/** A status of every kind, with the toolbar icon it shows. */
const ICONS: { [K in ExtensionStatus["kind"]]: [Extract<ExtensionStatus, { kind: K }>, ToolbarIcon | null] } = {
  starting: [{ kind: "starting" }, null],
  connecting: [{ kind: "connecting" }, null],
  connector_missing: [{ kind: "connector_missing" }, "problem"],
  app_unavailable: [{ kind: "app_unavailable" }, "off"],
  websocket_unavailable: [{ kind: "websocket_unavailable" }, "off"],
  integration_disabled: [{ kind: "integration_disabled" }, "off"],
  update_required: [{ kind: "update_required" }, "problem"],
  extension_update_required: [{ kind: "extension_update_required" }, "problem"],
  app_update_required: [{ kind: "app_update_required" }, "problem"],
  unverified_host: [{ kind: "unverified_host" }, "security"],
  too_many_sessions: [{ kind: "too_many_sessions" }, "problem"],
  wasm_unavailable: [{ kind: "wasm_unavailable" }, "problem"],
  protocol_error: [{ kind: "protocol_error" }, "problem"],
  not_paired: [{ kind: "not_paired", pairing: { phase: "idle" }, webSocket: false }, "not_paired"],
  unconfirmed: [{ kind: "unconfirmed", confirmation: { phase: "idle" } }, "not_paired"],
  identity_conflict: [{ kind: "identity_conflict" }, "security"],
  identity_recovery: [{ kind: "identity_recovery", damage: "signing_seed" }, "security"],
  pinned_key_mismatch: [{ kind: "pinned_key_mismatch" }, "security"],
  locked: [{ kind: "locked", unlocking: false }, "locked"],
  unlocked: [{ kind: "unlocked" }, "ready"],
};

describe("toolbar icons", () => {
  it("identifies the key exchange only for connected browsers", () => {
    const message = vi.mocked(fakeBrowser.i18n.getMessage);
    toolbarTitle({ kind: "unlocked" }, "X25519 + ML-KEM-1024");
    expect(message).toHaveBeenLastCalledWith("browser_extension_key_exchange", ["X25519 + ML-KEM-1024"]);
    toolbarTitle({ kind: "locked", unlocking: false }, "X25519");
    expect(message).toHaveBeenLastCalledWith("browser_extension_key_exchange", ["X25519"]);
    expect(toolbarTitle({ kind: "connecting" }, "X25519 + ML-KEM-1024")).toBe(statusTitle({ kind: "connecting" }));
  });

  it("shows the icon of every status kind", () => {
    for (const [kind, [status, icon]] of Object.entries(ICONS)) {
      expect(toolbarIcon(status), kind).toBe(icon);
    }
  });

  it("keeps the icon shown while starting and connecting", () => {
    expect(toolbarIcon({ kind: "starting" })).toBeNull();
    expect(toolbarIcon({ kind: "connecting" })).toBeNull();
  });

  it("shows a vault as locked while it unlocks and after an unlock fails", () => {
    expect(toolbarIcon({ kind: "locked", unlocking: true })).toBe("locked");
    expect(toolbarIcon({ kind: "locked", unlocking: false, error: "user_denied" })).toBe("locked");
  });

  it("shows not paired in every phase of pairing, on both transports", () => {
    const phases: PairingProgress[] = [
      { phase: "idle" },
      { phase: "starting" },
      { phase: "confirm", code: "123456", matched: false },
      { phase: "confirm", code: "123456", matched: true },
      { phase: "failed", error: "user_denied" },
    ];
    for (const pairing of phases) {
      for (const webSocket of [false, true]) {
        expect(toolbarIcon({ kind: "not_paired", pairing, webSocket }), JSON.stringify(pairing)).toBe("not_paired");
      }
    }
  });
});
