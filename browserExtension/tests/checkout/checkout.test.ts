// @vitest-environment happy-dom
import { afterEach, beforeEach, expect, it } from "vitest";
import { paymentRoles } from "../../src/lib/content/paymentContext";
import { render, testLayout } from "../support/dom";
import { cardPlan, probe } from "./probe";
import { card, localCases, shop, type Checkout } from "./cases";
import { developmentCases } from "./catalog";
import { check, baseline, gaps } from "./check";

beforeEach(() => {
  (window as unknown as { happyDOM: { setURL(url: string): void } }).happyDOM.setURL(shop);
});
afterEach(() => render(""));

it("identifies every case and frame unambiguously", async () => {
  const { validationCases } = await import("./validation");
  const all = [...developmentCases, ...validationCases];
  for (const id of gaps.keys()) {
    const example = developmentCases.find((c) => c.id === id);
    expect(example, id).toBeDefined();
    expect(example?.refuse || example?.stale, id).toBeFalsy();
  }
  expect(new Set(all.map((c) => c.id)).size).toBe(all.length);
  for (const { documents } of all) {
    expect(documents[0]!.url).toBe(shop);
    expect(new Set(documents.map((d) => d.url)).size).toBe(documents.length);
    for (const doc of documents) expect(new URL(doc.url).hostname.endsWith(".test")).toBe(true);
  }
});

it("keeps the validation set separate from detection examples", async () => {
  const { validationCases, validationGroups } = await import("./validation");
  const { original, checkouts, translations, integrations, negatives, stores, templates, storeNegatives } =
    validationGroups;
  expect(original).toHaveLength(20);
  expect(checkouts).toHaveLength(30);
  expect(translations).toHaveLength(11);
  expect(integrations).toHaveLength(9);
  expect(negatives).toHaveLength(10);
  expect(stores).toHaveLength(13);
  expect(templates).toHaveLength(11);
  expect(storeNegatives).toHaveLength(4);
  expect(
    [...negatives, ...storeNegatives].every(
      (c) => c.refuse === "negative" && c.documents.every((d) => d.expected.every((e) => e === null)),
    ),
  ).toBe(true);
  for (const c of [...checkouts, ...translations, ...integrations, ...stores, ...templates]) {
    expect(c.refuse).toBeUndefined();
    expect(c.documents.some((d) => d.expected.includes("number"))).toBe(true);
  }
  const sources = [...checkouts, ...translations, ...negatives, ...stores, ...storeNegatives].map(
    (c) => c.id.match(/^archive\/(\d{3})-/)?.[1],
  );
  expect(sources).not.toContain(undefined);
  expect(new Set(sources).size).toBe(sources.length);
  const markup = (c: Checkout) =>
    JSON.stringify([c.documents.map((doc) => doc.html.trim().replace(/>\s+</g, "><")), c.framework]);
  const seen = new Set(developmentCases.map(markup));
  for (const c of validationCases) {
    expect(seen.has(markup(c))).toBe(false);
    seen.add(markup(c));
    expect(gaps.has(c.id)).toBe(false);
  }
});

it("checks the new static forms and their option values without running detection", async () => {
  const {
    validationGroups: { stores, templates, storeNegatives },
  } = await import("./validation");
  for (const fixture of [...stores, ...templates, ...storeNegatives]) {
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

const singleDocumentCases = developmentCases.filter((c) => !c.browserOnly && c.documents.length === 1);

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
