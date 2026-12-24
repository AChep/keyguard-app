// The inline menu of a field that takes a public SSH or GPG key: the app's
// keys of the field's kind, and the fill of the picked one into the field.
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { fakeBrowser } from "wxt/testing/fake-browser";
import { MENU_PORT } from "../src/lib/page/messages";
import type { KeySuggestion } from "../src/lib/protocol/messages";
import { ProtocolError } from "../src/lib/protocol/session";
import {
  contentSender,
  docOf,
  FakePort,
  finish,
  fromContent,
  LOGIN_URL,
  pageSender,
  settle,
  setup,
} from "./support/pages";
import { SSH_KEY as KEY } from "./support/forms";

const KEYS: KeySuggestion[] = [
  {
    handle: "k1",
    icon: { predefined: "TerminalEncrypted" },
    name: "Work laptop",
    account: "Personal",
    fingerprint: "SHA256:nThbg6kXUpJWGl7E1IGOCspRomTxdCARLviKw6E5SY8",
    reprompt: false,
  },
  { handle: "k2", name: "Deploy key", account: "Work", reprompt: true },
];

beforeEach(() => {
  fakeBrowser.reset();
  vi.useFakeTimers({ toFake: ["setTimeout", "clearTimeout"] });
});

afterEach(() => {
  vi.useRealTimers();
});

/** A background whose app has [keys], and fills each with [KEY]. */
function withKeys(keys = KEYS, capabilities = ["keys"]) {
  const context = setup({ capabilities: capabilities as never });
  context.state.app = (request) => {
    if (request.type === "suggest_keys") return { blocked: false, truncated: false, items: keys };
    if (request.type === "fill_key") return { public_key: KEY, name: "Work laptop" };
    return undefined;
  };
  const answer = context.state.contentScript;
  context.state.contentScript = (message, target) =>
    message.kind === "fill_key" ? { ok: true } : answer(message, target);
  return context;
}

