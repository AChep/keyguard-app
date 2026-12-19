import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { fakeBrowser } from "wxt/testing/fake-browser";
import { TOKEN_TTL_MS } from "../src/lib/background/pages";
import { MAX_MENU_QUERY, MENU_PORT, parseContentRequest } from "../src/lib/page/messages";
import {
  contentSender,
  docOf,
  FakePort,
  fromContent,
  item,
  LOGIN_URL,
  pageSender,
  setup,
  settle,
} from "./support/pages";

beforeEach(() => {
  fakeBrowser.reset();
  vi.useFakeTimers({ toFake: ["setTimeout", "clearTimeout"] });
});
afterEach(() => vi.useRealTimers());

const frame = {
  tabId: 7,
  frameId: 3,
  documentId: "doc-3",
  doc: docOf(contentSender()),
  url: LOGIN_URL,
  origin: new URL(LOGIN_URL).origin,
};
const id = "a".repeat(32);
const target = { id, url: LOGIN_URL, role: "username", webauthn: false };
const prepare = { ...target, kind: "menu_prepare" };
const open = { ...target, kind: "menu_open", trigger: "focus" };
const filter = (query: string) => ({ kind: "menu_filter", id, query });

async function automatic() {
  const context = setup({ capabilities: ["passkeys"] });
  await context.options.setOptions({ autoShowInlineMenu: true });
  return context;
}

async function bind(pages: ReturnType<typeof setup>["pages"], result: unknown) {
  const port = new FakePort(MENU_PORT, pageSender("/inline-menu.html"));
  pages.connect(port);
  port.emit({ kind: "bind", token: (result as { token: string }).token });
  await settle();
  return port;
}

