import { describe, expect, it, vi } from "vitest";
import type { CardChoices, IdentityChoices } from "../src/lib/background/api";
import { PopupCallError } from "../src/lib/ui/popupClient";
import { PopupCards, PopupIdentities, type CardView, type IdentityView } from "../src/lib/ui/popupCards";
import { itemActions, popupItems, sameItem } from "../src/lib/ui/popupItems";

const page = { tabId: 7, origin: "https://shop.example" };
const visa = { brand: "Visa", last4: "4242", handle: "a" };
const other = { last4: "1234", handle: "b" };
const login = {
  handle: "a",
  name: "Shop",
  username: "Alex",
  account: "Personal",
  has_password: true,
  has_totp: false,
  reprompt: false,
  matched: true,
};

describe("popup list", () => {
  it("puts cards before logins and offsets the suggested group without adding selectable headers", () => {
    const result = popupItems([login, { ...login, handle: "c", matched: false }], [visa, other], "", "Card", false);
    expect(result.items.map((i) => i.name)).toEqual(["Visa", "Card", "Shop", "Shop"]);
    expect(result.cardCount).toBe(2);
    expect(result.suggested).toBe(3);
    const card = result.items[0]!;
    const account = result.items[2]!;
    expect(sameItem(card, account)).toBe(false);
    expect(sameItem(account, { ...account })).toBe(true);
    expect(itemActions(card)).toEqual(["fill"]);
    expect(itemActions(account)).toEqual(["fill", "copy_username", "copy_password"]);
  });

  it("uses the saved title when present and matches it together with brand and digits", () => {
    const details = { title: "Travel expenses", account: "Work", revision_date: "2026-01-02T03:04:05Z" };
    const card = { ...visa, details };
    const result = popupItems([], [card, other], "traVel visa 42", "Card", true);
    expect(result.items).toEqual([{ ...card, kind: "card", name: details.title }]);
    expect(popupItems([], [visa, other], "", "Card", false).items.map((item) => item.name)).toEqual(["Visa", "Card"]);
  });

  it("filters cards alongside login search results without grouping unmatched search hits as suggestions", () => {
    const result = popupItems([{ ...login, matched: false }], [visa, other], "vi 42", "Card", true);
    expect(result.items.map((i) => i.kind)).toEqual(["card", "login"]);
    expect(result.suggested).toBeNull();
    expect(popupItems([], [visa, other], "1234", "Card", true).items).toEqual([
      { ...other, kind: "card", name: "Card" },
    ]);
    expect(popupItems([login], [], "", "Card", false).cardCount).toBe(0);
  });
});

describe("identity suggestions in the popup", () => {
  const choices: IdentityChoices = {
    items: [{ handle: "a", title: "Home", available: ["email"], details: { account: "Personal", folder: "Family" } }],
    mode: "shipping",
    truncated: false,
  };
  it("counts filtered identities between cards and logins without merging handles", () => {
    const result = popupItems([login, { ...login, matched: false }], [visa], "", "Card", false, choices);
    expect(result.items.map((item) => item.kind)).toEqual(["card", "identity", "login", "login"]);
    expect(result.suggested).toBe(3);
    expect(sameItem(result.items[0]!, result.items[1]!)).toBe(false);
    expect(popupItems([], [], "family HOME", "Card", true, choices).identityCount).toBe(1);
    expect(popupItems([], [], "work", "Card", true, choices).identityCount).toBe(0);
  });

  it("refreshes the section after an incomplete fill", async () => {
    const call = vi
      .fn()
      .mockResolvedValueOnce(choices)
      .mockRejectedValueOnce(new PopupCallError("identity_incomplete"))
      .mockResolvedValueOnce({ items: [], truncated: false, focusRequired: true });
    const views: IdentityView[] = [];
    const identities = new PopupIdentities({ call }, page, (view) => views.push(view));
    await identities.load();
    await expect(identities.fill("a")).rejects.toThrow();
    expect(call).toHaveBeenNthCalledWith(2, "fill_identity", { ...page, handle: "a" });
    expect(call.mock.calls[2]?.[0]).toBe("suggest_identities");
    expect(views.at(-1)?.choices?.focusRequired).toBe(true);
  });
});

function setup() {
  const call = vi.fn();
  const views: CardView[] = [];
  const cards = new PopupCards({ call }, page, (view) => views.push(view));
  return { cards, call, views };
}

describe("checkout suggestions in the popup", () => {
  it("keeps earlier cards while loading the next page for the same checkout", async () => {
    const { cards, call, views } = setup();
    call
      .mockResolvedValueOnce({ items: [visa], truncated: true })
      .mockResolvedValueOnce({ items: [visa, other], truncated: false });
    await cards.load();
    await cards.load(true);
    expect(views[2]?.choices?.items).toEqual([visa]);
    expect(call).toHaveBeenNthCalledWith(2, "suggest_cards", { ...page, more: true });
    expect(views.at(-1)?.choices?.items).toEqual([visa, other]);
  });

  it("retires consumed handles on a declined fill even if reloading fails, and permits retry", async () => {
    const { cards, call, views } = setup();
    const declined = new PopupCallError("user_denied");
    call
      .mockResolvedValueOnce({ items: [visa], truncated: false })
      .mockRejectedValueOnce(declined)
      .mockRejectedValueOnce(new PopupCallError("disconnected"))
      .mockResolvedValueOnce({ items: [other], truncated: false });
    await cards.load();
    await expect(cards.fill("a")).rejects.toBe(declined);
    expect(call).toHaveBeenNthCalledWith(2, "fill_card", { ...page, handle: "a" });
    expect(views.at(-1)).toEqual({ choices: null, loading: false, error: "disconnected" });
    await cards.fill("a");
    expect(call).toHaveBeenCalledTimes(3);
    await cards.load();
    expect(views.at(-1)?.choices?.items).toEqual([other]);
  });

  it("does not publish a late response after leaving a checkout", async () => {
    const { cards, call, views } = setup();
    const pending = Promise.withResolvers<CardChoices>();
    call.mockReturnValueOnce(pending.promise);
    const request = cards.load();
    cards.dispose();
    pending.resolve({ items: [visa], truncated: false });
    await request;
    expect(views).toEqual([{ choices: null, loading: true, error: null }]);
    await cards.fill("a");
    expect(call).toHaveBeenCalledTimes(1);
  });
});
