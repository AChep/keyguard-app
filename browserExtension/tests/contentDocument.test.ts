// @vitest-environment happy-dom
// The content script's document token, against a background that addresses
// frames only, as on Firefox, which has no `documentId`: a document refuses
// the commands of the document before it in the same frame and origin. Also
// the top frame's answer to a `top_probe`, what it re-checks as the page
// changes, the password step after a username step, the sign-in after a
// fill, and a script that an update of the extension orphaned or replaced.
import { afterEach, assert, beforeEach, describe, expect, it, vi } from "vitest";
import { fakeBrowser } from "wxt/testing/fake-browser";
import { ContentScriptContext } from "wxt/utils/content-script-context";
import contentScript from "../entrypoints/content/index";
import { TabWatch, type MessageSenderLike } from "../src/lib/background/frames";
import { PageController, type AppAccess } from "../src/lib/background/pages";
import * as detection from "../src/lib/content/detect";
import { ContentUi } from "../src/lib/content/ui";
import { orphanSafe } from "../src/lib/content/orphan";
import { OptionsStore } from "../src/lib/options/store";
import { documentCommandOf, MAX_MENU_QUERY, type ContentCommand, type ContentMessage } from "../src/lib/page/messages";
import { ProtocolError } from "../src/lib/protocol/session";
import { byId, render } from "./support/dom";
import { siteCases } from "./otp/cases";
import { SSH_KEY } from "./support/forms";

const PAGE = "https://login.example.com/sign-in";
const ORIGIN = "https://login.example.com";
const FORM = `<form><input id="username" name="username"><input id="password" name="password" type="password"></form>`;
const STALE = "0".repeat(32);

/** The top frame of tab 7, as Firefox reports it: no `documentId`. */
const SENDER: MessageSenderLike = {
  id: fakeBrowser.runtime.id,
  tab: { id: 7, url: PAGE },
  frameId: 0,
  url: PAGE,
  origin: ORIGIN,
};

const stops: (() => void)[] = [];

/** Starts the content script in a new document of the frame, showing [html]; returns its invalidation. */
function startDocument(html = FORM): () => void {
  render(html);
  const invalidated: (() => void)[] = [];
  contentScript.main({
    onInvalidated: (callback: () => void) => void invalidated.push(callback),
  } as unknown as ContentScriptContext);
  const stop = () => {
    for (const callback of invalidated.splice(0)) callback();
  };
  stops.push(stop);
  return stop;
}

/** `tabs.sendMessage`: the command reaches the frame's content script, which answers. */
function deliver(command: ContentCommand): Promise<unknown> {
  return new Promise((resolve) => {
    void fakeBrowser.runtime.onMessage
      .trigger(command, { id: fakeBrowser.runtime.id }, resolve)
      .then((results: unknown[]) => {
        if (!results.includes(true)) resolve(undefined);
      });
  });
}

/** The tokens of the content scripts' messages to the background, in order. */
let tokens: string[];
/** The content scripts' messages to the background, in order. */
let messages: ContentMessage[];
let pages: PageController;
let sent: { message: ContentCommand; target: { frameId: number; documentId?: string } }[];
/** The app's prompt for a `fill`, which releases the values once the user approves. */
let fillPrompt: (() => Promise<unknown>) | null;
/** Whether the background leaves each `password_step` unanswered, as while it fills the step: the report's token stays usable. */
let holdSteps: boolean;

beforeEach(() => {
  fakeBrowser.reset();
  (window as unknown as { happyDOM: { setURL(url: string): void } }).happyDOM.setURL(PAGE);
  (fakeBrowser.i18n as { getMessage(name: string): string }).getMessage = () => "";
  tokens = [];
  messages = [];
  sent = [];
  fillPrompt = null;
  holdSteps = false;
  const app: AppAccess = {
    vaultGuard: () => () => true,
    snapshot: { kind: "unlocked" },
    sessionId: 1,
    supports: () => true,
    unlock: async () => null,
    request: (async (type: string) => {
      if (type === "suggest")
        return {
          blocked: false,
          save_blocked: false,
          truncated: false,
          items: [
            {
              handle: "h1",
              name: "Login",
              account: "Personal",
              username: "ann",
              matched: true,
              has_password: true,
              has_totp: true,
              reprompt: false,
            },
          ],
        };
      if (type === "totp_step") return { code: "012345" };
      if (type === "suggest_cards") return { items: [{ handle: "card", last4: "4242" }], truncated: false };
      if (type === "suggest_identities")
        return {
          items: [{ handle: "home", title: "Home", available: ["address-line1", "postal-code"] }],
          truncated: false,
        };
      if ((type === "fill" || type === "fill_card" || type === "fill_identity") && fillPrompt !== null)
        return fillPrompt();
      throw new ProtocolError("not_supported");
    }) as AppAccess["request"],
  };
  pages = new PageController({
    extensionId: fakeBrowser.runtime.id,
    app,
    options: new OptionsStore(fakeBrowser.storage.local),
    passkeys: { conditionalFor: () => null, pick: async () => undefined },
    sendToFrame: (_tabId, message, target) => {
      sent.push({ message, target });
      return deliver(message);
    },
    sendToTab: (_tabId, message) => deliver(message),
    injectContentScript: async () => undefined,
    tab: async () => ({ url: PAGE, active: true }),
    siteIcon: async () => null,
    tabs: new TabWatch(),
    openPopup: async () => undefined,
    copyText: async () => undefined,
    documentIds: false,
    probeTimeoutMs: 200,
  });
  // The background: content scripts' messages come with an empty sender here.
  fakeBrowser.runtime.onMessage.addListener(
    (message: unknown, sender: { id?: string }, sendResponse: (response: unknown) => void) => {
      if (sender.id !== undefined) return false;
      const request = message as ContentMessage;
      tokens.push(request.doc);
      messages.push(request);
      if (holdSteps && request.kind === "password_step") return true;
      void pages.onContentMessage(message, SENDER).then(sendResponse);
      return true;
    },
  );
});

afterEach(() => {
  for (const stop of stops.splice(0)) stop();
  document.body.innerHTML = "";
});

/**
 * Lets mutation records, the watcher's debounce and its scan run, and what
 * follows them, as a report's answer or a sign-in's wait: on real timers.
 */
const scanned = () => new Promise((resolve) => setTimeout(resolve, 400));

/** The clicks on the sign-in button `#go` and the submits of its form `#f`, in order. */
function recordSignIn(): string[] {
  const events: string[] = [];
  byId<HTMLElement>("go").addEventListener("click", () => events.push("click"));
  byId<HTMLFormElement>("f").addEventListener("submit", (event) => {
    // happy-dom would navigate.
    event.preventDefault();
    events.push("submit");
  });
  return events;
}

/** The popup's fill of the tab. The app's prompt holds the values until [approve]. */
function fillFromPopup() {
  let approve!: () => void;
  let prompt!: () => void;
  const approved = new Promise<void>((resolve) => (approve = resolve));
  const prompted = new Promise<void>((resolve) => (prompt = resolve));
  fillPrompt = async () => {
    prompt();
    await approved;
    return { username: "ann", password: "secret" };
  };
  return { filling: pages.fillTab(7, PAGE, "h1"), prompted, approve };
}

describe("the document token", () => {
  it("is 128 random bits per document, sent with each request", async () => {
    const stopFirst = startDocument();
    await deliver({ kind: "save_bar_show" });
    const first = new Set(tokens);
    tokens.length = 0;
    stopFirst();
    startDocument();
    await deliver({ kind: "save_bar_show" });
    const second = new Set(tokens);
    expect(first.size).toBe(1);
    expect(second.size).toBe(1);
    expect([...first, ...second]).toEqual([
      expect.stringMatching(/^[0-9a-f]{32}$/),
      expect.stringMatching(/^[0-9a-f]{32}$/),
    ]);
    expect([...first][0]).not.toBe([...second][0]);
  });

  it("refuses a fill for the document before a navigation within the origin, on a frame-only target", async () => {
    const stopFirst = startDocument();
    const { filling, prompted, approve } = fillFromPopup();
    // The app prompts; meanwhile the frame navigates to another page of the same origin.
    await prompted;
    const first = tokens.at(-1);
    stopFirst();
    startDocument();
    approve();

    await expect(filling).rejects.toMatchObject({ code: "origin" });
    expect(sent).toHaveLength(1);
    expect(sent[0]!.target).toEqual({ frameId: 0 });
    expect(sent[0]!.message).toMatchObject({ kind: "fill", doc: first, origin: "https://login.example.com" });
    expect(byId("username").value).toBe("");
    expect(byId("password").value).toBe("");
  });

  it("lets the document that asked take its command", async () => {
    startDocument();
    const { filling, prompted, approve } = fillFromPopup();
    await prompted;
    approve();
    await filling;
    expect(sent.map((it) => it.message.kind)).toEqual(["fill"]);
    expect(byId("password").value).toBe("secret");
  });

  it("refuses each command for one document without its token or its origin", async () => {
    startDocument();
    await deliver({ kind: "save_bar_show" });
    const [own] = tokens;
    const origin = "https://login.example.com";
    const answered = [
      { kind: "fill", target: "page", username: "ann", password: "pw" },
      { kind: "fill_totp", target: "focused", code: "123456" },
      { kind: "fill_password", target: "menu", password: "pw" },
      { kind: "fill_email_alias", target: "menu", aliasTarget: STALE, url: PAGE, alias: "alias@example.net" },
      { kind: "guard", popup: "menu" },
      { kind: "guard", popup: "menu_details" },
      { kind: "guard", popup: "save_bar" },
      { kind: "focus_popup", popup: "menu_details" },
      { kind: "focus_popup", popup: "menu" },
      { kind: "has_focus" },
      { kind: "menu_open_focused" },
    ];
    for (const stamp of [
      { doc: STALE, origin },
      { doc: own!, origin: "https://evil.example" },
      { origin },
      { doc: own! },
    ]) {
      for (const command of answered) {
        expect(
          await deliver({ ...command, ...stamp } as ContentCommand),
          `${command.kind} ${JSON.stringify(stamp)}`,
        ).toEqual({
          ok: false,
          reason: "origin",
        });
      }
    }
    // Its own token and origin get past it: no menu or save bar is open to check.
    expect(await deliver({ kind: "guard", popup: "menu", doc: own!, origin })).toEqual({
      ok: false,
      reason: "field_gone",
    });
    expect(await deliver({ kind: "guard", popup: "save_bar", doc: own!, origin })).toEqual({
      ok: false,
      reason: "field_gone",
    });
    // Nor the card beside a menu, nor focus to move between them.
    expect(await deliver({ kind: "guard", popup: "menu_details", doc: own!, origin })).toEqual({
      ok: false,
      reason: "field_gone",
    });
    for (const popup of ["menu_details", "menu"] as const) {
      expect(await deliver({ kind: "focus_popup", popup, doc: own!, origin })).toEqual({
        ok: false,
        reason: "popup_covered",
      });
    }
    // An unknown popup is refused, not checked as the menu.
    expect(await deliver({ kind: "guard", popup: "other", doc: own!, origin } as unknown as ContentCommand)).toEqual({
      ok: false,
      reason: "field_gone",
    });
    expect(byId("password").value).toBe("");
    expect(await deliver({ ...answered[0], doc: own!, origin } as ContentCommand)).toEqual({ ok: true });
    expect(byId("password").value).toBe("pw");
  });

  it("checks every command for one document, and answers those that expect it", () => {
    for (const kind of ["fill", "fill_totp", "fill_password", "guard", "focus_popup", "has_focus", "menu_open_focused"])
      expect(documentCommandOf(kind), kind).toBe("answer");
    for (const kind of [
      "menu_resize",
      "menu_close",
      "menu_details",
      "menu_details_hide",
      "save_bar_resize",
      "save_bar_close",
    ]) {
      expect(documentCommandOf(kind), kind).toBe("notify");
    }
    for (const kind of ["save_bar_show", "focus_probe", "form_probe", "top_probe", "toString", undefined]) {
      expect(documentCommandOf(kind), String(kind)).toBeNull();
    }
  });
});

/** The token of the document [startDocument] started, as its request to show the save bar tells. */
async function ownToken(): Promise<string> {
  await deliver({ kind: "save_bar_show" });
  return tokens.at(-1)!;
}

/** The host of the extension's UI: the element of the page above every other. */
function extensionHost(): Element | null {
  return document.querySelector(':root > div[style*="2147483647"]');
}

/** Focuses [field] and opens its menu with a trusted Down Arrow, as the user does. */
async function openMenuOn(field: HTMLElement): Promise<void> {
  field.focus();
  // The options are read, then the icon shows.
  await scanned();
  const arrowDown = new KeyboardEvent("keydown", { key: "ArrowDown", bubbles: true, cancelable: true });
  Object.defineProperty(arrowDown, "isTrusted", { value: true });
  field.dispatchEvent(arrowDown);
  // The menu reveals.
  await scanned();
}

