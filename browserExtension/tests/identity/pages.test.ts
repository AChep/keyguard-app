import { beforeEach, describe, expect, it } from "vitest";
import { fakeBrowser } from "wxt/testing/fake-browser";
import { parseContentRequest, type IdentityGroup } from "../../src/lib/page/messages";
import { contentSender, fromContent, LOGIN_ORIGIN, LOGIN_URL, setup, settle } from "../support/pages";
import { itemActions, popupItems } from "../../src/lib/ui/popupItems";

const page = { tabId: 7, origin: LOGIN_ORIGIN };
const choice = { ...page, handle: "home" };
const token = "a".repeat(32);
const item = {
  handle: choice.handle,
  title: "Home",
  available: ["email"] as const,
  details: { account: "Account", folder: "Family" },
};
const response = { items: [item], truncated: false };

async function checkout() {
  const context = setup({ capabilities: ["identities"] });
  const { state, pages } = context;
  const top = contentSender({ frameId: 0, documentId: "top" });
  const group: IdentityGroup = {
    id: [token, token, token].join("."),
    mode: "shipping",
    focused: true,
    fields: { email: token, "postal-code": "b".repeat(32) },
  };
  const groups = [group];
  state.app = (request) =>
    request.type === "suggest_identities" ? response : { values: { email: "private@example.com" } };
  state.contentScript = (message) => {
    if (message.kind === "identity_probe")
      void fromContent(pages, { kind: "identity_report", probe: message.probe, groups: structuredClone(groups) }, top);
    return { ok: true };
  };
  return { ...context, top, group, groups };
}

