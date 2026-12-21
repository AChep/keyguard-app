// @vitest-environment happy-dom
// How the content script follows a changing page: it walks what a change
// adds, not the whole document again.
import { afterEach, describe, expect, it, vi } from "vitest";
import { PageWatcher } from "../src/lib/content/watch";
import { byId, render } from "./support/dom";

let watcher: PageWatcher | null = null;
afterEach(() => {
  watcher?.stop();
  watcher = null;
  vi.useRealTimers();
  document.body.innerHTML = "";
});

/** Lets mutation records and the debounce run. */
function settle(ms = 10): Promise<void> {
  return new Promise((resolve) => setTimeout(resolve, ms));
}

/** Starts a watcher that records the elements it asks about, as the content script asks the browser for closed roots. */
function watch(options: { closed?: Map<Element, ShadowRoot>; debounceMs?: number } = {}) {
  const visited: Element[] = [];
  const found: ShadowRoot[] = [];
  /** Per scan: whether inputs or labels changed. */
  const inputs: boolean[] = [];
  const settled: number[] = [];
  /** Per scan: the inputs it saw. */
  const seen: HTMLInputElement[][] = [];
  const passwords = new WeakSet<HTMLInputElement>();
  watcher = new PageWatcher({
    shadowRootOf: (element) => {
      visited.push(element);
      return element.shadowRoot ?? options.closed?.get(element) ?? null;
    },
    found: (root) => found.push(root),
    changed: (changed, saw, settledMs) => {
      inputs.push(changed);
      seen.push([...saw]);
      settled.push(settledMs);
    },
    debounceMs: options.debounceMs ?? 0,
    passwords,
  });
  watcher.start(document);
  return { watcher, visited, found, inputs, seen, settled, passwords, changes: () => inputs.length };
}