describe("a fill that writes nothing", () => {
  const fill = (doc: string, values: { username?: string; password?: string }) =>
    deliver({ kind: "fill", target: "page", ...values, doc, origin: ORIGIN });

  it("tells a form without a field for the values", async () => {
    startDocument(`<form><input id="username" autocomplete="username"></form>`);
    const doc = await ownToken();
    expect(await fill(doc, { password: "pw" })).toEqual({ ok: false, reason: "nothing_to_fill" });
    // A login with neither value, as from an app that answered without them.
    expect(await fill(doc, {})).toEqual({ ok: false, reason: "nothing_to_fill" });
    expect(await deliver({ kind: "fill_totp", target: "page", code: "123456", doc, origin: ORIGIN })).toEqual({
      ok: false,
      reason: "no_otp_field",
    });
    expect(byId("username").value).toBe("");
  });

  it("tells read-only fields", async () => {
    startDocument(FORM.replaceAll("<input ", "<input readonly "));
    const doc = await ownToken();
    expect(await fill(doc, { username: "ann", password: "pw" })).toEqual({ ok: false, reason: "not_editable" });
    expect(byId("password").value).toBe("");
  });

  it("stops a phone fill when the page changes route on focus", async () => {
    startDocument();
    const doc = await ownToken();
    byId("username").addEventListener("focus", () => history.replaceState(null, "", "/other"));
    const result = await deliver({
      kind: "fill",
      target: "page",
      doc,
      origin: ORIGIN,
      expectedUrl: PAGE,
      username: "ann",
      password: "pw",
    });
    expect(result).toEqual({ ok: false, reason: "field_gone" });
    expect([byId("username").value, byId("password").value]).toEqual(["", ""]);
  });

  it("tells fields the page removed as it got focus", async () => {
    startDocument();
    const doc = await ownToken();
    byId("username").addEventListener("focus", () => document.querySelector("form")!.remove());
    expect(await fill(doc, { username: "ann", password: "pw" })).toEqual({ ok: false, reason: "field_gone" });
  });

  it("tells fields the page opted out of password managers after they were detected", async () => {
    startDocument();
    const doc = await ownToken();
    byId("username").addEventListener("focus", () => document.querySelector("form")!.setAttribute("data-lpignore", ""));
    expect(await fill(doc, { username: "ann", password: "pw" })).toEqual({ ok: false, reason: "field_opted_out" });
    expect([byId("username").value, byId("password").value]).toEqual(["", ""]);
  });

  it("answers nothing when the fill throws, which the background reports as unknown", async () => {
    startDocument();
    const warn = vi.spyOn(console, "warn").mockImplementation(() => undefined);
    vi.spyOn(HTMLElement.prototype, "focus").mockImplementation(() => {
      throw new Error("focus");
    });
    try {
      fillPrompt = async () => ({ username: "ann", password: "secret" });
      await expect(pages.fillTab(7, PAGE, "h1")).rejects.toMatchObject({ code: "unknown" });
      expect(warn).toHaveBeenCalledWith("Keyguard: a fill failed", expect.any(Error));
    } finally {
      vi.restoreAllMocks();
    }
  });
});

describe("fields the page makes writable on focus", () => {
  it("refuses overlapping login and card writes while the first login waits for focus", async () => {
    startDocument(FORM.replace("<input ", "<input readonly ") + '<form><input autocomplete="cc-number"></form>');
    const doc = await ownToken();
    await deliver({ kind: "card_probe", probe: STALE });
    const report = messages.find((it) => it.kind === "card_report")!;
    let second: Promise<unknown> | undefined;
    let card: Promise<unknown> | undefined;
    byId("username").onfocus = () => {
      second = deliver({ kind: "fill", target: "page", username: "other", password: "other", doc, origin: ORIGIN });
      card = deliver({
        kind: "fill_card",
        doc,
        origin: ORIGIN,
        group: report.report.groups[0]!,
        values: { number: "4242424242424242" },
      });
      byId("username").readOnly = false;
    };
    expect(
      await deliver({ kind: "fill", target: "page", username: "ann", password: "pw", doc, origin: ORIGIN }),
    ).toEqual({ ok: true });
    expect(await second).toEqual({ ok: false, reason: "field_gone" });
    expect(await card).toEqual({ ok: false, reason: "field_gone" });
    expect(byId("password").value).toBe("pw");
    expect(document.querySelector<HTMLInputElement>("[autocomplete=cc-number]")!.value).toBe("");
  });

  it.each(["tab", "caller", "phone"])("cancels a delayed write when its %s retires", async (reason) => {
    const caller = new AbortController();
    startDocument(FORM.replace("<input ", "<input readonly "));
    fillPrompt = async () => ({ username: "ann", password: "pw" });
    const username = byId("username");
    username.onfocus = () =>
      setTimeout(() => {
        if (reason === "tab") pages.tabRemoved(7);
        else caller.abort();
        username.readOnly = false;
      }, 5);
    const write =
      reason === "phone"
        ? pages.fillFromPhone(
            7,
            {
              signal: caller.signal,
              request: async () => ({ username: "ann", password: "pw" }),
              ensureLive: vi.fn(),
              delivered: vi.fn(),
            },
            new AbortController().signal,
          )
        : pages.fillTab(7, PAGE, "h1", caller.signal);
    await expect(write).rejects.toMatchObject({ code: "cancelled" });
    expect(sent.some(({ message }) => message.kind === "cancel_fill")).toBe(true);
    expect(username.value).toBe("");
    expect(byId("password").value).toBe("");
  });

  it("stops an invalidated document before a delayed write", async () => {
    const stop = startDocument(FORM.replace("<input ", "<input readonly "));
    const doc = await ownToken();
    const username = byId("username");
    username.onfocus = () =>
      setTimeout(() => {
        stop();
        username.readOnly = false;
      }, 5);
    expect(
      await deliver({ kind: "fill", target: "page", username: "ann", password: "pw", doc, origin: ORIGIN }),
    ).toMatchObject({ ok: false });
    expect(username.value).toBe("");
    expect(byId("password").value).toBe("");
  });

  it("fills a username whose `readonly` the page lifts a timer after focus", async () => {
    startDocument(FORM.replace("<input ", "<input readonly "));
    const doc = await ownToken();
    const username = byId("username");
    username.addEventListener("focus", () => setTimeout(() => username.removeAttribute("readonly"), 50));
    expect(
      await deliver({ kind: "fill", target: "page", username: "ann", password: "pw", doc, origin: ORIGIN }),
    ).toEqual({ ok: true });
    expect([username.value, byId("password").value]).toEqual(["ann", "pw"]);
  });
});

describe("faded fields", () => {
  afterEach(() => vi.restoreAllMocks());

  it("takes a form the page dims from the popup", async () => {
    startDocument(`<div style="opacity:0.5">${FORM}</div>`);
    fillPrompt = async () => ({ username: "ann", password: "secret" });
    await pages.fillTab(7, PAGE, "h1");
    expect([byId("username").value, byId("password").value]).toEqual(["ann", "secret"]);
  });

  it("neither picks nor writes an invisible honeypot form from the popup", async () => {
    const HONEYPOT = `<div style="opacity:0"><form><input id="trap-user" name="username"><input id="trap-password" name="password" type="password"></form></div>`;
    const stopFirst = startDocument(HONEYPOT);
    fillPrompt = async () => ({ username: "ann", password: "secret" });
    await expect(pages.fillTab(7, PAGE, "h1")).rejects.toMatchObject({ code: "no_form" });
    const fill = { kind: "fill", target: "page", username: "ann", password: "pw", origin: ORIGIN } as const;
    expect(await deliver({ ...fill, doc: await ownToken() })).toEqual({ ok: false, reason: "no_form" });
    stopFirst();

    startDocument(`${HONEYPOT}${FORM}`);
    await pages.fillTab(7, PAGE, "h1");
    expect([byId("username").value, byId("password").value]).toEqual(["ann", "secret"]);
    expect([byId("trap-user").value, byId("trap-password").value]).toEqual(["", ""]);
  });

  it("fills a code into the focused field from the shortcut, even an invisible one under drawn boxes", async () => {
    startDocument(`<form><input id="code" autocomplete="one-time-code" style="opacity:0"></form>`);
    const doc = await ownToken();
    const fill = { kind: "fill_totp", target: "focused", code: "123456", doc, origin: ORIGIN } as const;
    byId("code").focus();
    expect(await deliver(fill)).toEqual({ ok: true });
    expect(byId("code").value).toBe("123456");

    // Not one it fills without focus.
    byId("code").value = "";
    byId("code").blur();
    expect(await deliver(fill)).toEqual({ ok: false, reason: "field_hidden" });
    expect(byId("code").value).toBe("");
  });

  it("refuses a field the page fades after the menu opened, from the menu", async () => {
    // happy-dom has no layout: the field has a box, and is what's on top there.
    vi.spyOn(Element.prototype, "getBoundingClientRect").mockReturnValue(new DOMRect(10, 10, 200, 32));
    vi.spyOn(document, "elementFromPoint").mockImplementation(() => byId("username"));
    startDocument(`<div id="wrap">${FORM}</div>`);
    const doc = await ownToken();
    await openMenuOn(byId("username"));
    expect(messages.map((it) => it.kind)).toContain("menu_open");

    byId<HTMLElement>("wrap").style.opacity = "0.5";
    const fill = { kind: "fill", target: "menu", username: "ann", password: "pw", doc, origin: ORIGIN } as const;
    expect(await deliver(fill)).toEqual({ ok: false, reason: "field_hidden" });
    expect([byId("username").value, byId("password").value]).toEqual(["", ""]);

    // Fully opaque again: the menu's field takes it.
    byId<HTMLElement>("wrap").removeAttribute("style");
    expect(await deliver(fill)).toEqual({ ok: true });
  });
});

describe("a public key", () => {
  afterEach(() => vi.restoreAllMocks());

  it("opens the menu of a key field, and fills the key and its title into the menu's form only", async () => {
    // happy-dom has no layout: each field has a box, and the focused one is on top.
    vi.spyOn(Element.prototype, "getBoundingClientRect").mockReturnValue(new DOMRect(10, 10, 200, 32));
    vi.spyOn(document, "elementFromPoint").mockImplementation(() => document.activeElement);
    startDocument(`<form>
      <input id="title" name="ssh_key[title]">
      <textarea id="key" name="ssh_key[key]" placeholder="Begins with 'ssh-rsa', 'ssh-ed25519'"></textarea>
    </form>`);
    const doc = await ownToken();
    const fill = { kind: "fill_key", role: "ssh-key", key: SSH_KEY, name: "Work laptop", doc, origin: ORIGIN } as const;
    // No menu yet.
    expect(await deliver(fill)).toEqual({ ok: false, reason: "field_gone" });

    await openMenuOn(byId("key"));
    expect(messages).toContainEqual(expect.objectContaining({ kind: "menu_open", role: "ssh-key" }));

    // Not a key of another kind.
    expect(await deliver({ ...fill, role: "gpg-key" })).toEqual({ ok: false, reason: "field_gone" });
    expect(await deliver(fill)).toEqual({ ok: true });
    expect([byId("key").value, byId("title").value]).toEqual([SSH_KEY, "Work laptop"]);
  });
});

describe("the page's top layer", () => {
  afterEach(() => vi.restoreAllMocks());

  /**
   * The page's popovers, in a document where the menu's field and the menu
   * show and are on top: happy-dom has no layout and no popover API.
   */
  function fakePage() {
    const open = new Set<Element>();
    const querySelectorAll = document.querySelectorAll.bind(document);
    vi.spyOn(document, "querySelectorAll").mockImplementation(((selector: string) =>
      selector === ":popover-open" ? [...open] : querySelectorAll(selector)) as typeof document.querySelectorAll);
    // The field at the top; the menu below it, in the host's closed root.
    vi.spyOn(Element.prototype, "getBoundingClientRect").mockImplementation(function (this: Element) {
      return this.id === "username" ? new DOMRect(10, 10, 200, 32) : new DOMRect(10, 60, 300, 200);
    });
    vi.spyOn(document, "elementFromPoint").mockImplementation((_x, y) => (y < 50 ? byId("username") : extensionHost()));
    /** Shows [element], as `showPopover` with its toggle events. */
    return (element: Element) => {
      element.dispatchEvent(Object.assign(new Event("beforetoggle"), { newState: "open" }));
      open.add(element);
      element.dispatchEvent(Object.assign(new Event("toggle"), { newState: "open" }));
    };
  }

  /** Opens the menu of the username field from the keyboard; resolves with the document's token. */
  async function openMenu(): Promise<string> {
    const doc = await ownToken();
    await openMenuOn(byId("username"));
    expect(messages.map((it) => it.kind)).toContain("menu_open");
    return doc;
  }

  it("takes a popover open before the menu as under it, but not one opened after", async () => {
    const showPopover = fakePage();
    startDocument(`${FORM}<div id="toasts" popover="manual"></div><div id="decoy" popover="manual"></div>`);
    // A toast area, open as the page loaded.
    showPopover(byId("toasts"));
    const doc = await openMenu();
    const guard = { kind: "guard", popup: "menu", doc, origin: ORIGIN } as const;
    expect(await deliver(guard)).toEqual({ ok: true, url: PAGE });

    showPopover(byId("decoy"));
    expect(await deliver(guard)).toEqual({ ok: false, reason: "popup_covered" });
  });
});

describe("the icon", () => {
  afterEach(() => vi.restoreAllMocks());

  /**
   * A page where the username field has a box and [cover] says what's on top
   * of it, the field when `null`. Resolves whether the icon shows: it's in
   * the closed root of the extension's host.
   */
  function iconPage(html: string) {
    const roots: ShadowRoot[] = [];
    const attachShadow = Element.prototype.attachShadow;
    vi.spyOn(Element.prototype, "attachShadow").mockImplementation(function (this: Element, init: ShadowRootInit) {
      const root = attachShadow.call(this, init);
      roots.push(root);
      return root;
    });
    vi.spyOn(Element.prototype, "getBoundingClientRect").mockReturnValue(new DOMRect(10, 10, 200, 32));
    const page = { cover: null as Element | null };
    vi.spyOn(document, "elementFromPoint").mockImplementation(() => page.cover ?? byId("username"));
    startDocument(html);
    const icon = roots[0]!.querySelector<HTMLElement>(".icon")!;
    return Object.assign(page, { shown: () => !icon.hidden });
  }

  it("shows once a floating label moved off the focused field, after its transition", async () => {
    const page = iconPage(`<label id="float" for="search">Email</label>${FORM}<input id="search">`);
    page.cover = byId<HTMLElement>("float");
    byId("username").focus();
    // The options are read, then the field is checked.
    await scanned();
    expect(page.shown()).toBe(false);

    // A style moved the label: no change the watcher sees.
    page.cover = null;
    await scanned();
    expect(page.shown()).toBe(false);

    byId<HTMLElement>("float").dispatchEvent(new Event("transitionend", { bubbles: true }));
    await scanned();
    expect(page.shown()).toBe(true);
  });

  it("shows on a field under its own label", async () => {
    const page = iconPage(
      `<form><label id="float" for="username">Email</label><input id="username" name="username"><input id="password" name="password" type="password"></form>`,
    );
    page.cover = byId<HTMLElement>("float");
    byId("username").focus();
    await scanned();
    expect(page.shown()).toBe(true);
  });
});

