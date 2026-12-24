import type { MenuItem, MenuView } from "../page/messages";
import { matchedFirst, type SuggestResponse } from "../protocol/messages";

/**
 * The recent login has its own action, even if the new page doesn't list it.
 * Otherwise the shortcut needs a complete answer with just one URI match
 * that has a code. Name-only suggestions always require a pick.
 */
export function otpChoices(remembered: MenuItem | null, response?: SuggestResponse) {
  if (response?.blocked) return { matches: [], remembered: null, shortcut: null };
  const matches = (response?.items ?? []).filter((item) => item.has_totp && item.handle !== remembered?.handle);
  const matched = matches.filter((item) => item.matched);
  const shortcut = remembered ?? (!response?.truncated && matched.length === 1 ? matched[0]! : null);
  return { matches, remembered, shortcut };
}

export interface MenuFilter {
  query?: string;
  /** Show every loaded item for this query, including after a refresh. */
  showAll?: boolean;
}

/** Preserve the original order within each rank, including recent use. */
function ranked<T>(rows: T[], rank: (row: T) => number): T[] {
  if (!rows.length) return rows;
  const buckets: T[][] = [[], [], [], []];
  for (const row of rows) {
    const index = rank(row);
    if (index >= 0) buckets[index]!.push(row);
  }
  return buckets.flat();
}

/** Filter only the displayed rows. Keep the full answer for backspacing and late updates. */
export function filterSuggestions(view: MenuView, { query, showAll }: MenuFilter, locale?: string): MenuView {
  if (!query || view.kind !== "items" || view.role !== "username") return view;
  // An alias can only be inserted into an empty signup field, even after Show all.
  const normalize = (value: string) => value.trim().normalize().toLocaleLowerCase(locale);
  const term = normalize(query);
  if (!term || showAll || (!view.items.length && !view.passkeys.length)) return { ...view, aliases: undefined };

  // Prefer username prefixes, then other username matches. Apply the same
  // ordering to item names only when the username didn't match.
  const rank = (value?: string, offset = 0) => {
    if (!value) return -1;
    const index = normalize(value).indexOf(term);
    return index < 0 ? -1 : index === 0 ? offset : offset + 1;
  };
  const items = ranked(view.items, (row) => {
    const username = rank(row.username);
    return username >= 0 ? username : rank(row.name, 2);
  });
  const passkeys = ranked(view.passkeys, (key) => {
    const user = rank(key.user_name);
    const display = rank(key.user_display_name);
    if (user === 0 || display === 0) return 0;
    if (user === 1 || display === 1) return 1;
    return rank(key.item, 2);
  });
  return { ...view, aliases: undefined, items: matchedFirst(items), passkeys, filtered: true };
}