describe("page watcher", () => {
  it("walks only what a change adds, not the document again", async () => {
    render(Array.from({ length: 200 }, (_, i) => `<div><x-card id="c${i}"></x-card></div>`).join(""));
    for (let i = 0; i < 20; i++) byId<HTMLElement>(`c${i}`).attachShadow({ mode: "open" }).innerHTML = "<span></span>";
    const { visited, found, changes } = watch();
    expect(found).toHaveLength(20);
    expect(visited.length).toBeGreaterThan(400);
    visited.length = 0;

    const added = document.createElement("p");
    added.innerHTML = "<b>new</b>";
    document.body.append(added);
    await settle();

    // `<b>` can't have a shadow root: nobody asks.
    expect(visited).toEqual([added]);
    expect(changes()).toBe(2);
  });

  it("listens in shadow roots of added elements, and walks what's added in them", async () => {
    const closed = new Map<Element, ShadowRoot>();
    const { visited, found } = watch({ closed });
    const host = document.createElement("x-login");
    const root = host.attachShadow({ mode: "open" });
    root.innerHTML = `<form><input id="u"></form>`;
    document.body.append(host);
    await settle();
    expect(found).toEqual([root]);

    visited.length = 0;
    const field = document.createElement("x-field");
    const inner = field.attachShadow({ mode: "closed" });
    closed.set(field, inner);
    inner.innerHTML = `<input id="p" type="password">`;
    root.append(field);
    await settle();
    expect(found).toEqual([root, inner]);
    expect(visited).toEqual([field]);
  });

  it("walks an added element once, not again for each element added in it", async () => {
    const { visited } = watch();
    visited.length = 0;
    const outer = document.createElement("div");
    document.body.append(outer);
    const inner = document.createElement("x-card");
    outer.append(inner);
    await settle();
    expect(visited).toEqual([outer, inner]);
  });

  it("tells whether inputs or labels changed, so the content script skips re-checking fields otherwise", async () => {
    render(`<input id="field">`);
    const { inputs } = watch();
    expect(inputs).toEqual([true]);

    const banner = document.createElement("div");
    banner.innerHTML = "<span>Ad</span><x-card></x-card>";
    document.body.append(banner);
    await settle();
    expect(inputs).toEqual([true, false]);

    const label = document.createElement("div");
    label.innerHTML = "<label for='field'>Email</label>";
    document.body.append(label);
    await settle();
    document.body.append(document.createElement("input"));
    await settle();
    byId("field").setAttribute("type", "email");
    await settle();
    expect(inputs).toEqual([true, false, true, true, true]);
  });

  it("tells which inputs a scan saw: those added, and those that changed, not the document's", async () => {
    render(`<form><input id="u"><input id="p" type="password"></form>`);
    const { seen } = watch();
    expect(seen).toEqual([[byId("u"), byId("p")]]);

    const added = document.createElement("div");
    added.innerHTML = `<input id="other" type="password">`;
    document.body.append(added);
    await settle();
    byId("u").setAttribute("autocomplete", "username");
    await settle();
    expect(seen).toEqual([[byId("u"), byId("p")], [byId("other")], [byId("u")]]);
  });

  it("remembers password fields, also those a show/hide toggle made text before a scan", async () => {
    render(`<form><input id="u"><input id="p" type="password"></form>`);
    const { passwords } = watch({ debounceMs: 40 });
    expect(passwords.has(byId("p"))).toBe(true);

    const added = document.createElement("div");
    added.innerHTML = `<input id="shown" type="password">`;
    document.body.append(added);
    byId("shown").type = "text";
    byId("u").type = "email";
    await settle(80);
    expect(passwords.has(byId("shown"))).toBe(true);
    expect(passwords.has(byId("u"))).toBe(false);
  });

  it("gathers what a burst of changes adds into one scan", async () => {
    const { visited, changes } = watch({ debounceMs: 40 });
    visited.length = 0;
    const first = document.createElement("div");
    const second = document.createElement("div");
    document.body.append(first);
    await settle(5);
    document.body.append(second);
    await settle(80);
    expect(changes()).toBe(2);
    expect(visited).toEqual([first, second]);
  });

  it("batches removals without walking the page or the detached subtrees", async () => {
    render(`<x-login id="host"></x-login><div id="other"><div><input></div></div>`);
    const host = byId<HTMLElement>("host");
    host.attachShadow({ mode: "open" }).innerHTML = `<input type="password">`;
    vi.useFakeTimers();
    const { visited, inputs, seen } = watch({ debounceMs: 40 });
    visited.length = 0;

    host.remove();
    await vi.advanceTimersByTimeAsync(20);
    byId("other").remove();
    await vi.advanceTimersByTimeAsync(20);
    expect(inputs).toEqual([true, false]);
    await vi.advanceTimersByTimeAsync(40);
    expect(inputs).toEqual([true, false]);
    expect(seen[1]).toEqual([]);
    expect(visited).toEqual([]);
  });

  it("ignores removed text and cancels pending cleanup on stop", async () => {
    render(`<div id="banner">Loading</div>`);
    vi.useFakeTimers();
    const { watcher, changes } = watch({ debounceMs: 40 });
    const banner = byId<HTMLElement>("banner");
    banner.textContent = "";
    await vi.advanceTimersByTimeAsync(40);
    expect(changes()).toBe(1);

    banner.remove();
    await vi.advanceTimersByTimeAsync(1);
    watcher.stop();
    await vi.advanceTimersByTimeAsync(40);
    expect(changes()).toBe(1);
  });

  it("prunes fields from late shadow roots and leaves connected ones for the next scan", async () => {
    render(`<x-host id="gone"></x-host><x-host id="kept"></x-host>`);
    vi.useFakeTimers();
    const { watcher, seen } = watch();
    const adopt = (id: string) => {
      const root = byId<HTMLElement>(id).attachShadow({ mode: "open" });
      const input = document.createElement("input");
      root.append(input);
      watcher.adopt(input);
      return input;
    };
    adopt("gone");
    const kept = adopt("kept");
    byId("gone").remove();
    await vi.advanceTimersByTimeAsync(1);
    expect(seen[1]).toEqual([]);
    const added = document.createElement("input");
    document.body.append(added);
    await vi.advanceTimersByTimeAsync(1);
    expect(seen[2]).toEqual([kept, added]);
  });

  it("keeps the settling time of an added input when another element leaves", async () => {
    render(`<div id="other"></div>`);
    vi.useFakeTimers();
    const { settled } = watch({ debounceMs: 40 });
    document.body.append(document.createElement("input"));
    await vi.advanceTimersByTimeAsync(20);
    byId("other").remove();
    await vi.advanceTimersByTimeAsync(20);
    expect(settled).toEqual([0, 40]);
  });

  it("gives a new password field a full scan interval when cleanup is already pending", async () => {
    render(`<div id="other"></div>`);
    vi.useFakeTimers();
    const { inputs, settled } = watch({ debounceMs: 40 });
    byId("other").remove();
    await vi.advanceTimersByTimeAsync(39);
    const password = document.createElement("input");
    password.type = "password";
    document.body.append(password);
    await vi.advanceTimersByTimeAsync(39);
    expect(inputs).toEqual([true]);
    await vi.advanceTimersByTimeAsync(1);
    expect(inputs).toEqual([true, true]);
    expect(settled).toEqual([0, 40]);
  });

  it("scans after an input changes its hints, but not elements removed meanwhile", async () => {
    render(`<input id="field">`);
    const { visited, changes } = watch();
    byId("field").setAttribute("autocomplete", "username");
    await settle();
    expect(changes()).toBe(2);

    visited.length = 0;
    const gone = document.createElement("div");
    document.body.append(gone);
    gone.remove();
    await settle();
    expect(changes()).toBe(3);
    expect(visited).toEqual([]);
  });

  it("scans after an input turns writable, as on a click or a timer", async () => {
    render(`<input id="field" type="password" readonly>`);
    const { changes } = watch();
    byId("field").removeAttribute("readonly");
    await settle();
    expect(changes()).toBe(2);
  });

  it("scans after a textarea turns writable, as a key's field, though it sees no input", async () => {
    render(`<textarea id="key" readonly></textarea>`);
    const { inputs, seen } = watch();
    byId("key").removeAttribute("readonly");
    await settle();
    expect(inputs).toEqual([true, true]);
    expect(seen).toEqual([[], []]);
  });

  it("takes in a root attached after its host was added once a field in it gets focus", async () => {
    const { watcher, found } = watch();
    const host = document.createElement("x-late");
    document.body.append(host);
    await settle();
    // No record tells of the root.
    const root = host.attachShadow({ mode: "open" });
    root.innerHTML = `<x-inner id="inner"></x-inner><form><input id="u"></form>`;
    const nested = byId<HTMLElement>("inner", root).attachShadow({ mode: "open" });
    document.body.append(document.createElement("div"));
    await settle();
    expect(found).toEqual([]);

    watcher.adopt(byId("u", root));
    expect(found).toEqual([root, nested]);
    watcher.adopt(byId("u", root));
    expect(found).toEqual([root, nested]);
  });
});