describe("the shortcut's menu", () => {
  afterEach(() => vi.restoreAllMocks());

  /**
   * happy-dom has no layout: the username field gets a box at the top, and
   * is what's on top there, unless the returned page's `cover` is.
   */
  function fakeLayout() {
    const page = { cover: null as Element | null };
    vi.spyOn(Element.prototype, "getBoundingClientRect").mockImplementation(function (this: Element) {
      return this.id === "username" ? new DOMRect(10, 10, 200, 32) : new DOMRect(10, 60, 300, 200);
    });
    vi.spyOn(document, "elementFromPoint").mockImplementation((_x, y) =>
      y < 50 ? (page.cover ?? byId("username")) : null,
    );
    return page;
  }

  /** The content script's `menu_open` requests. */
  const menuRequests = () => messages.filter((it) => it.kind === "menu_open");

  /** The shortcut's command, for the document of [doc]. */
  const openFocused = (doc: string) => deliver({ kind: "menu_open_focused", doc, origin: ORIGIN });

  function startEmbedded(html: string) {
    fakeLayout();
    const parent = { length: 1, 0: window } as unknown as Window;
    Object.assign(parent, { top: parent });
    vi.spyOn(window, "top", "get").mockReturnValue(parent);
    vi.spyOn(window, "parent", "get").mockReturnValue(parent);
    startDocument(html + '<button id="other">Continue</button>');
  }

  it.each([FORM, '<form><input autocomplete="cc-number"></form>'])(
    "reuses the embedded watcher scan and reads settings only for autofill candidates in %s",
    async (html) => {
      // Vitest exposes WXT's false flags as the non-empty string "false".
      vi.stubEnv("FIREFOX", "");
      vi.stubEnv("SAFARI", "");
      const get = vi.spyOn(fakeBrowser.storage.local, "get");
      const collect = vi.spyOn(detection, "collectInputs");
      const classify = vi.spyOn(detection, "detectFormOf");
      const prepare = vi.spyOn(ContentUi.prototype, "prepareMenuOrigin").mockImplementation(() => {});
      try {
        startEmbedded('<input type="hidden"><input type="search"><input type="radio"><input type="checkbox">');
        await scanned();
        expect(classify).not.toHaveBeenCalled();
        expect(get).not.toHaveBeenCalledWith("options");
        document.body.insertAdjacentHTML("beforeend", html);
        await vi.waitFor(() => expect(prepare).toHaveBeenCalled());
      } finally {
        vi.unstubAllEnvs();
      }
      expect(get.mock.calls.filter(([key]) => key === "options")).toHaveLength(1);
      expect(collect).not.toHaveBeenCalled();
    },
  );

  /** A child whose field starts being watched before the parent answers the open request. */
  async function openEmbedded(fallback: boolean, html = FORM) {
    startEmbedded(html);
    byId("username").focus();
    await vi.waitFor(() => expect(tokens.length).toBeGreaterThan(0));
    const doc = tokens[0]!;
    let watched: unknown;
    vi.spyOn(pages, "onContentMessage").mockImplementation(async (raw) => {
      const message = raw as ContentMessage;
      if (message.kind !== "menu_open" || !message.anchor) return null;
      const { id, path } = message.anchor;
      watched = await deliver({ kind: "menu_watch", doc, origin: ORIGIN, id, path });
      return fallback ? { token: STALE, details: "1".repeat(32) } : { mounted: true };
    });
    expect(await openFocused(doc)).toEqual({ ok: true });
    expect(watched).toMatchObject({ width: 200, height: 32 });
  }

  it("watches the same-origin ancestors again after falling back to a local menu", async () => {
    // The top window, which shows the frame.
    const parentDoc = document.implementation.createHTMLDocument();
    const frame = parentDoc.body.appendChild(parentDoc.createElement("iframe"));
    const parentWindow = { frameElement: null, innerWidth: 1024, innerHeight: 768, getComputedStyle };
    Object.assign(parentWindow, { top: parentWindow });
    Object.defineProperty(parentDoc, "defaultView", { value: parentWindow });
    vi.spyOn(parentDoc, "elementFromPoint").mockReturnValue(frame);
    vi.stubGlobal("frameElement", frame);
    try {
      await openEmbedded(true);
      vi.spyOn(document, "elementFromPoint").mockImplementation((_x, y) =>
        y < 50 ? byId("username") : extensionHost(),
      );
      const guard = { kind: "guard", popup: "menu", doc: tokens.at(-1)!, origin: ORIGIN } as const;
      expect(await deliver(guard)).toEqual({ ok: true, url: PAGE });
      parentDoc.dispatchEvent(new Event("fullscreenchange"));
      expect(await deliver(guard)).toEqual({ ok: false, reason: "popup_covered" });
    } finally {
      vi.unstubAllGlobals();
    }
  });

  const cardForm = '<form><input id="username" autocomplete="cc-number"></form>';

  it("keeps the hosted card group selected while the top menu has keyboard focus", async () => {
    await openEmbedded(false, cardForm);
    expect(menuRequests().at(-1)).toMatchObject({ role: "card", webauthn: false, anchor: { path: [0] } });
    vi.spyOn(document, "activeElement", "get").mockReturnValue(document.body);
    vi.spyOn(document, "hasFocus").mockReturnValue(false);
    await deliver({ kind: "card_probe", probe: STALE });
    expect(messages.at(-1)).toMatchObject({
      kind: "card_report",
      report: { path: [0], groups: [{ focused: true, fields: { number: expect.any(String) } }] },
    });
    await new OptionsStore(fakeBrowser.storage.local).setOptions({ cards: false });
    await vi.waitFor(() => expect(messages.at(-1)).toMatchObject({ kind: "menu_dismiss", restore: false }));
  });

  it("retires the top-frame icon after a popup fills a hosted card field", async () => {
    startEmbedded(cardForm);
    vi.spyOn(pages, "onContentMessage").mockImplementation(async (raw) => (raw as ContentMessage).kind === "menu_icon");
    byId("username").focus();
    await vi.waitFor(() => expect(messages.some((it) => it.kind === "menu_icon")).toBe(true));
    const icon = messages.find((it) => it.kind === "menu_icon")!;
    await deliver({ kind: "card_probe", probe: STALE });
    const report = messages.find((it) => it.kind === "card_report")!;
    const result = await deliver({
      kind: "fill_card",
      doc: icon.doc,
      origin: ORIGIN,
      group: report.report.groups[0]!,
      values: { number: "4242424242424242" },
    });
    expect(result).toEqual({ ok: true });
    await vi.waitFor(() =>
      expect(messages).toContainEqual(expect.objectContaining({ kind: "menu_dismiss", id: icon.id, restore: false })),
    );
  });

  it("does not open a disabled card menu with the keyboard shortcut", async () => {
    fakeLayout();
    await new OptionsStore(fakeBrowser.storage.local).setOptions({ cards: false });
    startDocument(cardForm);
    byId("username").focus();
    await vi.waitFor(() => expect(tokens.length).toBeGreaterThan(0));
    expect(await openFocused(tokens[0]!)).toMatchObject({ ok: false });
    expect(menuRequests()).toEqual([]);
  });

  it("dismisses the top-frame menu when the source combobox expands", async () => {
    await openEmbedded(false, FORM.replace('id="username"', 'id="username" role="combobox"'));
    const send = vi.spyOn(fakeBrowser.runtime, "sendMessage");
    byId("username").setAttribute("aria-expanded", "true");
    await vi.waitFor(() =>
      expect(send).toHaveBeenCalledWith(expect.objectContaining({ kind: "menu_dismiss", restore: false })),
    );
  });

  it("dismisses when focus returns to another control in the field document", async () => {
    await openEmbedded(false);
    const send = vi.spyOn(fakeBrowser.runtime, "sendMessage");
    byId<HTMLButtonElement>("other").focus();
    expect(send).toHaveBeenCalledWith(expect.objectContaining({ kind: "menu_dismiss", restore: false }));
  });

  it("reports a top-level field taking focus without a pointer event", async () => {
    fakeLayout();
    startDocument();
    byId("username").focus();
    await vi.waitFor(() => expect(messages.some((it) => it.kind === "menu_field_focus")).toBe(true));
  });

  it("keeps a usable local menu if a child has no indexed frame path", async () => {
    fakeLayout();
    vi.spyOn(window, "top", "get").mockReturnValue({} as Window);
    startDocument();
    byId("username").focus();
    await vi.waitFor(() => expect(tokens.length).toBeGreaterThan(0));
    expect(await openFocused(tokens[0]!)).toEqual({ ok: true });
    expect(menuRequests()).toHaveLength(1);
    expect(menuRequests()[0]).not.toHaveProperty("anchor");
  });

  it("binds a signup alias to the original empty email and keeps a separate username", async () => {
    fakeLayout();
    startDocument(
      '<form><input id="username" type="email"><input id="account" autocomplete="username" value="alice"><input id="password" type="password" autocomplete="new-password"></form>',
    );
    const doc = await ownToken();
    const email = byId("username");
    email.focus();
    await scanned();
    expect(await openFocused(doc)).toEqual({ ok: true });
    const aliasTarget = menuRequests()[0]?.aliasTarget;
    assert.isDefined(aliasTarget);
    const fill = {
      kind: "fill_email_alias",
      alias: "mint@example.net",
      aliasTarget,
      target: "menu",
      doc,
      origin: ORIGIN,
      url: PAGE,
    } as const;
    expect(await deliver({ ...fill, aliasTarget: STALE })).toMatchObject({ ok: false });
    email.value = "typed@example.com";
    expect(await deliver(fill)).toMatchObject({ ok: false });
    expect(email.value).toBe("typed@example.com");
    email.value = "";
    expect(await deliver(fill)).toEqual({ ok: true });
    expect(email.value).toBe(fill.alias);
    expect(byId("account").value).toBe("alice");
    expect(byId("password").value).toBe("");
  });

  function dispatchTrusted(target: EventTarget, event: Event) {
    Object.defineProperty(event, "isTrusted", { value: true });
    target.dispatchEvent(event);
  }

  it.each(["menu_stop", "menu_reset"] as const)(
    "cancels only the matching embedded preparation on %s",
    async (kind) => {
      await fakeBrowser.storage.local.set({ options: { version: 1, autoShowInlineMenu: true } });
      vi.spyOn(ContentUi.prototype, "menuOriginReady", "get").mockReturnValue(true);
      startEmbedded(FORM);
      const preparation = Promise.withResolvers<boolean>();
      vi.spyOn(pages, "onContentMessage").mockImplementation(async (raw) => {
        const message = raw as ContentMessage;
        if (message.kind === "menu_prepare") return preparation.promise;
        return message.kind === "menu_icon";
      });
      const field = byId("username");
      field.focus();
      await vi.waitFor(() => expect(messages.some((it) => it.kind === "menu_icon")).toBe(true));
      const icon = messages.find((it) => it.kind === "menu_icon")!;
      dispatchTrusted(field, new FocusEvent("focusin", { bubbles: true }));
      await vi.waitFor(() => expect(messages.some((it) => it.kind === "menu_prepare")).toBe(true));
      const attempt = messages.find((it) => it.kind === "menu_prepare")!;
      const stop = (id: string) =>
        kind === "menu_stop"
          ? deliver({ kind, id, doc: icon.doc, origin: ORIGIN, restore: false })
          : deliver({ kind, id, action: "stop" });
      await stop(STALE);
      expect(messages.some((it) => it.kind === "menu_cancel")).toBe(false);
      await stop(icon.id);
      expect(document.activeElement).toBe(field);
      preparation.resolve(true);
      await scanned();
      expect(menuRequests()).toEqual([]);
      expect(messages).toContainEqual(expect.objectContaining({ kind: "menu_cancel", id: attempt.id }));
    },
  );

  it("keeps an embedded automatic open when its icon is clicked during mount", async () => {
    await fakeBrowser.storage.local.set({ options: { version: 1, autoShowInlineMenu: true } });
    vi.spyOn(ContentUi.prototype, "menuOriginReady", "get").mockReturnValue(true);
    startEmbedded(FORM);
    const opening = Promise.withResolvers<unknown>();
    vi.spyOn(pages, "onContentMessage").mockImplementation(async (raw) => {
      const message = raw as ContentMessage;
      if (message.kind === "menu_open") return opening.promise;
      return message.kind === "menu_icon" || message.kind === "menu_prepare";
    });
    const field = byId("username");
    field.focus();
    await vi.waitFor(() => expect(messages.some((it) => it.kind === "menu_icon")).toBe(true));
    dispatchTrusted(field, new FocusEvent("focusin", { bubbles: true }));
    await vi.waitFor(() => expect(menuRequests()).toMatchObject([{ trigger: "focus" }]));
    const request = menuRequests()[0]!;
    if (request.kind !== "menu_open" || !request.anchor) throw new Error("Expected an embedded menu");
    await deliver({ kind: "menu_activate", id: request.anchor.id, doc: request.doc, origin: ORIGIN });
    opening.resolve({ mounted: true });
    await scanned();
    expect(menuRequests()).toHaveLength(1);
    expect(messages.map((it) => it.kind)).not.toContain("menu_cancel");
    expect(messages.map((it) => it.kind)).not.toContain("menu_dismiss");
  });

  async function startAutomaticMenu(renderer: "local" | "remote" | "fallback", html = FORM, available = true) {
    await fakeBrowser.storage.local.set({ options: { version: 1, autoShowInlineMenu: true } });
    if (renderer === "local") {
      fakeLayout();
      startDocument(html);
    } else {
      vi.spyOn(ContentUi.prototype, "menuOriginReady", "get").mockReturnValue(true);
      startEmbedded(html);
    }
    vi.spyOn(pages, "onContentMessage").mockImplementation(async (raw) => {
      const message = raw as ContentMessage;
      if (message.kind === "menu_open") return renderer === "remote" ? { mounted: true } : { token: STALE };
      return message.kind === "menu_prepare" ? available : message.kind === "menu_icon";
    });
    const field = byId("username");
    const focus = () => dispatchTrusted(field, new FocusEvent("focusin", { bubbles: true }));
    field.focus();
    focus();
    return {
      field,
      focus,
      unlock: () => {
        available = true;
      },
    };
  }

  it.each(["local", "remote", "fallback"] as const)(
    "releases the %s menu when the site opens its own list",
    async (renderer) => {
      const html = FORM.replace('id="username"', 'id="username" role="combobox"');
      const { field, focus } = await startAutomaticMenu(renderer, html);
      await vi.waitFor(() => expect(menuRequests()).toHaveLength(1));
      field.value = "a";
      dispatchTrusted(field, new InputEvent("input", { bubbles: true }));
      await vi.waitFor(() => expect(messages.some((it) => it.kind === "menu_filter")).toBe(true));
      field.setAttribute("aria-expanded", "true");
      await scanned();
      expect(document.activeElement).toBe(field);
      // Escape now belongs to the site's list. It must not suppress the next focus.
      dispatchTrusted(field, new KeyboardEvent("keydown", { key: "Escape", bubbles: true }));
      field.setAttribute("aria-expanded", "false");
      field.value = "";
      focus();
      await vi.waitFor(() => expect(menuRequests()).toHaveLength(2));
    },
  );

  it.each(["unlock", "embedded click"])("retries automatic suggestions on focus after %s", async (reason) => {
    const embedded = reason === "embedded click";
    const { field, focus, unlock } = await startAutomaticMenu(embedded ? "remote" : "local", FORM, embedded);
    await vi.waitFor(() => expect(messages.some((it) => it.kind === "menu_prepare")).toBe(true));
    if (embedded) {
      await vi.waitFor(() => expect(menuRequests()).toHaveLength(1));
      const request = menuRequests()[0]!;
      if (request.kind !== "menu_open" || !request.anchor) throw new Error("Expected an embedded menu");
      dispatchTrusted(field, new KeyboardEvent("keydown", { key: "Escape", bubbles: true }));
      await deliver({ kind: "menu_stop", id: request.anchor.id, doc: request.doc, origin: ORIGIN, restore: false });
    } else expect(menuRequests()).toEqual([]);
    window.dispatchEvent(new FocusEvent("blur"));
    unlock();
    if (embedded) dispatchTrusted(field, new PointerEvent("pointerdown", { bubbles: true }));
    window.dispatchEvent(new FocusEvent("focus"));
    focus();
    await vi.waitFor(() => expect(menuRequests()).toHaveLength(embedded ? 2 : 1));
  });

  it.each(["Escape", "outside press"])(
    "keeps suggestions dismissed after %s across window focus changes",
    async (reason) => {
      const { field, focus } = await startAutomaticMenu("local");
      const attempts = () => messages.filter((it) => it.kind === "menu_prepare");
      await vi.waitFor(() => expect(menuRequests()).toHaveLength(1));
      if (reason === "Escape") dispatchTrusted(field, new KeyboardEvent("keydown", { key: "Escape", bubbles: true }));
      else dispatchTrusted(document.body, new PointerEvent("pointerdown", { bubbles: true }));
      window.dispatchEvent(new FocusEvent("blur"));
      window.dispatchEvent(new FocusEvent("focus"));
      focus();
      await scanned();
      expect(attempts()).toHaveLength(1);
      expect(menuRequests()).toHaveLength(1);
      byId("password").focus();
      field.focus();
      focus();
      await vi.waitFor(() => expect(menuRequests()).toHaveLength(2));
    },
  );

  it.each(["outside", "Escape"])(
    "cancels a pending automatic lookup on %s while keeping field focus",
    async (reason) => {
      fakeLayout();
      await fakeBrowser.storage.local.set({ options: { version: 1, autoShowInlineMenu: true } });
      startDocument();
      const lookup = Promise.withResolvers<boolean>();
      vi.spyOn(pages, "onContentMessage").mockImplementation(async (raw) =>
        (raw as ContentMessage).kind === "menu_prepare" ? lookup.promise : null,
      );
      const field = byId("username");
      field.focus();
      dispatchTrusted(field, new FocusEvent("focusin", { bubbles: true }));
      await vi.waitFor(() => expect(messages.some((it) => it.kind === "menu_prepare")).toBe(true));
      dispatchTrusted(field, new PointerEvent("pointerdown", { bubbles: true }));
      expect(messages.some((it) => it.kind === "menu_cancel")).toBe(false);
      if (reason === "Escape") dispatchTrusted(field, new KeyboardEvent("keydown", { key: "Escape", bubbles: true }));
      else dispatchTrusted(document.body, new PointerEvent("pointerdown", { bubbles: true }));
      lookup.resolve(true);
      await vi.waitFor(() => expect(messages.some((it) => it.kind === "menu_cancel")).toBe(true));
      expect(document.activeElement).toBe(field);
      expect(menuRequests()).toEqual([]);
    },
  );

  it("opens without taking focus, waits for composition, and never filters by a password", async () => {
    fakeLayout();
    await fakeBrowser.storage.local.set({ options: { version: 1, autoShowInlineMenu: true } });
    startDocument();
    const answer = pages.onContentMessage.bind(pages);
    const classify = vi.spyOn(detection, "detectFormOf");
    let handoffReads = 0;
    vi.spyOn(pages, "onContentMessage").mockImplementation(async (raw, sender) => {
      const message = raw as ContentMessage;
      if (message.kind === "menu_prepare") {
        classify.mockClear();
        return true;
      }
      if (message.kind === "menu_open") {
        handoffReads = classify.mock.calls.length;
        return { token: STALE, details: "1".repeat(32) };
      }
      return answer(raw, sender);
    });
    const field = byId("username");
    field.focus();
    dispatchTrusted(field, new FocusEvent("focusin", { bubbles: true }));
    await vi.waitFor(() => expect(menuRequests()).toMatchObject([{ trigger: "focus", role: "username" }]));
    expect(document.activeElement).toBe(field);
    expect(handoffReads).toBe(1);
    const filters = () => messages.filter((it) => it.kind === "menu_filter");
    field.value = "interim";
    dispatchTrusted(field, new InputEvent("input", { bubbles: true, isComposing: true }));
    expect(filters()).toEqual([]);
    field.value = "安";
    dispatchTrusted(field, new CompositionEvent("compositionend", { bubbles: true }));
    dispatchTrusted(field, new InputEvent("input", { bubbles: true }));
    await vi.waitFor(() => expect(filters()).toMatchObject([{ id: menuRequests()[0]!.id, query: "安" }]));
    field.type = "password";
    field.value = "sensitive";
    dispatchTrusted(field, new InputEvent("input", { bubbles: true }));
    field.type = "text";
    dispatchTrusted(field, new InputEvent("input", { bubbles: true }));
    await scanned();
    expect(filters()).toHaveLength(1);
    expect(menuRequests()).toHaveLength(1);
    expect(JSON.stringify(messages)).not.toContain("sensitive");
  });

  it("sends a bounded username on explicit open without monitoring typing while closed", async () => {
    fakeLayout();
    startDocument();
    const doc = await ownToken();
    const field = byId("username");
    field.focus();
    const query = "A".repeat(MAX_MENU_QUERY);
    field.value = query + "extra";
    const type = () => dispatchTrusted(field, new InputEvent("input", { bubbles: true }));
    type();
    expect(await openFocused(doc)).toEqual({ ok: true });
    expect(menuRequests()).toMatchObject([{ role: "username", trigger: "keyboard", query }]);
    type();
    expect(messages.some((message) => message.kind === "menu_filter")).toBe(false);
    field.value = "";
    type();
    await vi.waitFor(() =>
      expect(messages).toContainEqual(expect.objectContaining({ kind: "menu_filter", query: "" })),
    );
  });

  it("omits a previously hidden password from the initial query", async () => {
    fakeLayout();
    startDocument('<form><input id="username" type="password" autocomplete="username"></form>');
    const doc = await ownToken();
    const field = byId("username");
    field.value = "private";
    field.type = "text";
    field.focus();
    expect(await openFocused(doc)).toEqual({ ok: true });
    expect(menuRequests()[0]).not.toHaveProperty("query");
    expect(JSON.stringify(messages)).not.toContain("private");
  });

  it("opens the menu of the focused login field, and keeps the one open there", async () => {
    fakeLayout();
    startDocument();
    const doc = await ownToken();
    byId("username").focus();
    // The options are read.
    await scanned();
    expect(await openFocused(doc)).toEqual({ ok: true });
    expect(menuRequests()).toMatchObject([{ kind: "menu_open", role: "username" }]);
    // The menu is the focused field's: the guard of the menu gets past `field_gone`.
    expect(await deliver({ kind: "guard", popup: "menu", doc, origin: ORIGIN })).not.toEqual({
      ok: false,
      reason: "field_gone",
    });

    expect(await openFocused(doc)).toEqual({ ok: true });
    expect(menuRequests()).toHaveLength(1);
  });

  it("reads the options first for a field focused before the script ran", async () => {
    fakeLayout();
    render(FORM);
    byId("username").focus();
    const invalidated: (() => void)[] = [];
    contentScript.main({
      onInvalidated: (callback: () => void) => void invalidated.push(callback),
    } as unknown as ContentScriptContext);
    stops.push(() => {
      for (const callback of invalidated.splice(0)) callback();
    });
    const doc = await ownToken();
    expect(await openFocused(doc)).toEqual({ ok: true });
    expect(menuRequests()).toHaveLength(1);
  });

  it("refuses without a focused field, on a covered field, and with the inline menu off", async () => {
    const page = fakeLayout();
    startDocument(`${FORM}<input id="search" type="search">`);
    const doc = await ownToken();
    expect(await openFocused(doc)).toEqual({ ok: false, reason: "field_gone" });

    byId("username").focus();
    await scanned();
    page.cover = byId("search");
    expect(await openFocused(doc)).toEqual({ ok: false, reason: "field_covered" });

    page.cover = null;
    await fakeBrowser.storage.local.set({ options: { version: 1, inlineMenu: false } });
    await scanned();
    expect(await openFocused(doc)).toEqual({ ok: false, reason: "no_form" });
    expect(menuRequests()).toEqual([]);
  });

  it("refuses on a field without a login role", async () => {
    fakeLayout();
    startDocument(`${FORM}<input id="search" type="search">`);
    const doc = await ownToken();
    byId("search").focus();
    await scanned();
    expect(await openFocused(doc)).toMatchObject({ ok: false });
    expect(menuRequests()).toEqual([]);
  });

  /** The background answers `menu_open` with [answer]'s result, given its real answer; else as before. */
  function answerMenuOpen(answer: (real: () => Promise<unknown>) => unknown) {
    const onContentMessage = pages.onContentMessage.bind(pages);
    vi.spyOn(pages, "onContentMessage").mockImplementation(async (message, sender) =>
      (message as { kind?: string }).kind === "menu_open"
        ? answer(() => onContentMessage(message, sender))
        : onContentMessage(message, sender),
    );
  }

  /** No menu is open in the document of [doc]: its guard finds none. */
  async function expectNoMenu(doc: string) {
    expect(await deliver({ kind: "guard", popup: "menu", doc, origin: ORIGIN })).toEqual({
      ok: false,
      reason: "field_gone",
    });
  }

  it("refuses when the background fails or refuses the menu", async () => {
    fakeLayout();
    let answer: unknown = null;
    answerMenuOpen(() => answer);
    startDocument();
    const doc = await ownToken();
    byId("username").focus();
    await scanned();
    for (const it of [null, { error: "vault_locked" }]) {
      answer = it;
      expect(await openFocused(doc), JSON.stringify(it)).toMatchObject({ ok: false });
      await expectNoMenu(doc);
    }
    expect(menuRequests()).toHaveLength(2);
  });

  it("dismisses an opening local menu on an outside press even if the field keeps focus", async () => {
    fakeLayout();
    startDocument();
    const doc = await ownToken();
    const field = byId("username");
    field.focus();
    const reply = Promise.withResolvers<unknown>();
    answerMenuOpen(() => reply.promise);
    const opening = openFocused(doc);
    await vi.waitFor(() => expect(menuRequests()).toHaveLength(1));
    field.dispatchEvent(new PointerEvent("pointerdown", { bubbles: true }));
    expect(messages.some((it) => it.kind === "menu_cancel")).toBe(false);
    document.body.dispatchEvent(new PointerEvent("pointerdown", { bubbles: true }));
    expect(document.activeElement).toBe(field);
    reply.resolve({ token: STALE });
    expect(await opening).toMatchObject({ ok: false });
    await expectNoMenu(doc);
  });

  it("drops an opening menu when the site expands, but allows a new explicit shortcut", async () => {
    fakeLayout();
    startDocument(FORM.replace('id="username"', 'id="username" role="combobox"'));
    const doc = await ownToken();
    const field = byId("username");
    field.focus();
    answerMenuOpen((real) => {
      field.setAttribute("aria-expanded", "true");
      return real();
    });
    expect(await openFocused(doc)).toMatchObject({ ok: false });
    await expectNoMenu(doc);
    expect(await openFocused(doc)).toEqual({ ok: true });
  });

  it("opens no menu when focus leaves the field, or the page covers it, while the background answers", async () => {
    const page = fakeLayout();
    let release: () => void = () => undefined;
    answerMenuOpen((real) => new Promise((resolve) => (release = () => resolve(real()))));
    startDocument();
    const doc = await ownToken();
    // Into another field of the page, a cover over the field, and into another frame.
    const leaves = [
      () => byId("password").focus(),
      () => void (page.cover = byId("password")),
      () => vi.spyOn(document, "hasFocus").mockReturnValue(false),
    ];
    for (const [i, leave] of leaves.entries()) {
      page.cover = null;
      byId("username").focus();
      await scanned();
      const answer = openFocused(doc);
      await vi.waitFor(() => expect(menuRequests()).toHaveLength(i + 1));
      leave();
      release();
      expect(await answer, `${i}`).toMatchObject({ ok: false });
      await expectNoMenu(doc);
    }
  });

  it("refuses while the document lacks focus, as with focus in another frame", async () => {
    fakeLayout();
    startDocument();
    const doc = await ownToken();
    byId("username").focus();
    await scanned();
    vi.spyOn(document, "hasFocus").mockReturnValue(false);
    expect(await openFocused(doc)).toEqual({ ok: false, reason: "field_gone" });
    expect(menuRequests()).toEqual([]);
  });
});

