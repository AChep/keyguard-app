// The browser runner bundles this entry with Vite. Vitest supplies its own layout.
import { CardDocument } from "../../src/lib/content/cards";
import { browserLayout, type Layout } from "../../src/lib/content/guards";
import type { CardGroup } from "../../src/lib/page/messages";
import type { CardValues } from "../../src/lib/protocol/messages";
export { cardPlan } from "../../src/lib/background/cards";

function values(root: Document | ShadowRoot): string[] {
  const result: string[] = [];
  for (const node of root.querySelectorAll("*")) {
    if (node instanceof HTMLInputElement || node instanceof HTMLSelectElement) result.push(node.value);
    if (node.shadowRoot) result.push(...values(node.shadowRoot));
  }
  return result;
}

export function probe(layout: Layout = browserLayout(document, (e) => e.shadowRoot)) {
  const cards = new CardDocument(document, {}, layout);
  let submitted = false;
  const stop = (event: Event) => {
    submitted = true;
    event.preventDefault();
  };
  document.addEventListener("submit", stop, true);
  const report = cards.report(document.activeElement);
  if (!report) throw new Error("Expected an HTTPS document");
  return {
    report,
    before: values(document),
    fill: (group: CardGroup, data: CardValues) => cards.fill(group, data),
    finish: () => {
      document.removeEventListener("submit", stop, true);
      return { after: values(document), submitted };
    },
  };
}
