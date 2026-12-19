// Run after pnpm build. The two sibling inputs run on the same site, embedded
// through two other sites. The pages are served entirely from fixtures.
import assert from "node:assert/strict";
import { access } from "node:fs/promises";
import path from "node:path";
import { type BrowserContext, chromium, expect } from "@playwright/test";
import type { OptionsArea } from "../src/lib/options/store";

declare const chrome: { storage: { local: OptionsArea } };

const extension = path.join(import.meta.dirname, "../.output/chrome-mv3");
try {
  await access(path.join(extension, "manifest.json"));
} catch {
  throw new Error("Missing .output/chrome-mv3/manifest.json. Run `pnpm build` first.");
}

// Isolate each setting. Reusing Chromium after the typing check can blur
// the first input in the next fixture, even in a new tab.
for (const role of ["username", "cc-number"] as const) {
  const context = await chromium.launchPersistentContext("", {
    channel: "chromium",
    args: [`--disable-extensions-except=${extension}`, `--load-extension=${extension}`],
  });
  try {
    await checkFrames(context, role);
  } finally {
    await context.close();
  }
}

async function checkFrames(context: BrowserContext, role: "username" | "cc-number") {
  context.setDefaultTimeout(5000);
  const worker = context.serviceWorkers()[0] ?? (await context.waitForEvent("serviceworker"));
  const page = context.pages()[0]!;
  const fixtures = new Map([
    ["https://shop.example.com/", '<iframe width="420" height="260" src="https://form.example.org/"></iframe>'],
    [
      "https://form.example.org/",
      '<iframe width="184" height="48" src="https://input.example.net/first"></iframe><iframe style="top:120px" width="184" height="48" src="https://input.example.net/second"></iframe>',
    ],
    ["https://input.example.net/first", '<input autocomplete="username">'],
    ["https://input.example.net/second", `<input autocomplete="${role}" style="text-align:right">`],
  ]);
  await context.route("https://**/*", (route) => {
    const body = fixtures.get(route.request().url());
    if (!body) return route.abort();
    return route.fulfill({
      contentType: "text/html",
      body: `<!doctype html><style>body{margin:0}iframe{position:absolute;top:40px;left:160px;border:0}input{box-sizing:border-box;width:100%;height:48px}</style>${body}`,
    });
  });
  const form = page.frameLocator("iframe");
  const first = form.frameLocator("iframe").first().locator("input");
  const second = form.frameLocator("iframe").last().locator("input");

  // Playwright's zero-delay click sends all three events concurrently. Chromium
  // can then blur a sibling in a different process even with a plain iframe.
  // Keep the events ordered, without sleeps or a compensating focus call.
  async function click(x: number, y: number) {
    await page.mouse.move(x, y);
    await page.mouse.down();
    await page.mouse.up();
  }
  async function iconAt(x: number, y: number, timeout?: number) {
    // Hit testing in the DOM can see the new icon before Chromium paints it above the child frame.
    await page.waitForFunction(
      ({ x, y }) => document.elementFromPoint(x, y)?.localName === "div",
      { x, y },
      { timeout },
    );
    await page.evaluate(
      () => new Promise<void>((resolve) => requestAnimationFrame(() => requestAnimationFrame(() => resolve()))),
    );
  }

  async function openAt(x: number, y: number) {
    await iconAt(x, y);
    const opened = page.waitForEvent("framenavigated", (frame) => frame.url().endsWith("/inline-menu.html"));
    await click(x, y);
    const menu = await opened;
    assert.equal(menu.parentFrame(), page.mainFrame());
    const popup = await menu.frameElement();
    await popup.waitForElementState("visible");
    const box = await popup.boundingBox();
    assert(box);
    return {
      box,
      closeAt: async (x: number, y: number) => {
        const closed = page.waitForEvent("framedetached", (frame) => frame === menu);
        await click(x, y);
        await closed;
      },
    };
  }

  // Cover both a new install and the icon-only setting retained on upgrade.
  const autoShowInlineMenu = role === "username";
  await worker.evaluate(async (enabled) => {
    await chrome.storage.local.set({ options: { version: 1, autoShowInlineMenu: enabled } });
  }, autoShowInlineMenu);
  // A document_idle ancestor can miss the first probe. A top-level icon proves
  // the whole path is ready. Retry only setup, never a measured transfer.
  await expect(async () => {
    await page.goto("https://shop.example.com/");
    await first.click();
    await iconAt(486, 104, 1000);
  }).toPass({ timeout: 5000 });

  for (let i = 0; i < 12; i++) {
    await click(410, 184);
    const { box, closeAt } = await openAt(338, 184);
    assert(Math.abs(box.x + box.width - 504) <= 1, "menu should align with the second input's right edge");
    await closeAt(410, 104);
    await iconAt(486, 104);
    assert(await first.evaluate((field) => document.hasFocus() && document.activeElement === field));
    assert.equal(await second.evaluate(() => document.hasFocus()), false);
  }
  console.log(`12 sibling frame focus transfers passed for ${role}`);

  // A new extension renderer created after focus can make Chromium redirect
  // the second keystroke to the top page. Exercise the real embedded menu,
  // even with no desktop connected, and never compensate by refocusing.
  await openAt(486, 104);
  await page.keyboard.type("abc");
  await expect(first).toHaveValue("abc");
  // The menu covers the next click target until its renderer closes.
  const closed = page.waitForEvent("framedetached", (frame) => frame.url().endsWith("/inline-menu.html"));
  await page.keyboard.press("Escape");
  await closed;
  await iconAt(486, 104);
  console.log(`Nested username kept focus through typing (automatic: ${autoShowInlineMenu})`);
  if (role !== "cc-number") return;

  // Keep the same nested payment field focused while its outer frame changes.
  // Coordinates here are in the top viewport, relative to the frame's top-left.
  const outer = page.locator("iframe");
  await click(410, 184);
  await iconAt(338, 184);
  for (const [transform, left, x, y, right, bottom] of [
    ["scale(0.75)", 160, 296, 148, 418, 166],
    ["rotate(90deg)", 640, 496, 218, 520, 384],
  ] as const) {
    await outer.evaluate(
      (el, { transform, left }) => {
        el.style.transformOrigin = "0 0";
        el.style.left = left + "px";
        el.style.transform = transform;
      },
      { transform, left },
    );
    const { box, closeAt } = await openAt(x, y);
    assert(
      Math.abs(box.x + box.width - right) <= 1 && Math.abs(box.y - bottom - 4) <= 1,
      `misplaced menu for ${transform}: ${JSON.stringify(box)}`,
    );
    await closeAt(x, y);
    console.log(`Nested card field passed for ${transform}`);
  }
}