describe("the document's focus", () => {
  it("answers whether the document has focus once focus settled, as the menu's frame or its card's lost it", async () => {
    startDocument();
    await deliver({ kind: "save_bar_show" });
    const [own] = tokens;
    let focused = true;
    const hasFocus = vi.spyOn(document, "hasFocus").mockImplementation(() => focused);
    try {
      // The window lost focus just after the frame told: the answer reads it after a tick.
      const answer = deliver({ kind: "has_focus", doc: own!, origin: ORIGIN });
      focused = false;
      expect(await answer).toEqual({ ok: false, reason: "popup_covered" });
      // Focus moved from the menu's frame into the card's: the document still has it.
      focused = true;
      expect(await deliver({ kind: "has_focus", doc: own!, origin: ORIGIN })).toEqual({ ok: true });
      // Another document gets no answer about this one's focus.
      expect(await deliver({ kind: "has_focus", doc: STALE, origin: ORIGIN })).toEqual({ ok: false, reason: "origin" });
      expect(hasFocus).toHaveBeenCalled();
    } finally {
      vi.restoreAllMocks();
    }
  });
});

describe("the top frame's origin", () => {
  it("answers a probe with a message of its own, whose sender tells the background the origin", async () => {
    startDocument();
    const probe = "c".repeat(32);
    // Nothing on the probe's own channel, which has no sender to read.
    expect(await deliver({ kind: "top_probe", probe })).toBeUndefined();
    await new Promise((resolve) => setTimeout(resolve, 0));
    const reports = messages.filter((it) => it.kind === "top_report");
    expect(reports).toEqual([{ kind: "top_report", probe, doc: expect.stringMatching(/^[0-9a-f]{32}$/) }]);
  });
});

