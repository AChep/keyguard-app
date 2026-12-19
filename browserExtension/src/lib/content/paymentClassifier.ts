import type { CardField } from "../protocol/messages";
import {
  paymentTerms,
  contextualTerms,
  cardholderContact,
  codeHint,
  genericNumber,
  expiryCaption,
  monthPart,
  yearPart,
  unrelatedDate,
  unrelatedTerms,
} from "./paymentVocabulary";
import {
  autocompleteHint,
  autocompleteTokens,
  fieldHints,
  folded,
  identifier,
  type FieldHint,
  type FieldSource,
  type FieldControl,
} from "./fieldHints";
import { promptPart, selectPrompt } from "./paymentSelect";
import { expiryMask } from "./paymentExpiry";
import { providerRole } from "./paymentProviders";

export type PaymentRole = CardField | "given" | "family" | "expiry";

const CARD_TOKENS = new Map<string, PaymentRole>([
  ["cc-number", "number"],
  ["cc-name", "name"],
  ["cc-given-name", "given"],
  ["cc-family-name", "family"],
  ["cc-type", "brand"],
  ["cc-exp", "expiry"],
  ["cc-exp-month", "month"],
  ["cc-exp-year", "year"],
  ["cc-csc", "code"],
]);

export function paymentSection(tokens: string[]): string {
  return tokens.find((token) => token.startsWith("section-")) ?? "";
}

function paymentToken(tokens: string[]): string {
  const hints = tokens.filter((token) => !token.startsWith("section-") && token !== "billing" && token !== "shipping");
  return hints.length === 1 ? hints[0]! : "";
}

export function explicitPaymentRole(tokens: string[]): PaymentRole | undefined {
  return CARD_TOKENS.get(paymentToken(tokens));
}

// Weights are relative evidence, not probabilities. Labels are more informative
// than generated identifiers. Repeated descriptions cannot outvote a label.
export const paymentWeights = {
  label: 10,
  aria: 10,
  placeholder: 8,
  name: 7,
  id: 6,
  nearby: 6,
  autocomplete: 20,
  provider: 12,
  contextual: 3,
  genericNumber: 1,
  genericDetail: 2,
  numericInput: 1,
  number: 3,
  cardDetails: 4,
  paymentOnly: 4,
  dateInputs: 12,
  dateSelects: 6,
  namePair: 12,
} as const;
const MIN_SCORE = 6;
const MIN_LEAD = 2;

type Source =
  | FieldSource
  | "autocomplete"
  | "provider"
  | "number"
  | "datePair"
  | "cardDetails"
  | "paymentOnly"
  | "namePair"
  | "numericInput";
export interface Evidence {
  role: PaymentRole;
  source: Source;
  weight: number;
}

export interface PaymentFeatures {
  excluded?: boolean;
  evidence: Evidence[];
  contextual: PaymentRole[];
  generic?: "number" | "name" | "code";
  namePart?: "given" | "family";
  promptPart?: "month" | "year";
  dateSequence?: "labeled" | "unlabeled";
  dateInput?: { caption?: number; part?: "month" | "year" };
  section: string;
}

export interface Decision {
  reason?: "excluded" | "noMatch" | "weak" | "ambiguous";
  role: PaymentRole | null;
  candidates: { role: PaymentRole; score: number; evidence: Evidence[] }[];
}

function compatible(type: string, role: PaymentRole): boolean {
  if (type === "password") return role === "number" || role === "code";
  if (type === "select-one") return role === "month" || role === "year" || role === "brand";
  if (type === "month") return role === "expiry";
  return true;
}

function normalize({ source, text }: FieldHint): string {
  // Split camelCase words before folding case.
  return folded(isIdentifier(source) ? identifier(text) : text);
}

// Keep path prefixes for conflict checks. In particular a nested generic
// verification code must still pass inferredCodeSource with every hint.
function identifierPath(text: string): string {
  return text.replace(/\]?\[|\.(?=\w)/g, "-").replace(/\]$/, "");
}

const terms = Object.entries(paymentTerms) as [PaymentRole, RegExp[]][];
const contextual = Object.entries(contextualTerms) as [PaymentRole, RegExp][];

