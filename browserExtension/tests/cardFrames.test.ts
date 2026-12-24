import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { fakeBrowser } from "wxt/testing/fake-browser";
import {
  MENU_PORT,
  parseContentRequest,
  sameCardGroup,
  type CardGroup,
  type CardReport,
} from "../src/lib/page/messages";
import { CARD_FIELDS } from "../src/lib/protocol/messages";
import {
  contentSender,
  FakePort,
  finish,
  fromContent,
  LOGIN_ORIGIN,
  pageSender,
  settle,
  setup,
  timeUp,
} from "./support/pages";

const provider = "https://pay.example.org";
const merchant = contentSender({ frameId: 0, documentId: "top" });
const group = (key: string, fields: CardGroup["fields"], focused = false): CardGroup => ({
  id: key.repeat(32),
  fields,
  explicit: [],
  focused,
});
const page = { tabId: 7, origin: LOGIN_ORIGIN };
const picked = { ...page, handle: "h" };
const response = {
  items: [{ handle: "h", last4: "4242", brand: "Visa", icon: { predefined: "Money" } }],
  truncated: false,
};

describe("card group messages", () => {
  it("accepts known fields with control IDs and rejects invalid fields, IDs and hints", () => {
    const token = "a".repeat(32);
    const entry = group("b", Object.fromEntries(CARD_FIELDS.map((field) => [field, token])));
    entry.explicit = [...CARD_FIELDS];
    const read = (candidate: unknown) =>
      parseContentRequest({
        kind: "card_report",
        doc: token,
        probe: token,
        report: { path: [], groups: [candidate], children: [] },
      });
    expect(read(entry)).not.toBeNull();
    expect(read({ ...entry, fields: { number: "invalid" } })).toBeNull();
    expect(read({ ...entry, fields: { unexpected: token } })).toBeNull();
    expect(read({ ...entry, explicit: ["unexpected"] })).toBeNull();
  });

  it("allows focus to move but requires the same controls, parts and hints", () => {
    const entry = group("b", { number: "a".repeat(32) });
    entry.parts = ["a".repeat(32), "c".repeat(32)];
    expect(sameCardGroup(entry, { ...entry, focused: true })).toBe(true);
    expect(sameCardGroup(entry, { ...entry, fields: { number: "d".repeat(32) } })).toBe(false);
    expect(sameCardGroup(entry, { ...entry, parts: [...entry.parts].reverse() })).toBe(false);
    expect(sameCardGroup(entry, { ...entry, explicit: ["number"] })).toBe(false);
  });
});

function payment() {
  const context = setup({ capabilities: ["cards"] });
  const { state, pages } = context;
  const top: CardReport = {
    path: [],
    groups: [group("a", { name: "1".repeat(32) })],
    children: [0, 1, 2].map((index) => ({
      index,
      id: String(index).repeat(32),
      group: "a".repeat(32),
      origin: provider,
    })),
  };
  const reports = [
    group("b", { number: "2".repeat(32) }, true),
    group("c", { month: "3".repeat(32), year: "3".repeat(32) }),
    group("d", { code: "4".repeat(32) }),
  ];
  const children = reports.map((_, index) =>
    contentSender({ frameId: index + 1, documentId: "child" + index, url: provider + "/field", origin: provider }),
  );
  state.app = (request) => {
    if (request.type === "suggest_cards") return response;
    if (request.type === "fill_card")
      return { number: "4242424242424242", name: "Test Example", code: "012", month: "03", year: "2031" };
    throw new Error("unexpected request");
  };
  state.contentScript = (message) => {
    if (message.kind === "card_probe") {
      const send = (report: CardReport, sender: typeof merchant) =>
        fromContent(pages, { kind: "card_report", probe: message.probe, report }, sender);
      void send(top, merchant);
      reports.forEach((field, index) => void send({ path: [index], groups: [field], children: [] }, children[index]!));
    }
    return { ok: true };
  };
  return { ...context, top, reports, children };
}

const cvvHost = "https://cvv.example.org";
function splitPayment(codeOrigin = cvvHost) {
  const context = payment();
  const { top, reports, children } = context;
  const expiry = reports[1]!;
  Object.assign(top.groups[0]!.fields, expiry.fields);
  top.groups[0]!.explicit = ["month", "year"];
  reports[0]!.explicit = ["number"];
  reports[2]!.explicit = ["code"];
  children[2]!.url = codeOrigin + "/field";
  children[2]!.origin = top.children[2]!.origin = codeOrigin;
  top.children.splice(1, 1);
  return context;
}