describe("a child frame of another origin", () => {
  it("is checked by the document that holds it only, which answers for its own ancestors too", async () => {
    // Firefox's `runtime.getFrameId`, as the content script reads it at start.
    (fakeBrowser.runtime as unknown as { getFrameId(target: unknown): number }).getFrameId = (target) =>
      target instanceof Element && target.id === "child" ? 4 : -1;
    try {
      startDocument();
      const child = document.createElement("iframe");
      child.id = "child";
      document.body.append(child);
      const probe = "c".repeat(32);
      const reports = async (command: object) => {
        messages.length = 0;
        // No answer on the command's own channel: a report of its own, see PageController.parentShows.
        expect(await deliver({ kind: "frame_guard", probe, ...command } as never)).toBeUndefined();
        await new Promise((resolve) => setTimeout(resolve, 0));
        return messages.filter((it) => it.kind === "frame_report");
      };
      // happy-dom has no hit testing: the parent shows the child where asked.
      vi.spyOn(document, "elementFromPoint").mockReturnValue(child);
      const doc = expect.stringMatching(/^[0-9a-f]{32}$/);
      expect(await reports({ frame: 4, x: 10, y: 10 })).toEqual([{ kind: "frame_report", probe, ok: true, doc }]);
      // Another frame's check, or a malformed one, gets no answer here.
      expect(await reports({ frame: 5, x: 10, y: 10 })).toEqual([]);
      expect(await reports({ frame: 4, x: "left", y: 10 })).toEqual([]);
      // Covered where the popup is.
      vi.spyOn(document, "elementFromPoint").mockReturnValue(document.body);
      expect(await reports({ frame: 4, x: 10, y: 10 })).toEqual([
        { kind: "frame_report", probe, ok: false, reason: "frame_hidden", doc },
      ]);
    } finally {
      vi.restoreAllMocks();
      delete (fakeBrowser.runtime as unknown as { getFrameId?: unknown }).getFrameId;
    }
  });
});

describe("a changing page", () => {
  it("re-checks the focused field after inputs change, not after other elements are added", async () => {
    startDocument();
    const field = byId("password");
    field.focus();
    await scanned();
    // Detection asks every field of the form for its boxes.
    const detections = vi.spyOn(field, "getClientRects");

    const banner = document.createElement("div");
    banner.innerHTML = "<p>Ad</p><x-card></x-card>";
    document.body.append(banner);
    await scanned();
    expect(detections).not.toHaveBeenCalled();

    document.querySelector("form")!.append(document.createElement("input"));
    await scanned();
    expect(detections).toHaveBeenCalled();
  });

  it("looks for a password step among the password fields a change added only, one detection per form", async () => {
    const passwords = Array.from({ length: 5 }, () => `<input type="password" autocomplete="new-password">`).join("");
    startDocument(`<form id="settings"><input id="name" name="username" value="ann">${passwords}</form>`);
    await scanned();
    // Detection asks every field of the form for its boxes.
    const detections = vi.spyOn(byId("name"), "getClientRects");

    const search = document.createElement("p");
    search.innerHTML = `<input name="q">`;
    document.body.append(search);
    await scanned();
    expect(detections).not.toHaveBeenCalled();

    const another = document.createElement("input");
    another.type = "password";
    byId("settings").append(another, document.createElement("input"));
    await scanned();
    expect(detections).toHaveBeenCalledTimes(1);
  });

  it("forgets the last field with a role once it leaves the page", async () => {
    startDocument();
    const field = byId("password");
    field.focus();
    field.blur();
    await scanned();
    const own = tokens.at(-1)!;
    const fill = {
      kind: "fill",
      doc: own,
      origin: "https://login.example.com",
      target: "focused",
      username: "ann",
      password: "pw",
    } as const;
    // Without focus in a field, a fill for the focused one takes the last.
    expect(await deliver(fill)).toEqual({ ok: true });
    expect(field.value).toBe("pw");

    field.value = "";
    const form = document.querySelector("form")!;
    form.remove();
    expect(await deliver(fill)).toEqual({ ok: false, reason: "no_form" });
    // Forgotten, even once it's back.
    await scanned();
    document.body.append(form);
    await scanned();
    expect(await deliver(fill)).toEqual({ ok: false, reason: "no_form" });
    expect(field.value).toBe("");
  });
});

describe("identity filling", () => {
  const page = { tabId: 7, origin: ORIGIN };
  const inputs = () => Array.from(document.querySelectorAll("input"));
  beforeEach(async () => {
    vi.spyOn(Element.prototype, "getBoundingClientRect").mockImplementation(function (this: Element) {
      return new DOMRect(10, 10 + 40 * Math.max(inputs().indexOf(this as HTMLInputElement), 0), 200, 32);
    });
    vi.spyOn(document, "elementFromPoint").mockImplementation((_x, y) => inputs()[Math.floor((y - 10) / 40)] ?? null);
    await new OptionsStore(fakeBrowser.storage.local).setOptions({ identities: true, submitAfterFill: true });
    startDocument(
      '<form id="f"><input autocomplete="shipping address-line1"><input autocomplete="shipping postal-code"><input autocomplete="billing address-line1"><input autocomplete="billing postal-code"><button id="go">Next</button></form>',
    );
  });
  afterEach(() => vi.restoreAllMocks());

  it("opens the identity menu from an empty address field", async () => {
    await openMenuOn(inputs()[0]!);
    expect(messages).toContainEqual(expect.objectContaining({ kind: "menu_open", role: "identity" }));
    expect(messages.some((message) => message.kind === "identity_supported")).toBe(true);
  });
  it("fills the focused address through the popup without submitting or leaking any answers", async () => {
    const events = recordSignIn();
    expect(await pages.calls.suggest_identities(page)).toMatchObject({ focusRequired: true });
    inputs()[2]!.focus();
    expect(await pages.calls.suggest_identities(page)).toMatchObject({ mode: "billing" });
    fillPrompt = async () => ({ values: { "address-line1": "Maple Lane", "postal-code": "00123" } });
    await pages.calls.fill_identity({ ...page, handle: "home" });
    expect(inputs().map((input) => input.value)).toEqual(["", "", "Maple Lane", "00123"]);
    expect(events).toEqual([]);
    expect(JSON.stringify(messages)).not.toMatch(/Maple Lane|00123/);
    expect(messages.filter((m) => m.kind === "identity_continue")).toHaveLength(2);
  });

  it("cannot resume a pending write after content-script teardown", async () => {
    inputs()[0]!.focus();
    await pages.calls.suggest_identities(page);
    fillPrompt = async () => ({ values: { "address-line1": "Maple Lane" } });
    const original = pages.onContentMessage.bind(pages);
    vi.spyOn(pages, "onContentMessage").mockImplementation(async (message, sender) => {
      if ((message as ContentMessage).kind === "identity_continue") {
        stops.at(-1)!();
        return true;
      }
      return original(message, sender);
    });
    await expect(pages.calls.fill_identity({ ...page, handle: "home" })).rejects.toThrow();
    expect(inputs()[0]!.value).toBe("");
  });

  it("refuses a concurrent login command during an identity fill", async () => {
    document.body.insertAdjacentHTML("beforeend", FORM);
    inputs()[0]!.focus();
    await pages.calls.suggest_identities(page);
    fillPrompt = async () => ({ values: { "address-line1": "Maple Lane", "postal-code": "00123" } });
    let login: Promise<unknown> | undefined;
    inputs()[0]!.oninput = () => {
      login = deliver({
        kind: "fill",
        target: "page",
        username: "ann",
        password: "pw",
        doc: tokens.at(-1)!,
        origin: ORIGIN,
      });
    };
    await pages.calls.fill_identity({ ...page, handle: "home" });
    expect(await login).toEqual({ ok: false, reason: "field_gone" });
    expect(byId("password").value).toBe("");
  });

  it("keeps a concurrent card command from taking over an identity fill", async () => {
    document.body.insertAdjacentHTML("beforeend", '<form><input autocomplete="cc-number"></form>');
    await deliver({ kind: "card_probe", probe: STALE });
    const report = messages.find((it) => it.kind === "card_report")!;
    inputs()[0]!.focus();
    await pages.calls.suggest_identities(page);
    fillPrompt = async () => ({ values: { "address-line1": "Maple Lane", "postal-code": "00123" } });
    let card: Promise<unknown> | undefined;
    inputs()[0]!.oninput = () => {
      card = deliver({
        kind: "fill_card",
        doc: report.doc,
        origin: ORIGIN,
        group: report.report.groups[0]!,
        values: { number: "4242424242424242" },
      });
    };
    await pages.calls.fill_identity({ ...page, handle: "home" });
    expect(await card).toEqual({ ok: false, reason: "field_gone" });
    expect(inputs().at(-1)!.value).toBe("");
  });

  it("picks up the new focus after the user interrupts a write", async () => {
    inputs()[0]!.focus();
    await scanned();
    await pages.calls.suggest_identities(page);
    fillPrompt = async () => ({ values: { "address-line1": "Maple Lane", "postal-code": "00123" } });
    inputs()[0]!.oninput = () => {
      const click = new Event("pointerdown", { bubbles: true });
      Object.defineProperty(click, "isTrusted", { value: true });
      inputs()[2]!.dispatchEvent(click);
      inputs()[2]!.focus();
      messages.length = 0;
    };
    await expect(pages.calls.fill_identity({ ...page, handle: "home" })).rejects.toThrow();
    await scanned();
    expect(inputs()[1]!.value).toBe("");
    expect(document.activeElement).toBe(inputs()[2]);
    expect(messages.some((message) => message.kind === "identity_supported")).toBe(true);
  });

  it("refuses a replacement while the desktop prompt is open", async () => {
    inputs()[0]!.focus();
    await pages.calls.suggest_identities(page);
    fillPrompt = async () => {
      const field = inputs()[1]!;
      field.replaceWith(field.cloneNode());
      return { values: { "address-line1": "Maple Lane", "postal-code": "00123" } };
    };
    await expect(pages.calls.fill_identity({ ...page, handle: "home" })).rejects.toThrow();
    expect(sent.some((s) => s.message.kind === "fill_identity")).toBe(false);
    expect(inputs().every((input) => input.value === "")).toBe(true);
  });
});