// Only plain inputs can share an expiry caption. A combined date mask,
// confirmation field, or conflicting part hints must not become a split pair.
function dateInput(
  input: FieldControl,
  hints: FieldHint[],
  words: string[],
  field: PaymentFeatures,
): PaymentFeatures["dateInput"] {
  if (!(input instanceof HTMLInputElement) || !/^(text|tel|number)$/.test(input.type)) return;
  if (input.maxLength !== -1 && input.maxLength !== 2 && input.maxLength !== 4) return;
  // Do not guess how a custom mask divides the date.
  if (input.pattern && input.pattern !== "[0-9]+" && input.pattern !== "\\d+") return;
  if (field.evidence.some((e) => !["month", "year", "expiry"].includes(e.role))) return;
  let caption: number | undefined;
  let month = field.evidence.some((e) => e.role === "month");
  let year = field.evidence.some((e) => e.role === "year");
  for (const [i, text] of words.entries()) {
    const source = hints[i]!.source;
    if (/confirm|repeat|re-?enter|verify/.test(text)) return;
    if (monthPart.test(text)) month = true;
    else if (yearPart.test(text)) year = true;
    else if (source === "label" || source === "aria") {
      const index = expiryCaption(text);
      if (index === undefined || (caption !== undefined && caption !== index)) return;
      caption = index;
    } else if (source === "placeholder") return;
  }
  if (caption === undefined && !month && !year) return;
  if (input.maxLength === 4) year = true;
  if (month && year) return;
  return { caption, part: month ? "month" : year ? "year" : undefined };
}

function isIdentifier(source: FieldSource): boolean {
  return source === "name" || source === "id";
}

function isLabel(source: FieldSource): boolean {
  return source === "label" || source === "aria" || source === "placeholder";
}

// Match whole identifiers only. A numbered account field or a UUID with a
// meaningful suffix must still be considered when checking for conflicts.
function generatedIdentifier({ source, text }: FieldHint): boolean {
  if (!isIdentifier(source)) return false;
  return (
    /^(?:input|control|field|f)(?:-?\d+|\[\d+\])$/i.test(text) ||
    /^(?::r\d[\da-v]*:|-r-\d[\da-v]*-)$/i.test(text) ||
    /^[\da-f]{8}-(?:[\da-f]{4}-){3}[\da-f]{12}$/i.test(text)
  );
}

const codeMask = /^(?:\d{3,4}|x{3,4})$/i;

function inferredCodeSource(input: HTMLInputElement, hints: FieldHint[], words: string[]): FieldSource | undefined {
  const short = input.maxLength === 3 || input.maxLength === 4;
  if ((!short && input.maxLength !== -1) || input.minLength > 4) return;
  let qualified: FieldSource | undefined;
  let label: FieldSource | undefined;
  for (const [i, text] of words.entries()) {
    const source = hints[i]!.source;
    // A sample or mask can accompany a label but cannot identify a field.
    if (source === "placeholder" && codeMask.test(text)) continue;
    const hint = codeHint(text, isIdentifier(source));
    if (!hint) return;
    if (hint === "qualified") qualified ??= source;
    else if (isLabel(source)) label ??= source;
  }
  return qualified ?? (short ? label : undefined);
}

