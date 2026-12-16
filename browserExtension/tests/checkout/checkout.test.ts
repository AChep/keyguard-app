// @vitest-environment happy-dom
import { afterEach, beforeEach, expect, it } from "vitest";
import { paymentRoles } from "../../src/lib/content/paymentContext";
import { render, testLayout } from "../support/dom";
import { cardPlan, probe, resolveCardPlan } from "./probe";
import { card, local, localCases, shop, type Checkout } from "./cases";
import { developmentCases } from "./catalog";
import { check, baseline, gaps, type FieldCounts } from "./check";

beforeEach(() => {
  (window as unknown as { happyDOM: { setURL(url: string): void } }).happyDOM.setURL(shop);
});
afterEach(() => render(""));

const singleDocumentCases = developmentCases.filter((c) => !c.browserOnly && c.documents.length === 1);

it("identifies every case and frame unambiguously", async () => {
  const { validationCases } = await import("./validation");
  const all = [...developmentCases, ...validationCases];
  for (const id of gaps.keys()) {
    const example = developmentCases.find((c) => c.id === id);
    expect(example, id).toBeDefined();
    expect(example?.refuse || example?.stale, id).toBeFalsy();
  }
  expect(new Set(all.map((c) => c.id)).size).toBe(all.length);
  const layouts = new Map<string, string>();
  for (const { id, documents, framework } of all) {
    const layout = JSON.stringify([documents.map((doc) => doc.html.trim().replace(/>\s+</g, "><")), framework]);
    expect(layouts.get(layout), id).toBeUndefined();
    layouts.set(layout, id);
    expect(documents[0]!.url).toBe(shop);
    expect(new Set(documents.map((d) => d.url)).size).toBe(documents.length);
    for (const doc of documents) expect(new URL(doc.url).hostname.endsWith(".test")).toBe(true);
  }
});

it("keeps the validation set separate from detection examples", async () => {
  const { validationGroups } = await import("./validation");
  const sizes = Object.fromEntries(Object.entries(validationGroups).map(([group, cases]) => [group, cases.length]));
  expect(sizes).toEqual({
    original: 20,
    checkouts: 30,
    translations: 11,
    integrations: 9,
    negatives: 10,
    stores: 13,
    templates: 11,
    storeNegatives: 4,
    additionalStores: 8,
    additionalNegatives: 3,
    commerce: 15,
    gateways: 15,
    embedded: 10,
    inactive: 6,
    firefoxCrawl: 13,
    firefoxTesting: 32,
    firefoxTraining: 65,
    firefoxFrames: 14,
    firefoxNegatives: 22,
    fathomEn: 85,
    fathomDe: 27,
    fathomFr: 32,
  });
  const chromiumGroups = new Set([
    "checkouts",
    "translations",
    "negatives",
    "stores",
    "storeNegatives",
    "additionalStores",
    "additionalNegatives",
  ]);
  const negativeGroups = new Set(["negatives", "storeNegatives", "additionalNegatives", "firefoxNegatives"]);
  const sources = new Set<string>();
  for (const [group, cases] of Object.entries(validationGroups)) {
    for (const { id, refuse, documents } of cases) {
      expect(gaps.has(id), id).toBe(false);
      if (chromiumGroups.has(group)) {
        const source = id.match(/^archive\/(\d{3})-/)?.[1];
        expect(source, id).toBeDefined();
        expect(sources.has(source!), id).toBe(false);
        sources.add(source!);
      }
      if (group === "original") continue;
      if (negativeGroups.has(group) || group === "inactive") {
        expect(refuse, id).toBe(group === "inactive" ? "policy" : "negative");
        expect(
          documents.every((d) => d.expected.every((field) => field === null)),
          id,
        ).toBe(true);
      } else {
        expect(refuse, id).toBeUndefined();
        expect(
          documents.some((d) => d.expected.some((field) => (Array.isArray(field) ? field[0] : field) === "number")),
          id,
        ).toBe(true);
      }
    }
  }
});

it("uses each source observation once and keeps it in its language group", async () => {
  const {
    validationGroups: { fathomEn, fathomDe, fathomFr },
  } = await import("./validation");
  const used = new Set<number>();
  for (const [language, profiles] of Object.entries({ en: fathomEn, de: fathomDe, fr: fathomFr })) {
    for (const { id, documents } of profiles) {
      const [source, lang, offsets] = id.split("/");
      expect([source, lang]).toEqual(["fathom", language]);
      const rows = offsets!.split("-").map(Number);
      expect(rows, id).toHaveLength(documents[0]!.expected.length);
      expect(rows, id).toEqual([...rows].sort((a, b) => a - b));
      const roles = documents[0]!.expected.map((field) => (Array.isArray(field) ? field[0] : field));
      expect(
        roles.filter((role) => role === "number"),
        id,
      ).toHaveLength(1);
      expect(
        roles.includes("code") || roles.includes("expiry") || (roles.includes("month") && roles.includes("year")),
        id,
      ).toBe(true);
      for (const row of rows) {
        expect(Number.isSafeInteger(row) && row >= 0, id).toBe(true);
        expect(used.has(row), id).toBe(false);
        used.add(row);
      }
    }
  }
});

