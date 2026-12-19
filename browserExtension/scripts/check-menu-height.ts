// Run after pnpm build. The inline menu asks for one height for a list of
// fixed height, whatever its rows: a page that measures the menu learns
// nothing of which usernames a filter kept. The menu runs on stubs of the
// extension's API, as for the screenshots: see ./screenshots/stub-api.js.
import assert from "node:assert/strict";
import { access, readFile } from "node:fs/promises";
import http from "node:http";
import type { AddressInfo } from "node:net";
import path from "node:path";
import { chromium } from "@playwright/test";

const extension = path.join(import.meta.dirname, "../.output/chrome-mv3");
const stubs = path.join(import.meta.dirname, "screenshots/stub-api.js");
try {
  await access(path.join(extension, "manifest.json"));
} catch {
  throw new Error("Missing .output/chrome-mv3/manifest.json. Run `pnpm build` first.");
}

const item = (index: number) => ({
  handle: `h${index}`,
  name: `Site ${index}`,
  username: `user${index}@mail.example`,
  account: "Personal",
  has_password: true,
  has_totp: false,
  reprompt: false,
  matched: true,
});

function view(rows: number, create: boolean, fixedHeight: boolean) {
  return {
    kind: "items",
    role: "username",
    host: "site.example",
    items: Array.from({ length: rows }, (_, index) => item(index)),
    last: null,
    truncated: false,
    filtered: rows < 10,
    totp: null,
    passkeys: [],
    icon: null,
    create,
    fixedHeight,
  };
}

// The menu's frame in a box that the stubs size, as the content script does its popover.
const HARNESS = `<!doctype html><script>window.EXTENSION_STUBS = ${JSON.stringify({ menu: { events: [{ kind: "bound" }, { kind: "shown" }] } })};</script>
<div id="box" style="width:360px"><iframe src="/inline-menu.html#stub=menu" style="display:block;width:100%;height:100%;border:0"></iframe></div>`;

const server = http.createServer((request, response) => {
  void (async () => {
    const { pathname } = new URL(request.url ?? "/", "http://localhost");
    try {
      const body = pathname === "/harness.html" ? HARNESS : await readFile(path.join(extension, pathname));
      const type = { ".html": "text/html", ".js": "text/javascript", ".css": "text/css" }[path.extname(pathname)];
      response.writeHead(200, type === undefined ? {} : { "content-type": type });
      response.end(body);
    } catch {
      response.writeHead(404);
      response.end();
    }
  })();
});
await new Promise<void>((resolve) => server.listen(0, "127.0.0.1", resolve));
const origin = `http://127.0.0.1:${(server.address() as AddressInfo).port}`;

const browser = await chromium.launch();
try {
  const context = await browser.newContext({ locale: "en-US" });
  await context.addInitScript({ path: stubs });

  /**
   * The heights the menu asks for on each of [views], sent one at a time once
   * the one before rendered and then two frames, in which its ResizeObserver
   * reports. Views after the first come from typing, as the background sends
   * them.
   */
  async function heights(views: { kind: string; items?: unknown[] }[]): Promise<number[][]> {
    const tab = await context.newPage();
    const errors: string[] = [];
    tab.on("pageerror", (error) => errors.push(error.message));
    try {
      await tab.goto(`${origin}/harness.html`);
      const menu = tab.frames().find((frame) => frame.url().includes("/inline-menu.html"));
      if (menu === undefined) throw new Error("No inline menu");
      await menu.waitForFunction(() => "emitStub" in window, undefined, { timeout: 10_000 });
      // Each `resize` the menu sent, as the stub keeps them.
      const asked = () => menu.evaluate(() => (window as unknown as { stubResizes?: number[] }).stubResizes ?? []);
      assert.deepEqual(await asked(), [], "no height before the first view");
      const result: number[][] = [];
      for (const [index, menuView] of views.entries()) {
        const before = (await asked()).length;
        const event = {
          kind: "view",
          view: menuView,
          ...(index > 0 && menuView.kind === "items" && { refiltered: true }),
        };
        // What shows once the view rendered: its rows and no placeholder, or the placeholder.
        const rows = menuView.items?.length ?? null;
        await menu.evaluate((event) => {
          (window as unknown as { emitStub: (event: object) => void }).emitStub(event);
        }, event);
        try {
          await menu.waitForFunction(
            (rows) =>
              (document.querySelector(".placeholder") !== null) === (rows === null) &&
              (rows === null || document.querySelectorAll("button.row[data-handle]").length === rows),
            rows,
            { timeout: 5_000 },
          );
        } catch (cause) {
          const shows = rows === null ? "the placeholder" : `${rows} rows`;
          throw new Error([`View ${index} didn't show ${shows}`, ...errors].join("\n"), { cause });
        }
        await menu.evaluate(async () => {
          for (let count = 0; count < 2; count++) await new Promise((resolve) => requestAnimationFrame(resolve));
          await new Promise((resolve) => setTimeout(resolve, 50));
        });
        result.push((await asked()).slice(before));
      }
      if (errors.length > 0) throw new Error(errors.join("\n"));
      return result;
    } finally {
      await tab.close();
    }
  }

  // Typing filters the rows; a refresh that finds none shows the placeholder.
  const sequence = (create: boolean, fixedHeight: boolean) => [
    view(10, create, fixedHeight),
    view(3, create, fixedHeight),
    view(1, create, fixedHeight),
    view(0, create, fixedHeight),
    { kind: "loading" },
    view(2, create, fixedHeight),
  ];
  for (const create of [false, true]) {
    // The first view asks for the height, and none after it.
    const fixed = await heights(sequence(create, true));
    console.log(`fixed, create: ${create}: ${JSON.stringify(fixed)}`);
    assert.deepEqual(
      fixed.map((asked) => asked.length),
      [1, 0, 0, 0, 0, 0],
      "the first view asks for a height, and no view after it",
    );
    // The same height for a first view that typing already filtered.
    const [empty] = await heights([view(0, create, true)]);
    assert.deepEqual(empty, fixed[0], "a first view asks for the same height whatever its rows");

    // Otherwise each view asks for a height of its own, the placeholder's too.
    const free = await heights(sequence(create, false));
    console.log(`free, create: ${create}: ${JSON.stringify(free)}`);
    assert.deepEqual(
      free.map((asked) => asked.length),
      [1, 1, 1, 1, 1, 1],
      "each view asks for its height",
    );
  }
  console.log("ok");
} finally {
  await browser.close();
  server.close();
}