/** Read hints once per scan. Evidence contains no field text or entered values. */
export function paymentFeatures(
  input: FieldControl,
  hints?: FieldHint[],
  tokens = autocompleteTokens(input),
): PaymentFeatures {
  const result: PaymentFeatures = {
    evidence: [],
    contextual: [],
    section: paymentSection(tokens),
  };
  const type = input.type;
  if (!/^(text|tel|number|password|month|select-one)$/.test(type) || autocompleteHint(tokens) !== null)
    return { ...result, excluded: true };
  const token = paymentToken(tokens);
  const explicit = CARD_TOKENS.get(token);
  if (explicit) {
    if (compatible(type, explicit))
      result.evidence.push({ role: explicit, source: "autocomplete", weight: paymentWeights.autocomplete });
    else result.excluded = true;
    return result;
  }
  // Checkout pages may give every billing or shipping control a card-prefixed
  // ID. Respect explicit contact names before considering inferred card roles.
  if (
    (tokens.includes("billing") || tokens.includes("shipping")) &&
    tokens.some((t) => t === "name" || t === "given-name" || t === "additional-name" || t === "family-name")
  )
    return { ...result, excluded: true };
  const provider = providerRole(input, token);
  if (
    tokens.some(
      (t) => t.startsWith("bday") || t === "postal-code" || (t.startsWith("cc-") && (!provider || t !== token)),
    )
  )
    return { ...result, excluded: true };

  hints ??= fieldHints(input);
  // A generated identifier is neutral only when a separate label is present.
  // Keep it out of both the decision and its reported evidence.
  if (
    hints.some(generatedIdentifier) &&
    hints.some(({ source, text }) => isLabel(source) && !(source === "placeholder" && codeMask.test(text)))
  )
    hints = hints.filter((hint) => !generatedIdentifier(hint));
  const words = hints.map(normalize);
  const paths = words.map((text, i) => (isIdentifier(hints[i]!.source) ? identifierPath(text) : text));
  if (paths.some((text) => unrelatedTerms.some((pattern) => pattern.test(text)))) return { ...result, excluded: true };
  if (provider && compatible(type, provider))
    result.evidence.push({ role: provider, source: "provider", weight: paymentWeights.provider });
  const unmarked = tokens.every((t) => t === "on" || t === "off" || t.startsWith("section-"));
  const otherDate = paths.some((text) => unrelatedDate.test(text));
  const dateAllowed = unmarked && !otherDate;
  if (dateAllowed && type === "select-one") result.dateSequence = words.length ? "labeled" : "unlabeled";
  const addContext = (role: PaymentRole, source: FieldSource) => {
    if (!result.contextual.includes(role)) result.contextual.push(role);
    result.evidence.push({ role, source, weight: paymentWeights.contextual });
  };
  let combined = false;
  for (const [i, text] of words.entries()) {
    const source = hints[i]!.source;
    const path = paths[i]!;
    const matches = terms.filter(
      ([role, patterns]) =>
        compatible(type, role) && patterns.some((pattern) => pattern.test(role === "code" ? text : path)),
    );
    // "Exp MM/YY" and "expiration month and year" describe the whole
    // field even though their prefixes also match a single month.
    const mask = compatible(type, "expiry") && !otherDate && expiryMask(text);
    const whole = !!mask || (matches.some(([role]) => role === "expiry") && /month-(?:and-|&-)?year\b/.test(text));
    if (whole) combined = true;
    if (mask && !matches.some(([role]) => role === "expiry")) {
      if (!mask.contextual) result.evidence.push({ role: "expiry", source, weight: paymentWeights[source] });
      else if (dateAllowed) addContext("expiry", source);
    }
    for (const [role] of matches) {
      if (whole && (role === "month" || role === "year")) continue;
      // Start, issue and delivery dates can use the same mask as expiration.
      if (otherDate && (role === "month" || role === "year" || role === "expiry")) continue;
      if (role === "expiry" && !whole && matches.some(([r]) => r === "month" || r === "year")) continue;
      result.evidence.push({ role, source, weight: paymentWeights[source] });
    }
    // Exact localized captions also support single combined date fields.
    if (dateAllowed && compatible(type, "expiry") && !matches.length && expiryCaption(text) !== undefined) {
      addContext("expiry", source);
    }
    for (const [role, pattern] of contextual) {
      if (!compatible(type, role) || !pattern.test(text) || (role !== "code" && !dateAllowed)) continue;
      addContext(role, source);
    }
  }
  // A qualified part is more specific than a shared "Cardholder" label.
  if (
    paths.some((path) => cardholderContact.test(path)) ||
    result.evidence.some((item) => item.role === "given" || item.role === "family")
  ) {
    result.evidence = result.evidence.filter((item) => item.role !== "name" || item.source === "provider");
  }
  if (dateAllowed && !provider && !combined) result.dateInput = dateInput(input, hints, words, result);
  if (
    result.dateSequence &&
    !result.evidence.length &&
    input instanceof HTMLSelectElement &&
    input.options.length <= 40
  ) {
    const first = input.options[0];
    const part = first && promptPart(first);
    if (
      part &&
      selectPrompt(first, part) &&
      words.every(
        (word) =>
          expiryCaption(word) !== undefined ||
          (part === "month" ? monthPart : yearPart).test(word.replace(/^(?:ddl|select|sel)-/, "")),
      )
    )
      result.promptPart = part;
  }
  // Generic contact hints can clarify a pair of cardholder labels. They
  // never promote an ordinary billing or shipping contact to a cardholder.
  if (!tokens.includes("shipping") && result.evidence.some((e) => e.role === "name" && e.source !== "provider")) {
    const given = token === "given-name" || paths.some((path) => /^(?:first|given)-?name$/.test(path));
    const family = token === "family-name" || paths.some((path) => /^(?:last|family)-?name$/.test(path));
    if (given && family) return { ...result, evidence: [], excluded: true };
    if (given || family) result.namePart = given ? "given" : "family";
  }
  // Generic terms need independent corroboration from the same payment group.
  if (!unmarked || !words.length || result.evidence.length) return result;
  let source = hints[0]!.source;
  if (
    type === "text" &&
    paths.every((text, i) => text === "name" || (isIdentifier(hints[i]!.source) && text === "payment-name"))
  ) {
    const caption = hints.find((hint) => isLabel(hint.source));
    if (!paths.includes("payment-name") || caption) {
      result.generic = "name";
      source = caption?.source ?? source;
    }
  }
  if (input instanceof HTMLInputElement && /^(tel|text|number)$/.test(type)) {
    const codeSource = inferredCodeSource(input, hints, words);
    if (codeSource) {
      result.generic = "code";
      source = codeSource;
    } else if (
      (input.inputMode === "numeric" || type === "tel" || [15, 16, 19].includes(input.maxLength)) &&
      words.every((text) => genericNumber.test(text))
    )
      result.generic = "number";
  }
  if (result.generic)
    result.evidence.push({
      role: result.generic,
      source,
      weight: result.generic === "number" ? paymentWeights.genericNumber : paymentWeights.genericDetail,
    });
  return result;
}

