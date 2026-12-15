// @vitest-environment happy-dom
import { describe, expect, it, vi } from "vitest";
import { browserLayout } from "../src/lib/content/guards";
import { framePath } from "../src/lib/content/framePath";
import { fieldBounds, iconPosition } from "../src/lib/content/icon";
import { mapBox, mapPoint, sameBox } from "../src/lib/page/geometry";
import { MenuFrames } from "../src/lib/content/menuFrames";
import type { ContentRequest } from "../src/lib/page/messages";
import { runFrame, setup, useContentUiHooks, viewport } from "./support/contentUi";
import { byId, render } from "./support/dom";

useContentUiHooks();

describe("remote menu anchors", () => {
  it("locates an embedded document by window identity and stops at a detached window", () => {
    const root = { length: 1 };
    const parent = { top: root, parent: root, length: 2 };
    const source = { top: root, parent } as unknown as Window;
    Object.assign(root, { top: root, 0: parent });
    Object.assign(parent, { 0: {}, 1: source });
    expect(framePath(source, 2)).toEqual([0, 1]);
    expect(framePath(source, 1)).toBeNull();
    const { ui } = setup();
    const tracker = new MenuFrames(
      parent as unknown as Window,
      ui,
      browserLayout(document, () => null),
      async () => undefined,
    );
    expect(tracker.parentDepth([0, 1])).toBe(1);
    expect(tracker.parentDepth([0])).toBeNull();
    expect(tracker.parentDepth([1, 1])).toBeNull();
    Object.assign(parent, { 1: {} });
    expect(framePath(source, 2)).toBeNull();
  });

  function source() {
    render('<input id="field">');
    const field = byId("field");
    const { ui, icon } = setup();
    const parent = { length: 1 };
    viewport(1000, 700);
    const win = {
      document,
      top: parent,
      parent,
      location: window.location,
      addEventListener: window.addEventListener.bind(window),
    } as unknown as Window;
    Object.assign(parent, { top: parent, 0: win });
    const send = vi.fn(async (_request: ContentRequest): Promise<unknown> => undefined);
    const tracker = new MenuFrames(
      win,
      ui,
      { ...browserLayout(document, () => null), hit: () => field, rendered: () => true },
      send,
    );
    return { field, tracker, send, ui, icon };
  }

  it("upgrades the idle icon without replacing its anchor or duplicating the visibility observer", async () => {
    const { field, tracker, send } = source();
    const observe = vi.spyOn(IntersectionObserver.prototype, "observe");
    send.mockResolvedValue(true);
    await tracker.showIcon(field);
    const id = tracker.id!;
    expect(tracker.menuOpen).toBe(false);
    field.style.paddingRight = "36px";
    expect(tracker.watch(id, [0], undefined, true)?.icon).toEqual({ left: false, inset: 36 });
    expect(tracker.begin(field, false)?.id).toBe(id);
    tracker.watch(id, [0]);
    expect(tracker.menuOpen).toBe(true);
    expect(observe).toHaveBeenCalledTimes(1);
    tracker.finishOpen(id);
    const escape = new KeyboardEvent("keydown", { key: "Escape", bubbles: true });
    Object.defineProperty(escape, "isTrusted", { value: true });
    field.dispatchEvent(escape);
    expect(send).toHaveBeenLastCalledWith({ kind: "menu_dismiss", id, restore: true });
    expect(tracker.id).toBe(id);
    tracker.stop(id, true);
    expect(document.activeElement).toBe(field);
  });

  it("ignores the late icon result when a shortcut overtakes discovery", async () => {
    const { field, tracker } = source();
    const pending = tracker.showIcon(field);
    const initial = tracker.id;
    const menu = tracker.begin(field, true)!;
    expect(menu.id).not.toBe(initial);
    await pending;
    expect(tracker.id).toBe(menu.id);
    expect(tracker.menuOpen).toBe(true);
    tracker.stop(menu.id);
  });

  it("keeps the tab stop in the field and forwards focus and clipping without moving the field", async () => {
    const { field, tracker, send, ui, icon } = source();
    let visible!: (intersecting: boolean) => void;
    vi.stubGlobal(
      "IntersectionObserver",
      class {
        constructor(callback: (entries: Partial<IntersectionObserverEntry>[]) => void) {
          visible = (isIntersecting) => callback([{ isIntersecting }]);
        }
        observe() {}
        disconnect() {}
      },
    );
    send.mockResolvedValue(true);
    await tracker.showIcon(field);
    const id = tracker.id!;
    tracker.watch(id, [0], undefined, true);
    expect(ui.iconTarget).toBe(field);
    expect(icon.tabIndex).toBe(0);
    expect(icon.classList.contains("delegated")).toBe(true);
    icon.focus();
    runFrame();
    expect(send.mock.calls.at(-1)?.[0]).toMatchObject({ kind: "menu_move", box: { icon: { focused: true } } });
    field.focus();
    visible(false);
    runFrame();
    expect(send).toHaveBeenLastCalledWith(
      expect.objectContaining({
        kind: "menu_move",
        id,
        box: expect.objectContaining({ icon: expect.objectContaining({ hidden: true }) }),
      }),
    );
    visible(true);
    runFrame();
    expect(tracker.id).toBe(id);
    expect(send.mock.calls.at(-1)?.[0]).toMatchObject({ kind: "menu_move", box: { icon: { left: false, inset: 6 } } });
    expect(send.mock.calls.at(-1)?.[0]).not.toHaveProperty("box.icon.hidden");
    tracker.stop(id);
    expect(ui.iconTarget).toBeNull();
  });

  it("keeps the idle icon for a reveal control that leaves focus on the input", async () => {
    const { field, tracker, send } = source();
    field.focus();
    send.mockResolvedValue(true);
    await tracker.showIcon(field);
    const button = document.createElement("button");
    document.body.append(button);
    button.dispatchEvent(new PointerEvent("pointerdown", { bubbles: true }));
    expect(tracker.field).toBe(field);
    expect(send).toHaveBeenCalledTimes(1);
    tracker.stop(tracker.id!);
  });

  it("preserves keyboard focus when the button falls back locally", async () => {
    const { field, tracker, send, ui, icon } = source();
    send.mockResolvedValue(true);
    vi.spyOn(document, "hasFocus").mockReturnValue(true);
    await tracker.showIcon(field);
    icon.focus();
    tracker.useLocalIcon(tracker.id!);
    expect(tracker.id).toBeUndefined();
    expect(ui.focusedIconField).toBe(field);
    expect(icon.classList.contains("delegated")).toBe(false);
  });

  it("remembers focus during discovery and forwards subsequent requests to the mounted menu", () => {
    const { field, tracker, send } = source();
    const { id } = tracker.begin(field, false)!;
    tracker.focus();
    expect(send).not.toHaveBeenCalled();
    expect(tracker.finishOpen(id)).toBe(true);
    tracker.focus();
    expect(send).toHaveBeenCalledWith({ kind: "menu_refocus", id });
    tracker.stop(id);
  });

  it("cancels on Escape before any parent answers and discards queued focus", () => {
    const { field, tracker, send } = source();
    const { id, path } = tracker.begin(field, false)!;
    tracker.focus();
    const escape = new KeyboardEvent("keydown", { key: "Escape", bubbles: true });
    Object.defineProperty(escape, "isTrusted", { value: true });
    field.dispatchEvent(escape);
    expect(tracker.id).toBeUndefined();
    expect(tracker.watch(id, path)).toBeNull();
    expect(send).toHaveBeenCalledWith({ kind: "menu_dismiss", id, restore: false });
    const next = tracker.begin(field, false)!;
    expect(tracker.finishOpen(next.id)).toBe(false);
    tracker.stop(next.id);
  });

  it("sends new group bounds when only a neighboring digit moves", () => {
    const { field, tracker, send, ui } = source();
    const digits = [field, ...Array.from({ length: 3 }, () => document.createElement("input"))];
    document.body.append(...digits);
    ui.otpGroup = digits;
    for (const [i, digit] of digits.entries()) digit.getBoundingClientRect = () => new DOMRect(i * 40, 10, 32, 40);
    const { id, path } = tracker.begin(field, false)!;
    const box = tracker.watch(id, path)!;
    expect(box).toMatchObject({ left: 0, width: 32, group: { before: 0, after: 120 } });
    digits[3]!.getBoundingClientRect = () => new DOMRect(140, 10, 32, 40);
    runFrame();
    expect(send).toHaveBeenCalledWith({ kind: "menu_move", id, box: { ...box, group: { before: 0, after: 140 } } });
    tracker.stop(id);
  });

  it("dismisses a clipped field and ignores late visibility changes after replacement", () => {
    const { field, tracker, send } = source();
    const disconnect = vi.fn();
    const observe = vi.fn();
    let visible!: (value: boolean) => void;
    vi.stubGlobal(
      "IntersectionObserver",
      class {
        constructor(callback: (entries: Partial<IntersectionObserverEntry>[]) => void) {
          visible = (value) => callback([{ isIntersecting: value }]);
        }
        observe = observe;
        disconnect = disconnect;
      },
    );
    const { id, path } = tracker.begin(field, false)!;
    const box = tracker.watch(id, path)!;
    expect(tracker.check(id, box)).toEqual({ ok: true, url: window.location.href });
    expect(observe).toHaveBeenCalledWith(field);
    visible(true);
    expect(send).not.toHaveBeenCalled();
    visible(false);
    expect(send).toHaveBeenCalledWith({ kind: "menu_dismiss", id, restore: false });
    expect(disconnect).toHaveBeenCalledOnce();
    const next = tracker.begin(field, false)!;
    visible(false);
    expect(tracker.id).toBe(next.id);
    tracker.stop(next.id, true);
    expect(document.activeElement).toBe(field);
  });

  it.each(["pointerdown", "focusin"])("dismisses on outside %s without taking focus back", (event) => {
    render('<iframe id="frame"></iframe><button id="other">Continue</button>');
    const frame = byId<HTMLIFrameElement>("frame");
    const { ui, dismissed } = setup();
    const win = {
      document,
      0: frame.contentWindow,
      addEventListener: window.addEventListener.bind(window),
    } as unknown as Window;
    Object.assign(win, { top: win });
    const send = vi.fn(async (_request: ContentRequest) => undefined);
    const tracker = new MenuFrames(
      win,
      ui,
      browserLayout(document, () => null),
      send,
    );
    const id = "a".repeat(32);
    const box = tracker.watch(id, [], 0)!;
    ui.openMenu({ frame, box }, "token", "inline-menu.html");
    ui.menuElement!.querySelector("iframe")!.focus();
    expect(ui.menuHasFocus).toBe(true);
    const other = byId<HTMLButtonElement>("other");
    if (event === "focusin") other.focus();
    else other.dispatchEvent(new PointerEvent("pointerdown", { bubbles: true }));
    expect(dismissed()).toBe(0);
    expect(send).toHaveBeenCalledWith({ kind: "menu_dismiss", id, restore: false });
    expect(ui.menuElement).toBeNull();
  });

  it("ignores a late remote stop after a local menu replaces it", () => {
    render('<iframe id="frame"></iframe><input id="field">');
    const frame = byId<HTMLIFrameElement>("frame");
    const { ui } = setup();
    const win = {
      document,
      0: frame.contentWindow,
      addEventListener: window.addEventListener.bind(window),
    } as unknown as Window;
    Object.assign(win, { top: win });
    const tracker = new MenuFrames(
      win,
      ui,
      browserLayout(document, () => null),
      async () => undefined,
    );
    const id = "a".repeat(32);
    const box = tracker.watch(id, [], 0)!;
    ui.openMenu({ frame, box }, "token", "inline-menu.html");
    const field = byId("field");
    ui.openMenu(field, "next", "inline-menu.html");
    tracker.stop(id);
    expect(ui.menuField === field).toBe(true);
  });

  it("projects grouped digits once, even when rotated nested frames cancel each other", () => {
    const field = {
      left: 10,
      top: 5,
      width: 36,
      height: 40,
      group: { before: 40, after: 80 },
      icon: { left: true, inset: 8 },
    };
    const inner = { left: 80, top: 0, width: 80, height: 200, axes: { a: 0, b: 1, c: -1, d: 0 } };
    const outer = { left: 20, top: 240, width: 400, height: 180, axes: { a: 0, b: -2, c: 1.5, d: 0 } };
    const rotated = mapBox(field, inner);
    expect(fieldBounds(rotated)).toMatchObject({ left: 35, top: -30, width: 40, height: 156 });
    const result = mapBox(rotated, outer);
    expect(fieldBounds(result)).toMatchObject({
      left: 35,
      top: 90,
      width: 54,
      height: 80,
      group: { before: 60, after: 120 },
      icon: { left: true, inset: 12 },
    });
    expect(mapPoint(result, 18, 20)).toEqual({ x: 62, y: 130 });
    expect(sameBox(result, { ...result, axes: inner.axes })).toBe(false);
  });

  it("keeps the icon on the center line of a rotated input and the menu upright", () => {
    const field = { left: 450, top: 80, width: 200, height: 32, axes: { a: 0, b: 1, c: -1, d: 0 } };
    expect(iconPosition(field, { left: 0, top: 0, width: 800, height: 600 })).toEqual({
      size: 20,
      left: 424,
      top: 254,
    });
    // If the trailing edge scrolls away, the other end remains usable.
    expect(iconPosition(field, { left: 0, top: 0, width: 800, height: 270 })).toEqual({
      size: 20,
      left: 424,
      top: 86,
    });
    expect(fieldBounds(field)).toEqual({ left: 418, top: 80, width: 32, height: 200 });
  });

  it("tracks changes to the frame axes even with unchanged bounds and drops an unmeasurable route", () => {
    render('<iframe id="frame" style="border:0"></iframe>');
    const frame = byId<HTMLIFrameElement>("frame");
    const { ui } = setup();
    const win = {
      document,
      0: frame.contentWindow,
      addEventListener: window.addEventListener.bind(window),
    } as unknown as Window;
    Object.assign(win, { top: win });
    const send = vi.fn(async (_request: ContentRequest) => undefined);
    const tracker = new MenuFrames(
      win,
      ui,
      browserLayout(document, () => null),
      send,
    );
    const id = "a".repeat(32);
    const initial = tracker.watch(id, [], 0)!;
    frame.style.transform = "matrix(0.75, 0, 0, 1, 0, 0)";
    runFrame();
    expect(send).toHaveBeenCalledWith({
      kind: "menu_move",
      id,
      box: { ...initial, axes: { a: 0.75, b: 0, c: 0, d: 1 } },
    });
    expect(tracker.check(id, initial, { x: 10, y: 10 })).toEqual({ ok: false, reason: "frame_unchecked" });
    frame.style.transform = "matrix(0, 0, 0, 1, 0, 0)";
    runFrame();
    expect(send).toHaveBeenLastCalledWith({ kind: "menu_dismiss", id, restore: false });
    expect(tracker.id).toBeUndefined();
  });

  it("declines a singular transform and detects a sibling gaining focus without a parent focusin", () => {
    render('<div id="wrap"><iframe id="frame"></iframe></div><iframe id="other"></iframe>');
    const frame = byId<HTMLIFrameElement>("frame");
    const other = byId<HTMLIFrameElement>("other");
    const wrap = byId<HTMLElement>("wrap");
    const { ui } = setup();
    const win = {
      document,
      0: frame.contentWindow,
      1: other.contentWindow,
      addEventListener: window.addEventListener.bind(window),
    } as unknown as Window;
    Object.assign(win, { top: win });
    const send = vi.fn(async (_request: ContentRequest) => undefined);
    const tracker = new MenuFrames(
      win,
      ui,
      browserLayout(document, () => null),
      send,
    );
    const id = "a".repeat(32);
    wrap.style.transform = "matrix(0, 0, 0, 0.8, 0, 0)";
    expect(tracker.watch(id, [], 0)).toBeNull();
    expect(tracker.id).toBeUndefined();
    wrap.style.transform = "matrix(1, 0, 0, 1, 30, 0)";
    const active = vi.spyOn(document, "activeElement", "get").mockReturnValue(frame);
    expect(tracker.watch(id, [], 0)).not.toBeNull();
    runFrame();
    expect(send).not.toHaveBeenCalled();
    active.mockReturnValue(other);
    runFrame();
    expect(send).toHaveBeenCalledWith({ kind: "menu_dismiss", id, restore: false });
  });

  it("measures the frame inside its border and padding and dismisses on replacement", () => {
    render('<iframe id="frame" style="border:3px solid; padding:2px"></iframe>');
    const frame = byId<HTMLIFrameElement>("frame");
    const { ui } = setup();
    const win = {
      document,
      length: 1,
      0: frame.contentWindow,
      addEventListener: window.addEventListener.bind(window),
    } as unknown as Window;
    Object.assign(win, { top: win });
    const sent: ContentRequest[] = [];
    const tracker = new MenuFrames(
      win,
      ui,
      browserLayout(document, () => null),
      async (request) => sent.push(request),
    );
    const id = "a".repeat(32);
    const box = tracker.watch(id, [], 0);
    expect(box).toEqual({ left: 15, top: 15, width: 200, height: 32 });
    runFrame();
    expect(sent).toEqual([]);
    viewport(1000, 700);
    const field = tracker.translate({ left: 2, top: 4, width: 184, height: 28 })!;
    ui.openMenu({ frame, box: field }, "token", "inline-menu.html");
    expect(ui.menuElement!.style.left).toBe("17px");
    frame.getBoundingClientRect = () => new DOMRect(46, 68, 200, 32);
    runFrame();
    expect(ui.menuElement!.style.left).toBe("53px");
    expect(sent).toEqual([{ kind: "menu_move", id, box: { left: 51, top: 73, width: 200, height: 32 } }]);
    expect(tracker.check(id, box!)).toEqual({ ok: false, reason: "frame_unchecked" });
    Object.assign(win, { 0: {} });
    runFrame();
    expect(sent.at(-1)).toMatchObject({ kind: "menu_dismiss", id });
    expect(tracker.id).toBeUndefined();
  });
});
