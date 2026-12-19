import type { CardSuggestion } from "../protocol/messages";

/** Match the masked suggestions locally. The popup also searches the vault for logins. */
export function filterCards(items: CardSuggestion[], query: string): CardSuggestion[] {
  const terms = query.trim().toLowerCase().split(/\s+/);
  return items.filter(({ brand, last4, details }) => {
    const text = [details?.title, brand, last4].join(" ").toLowerCase();
    return terms.every((term) => text.includes(term));
  });
}