describe("payment card filling", () => {
  afterEach(() => vi.restoreAllMocks());
  it("fills from the popup through the document token without starting login actions", async () => {
    const inputs = () => Array.from(document.querySelectorAll("input"));
    vi.spyOn(Element.prototype, "getBoundingClientRect").mockImplementation(function (this: Element) {
      return new DOMRect(10, 10 + 40 * Math.max(inputs().indexOf(this as HTMLInputElement), 0), 200, 32);
    });
    vi.spyOn(document, "elementFromPoint").mockImplementation((_x, y) => inputs()[Math.floor((y - 10) / 40)] ?? null);
    startDocument(
      '<form id="f"><input autocomplete="cc-number"><input type="password" autocomplete="cc-csc"><button id="go">Pay</button></form>',
    );
    const events = recordSignIn();
    const page = { tabId: 7, origin: ORIGIN };
    fillPrompt = async () => ({ number: "4242424242424242", code: "012" });
    expect(await pages.calls.suggest_cards(page)).toEqual({
      items: [{ handle: "card", last4: "4242" }],
      truncated: false,
    });
    await pages.calls.fill_card({ ...page, handle: "card" });
    expect(inputs().map((input) => input.value)).toEqual(["4242424242424242", "012"]);
    expect(sent.map(({ message }) => message.kind)).toEqual(["fill_card"]);
    expect(events).toEqual([]);
    expect(messages.some((message) => message.kind === "password_step")).toBe(false);
  });
});

