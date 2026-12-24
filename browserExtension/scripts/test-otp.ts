// Local fixtures only. Intercept every request, including both pages of a navigation.
import { mkdir, writeFile } from "node:fs/promises";
import { chromium, firefox, webkit, type Browser } from "@playwright/test";
import { build } from "vite";
import { otpCases, sameDocument, type OtpCase } from "../tests/otp/cases.ts";
import type * as Probe from "../tests/otp/probe.ts";

declare global {
  interface Window {
    KGOtp: typeof Probe;
  }
}

const [engine = "all", filter = "", ...extra] = process.argv.slice(2);
const engines = { chromium, firefox, webkit, chrome: chromium };
if (extra.length || !(engine === "all" || Object.hasOwn(engines, engine)))
  throw new Error("Usage: pnpm test:otp [all|chromium|chrome|firefox|webkit] [case substring]");
const cases = otpCases.filter((c) => c.id.includes(filter));
if (!cases.length || new Set(cases.map((c) => c.id)).size !== cases.length)
  throw new Error("Missing or duplicate OTP cases");
const built = await build({
  configFile: false,
  logLevel: "error",
  build: {
    lib: { entry: "tests/otp/probe.ts", name: "KGOtp", formats: ["iife"] },
    write: false,
  },
});
const bundle = Array.isArray(built) ? built[0] : built;
if (!bundle || !("output" in bundle) || bundle.output.length !== 1) throw new Error("Expected one OTP bundle");
const source = bundle.output[0].code;
const login = "https://signin.test/login";
const verify = "https://signin.test/verify";

async function run(browser: Browser, fixture: OtpCase) {
  const page = await browser.newPage({ serviceWorkers: "block" });
  try {
    page.setDefaultTimeout(5000);
    const errors: string[] = [];
    page.on("pageerror", (error) => errors.push(error.message));
    await page.route("**/*", async (route) => {
      const request = route.request();
      const url = request.url();
      if (![login, verify].includes(url) || request.method() !== "GET" || request.resourceType() !== "document") {
        errors.push("Unexpected request " + url);
        return route.abort();
      }
      const html =
        url === login ? '<form><input type="password" autocomplete="current-password"></form>' : fixture.html;
      await route.fulfill({
        contentType: "text/html; charset=utf-8",
        body: "<!doctype html><main>" + html + "</main>",
      });
    });
    await page.goto(login);
    await page.addScriptTag({ content: source });
    const attempt = await page.evaluate(() => window.KGOtp.password());
    if (!sameDocument(fixture.flow)) {
      await page.goto(verify);
      await page.addScriptTag({ content: source });
    }
    const sample = await page.evaluate(({ fixture, attempt }) => window.KGOtp.challenge(fixture, attempt), {
      fixture,
      attempt,
    });
    if (errors.length) throw new Error(errors.join(", "));
    return sample;
  } finally {
    await page.close();
  }
}

const folder = "../build/otp-tests";
await mkdir(folder, { recursive: true });
for (const [name, driver] of Object.entries(engines)) {
  if (engine === "all" ? name === "chrome" : name !== engine) continue;
  const browser = await driver.launch(name === "chrome" ? { channel: "chrome" } : {});
  try {
    const results = [];
    const totals: Record<string, number> = {};
    for (const fixture of cases) {
      const sample = await run(browser, fixture).catch((error: unknown) => ({
        verdict: "HARNESS_ERROR",
        error: String(error),
      }));
      const expected = { fill: "FILLED", manual: "MANUAL", reject: "REJECTED" }[fixture.expect];
      if (sample.verdict !== expected) {
        process.exitCode = 1;
        console.error(name, fixture.id, sample);
      }
      totals[sample.verdict] = (totals[sample.verdict] ?? 0) + 1;
      results.push({ id: fixture.id, expected, ...sample });
    }
    const file = folder + "/" + name + (filter ? "-subset" : "") + ".json";
    await writeFile(
      file,
      JSON.stringify({ browser: name, version: browser.version(), totals, results }, null, 2) + "\n",
    );
    console.log(name, totals, file);
  } finally {
    await browser.close();
  }
}