describe("preparing the inline menu", () => {
  it("leaves an upgraded installation and a locked vault quiet", async () => {
    const { pages, state, requests, options } = setup();
    expect(await fromContent(pages, prepare)).not.toBe(true);
    await options.setOptions({ autoShowInlineMenu: true });
    state.status = { kind: "locked", unlocking: false };
    expect(await fromContent(pages, prepare)).toBe(false);
    expect(requests).toEqual([]);
    expect(state.unlocks).toBe(0);
    expect(pages.busy).toBe(false);
  });

  it("offers the recent account on OTP focus even when the new page has no matches", async () => {
    const ctx = await automatic();
    const login = await ctx.openMenu("current-password");
    login.port.emit({ kind: "fill", handle: "h1" });
    await settle();
    ctx.state.suggest = [];
    expect(await fromContent(ctx.pages, { ...prepare, role: "otp" })).toBe(true);
    const port = await bind(ctx.pages, await fromContent(ctx.pages, { ...open, role: "otp" }));
    expect(port.lastView()).toMatchObject({ kind: "items", totp: { handle: "h1", username: "ann" }, items: [] });
    expect(ctx.requests.some((r) => r.type === "totp")).toBe(false);
  });

  it("skips empty, suggested-only, blocked and failed responses and unrelated OTPs", async () => {
    const { pages, state } = await automatic();
    state.suggest = [];
    expect(await fromContent(pages, prepare)).toBe(false);
    state.suggest = [item("weak", { matched: false })];
    expect(await fromContent(pages, prepare)).toBe(false);
    state.suggest = [item("login")];
    expect(await fromContent(pages, { ...prepare, role: "otp" })).toBe(false);
    state.app = () => ({ blocked: true, items: state.suggest });
    expect(await fromContent(pages, prepare)).toBe(false);
    state.app = () => new Error("offline");
    expect(await fromContent(pages, prepare)).toBe(false);
    expect(await fromContent(pages, open)).toBeNull();
    expect(pages.busy).toBe(false);
  });

  it.each(["bind", "cancel"])("releases the pending menu timer on %s", async (action) => {
    const { pages } = await automatic();
    const before = vi.getTimerCount();
    expect(await fromContent(pages, prepare)).toBe(true);
    const tokens = await fromContent(pages, open);
    expect(vi.getTimerCount()).toBeGreaterThan(before);
    if (action === "bind") await bind(pages, tokens);
    else await fromContent(pages, { kind: "menu_cancel", id });
    expect(vi.getTimerCount()).toBe(before);
  });

  it("reuses the initial response, skips loading, and closes when locked", async () => {
    const { pages, state, requests } = await automatic();
    expect(await fromContent(pages, prepare)).toBe(true);
    const port = await bind(pages, await fromContent(pages, open));
    expect(port.views().map((view) => view.kind)).toEqual(["items"]);
    expect(requests).toHaveLength(1);
    state.status = { kind: "locked", unlocking: false };
    pages.statusChanged();
    expect(port.disconnected).toBe(true);
    expect(port.views().map((view) => view.kind)).toEqual(["items"]);
  });

  it("an explicit open takes over an outstanding preparation even for zero matches", async () => {
    const { pages, state, requests } = await automatic();
    const delayed = Promise.withResolvers<unknown>();
    state.app = () => delayed.promise;
    const pending = fromContent(pages, prepare);
    await settle();
    const port = await bind(pages, await fromContent(pages, { ...open, trigger: "keyboard" }));
    delayed.resolve({ blocked: false, items: [], truncated: false });
    expect(await pending).toBe(false);
    await settle();
    expect(requests).toHaveLength(1);
    expect(port.lastView()).toMatchObject({ kind: "items", items: [] });
  });

  it.each(["cancel", "expire", "switch frame", "session change", "close tab"])(
    "cancels pending requests on %s",
    async (reason) => {
      const { pages, state, signalOf } = await automatic();
      state.app = () => new Promise(() => {});
      const pending = fromContent(pages, prepare);
      await settle();
      if (reason === "cancel") await fromContent(pages, { kind: "menu_cancel", id });
      if (reason === "expire") await vi.advanceTimersByTimeAsync(TOKEN_TTL_MS);
      if (reason === "switch frame")
        await fromContent(pages, { kind: "menu_field_focus" }, contentSender({ frameId: 9, documentId: "other" }));
      if (reason === "session change") {
        state.sessionId = 2;
        pages.statusChanged();
      }
      if (reason === "close tab") pages.tabRemoved(7);
      expect(signalOf("suggest")?.aborted).toBe(true);
      expect(await pending).toBe(false);
      expect(await fromContent(pages, open)).toBeNull();
    },
  );

  it.each(["cancel", "refocus", "close tab"])("cancels before the options read completes on %s", async (reason) => {
    const { pages, requests } = await automatic();
    const pending = fromContent(pages, prepare);
    if (reason === "cancel") await fromContent(pages, { kind: "menu_cancel", id });
    if (reason === "refocus") await fromContent(pages, { kind: "menu_field_focus" }, contentSender({ frameId: 4 }));
    if (reason === "close tab") pages.tabRemoved(7);
    expect(await pending).not.toBe(true);
    expect(requests).toEqual([]);
    expect(pages.busy).toBe(false);
  });

  it.each(["empty", "weak", "blocked", "error"])("closes quietly on an %s refresh", async (reason) => {
    const { pages, state } = await automatic();
    expect(await fromContent(pages, prepare)).toBe(true);
    const port = await bind(pages, await fromContent(pages, open));
    if (reason === "empty") state.suggest = [];
    if (reason === "weak") state.suggest = [item("weak", { matched: false })];
    if (reason === "blocked") state.app = () => ({ blocked: true, items: [] });
    if (reason === "error") state.app = () => new Error("offline");
    pages.statusChanged();
    await settle();
    expect(port.disconnected).toBe(true);
    expect(port.views()).toHaveLength(1);
  });

  it("cancels pending passkeys immediately when the login lookup is blocked", async () => {
    const { pages, state } = await automatic();
    state.conditional = { rpId: "example.com" };
    state.app = (request) => (request.kinds ? new Promise(() => {}) : { blocked: true, items: [] });
    const pending = fromContent(pages, { ...prepare, webauthn: true });
    await settle();
    expect(state.signals[0]?.signal?.aborted).toBe(true);
    expect(pages.busy).toBe(false);
    expect(await pending).toBe(false);
  });

  it("updates passkeys without restarting a delayed login lookup or losing the prepared menu", async () => {
    const { pages, state, requests } = await automatic();
    const logins = Promise.withResolvers<unknown>();
    state.app = (request) =>
      request.kinds
        ? {
            blocked: false,
            items: [item("key", { passkeys: [{ handle: "pk", user_name: "ann" }] })],
          }
        : logins.promise;
    const pending = fromContent(pages, { ...prepare, webauthn: true });
    await settle();
    state.conditional = { rpId: "example.com" };
    pages.conditionalChanged(frame);
    logins.resolve({ blocked: false, items: state.suggest, truncated: false });
    expect(await pending).toBe(true);
    const tokens = await fromContent(pages, { ...open, webauthn: true });
    state.conditional = null;
    pages.conditionalChanged(frame);
    const port = await bind(pages, tokens);
    expect(port.lastView()).toMatchObject({ items: [{ handle: "h1" }, { handle: "h2" }], passkeys: [] });
    expect(requests).toHaveLength(2);
  });

  it("stops waiting for withdrawn passkeys while keeping available logins", async () => {
    const { pages, state, requests } = await automatic();
    state.conditional = { rpId: "example.com" };
    state.app = (request) => (request.kinds ? new Promise(() => {}) : undefined);
    const pending = fromContent(pages, { ...prepare, webauthn: true });
    await settle();
    state.conditional = null;
    pages.conditionalChanged(frame);
    expect(await pending).toBe(true);
    expect(state.signals[0]?.signal?.aborted).toBe(true);
    const port = await bind(pages, await fromContent(pages, { ...open, webauthn: true }));
    expect(port.lastView()).toMatchObject({ items: [{ handle: "h1" }, { handle: "h2" }], passkeys: [] });
    expect(requests).toHaveLength(2);
  });

  it("releases the preparation timer as soon as the field cancels", async () => {
    const { pages } = await automatic();
    const before = vi.getTimerCount();
    expect(await fromContent(pages, prepare)).toBe(true);
    await fromContent(pages, { kind: "menu_cancel", id });
    expect(vi.getTimerCount()).toBe(before);
  });

  it("requires the same URL and document for the handoff", async () => {
    const { pages } = await automatic();
    expect(await fromContent(pages, prepare)).toBe(true);
    expect(await fromContent(pages, { ...open, url: LOGIN_URL + "/changed" })).toBeNull();
    expect(await fromContent(pages, open, contentSender({ documentId: "new" }))).toBeNull();
  });
});

