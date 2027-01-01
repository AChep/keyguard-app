// Smoke-test the packaged pages with the screenshot fixtures. The extension APIs
// are simulated. Requests never leave the test browser and the QR has expired.
import assert from "node:assert/strict";
import { readFile } from "node:fs/promises";
import { join, matchesGlob } from "node:path";
import { chromium, firefox, webkit, type Browser } from "@playwright/test";
import type { ExtensionStatus } from "../src/lib/background/api.ts";

declare global {
  interface Window {
    emitPhone(message: unknown): void;
    emitStub(message: unknown): void;
    EXTENSION_STUBS: { phoneWithoutDesktop: { options: { webSocket: boolean; passkeys: boolean } } };
    phoneRequests?: unknown[];
  }
}

const origin = "https://extension.test";
const fixtures = await Promise.all(
  ["data.js", "stub-api.js"].map((name) => readFile(join(import.meta.dirname, "screenshots", name), "utf8")),
);
const init = fixtures.join("\n") + "\nglobalThis.browser = globalThis.chrome;";

const unpaired = { kind: "not_paired", webSocket: false } as const;
const code = { phase: "confirm", code: "123456", matched: false } as const;
/** Without a working connection: those that offer the phone, then those that don't. */
const withPhone: ExtensionStatus[] = [
  { kind: "connector_missing" },
  { kind: "app_unavailable" },
  { kind: "websocket_unavailable" },
  { kind: "integration_disabled" },
  { kind: "update_required" },
  { kind: "extension_update_required" },
  { kind: "app_update_required" },
  { kind: "too_many_sessions" },
  { kind: "protocol_error" },
  { kind: "protocol_error", reason: "storage" },
  { kind: "protocol_error", reason: "handshake" },
  { ...unpaired, pairing: { phase: "idle" } },
  { ...unpaired, pairing: { phase: "idle" }, webSocket: true },
  { ...unpaired, pairing: { phase: "failed", error: "vault_locked" } },
  { ...unpaired, pairing: { phase: "failed", error: "pairing_rejected" } },
];
const withoutPhone: ExtensionStatus[] = [
  { kind: "wasm_unavailable" },
  { kind: "protocol_error", reason: "crypto" },
  { kind: "protocol_error", reason: "private_browsing" },
  { kind: "unverified_host" },
  { kind: "identity_recovery", damage: "pin" },
  { kind: "identity_recovery", damage: "pin", otherTransport: "websocket" },
  { kind: "identity_conflict" },
  { kind: "pinned_key_mismatch" },
  { kind: "pinned_key_mismatch", provisional: true },
  { ...unpaired, pairing: { phase: "idle" }, signed: true, upgrading: true },
  { kind: "unconfirmed", confirmation: { phase: "idle" } },
];
const locked: ExtensionStatus = { kind: "locked", unlocking: false };
/** The app waits for the user's answer. */
const asking: ExtensionStatus[] = [
  { ...unpaired, pairing: { phase: "starting" } },
  { ...unpaired, pairing: code },
  { kind: "unconfirmed", confirmation: { phase: "starting" } },
  { kind: "unconfirmed", confirmation: code },
];
const loading: ExtensionStatus[] = [{ kind: "starting" }, { kind: "connecting" }];

