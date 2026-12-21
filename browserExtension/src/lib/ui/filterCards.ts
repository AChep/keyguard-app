import type { CardSuggestion } from "../protocol/messages";

export function termMatcher(query: string) {
  const terms = query.trim().toLowerCase().split(/\s+/);
  return (...fields: (string | undefined)[]) => {
    const text = fields.join(" ").toLowerCase();
    return terms.every((term) => text.includes(term));
  };
}

/** Match the masked suggestions locally. The popup also searches the vault for logins. */
export function filterCards(items: CardSuggestion[], query: string): CardSuggestion[] {
  const matches = termMatcher(query);
  return items.filter(({ brand, last4, details }) => matches(details?.title, brand, last4));
}
