// @vitest-environment happy-dom
// Every field classifier over every labeled form: a field gets its label's
// role from that role's classifier, and no role from the others. The login
// and key forms (./support/forms.ts) label every field. The checkout cases
// (./checkout/) label card fields only, and ./checkout/checkout.test.ts
// checks their fill: here no other classifier may claim them, and no key
// classifier any of their fields. Their validation set stays held out.
import { afterEach, expect, it } from "vitest";
import { CardDocument } from "../src/lib/content/cards";
import { detectFormOf, roleIn, type TextField } from "../src/lib/content/detect";
import { isTextArea } from "../src/lib/content/fieldHints";
import { keyRole } from "../src/lib/content/keys";
import { isKeyRole, type FieldRole } from "../src/lib/page/messages";
import { developmentCases } from "./checkout/catalog";
import { detectOptions as options, render, testLayout } from "./support/dom";
import { keyForms, loginForms, type LabeledForm } from "./support/forms";

type Classifier = "login" | "card" | "key";
const CLASSIFIERS: readonly Classifier[] = ["login", "card", "key"];

interface Sample {
  name: string;
  url: string;
  html: string;
  /** The role of each labeled field once shown; `null` when the page isn't the one labeled. */
  labels(): Map<Element, FieldRole> | null;
  /** The classifiers that must give no role to a field without a label. */
  complete: readonly Classifier[];
  /** Whether a label's own classifier must give it. */
  owned: boolean;
}

function classifierOf(role: FieldRole): Classifier {
  return role === "card" ? "card" : isKeyRole(role) ? "key" : "login";
}

/** The inputs, selects and textareas of [root], through open shadow roots, in tree order. */
function controlsIn(root: Document | ShadowRoot): Element[] {
  const result: Element[] = [];
  for (const element of root.querySelectorAll("*")) {
    if (/^(input|select|textarea)$/.test(element.localName)) result.push(element);
    if (element.shadowRoot) result.push(...controlsIn(element.shadowRoot));
  }
  return result;
}

/** The role each classifier gives [field], as the content script asks them. */
function rolesOf(field: TextField, cards: CardDocument): Record<Classifier, FieldRole | null> {
  const input = isTextArea(field) ? null : field;
  const form = input && detectFormOf(input, options);
  return {
    login: input && form ? roleIn(form, input) : null,
    card: input && cards.isCardField(input) ? "card" : null,
    key: keyRole(field, options),
  };
}

function labeled(set: string, form: LabeledForm): Sample {
  return {
    name: `${set}/${form.id}`,
    url: form.url,
    html: form.html,
    labels: () =>
      new Map(
        Object.entries(form.roles).map(([id, role]) => {
          const element = document.getElementById(id);
          if (element === null) throw new Error(`No #${id} in ${set}/${form.id}`);
          return [element, role];
        }),
      ),
    complete: CLASSIFIERS,
    owned: true,
  };
}

const checkouts: Sample[] = developmentCases
  .filter((fixture) => !fixture.browserOnly)
  .flatMap((fixture) =>
    fixture.documents.map((doc, index) => ({
      name: `checkout/${fixture.id}#${index}`,
      url: doc.url,
      // Each frame is a sample of its own: happy-dom wouldn't load it.
      html: doc.html.replaceAll("<iframe src=", "<iframe data-src="),
      labels: () => {
        const controls = controlsIn(document);
        if (controls.length !== doc.expected.length) return null;
        return new Map(controls.flatMap((control, i) => (doc.expected[i] ? [[control, "card" as const]] : [])));
      },
      complete: ["key"] as const,
      owned: false,
    })),
  );

const samples = [
  ...loginForms.map((form) => labeled("login", form)),
  ...keyForms.map((form) => labeled("key", form)),
  ...checkouts,
];

afterEach(() => render(""));

it.each(samples)("$name", (sample) => {
  (window as unknown as { happyDOM: { setURL(url: string): void } }).happyDOM.setURL(sample.url);
  render(sample.html);
  const labels = sample.labels();
  expect(labels, "controls as labeled").not.toBeNull();
  const cards = new CardDocument(document, options, testLayout());
  const wrong: string[] = [];
  for (const [index, element] of controlsIn(document).entries()) {
    if (element.localName === "select" || (element as HTMLInputElement).type === "hidden") continue;
    const field = element as TextField;
    const label = labels!.get(field);
    const roles = rolesOf(field, cards);
    for (const classifier of CLASSIFIERS) {
      const owner = label !== undefined && classifierOf(label) === classifier;
      if (owner && !sample.owned) continue;
      if (!owner && label === undefined && !sample.complete.includes(classifier)) continue;
      const expected = owner ? label : null;
      if (roles[classifier] !== expected)
        wrong.push(
          `${field.id || field.name || `#${index}`}: ${classifier} gave ${roles[classifier]}, not ${expected}`,
        );
    }
  }
  expect(wrong).toEqual([]);
});

it("checks the shown checkout documents", () => {
  expect(checkouts.length).toBeGreaterThan(300);
});
