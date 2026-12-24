import type { IdentityRole } from "../protocol/identityFields";
import type { FieldControl } from "./fieldHints";
import type { IdentityMatch, Refusal } from "./identityClassifier";

export interface Candidate extends IdentityMatch {
  control: FieldControl;
}

export type IdentityReason =
  | Refusal
  | "owner"
  | "login"
  | "payment"
  | "key"
  | "splitField"
  | "boundary"
  | "duplicate"
  | "hidden"
  | "insufficient"
  | "matched";
export type InspectIdentity = (control: FieldControl, reason: IdentityReason) => void;

export function family(role: IdentityRole): string {
  if (role === "street-address" || role.startsWith("address-line")) return "street";
  if (role === "country-name") return "country";
  return role;
}

function qualifies(matches: IdentityMatch[]): boolean {
  if (!matches.some((m) => m.strong)) return false;
  const details = new Set(matches.map((m) => family(m.role)));
  return (
    details.size >= 3 ||
    ["street", "address-level1", "address-level2", "postal-code", "country"].filter((key) => details.has(key)).length >=
      2
  );
}

// A repeated anchor or a new recipient after an address starts a new block.
// A duplicate elsewhere might belong to either address. Decline the group.
function split(members: Candidate[]): Candidate[][] {
  const first = members[0]!.role;
  const sections: Candidate[][] = [];
  let current: Candidate[] = [];
  const seen = new Set<string>();
  for (const member of members) {
    const role = member.role;
    const repeated =
      role === first && seen.has(role) && ["address-line1", "street-address", "name", "given-name"].includes(role);
    const recipient =
      (role === "name" || role === "given-name" || role === "family-name") &&
      (seen.has("address-level2") || seen.has("postal-code"));
    if (repeated || recipient) {
      sections.push(current);
      current = [];
      seen.clear();
    }
    const key = family(role) === "street" ? role : family(role);
    if (seen.has(key)) return [];
    if (role === "street-address" && [...seen].some((entry) => entry.startsWith("address-line"))) return [];
    if (role.startsWith("address-line") && seen.has("street-address")) return [];
    if (role === "name" && [...seen].some((entry) => entry.endsWith("-name"))) return [];
    if (key.endsWith("-name") && seen.has("name")) return [];
    seen.add(key);
    current.push(member);
  }
  sections.push(current);
  return sections;
}

// A run of telephone inputs can mean segments of one number, or competing
// numbers. Keep the address on either side, without choosing a phone field.
function fragments(members: Candidate[], omit: (m: Candidate, index: number) => boolean) {
  const result: Candidate[][] = [];
  let current: Candidate[] = [];
  members.forEach((member, index) => {
    if (omit(member, index)) {
      if (current.length) result.push(current);
      current = [];
    } else current.push(member);
  });
  if (current.length) result.push(current);
  return result;
}

function corroborated(member: Candidate, members: Candidate[]): boolean {
  const has = (role: IdentityRole) => members.some((m) => m.role === role && !m.contextual);
  // Context cannot bootstrap itself with a group of placeholder guesses.
  if (!members.some((m) => m.strong)) return false;
  switch (member.role) {
    case "name":
      return (
        (has("email") &&
          (has("tel") ||
            has("organization") ||
            has("postal-code") ||
            has("address-level2") ||
            has("address-line1") ||
            has("street-address") ||
            has("country-name"))) ||
        (has("postal-code") && has("address-level2")) ||
        (has("tel") && (has("street-address") || has("address-line1")))
      );
    case "tel":
      return has("email") && (has("name") || (has("given-name") && has("family-name")));
    case "given-name":
    case "family-name": {
      const other = member.role === "given-name" ? "family-name" : "given-name";
      return (has("email") || has("tel")) && members.some((m) => m.role === other);
    }
    default:
      return false;
  }
}

export function resolveSections(
  candidates: Candidate[],
  shown: (control: FieldControl) => boolean,
  inspect?: InspectIdentity,
): Candidate[][] {
  // Resolve a bare Name adjacent to a single explicit surname (or vice versa).
  // Never reinterpret autocomplete="name" or a specific full-name label.
  for (const [i, m] of candidates.entries()) {
    if (!m.contextual || m.role !== "name") continue;
    const before = candidates[i - 1],
      after = candidates[i + 1];
    if (after?.role === "family-name" && after.strong && shown(after.control) && before?.role !== "given-name")
      m.role = "given-name";
    else if (before?.role === "given-name" && before.strong && shown(before.control) && after?.role !== "family-name")
      m.role = "family-name";
  }
  const parts = fragments(candidates, ({ control, role }, i) => {
    const repeated =
      (role === "tel" || role === "address-level1") &&
      (candidates[i - 1]?.role === role || candidates[i + 1]?.role === role);
    inspect?.(control, repeated ? "splitField" : "duplicate");
    return repeated;
  });
  const result: Candidate[][] = [];
  for (const part of parts.flatMap(split)) {
    // Preserve boundaries before removing hidden controls. Only visible
    // fields may corroborate a weak match.
    const visible = part.filter(({ control }) => {
      if (shown(control)) return true;
      inspect?.(control, "hidden");
      return false;
    });
    const groups = fragments(visible, (member) => {
      if (!member.contextual || corroborated(member, visible)) return false;
      inspect?.(member.control, "weak");
      return true;
    });
    for (const group of groups) {
      const accepted = qualifies(group) && group.every((m) => !m.contextual || corroborated(m, group));
      if (inspect) for (const m of group) inspect(m.control, accepted ? "matched" : "insufficient");
      if (accepted) result.push(group);
    }
  }
  return result;
}