beforeEach(() => {
  fakeBrowser.reset();
  vi.useFakeTimers({ toFake: ["setTimeout", "clearTimeout"] });
});
afterEach(() => vi.useRealTimers());

describe("hosted card checkout", () => {
  it("releases a cancelled card probe without waiting for the frame timeout or looking up the tab", async () => {
    const { pages, options, children, state, sent, requests } = payment();
    await options.setOptions({ autoShowInlineMenu: true });
    const tab = vi.fn(async () => {});
    state.tabLookup = tab;
    const child = children[0]!;
    const id = "f".repeat(32);
    const started = fromContent(
      pages,
      { kind: "menu_prepare", role: "card", id, webauthn: false, url: child.url },
      child,
    );
    await settle();
    expect(sent.some((it) => it.message.kind === "card_probe")).toBe(true);
    await fromContent(pages, { kind: "menu_cancel", id }, child);
    expect(pages.busy).toBe(false);
    expect(await started).toBe(false);
    await timeUp();
    expect(tab).not.toHaveBeenCalled();
    expect(requests).toHaveLength(0);
  });

  it("prepares the focused hosted field once and shares the masked choices with the automatic menu", async () => {
    const { pages, options, children, requests, state } = payment();
    const child = children[0]!;
    const target = { id: "f".repeat(32), role: "card", webauthn: false, url: child.url };
    const prepare = { ...target, kind: "menu_prepare" };
    await options.setOptions({ autoShowInlineMenu: true, cards: false });
    expect(await fromContent(pages, prepare, child)).not.toBe(true);
    expect(requests).toEqual([]);
    await options.setOptions({ cards: true });
    expect(await finish(fromContent(pages, prepare, child))).toBe(true);
    const result = (await fromContent(pages, { ...target, kind: "menu_open", trigger: "focus" }, child)) as {
      token: string;
    };
    const port = new FakePort(MENU_PORT, pageSender("/inline-menu.html"));
    pages.connect(port);
    port.emit({ kind: "bind", token: result.token });
    await timeUp();
    expect(port.views()).toEqual([{ kind: "cards", ...response }]);
    expect(requests).toHaveLength(1);
    expect(requests[0]).toHaveProperty("include_icons", true);
    expect(requests[0]).not.toHaveProperty("include_details");
    state.app = () => ({ items: [], truncated: false });
    pages.statusChanged();
    await timeUp();
    expect(port.disconnected).toBe(true);
    expect(port.views()).toHaveLength(1);
  });

  it("requests item labels only for the popup and keeps them out of the embedded menu", async () => {
    const { pages, openMenu, children, state, requests } = payment();
    const details = { title: "Travel", account: "Personal", folder: "Banking", revision_date: "2026-01-02T03:04:05Z" };
    const card = response.items[0]!;
    state.app = () => ({ items: [{ ...card, details: { ...details, extra: "ignored" } }], truncated: false });
    expect(await finish(pages.calls.suggest_cards(page))).toEqual({ items: [{ ...card, details }], truncated: false });
    expect(requests[0]).toMatchObject({ type: "suggest_cards", include_details: true, include_icons: true });
    const { port } = await openMenu("card", children[0]!);
    await timeUp();
    expect(requests.at(-1)).not.toHaveProperty("include_details");
    expect(port.lastView()).toEqual({ kind: "cards", ...response });
  });

  it("discards card pages pending across a lock, even on the same connection", async () => {
    const { pages, state, openMenu, children } = payment();
    const first = { ...response, truncated: true };
    const fresh = { items: [{ handle: "new", last4: "1111" }], truncated: false };
    const pending: (() => void)[] = [];
    state.app = (request) =>
      request.offset === 0
        ? first
        : new Promise((resolve) => pending.push(() => resolve({ items: [], truncated: false })));
    await finish(pages.calls.suggest_cards(page));
    const { port } = await openMenu("card", children[0]!);
    await timeUp();
    port.emit({ kind: "more_cards" });
    const popup = expect(pages.calls.suggest_cards({ ...page, more: true })).rejects.toMatchObject({
      code: "cancelled",
    });
    await timeUp();
    expect(pending).toHaveLength(2);
    state.status = { kind: "locked", unlocking: false };
    pages.statusChanged();
    state.app = () => fresh;
    state.status = { kind: "unlocked" };
    pages.statusChanged();
    await timeUp();
    for (const release of pending) release();
    await popup;
    await settle();
    expect(port.lastView()).toEqual({ kind: "cards", ...fresh });
  });

  it("preserves the vault order across pages without writing to local storage", async () => {
    const { pages, state, requests } = payment();
    const first = { handle: "a", brand: "Visa", last4: "4242" };
    const second = { handle: "b", brand: "Mastercard", last4: "4444" };
    const before = await fakeBrowser.storage.local.get(null);
    state.app = (request) =>
      request.type === "suggest_cards" && request.offset === 0
        ? { items: [first], truncated: true }
        : { items: [second], truncated: false };
    expect(await finish(pages.calls.suggest_cards(page))).toEqual({ items: [first], truncated: true });
    expect(await finish(pages.calls.suggest_cards({ ...page, more: true }))).toEqual({
      items: [first, second],
      truncated: false,
    });
    expect(requests.at(-1)).toMatchObject({ type: "suggest_cards", offset: 1 });
    expect(await fakeBrowser.storage.local.get(null)).toEqual(before);
  });

  it("asks once, then sends only the approved fields to each document from the popup", async () => {
    const { pages, fills, requests, state } = payment();
    expect(await finish(pages.calls.suggest_cards(page))).toEqual(response);
    expect(fills()).toEqual([]);
    await finish(pages.calls.fill_card(picked));
    expect(requests.map((r) => r.type)).toEqual(["suggest_cards", "fill_card"]);
    expect(requests[1]).toMatchObject({
      origin: LOGIN_ORIGIN,
      targets: { number: provider, month: provider, year: provider, code: provider, name: LOGIN_ORIGIN },
    });
    expect(
      fills().map(({ target, message }) => [target?.frameId, message.kind === "fill_card" && message.values]),
    ).toEqual([
      [0, { name: "Test Example" }],
      [1, { number: "4242424242424242" }],
      [2, { month: "03", year: "2031" }],
      [3, { code: "012" }],
    ]);
    expect(state.copies).toEqual([]);
  });
  it("binds merchant expiry and a sibling security code frame to the exact approved recipients", async () => {
    const { pages, requests, fills } = splitPayment();
    expect(await finish(pages.calls.suggest_cards(page))).toEqual(response);
    await finish(pages.calls.fill_card(picked));
    expect(requests[1]).toMatchObject({
      targets: { number: provider, month: LOGIN_ORIGIN, year: LOGIN_ORIGIN, code: cvvHost, name: LOGIN_ORIGIN },
    });
    expect(
      fills().map(({ target, message }) => [target?.frameId, message.kind === "fill_card" && message.values]),
    ).toEqual([
      [0, { name: "Test Example", month: "03", year: "2031" }],
      [1, { number: "4242424242424242" }],
      [3, { code: "012" }],
    ]);
  });
  it.each(["https://other.test", cvvHost + ":8443", LOGIN_ORIGIN])("rejects a separate code at %s", async (origin) => {
    const { pages, requests } = splitPayment(origin);
    expect(await finish(pages.calls.suggest_cards(page))).toBeNull();
    expect(requests).toEqual([]);
  });
  it("requires explicit number and payment fields for new destinations", async () => {
    const { pages, top, reports, requests } = splitPayment();
    for (const group of [reports[0]!, reports[2]!, top.groups[0]!]) {
      const saved = group.explicit;
      group.explicit = [];
      expect(await finish(pages.calls.suggest_cards(page))).toBeNull();
      group.explicit = saved;
    }
    expect(requests).toEqual([]);
  });
  it("stops if a separate frame loses its autocomplete marker during approval", async () => {
    const { pages, state, reports, fills } = splitPayment();
    await finish(pages.calls.suggest_cards(page));
    const app = state.app;
    state.app = (request) => {
      if (request.type === "fill_card") reports[2]!.explicit = [];
      return app(request);
    };
    await expect(finish(pages.calls.fill_card(picked))).rejects.toMatchObject({ code: "origin" });
    expect(fills()).toEqual([]);
  });
  it("routes an inline selection through the same approval and avoids login prefetch", async () => {
    const { openMenu, children, requests, fills } = payment();
    const { port } = await openMenu("card", children[0]!);
    await timeUp();
    expect(port.lastView()).toEqual({ kind: "cards", ...response });
    port.emit({ kind: "fill_card", handle: "h" });
    await timeUp();
    await timeUp();
    expect(requests.map((r) => r.type)).toEqual(["suggest_cards", "fill_card"]);
    expect(fills()).toHaveLength(4);
  });
  it("renders the menu above a hosted number field and fills the approved checkout across frames", async () => {
    const { state, pages, sent, children, requests, fills } = payment();
    const respond = state.contentScript;
    const source = children[0]!;
    const anchor = { id: "f".repeat(32), path: [0], keyboard: true, canFit: false };
    state.contentScript = (message, target) => {
      switch (message.kind) {
        case "menu_probe":
          void fromContent(pages, { kind: "menu_parent", probe: message.probe, depth: 0 }, merchant);
          return;
        case "menu_watch":
          return { left: 0, top: 0, width: 180, height: 36 };
        case "menu_render":
          return true;
        case "menu_check":
          return { ok: true, url: target?.frameId === 0 ? merchant.url : source.url };
        default:
          return respond(message, target);
      }
    };
    expect(await fromContent(pages, { kind: "menu_open", role: "card", webauthn: false, anchor }, source)).toEqual({
      mounted: true,
    });
    const render = sent.find(({ message }) => message.kind === "menu_render");
    expect(render?.target?.frameId).toBe(0);
    if (render?.message.kind !== "menu_render") throw new Error("missing menu");
    const port = new FakePort(MENU_PORT, pageSender("/inline-menu.html"));
    pages.connect(port);
    port.emit({ kind: "bind", token: render.message.token });
    await timeUp();
    expect(port.lastView()).toEqual({ kind: "cards", ...response });
    port.emit({ kind: "fill_card", handle: "h" });
    await timeUp();
    await timeUp();
    expect(requests.map((r) => r.type)).toEqual(["suggest_cards", "fill_card"]);
    expect(requests[1]).toMatchObject({ origin: LOGIN_ORIGIN, targets: { number: provider, name: LOGIN_ORIGIN } });
    expect(fills().map(({ target }) => target?.frameId)).toEqual([0, 1, 2, 3]);
    const frames = (kind: string) =>
      sent.filter(({ message }) => message.kind === kind).map(({ target }) => target?.frameId);
    expect(frames("guard")).toEqual([0]);
    expect(frames("menu_check").sort()).toEqual([0, 1]);
    expect(frames("menu_stop").sort()).toEqual([0, 1]);
  });
  it("rejects a frame that navigates while the approval is open", async () => {
    const { state, pages, children, fills } = payment();
    await finish(pages.calls.suggest_cards(page));
    const previous = state.app;
    state.app = (r) => {
      if (r.type === "fill_card") children[2]!.documentId = "replacement";
      return previous(r);
    };
    await expect(finish(pages.calls.fill_card(picked))).rejects.toMatchObject({ code: "origin" });
    expect(fills()).toEqual([]);
  });
  it("refuses unanchored duplicate groups, insecure frames, and unrelated containers", async () => {
    const { top, pages, reports, requests } = payment();
    top.children[0]!.group = "e".repeat(32);
    expect(await finish(pages.calls.suggest_cards(page))).toBeNull();
    top.children[0]!.group = "a".repeat(32);
    top.children[0]!.origin = "http://pay.example.org";
    expect(await finish(pages.calls.suggest_cards(page))).toBeNull();
    top.children[0]!.origin = provider;
    reports[1]!.fields.number = "5".repeat(32);
    expect(await finish(pages.calls.suggest_cards(page))).toBeNull();
    expect(requests).toEqual([]);
  });
  it("skips the partial fill warning when every destination refuses before writing", async () => {
    const { pages, state, sent } = payment();
    const send = state.contentScript;
    state.contentScript = (message, target) =>
      message.kind === "fill_card" ? { ok: false, reason: "field_gone" } : send(message, target);
    await finish(pages.calls.suggest_cards(page));
    await expect(finish(pages.calls.fill_card(picked))).rejects.toMatchObject({ code: "field_gone" });
    expect(sent.some(({ message }) => message.kind === "card_incomplete")).toBe(false);
  });
  it("warns the top document without sending payment data when a frame cannot finish", async () => {
    const { pages, state, sent } = payment();
    const send = state.contentScript;
    state.contentScript = (message, target) =>
      message.kind === "fill_card" && target?.frameId === 3
        ? { ok: false, reason: "field_gone" }
        : send(message, target);
    await finish(pages.calls.suggest_cards(page));
    await expect(finish(pages.calls.fill_card(picked))).rejects.toMatchObject({ code: "card_incomplete" });
    const notice = sent.at(-1)!;
    expect(notice.target?.frameId).toBe(0);
    expect(notice.message).toEqual({ kind: "card_incomplete", origin: LOGIN_ORIGIN, doc: expect.any(String) });
  });

  it.each(["lock", "tab", "session", "relock"])("stops on a %s change during approval", async (change) => {
    const { state, pages, fills } = payment();
    await finish(pages.calls.suggest_cards(page));
    const previous = state.app;
    state.app = (r) => {
      if (change === "lock") state.status = { kind: "locked", unlocking: false };
      if (change === "relock") {
        state.status = { kind: "locked", unlocking: false };
        pages.statusChanged();
        state.status = { kind: "unlocked" };
        pages.statusChanged();
      }
      if (change === "tab") state.active = false;
      if (change === "session") state.sessionId = 2;
      return previous(r);
    };
    await expect(finish(pages.calls.fill_card(picked))).rejects.toMatchObject({
      code: change === "relock" ? "cancelled" : "origin",
    });
    expect(fills()).toHaveLength(0);
  });

  it.each(["closed", "replaced"])("discards a late card lookup after the tab or lookup was %s", async (reason) => {
    const { pages, state, signalOf } = payment();
    const app = state.app;
    const late = Promise.withResolvers<typeof response>();
    state.app = () => late.promise;
    const pending = pages.calls.suggest_cards(page).catch(() => null);
    await timeUp();
    const signal = signalOf("suggest_cards");
    state.app = app;
    if (reason === "closed") pages.tabRemoved(page.tabId);
    else await finish(pages.calls.suggest_cards(page));
    late.resolve({ ...response, items: [{ ...response.items[0]!, handle: "old" }] });
    await pending;
    if (reason === "closed") await expect(pages.calls.fill_card({ ...page, handle: "old" })).rejects.toThrow();
    else expect(await finish(pages.calls.fill_card(picked))).toBeNull();
    expect(signal?.aborted).toBe(true);
  });

  it("a newer card choice cancels an earlier prompt without cancelling the new choice", async () => {
    const { state, pages, signalOf, fills } = payment();
    const app = state.app;
    let hold = true;
    state.app = (request) => (request.type === "fill_card" && hold ? new Promise(() => undefined) : app(request));
    await finish(pages.calls.suggest_cards(page));
    const pending = expect(pages.calls.fill_card(picked)).rejects.toMatchObject({ code: "cancelled" });
    await timeUp();
    const signal = signalOf("fill_card");
    expect(signal?.aborted).toBe(false);
    hold = false;
    await finish(pages.calls.suggest_cards(page));
    await finish(pages.calls.fill_card(picked));
    await pending;
    expect(signal?.aborted).toBe(true);
    expect(fills()).toHaveLength(4);
  });

  it("does not list or fill when disabled or unsupported", async () => {
    const { options, pages, state, requests } = payment();
    await options.setOptions({ cards: false });
    expect(await pages.calls.suggest_cards(page)).toBeNull();
    await options.setOptions({ cards: true });
    state.capabilities.clear();
    expect(await pages.calls.suggest_cards(page)).toBeNull();
    expect(requests).toEqual([]);
  });
});