beforeEach(() => fakeBrowser.reset());
describe("identity suggestions", () => {
  it("retires a pending login shortcut when the user selects an identity", async () => {
    const { pages, state, sent, requests } = await checkout();
    const app = state.app;
    state.app = (request) =>
      request.type === "suggest_identities" || request.type === "fill_identity" ? app(request) : undefined;
    await pages.calls.suggest_identities(page);
    const lookup = Promise.withResolvers<void>();
    state.tabLookup = () => lookup.promise;
    const shortcut = pages.fillCommand(page.tabId);
    await settle();
    await pages.calls.fill_identity(choice);
    lookup.resolve();
    await shortcut;
    expect(requests.map(({ type }) => type)).toEqual(["suggest_identities", "fill_identity"]);
    expect(sent.some(({ message }) => message.kind === "fill")).toBe(false);
  });
  it("rejects malformed fields, duplicate controls and invalid modes at the content boundary", async () => {
    const { group } = await checkout();
    const read = (candidate: unknown) =>
      parseContentRequest({ kind: "identity_report", probe: token, doc: token, groups: [candidate] });
    expect(read(group)).not.toBeNull();
    for (const fields of [{ ssn: token }, { name: "arbitrary" }, { email: token, name: token }, {}])
      expect(read({ ...group, fields })).toBeNull();
    expect(read({ ...group, mode: "gift" })).toBeNull();
  });
  it("shows only the selected section in the inline menu and never sends values to it", async () => {
    const { top, openMenu, sent, requests } = await checkout();
    const { port } = await openMenu("identity", top);
    expect(port.lastView()).toEqual({
      kind: "identities",
      mode: "shipping",
      items: [{ title: "Home", handle: "home", available: ["email"] }],
      truncated: false,
    });
    port.emit({ kind: "fill_identity", handle: "home" });
    await settle();
    expect(requests.map((r) => r.type)).toEqual(["suggest_identities", "fill_identity"]);
    expect(requests[0]).not.toHaveProperty("include_details");
    expect(sent.filter((s) => s.message.kind === "fill_identity")).toMatchObject([
      {
        target: { frameId: 0, documentId: "top" },
        message: { values: { email: "private@example.com" }, url: LOGIN_URL },
      },
    ]);
  });
  it("binds one popup selection and a short lived continuation to the original top document", async () => {
    const { pages, state, requests, top } = await checkout();
    const listed = await pages.calls.suggest_identities(page);
    expect(listed).toEqual({ ...response, mode: "shipping" });
    expect(requests[0]).toMatchObject({ origin: LOGIN_ORIGIN, mode: "shipping", include_details: true, offset: 0 });
    const matches = popupItems([], [], "family", "Card", true, listed);
    expect(matches.identityCount).toBe(1);
    expect(itemActions(matches.items[0]!)).toEqual(["fill"]);
    let key = "";
    const content = state.contentScript;
    const ongoing = (sender = top) => fromContent(pages, { kind: "identity_continue", token: key }, sender);
    const checks: unknown[] = [];
    state.contentScript = async (message) => {
      if (message.kind !== "fill_identity") return content(message);
      key = message.token;
      checks.push(await ongoing(), await ongoing(contentSender()), await ongoing({ ...top, documentId: "new" }));
      state.status = { kind: "locked", unlocking: false };
      pages.statusChanged();
      checks.push(await ongoing());
      state.status = { kind: "unlocked" };
      pages.statusChanged();
      checks.push(await ongoing());
      return { ok: true };
    };
    await pages.calls.fill_identity(choice);
    expect(checks).toEqual([true, false, false, false, false]);
    expect(await ongoing()).toBe(false);
    await expect(pages.calls.fill_identity(choice)).rejects.toThrow();
  });
  it("shows an empty manual menu if the focused section disappeared", async () => {
    const { top, openMenu, groups } = await checkout();
    groups.length = 0;
    const { port } = await openMenu("identity", top);
    expect(port.lastView()).toEqual({ kind: "identities", items: [], truncated: false });
  });
  it("does not post a partial-fill notice when the destination is already gone", async () => {
    const { pages, state, sent } = await checkout();
    await pages.calls.suggest_identities(page);
    const content = state.contentScript;
    state.contentScript = (message) =>
      message.kind === "fill_identity" ? { ok: false, reason: "field_gone" } : content(message);
    await expect(pages.calls.fill_identity(choice)).rejects.toMatchObject({ code: "field_gone" });
    expect(sent.some(({ message }) => message.kind === "identity_incomplete")).toBe(false);
  });
  it("dismisses the stale menu after an incomplete write and keeps the notice", async () => {
    const { top, openMenu, state, sent } = await checkout();
    const { port } = await openMenu("identity", top);
    const content = state.contentScript;
    state.contentScript = (message) =>
      message.kind === "fill_identity" ? { ok: false, reason: "identity_incomplete" } : content(message);
    port.emit({ kind: "fill_identity", handle: "home" });
    await settle();
    expect(sent.map(({ message }) => message.kind)).toContain("identity_incomplete");
    expect(port.disconnected).toBe(true);
  });
  it("asks for focus on ambiguous pages and narrows the lookup to billing", async () => {
    const { pages, groups, group, requests } = await checkout();
    group.focused = false;
    groups.push({ ...group, id: ["d".repeat(32), token, token].join("."), mode: "billing" });
    expect(await pages.calls.suggest_identities(page)).toMatchObject({ focusRequired: true, items: [] });
    expect(requests).toEqual([]);
    groups[1]!.focused = true;
    await pages.calls.suggest_identities(page);
    expect(requests[0]?.mode).toBe("billing");
  });
  it("requires the option, capability, and top frame", async () => {
    const { options, pages, state, requests, sent, top } = await checkout();
    expect(await fromContent(pages, { kind: "identity_supported" }, top)).toBe(true);
    expect(await fromContent(pages, { kind: "menu_open", role: "identity", webauthn: false })).toEqual({
      error: "not_allowed",
    });
    await options.setOptions({ identities: false });
    expect(await pages.calls.suggest_identities(page)).toBeNull();
    await options.setOptions({ identities: true });
    state.capabilities.clear();
    expect(await fromContent(pages, { kind: "identity_supported" }, top)).toBe(false);
    expect(await pages.calls.suggest_identities(page)).toBeNull();
    expect(requests).toEqual([]);
    expect(sent).toEqual([]);
  });
  it.each(["closed", "replaced"])("discards a late popup lookup after the tab or lookup was %s", async (reason) => {
    const { pages, state, requests, group } = await checkout();
    const initial = state.app;
    const late = Promise.withResolvers<typeof response>();
    state.app = () => late.promise;
    const pending = pages.calls.suggest_identities(page).catch(() => null);
    await settle();
    expect(requests).toHaveLength(1);
    state.app = initial;
    if (reason === "closed") pages.tabRemoved(page.tabId);
    else {
      group.mode = "billing";
      await pages.calls.suggest_identities(page);
    }
    late.resolve(response);
    await pending;
    if (reason === "closed") await expect(pages.calls.fill_identity(choice)).rejects.toThrow();
    else {
      await pages.calls.fill_identity(choice);
      expect(requests.at(-1)?.mode).toBe("billing");
    }
  });
  it("paginates only within the same section and rejects an unknown handle", async () => {
    const { pages, group, state, requests } = await checkout();
    await pages.calls.suggest_identities(page);
    state.app = () => ({ items: [{ ...item, handle: "work", title: "Work" }], truncated: false });
    const next = await pages.calls.suggest_identities({ ...page, more: true });
    expect(requests.at(-1)?.offset).toBe(1);
    expect(next?.items.map((entry) => entry.handle)).toEqual(["home", "work"]);
    group.mode = "billing";
    await expect(pages.calls.suggest_identities({ ...page, more: true })).rejects.toThrow();
    await expect(pages.calls.fill_identity({ ...page, handle: "unknown" })).rejects.toThrow();
    expect(requests.map((r) => r.type)).toEqual(["suggest_identities", "suggest_identities"]);
  });
  it("checks the controls before asking for any values", async () => {
    const { group, pages, requests } = await checkout();
    await pages.calls.suggest_identities(page);
    group.fields.email = "d".repeat(32);
    await expect(pages.calls.fill_identity(choice)).rejects.toThrow();
    expect(requests.map((r) => r.type)).toEqual(["suggest_identities"]);
  });
  it.each(["session", "relock", "replacement", "navigation", "url", "mode", "typed", "expanded", "inactive", "option"])(
    "discards a stale approval after %s",
    async (reason) => {
      const { group, pages, state, top, sent, requests, options } = await checkout();
      await pages.calls.suggest_identities(page);
      state.app = async () => {
        if (reason === "session") state.sessionId = 2;
        if (reason === "relock") {
          state.status = { kind: "locked", unlocking: false };
          pages.statusChanged();
          state.status = { kind: "unlocked" };
          pages.statusChanged();
        }
        if (reason === "replacement") group.fields.email = "e".repeat(32);
        if (reason === "navigation") top.documentId = "next";
        if (reason === "url") top.url = LOGIN_URL + "?next";
        if (reason === "mode") group.mode = "billing";
        if (reason === "typed") delete group.fields.email;
        if (reason === "inactive") state.active = false;
        if (reason === "option") await options.setOptions({ identities: false });
        return { values: reason === "expanded" ? { name: "unapproved" } : { email: "approved@example.com" } };
      };
      await expect(pages.calls.fill_identity(choice)).rejects.toThrow();
      expect(requests.at(-1)?.type).toBe("fill_identity");
      expect(sent.some((s) => s.message.kind === "fill_identity")).toBe(false);
    },
  );
});
