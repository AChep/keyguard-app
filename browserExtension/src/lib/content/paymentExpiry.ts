import type { TextField } from "./detect";
import { fieldHints } from "./fieldHints";

// A complete mask belongs to one hint. fieldHints collapses spaces to dashes,
// including the spaces around separators in "MM / YY" and "MM - YYYY".
const mask = /(?:^|[^\p{L}\p{N}])(mm[./-]?yy(?:yy)?|yy(?:yy)?[./-]?mm)(?![\p{L}\p{N}])/u;

export function expiryMask(text: string) {
  const normalized = text
    .toLowerCase()
    .replaceAll("м", "m")
    .replace(/-?([./-])-?/g, "$1");
  // A date of birth or delivery can also contain a month and year.
  if (/(?:dd|tt|jj)[./-]mm[./-]|[./-]mm[./-]dd/.test(normalized)) return;
  const canonical = normalized.replace(/aa(?=[./-]?yy)|ll(?=[./-]?aa)/g, "mm").replace(/aa|jj|rr|рр|гг/g, "yy");
  const pattern = mask.exec(canonical)?.[1];
  if (!pattern) return;
  // Year-first and localized AA/YY and LL/AA masks require payment context.
  return { pattern, contextual: !pattern.startsWith("mm") || !normalized.includes("mm") };
}

/** Use only visible descriptions for formatting. Identifier punctuation is structural. */
export function formatExpiry(input: TextField, month: string, year: string): string | null {
  if (input.getAttribute("type")?.toLowerCase() === "month") return year + "-" + month;
  let pattern: string | undefined;
  for (const { source, text } of fieldHints(input)) {
    if (source === "id" || source === "name") continue;
    // Preserve compact "MM YY" placeholders before whitespace normalization.
    const hint =
      source === "placeholder"
        ? input.placeholder
            .trim()
            .slice(0, 200)
            .replace(/(mm|yy)\s+(?=yy|mm)/gi, "$1")
            .replace(/[\s_]+/g, "-")
        : text;
    const current = expiryMask(hint)?.pattern;
    if (!current) continue;
    if (pattern && current !== pattern) return null;
    pattern = current;
  }
  if (pattern) return pattern.replace("mm", month).replace(/yyyy|yy/, (part) => year.slice(-part.length));
  const max = input.maxLength;
  const separator = max === 4 || max === 6 ? "" : "/";
  return month + separator + (max === 7 || max === 6 ? year : year.slice(-2));
}