describe("nested hosted fields", () => {
  function nested() {
    const context = payment();
    const { state, top, children, reports, pages } = context;
    const wrapper = contentSender({ frameId: 9, documentId: "wrapper", url: provider + "/checkout", origin: provider });
    const inner: CardReport = {
      path: [1],
      groups: [],
      children: top.children.map((c) => ({ ...c, group: "f".repeat(32) })),
    };
    top.children = [top.children[1]!];
    state.contentScript = (message) => {
      if (message.kind === "card_probe") {
        const report = (report: CardReport, sender: typeof merchant) =>
          fromContent(pages, { kind: "card_report", probe: message.probe, report }, sender);
        void report(top, merchant);
        void report(inner, wrapper);
        reports.forEach((entry, i) => void report({ path: [1, i], groups: [entry], children: [] }, children[i]!));
      }
      return { ok: true };
    };
    return { ...context, inner, wrapper };
  }
  it("routes through a visible provider wrapper without giving it any values", async () => {
    const { pages, fills } = nested();
    expect(await finish(pages.calls.suggest_cards(page))).toEqual(response);
    await finish(pages.calls.fill_card(picked));
    expect(fills().map((s) => s.target?.frameId)).toEqual([0, 1, 2, 3]);
  });
  it("rejects a wrapper replaced during approval", async () => {
    const { state, pages, wrapper, fills } = nested();
    await finish(pages.calls.suggest_cards(page));
    const app = state.app;
    state.app = (request) => {
      wrapper.documentId = "other";
      return app(request);
    };
    await expect(finish(pages.calls.fill_card(picked))).rejects.toMatchObject({ code: "origin" });
    expect(fills()).toHaveLength(0);
  });
  it("requires a visible chain and rejects unrelated intermediate origins", async () => {
    const { pages, top, wrapper, requests } = nested();
    const hosts = top.children;
    top.children = [];
    expect(await finish(pages.calls.suggest_cards(page))).toBeNull();
    top.children = hosts;
    wrapper.url = wrapper.origin = top.children[0]!.origin = "https://unrelated.test";
    expect(await finish(pages.calls.suggest_cards(page))).toBeNull();
    expect(requests).toHaveLength(0);
  });
});