describe("live username filtering", () => {
  it("accepts initial queries only for explicit username menus with an id and bounds both paths", () => {
    const query = "a".repeat(MAX_MENU_QUERY);
    const valid = { ...open, trigger: "keyboard", doc: frame.doc, query };
    expect(parseContentRequest(valid)).toMatchObject({ query });
    for (const patch of [
      { role: "current-password" },
      { role: "card" },
      { trigger: "focus" },
      { trigger: undefined },
      { id: undefined },
      { query: 1 },
      { query: query + "x" },
    ])
      expect(parseContentRequest({ ...valid, ...patch })).toBeNull();
    expect(parseContentRequest({ ...filter(query + "x"), doc: frame.doc })).toBeNull();
  });

  it("ranks username and name matches within each section and preserves the order of ties", async () => {
    const { pages, state, requests } = setup();
    state.suggest = [
      item("suggested", { username: "alice", matched: false }),
      item("name-part", { name: "Team Alice" }),
      item("name-start", { name: "Alice's company" }),
      item("user-part", { name: "Alice", username: "work-alice" }),
      item("user-first", { username: "ALICE" }),
      item("user-next", { username: "alice@work" }),
      item("hidden"),
    ];
    const port = await bind(pages, await fromContent(pages, { ...open, trigger: "keyboard", query: " Ali " }));
    const expected = ["user-first", "user-next", "user-part", "name-start", "name-part", "suggested"];
    expect(port.views().filter((view) => view.kind === "items")).toMatchObject([
      { items: expected.map((handle) => ({ handle })), filtered: true },
    ]);
    expect(requests).toEqual([{ type: "suggest", include_icons: true, url: LOGIN_URL }]);
    expect(JSON.stringify(port.posted)).not.toContain(" Ali ");
  });

  it("folds both initial and live text with the UI locale and normalizes composed characters", async () => {
    const { pages, state } = setup({ locale: "tr" });
    state.suggest = [
      item("dotless", { name: "Work", username: "ışık" }),
      item("dotted", { name: "Home", username: "isik" }),
      item("accent", { name: "Café" }),
    ];
    const port = await bind(pages, await fromContent(pages, { ...open, trigger: "icon", query: "I" }));
    expect(port.lastView()).toMatchObject({ items: [{ handle: "dotless" }] });
    await fromContent(pages, filter("İ"));
    expect(port.lastView()).toMatchObject({ items: [{ handle: "dotted" }] });
    await fromContent(pages, filter("cafe\u0301"));
    expect(port.lastView()).toMatchObject({ items: [{ handle: "accent" }] });
  });

  it("shows all loaded rows through refreshes until the username changes, even from no results", async () => {
    const { pages, state, requests } = setup();
    const port = await bind(pages, await fromContent(pages, { ...open, trigger: "icon", query: "missing" }));
    expect(port.lastView()).toMatchObject({ filtered: true, items: [] });
    const before = port.posted.length;
    port.emit({ kind: "show_all" });
    await settle();
    expect(port.posted.slice(before)).toMatchObject([{ kind: "view", refiltered: true }]);
    expect(port.lastView()).toMatchObject({ items: [{ handle: "h1" }, { handle: "h2" }] });
    expect(port.lastView()).not.toHaveProperty("filtered");
    await fromContent(pages, filter("missing"));
    expect(port.posted).toHaveLength(before + 1);
    expect(requests).toHaveLength(1);
    state.suggest.push(item("third", { username: "bob" }));
    pages.statusChanged();
    await settle();
    expect(port.lastView()).toMatchObject({ items: [{ handle: "h1" }, { handle: "h2" }, { handle: "third" }] });
    await fromContent(pages, filter("bo"));
    expect(port.lastView()).toMatchObject({ filtered: true, items: [{ handle: "third" }] });
    port.emit({ kind: "show_all" });
    await settle();
    const next = await bind(pages, await fromContent(pages, { ...open, trigger: "keyboard", query: "bo" }));
    expect(next.lastView()).toMatchObject({ filtered: true, items: [{ handle: "third" }] });
  });

  it("asks for a fixed height of a list that filters", async () => {
    const { pages } = setup();
    const port = await bind(pages, await fromContent(pages, { ...open, trigger: "icon" }));
    expect(port.lastView()).toMatchObject({ kind: "items", fixedHeight: true });
    await fromContent(pages, filter("missing"));
    expect(port.lastView()).toMatchObject({ filtered: true, items: [], fixedHeight: true });
  });

  it("shows every row at its own height, whatever is typed, unless it filters", async () => {
    const { pages, options } = setup();
    await options.setOptions({ filterInlineMenu: false });
    const port = await bind(pages, await fromContent(pages, { ...open, trigger: "icon", query: "missing" }));
    const rows = { kind: "items", items: [{ handle: "h1" }, { handle: "h2" }], fixedHeight: false };
    expect(port.lastView()).toMatchObject(rows);
    expect(port.lastView()).not.toHaveProperty("filtered");
    const before = port.posted.length;
    await fromContent(pages, filter("ann"));
    expect(port.posted.length).toBe(before);
    await fromContent(pages, filter(""));
    expect(port.posted.slice(before)).toEqual([{ kind: "view", view: port.lastView() }]);
    expect(port.lastView()).toMatchObject(rows);
  });

  it("offers no reset if the site had no suggestions to begin with", async () => {
    const { pages, state } = setup();
    state.suggest = [];
    const port = await bind(pages, await fromContent(pages, { ...open, trigger: "icon", query: "example" }));
    expect(port.lastView()).toMatchObject({ kind: "items", items: [] });
    expect(port.lastView()).not.toHaveProperty("filtered");
  });

  it("keeps the latest input while waiting for settings and shows the limit on filtered results", async () => {
    const { pages, state } = setup();
    state.app = () => ({ blocked: false, truncated: true, items: state.suggest });
    const opening = fromContent(pages, { ...open, trigger: "icon", query: "old" });
    const first = fromContent(pages, filter("ann"));
    const last = fromContent(pages, filter("missing"));
    await Promise.all([first, last]);
    const port = await bind(pages, await opening);
    expect(port.lastView()).toMatchObject({ items: [], truncated: true, filtered: true });
    await fromContent(pages, filter(""));
    expect(port.lastView()).toMatchObject({ items: state.suggest.map(({ handle }) => ({ handle })), truncated: true });
    expect(port.lastView()).not.toHaveProperty("filtered");
  });

  it("hides late signup aliases while typing and restores them only on clearing the field", async () => {
    const { pages, state } = setup({ capabilities: ["email_aliases"] });
    const top = contentSender({ frameId: 0 });
    const providers = [{ handle: "relay", name: "Personal", service: "SimpleLogin" }];
    const delayed = Promise.withResolvers<unknown>();
    state.app = (request) => (request.type === "list_email_alias_providers" ? delayed.promise : undefined);
    const port = await bind(
      pages,
      await fromContent(pages, { ...open, trigger: "icon", aliasTarget: "e".repeat(32) }, top),
    );
    await fromContent(pages, filter("ann"), top);
    delayed.resolve({ providers });
    await settle();
    expect(port.lastView()).toMatchObject({ kind: "items", items: [{ handle: "h1" }] });
    expect(port.lastView()).not.toHaveProperty("aliases", expect.anything());
    port.emit({ kind: "show_all" });
    await settle();
    expect(port.lastView()).toMatchObject({ items: [{ handle: "h1" }, { handle: "h2" }] });
    expect(port.lastView()).not.toHaveProperty("aliases", expect.anything());
    await fromContent(pages, filter(" "), top);
    expect(port.lastView()).not.toHaveProperty("aliases", expect.anything());
    await fromContent(pages, filter(""), top);
    expect(port.lastView()).toMatchObject({ aliases: { providers } });
  });

  it("filters before bind, restores the ordered list on clearing and ignores stale input", async () => {
    const { pages, state, requests } = await automatic();
    state.suggest = [
      item("weak", { matched: false, username: "ann" }),
      item("a", { name: "Work", username: "Ann" }),
      item("b", { username: "Bob" }),
    ];
    expect(await fromContent(pages, prepare)).toBe(true);
    const tokens = await fromContent(pages, open);
    await fromContent(pages, filter(" woRk "));
    const port = await bind(pages, tokens);
    expect(port.lastView()).toMatchObject({ items: [{ handle: "a" }] });
    await fromContent(pages, filter("aNN"));
    expect(port.lastView()).toMatchObject({ items: [{ handle: "a" }, { handle: "weak" }] });
    await fromContent(pages, filter("does not match"));
    expect(port.lastView()).toMatchObject({ items: [] });
    await fromContent(pages, filter(""), contentSender({ documentId: "different" }));
    await fromContent(pages, { ...filter(""), id: "b".repeat(32) });
    expect(port.lastView()).toMatchObject({ items: [] });
    await fromContent(pages, filter(""));
    expect(port.lastView()).toMatchObject({ items: [{ handle: "a" }, { handle: "b" }, { handle: "weak" }] });
    expect(requests).toEqual([{ type: "suggest", include_icons: true, url: LOGIN_URL }]);
    expect(JSON.stringify(port.posted)).not.toContain("does not match");
  });

  it("opens for conditional passkeys that arrive during preparation and filters display names", async () => {
    const { pages, state, requests } = await automatic();
    const logins = Promise.withResolvers<unknown>();
    state.suggest = [];
    state.app = (req) =>
      req.kinds
        ? {
            blocked: false,
            items: [
              item("key", {
                passkeys: [
                  { handle: "part", user_name: "work-alice" },
                  { handle: "p", user_name: "id", user_display_name: "Alice" },
                  { handle: "q", user_name: "Bob" },
                ],
              }),
            ],
          }
        : logins.promise;
    const pending = fromContent(pages, { ...prepare, webauthn: true });
    await settle();
    state.conditional = { rpId: "example.com" };
    pages.conditionalChanged(frame);
    logins.resolve({ blocked: false, items: [], truncated: false });
    expect(await pending).toBe(true);
    const port = await bind(pages, await fromContent(pages, { ...open, webauthn: true }));
    await fromContent(pages, filter("alice"));
    expect(port.lastView()).toMatchObject({ items: [], passkeys: [{ handle: "p" }, { handle: "part" }] });
    port.emit({ kind: "show_all" });
    await settle();
    expect(port.lastView()).toMatchObject({ passkeys: [{ handle: "part" }, { handle: "p" }, { handle: "q" }] });
    expect(requests).toHaveLength(2);
    state.conditional = null;
    pages.conditionalChanged(frame);
    await settle();
    expect(port.disconnected).toBe(true);
  });

  it("also filters explicit menus and ignores non-username roles", async () => {
    const { pages } = setup();
    const port = await bind(pages, await fromContent(pages, { ...open, trigger: "icon" }));
    await fromContent(pages, filter("ann"));
    expect(port.lastView()).toMatchObject({ items: [{ handle: "h1" }] });
    const password = await bind(
      pages,
      await fromContent(pages, { ...open, trigger: "icon", role: "current-password" }),
    );
    await fromContent(pages, filter("missing"));
    expect(password.lastView()).toMatchObject({ items: [{ handle: "h1" }, { handle: "h2" }] });
  });
});