it("keeps archives and synthetic checkout layouts passive with frames local to each case", async () => {
  const { validationCases } = await import("./validation");
  const passive = /^(archive|commerce|duckduckgo|embedded|fathom|firefox|gateway|inactive|layout|sites)\//;
  for (const { id, documents } of [...developmentCases, ...validationCases]) {
    if (!passive.test(id)) continue;
    const frames: string[] = [];
    for (const doc of documents) {
      const template = document.createElement("template");
      template.innerHTML = doc.html;
      const root = template.content;
      expect(
        root.querySelector("script,base,link,object,embed,[action],[formaction],[srcdoc],[srcset],[href]"),
        id,
      ).toBeNull();
      expect(doc.html, id).not.toMatch(/\son[a-z]+\s*=|@import|url\s*\(/i);
      expect(root.querySelectorAll("input,select"), id).toHaveLength(doc.expected.length);
      for (const element of root.querySelectorAll("[src]")) {
        expect(element.localName, id).toBe("iframe");
        frames.push(element.getAttribute("src")!);
      }
    }
    expect(frames.sort(), id).toEqual(
      documents
        .slice(1)
        .map((doc) => doc.url)
        .sort(),
    );
  }
});

it("checks static forms and their option values without running detection", async () => {
  const { validationCases } = await import("./validation");
  const staticValidation = validationCases.filter(
    (fixture) => fixture.documents.length === 1 && !fixture.browserOnly && !fixture.framework,
  );
  for (const fixture of [...singleDocumentCases, ...staticValidation]) {
    const doc = fixture.documents[0]!;
    render(doc.html);
    const controls = document.querySelectorAll<HTMLInputElement | HTMLSelectElement>("input,select");
    expect(controls, fixture.id).toHaveLength(doc.expected.length);
    const values = { ...card, ...fixture.card, expiry: "03/31" };
    for (const [index, field] of doc.expected.entries()) {
      if (!field) continue;
      const control = controls[index]!;
      const expected = Array.isArray(field) ? field[1] : values[field];
      expect(control.value, fixture.id).not.toBe(expected);
      if (control instanceof HTMLSelectElement) {
        expect(
          Array.from(control.options, (option) => option.value),
          fixture.id,
        ).toContain(expected);
      } else {
        expect(control.value, fixture.id).toBe("");
      }
    }
  }
});

function example(fixture: Checkout) {
  render(fixture.documents[0]!.html);
  const inputs = Array.from(document.querySelectorAll("input, select"));
  const layout = testLayout({ hit: (_x, y) => inputs[Math.floor(y / 40)] ?? null });
  layout.rect = (input) => ({ left: 10, top: 40 * inputs.indexOf(input), width: 180, height: 30 });
  const sample = probe(layout);
  return { ...sample, url: shop, finish: async () => sample.finish() };
}

it("keeps payment roles stable when labeled controls acquire generated IDs", () => {
  for (const fixture of singleDocumentCases) {
    render(fixture.documents[0]!.html);
    const controls = Array.from(document.querySelectorAll<HTMLInputElement | HTMLSelectElement>("input, select"));
    const before = paymentRoles(controls);
    for (const [i, control] of controls.entries()) {
      // Preserve existing IDs so label references and meaningful hints stay intact.
      if (control.id || !(control.labels?.length || control.matches("[placeholder], [aria-label], [aria-labelledby]")))
        continue;
      control.id = `input-${i + 11}`;
    }
    expect(paymentRoles(controls), fixture.id).toEqual(before);
  }
});

it.each(singleDocumentCases)("$id", async (fixture) => {
  const verdict = await check(fixture, [example(fixture)], async (reports) => cardPlan(reports));
  expect(verdict).toEqual(baseline(fixture));
});

// Exercise the verdicts themselves. A broken runner must not silently approve a regression.
it("refuses a plan with a different recipient before writing", async () => {
  const fixture = localCases.find((c) => c.id === "standard/autocomplete")!;
  const sample = example(fixture);
  const result = await check(fixture, [sample], async (reports) => {
    const plan = cardPlan(reports)!;
    plan.page.targets.code = "https://other.test";
    return plan;
  });
  expect(result).toBe("WRONG_ORIGIN: code");
  expect((await sample.finish()).after).toEqual(sample.before);
});

it.each([
  ["unrelated write", "WRONG_FIELD: https://shop.test/ control 4"],
  ["submission", "SUBMITTED"],
])("detects an unexpected %s", async (action, expected) => {
  const fixture = localCases.find((c) => c.id === "mixed/login-otp")!;
  const sample = example(fixture);
  const result = await check(fixture, [sample], async (reports) => {
    if (action === "submission") document.dispatchEvent(new Event("submit", { cancelable: true }));
    else document.querySelector<HTMLInputElement>("[autocomplete=username]")!.value = "unexpected";
    return cardPlan(reports);
  });
  expect(result).toBe(expected);
});

it("counts every expected control when a checkout is missed", async () => {
  const fixture = localCases.find((c) => c.id === "standard/autocomplete")!;
  const counts = { correct: 0, missed: 0, wrongFormat: 0 };
  expect(await check(fixture, [example(fixture)], async () => null, counts)).toBe("NO_DETECTION");
  expect(counts).toEqual({ correct: 0, missed: 4, wrongFormat: 0 });
});

it("counts mixed outcomes and keeps checking unrelated fields after a formatting error", async () => {
  const fixture = localCases.find((c) => c.id === "mixed/login-otp")!;
  const counts = { correct: 0, missed: 0, wrongFormat: 0 };
  for (const unrelated of [false, true]) {
    const sample = example(fixture);
    const result = await check(
      fixture,
      [
        {
          ...sample,
          finish: async () => {
            const snapshot = await sample.finish();
            snapshot.after[1] = "wrong";
            snapshot.after[2] = sample.before[2]!;
            if (unrelated) snapshot.after[3] = "unexpected";
            return snapshot;
          },
        },
      ],
      async (reports) => cardPlan(reports),
      counts,
    );
    if (unrelated) expect(result).toMatch(/^WRONG_FIELD:/);
    else {
      expect(result).toMatch(/^WRONG_FORMAT:/);
      expect(counts).toEqual({ correct: 1, missed: 1, wrongFormat: 1 });
    }
  }
});

it("aggregates only the missing roles from partial fills", async () => {
  const fixture = localCases.find((c) => c.id === "standard/autocomplete")!;
  const counts = { correct: 0, missed: 0, wrongFormat: 0 };
  for (let i = 0; i < 2; i++) {
    const sample = example(fixture);
    const result = await check(
      fixture,
      [
        {
          ...sample,
          finish: async () => {
            const snapshot = await sample.finish();
            snapshot.after[2] = sample.before[2]!;
            snapshot.after[3] = sample.before[3]!;
            return snapshot;
          },
        },
      ],
      async (reports) => cardPlan(reports),
      counts,
    );
    expect(result).toBe("PARTIAL: expiry,code");
  }
  expect(counts).toEqual({ correct: 4, missed: 4, wrongFormat: 0, partialByRole: { expiry: 2, code: 2 } });
});

it("counts one initial or downstream reason per missed field without retaining hints or values", async () => {
  const counts: FieldCounts = { correct: 0, missed: 0, wrongFormat: 0, diagnostics: { refusals: {}, errors: {} } };
  const fixtures = [
    local("missing", '<input name="privateField"><input autocomplete=cc-exp>', ["number", "expiry"]),
    local("uncorroborated", '<input name="cardNumber"><input name="secret" autocomplete=one-time-code>', [
      "number",
      "code",
    ]),
    local(
      "ambiguous",
      "<input autocomplete=cc-number><input name=cvv id=ccNumber><input disabled autocomplete=cc-name>",
      ["number", "code", "name"],
    ),
    local("duplicate", "<input autocomplete=cc-number><input autocomplete=cc-number>", ["number", null]),
    local(
      "format",
      "<input autocomplete=cc-number><input autocomplete=cc-exp maxlength=2><input autocomplete=cc-name>",
      ["number", "expiry", ["name", "Ada"]],
    ),
    local(
      "rejected",
      "<input autocomplete=cc-number><select autocomplete=cc-exp-year><option selected>2029</option><option>2031</option></select>",
      ["number", "year"],
    ),
  ];
  for (const fixture of fixtures)
    await check(fixture, [example(fixture)], async (reports) => resolveCardPlan(reports), counts);
  expect(counts.diagnostics).toEqual({
    refusals: { missingNumber: 2, missingCorroboration: 1 },
    errors: {
      number: { noMatch: 1, planRefused: 1, duplicateRole: 1 },
      expiry: { planRefused: 1, format: 1 },
      code: { excluded: 1, ambiguous: 1 },
      name: { ineligible: 1 },
      given: { incorrectRole: 1 },
      year: { nonemptySelect: 1 },
    },
  });
});
