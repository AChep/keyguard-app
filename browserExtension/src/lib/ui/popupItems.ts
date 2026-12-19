// The popup uses one selection and one listbox. Keep login handles and card
// handles distinct even if the desktop issued the same string for both.
import type { CardSuggestion, SearchItem, SuggestItem } from "../protocol/messages";
import { filterCards } from "./filterCards";
import { popupActions, type PopupAction } from "./popupKeys";

export type LoginItem = (SuggestItem | SearchItem) & { kind: "login" };
export type CardItem = CardSuggestion & { kind: "card"; name: string };
export type Item = LoginItem | CardItem;

export function popupItems(
  logins: (SuggestItem | SearchItem)[],
  cards: CardSuggestion[],
  query: string,
  fallback: string,
  searching: boolean,
) {
  const matches = filterCards(cards, query);
  const items: Item[] = [
    ...matches.map((card): CardItem => ({
      ...card,
      kind: "card",
      name: card.details?.title.trim() || card.brand || fallback,
    })),
    ...logins.map((login): LoginItem => ({ ...login, kind: "login" })),
  ];
  const suggested = searching ? -1 : logins.findIndex((login) => !login.matched);
  return {
    items,
    cardCount: matches.length,
    suggested: suggested < 0 ? null : matches.length + suggested,
  };
}

export function sameItem(a: Item, b: Item): boolean {
  return a.kind === b.kind && a.handle === b.handle;
}

export function itemActions(item: Item): PopupAction[] {
  return item.kind === "card" ? ["fill"] : popupActions(item);
}