describe("keys in the inline menu", () => {
  it("drops a public key when the same session locks and unlocks during approval", async () => {
    const { openMenu, state, pages, sent, requests } = withKeys();
    const { port } = await openMenu("ssh-key");
    const app = state.app;
    state.app = (request) => {
      if (request.type === "fill_key") {
        state.status = { kind: "locked", unlocking: false };
        pages.statusChanged();
        state.status = { kind: "unlocked" };
        pages.statusChanged();
      }
      return app(request);
    };
    port.emit({ kind: "fill_key", handle: "k1" });
    await settle();
    expect(requests.some((r) => r.type === "fill_key")).toBe(true);
    expect(sent.some((it) => it.message.kind === "fill_key")).toBe(false);
  });

  it("lists the keys of the field's kind, and fills the picked one into the frame and document", async () => {
    const { openMenu, requests, sent } = withKeys();
    const { port } = await openMenu("ssh-key");
    expect(requests).toEqual([{ type: "suggest_keys", include_icons: true, url: LOGIN_URL, kind: "ssh" }]);
    expect(port.lastView()).toEqual({ kind: "keys", role: "ssh-key", items: KEYS });

    port.emit({ kind: "fill_key", handle: "k1" });
    await settle();
    expect(requests.at(-1)).toEqual({ type: "fill_key", handle: "k1", url: LOGIN_URL });
    // The menu ends with the fill.
    expect(sent.map((it) => it.message.kind)).toEqual(["guard", "fill_key", "menu_close"]);
    expect(sent[1]).toMatchObject({ tabId: 7, target: { frameId: 3, documentId: "doc-3" } });
    expect(sent[1]!.message).toEqual({
      kind: "fill_key",
      writeId: expect.any(String),
      doc: docOf(contentSender()),
      origin: "https://login.example.com",
      role: "ssh-key",
      key: KEY,
      name: "Work laptop",
    });
  });

  it("asks for GPG keys for a GPG key field", async () => {
    const { openMenu, requests } = withKeys();
    const { port } = await openMenu("gpg-key");
    expect(requests).toEqual([{ type: "suggest_keys", include_icons: true, url: LOGIN_URL, kind: "gpg" }]);
    expect(port.lastView()).toMatchObject({ kind: "keys", role: "gpg-key" });
  });

  it("tells the app of a private window, and of the page around a frame of another site", async () => {
    const privately = withKeys();
    const incognito = contentSender({ tab: { id: 7, url: LOGIN_URL, incognito: true } });
    const { port } = await privately.openMenu("ssh-key", incognito);
    port.emit({ kind: "fill_key", handle: "k1" });
    await settle();
    expect(privately.requests).toEqual([
      { type: "suggest_keys", include_icons: true, url: LOGIN_URL, kind: "ssh", private_window: true },
      { type: "fill_key", handle: "k1", url: LOGIN_URL, private_window: true },
    ]);

    const embedded = withKeys();
    const frame = "https://keys.example.net/frame";
    const opened = await embedded.openMenu(
      "ssh-key",
      contentSender({ url: frame, origin: "https://keys.example.net" }),
    );
    opened.port.emit({ kind: "fill_key", handle: "k1" });
    await settle();
    expect(embedded.requests).toEqual([
      { type: "suggest_keys", include_icons: true, url: frame, kind: "ssh" },
      { type: "fill_key", handle: "k1", url: frame, top_origin: "https://login.example.com" },
    ]);
  });

  it("refuses a handle it didn't list, without asking the app", async () => {
    const { openMenu, requests, sent } = withKeys();
    const { port } = await openMenu("ssh-key");
    port.emit({ kind: "fill_key", handle: "other" });
    await settle();
    expect(port.posted).toContainEqual({ kind: "error", error: "invalid_request" });
    expect(requests.map((it) => it.type)).toEqual(["suggest_keys"]);
    expect(sent).toEqual([]);
  });

  it("cancels a key write in the document when the menu closes", async () => {
    const { openMenu, state, sent } = withKeys();
    const pending = Promise.withResolvers<{ ok: false; reason: "field_gone" }>();
    state.contentScript = (message) => (message.kind === "fill_key" ? pending.promise : { ok: true });
    const { port } = await openMenu("ssh-key");
    port.emit({ kind: "fill_key", handle: "k1" });
    await settle();
    const write = sent.find(({ message }) => message.kind === "fill_key")!.message;
    port.close();
    await settle();
    pending.resolve({ ok: false, reason: "field_gone" });
    await settle();
    expect(write).toHaveProperty("writeId", expect.any(String));
    expect(sent.map(({ message }) => message)).toContainEqual(
      expect.objectContaining({ kind: "cancel_fill", writeId: "writeId" in write && write.writeId }),
    );
  });

  it("shows why the page refused the key, and why the app did", async () => {
    const { openMenu, state } = withKeys();
    state.contentScript = (message) =>
      message.kind === "fill_key" ? { ok: false, reason: "field_gone" } : { ok: true };
    const { port } = await openMenu("ssh-key");
    port.emit({ kind: "fill_key", handle: "k1" });
    await settle();
    expect(port.posted).toContainEqual({ kind: "error", error: "field_gone" });

    state.app = (request) =>
      request.type === "fill_key"
        ? new ProtocolError("user_denied")
        : { blocked: false, truncated: false, items: KEYS };
    port.emit({ kind: "fill_key", handle: "k1" });
    await settle();
    expect(port.posted).toContainEqual({ kind: "error", error: "user_denied" });
  });

  it("shows a blocked site, an empty vault, and an app without keys", async () => {
    const blocked = withKeys();
    blocked.state.app = () => ({ blocked: true, truncated: false, items: [] });
    expect((await blocked.openMenu("ssh-key")).port.lastView()).toEqual({ kind: "blocked", host: "login.example.com" });

    const empty = withKeys([]);
    expect((await empty.openMenu("ssh-key")).port.lastView()).toEqual({ kind: "keys", role: "ssh-key", items: [] });

    const old = withKeys(KEYS, ["save"]);
    const { port } = await old.openMenu("ssh-key");
    expect(port.posted).toContainEqual({ kind: "error", error: "not_supported" });
    expect(old.requests).toEqual([]);
  });

  it("opens by itself only with keys to fill", async () => {
    const target = { id: "f".repeat(32), role: "ssh-key", webauthn: false, url: LOGIN_URL };
    const prepare = { ...target, kind: "menu_prepare" };

    const old = withKeys(KEYS, ["save"]);
    await old.options.setOptions({ autoShowInlineMenu: true });
    expect(await finish(fromContent(old.pages, prepare))).toBe(false);
    expect(old.requests).toEqual([]);

    const empty = withKeys([]);
    await empty.options.setOptions({ autoShowInlineMenu: true });
    expect(await finish(fromContent(empty.pages, prepare))).toBe(false);

    const blocked = withKeys();
    blocked.state.app = () => ({ blocked: true, truncated: false, items: [] });
    await blocked.options.setOptions({ autoShowInlineMenu: true });
    expect(await finish(fromContent(blocked.pages, prepare))).toBe(false);

    const { pages, options, requests } = withKeys();
    await options.setOptions({ autoShowInlineMenu: true });
    expect(await finish(fromContent(pages, prepare))).toBe(true);
    const result = (await fromContent(pages, { ...target, kind: "menu_open", trigger: "focus" })) as {
      token: string;
    };
    const port = new FakePort(MENU_PORT, pageSender("/inline-menu.html"));
    pages.connect(port);
    port.emit({ kind: "bind", token: result.token });
    await settle();
    // The menu takes the keys the preparation asked for.
    expect(port.views()).toEqual([{ kind: "keys", role: "ssh-key", items: KEYS }]);
    expect(requests).toHaveLength(1);
  });
});
