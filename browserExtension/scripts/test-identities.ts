// Browser regressions for identity autofill. All documents and answers are local fixtures.
import assert from "node:assert/strict";
import { chromium, firefox, webkit, type Browser } from "@playwright/test";
import { build } from "vite";
import { examples } from "../tests/identity/examples.ts";
import type * as Probe from "../tests/identity/probe.ts";

declare global {
  interface Window {
    KGIdentity: typeof Probe;
  }
}

const engines = { chromium, firefox, webkit };
const [engine = "all"] = process.argv.slice(2);
if (engine !== "all" && !Object.hasOwn(engines, engine))
  throw new Error("Usage: pnpm test:identities [all|chromium|firefox|webkit]");
const result = await build({
  configFile: false,
  logLevel: "error",
  build: {
    lib: { entry: "tests/identity/probe.ts", name: "KGIdentity", formats: ["iife"] },
    write: false,
  },
});
const bundle = Array.isArray(result) ? result[0] : result;
if (!bundle || !("output" in bundle) || bundle.output.length !== 1) throw new Error("Expected one identity bundle");
const source = bundle.output[0].code;
const url = "https://shop.test/form";

async function run(browser: Browser) {
  const page = await browser.newPage({ serviceWorkers: "block" });
  const errors: string[] = [];
  page.on("pageerror", (error) => errors.push(error.message));
  await page.route("**/*", (route) =>
    route.request().url() === url && route.request().method() === "GET"
      ? route.fulfill({ contentType: "text/html", body: "<!doctype html><body></body>" })
      : route.abort(),
  );
  await page.goto(url);
  await page.addScriptTag({ content: source });
  for (const { source, html, fields } of examples) {
    const roles = Object.keys(fields);
    const values = Object.fromEntries(Object.entries(fields).map(([role, [, value]]) => [role, value]));
    const expected = Object.fromEntries(Object.values(fields));
    const actual = await page.evaluate(
      async ({ html, values }) => {
        document.body.innerHTML = html;
        const api = window.KGIdentity;
        const groups = api.groups().map((group) => Object.keys(group.fields));
        const result = groups.length ? await api.fill(0, values) : null;
        const controls = document.querySelectorAll<HTMLInputElement | HTMLSelectElement | HTMLTextAreaElement>(
          "input,select,textarea",
        );
        const filled = Object.fromEntries(
          Array.from(controls)
            .filter((el) =>
              el instanceof HTMLInputElement && (el.type === "checkbox" || el.type === "radio") ? el.checked : el.value,
            )
            .map((el) => [el.id, el.value]),
        );
        return { groups, result, filled };
      },
      { html, values },
    );
    assert.deepEqual(
      actual,
      { groups: roles.length ? [roles] : [], result: roles.length ? { ok: true } : null, filled: expected },
      source,
    );
  }
  const localized = await page.evaluate(async () => {
    document.documentElement.lang = "de";
    document.body.innerHTML = `<form>
      <input name="city" value="Typed">
      <input name="zip">
      <select autocomplete="address-level1"><option value=""></option><option value="42">California</option></select>
      <select autocomplete="country"><option value=""></option><option value="1">Vereinigte Staaten</option></select>
    </form>`;
    const result = await window.KGIdentity.fill(0, {
      country: "United States",
      "address-level1": "CA",
      "postal-code": "90210",
    });
    document.documentElement.removeAttribute("lang");
    return {
      ok: result.ok,
      values: Array.from(
        document.querySelectorAll<HTMLInputElement | HTMLSelectElement>("input,select"),
        (el) => el.value,
      ),
    };
  });
  assert.deepEqual(localized, { ok: true, values: ["Typed", "90210", "42", "1"] });
  const address = (mode: string) =>
    `<fieldset><input autocomplete="${mode} name"><textarea autocomplete="${mode} street-address"></textarea><input autocomplete="${mode} postal-code"><input autocomplete="${mode} tel" value="typed"></fieldset>`;
  for (const modes of [
    ["shipping", "billing"],
    ["billing", "shipping"],
  ]) {
    const states = await page.evaluate(
      async (html) => {
        document.body.innerHTML = html;
        let submitted = false;
        document.querySelector("form")!.onsubmit = (e) => {
          e.preventDefault();
          submitted = true;
        };
        const fields = () =>
          Array.from(document.querySelectorAll("input,textarea"), (el) => (el as HTMLInputElement).value);
        const api = window.KGIdentity;
        const groups = api.groups();
        const first = await api.fill(
          groups.findIndex((g) => g.mode === "shipping"),
          { name: "Home", "street-address": "Street\nUnit", "postal-code": "01234" },
        );
        const after = fields();
        const next = await api.fill(
          api.groups().findIndex((g) => g.mode === "billing"),
          { name: "Work", "street-address": "Office", "postal-code": "56789" },
        );
        return { first, next, after, final: fields(), submitted };
      },
      `<form><input autocomplete="email" value="shared">${modes.map(address).join("")}<input autocomplete="cc-number"><input autocomplete="one-time-code"><button>Order</button></form>`,
    );
    const expected = (both: boolean) => [
      "shared",
      ...modes.flatMap((mode) =>
        mode === "shipping"
          ? ["Home", "Street\nUnit", "01234", "typed"]
          : both
            ? ["Work", "Office", "56789", "typed"]
            : ["", "", "", "typed"],
      ),
      "",
      "",
    ];
    assert.deepEqual(states, {
      first: { ok: true },
      next: { ok: true },
      after: expected(false),
      final: expected(true),
      submitted: false,
    });
  }
  const sections = await page.evaluate(async () => {
    const api = window.KGIdentity;
    const street = '<input autocomplete="address-line1"><input autocomplete="address-level2">';
    const values = { "address-line1": "Main Street", "address-level2": "Halifax" };
    const fields = () => Array.from(document.querySelectorAll("input"), (input) => input.value);
    document.body.innerHTML = `<form><section id="shipping">${street}</section>
      <div id="billing"><input autocomplete="postal-code"><input autocomplete="country"></div></form>`;
    const modes = api.groups().map((group) => group.mode);
    const shipping = await api.fill(0, values);
    const after = fields();
    document.body.innerHTML = `<section aria-label="Shipping"><fieldset><legend>Address</legend>${street}</fieldset></section>`;
    const changed = await api.fill(0, values, () =>
      document.querySelector("section")!.setAttribute("aria-label", "Gift recipient"),
    );
    return { modes, shipping, after, changed, remaining: fields() };
  });
  assert.deepEqual(sections, {
    modes: ["shipping", "billing"],
    shipping: { ok: true },
    after: ["Main Street", "Halifax", "", ""],
    changed: { ok: false, reason: "field_gone" },
    remaining: ["", ""],
  });
  for (const attr of ["aria-label", "class"]) {
    const outcome = await page.evaluate(async (attr) => {
      const api = window.KGIdentity;
      const shipping =
        '<label>Street<input autocomplete="address-line1"></label><label>City<input autocomplete="address-level2"></label>';
      const billing =
        '<label>ZIP<input autocomplete="postal-code"></label><label>State<input autocomplete="address-level1"></label>';
      document.body.innerHTML = `<form>
        <div ${attr}="shipping-address"><div>Shipping address</div>${shipping}</div>
        <div ${attr}="billing-address"><div>Billing address</div>${billing}</div>
        <div ${attr}="gift-recipient">${shipping}</div>
        <fieldset><legend>Emergency contact</legend>
          <label>Name<input name="name"></label><label>Email<input name="email"></label><label>Phone<input name="phone"></label>
        </fieldset></form>`;
      const groups = api.groups().map((g) => [g.mode, Object.keys(g.fields)]);
      const result = await api.fill(0, { "address-line1": "Main Street", "address-level2": "Halifax" });
      const changed = await api.fill(0, { "postal-code": "01234", "address-level1": "NS" }, () => {
        document.querySelectorAll("form > div")[1]!.setAttribute(attr, "gift-recipient");
      });
      return {
        groups,
        result,
        changed,
        fields: Array.from(document.querySelectorAll("input"), (field) => field.value),
      };
    }, attr);
    assert.deepEqual(
      outcome,
      {
        groups: [
          ["shipping", ["address-line1", "address-level2"]],
          ["billing", ["postal-code", "address-level1"]],
        ],
        result: { ok: true },
        changed: { ok: false, reason: "field_gone" },
        fields: ["Main Street", "Halifax", "", "", "", "", "", "", ""],
      },
      attr,
    );
  }
  const constrained = await page.evaluate(async () => {
    document.body.innerHTML =
      '<form><input autocomplete="name"><input autocomplete="address-line1" maxlength="4"><input autocomplete="postal-code" pattern="[0-9]{5}"><input autocomplete="country-name"></form>';
    const result = await window.KGIdentity.fill(0, {
      name: "Alex Example",
      "address-line1": "Long Street",
      "postal-code": "A1B2C3",
      "country-name": "Canada",
    });
    return { result, fields: Array.from(document.querySelectorAll("input"), (input) => input.value) };
  });
  assert.deepEqual(constrained, {
    result: { ok: false, reason: "identity_incomplete" },
    fields: ["Alex Example", "", "", "Canada"],
  });
  for (const corrupt of ["", "phone", "zip"]) {
    const masked = await page.evaluate(async (corrupt) => {
      document.body.innerHTML =
        '<form><input autocomplete="tel"><input autocomplete="postal-code"><input autocomplete="address-line1"></form>';
      const [phone, zip, street] = document.querySelectorAll("input");
      phone!.oninput = () => {
        phone!.value = corrupt === "phone" ? "555" : "(555) 123-4567";
      };
      zip!.oninput = () => {
        zip!.value = corrupt === "zip" ? "a1b-2c4" : "a1b-2c3";
      };
      zip!.onblur = () => {
        zip!.value = zip!.value.toUpperCase();
      };
      const result = await window.KGIdentity.fill(0, {
        tel: "5551234567",
        "postal-code": "a1b2c3",
        "address-line1": "Main Street",
      });
      return { ok: result.ok, street: street!.value };
    }, corrupt);
    assert.deepEqual(masked, { ok: !corrupt, street: corrupt ? "" : "Main Street" });
  }
  for (const change of [
    "replace",
    "navigation",
    "typed",
    "focus",
    "country",
    "cancel",
    "none",
    "duplicate",
    "shadow",
    "shadow-menu",
    "unselected",
    "relabel",
  ]) {
    const answer = await page.evaluate(async (change) => {
      document.body.innerHTML = "<div></div>";
      const root = change.startsWith("shadow")
        ? document.querySelector("div")!.attachShadow({ mode: "open" })
        : document.body;
      root.innerHTML =
        '<form><input id="zip" autocomplete="postal-code"><select autocomplete="address-level1"><option value="">Choose</option><option value="NS">Nova Scotia</option></select><select autocomplete="country"><option value="">Choose</option><option value="CA">Canada</option></select></form>';
      const country = root.querySelectorAll("select")[1]!;
      const region = root.querySelector("select")!;
      const zip = () => root.querySelector<HTMLInputElement>("#zip")!;
      const replace = () => zip().replaceWith(zip().cloneNode());
      if (change === "country") country.onchange = () => setTimeout(replace, 10);
      if (change === "relabel")
        country.onchange = () => country.replaceChildren(new Option("France", "CA", true, true));
      if (change === "focus")
        country.onfocus = () => {
          region.disabled = true;
        };
      if (change === "unselected") {
        country.options[0]!.remove();
        country.selectedIndex = -1;
      }
      if (change === "duplicate") country.add(new Option("Canada", "CAN"));
      const events: string[] = [];
      root
        .querySelector("form")!
        .addEventListener("input", (event) => events.push((event.target as Element).getAttribute("autocomplete")!));
      const result = await window.KGIdentity.fill(
        0,
        { "postal-code": "01234", "address-level1": "Nova Scotia", country: "Canada" },
        () => {
          if (change === "shadow-menu") window.KGIdentity.cover();
          if (change === "replace") replace();
          if (change === "navigation") history.pushState(null, "", "?next");
          if (change === "typed") zip().value = "manual";
        },
        change === "cancel" ? 1 : Infinity,
      );
      return { ok: result.ok, events, zip: zip().value, country: country.value, region: region.value };
    }, change);
    const complete = change === "none" || change === "unselected" || change.startsWith("shadow");
    const started = complete || change === "country" || change === "cancel" || change === "relabel";
    assert.deepEqual(
      answer,
      {
        ok: complete,
        events: complete ? ["country", "address-level1", "postal-code"] : started ? ["country"] : [],
        zip: complete ? "01234" : change === "typed" ? "manual" : "",
        country: started ? "CA" : "",
        region: complete ? "NS" : "",
      },
      change,
    );
  }
  assert.deepEqual(errors, []);
  await page.close();
}

for (const [name, type] of Object.entries(engines)) {
  if (engine !== "all" && engine !== name) continue;
  const browser = await type.launch();
  try {
    await run(browser);
    console.log(name, "identity checks passed");
  } finally {
    await browser.close();
  }
}