async function check(browser: Browser, build: string) {
  const root = join(import.meta.dirname, "../.output", build);
  const manifest = JSON.parse(await readFile(join(root, "manifest.json"), "utf8"));
  const csp: string = manifest.content_security_policy.extension_pages;
  const background = await readFile(
    join(root, manifest.background.service_worker ?? manifest.background.scripts[0]),
    "utf8",
  );
  assert(background.includes("wss://relay.keyguard.dev"), "Missing the phone relay in " + build);
  const connect = csp
    .split(";")
    .map((d) => d.trim())
    .find((d) => d.startsWith("connect-src "));
  assert.deepEqual(
    connect?.split(/\s+/).slice(1).sort(),
    ["'self'", "ws://127.0.0.1:" + (build.endsWith("-dev") ? "27585" : "27584"), "wss://relay.keyguard.dev"].sort(),
  );
  for (const entry of manifest.web_accessible_resources) {
    assert(
      !entry.resources.some((resource: string) => matchesGlob("phone.html", resource)),
      "The setup tab must be private to the extension",
    );
  }
  const page = await browser.newPage({ serviceWorkers: "block", viewport: { width: 600, height: 480 } });
  page.setDefaultTimeout(5000);
  const errors: string[] = [];
  page.on("pageerror", (error) => errors.push(error.message));
  page.on("console", (message) => {
    if (message.type() === "error") errors.push(message.text());
  });
  await page.route("**/*", async (route) => {
    const url = new URL(route.request().url());
    if (url.origin !== origin) return route.abort();
    return route.fulfill({ path: join(root, url.pathname), headers: { "Content-Security-Policy": csp } });
  });
  const messages = await readFile(join(root, "_locales/en/messages.json"), "utf8");
  await page.addInitScript({ content: "window.EXTENSION_MESSAGES = " + messages + ";\n" + init });
  const button = (name: string) => page.getByRole("button", { name, exact: true });
  /** Shows each of [statuses] in turn: what the popup offers, and whether its picker keeps the focus. */
  const show = (statuses: ExtensionStatus[]) =>
    page.evaluate(async (statuses) => {
      const select = document.querySelector("select");
      const popups = [];
      for (const status of statuses) {
        window.emitStub({ kind: "status", status });
        // The stub emits on a timer too, and the popup updates before the next one.
        await new Promise((resolve) => setTimeout(resolve));
        popups.push({
          status,
          phone: [...document.querySelectorAll("button")].some((el) => el.textContent?.includes("Use phone")),
          connection: document.querySelector("select") !== null,
          focused: document.activeElement === select,
        });
      }
      return popups;
    }, statuses);
  try {
    await page.goto(origin + "/popup.html#stub=phoneUnpaired");
    const connection = page.getByRole("combobox", { name: "Connection" });
    const safari = build.startsWith("safari");
    await button("Pair").waitFor();
    await connection.waitFor({ state: safari ? "detached" : "visible" });
    await button("Use phone").click();
    assert.deepEqual(await page.evaluate(() => window.phoneRequests), ["start"]);

    // The phone can't fill in a private window.
    await page.goto(origin + "/popup.html?private#stub=phonePrivate");
    await button("Retry").waitFor();
    await connection.waitFor({ state: safari ? "detached" : "visible" });
    assert.equal(await button("Use phone").count(), 0);

    await page.goto(origin + "/popup.html?offline#stub=phoneWithoutDesktop");
    await button("Use phone").click();
    await button("Show QR code").click();
    assert.deepEqual(await page.evaluate(() => window.phoneRequests), ["start"]);

    // The phone stands in for a desktop app that the browser can't use, but leads around no warning.
    const popups = await show([...withPhone, ...withoutPhone, locked, ...asking, ...loading]);
    assert.deepEqual(
      popups.filter((popup) => popup.phone).map((popup) => popup.status),
      withPhone,
    );

    if (!safari) {
      // With desktop offline, the connection can be changed.
      await page.clock.install();
      await page.goto(origin + "/popup.html#stub=phoneWithoutDesktop");
      await button("Retry").waitFor();
      assert.equal(await connection.inputValue(), "websocket");
      await connection.selectOption("native");
      await page.waitForFunction(() => !window.EXTENSION_STUBS.phoneWithoutDesktop.options.webSocket);
      assert.equal(await page.evaluate(() => window.EXTENSION_STUBS.phoneWithoutDesktop.options.passkeys), false);
      for (const [kind, name] of [
        ["app_unavailable", "Can’t connect to Keyguard"],
        ["connector_missing", "Connector not installed"],
      ] as const) {
        await show([{ kind }]);
        await page.getByRole("heading", { name }).waitFor();
        await button("Retry").waitFor();
        await button("Use phone").waitFor();
        assert.equal(await connection.inputValue(), "native");
      }
      await connection.selectOption("websocket");
      await page.waitForFunction(() => window.EXTENSION_STUBS.phoneWithoutDesktop.options.webSocket);

      const resumed = (statuses: ExtensionStatus[]) => show(statuses.flatMap((status) => [status, ...loading]));
      // Every status but a working connection keeps the choice, unless the app is asking the user.
      // The same element throughout: a replaced one loses the focus, and closes its menu.
      await connection.focus();
      const kept = await resumed([...withPhone, ...withoutPhone]);
      assert.deepEqual(
        kept.filter((popup) => !popup.focused),
        [],
      );
      // Nor does it flash as the connection resumes.
      const hidden = await resumed([locked, ...asking]);
      assert.deepEqual(
        hidden.filter((popup) => popup.connection),
        [],
      );
      // A connection that hangs offers it too.
      await page.clock.fastForward(1000);
      await connection.waitFor();
    }

    await page.goto(origin + "/phone.html#stub=phoneScan");
    await page.evaluate(async () => {
      const response = await fetch("/keyguard_crypto.wasm");
      await WebAssembly.compile(await response.arrayBuffer());
    });
    await page.locator("canvas").waitFor();
    assert(
      await page
        .locator("canvas")
        .evaluate((el) => el instanceof HTMLCanvasElement && el.width === el.height && el.width > 0),
    );
    await page.evaluate(() => window.emitPhone({ stage: "code", seconds: 88 }));
    const field = page.getByRole("textbox");
    await field.fill("012 345");
    assert.equal(await page.evaluate(() => window.phoneRequests), undefined);
    await field.press("Enter");
    assert.deepEqual(await page.evaluate(() => window.phoneRequests), ["012345"]);
    assert.equal(await field.inputValue(), "");

    await page.goto(origin + "/popup.html#stub=phonePopup");
    await button("Fill from phone").click();
    assert.deepEqual(await page.evaluate(() => window.phoneRequests), [{ fill: 1, origin: "https://driftmail.io" }]);
    await page.evaluate(() => window.emitPhone({ stage: "pending", seconds: 45, deadline: "review" }));
    await page.getByText("Review within", { exact: false }).waitFor();
    await button("End access").click();
    assert.equal(await page.evaluate(() => window.phoneRequests?.at(-1)), "end");
    await page.goto(origin + "/inline-menu.html#stub=phoneMenu");
    await page.getByRole("menuitem", { name: "Fill from phone" }).waitFor();
    await page.goto(origin + "/menu-details.html#stub=phoneCard");
    await page.getByText("https://pinewick.app").waitFor();
    await button("Fill from phone").waitFor();
    assert.deepEqual(errors, []);
    console.log("Passed", build);
  } catch (error) {
    throw new Error(build + ": " + errors.join(", "), { cause: error });
  } finally {
    await page.close();
  }
}

for (const [target, engine] of Object.entries({ chrome: chromium, firefox, safari: webkit })) {
  const browser = await engine.launch();
  try {
    for (const suffix of ["", "-dev"]) await check(browser, target + "-mv3" + suffix);
  } finally {
    await browser.close();
  }
}
