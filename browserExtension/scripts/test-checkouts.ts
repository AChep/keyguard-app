// Playwright loads only local fixture documents. Running the production planner in the
// top page keeps the same Vite bundle and module resolution as the content scripts.
import { mkdir, writeFile } from "node:fs/promises";
import { join } from "node:path";
import { chromium, firefox, webkit, type Browser } from "@playwright/test";
import { build } from "vite";
import { shop, type Checkout } from "../tests/checkout/cases.ts";
import { developmentCases } from "../tests/checkout/catalog.ts";
import { baseline, check, type FieldCounts, type Sample } from "../tests/checkout/check.ts";
import type * as Probe from "../tests/checkout/probe.ts";

declare global {
  interface Window {
    KGCheckout: typeof Probe;
    KGFrameworks: typeof import("../tests/checkout/frameworks.ts");
    sample: ReturnType<typeof Probe.probe>;
  }
}

const engines = { chromium, firefox, webkit };
const args = process.argv.slice(2);
const validation = args[0] === "--validation";
if (validation) args.shift();
const [engine = "all", filter = ""] = args;
if (args.length > (validation ? 1 : 2) || !(engine === "all" || Object.hasOwn(engines, engine)))
  throw new Error("Usage: pnpm test:checkouts [all|chromium|firefox|webkit] [case substring]");
const groups = new Map<Checkout, string>();
if (validation) {
  const { validationGroups } = await import("../tests/checkout/validation.ts");
  for (const [group, fixtures] of Object.entries(validationGroups))
    for (const fixture of fixtures) groups.set(fixture, group);
}
const cases = validation ? [...groups.keys()] : developmentCases.filter((c) => c.id.includes(filter));
if (!cases.length) throw new Error("No matching checkout cases");

async function bundleEntry(entry: string, name: string) {
  const built = await build({
    configFile: false,
    logLevel: "error",
    define: { "process.env.NODE_ENV": JSON.stringify("production") },
    build: { lib: { entry: "tests/checkout/" + entry + ".ts", name, formats: ["iife"] }, write: false },
  });
  const bundle = Array.isArray(built) ? built[0] : built;
  if (!bundle || !("output" in bundle) || bundle.output.length !== 1)
    throw new Error("Expected a single bundle for " + entry);
  return bundle.output[0].code;
}
const source = await bundleEntry("probe", "KGCheckout");
const frameworks = cases.some((c) => c.framework) ? await bundleEntry("frameworks", "KGFrameworks") : "";

async function run(browser: Browser, fixture: Checkout, counts?: FieldCounts) {
  const page = await browser.newPage({ serviceWorkers: "block", viewport: { width: 1440, height: 960 } });
  try {
    page.setDefaultTimeout(5000);
    const unexpected: string[] = [];
    page.on("pageerror", (error) => unexpected.push(error.message));
    await page.route("**/*", async (route) => {
      const url = route.request().url();
      const doc = fixture.documents.find((d) => d.url === url);
      if (!doc || route.request().resourceType() !== "document" || route.request().method() !== "GET") {
        unexpected.push("Unexpected request: " + url);
        await route.abort();
        return;
      }
      await route.fulfill({
        contentType: "text/html; charset=utf-8",
        body: "<!doctype html><meta charset=utf-8><body>" + doc.html,
      });
    });
    await page.goto(shop);
    if (fixture.framework) {
      await page.addScriptTag({ content: frameworks });
      await page.evaluate((scenario) => window.KGFrameworks.mount(scenario), fixture.framework);
    }
    const frames = page.frames();
    if (frames.length !== fixture.documents.length) throw new Error("Missing or unexpected frame");
    const samples: Sample[] = [];
    for (const { url } of fixture.documents) {
      const frame = frames.find((f) => f.url() === url);
      if (!frame) throw new Error("Missing frame: " + url);
      await frame.addScriptTag({ content: source });
      const snapshot = await frame.evaluate(() => {
        window.sample = window.KGCheckout.probe();
        return { report: window.sample.report, before: window.sample.before, decisions: window.sample.decisions };
      });
      samples.push({
        url: frame.url(),
        ...snapshot,
        fill: (group, data) => frame.evaluate(({ group, data }) => window.sample.fill(group, data), { group, data }),
        finish: () =>
          frame.evaluate(async (settle) => {
            // Observe framework rerenders and deferred page handlers before scoring the fill.
            if (settle)
              await new Promise<void>((resolve) => requestAnimationFrame(() => requestAnimationFrame(() => resolve())));
            return window.sample.finish();
          }, !!fixture.browserOnly),
      });
    }
    const result = await check(
      fixture,
      samples,
      (reports) => page.evaluate((r) => window.KGCheckout.resolveCardPlan(r), reports),
      counts,
    );
    if (unexpected.length) throw new Error(unexpected.join(", "));
    if (fixture.framework && result === "PASS" && !(await page.evaluate(() => window.KGFrameworks.committed())))
      return "PARTIAL: framework state";
    return result;
  } finally {
    await page.close();
  }
}

