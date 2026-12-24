// @vitest-environment happy-dom
import { readFileSync } from "node:fs";
import { expect, it } from "vitest";
import { identitySections } from "../../src/lib/content/identities";
import type { IdentityRole } from "../../src/lib/protocol/identityFields";
import type { FieldControl } from "../../src/lib/content/fieldHints";
import { IdentityMetrics } from "./metrics";
import { render } from "../support/dom";

type Control = [form: string, group: string, type: string, name: string, id: string, autocomplete: string];
type Row = [expected: string, section: string, label: string, control: Control | null];

const expectedRoles = new Map<string, IdentityRole>([
  ["NAME_FIRST", "given-name"],
  ["NAME_LAST", "family-name"],
  ["NAME_MIDDLE", "additional-name"],
  ["NAME_FULL", "name"],
  ["NAME_HONORIFIC_PREFIX", "honorific-prefix"],
  ["EMAIL_ADDRESS", "email"],
  ["COMPANY_NAME", "organization"],
  ["ADDRESS_HOME_LINE1", "address-line1"],
  ["ADDRESS_HOME_LINE2", "address-line2"],
  ["ADDRESS_HOME_LINE3", "address-line3"],
  ["ADDRESS_HOME_STREET_ADDRESS", "street-address"],
  ["ADDRESS_HOME_CITY", "address-level2"],
  ["ADDRESS_HOME_STATE", "address-level1"],
  ["ADDRESS_HOME_COUNTRY", "country-name"],
  ["ADDRESS_HOME_ZIP", "postal-code"],
  ["PHONE_HOME_WHOLE_NUMBER", "tel"],
  ["PHONE_HOME_CITY_AND_NUMBER", "tel"],
  ["PHONE_HOME_CITY_AND_NUMBER_WITHOUT_TRUNK_PREFIX", "tel"],
]);
const protectedType =
  /^(CREDIT_CARD_|USERNAME|PASSWORD|ACCOUNT_CREATION_PASSWORD|CONFIRMATION_PASSWORD|SEARCH_TERM|PRICE|IBAN|MERCHANT_PROMO_CODE|ONE_TIME_CODE|LOYALTY_MEMBERSHIP_ID)/;

// Populate only allowlisted properties. Never parse page HTML or use expected
// section IDs as input to the detector. CSS and viewport checks have separate tests.
function mount(rows: Row[]) {
  const fields = new Map<FieldControl, Row>();
  const containers = new Map<string, Element>();
  function container(key: string, tag: string, parent: Element) {
    if (!containers.has(key)) containers.set(key, parent.appendChild(document.createElement(tag)));
    return containers.get(key)!;
  }
  for (const row of rows) {
    const [, , label, data] = row;
    if (!data) continue;
    const [form, group, kind, name, id, autocomplete] = data;
    const owner = container(form, form ? "form" : "div", document.body);
    const parent = group ? container(form + "." + group, "fieldset", owner) : owner;
    const el = document.createElement(kind === "textarea" || kind === "select" ? kind : "input");
    if (el instanceof HTMLInputElement) el.type = kind;
    el.name = name;
    el.id = id;
    if (autocomplete) el.setAttribute("autocomplete", autocomplete);
    if (label) el.setAttribute("aria-label", label);
    parent.appendChild(el);
    fields.set(el, row);
  }
  return fields;
}