describe("the password step", () => {
  const USERNAME_STEP = `<form><input id="username" name="username" autocomplete="username"></form>`;
  const PASSWORD_STEP = `<form><input id="account" name="username" readonly value="ann"><input id="password" type="password"></form>`;

  // happy-dom has no layout: each input gets a box of its own, one under
  // the other, and is what's on top there.
  beforeEach(() => {
    const inputs = () => Array.from(document.querySelectorAll("input"));
    vi.spyOn(Element.prototype, "getBoundingClientRect").mockImplementation(function (this: Element) {
      return new DOMRect(10, 10 + 40 * Math.max(inputs().indexOf(this as HTMLInputElement), 0), 200, 32);
    });
    vi.spyOn(document, "elementFromPoint").mockImplementation((_x, y) => inputs()[Math.floor((y - 10) / 40)] ?? null);
  });
  afterEach(() => vi.restoreAllMocks());

  /** Waits until [done] holds, on real timers: the content script reads the options and the background answers meanwhile. */
  async function until(done: () => boolean) {
    for (let i = 0; i < 100 && !done(); i++) await new Promise((resolve) => setTimeout(resolve, 10));
  }

  /** The tab goes to the background, or comes back to the front, as the browser tells the page. */
  function setVisible(visible: boolean) {
    const state = vi.spyOn(document, "visibilityState", "get");
    if (visible) state.mockRestore();
    else state.mockReturnValue("hidden");
    document.dispatchEvent(new Event("visibilitychange"));
  }

  describe("automatic authenticator step", () => {
    const otp = '<form><label>Authenticator code<input id="totp" autocomplete="one-time-code"></label></form>';
    beforeEach(async () => {
      vi.spyOn(document, "hasFocus").mockReturnValue(true);
      await pages.calls.suggest({ tabId: 7 });
      fillPrompt = async () => ({ username: "ann", password: "secret" });
    });

    it.each(siteCases)("continues only eligible sign-ins on $id", async (fixture) => {
      const stop = startDocument();
      await pages.fillTab(7, PAGE, "h1");
      stop();
      vi.useFakeTimers({ toFake: ["setTimeout", "clearTimeout", "performance"] });
      try {
        startDocument(fixture.html);
        const fields = Array.from(document.querySelectorAll("input"));
        const before = fields.map((field) => field.value);
        await vi.advanceTimersByTimeAsync(600);
        const fill = fixture.expect === "fill";
        expect(messages.filter((m) => m.kind === "totp_step")).toHaveLength(fill ? 1 : 0);
        expect(fields.map((field) => field.value)).toEqual(
          fields.map((field, i) => (fill && field.hasAttribute("data-code") ? "012345" : before[i])),
        );
      } finally {
        vi.useRealTimers();
      }
    });

    it("continues across username, password and code documents, without submitting", async () => {
      const stop = await signIn();
      await until(() => byId("password").value !== "");
      expect(byId("password").value).toBe("secret");
      stop();
      startDocument(otp.replace("</form>", '<button id="go">Verify</button></form>'));
      const click = vi.fn();
      byId("go").addEventListener("click", click);
      await until(() => byId("totp").value !== "");
      expect(byId("totp").value).toBe("012345");
      expect(click).not.toHaveBeenCalled();
      expect(messages.filter((message) => message.kind === "totp_step")).toHaveLength(1);
    });

    it("catches a synchronous replacement and fills only one logical group", async () => {
      startDocument();
      byId("password").addEventListener("input", () => {
        render("<fieldset><legend>Authenticator app</legend>" + '<input maxlength="1">'.repeat(6) + "</fieldset>");
      });
      await pages.fillTab(7, PAGE, "h1");
      const digits = () => Array.from(document.querySelectorAll("input"), (field) => field.value).join("");
      await until(() => digits() === "012345");
      expect(digits()).toBe("012345");
      render(otp);
      await scanned();
      expect(byId("totp").value).toBe("");
    });

    it.each([0, 265])("counts the time a field added %i ms into a scan already waited", async (offset) => {
      const stop = startDocument();
      await pages.fillTab(7, PAGE, "h1");
      stop();
      vi.useFakeTimers({ toFake: ["setTimeout", "clearTimeout", "performance"] });
      try {
        startDocument("<main></main>");
        document.body.append(document.createElement("div"));
        await vi.advanceTimersByTimeAsync(offset);
        render(otp);
        // The page scan runs at 300 ms. Even the last field gets 100 ms to settle.
        const due = Math.max(300 - offset, 100);
        await vi.advanceTimersByTimeAsync(due - 5);
        expect(messages.some((m) => m.kind === "totp_step")).toBe(false);
        await vi.advanceTimersByTimeAsync(10);
        expect(messages.filter((m) => m.kind === "totp_step")).toHaveLength(1);
      } finally {
        vi.useRealTimers();
      }
    });

    it("recognizes a delayed challenge after the password step disappears", async () => {
      startDocument();
      await pages.fillTab(7, PAGE, "h1");
      await scanned();
      render(otp);
      await until(() => byId("totp").value !== "");
      expect(byId("totp").value).toBe("012345");
    });

    it.each([
      '<input autocomplete="one-time-code">',
      otp.replace("Authenticator code", "SMS code"),
      otp.replace("Authenticator code", "Email code"),
      otp.replace("Authenticator code", "Recovery code"),
      otp.replace("Authenticator code", "Set up authenticator"),
      otp.replace("</form>", "<h2>Set up authenticator</h2></form>"),
      otp.replace("<form>", "<form><h2>Set up your authenticator</h2>"),
      otp.replace("Authenticator code", "Резервний код"),
      otp.replace("Authenticator code", "Card verification"),
      otp.replace("<input", '<input value="1"'),
      otp + otp,
      "<header><h2>Set up authenticator</h2></header>" + otp,
      otp.replace("<form>", "<form><h1>Sign in</h1><h2>Set up authenticator</h2>"),
      '<h1>Acme</h1><main><h2>Set up authenticator</h2><input id="totp" autocomplete="one-time-code"></main>',
      "<h2>Set up authenticator</h2>" + otp,
      "<h2>Set up authenticator</h2><p>Enter your first code.</p>" + otp,
      "<main><h2>Set up authenticator</h2><p>Enter your first code.</p>" + otp + "</main>",
      otp.replace("<form>", '<form><input name="login" readonly value="bob">'),
      otp.replace("<form>", '<form><input autocomplete="section-login username" value="bob">'),
      otp.replace("<form>", '<form><input autocomplete="username" value="bob">'),
    ])("leaves manual challenges alone for %s", async (markup) => {
      const stop = startDocument();
      await pages.fillTab(7, PAGE, "h1");
      stop();
      startDocument(markup);
      await scanned();
      const code = document.querySelector<HTMLInputElement>('[autocomplete="one-time-code"]');
      expect(code?.value).toBe(code?.getAttribute("value") ?? "");
    });

    it.each([
      otp + "<section><h2>Use a recovery code</h2></section>",
      "<div hidden><h2>SMS verification</h2></div>" + otp,
      '<h2 style="visibility:hidden">SMS verification</h2>' + otp,
      '<form><h2 style="visibility:hidden">SMS verification</h2><input id="totp"></form>',
    ])("ignores unrelated or hidden headings in %s", async (markup) => {
      const stop = startDocument();
      await pages.fillTab(7, PAGE, "h1");
      stop();
      startDocument("<main>" + markup + "</main>");
      // Model the missing layout box inside a hidden panel in happy-dom.
      const hidden = document.querySelector("[hidden] h2");
      if (hidden) vi.spyOn(hidden, "getClientRects").mockReturnValue(Object.assign([], { item: () => null }));
      await until(() => byId("totp").value !== "");
      expect(byId("totp").value).toBe("012345");
    });

    const titled = "<h2>Enter the code from your authenticator app</h2>";
    const generic = '<form><label>Verification code<input id="code" autocomplete="one-time-code"></label></form>';

    it.each([
      titled + generic,
      generic.replace("<form>", "<form>" + titled),
      '<div role="heading">認証アプリ</div>' + generic,
      titled + "<form>" + '<input maxlength="1">'.repeat(6) + "</form>",
    ])("uses the form title to identify a challenge in %s", async (markup) => {
      const stop = startDocument();
      await pages.fillTab(7, PAGE, "h1");
      stop();
      startDocument(markup);
      const digits = () => Array.from(document.querySelectorAll("input"), (field) => field.value).join("");
      await until(() => digits() === "012345");
      expect(digits()).toBe("012345");
      expect(messages.filter((m) => m.kind === "totp_step")).toHaveLength(1);
    });

    it.each([
      "<h2>Verification code</h2>" + generic,
      "<h2>Set up your authenticator app</h2>" + generic,
      "<h2>Link your authenticator app</h2>" + generic,
      "<h2>Lost access to your authenticator app?</h2>" + generic,
      titled + '<form id="other"></form><input form="other" id="code" autocomplete="one-time-code">',
      titled + generic.replace("<form>", "<form><p>Scan the QR code first</p>"),
      titled + generic.replace("<form>", "<form><p>We sent an SMS</p>"),
      titled + generic.replace("Verification code", "Recovery code"),
      titled + generic.replace("Verification code", "Email code"),
      titled + generic.replace("Verification code", "Payment code"),
      titled + generic.replace("<form>", '<form><input name="login" value="a"><input name="username" value="b">'),
      titled + generic.replace('autocomplete="one-time-code"', 'inputmode="numeric"'),
      titled + "<div>Another section</div>" + generic,
      titled.replace("<h2>", '<h2 style="opacity:0">') + generic,
      titled.replace("<h2>", '<h2 style="visibility:hidden">') + generic,
      generic + titled,
    ])("does not request a code from an ambiguous title or field in %s", async (markup) => {
      const stop = startDocument();
      await pages.fillTab(7, PAGE, "h1");
      stop();
      startDocument(markup);
      await scanned();
      expect(messages.some((m) => m.kind === "totp_step")).toBe(false);
      expect(byId("code").value).toBe("");
    });

    it("rechecks the authenticator title after focus", async () => {
      const stop = startDocument();
      await pages.fillTab(7, PAGE, "h1");
      stop();
      startDocument(titled + generic);
      byId("code").addEventListener("focus", () => {
        document.querySelector("h2")!.textContent = "Enter the code from your email";
      });
      await scanned();
      expect(messages.some((m) => m.kind === "totp_step")).toBe(true);
      expect(byId("code").value).toBe("");
    });

    it("accepts a localized authenticator label without a TOTP identifier", async () => {
      startDocument();
      await pages.fillTab(7, PAGE, "h1");
      render(otp.replace("Authenticator code", "認証アプリ").replace("totp", "code"));
      await until(() => byId("code").value !== "");
      expect(byId("code").value).toBe("012345");
    });

    it("continues when a challenge becomes enabled after page load", async () => {
      const stop = startDocument();
      await pages.fillTab(7, PAGE, "h1");
      stop();
      startDocument(otp.replace("<input", "<input disabled"));
      await scanned();
      byId("totp").disabled = false;
      await until(() => byId("totp").value !== "");
      expect(byId("totp").value).toBe("012345");
    });

    it("ignores a remember-account checkbox when checking the username", async () => {
      startDocument();
      await pages.fillTab(7, PAGE, "h1");
      render(otp.replace("</form>", '<label>Remember this account<input type="checkbox" value="on"></label></form>'));
      await until(() => byId("totp").value !== "");
      expect(byId("totp").value).toBe("012345");
    });

    it.each(["account", "heading", "group", "form"])(
      "rechecks a changed %s on focus before writing",
      async (change) => {
        startDocument();
        await pages.fillTab(7, PAGE, "h1");
        render(otp);
        byId("totp").addEventListener("focus", () => {
          if (change === "form") {
            document.body.insertAdjacentHTML("beforeend", otp.replace('id="totp"', 'id="other"'));
            return;
          }
          const content =
            change === "account"
              ? '<input autocomplete="username" value="bob">'
              : change === "heading"
                ? "<h2>Set up authenticator</h2>"
                : '<input autocomplete="one-time-code">';
          byId("totp").form!.insertAdjacentHTML("afterbegin", content);
        });
        await until(() => messages.some((m) => m.kind === "totp_step"));
        await scanned();
        expect(byId("totp").value).toBe("");
      },
    );

    it("honors Escape before a dynamically added field is scanned", async () => {
      const stop = startDocument();
      await pages.fillTab(7, PAGE, "h1");
      stop();
      startDocument("<main></main>");
      render(otp);
      const key = new KeyboardEvent("keydown", { key: "Escape", bubbles: true });
      Object.defineProperty(key, "isTrusted", { value: true });
      byId("totp").dispatchEvent(key);
      await until(() => messages.some((m) => m.kind === "totp_cancel" || m.kind === "totp_step"));
      expect(messages.some((m) => m.kind === "totp_cancel")).toBe(true);
      expect(byId("totp").value).toBe("");
    });

    it("resumes when a challenge slides into view without focus", async () => {
      const stop = startDocument();
      await pages.fillTab(7, PAGE, "h1");
      stop();
      startDocument("<main></main>");
      render(otp);
      const field = byId("totp");
      field.style.transform = "translateX(200vw)";
      vi.spyOn(field, "getBoundingClientRect").mockImplementation(
        () => new DOMRect(field.style.transform ? 10000 : 10, 10, 200, 32),
      );
      await scanned();
      await scanned();
      expect(field.value).toBe("");
      field.removeAttribute("style");
      await until(() => field.value !== "");
      expect(field.value).toBe("012345");
    });

    it("honors dismissal while the new document looks up the pending sign-in", async () => {
      const stop = startDocument();
      await pages.fillTab(7, PAGE, "h1");
      stop();
      const original = pages.onContentMessage.bind(pages);
      let release!: () => void;
      const gate = new Promise<void>((resolve) => {
        release = resolve;
      });
      vi.spyOn(pages, "onContentMessage").mockImplementation(async (message, sender) => {
        const result = await original(message, sender);
        if ((message as ContentMessage).kind === "totp_pending") await gate;
        return result;
      });
      startDocument(otp);
      await until(() => messages.filter((m) => m.kind === "totp_pending").length >= 2);
      document.dispatchEvent(new KeyboardEvent("keydown", { key: "Escape" }));
      release();
      await scanned();
      expect(byId("totp").value).toBe("");
      expect(messages.some((m) => m.kind === "totp_cancel")).toBe(true);
    });

    it("rechecks the challenge after the field takes focus", async () => {
      startDocument();
      await pages.fillTab(7, PAGE, "h1");
      render(otp);
      byId("totp").addEventListener("focus", () => byId("totp").setAttribute("aria-label", "SMS code"));
      await until(() => messages.some((m) => m.kind === "totp_step"));
      await scanned();
      expect(byId("totp").value).toBe("");
    });

    it("ignores synthetic input events from an empty widget", async () => {
      startDocument();
      await pages.fillTab(7, PAGE, "h1");
      render(otp);
      byId("totp").dispatchEvent(new Event("input", { bubbles: true }));
      await until(() => byId("totp").value !== "");
      expect(byId("totp").value).toBe("012345");
    });

    it("cancels a background page even if it becomes visible before the first input", async () => {
      const stop = startDocument();
      await pages.fillTab(7, PAGE, "h1");
      stop();
      setVisible(false);
      startDocument("<main></main>");
      setVisible(true);
      render(otp);
      await until(() => messages.some((m) => m.kind === "totp_cancel" || m.kind === "totp_step"));
      expect(messages.some((m) => m.kind === "totp_cancel")).toBe(true);
      expect(byId("totp").value).toBe("");
    });

    it("rejects a challenge that first loads in a background tab", async () => {
      const stop = startDocument();
      await pages.fillTab(7, PAGE, "h1");
      stop();
      setVisible(false);
      startDocument(otp);
      await scanned();
      setVisible(true);
      window.dispatchEvent(new Event("focus"));
      await scanned();
      expect(byId("totp").value).toBe("");
      expect(messages.some((m) => m.kind === "totp_cancel")).toBe(true);
    });

    it.each(["checkbox", "radio"])("keeps waiting after a %s toggle", async (type) => {
      startDocument(FORM + '<input id="remember" type="' + type + '">');
      await pages.fillTab(7, PAGE, "h1");
      const toggle = new Event("input", { bubbles: true });
      Object.defineProperty(toggle, "isTrusted", { value: true });
      byId("remember").dispatchEvent(toggle);
      render(otp);
      await until(() => byId("totp").value !== "");
      expect(byId("totp").value).toBe("012345");
    });

    it("skips the lookup on pages without fillable inputs", async () => {
      startDocument('<input type="hidden"><input type="search"><input type="checkbox">');
      await scanned();
      expect(messages.some((m) => m.kind === "totp_pending")).toBe(false);
    });

    it.each(["revealed", "shadow"])("detects removal of a %s password", async (variant) => {
      const stop = startDocument();
      await pages.fillTab(7, PAGE, "h1");
      stop();
      startDocument('<div id="stage"></div>' + otp);
      const stage = byId<HTMLElement>("stage");
      const root = variant === "shadow" ? stage.attachShadow({ mode: "open" }) : stage;
      root.innerHTML = FORM;
      await scanned();
      if (variant === "revealed") {
        byId("password").type = "text";
        await scanned();
      }
      expect(byId("totp").value).toBe("");
      root.querySelector("form")!.remove();
      await until(() => byId("totp").value !== "");
      expect(byId("totp").value).toBe("012345");
    });

    it("disarms the tab when it goes into the background", async () => {
      startDocument();
      await pages.fillTab(7, PAGE, "h1");
      setVisible(false);
      setVisible(true);
      render(otp);
      await scanned();
      expect(messages.some((m) => m.kind === "totp_cancel")).toBe(true);
      expect(await pages.onContentMessage({ kind: "totp_pending", doc: tokens[0] }, SENDER)).toBeNull();
    });

    it("cancels even if the user clears what they typed", async () => {
      startDocument();
      await pages.fillTab(7, PAGE, "h1");
      render(otp);
      const input = byId("totp");
      input.value = "4";
      const typed = new Event("input", { bubbles: true });
      Object.defineProperty(typed, "isTrusted", { value: true });
      input.dispatchEvent(typed);
      input.value = "";
      await scanned();
      expect(messages.some((m) => m.kind === "totp_step")).toBe(false);
    });

    it.each(["paste", "Escape"])("stops waiting after %s", async (action) => {
      startDocument();
      await pages.fillTab(7, PAGE, "h1");
      render(otp);
      byId("totp").dispatchEvent(
        action === "paste"
          ? new Event("paste", { bubbles: true })
          : new KeyboardEvent("keydown", { key: action, bubbles: true }),
      );
      await scanned();
      expect(messages.some((message) => message.kind === "totp_step")).toBe(false);
    });

    it.each(["visibility", "opacity", "remove"])(
      "resumes a pending step after a %s change without focus",
      async (change) => {
        startDocument(
          change === "remove"
            ? FORM
            : FORM +
                '<div id="stage" style="' +
                (change === "visibility" ? "visibility:hidden" : "opacity:0") +
                '">' +
                otp +
                "</div>",
        );
        await pages.fillTab(7, PAGE, "h1");
        if (change === "remove") document.body.insertAdjacentHTML("beforeend", otp);
        else byId("password").form!.remove();
        await scanned();
        expect(byId("totp").value).toBe("");
        if (change === "remove") await scanned();
        if (change === "remove") byId("password").form!.remove();
        else byId("stage").removeAttribute("style");
        await until(() => byId("totp").value !== "");
        expect(byId("totp").value).toBe("012345");
      },
    );

    it("does not arm on an existing challenge", async () => {
      startDocument(FORM + otp);
      await pages.fillTab(7, PAGE, "h1");
      render(otp);
      await scanned();
      expect(messages.some((message) => message.kind === "totp_step")).toBe(false);
    });
  });

  /** The content scripts' `password_step` reports, in order. */
  const reports = () => messages.filter((it) => it.kind === "password_step");

  /** A fill of target `step` with the token of [report], for the document that sent it last. */
  const stepFill = (report: { step: string }, password = "pw") =>
    ({
      kind: "fill",
      target: "step",
      step: report.step,
      username: "bob",
      password,
      doc: tokens.at(-1)!,
      origin: ORIGIN,
    }) as const;

  /**
   * The popup fills the username step of a new document, which then
   * navigates to the password step, [next]; the invalidation of its document.
   */
  async function signIn(next = PASSWORD_STEP): Promise<() => void> {
    const stopFirst = startDocument(USERNAME_STEP);
    fillPrompt = async () => ({ username: "ann", password: "secret" });
    await pages.fillTab(7, PAGE, "h1");
    expect(byId("username").value).toBe("ann");
    stopFirst();
    return startDocument(next);
  }

  it("fills the password of the next page after a fill of the username alone, asking once, without its username", async () => {
    await signIn();
    await until(() => byId("password").value !== "");
    expect(byId("password").value).toBe("secret");
    expect(byId("account").value).toBe("ann");
    const fills = sent.filter((it) => it.message.kind === "fill").map((it) => it.message);
    expect(reports()).toEqual([
      {
        kind: "password_step",
        step: expect.stringMatching(/^[0-9a-f]{32}$/),
        url: PAGE,
        account: "ann",
        doc: expect.stringMatching(/^[0-9a-f]{32}$/),
      },
    ]);
    expect(fills).toEqual([
      expect.objectContaining({ target: "page", username: "ann", password: "secret" }),
      expect.objectContaining({ target: "step", step: reports()[0]!.step, password: "secret" }),
    ]);
    expect(fills[1]).not.toHaveProperty("username");
  });

  it("asks when a password field that a style showed gets focus: the watcher sees no change", async () => {
    await signIn(PASSWORD_STEP.replace(`type="password"`, `type="password" style="visibility: hidden"`));
    await scanned();
    expect(reports()).toEqual([]);
    byId("password").style.visibility = "";
    byId("password").focus();
    await until(() => byId("password").value !== "");
    expect(byId("password").value).toBe("secret");
  });

  it("fills the password that a single-page app shows after the username, and never the username", async () => {
    startDocument(
      `<form><input id="username" autocomplete="username"><input id="password" type="password" style="visibility: hidden"></form>`,
    );
    fillPrompt = async () => ({ username: "ann", password: "secret" });
    await pages.fillTab(7, PAGE, "h1");
    expect([byId("username").value, byId("password").value]).toEqual(["ann", ""]);
    byId("password").style.visibility = "";
    byId("password").focus();
    await until(() => byId("password").value !== "");
    expect([byId("username").value, byId("password").value]).toEqual(["ann", "secret"]);
  });

  it("asks again once a username fill was answered, for a step shown during the fill: one shown before waits for focus", async () => {
    fillPrompt = async () => ({ username: "ann", password: "secret" });
    // A single-page app shows the step by a style, which the watcher doesn't see, as the username is filled.
    const stop = startDocument(
      `<form><input id="username" autocomplete="username"></form><form><input id="password" type="password" style="visibility: hidden"></form>`,
    );
    byId("username").addEventListener("input", () => {
      byId("password").style.visibility = "";
      byId("password").focus();
    });
    await pages.fillTab(7, PAGE, "h1");
    // The fill wrote the username alone; the look after it finds the step.
    expect([byId("username").value, byId("password").value]).toEqual(["ann", ""]);
    await until(() => byId("password").value !== "");
    expect(byId("password").value).toBe("secret");
    stop();

    // A step the background refused, before the username was filled: the
    // user didn't go on to it, after one fill or two in a row.
    startDocument(`
      <form><input id="username" autocomplete="username"><input type="password" style="visibility: hidden"></form>
      <form><input id="password" type="password"></form>`);
    await until(() => reports().length === 2);
    await pages.fillTab(7, PAGE, "h1");
    await pages.fillTab(7, PAGE, "h1");
    expect(byId("username").value).toBe("ann");
    await scanned();
    expect(byId("password").value).toBe("");
    expect(reports()).toHaveLength(2);
    // Focus tells when they do.
    byId("password").focus();
    await until(() => byId("password").value !== "");
    expect(byId("password").value).toBe("secret");
    expect(reports()).toHaveLength(3);
  });

  it("fills the field its token names, once, with the password alone: a later report doesn't take it over", async () => {
    holdSteps = true;
    startDocument(`
      <form><input name="username" readonly value="ann"><input id="p1" type="password"></form>
      <form><input name="username" readonly value="ann"><input id="p2" type="password"></form>`);
    // Two steps at once: a scan can't tell which one the user is on, and reports neither.
    await scanned();
    expect(reports()).toEqual([]);
    // Focus tells.
    byId("p1").focus();
    byId("p2").focus();
    await until(() => reports().length === 2);
    const [first, second] = reports();
    expect(await deliver(stepFill(first!))).toEqual({ ok: true });
    expect([byId("p1").value, byId("p2").value]).toEqual(["pw", ""]);
    expect(Array.from(document.querySelectorAll<HTMLInputElement>("[name=username]"), (it) => it.value)).toEqual([
      "ann",
      "ann",
    ]);
    for (const step of [first!, { step: "0".repeat(32) }])
      expect(await deliver(stepFill(step))).toEqual({ ok: false, reason: "no_form" });
    // Nor once its form shows another account than the background was told.
    document.querySelectorAll<HTMLInputElement>("[name=username]")[1]!.value = "bob";
    expect(await deliver(stepFill(second!))).toEqual({ ok: false, reason: "no_form" });
    expect(byId("p2").value).toBe("");
  });

  it("asks nothing for a field the page covers, or in a tab in the background, and fills nothing there", async () => {
    holdSteps = true;
    vi.spyOn(document, "elementFromPoint").mockReturnValue(document.body);
    startDocument(PASSWORD_STEP);
    byId("password").focus();
    await scanned();
    expect(reports()).toEqual([]);

    vi.spyOn(document, "elementFromPoint").mockReturnValue(byId("password"));
    const hidden = vi.spyOn(document, "visibilityState", "get").mockReturnValue("hidden");
    byId("password").blur();
    byId("password").focus();
    await scanned();
    expect(reports()).toEqual([]);

    hidden.mockRestore();
    byId("password").blur();
    byId("password").focus();
    await until(() => reports().length === 1);
    // The tab went to the background, or the page covered the field, before the fill came.
    vi.spyOn(document, "visibilityState", "get").mockReturnValue("hidden");
    expect(await deliver(stepFill(reports()[0]!))).toEqual({ ok: false, reason: "no_form" });
    expect(byId("password").value).toBe("");
  });

  it("asks for the step of a page that loaded in a background tab once the tab is in front, detecting nothing before", async () => {
    const stopFirst = startDocument(USERNAME_STEP);
    fillPrompt = async () => ({ username: "ann", password: "secret" });
    await pages.fillTab(7, PAGE, "h1");
    stopFirst();
    // The user went to another tab as the next page loaded. Detection asks
    // every field of the form for its boxes.
    setVisible(false);
    const detections = vi.spyOn(Element.prototype, "getClientRects");
    startDocument(PASSWORD_STEP);
    await scanned();
    expect(reports()).toEqual([]);
    expect(detections).not.toHaveBeenCalled();

    setVisible(true);
    await until(() => byId("password").value !== "");
    expect(byId("password").value).toBe("secret");
    expect(reports()).toHaveLength(1);
  });

  it("asks on a return to the tab only when it missed a step in the background, once", async () => {
    holdSteps = true;
    startDocument(PASSWORD_STEP.replace(`type="password"`, `type="password" style="visibility: hidden"`));
    await scanned();
    // Shown by a style, which no scan sees: a return to the tab that missed nothing asks nothing, focus tells.
    byId("password").style.visibility = "";
    setVisible(false);
    setVisible(true);
    await scanned();
    expect(reports()).toEqual([]);

    // A single-page app shows the next step while the tab is in the background.
    setVisible(false);
    document.body.innerHTML = PASSWORD_STEP;
    await scanned();
    expect(reports()).toEqual([]);
    setVisible(true);
    await until(() => reports().length === 1);
    setVisible(false);
    setVisible(true);
    await scanned();
    expect(reports()).toHaveLength(1);
  });

  it("asks on a return to the tab for a step shown as the username was filled, the tab put in the background before the look after the fill", async () => {
    holdSteps = true;
    fillPrompt = async () => ({ username: "ann", password: "secret" });
    startDocument(
      `<form><input id="username" autocomplete="username"></form><form><input id="password" type="password" style="visibility: hidden"></form>`,
    );
    byId("username").addEventListener("input", () => (byId("password").style.visibility = ""));
    await pages.fillTab(7, PAGE, "h1");
    expect([byId("username").value, byId("password").value]).toEqual(["ann", ""]);
    // Its report on focus right after the fill goes unanswered, as one the
    // background refused before it had the fill's answer.
    byId("password").focus();
    await until(() => reports().length === 1);
    setVisible(false);
    await scanned();
    expect(reports()).toHaveLength(1);
    // The look after the fill, not a plain scan: a step found since the fill began is asked for again, once.
    setVisible(true);
    await until(() => reports().length === 2);
    setVisible(false);
    setVisible(true);
    await scanned();
    expect(reports()).toHaveLength(2);
  });

  it("writes nothing into a field that the page's focus or key handlers changed first", async () => {
    holdSteps = true;
    const stop = startDocument(PASSWORD_STEP);
    await until(() => reports().length === 1);
    const field = byId("password");
    field.addEventListener("keydown", () => (field.value = "typed"), { once: true });
    // The step changed: not the one the background was told of.
    expect(await deliver(stepFill(reports()[0]!))).toEqual({ ok: false, reason: "field_gone" });
    expect(field.value).toBe("typed");

    // Shown as plain text, though it still says it's the current password.
    stop();
    startDocument(PASSWORD_STEP.replace(`type="password"`, `type="password" autocomplete="current-password"`));
    await until(() => reports().length === 2);
    byId("password").addEventListener("focus", () => (byId("password").type = "text"), { once: true });
    expect(await deliver(stepFill(reports()[1]!))).toEqual({ ok: false, reason: "field_gone" });
    expect(byId("password").value).toBe("");
  });

  it("fills nothing once the reported field is in another form, or the page at another URL", async () => {
    holdSteps = true;
    const stop = startDocument(`
      <form><input name="username" readonly value="ann"><input id="password" type="password"></form>
      <form id="other"><input name="username" readonly value="ann"></form>`);
    await until(() => reports().length === 1);
    // A single-page app reuses the input in another form, of the same account.
    byId("other").append(byId("password"));
    expect(await deliver(stepFill(reports()[0]!))).toEqual({ ok: false, reason: "no_form" });
    expect(byId("password").value).toBe("");

    stop();
    startDocument(PASSWORD_STEP);
    await until(() => reports().length === 2);
    history.pushState(null, "", "/elsewhere");
    expect(await deliver(stepFill(reports()[1]!))).toEqual({ ok: false, reason: "no_form" });
    expect(byId("password").value).toBe("");
  });

  it("forgets each report once the background answered it", async () => {
    startDocument(PASSWORD_STEP);
    await until(() => reports().length === 1);
    // Nothing is armed: the background answers without a fill.
    await scanned();
    expect(await deliver(stepFill(reports()[0]!))).toEqual({ ok: false, reason: "no_form" });
    // Nor a report of focus.
    byId("password").focus();
    await until(() => reports().length === 2);
    await scanned();
    expect(await deliver(stepFill(reports()[1]!))).toEqual({ ok: false, reason: "no_form" });
    expect(byId("password").value).toBe("");
  });

  it("signs in on a step whose username the site filled with the account, with the option on", async () => {
    await new OptionsStore(fakeBrowser.storage.local).setOptions({ submitAfterFill: true });
    await signIn(
      `<form id="f"><input id="account" name="username" value="ann"><input id="password" type="password"><button id="go">Sign in</button></form>`,
    );
    const events = recordSignIn();
    await until(() => events.length === 2);
    expect(events).toEqual(["click", "submit"]);
    expect([byId("account").value, byId("password").value]).toEqual(["ann", "secret"]);
  });

  it("tells which fills wrote the username of a sign-in alone", async () => {
    const fill = { kind: "fill", target: "focused", username: "ann", password: "pw", origin: ORIGIN } as const;
    for (const [html, step] of [
      [USERNAME_STEP, true],
      // The password shows later.
      [`<form><input name="username"><input type="password" style="visibility: hidden"></form>`, true],
      [`<form><input name="username"><input type="password" autocomplete="new-password"></form>`, false],
      [`<form><input name="username"><input type="password"></form>`, false],
    ] as const) {
      const stop = startDocument(html);
      document.querySelector("input")!.focus();
      await deliver({ kind: "save_bar_show" });
      expect(await deliver({ ...fill, doc: tokens.at(-1)! }), html).toEqual(
        step ? { ok: true, passwordStep: true } : { ok: true },
      );
      stop();
    }
  });

  it("fills the form of the last login field when focus moved into a comment box", async () => {
    const stop = startDocument(
      `<form><input id="username" name="username"><input id="password" type="password"></form><textarea id="comment"></textarea>`,
    );
    byId("username").focus();
    await scanned();
    byId("comment").focus();
    await deliver({ kind: "save_bar_show" });
    const fill = { kind: "fill", target: "focused", username: "ann", password: "pw", origin: ORIGIN } as const;
    expect(await deliver({ ...fill, doc: tokens.at(-1)! })).toEqual({ ok: true });
    expect([byId("username").value, byId("password").value]).toEqual(["ann", "pw"]);
    stop();
  });

  it("asks nothing with the option off, or on a form with a username to type", async () => {
    await new OptionsStore(fakeBrowser.storage.local).setOptions({ fillPasswordStep: false });
    const stop = await signIn();
    byId("password").focus();
    await scanned();
    expect(reports()).toEqual([]);
    expect(byId("password").value).toBe("");

    stop();
    await new OptionsStore(fakeBrowser.storage.local).setOptions({ fillPasswordStep: true });
    startDocument();
    byId("password").focus();
    await scanned();
    expect(reports()).toEqual([]);
  });
});

