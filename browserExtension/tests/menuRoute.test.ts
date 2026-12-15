import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { fakeBrowser } from "wxt/testing/fake-browser";
import { TOKEN_TTL_MS } from "../src/lib/background/pages";
import { MENU_PORT, parseContentRequest } from "../src/lib/page/messages";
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

beforeEach(() => {
  fakeBrowser.reset();
  vi.useFakeTimers({ toFake: ["setTimeout", "clearTimeout"] });
});
afterEach(() => {
  vi.useRealTimers();
});

const id = "a".repeat(32);
const anchor = { id, path: [2, 0], keyboard: true, canFit: true };
const open = { kind: "menu_open", role: "username", webauthn: false, anchor };
const tab = { id: 7, url: "https://shop.example.net/" };
const top = contentSender({ tab, frameId: 0, documentId: "top", url: tab.url, origin: "https://shop.example.net" });
const middle = contentSender({
  tab,
  frameId: 8,
  documentId: "middle",
  url: "https://other.test/",
  origin: "https://other.test",
});
const source = contentSender({ tab });
const outerBox = { left: 105, top: 85, width: 420, height: 240 };
const innerBox = { left: 105, top: 85, width: 184, height: 48 };
const field = { left: 0, top: 2, width: 184, height: 46 };

function nested() {
  const context = setup();
  const { state, pages } = context;
  const defaults = state.contentScript;
  state.contentScript = (message, target) => {
    switch (message.kind) {
      case "menu_probe":
        for (const [depth, sender] of [top, middle].entries())
          void fromContent(pages, { kind: "menu_parent", probe: message.probe, depth }, sender);
        return;
      case "menu_watch":
        return target?.frameId === 0 ? outerBox : target?.frameId === 8 ? innerBox : field;
      case "menu_show_icon":
      case "menu_render":
        return true;
      case "focus_popup":
        return { ok: true };
      case "menu_stop":
        return target?.frameId === 0;
      case "menu_check":
        return target?.frameId === 3 ? { ok: true, url: LOGIN_URL } : { ok: true };
      default:
        return defaults(message, target);
    }
  };
  return context;
}

async function mount(context: ReturnType<typeof nested>) {
  const { pages, sent } = context;
  expect(await fromContent(pages, open, source)).toEqual({ mounted: true });
  const render = sent.find(({ message }) => message.kind === "menu_render")!;
  expect(render.target).toEqual({ frameId: 0, documentId: "top" });
  expect(render.message).toMatchObject({ doc: docOf(top), keyboard: true, box: { ...field, left: 105, top: 87 } });
  if (render.message.kind !== "menu_render") throw new Error("missing menu");
  const port = new FakePort(MENU_PORT, pageSender("/inline-menu.html"));
  pages.connect(port);
  port.emit({ kind: "bind", token: render.message.token });
  await settle();
  return port;
}

