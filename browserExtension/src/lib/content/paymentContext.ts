import { selectPrompt, zeroBasedMonths } from "./paymentSelect";
import { providerContainer } from "./paymentProviders";
import type { FieldControl } from "./fieldHints";
import {
  cardContext,
  decidePayment,
  paymentFeatures,
  paymentWeights,
  type Decision,
  type PaymentFeatures,
  type PaymentRole,
} from "./paymentClassifier";

/** An unlabeled select needs both a recognizable sequence and a complementary date part. */
function sequence(control: FieldControl): "month" | "year" | null {
  if (!(control instanceof HTMLSelectElement) || control.options.length > 40) return null;
  const options = Array.from(control.options).filter((o) => o.value !== "" && !o.disabled);
  const first = options[0];
  if (first && (selectPrompt(first, "month") || selectPrompt(first, "year"))) options.shift();
  const labels = options.map((o) => Number((o.label || o.textContent || "").trim().split(/[\s-]/)[0]));
  if (zeroBasedMonths(options)) return "month";
  const numbers = labels.every(Number.isInteger) ? labels : options.map((o) => Number(o.value));
  if (numbers.length === 12 && numbers.every((m, i) => m === i + 1)) return "month";
  const now = new Date().getFullYear();
  return numbers.length >= 3 && numbers.every((y, i) => y === numbers[0]! + i && y >= now - 1 && y <= now + 35)
    ? "year"
    : null;
}

// Resolve exactly two adjacent date inputs in one payment section. Prefer
// explicit part descriptions over order, then use a four-digit year constraint.
// A repeated caption alone needs a second independent card detail.
function splitDate(fields: PaymentFeatures[], results: Decision[], group: number[], details: boolean) {
  const dates = group.filter(
    (i) => fields[i]!.dateInput || results[i]!.candidates.some((c) => ["month", "year", "expiry"].includes(c.role)),
  );
  if (dates.length !== 2) return;
  const first = dates[0]!;
  const second = dates[1]!;
  if (group.indexOf(second) !== group.indexOf(first) + 1) return;
  const a = fields[first]!.dateInput;
  const b = fields[second]!.dateInput;
  if (!a || !b || (a.part && a.part === b.part)) return;
  // A single caption can label both controls when each independently
  // identifies a different date part. Two different captions still conflict.
  if (a.caption === undefined || b.caption === undefined) {
    if (!a.part || !b.part) return;
    if (a.caption === undefined && b.caption === undefined && !details) return;
  } else if (a.caption !== b.caption) return;
  if (!a.part && !b.part && !details) return;
  const yearFirst = a.part === "year" || b.part === "month";
  results[first] = decidePayment(fields[first]!, [
    { role: yearFirst ? "year" : "month", source: "datePair", weight: paymentWeights.dateInputs },
  ]);
  results[second] = decidePayment(fields[second]!, [
    { role: yearFirst ? "month" : "year", source: "datePair", weight: paymentWeights.dateInputs },
  ]);
}

