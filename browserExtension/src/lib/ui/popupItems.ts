// One selection and one listbox. Handles of different item types are distinct
// even if the desktop issued the same string for both.
import type { IdentityChoices } from "../background/api";
import type { CardSuggestion, IdentitySuggestion, SearchItem, SuggestItem } from "../protocol/messages";
import { filterCards, termMatcher } from "./filterCards";
import { popupActions, type PopupAction } from "./popupKeys";

export type LoginItem = (SuggestItem | SearchItem) & { kind: "login" };
export type CardItem = CardSuggestion & { kind: "card"; name: string };
export type IdentityItem = IdentitySuggestion & { kind: "identity"; name: string; mode?: IdentityChoices["mode"] };
export type Item = LoginItem | CardItem | IdentityItem;

export function popupItems(
  logins: (SuggestItem | SearchItem)[],
  cards: CardSuggestion[],
  query: string,
  fallback: string,
  searching: boolean,
  identities?: IdentityChoices | null,
  identityFallback = "",
) {
  const matches = filterCards(cards, query);
  const match = termMatcher(query);
  const people = (identities?.items ?? []).filter(({ title, details }) =>
    match(title, details?.account, details?.folder),
  );
  const items: Item[] = [
    ...matches.map((card): CardItem => ({
      ...card,
      kind: "card",
      name: card.details?.title.trim() || card.brand || fallback,
    })),
    ...people.map((item): IdentityItem => ({
      ...item,
      kind: "identity",
      name: item.title.trim() || identityFallback,
      mode: identities?.mode,
    })),
    ...logins.map((login): LoginItem => ({ ...login, kind: "login" })),
  ];
  const suggested = searching ? -1 : logins.findIndex((login) => !login.matched);
  return {
    items,
    cardCount: matches.length,
    identityCount: people.length,
    suggested: suggested < 0 ? null : matches.length + people.length + suggested,
  };
}

export function sameItem(a: Item, b: Item): boolean {
  return a.kind === b.kind && a.handle === b.handle;
}

export function itemActions(item: Item): PopupAction[] {
  return item.kind !== "login" ? ["fill"] : popupActions(item);
}