describe("inline menus in nested frames", () => {
  const icon = { kind: "menu_icon", id, path: anchor.path };

  it("prepares behind the icon, then mounts without taking focus and filters only from the source", async () => {
    const { pages, options, sent, requests, bindDetails } = nested();
    await options.setOptions({ autoShowInlineMenu: true });
    await fromContent(pages, icon, source);
    const target = { id: "b".repeat(32), role: "username", webauthn: false, url: LOGIN_URL };
    expect(await fromContent(pages, { ...target, kind: "menu_prepare" }, source)).toBe(true);
    expect(sent.some(({ message }) => message.kind === "menu_render")).toBe(false);
    expect(
      await fromContent(
        pages,
        { ...target, kind: "menu_open", trigger: "focus", anchor: { ...anchor, keyboard: false } },
        source,
      ),
    ).toEqual({ mounted: true });
    const render = sent.find(({ message }) => message.kind === "menu_render")!.message;
    if (render.kind !== "menu_render") throw new Error("missing menu");
    expect(render.keyboard).toBe(false);
    const port = new FakePort(MENU_PORT, pageSender("/inline-menu.html"));
    pages.connect(port);
    port.emit({ kind: "bind", token: render.token });
    await settle();
    const query = { kind: "menu_filter", id: target.id, query: "ann" };
    await fromContent(pages, query, top);
    expect(port.lastView()).toMatchObject({ items: [{ handle: "h1" }, { handle: "h2" }] });
    const card = await bindDetails(render.details);
    port.emit({ kind: "select", handle: "h2", top: 40, height: 48 });
    await settle();
    card.emit({ kind: "resize", height: 150, seq: 1 });
    await settle();
    expect(sent.at(-1)?.message.kind).toBe("menu_details");
    const before = port.posted.length;
    await fromContent(pages, query, source);
    expect(port.posted.slice(before)).toMatchObject([{ kind: "view", refiltered: true }]);
    expect(sent.at(-1)?.message.kind).toBe("menu_details_hide");
    expect(port.lastView()).toMatchObject({ items: [{ handle: "h1" }] });
    expect(requests).toHaveLength(1);
    expect(sent.filter(({ message }) => message.kind === "menu_probe")).toHaveLength(1);
  });

  it("shares the icon route with the menu and only requests suggestions on open", async () => {
    const context = nested();
    const { pages, requests, sent } = context;
    expect(await fromContent(pages, icon, source)).toBe(true);
    expect(requests).toEqual([]);
    expect(pages.busy).toBe(false);
    expect(sent.at(-1)).toMatchObject({
      target: { frameId: 0 },
      message: { kind: "menu_show_icon", id, box: { ...field, left: 105, top: 87 } },
    });
    const click = { kind: "menu_icon_click", id };
    await fromContent(pages, click, middle);
    expect(sent.at(-1)?.message.kind).toBe("menu_show_icon");
    await fromContent(pages, click, top);
    expect(sent.at(-1)).toMatchObject({
      target: { frameId: 3 },
      message: { kind: "menu_activate", id, doc: docOf(source) },
    });
    const port = await mount(context);
    expect(sent.filter(({ message }) => message.kind === "menu_probe")).toHaveLength(1);
    expect(requests[0]).toMatchObject({ type: "suggest", url: LOGIN_URL });
    await fromContent(pages, click, top);
    expect(sent.at(-1)?.message.kind).toBe("menu_activate");
    port.close();
  });

  it("forwards style-only changes and stops the idle route on focus transfer", async () => {
    const { pages, sent } = nested();
    await fromContent(pages, icon, source);
    const style = { left: true, inset: 32 };
    await fromContent(pages, { kind: "menu_move", id, box: { ...field, icon: style } }, source);
    expect(sent.at(-1)).toMatchObject({
      target: { frameId: 0 },
      message: { kind: "menu_position", box: { left: 105, top: 87, icon: style } },
    });
    await fromContent(pages, { kind: "menu_field_focus" }, top);
    await settle();
    expect(sent.filter((it) => it.message.kind === "menu_stop").map((it) => it.target?.frameId)).toEqual([0, 8, 3]);
  });

  it("does not show an icon after its source cancels during discovery", async () => {
    const { pages, sent, requests } = setup();
    const pending = fromContent(pages, icon, source);
    await fromContent(pages, { kind: "menu_dismiss", id }, source);
    expect(await finish(pending)).toBe(false);
    expect(requests).toEqual([]);
    expect(sent.some((it) => it.message.kind === "menu_show_icon")).toBe(false);
  });

  it("releases parent watches for a local icon when the renderer declines", async () => {
    const { pages, state, sent } = nested();
    const respond = state.contentScript;
    state.contentScript = (message, target) => (message.kind === "menu_show_icon" ? false : respond(message, target));
    expect(await fromContent(pages, icon, source)).toBe(false);
    expect(sent.filter((it) => it.message.kind === "menu_stop").map((it) => it.target?.frameId)).toEqual([0, 8]);
  });

  it("only relays recovery clicks from the top after the worker loses an idle route", async () => {
    const { pages, sent } = nested();
    const click = { kind: "menu_icon_click", id };
    await fromContent(pages, click, middle);
    expect(sent).toEqual([]);
    await fromContent(pages, click, top);
    expect(sent.at(-1)).toEqual({ tabId: tab.id, message: { kind: "menu_reset", id, action: "activate" } });
    await fromContent(pages, { kind: "menu_move", id, box: field, iconOnly: true }, source);
    expect(sent.at(-1)).toEqual({ tabId: tab.id, message: { kind: "menu_reset", id, action: "refresh" } });
  });

  it("mounts above the frames, routes UI to the top and keeps the field's site and document", async () => {
    const context = nested();
    const { pages, sent, requests, fills } = context;
    const port = await mount(context);
    expect(requests[0]).toMatchObject({ type: "suggest", url: LOGIN_URL });
    await fromContent(pages, { kind: "popup_shown", popup: "menu", shown: true }, top);
    expect(port.posted.at(-1)).toEqual({ kind: "shown" });
    port.emit({ kind: "resize", height: 160 });
    expect(sent.at(-1)).toMatchObject({ target: { frameId: 0 }, message: { kind: "menu_resize", height: 160 } });
    port.emit({ kind: "fill", handle: "h1" });
    await settle();
    expect(sent.filter((it) => it.message.kind === "menu_check")).toMatchObject([
      { target: { frameId: 0 }, message: { point: { x: 197, y: 110 } } },
      { target: { frameId: 8 }, message: { point: { x: 92, y: 25 } } },
      { target: { frameId: 3 }, message: { box: field } },
    ]);
    expect(sent.find((it) => it.message.kind === "guard")?.target?.frameId).toBe(0);
    expect(fills()).toMatchObject([
      { target: { frameId: 3, documentId: "doc-3" }, message: { doc: docOf(source), target: "menu" } },
    ]);
  });

  it("translates digit group offsets without moving the focused field's check point", async () => {
    const context = nested();
    const { pages, sent } = context;
    const port = await mount(context);
    const box = { ...field, left: 48, width: 40, group: { before: 48, after: 96 } };
    await fromContent(pages, { kind: "menu_move", id, box }, source);
    expect(sent.at(-1)?.message).toMatchObject({ kind: "menu_position", box: { ...box, left: 153, top: 87 } });
    port.emit({ kind: "fill", handle: "h1" });
    await settle();
    expect(sent.filter((it) => it.message.kind === "menu_check")).toMatchObject([
      { message: { point: { x: 173, y: 110 } } },
      { message: { point: { x: 68, y: 25 } } },
      { message: { box } },
    ]);
  });

  it("projects the field center through an intermediate frame for a top-level menu action", async () => {
    const context = nested();
    const { pages, sent } = context;
    const port = await mount(context);
    const axes = { a: 0, b: 0.5, c: -1, d: 0 };
    await fromContent(pages, { kind: "menu_move", id, box: { ...innerBox, axes } }, middle);
    expect(sent.at(-1)?.message).toMatchObject({ kind: "menu_position", box: { ...field, left: 103, top: 85, axes } });
    port.emit({ kind: "fill", handle: "h1" });
    await settle();
    expect(sent.filter((it) => it.message.kind === "menu_check")).toMatchObject([
      { message: { point: { x: 80, y: 131 } } },
      { message: { point: { x: 92, y: 25 } } },
      { message: { box: field } },
    ]);
  });

  it("routes keyboard focus and the details card to the top while checking the source before a copy", async () => {
    const context = nested();
    const { pages, sent } = context;
    const menu = await mount(context);
    const render = sent.find((it) => it.message.kind === "menu_render")!.message;
    if (render.kind !== "menu_render") throw new Error("missing menu");
    const card = await context.bindDetails(render.details);
    await fromContent(pages, { kind: "menu_refocus", id }, source);
    expect(sent.at(-1)).toMatchObject({ target: { frameId: 0 }, message: { kind: "menu_take_focus", id } });
    menu.emit({ kind: "select", handle: "h1", top: 40, height: 48 });
    await settle();
    card.emit({ kind: "resize", height: 150, seq: 1 });
    await settle();
    expect(sent.at(-1)).toMatchObject({ target: { frameId: 0 }, message: { kind: "menu_details" } });
    menu.emit({ kind: "details_focus", handle: "h1" });
    await settle();
    expect(sent.at(-1)).toMatchObject({
      target: { frameId: 0 },
      message: { kind: "focus_popup", popup: "menu_details" },
    });
    card.emit({ kind: "copy", action: "copy_username", handle: "h1", seq: 1 });
    await settle();
    expect(sent.find((it) => it.message.kind === "guard")).toMatchObject({
      target: { frameId: 0 },
      message: { popup: "menu_details" },
    });
    expect(sent.filter((it) => it.message.kind === "menu_check").map((it) => it.target?.frameId)).toEqual([0, 8, 3]);
    expect(context.state.copies).toEqual(["ann"]);
    menu.emit({ kind: "deselect" });
    await settle();
    expect(sent.some((it) => it.message.kind === "menu_details_hide" && it.target?.frameId === 0)).toBe(true);
  });

  it.each([true, false])(
    "closes a replaced local renderer even when the new menu falls back (bound %s)",
    async (bound) => {
      const { pages, sent, openMenu } = setup();
      if (bound) await openMenu("username", top);
      else await fromContent(pages, { kind: "menu_open", role: "username", webauthn: false }, top);
      await finish(fromContent(pages, open, source));
      expect(sent.find((it) => it.message.kind === "menu_close")).toMatchObject({
        target: { frameId: 0 },
        message: { restore: false },
      });
    },
  );

  it("tracks changes from each participating document and ignores old documents and old menus", async () => {
    const context = nested();
    const { pages, sent } = context;
    const port = await mount(context);
    sent.length = 0;
    const move = { kind: "menu_move", id, box: { ...innerBox, top: 95 } };
    await fromContent(pages, move, { ...middle, documentId: "replacement" });
    await fromContent(pages, { ...move, id: "b".repeat(32) }, middle);
    // The renderer applies its own scroll offset synchronously.
    await fromContent(pages, { ...move, box: { ...outerBox, top: 42 } }, top);
    expect(sent).toEqual([]);
    await fromContent(pages, move, middle);
    await fromContent(pages, { ...move, box: { ...field, left: 15 } }, source);
    expect(sent).toMatchObject([
      { target: { frameId: 0 }, message: { kind: "menu_position", box: { left: 105, top: 97 } } },
      { target: { frameId: 0 }, message: { kind: "menu_position", box: { left: 120, top: 97 } } },
    ]);
    port.emit({ kind: "close" });
    await settle();
    expect(sent.slice(-3).map((it) => it.target?.frameId)).toEqual([0, 8, 3]);
    expect(sent.at(-1)?.message).toMatchObject({ kind: "menu_stop", restore: true });
    const count = sent.length;
    await fromContent(pages, move, middle);
    expect(sent).toHaveLength(count);
  });

  it("refuses an action when an intermediate document no longer confirms the field's position", async () => {
    const context = nested();
    const port = await mount(context);
    const respond = context.state.contentScript;
    context.state.contentScript = (msg, target) =>
      msg.kind === "menu_check" && target?.frameId === 8 ? { ok: false, reason: "frame_hidden" } : respond(msg, target);
    port.emit({ kind: "fill", handle: "h1" });
    await settle();
    expect(context.fills()).toEqual([]);
    expect(port.posted).toContainEqual({ kind: "error", error: "frame_hidden" });
    await fromContent(context.pages, { kind: "menu_dismiss", id }, middle);
    expect(port.disconnected).toBe(true);
  });

  it("dismisses a menu when another frame takes focus without pulling focus back", async () => {
    const context = nested();
    const port = await mount(context);
    await fromContent(context.pages, { kind: "menu_field_focus" }, source);
    expect(port.disconnected).toBe(false);
    await fromContent(context.pages, { kind: "menu_field_focus" }, middle);
    await settle();
    expect(port.disconnected).toBe(true);
    expect(context.sent.at(-1)).toMatchObject({
      target: { frameId: 3 },
      message: { kind: "menu_stop", restore: false },
    });
  });

  it("cancels an unbound menu when focus moves to another document", async () => {
    const { pages, sent } = nested();
    expect(await fromContent(pages, open, source)).toEqual({ mounted: true });
    await fromContent(pages, { kind: "menu_field_focus" }, source);
    expect(sent.some((it) => it.message.kind === "menu_stop")).toBe(false);
    await fromContent(pages, { kind: "menu_field_focus" }, middle);
    await settle();
    expect(sent.at(-1)).toMatchObject({ target: { frameId: 3 }, message: { kind: "menu_stop", restore: false } });
    expect(pages.busy).toBe(false);
  });

  it("removes an unbound local menu too when a child takes focus", async () => {
    const { pages, sent } = nested();
    await fromContent(pages, { kind: "menu_open", role: "username", webauthn: false }, top);
    await fromContent(pages, { kind: "menu_field_focus" }, source);
    expect(sent.at(-1)).toMatchObject({ target: { frameId: 0 }, message: { kind: "menu_close", restore: false } });
    expect(pages.busy).toBe(false);
  });

  it("stops following the whole path if the menu never binds", async () => {
    const { pages, sent } = nested();
    expect(await fromContent(pages, open, source)).toEqual({ mounted: true });
    await vi.advanceTimersByTimeAsync(TOKEN_TTL_MS);
    expect(sent.filter((it) => it.message.kind === "menu_stop").map((it) => it.target?.frameId)).toEqual([0, 8, 3]);
    expect(pages.busy).toBe(false);
  });

  it("keeps the original local menu path when a parent has no content script", async () => {
    const { pages } = setup();
    expect(await finish(fromContent(pages, open, source))).toMatchObject({
      token: expect.any(String),
      details: expect.any(String),
    });
  });

  it.each(["menu_watch", "menu_render"])("falls back locally when an ancestor refuses %s", async (kind) => {
    const { pages, sent, state } = nested();
    const respond = state.contentScript;
    state.contentScript = (message, target) =>
      message.kind === kind && target?.frameId === 0 ? false : respond(message, target);
    const result = await fromContent(pages, open, source);
    expect(result).toMatchObject({ token: expect.any(String), details: expect.any(String) });
    expect(sent.filter((it) => it.message.kind === "menu_stop").map((it) => it.target?.frameId)).toEqual([0, 8]);
    const port = new FakePort(MENU_PORT, pageSender("/inline-menu.html"));
    pages.connect(port);
    port.emit({ kind: "bind", token: (result as { token: string }).token });
    await settle();
    port.emit({ kind: "resize", height: 150 });
    expect(sent.at(-1)).toMatchObject({ target: { frameId: 3 }, message: { kind: "menu_resize" } });
    port.close();
    expect(pages.busy).toBe(false);
  });

  it.each(["source", "no room", "lost response"])("aborts instead of falling back on %s", async (failure) => {
    const { pages, state, sent } = nested();
    const respond = state.contentScript;
    state.contentScript = (message, target) => {
      if (message.kind === "menu_watch" && target?.frameId === 3 && failure === "source") return null;
      if (message.kind === "menu_render") return failure === "lost response" ? null : false;
      return respond(message, target);
    };
    const request = { ...open, anchor: { ...anchor, canFit: failure !== "no room" } };
    expect(await fromContent(pages, request, source)).toBeNull();
    await settle();
    expect(sent.filter((it) => it.message.kind === "menu_stop").map((it) => it.target?.frameId)).toEqual([0, 8, 3]);
    expect(pages.busy).toBe(false);
  });

  it("drops the fallback token when the field cancels during discovery", async () => {
    const { pages } = setup();
    const result = fromContent(pages, open, source);
    await settle();
    await fromContent(pages, { kind: "menu_dismiss", id }, source);
    expect(await finish(result)).toBeNull();
    expect(pages.busy).toBe(false);
  });

  it("drops pending work if a missing ancestor leaves no room for a local menu", async () => {
    const { pages } = setup();
    expect(await finish(fromContent(pages, { ...open, anchor: { ...anchor, canFit: false } }, source))).toBeNull();
    expect(pages.busy).toBe(false);
  });

  it("rejects invalid paths and boxes", () => {
    const doc = docOf(source);
    for (const path of [[], [-1], [0.5], Array(17).fill(1)]) {
      expect(parseContentRequest({ ...open, doc, anchor: { ...anchor, path } })).toBeNull();
    }
    for (const box of [
      { ...field, width: 0 },
      { ...field, axes: { a: 1, b: 0, c: 0, d: NaN } },
      { ...field, axes: { a: 1, b: 2, c: 2, d: 4 } },
      { ...field, axes: { a: 1, b: 0, c: 0 } },
      { ...field, group: { before: -1, after: 0 } },
      { ...field, group: { before: 12, after: Infinity } },
      { ...field, left: Infinity },
      { ...field, icon: { left: false, inset: -1 } },
      { ...field, icon: { left: "left", inset: 8 } },
    ]) {
      expect(parseContentRequest({ kind: "menu_move", id, doc, box })).toBeNull();
    }
  });
});