describe("the sign-in after a fill", () => {
  const SIGN_IN = `<form id="f"><input id="username" name="username"><input id="password" type="password"><button id="go">Sign in</button></form>`;

  it("follows the answer to the fill, once", async () => {
    await new OptionsStore(fakeBrowser.storage.local).setOptions({ submitAfterFill: true });
    startDocument(SIGN_IN);
    const events = recordSignIn();
    fillPrompt = async () => ({ username: "ann", password: "secret" });
    await pages.fillTab(7, PAGE, "h1");
    expect(sent.at(-1)!.message).toMatchObject({ kind: "fill", target: "page", submit: true });
    // The background has the answer: nothing clicked yet.
    expect(events).toEqual([]);
    await scanned();
    expect(events).toEqual(["click", "submit"]);
    await scanned();
    expect(events).toHaveLength(2);
  });

  it("clicks nothing once the page signed in on the fill's own events", async () => {
    await new OptionsStore(fakeBrowser.storage.local).setOptions({ submitAfterFill: true });
    startDocument(SIGN_IN);
    const events = recordSignIn();
    // An AJAX sign-in as the password changes, while the fill runs.
    byId("password").addEventListener("change", () => byId<HTMLFormElement>("f").requestSubmit());
    fillPrompt = async () => ({ username: "ann", password: "secret" });
    await pages.fillTab(7, PAGE, "h1");
    expect(events).toEqual(["submit"]);
    await scanned();
    expect(events).toEqual(["submit"]);
  });

  it("is cancelled by the next fill, and not asked for by a command without `submit: true`", async () => {
    startDocument(SIGN_IN);
    const events = recordSignIn();
    await deliver({ kind: "save_bar_show" });
    const own = tokens.at(-1)!;
    const fill = { kind: "fill", target: "page", username: "ann", password: "pw", doc: own, origin: ORIGIN } as const;
    expect(await deliver({ ...fill, submit: true })).toEqual({ ok: true });
    // Any fill, even one that finds nothing to fill.
    expect(await deliver({ kind: "fill_totp", target: "page", code: "123456", doc: own, origin: ORIGIN })).toEqual({
      ok: false,
      reason: "no_otp_field",
    });
    await deliver({ ...fill, submit: "yes" } as unknown as ContentCommand);
    await scanned();
    expect(events).toEqual([]);
  });
});

describe("an update of the extension", () => {
  /** Starts a copy of the content script with WXT's own context, as the browser or the background's re-injection does. */
  function startCopy(): ContentScriptContext {
    const ctx = new ContentScriptContext("content", { noScriptStartedPostMessage: true });
    contentScript.main(ctx);
    stops.push(() => ctx.abort());
    return ctx;
  }

  // The save bar's iframe; at about:blank here.
  const settings = (window as unknown as { happyDOM: { settings: { enableIframePageLoading: boolean } } }).happyDOM
    .settings;
  const id = fakeBrowser.runtime.id;
  beforeEach(() => {
    settings.enableIframePageLoading = true;
    vi.spyOn(fakeBrowser.runtime, "getURL").mockReturnValue("about:blank");
  });
  afterEach(() => {
    settings.enableIframePageLoading = false;
    fakeBrowser.runtime.id = id;
    vi.restoreAllMocks();
  });

  /** The hosts of the extension's UI in the page. */
  const hosts = () => Array.from(document.documentElement.children).filter((it) => it.localName === "div");

  /** A login submitted on the page: the background asks the content script to show the save bar, in the UI's host. */
  async function offerSave() {
    const candidate = { username: "ann", password: "new-pass" };
    await pages.onContentMessage({ kind: "save_candidate", candidate, doc: STALE }, SENDER);
    await scanned();
  }

  it("tears down a script it orphaned as a field gets focus: its UI goes, and nothing is sent", async () => {
    render(FORM);
    const ctx = startCopy();
    await offerSave();
    expect(hosts()).toHaveLength(1);

    // Chromium: the extension's APIs are gone, and a call throws at once.
    fakeBrowser.runtime.id = undefined as never;
    const sendMessage = vi.spyOn(fakeBrowser.runtime, "sendMessage").mockImplementation(() => {
      throw new Error("Extension context invalidated.");
    });
    byId("username").focus();
    await scanned();
    // Not `isValid`, whose read would tear the script down itself.
    expect(ctx.signal.aborted).toBe(true);
    expect(hosts()).toEqual([]);
    expect(sendMessage).not.toHaveBeenCalled();
  });

  it("sends nothing from an orphaned script, and never throws where the call throws at once", async () => {
    let reads = 0;
    let gone = false;
    const ctx = {
      get isInvalid() {
        reads++;
        return gone;
      },
    };
    const send = orphanSafe(ctx, (_message: string): Promise<string> => {
      throw new Error("Extension context invalidated.");
    });
    await expect(send("menu_open")).resolves.toBeUndefined();
    // Asked again after the failure: the extension may have gone meanwhile.
    expect(reads).toBe(2);
    gone = true;
    const answer = vi.fn(async () => "token");
    await expect(orphanSafe(ctx, answer)("menu_open")).resolves.toBeUndefined();
    expect(answer).not.toHaveBeenCalled();
  });

  it("starts a copy that replaces the live one in its frame: one UI, one answer", async () => {
    render(FORM);
    const first = startCopy();
    await offerSave();
    expect(hosts()).toHaveLength(1);

    const second = startCopy();
    expect(first.signal.aborted).toBe(true);
    expect(second.signal.aborted).toBe(false);
    expect(hosts()).toEqual([]);
    // The new copy shows the offer again, as on the page after a navigation.
    await scanned();
    expect(hosts()).toHaveLength(1);
    messages.length = 0;
    await deliver({ kind: "save_bar_show" });
    await scanned();
    expect(messages.map((it) => it.kind)).toEqual(["save_bar_open"]);
    expect(hosts()).toHaveLength(1);
  });
});
