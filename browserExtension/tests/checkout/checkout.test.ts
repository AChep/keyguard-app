// @vitest-environment happy-dom
import { afterEach, beforeEach, expect, it } from "vitest";
import { paymentRoles } from "../../src/lib/content/paymentContext";
import { render, testLayout } from "../support/dom";
import { cardPlan, probe } from "./probe";
import { localCases, shop, type Checkout } from "./cases";
import { developmentCases } from "./catalog";
import { check, baseline } from "./check";

beforeEach(() => {
  (window as unknown as { happyDOM: { setURL(url: string): void } }).happyDOM.setURL(shop);
});
afterEach(() => render(""));

const singleDocumentCases = developmentCases.filter((c) => !c.browserOnly && c.documents.length === 1);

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