function fieldCounts(): FieldCounts {
  return { correct: 0, missed: 0, wrongFormat: 0, diagnostics: { refusals: {}, errors: {} } };
}

const folder = join(import.meta.dirname, "../../build/checkout-tests");
await mkdir(folder, { recursive: true });
for (const [name, type] of Object.entries(engines)) {
  if (engine !== "all" && engine !== name) continue;
  const browser = await type.launch();
  const results = [];
  const development = fieldCounts();
  const totals: Record<string, number> = {};
  const byGroup: Record<string, { outcomes: Record<string, number>; fields: FieldCounts }> = {};
  try {
    for (const fixture of cases) {
      const expected = baseline(fixture);
      const group = groups.get(fixture);
      const summary = group ? (byGroup[group] ??= { outcomes: {}, fields: fieldCounts() }) : undefined;
      const verdict = await run(browser, fixture, fixture.stale ? undefined : (summary?.fields ?? development)).catch(
        (e: unknown) => "HARNESS_ERROR: " + String(e),
      );
      if (summary) {
        // The holdout measures coverage without giving individual examples to rule authors.
        // Never accept unexpected writes, submissions, policy failures or broken fixtures.
        const outcome = verdict.split(":")[0]!;
        if (
          verdict !== expected &&
          (expected !== "PASS" || fixture.refuse || !["NO_DETECTION", "PARTIAL", "WRONG_FORMAT"].includes(outcome))
        ) {
          process.exitCode = 1;
          console.error(name, fixture.id, verdict);
        }
        totals[outcome] = (totals[outcome] ?? 0) + 1;
        const key = fixture.refuse === "negative" && verdict === "PASS" ? "CORRECT_REJECTION" : outcome;
        summary.outcomes[key] = (summary.outcomes[key] ?? 0) + 1;
        continue;
      }
      if (verdict !== expected) process.exitCode = 1;
      if ((verdict !== "PASS" && verdict !== "POLICY_BLOCKED") || verdict !== expected)
        console.log(name, fixture.id, verdict, verdict === expected ? "(known)" : "expected " + expected);
      results.push({ id: fixture.id, verdict, expected });
    }
    if (validation) {
      const file = join(folder, name + "-validation.json");
      await writeFile(
        file,
        JSON.stringify({ browser: name, version: browser.version(), count: cases.length, totals, byGroup }, null, 2) +
          "\n",
      );
      console.log(name, "validation", JSON.stringify(byGroup, null, 2), file);
      continue;
    }
    const file = join(folder, name + (filter ? "-subset" : "") + ".json");
    await writeFile(
      file,
      JSON.stringify({ browser: name, version: browser.version(), results, fields: development }, null, 2) + "\n",
    );
    const passed = results.filter((r) => r.verdict === "PASS").length;
    const blocked = results.filter((r) => r.verdict === "POLICY_BLOCKED").length;
    const gaps = results.filter(
      (r) => r.verdict === r.expected && !["PASS", "POLICY_BLOCKED"].includes(r.verdict),
    ).length;
    const changed = results.filter((r) => r.verdict !== r.expected).length;
    console.log(
      `${name}: ${results.length} cases, ${passed} passed, ${blocked} blocked by policy, ${gaps} known gaps, ${changed} changes. ${file}`,
    );
  } finally {
    await browser.close();
  }
}
