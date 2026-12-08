// Drive the standalone demo through the same buttons and profile switch as the user.
import { readFileSync } from "node:fs";
import { runInNewContext } from "node:vm";
import { type HTMLButtonElement, Window } from "happy-dom";
import { afterEach, beforeEach, expect, it } from "vitest";

const html = readFileSync(new URL("../protocol/browser-run-demo.html", import.meta.url), "utf8");
let page: Window;

beforeEach(() => {
  page = new Window();
  page.document.documentElement.innerHTML = html;
  const script = page.document.querySelector("script")!;
  runInNewContext(script.textContent!, { document: page.document });
});

afterEach(() => page.close());

function click(action: string) {
  const button = page.document.querySelector<HTMLButtonElement>(`button[data-do="${action}"]`);
  expect(button?.disabled, action).toBe(false);
  button!.click();
}

function switchProfile(name: string) {
  const select = page.document.querySelector("select")!;
  select.value = name;
  select.dispatchEvent(new page.Event("change"));
}

function desktopCredentials() {
  return Array.from(page.document.querySelectorAll("#rows tr"))
    .slice(2)
    .map((row) => row.lastElementChild?.textContent);
}

it("queues confirmation while another profile is waiting for a fill", () => {
  click("approve");
  click("copy");
  switchProfile("original");
  click("fill");
  switchProfile("copy");
  click("confirm");
  expect(page.document.querySelector("#desktop")?.textContent).toContain("Fill this login?");
  click("deny");
  expect(page.document.querySelector("#desktop")?.textContent).toContain("Confirm a browser");
  click("approve");
  switchProfile("original");
  expect(desktopCredentials()).toEqual(["Held", "Registered"]);
  expect(page.document.querySelector("#browser")?.textContent).toContain("Confirm this browser");
});

it("pairs a revoked profile independently after the copy has paired again", () => {
  click("approve");
  click("copy");
  click("revoke");
  click("pair");
  click("approve");
  switchProfile("original");
  expect(desktopCredentials()).toEqual(["Absent", "Absent"]);
  click("pair");
  click("approve");
  switchProfile("copy");
  click("fill");
});

it("revokes the first pairing when two queued requests pair the same key", () => {
  click("approve");
  click("copy");
  click("revoke");
  click("pair");
  switchProfile("original");
  click("pair");
  click("approve");
  click("approve");
  click("fill");
  switchProfile("copy");
  expect(desktopCredentials()).toEqual(["Absent", "Absent"]);
  expect(page.document.querySelector('button[data-do="confirm"]')).toBeNull();
  click("pair");
});