it("tracks supported roles and grouping across the pinned Chromium cases", () => {
  const fixtures = readFileSync("tests/identity/chromium.jsonl", "utf8").trim().split("\n");
  expect(fixtures).toHaveLength(184);
  const metrics = new IdentityMetrics();
  const counts = new Map<string, { correct: number; wrong: number; missed: number }>();
  function tally(role: string) {
    const result = counts.get(role) ?? { correct: 0, wrong: 0, missed: 0 };
    counts.set(role, result);
    return result;
  }
  let aligned = 0,
    rows = 0,
    merges = 0,
    splits = 0,
    pairs = 0;
  const mergedByFile = new Map<string, number>();
  const protectedClaims: string[] = [];
  for (const line of fixtures) {
    const [file, expected] = JSON.parse(line) as [string, Row[]];
    const fields = mount(expected);
    const supported = new Map<Element, string>();
    const correct = new Set<Element>();
    rows += expected.length;
    aligned += fields.size;
    const found = new Map<FieldControl, { role: IdentityRole; group: number }>();
    const visible = () => true;
    identitySections(document, { rendered: visible }, visible, metrics.inspect).forEach(({ members }, group) => {
      for (const { control, role } of members) found.set(control, { role, group });
    });
    const matched: { section: string; group: number }[] = [];
    for (const [control, [type, section]] of fields) {
      const actual = found.get(control);
      const want = expectedRoles.get(type);
      const got = actual?.role === "country" ? "country-name" : actual?.role;
      if (want) supported.set(control, want);
      if (got && protectedType.test(type)) protectedClaims.push([file, control.name, type, got].join(" "));
      if (want && actual && got === want) {
        correct.add(control);
        tally(want).correct++;
        for (const other of matched) {
          pairs++;
          if (section !== other.section && actual.group === other.group) {
            merges++;
            mergedByFile.set(file, (mergedByFile.get(file) ?? 0) + 1);
            if (process.env.IDENTITY_DETAIL) console.log("MERGE", file, section, other.section, control.name);
          }
          if (section === other.section && actual.group !== other.group) splits++;
        }
        matched.push({ section, group: actual.group });
      } else {
        if (got) tally(got).wrong++;
        if (want) tally(want).missed++;
        if (process.env.IDENTITY_DETAIL && got) console.log(file, control.name, type, got);
      }
    }
    metrics.capture(supported, correct);
    render("");
  }
  if (process.env.IDENTITY_DETAIL) metrics.report();
  expect(protectedClaims).toEqual([]);
  expect({ aligned, rows }).toEqual({ aligned: 3179, rows: 3277 });
  // The denominator for recall is fixed by the pinned rows. A lower bound on
  // correct and an upper bound on incorrect keep both recall and precision.
  const baseline: Record<Exclude<IdentityRole, "country">, [number, number]> = {
    "additional-name": [5, 0],
    "address-level1": [90, 0],
    "address-level2": [102, 0],
    "address-line1": [92, 0],
    "address-line2": [76, 2],
    "address-line3": [2, 0],
    "country-name": [38, 0],
    email: [25, 0],
    "family-name": [84, 0],
    "given-name": [75, 0],
    "honorific-prefix": [1, 0],
    name: [8, 0],
    organization: [30, 0],
    "postal-code": [98, 0],
    "street-address": [1, 0],
    tel: [37, 0],
  };
  for (const [role, [minimum, maximum]] of Object.entries(baseline)) {
    const { correct, wrong, missed } = tally(role);
    expect(correct, role).toBeGreaterThanOrEqual(minimum);
    expect(wrong, role).toBeLessThanOrEqual(maximum);
    if (process.env.IDENTITY_DETAIL)
      console.log(role, {
        correct,
        wrong,
        missed,
        precision: correct / (correct + wrong),
        recall: correct / (correct + missed),
      });
  }
  // These pages have different Chromium section IDs within the same apparent
  // block. Don't let fewer disagreements here conceal a new merge elsewhere.
  const knownMerges = new Map([
    ["030_checkout_lowes.com", 15], // Address nickname precedes the street.
    ["078_crbug_40687", 1], // Billing ZIP has the default section.
    ["080_crbug_53075", 1], // Country has the default section.
    ["095_landsend", 5], // Line 3 of one street has the default section.
    ["096_llbean", 4], // Alternate postal controls for different countries.
    ["107_checkout_m_apple.com", 8], // City and state share the billing address path.
    ["112_checkout_m_llbean.com", 6],
  ]);
  for (const [file, count] of mergedByFile) expect(count, file).toBeLessThanOrEqual(knownMerges.get(file) ?? 0);
  expect(splits / pairs).toBeLessThanOrEqual(355 / 3822);
  if (process.env.IDENTITY_DETAIL) console.log({ pairs, merges, splits });
});
