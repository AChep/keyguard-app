// The browser runner bundles this entry with Vite. Vitest supplies its own layout.
import { CardDocument, cardValue } from "../../src/lib/content/cards";
import type { Decision } from "../../src/lib/content/paymentClassifier";
import type { FieldControl } from "../../src/lib/content/fieldHints";
import { browserLayout, type Layout } from "../../src/lib/content/guards";
import type { CardGroup } from "../../src/lib/page/messages";
import type { CardValues } from "../../src/lib/protocol/messages";
export { cardPlan, resolveCardPlan } from "../../src/lib/background/cards";

function controls(root: Document | ShadowRoot): FieldControl[] {
  const result: FieldControl[] = [];
  for (const node of root.querySelectorAll("*")) {
    if (node instanceof HTMLInputElement || node instanceof HTMLSelectElement) result.push(node);
    if (node.shadowRoot) result.push(...controls(node.shadowRoot));
  }
  return result;
}

interface Observation extends Pick<Decision, "role" | "reason"> {
  skipped?: "nonemptySelect" | "ineligible" | "duplicateRole" | "ineligibleNumber" | "unsupportedSegments";
}

export function probe(layout: Layout = browserLayout(document, (e) => e.shadowRoot)) {
  const cards = new CardDocument(document, {}, layout);
  let submitted = false;
  const stop = (event: Event) => {
    submitted = true;
    event.preventDefault();
  };
  document.addEventListener("submit", stop, true);
  const observations = new Map<FieldControl, Observation>();
  const report = cards.report(document.activeElement, (inputs, decisions, group) => {
    inputs.forEach((input, index) => {
      const { role, reason } = decisions[index]!;
      const observation: Observation = { role, reason };
      if (role && (typeof group === "string" || !group.controls.has(input))) {
        if (typeof group === "string" && group !== "emptyGroup") observation.skipped = group;
        else observation.skipped = input instanceof HTMLSelectElement && input.value ? "nonemptySelect" : "ineligible";
      }
      observations.set(input, observation);
    });
  });
  if (!report) throw new Error("Expected an HTTPS document");
  const fields = controls(document);
  const unformattable: number[] = [];
  return {
    report,
    before: fields.map((input) => input.value),
    decisions: fields.map((input) => observations.get(input)),
    fill: (group: CardGroup, data: CardValues) => {
      fields.forEach((input, i) => {
        const decision = observations.get(input);
        if (decision?.role && !decision.skipped && !cardValue(input, decision.role, data)) unformattable.push(i);
      });
      return cards.fill(group, data);
    },
    finish: () => {
      document.removeEventListener("submit", stop, true);
      return { after: controls(document).map((input) => input.value), submitted, unformattable };
    },
  };
}