/** Rank independent role candidates. An insufficient lead is an unknown field.
 * Add independent constraints and form context to the strongest field hint. */
export function decidePayment(field: PaymentFeatures, extra: Evidence[] = []): Decision {
  const candidates: Decision["candidates"] = [];
  const independent =
    field.generic === "number"
      ? [{ role: "number", source: "numericInput", weight: paymentWeights.numericInput } as const, ...extra]
      : extra;
  for (const item of field.evidence) {
    let found = candidates.find((c) => c.role === item.role);
    if (!found) {
      found = { role: item.role, score: 0, evidence: [] };
      candidates.push(found);
    }
    found.score = Math.max(found.score, item.weight);
    found.evidence.push(item);
  }
  for (const item of independent) {
    const found = candidates.find((c) => c.role === item.role);
    if (!found) candidates.push({ role: item.role, score: item.weight, evidence: [item] });
    else {
      found.score += item.weight;
      found.evidence.push(item);
    }
  }
  candidates.sort((a, b) => b.score - a.score);
  const [best, next] = candidates;
  if (!best) return { role: null, candidates, reason: field.excluded ? "excluded" : "noMatch" };
  if (best.score < MIN_SCORE || (field.namePart && best.role === "name"))
    return { role: null, candidates, reason: "weak" };
  if (next && best.score - next.score < MIN_LEAD) return { role: null, candidates, reason: "ambiguous" };
  return { role: best.role, candidates };
}

export function cardContext(field: PaymentFeatures): Evidence[] {
  return field.contextual.map((role) => ({ role, source: "number", weight: paymentWeights.number }));
}

// Two plausible card roles may tie. Decline to fill, but never reinterpret
// such a control as a password, even with payment autofill disabled.
export function reservedForPayment(decision: Decision, tokens: string[]): boolean {
  return (
    tokens.some((token) => token.startsWith("cc-")) ||
    decision.candidates.some((candidate) => candidate.score >= MIN_SCORE)
  );
}

export function paymentRole(input: FieldControl, context = false): PaymentRole | null {
  const features = paymentFeatures(input);
  return decidePayment(features, context ? cardContext(features) : []).role;
}
