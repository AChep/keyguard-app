// @vitest-environment happy-dom
import { readFileSync } from "node:fs";
import { expect, it } from "vitest";
import { IdentityMetrics } from "./metrics";
import { identitySections } from "../../src/lib/content/identities";
import { isIdentityRole } from "../../src/lib/protocol/identityFields";

type Row = [parent: number, tag: string, attributes: Record<string, string>, textOrRole?: string];
const tags = new Set(
  "form fieldset article section div label legend h1 h2 h3 h4 h5 h6 input select textarea".split(" "),
);
const attrs = new Set("id name type autocomplete placeholder for role aria-label aria-labelledby".split(" "));

// Build a fresh DOM from inert records. Keep annotations outside the document.
function mount(rows: Row[]) {
  const nodes: Element[] = [];
  const expected = new Map<Element, string>();
  document.body.replaceChildren();
  for (const [parent, tag, attributes, text] of rows) {
    if (!tags.has(tag)) throw new Error("Unexpected tag " + tag);
    const node = document.createElement(tag);
    for (const [key, value] of Object.entries(attributes)) {
      if (!attrs.has(key)) throw new Error("Unexpected attribute " + key);
      node.setAttribute(key, value);
    }
    if (tag === "input" || tag === "textarea" || tag === "select") expected.set(node, text ?? "");
    else if (text) node.textContent = text;
    (parent === -1 ? document.body : nodes[parent]!).appendChild(node);
    nodes.push(node);
  }
  return expected;
}

// These are disagreements with machine annotations, not verified errors.
// Require review of each new one even if another disappears.
const known = new Set([
  "CC_almereaannemer_0336af3e name name given-name",
  "CC_commoncrawl_3fa5b343 gestioninmo_nombre name given-name",
  "CC_commoncrawl_5ac5b0fe billing_phone tel-national tel",
  "CC_commoncrawl_5db43eae contact_form_name name given-name",
  "CC_commoncrawl_7d648581 name name given-name",
  "CC_commoncrawl_a2841455 address2 apartment address-line2",
  "CC_commoncrawl_a5ef49cc locate[apartment_number] apartment address-line2",
  "CC_commoncrawl_a641d3ba ADDRESS_LINE2 apartment address-line2",
  "CC_commoncrawl_aa8de719 nome name given-name",
  "CC_commoncrawl_b64085f9 name name given-name",
  "CC_commoncrawl_fdccb71a us_form_1_text_1 name given-name",
  "CC_dica_bc57cb2c nome name given-name",
  "CC_elcometoparadise_d6c14bbe billing_address_2 apartment address-line2",
  "CC_paypal_1688d893 billing_address_2 apartment address-line2",
  "CC_paypal_1688d893 shipping_address_2 apartment address-line2",
  "CC_performap_d2784320 billing_address_2 apartment address-line2",
  "CC_soulawakeningaca_20d98624 billing_address_2 apartment address-line2",
]);

function measure(path: string) {
  const captures = readFileSync(path, "utf8").trim().split("\n");
  const metrics = new IdentityMetrics();
  const protectedClaims: string[] = [];
  const matched: Record<string, number> = {};
  const disagreements: string[] = [];
  const unlabelled: string[] = [];
  let fields = 0,
    detected = 0;
  const visible = () => true;
  for (const line of captures) {
    const [file, lang, rows] = JSON.parse(line) as [string, string, Row[]];
    const expected = mount(rows);
    fields += expected.size;
    const annotated = new Map([...expected].filter(([, role]) => isIdentityRole(role)));
    const correct = new Set<Element>();
    const sections = identitySections(document, { rendered: visible }, visible, metrics.inspect);
    if (sections.length) detected++;
    const modes = new Set<string>();
    for (const { members } of sections) {
      const mode = members[0]!.mode;
      if (mode) modes.add(mode);
      for (const { control, role } of members) {
        const prefix = /^(billing|shipping)_/.exec(control.name);
        if (prefix) expect(mode, file + " " + control.name).toBe(prefix[1]);
        const want = expected.get(control);
        const result = [file, control.name || control.id, want || "?", role].join(" ");
        if (want && /^(cc-|password|new-password|current-password|username|one-time-code|webauthn)/.test(want))
          protectedClaims.push(result);
        if (!want) unlabelled.push(result);
        else if (
          want === role ||
          (want === "country" && role === "country-name") ||
          (want === "street-address" && role === "address-line1" && control.localName === "input")
        ) {
          correct.add(control);
          matched[lang] = (matched[lang] ?? 0) + 1;
        } else disagreements.push(result);
      }
    }
    metrics.capture(annotated, correct);
    if (file === "CC_elisabethswijshe_a5fe70fc" || file === "CC_paypal_1688d893") {
      expect(modes, file).toEqual(new Set(["billing", "shipping"]));
    }
  }
  if (process.env.IDENTITY_DETAIL) metrics.report();
  expect(protectedClaims).toEqual([]);
  return { captures, fields, supported: metrics.supported, matched, detected, disagreements, unlabelled, metrics };
}

const crawl = process.env.IDENTITY_CRAWL;
it.skipIf(!crawl)("checks address and contact forms from Firefox's Common Crawl archive", () => {
  const { captures, fields, supported, matched, detected, disagreements, unlabelled, metrics } = measure(crawl!);
  if (process.env.IDENTITY_DETAIL) console.log({ matched, detected, disagreements, unlabelled });
  expect(metrics.byRole.name).toBeGreaterThanOrEqual(105);
  expect(captures).toHaveLength(638);
  expect({ fields, supported }).toEqual({ fields: 6262, supported: 3452 });
  expect(detected).toBeGreaterThanOrEqual(438);
  const minimum = { en: 1399, it: 94, nl: 142, es: 66, de: 241, pt: 24, ja: 19 };
  for (const [lang, count] of Object.entries(minimum)) expect(matched[lang], lang).toBeGreaterThanOrEqual(count);
  expect(disagreements.filter((result) => !known.has(result))).toEqual([]);
  expect(unlabelled.length).toBeLessThanOrEqual(59);
});

// Keep the separate validation sample outside the repository.
const validation = process.env.IDENTITY_VALIDATION;
if (validation)
  it("checks the frozen matcher on generated forms", () => {
    const { captures, metrics, disagreements, unlabelled, detected } = measure(validation);
    console.log({
      cases: captures.length,
      detected,
      correct: metrics.correct,
      supported: metrics.supported,
      disagreements: disagreements.length,
      unlabelled: unlabelled.length,
    });
    expect(captures).toHaveLength(3004);
    expect(metrics.supported).toBe(21801);
    expect(metrics.correct).toBeGreaterThanOrEqual(7987);
    expect(disagreements.length).toBeLessThanOrEqual(68);
    expect(unlabelled).toEqual([]);
  }, 60000);
