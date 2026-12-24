import { chromium, expect, firefox, webkit } from "@playwright/test";
import { readFile } from "node:fs/promises";
import { resolve, sep } from "node:path";
import { connect } from "node:net";

// Optional local test with the built page. Neither the host nor the relay sees real traffic.
const ui = process.env.KEYGUARD_TEST_RECEIVER_UI;
const engine = ui === "1" ? "chromium" : ui;
if (engine !== "chromium" && engine !== "firefox" && engine !== "webkit") throw new Error("Unknown receiver browser");
const port = Number(process.env.KEYGUARD_TEST_RELAY_PORT);
async function verificationCode(invitation: string) {
  const control = connect(Number(process.env.KEYGUARD_TEST_DRIVER_PORT), "127.0.0.1");
  control.setTimeout(15_000, () => control.destroy(new Error("Verification code timed out")));
  try {
    control.write(invitation + "\n");
    let input = "";
    for await (const chunk of control.setEncoding("utf8")) {
      input += chunk;
      const end = input.indexOf("\n");
      if (end !== -1) return input.slice(0, end).trim();
    }
    throw new Error("Driver disconnected before sending the verification code");
  } finally {
    control.destroy();
  }
}

const browser = await { chromium, firefox, webkit }[engine].launch();
try {
  const page = await browser.newPage();
  page.setDefaultTimeout(10_000);
  const root = resolve("dist");
  const errors: string[] = [];
  page.on("pageerror", (error) => errors.push(error.message));
  await page.route("**/*", async (route) => {
    const url = new URL(route.request().url());
    if (url.origin !== "https://keyguard.dev") return route.abort();
    const path = resolve(root, "." + url.pathname + (url.pathname.endsWith("/") ? "index.html" : ""));
    if (!path.startsWith(root + sep)) return route.abort();
    await route.fulfill({ path });
  });
  await page.routeWebSocket("**/*", (client) => {
    const socket = new WebSocket("ws://127.0.0.1:" + port + "/v1/ws");
    socket.binaryType = "arraybuffer";
    client.onMessage((data) => socket.send(typeof data === "string" ? data : Uint8Array.from(data)));
    socket.onmessage = ({ data }) => client.send(typeof data === "string" ? data : Buffer.from(data));
    client.onClose(() => socket.close());
    socket.onclose = () => void client.close();
  });
  await page.goto("https://keyguard.dev/receive/");
  await page.getByRole("button", { name: "Show QR code" }).click();
  const canvas = page.locator("#qr");
  await canvas.waitFor();
  const invitation = "png:" + (await canvas.screenshot()).toString("base64");
  await page.getByLabel("Six digits from the app").fill(await verificationCode(invitation));
  const scene = page.locator("#illustration [data-scene]:not(.hidden)");
  await expect(scene).toHaveAttribute("data-scene", "code");
  // The entire transfer can finish between two Playwright calls on loopback.
  const readings = await page.evaluateHandle(() => {
    const bar = document.querySelector("progress")!;
    const values: (number | null)[] = [];
    const observer = new MutationObserver(() => {
      if (!bar.closest("[hidden]")) values.push(bar.hasAttribute("value") ? bar.value : null);
    });
    observer.observe(bar.parentElement!, { attributes: true, subtree: true, attributeFilter: ["hidden", "value"] });
    const illustration = document.getElementById("illustration")!;
    const scenes: string[] = [];
    const artwork = new MutationObserver(() => {
      const active = illustration.querySelector<SVGGElement>("[data-scene]:not(.hidden)");
      if (active) scenes.push(active.dataset.scene!);
    });
    artwork.observe(illustration, { subtree: true, attributes: true, attributeFilter: ["class"] });
    return { values, scenes };
  });
  await page.getByRole("button", { name: "Verify code" }).click();
  await page.getByRole("button", { name: "Reveal" }).click();
  await expect(page.locator("[data-hero-keystream]")).toBeHidden();
  const { values: progress, scenes } = await readings.jsonValue();
  expect(scenes).toEqual(["confirm", "ready", "preparing", "receiving"]);
  expect(progress[0]).toBeNull();
  expect(progress.some((value) => value !== null && value > 0 && value < 100)).toBe(true);
  expect(progress.at(-1)).toBe(100);
  expect(await page.locator("progress").isHidden()).toBe(true);
  expect(await page.locator("progress").getAttribute("value")).toBeNull();
  expect(await page.locator("#values output").first().textContent()).toBe("alice");
  expect(await page.locator("#values .line").count()).toBe(2);
  const download = page.waitForEvent("download");
  await page.getByRole("button", { name: "Download" }).click();
  const saved = await download;
  expect(saved.suggestedFilename()).toBe("file.bin");
  const data = await readFile(await saved.path());
  expect(data.equals(Buffer.from(Uint8Array.from({ length: 72023 }, (_, i) => i)))).toBe(true);
  await page.getByRole("button", { name: "Clear now" }).click();
  await expect(page.getByRole("region", { name: "How it works" })).toBeVisible();
  await expect(page.locator("#illustration")).toBeHidden();
  await expect(page.locator("[data-hero-keystream]")).toBeVisible();
  expect(await page.locator("#values").textContent()).toBe("");
  expect(await page.evaluate(() => [localStorage.length, sessionStorage.length])).toEqual([0, 0]);
  expect(errors).toEqual([]);
} finally {
  await browser.close();
}