function scoreGroup(inputs: FieldControl[], fields: PaymentFeatures[], results: Decision[], group: number[]) {
  const has = (role: PaymentRole) => group.some((i) => results[i]!.role === role);
  const hasExpiry = () => has("expiry") || (has("month") && has("year"));
  const hasDetails = () => has("code") && hasExpiry();
  const promoteSingle = (role: "number" | "code") => {
    const matches = group.filter((i) => fields[i]!.generic === role);
    if (matches.length !== 1) return;
    const i = matches[0]!;
    results[i] = decidePayment(fields[i]!, [{ role, source: "cardDetails", weight: paymentWeights.cardDetails }]);
  };
  if (!has("number") && hasDetails()) promoteSingle("number");
  if (!has("number")) return;

  const month: number[] = [];
  const year: number[] = [];
  for (const i of group) {
    const field = fields[i]!;
    if (field.contextual.length) results[i] = decidePayment(field, cardContext(field));
    if (!field.dateSequence || field.evidence.length) continue;
    const role = sequence(inputs[i]!);
    if (role === "month") month.push(i);
    if (role === "year") year.push(i);
  }
  if (!month.length && !year.length) {
    splitDate(fields, results, group, has("name") || has("code"));
    // Two short lists need adjacent complementary prompts and another
    // independently identified payment detail in the same section.
    if ((has("name") || has("code")) && !has("expiry") && !has("month") && !has("year")) {
      const pair = group.filter((i) => fields[i]!.promptPart);
      const [a, b] = pair;
      if (
        pair.length === 2 &&
        a !== undefined &&
        b !== undefined &&
        group.indexOf(b) === group.indexOf(a) + 1 &&
        fields[a]!.promptPart !== fields[b]!.promptPart
      ) {
        const reversed = fields[a]!.promptPart === "year";
        month.push(reversed ? b : a);
        year.push(reversed ? a : b);
      }
    }
  }
  if (!has("expiry") && !has("month") && !has("year") && month.length === 1 && year.length === 1) {
    results[month[0]!] = decidePayment(fields[month[0]!]!, [
      { role: "month", source: "datePair", weight: paymentWeights.dateSelects },
    ]);
    results[year[0]!] = decidePayment(fields[year[0]!]!, [
      { role: "year", source: "datePair", weight: paymentWeights.dateSelects },
    ]);
  } else if (!has("expiry") && month.length + year.length === 1) {
    // With only one sequence, require an adjacent, unambiguous date select.
    // Never reinterpret named controls such as quantity or installments.
    const i = (month[0] ?? year[0])!;
    const role = month.length ? "month" : "year";
    const partners = group.filter((j) => results[j]!.role === (role === "month" ? "year" : "month"));
    const partner = partners[0];
    if (
      !has(role) &&
      fields[i]!.dateSequence === "unlabeled" &&
      partners.length === 1 &&
      partner !== undefined &&
      inputs[partner] instanceof HTMLSelectElement &&
      Math.abs(group.indexOf(i) - group.indexOf(partner)) === 1
    )
      results[i] = decidePayment(fields[i]!, [{ role, source: "datePair", weight: paymentWeights.dateSelects }]);
  }

  if (!has("code") && hasExpiry()) promoteSingle("code");

  // A pair of otherwise identical "Name on card" labels can be split when
  // a hint such as given-name distinguishes the two parts. Keep them inferred.
  const parts = group.filter((i) => fields[i]!.namePart && results[i]!.reason === "weak");
  if (parts.length === 2 && fields[parts[0]!]!.namePart !== fields[parts[1]!]!.namePart) {
    for (const i of parts) {
      const field = fields[i]!;
      results[i] = decidePayment(field, [
        { role: field.namePart!, source: "namePair", weight: paymentWeights.namePair },
      ]);
    }
  }

  // Accept a bare Name only in a dedicated payment group with no unidentified
  // data fields, competing cardholders, address fields or account details.
  if (!hasDetails() || has("name") || has("given") || has("family")) return;
  const unknown = group.filter((i) => !results[i]!.role);
  const i = unknown[0];
  if (unknown.length === 1 && i !== undefined && fields[i]!.generic === "name" && inputs[i]!.closest(groupSelector)) {
    results[i] = decidePayment(fields[i]!, [
      { role: "name", source: "paymentOnly", weight: paymentWeights.paymentOnly },
    ]);
  }
}

const groupContainers = "fieldset, [role=form], [data-payment-form]";
const groupSelector = "form, [role=group], " + groupContainers;

// A fill can span multiple fieldsets in one form, including hosted frames.
// Classifier evidence below stays within the nearest semantic group.
export function paymentContainer(element: FieldControl | HTMLIFrameElement): Node {
  return (
    ("form" in element ? element.form : null) ??
    element.closest("form") ??
    element.closest(groupContainers + ", " + providerContainer) ??
    element.getRootNode()
  );
}

/** Context belongs to the nearest semantic group and autocomplete section.
 * Checkbox order, wrapper depth and unrelated buttons do not determine distance. */
export function classifyPayments(
  inputs: FieldControl[],
  fields = inputs.map((input) => paymentFeatures(input)),
): Decision[] {
  const results = fields.map((field) => decidePayment(field));
  const scopes = new Map<Node, Map<string, number[]>>();
  for (const [i, input] of inputs.entries()) {
    if (/^(checkbox|radio|button|submit|reset|hidden|image)$/.test(input.type)) continue;
    const scope = input.closest(groupSelector) ?? input.form ?? input.getRootNode();
    const sections = scopes.get(scope) ?? new Map<string, number[]>();
    scopes.set(scope, sections);
    const section = fields[i]!.section;
    const group = sections.get(section) ?? [];
    group.push(i);
    sections.set(section, group);
  }
  for (const sections of scopes.values()) {
    for (const group of sections.values()) scoreGroup(inputs, fields, results, group);
  }
  return results;
}

export function paymentRoles(inputs: FieldControl[], fields?: PaymentFeatures[]): (PaymentRole | null)[] {
  return classifyPayments(inputs, fields).map((result) => result.role);
}
