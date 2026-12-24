import { isIdentityRole, type IdentityRole, type AddressMode } from "../protocol/identityFields";
import type { FieldHint, FieldSource } from "./fieldHints";
import { rankFields, type FieldEvidence } from "./fieldRanking";
import { addressMode, identityTerm, protectedDetail, words } from "./identityVocabulary";

export interface IdentityMatch {
  role: IdentityRole;
  section?: string;
  mode?: AddressMode;
  strong: boolean;
  // Generic hints remain provisional until a visible section corroborates them.
  contextual?: boolean;
}

// Token order matters. In particular an unknown detail, trailing garbage,
// webauthn or a second address mode must not fall back to a label match.
function parse(tokens: string[]): IdentityMatch | null {
  let index = 0;
  const section = /^section-.+/.test(tokens[0] ?? "") ? tokens[index++] : undefined;
  const next = tokens[index];
  const mode = next === "shipping" || next === "billing" ? next : undefined;
  if (mode) index++;
  const contact = tokens[index];
  if (contact === "home" || contact === "work" || contact === "mobile") {
    index++;
    if (tokens[index] !== "tel" && (tokens[index] !== "email" || contact === "mobile")) return null;
  }
  const role = tokens[index];
  if (!role || index + 1 !== tokens.length || !isIdentityRole(role)) return null;
  return { role, section, mode, strong: true };
}

type Source = FieldSource | "generic" | "autocomplete" | "type";
const weights: Record<Source, number> = {
  generic: 2,
  autocomplete: 20,
  label: 10,
  aria: 10,
  placeholder: 8,
  name: 7,
  id: 6,
  nearby: 6,
  type: 6,
};
export type Refusal = "excluded" | "noMatch" | "weak" | "ambiguous" | "incompatible";

/** Local candidates only. A protected hint or conflicting specific roles always veto the field. */
export function identityMatch(
  type: string,
  tokens: string[],
  hints: FieldHint[],
  reject?: (reason: Refusal) => void,
): IdentityMatch | null {
  function refuse(reason: Refusal) {
    reject?.(reason);
    return null;
  }
  if (!/^(text|tel|email|select-one|textarea)$/.test(type)) return refuse("incompatible");
  const explicit = tokens.length > 0 && !(tokens.length === 1 && tokens[0] === "on");
  const detail = explicit ? parse(tokens) : null;
  if (explicit && !detail) return refuse("excluded");
  let mode = detail?.mode;
  const evidence: FieldEvidence<IdentityRole, Source>[] = [];
  if (detail) evidence.push({ role: detail.role, source: "autocomplete", weight: weights.autocomplete });
  let bareName = false;
  let generic: IdentityRole | undefined;
  for (const { source, text } of hints) {
    const value = words(text);
    // In a structured address path, "user" denotes the owner.
    // Still check the leaf and every other hint.
    const path =
      source === "id" || source === "name"
        ? value.replace(/^user-(?=billing-|shipping-)/, "").replace(/^payment-credit-user-address-/, "")
        : value;
    if (protectedDetail(path)) return refuse("excluded");
    const inferred = addressMode(text);
    if (inferred === null || (inferred && mode && inferred !== mode)) return refuse("ambiguous");
    mode ??= inferred;
    const key = path
      .replace(/^.*-txt-/, "")
      .replace(/^(shipping|ship|shipto|delivery|billing|bill|billto|contact|customer)-/, "")
      .replace(/-(required|optional|opcional|facultatief|optioneel|vereist|pflichtfeld)$/, "")
      .replace(/^(please-)?enter-/, "")
      .replace(
        /^(address-entry|contact-address|contact|address)-(?=city$|country$|state$|postal-code$|zip$|first-name$|last-name$)/,
        "",
      );
    if (/^(name|naam)$/.test(key) && (source === "label" || source === "aria")) bareName = true;
    const prior = detail?.role ?? evidence[0]?.role;
    let match: IdentityRole | undefined =
      value === "contact-number" && (source === "label" || source === "aria") ? "tel" : identityTerm(key);
    if (!match && /^(your|personal|tu)-/.test(key)) match = identityTerm(key.replace(/^[^-]+-/, ""));

    if (!match) {
      let weak: IdentityRole | undefined;
      if (/^(name|your-name|personal-name|ihr-name|(uw-)?naam)$/.test(key)) weak = "name";
      else if (key === "first") weak = "given-name";
      else if (key === "last") weak = "family-name";
      else if (value === "contact-number") weak = "tel";
      if (weak && (!generic || generic === "name")) generic = weak;
      continue;
    }
    if (
      (key === "nombre" || key === "nome") &&
      (detail?.role === "name" || hints.some((h) => /^nombre-y-apellidos?$/.test(words(h.text))))
    )
      match = "name";
    if (match === "address-line1" && (key === "address" || key === "street-address")) {
      if (type === "textarea" || prior === "street-address") match = "street-address";
      else if (prior === "address-line2" || prior === "address-line3") continue;
    }
    if (match === "country-name" && prior === "country") match = "country";
    evidence.push({ role: match, source, weight: weights[source] });
  }
  if (type === "email") evidence.push({ role: "email", source: "type", weight: weights.type });

  // Labels like "Line 2" can disambiguate a repeated input name="address".
  if (
    !explicit &&
    type === "text" &&
    evidence.length &&
    evidence.every((e) => e.role === "address-line1" && (e.source === "id" || e.source === "name"))
  ) {
    const line = hints.find((h) => /^(label|aria)$/.test(h.source) && /^line-?[23]$/.test(words(h.text)));
    if (line && hints.some((h) => (h.source === "name" || h.source === "id") && words(h.text) === "address")) {
      evidence.length = 0;
      evidence.push({
        role: words(line.text).endsWith("2") ? "address-line2" : "address-line3",
        source: line.source,
        weight: weights[line.source],
      });
    }
  }
  if (generic && (type === "text" || (type === "tel" && generic === "tel")))
    evidence.push({ role: generic, source: "generic", weight: weights.generic });
  const minimum = 6;
  const decision = rankFields(evidence, [], { minimum, lead: 2 });
  if (decision.reason === "weak" && generic) return { role: generic, mode, strong: false, contextual: true };
  if (!decision.role) return refuse(decision.reason ?? "noMatch");
  const role = decision.role;
  if (decision.candidates.some((c) => c.role !== role && c.score >= minimum)) return refuse("ambiguous");
  if (
    !explicit &&
    bareName &&
    role === "given-name" &&
    evidence.every((e) => e.source === "name" || e.source === "id" || e.source === "generic")
  )
    return refuse("ambiguous");
  if (
    type === "select-one" &&
    role === "honorific-prefix" &&
    hints.some((h) => /given-name|first-name/.test(words(h.text)))
  )
    return refuse("ambiguous");
  if (type === "tel" && role !== "tel" && role !== "postal-code") return refuse("incompatible");
  if (type === "textarea" && role !== "street-address") return refuse("incompatible");
  if (type === "select-one" && !["country", "country-name", "address-level1", "honorific-prefix"].includes(role))
    return refuse("incompatible");
  const strong =
    evidence.some(
      ({ source }) => source !== "nearby" && source !== "placeholder" && source !== "type" && source !== "generic",
    ) ||
    (((role === "tel" && type === "tel") || (role === "email" && type === "email")) &&
      evidence.some((e) => e.source !== "type"));
  return { role, section: detail?.section, mode, strong };
}
