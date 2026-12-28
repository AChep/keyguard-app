// @vitest-environment happy-dom
import { afterEach, beforeEach, describe, expect, it } from "vitest";
import { identityReport, identitySections, isIdentityField } from "../../src/lib/content/identities";
import { identityRoles } from "../../src/lib/protocol/identityFields";
import { identityMatch } from "../../src/lib/content/identityClassifier";
import { byId, render, testLayout } from "../support/dom";

const address = (prefix = "") =>
  ["address-line1", "address-level2", "postal-code"].map((role) => `<input autocomplete="${prefix} ${role}">`).join("");
function sections(html: string) {
  render(html);
  return identitySections(document, { rendered: () => true }, (field) => !field.hidden).map(({ members }) =>
    members.map(({ role }) => role),
  );
}
const street = ["address-line1", "address-level2", "postal-code"];

afterEach(() => render(""));

describe("identity field evidence", () => {
  it.each(identityRoles)("recognizes a scoped %s", (role) => {
    expect(identityMatch("text", ["section-blue", "billing", role], [])).toEqual({
      role,
      section: "section-blue",
      mode: "billing",
      strong: true,
    });
  });
  it.each([
    "billing shipping name",
    "section- postal-code",
    "address-line1 billing",
    "home given-name",
    "garbage email",
    "username",
    "one-time-code",
    "cc-name",
    "email webauthn",
    "off",
    "tel-extension",
    "tel-country-code",
  ])("doesn't reinterpret %s from a label", (hint) => {
    expect(identityMatch("text", hint.split(" "), [{ source: "label", text: "First Name" }])).toBeNull();
  });
  it("accepts a contact qualifier only on contact fields", () => {
    expect(identityMatch("email", ["billing", "work", "email"], [])?.role).toBe("email");
    expect(identityMatch("tel", ["home", "tel"], [])?.role).toBe("tel");
  });
  it("requires evidence beyond a numeric keypad and rejects conflicting labels", () => {
    expect(identityMatch("tel", [], [])).toBeNull();
    expect(identityMatch("tel", ["tel"], [{ source: "id", text: "cvvfield" }])).toBeNull();
    expect(identityMatch("text", ["given-name"], [{ source: "label", text: "Last name" }])).toBeNull();
  });
});

describe("identity sections", () => {
  it("accepts a ZIP on a phone keypad only with postal evidence", () => {
    for (const evidence of ['autocomplete="postal-code"', 'name="zip"']) {
      expect(sections(`<form><input autocomplete="address-line1"><input type="tel" ${evidence}></form>`)).toEqual([
        ["address-line1", "postal-code"],
      ]);
    }
    expect(identityMatch("tel", ["postal-code"], [{ source: "label", text: "CVV" }])).toBeNull();
  });
  it("reserves login fields before splitting a formless page into sections", () => {
    expect(
      sections(`<section><input autocomplete="given-name"><input autocomplete="family-name">
      <input type="email" autocomplete="email"></section>
      <section><input type="password" autocomplete="current-password"></section>`),
    ).toEqual([]);
  });
  it("separates two shipping recipients, billing and an unmarked checkout email", () => {
    expect(
      sections(
        `<form><input type=email>${address("section-a shipping")}${address("section-b shipping")}${address("section-a billing")}</form>`,
      ),
    ).toEqual([street, street, street]);
  });
  it("does not treat a country name as part of a person's name", () => {
    expect(
      sections(
        '<form><input autocomplete="name"><input autocomplete="country-name"><input autocomplete="postal-code"></form>',
      ),
    ).toEqual([["name", "country-name", "postal-code"]]);
  });
  it("never joins a shared email across an intervening section", () => {
    expect(sections(`<form><input type=email>${address("shipping")}${address()}</form>`)).toEqual([street, street]);
  });
  it("uses form ownership including associated controls outside the form", () => {
    expect(
      sections(
        '<form id="a"><input name="city"></form><form><input name="zip"></form><input form="a" name="postalCode">',
      ),
    ).toEqual([["address-level2", "postal-code"]]);
  });
  it("uses a fieldset, heading or repeated anchor as an independent boundary", () => {
    for (const html of [
      `<fieldset>${address()}</fieldset><fieldset>${address()}</fieldset>`,
      `<h2>Shipping</h2>${address()}<h2>Billing</h2>${address()}`,
      address() + address(),
    ]) {
      expect(sections(`<form>${html}</form>`)).toEqual([street, street]);
    }
  });
  it("separates disjoint addresses even with intervening labels or a shared fieldset", () => {
    const shipping =
      '<h2>Shipping</h2><label for="street">Street</label><input id="street" autocomplete="address-line1"><input autocomplete="address-level2">';
    const billing =
      '<h2>Billing</h2><label for="postal">Postal code</label><input id="postal" autocomplete="postal-code"><input autocomplete="country">';
    for (const html of [shipping + billing, `<fieldset>${shipping}${billing}</fieldset>`]) {
      expect(sections(`<form>${html}</form>`)).toEqual([
        ["address-line1", "address-level2"],
        ["postal-code", "country"],
      ]);
    }
  });
  it("resolves repeated addresses before removing an invisible street", () => {
    expect(sections(`<form>${address()}${address().replace("<input", "<input hidden")}</form>`)).toEqual([
      street,
      street.slice(1),
    ]);
  });
  it("uses labels, accessible names and identifiers in a contact section", () => {
    expect(
      sections('<form><label>First name<input></label><input aria-label="Last Name"><input name="email"></form>'),
    ).toEqual([["given-name", "family-name", "email"]]);
    expect(sections('<form><label>Postleitzahl<input></label><input aria-label="Stadt"></form>')).toEqual([
      ["postal-code", "address-level2"],
    ]);
  });
  it.each([
    ["Місто", "Поштовий індекс"],
    ["市区町村", "郵便番号"],
    ["Ciudad", "Código postal"],
    ["Città", "CAP"],
  ])("recognizes a localized address from %s and %s", (city, postal) => {
    expect(sections(`<form><label>${city}<input></label><label>${postal}<input></label></form>`)).toEqual([
      ["address-level2", "postal-code"],
    ]);
  });
  it("accepts a native select and a multiline street together", () => {
    expect(
      sections(
        '<form><textarea autocomplete="street-address"></textarea><select autocomplete="country"></select></form>',
      ),
    ).toEqual([["street-address", "country"]]);
  });
  it.each(["gift", "recipient", "search", "store-locator", "newsletter", "withdrawal", "login"])(
    "excludes a %s form",
    (kind) => {
      expect(sections(`<form id="${kind}">${address()}</form>`)).toEqual([]);
    },
  );
  it.each([
    "<input type=email>",
    "<input name=address1><input name=address2>",
    '<input placeholder="City"><input placeholder="ZIP">',
    "<input name=city><input name=zip><input name=zip>",
    "<input name=city><input name=zip data-keyguard-ignore>",
    '<input autocomplete="street-address"><input name=address1><input name=city>',
    '<input autocomplete="given-name"><input autocomplete="family-name">',
  ])("refuses an ambiguous or insufficient group %s", (html) => {
    expect(sections(`<form>${html}</form>`)).toEqual([]);
  });
  it("leaves signup email, passkeys, OTP, card controls and login forms alone", () => {
    const reserved =
      '<input type=email autocomplete=email><input type=password autocomplete=new-password><input autocomplete="username webauthn"><input autocomplete=one-time-code><input autocomplete=cc-name><input autocomplete=cc-number>';
    expect(sections(`<form>${address()}${reserved}</form>`)).toEqual([street]);
    expect(sections(`<form>${address()}<input type=password autocomplete=current-password></form>`)).toEqual([]);
  });
  it("keeps a family-name-first recipient out of a preceding partial address", () => {
    expect(
      sections(
        "<form><input name=city><input name=zip><input name=lastName><input name=firstName><input name=email></form>",
      ),
    ).toEqual([
      ["address-level2", "postal-code"],
      ["family-name", "given-name", "email"],
    ]);
  });
  it("skips whole values on split postal and house-number forms", () => {
    expect(
      sections(
        "<form><input name=street><input name=houseNumber><input name=city><input name=state><input name=zip><input name=zip4></form>",
      ),
    ).toEqual([["address-level2", "address-level1"]]);
  });
  it.each(["ZIP+4", "ZIP + 4", "ZIP (ext)"])("recognizes a punctuated postal suffix %s", (label) => {
    expect(
      sections(`<form><input name="city"><input name="zip"><label>${label}<input name="ext"></label></form>`),
    ).toEqual([]);
  });
  it("never sends a whole postal code to a numeric prefix field", () => {
    expect(
      sections(`<form><input name="city"><label>ZIP Code<input type="tel" name="addzipcode"></label>
      <input type="tel" name="addzipcodeExt"></form>`),
    ).toEqual([]);
  });
  it("leaves credentials and numbers alone even with a misleading autocomplete hint", () => {
    for (const name of [
      "username",
      "passportNumber",
      "accountNumber",
      "password",
      "otp",
      "ssn",
      "licenseNumber",
      "cardholderName",
    ]) {
      // Before the address: a name after it would start a recipient of its own, which is dropped.
      expect(sections(`<form><input name="${name}" autocomplete="name">${address()}</form>`), name).toEqual([street]);
    }
  });
  it("skips opted-out, contradictory and non-personal sections", () => {
    expect(
      sections(
        `<form><fieldset><legend>Billing</legend>${address("shipping")}</fieldset><fieldset><legend>Gift recipient</legend>${address()}</fieldset></form>`,
      ),
    ).toEqual([]);
    expect(sections(`<form action="/store/search">${address()}</form>`)).toEqual([]);
    expect(sections(`<form>${address()}${"<input>".repeat(300)}</form>`)).toEqual([]);
  });
  it("never joins distinct roots or unowned containers", () => {
    render("<section><input name=city></section><section><input name=zip></section><div id=host></div>");
    byId("host").attachShadow({ mode: "open" }).innerHTML = "<form><input name=zip></form>";
    expect(identitySections(document, {}, () => true)).toEqual([]);
  });
});

describe("identity reports", () => {
  const url = (url: string) => (window as unknown as { happyDOM: { setURL(url: string): void } }).happyDOM.setURL(url);
  beforeEach(() => url("https://shop.example/cart"));
  const inputLayout = () => {
    const controls = Array.from(document.querySelectorAll("input"));
    const layout = testLayout({ hit: (_x, y) => controls[Math.floor(y / 40)] ?? null });
    layout.rect = (el) => ({ left: 10, top: 40 * controls.indexOf(el as HTMLInputElement), width: 180, height: 30 });
    return layout;
  };
  const report = (wasPassword?: (input: HTMLInputElement) => boolean) =>
    identityReport(document, document.querySelectorAll("input")[1]!, { wasPassword }, inputLayout());
  it("keeps the focus prefilter consistent with a context-only name", () => {
    render('<form><input id="name"><input name="email"><input name="tel"></form>');
    expect(isIdentityField(byId("name"), {}, inputLayout())).toBe(true);
  });
  it("skips the document scan for an unrelated focused field", () => {
    render('<div><input id="login" autocomplete="username"></div>');
    const shadowRootOf = () => {
      throw new Error("unexpected document scan");
    };
    expect(isIdentityField(byId("login"), { shadowRootOf }, testLayout())).toBe(false);
  });
  it("respects headings for fields associated from outside the form", () => {
    render(`<form id="checkout"></form>
      <h2>Shipping</h2><input form="checkout" autocomplete="address-line1"><input form="checkout" autocomplete="address-level2">
      <h2>Billing</h2><input form="checkout" autocomplete="postal-code"><input form="checkout" autocomplete="country">`);
    expect(report().map((group) => group.mode)).toEqual(["shipping", "billing"]);
  });
  it.each(["form", "div"])("keeps outer exclusions and modes through a nested fieldset in a %s", (tag) => {
    render(
      `<${tag}><section aria-label="Shipping"><fieldset><legend>Address</legend>${address()}</fieldset></section></${tag}>`,
    );
    const section = document.querySelector("section")!;
    expect(report().map((group) => group.mode)).toEqual(["shipping"]);
    section.setAttribute("aria-label", "Billing");
    expect(report().map((group) => group.mode)).toEqual(["billing"]);
    section.setAttribute("aria-label", "Gift recipient");
    expect(report()).toEqual([]);
    section.setAttribute("aria-label", "Shipping");
    document.querySelector("legend")!.textContent = "Billing";
    expect(report()).toEqual([]);
  });
  it("retains the heading above a fieldset with a generic legend", () => {
    const block = `<fieldset><legend>Address</legend><div role="group">${address()}</div></fieldset>`;
    render(`<form><h2>Shipping</h2>${block}<h2>Gift recipient</h2>${block}</form>`);
    expect(report().map((group) => group.mode)).toEqual(["shipping"]);
    document.querySelector("legend")!.textContent = "Billing";
    expect(report()).toEqual([]);
  });
  it("preserves the form mode and refuses unresolved or conflicting nested groups", () => {
    render(`<form id="billing-form"><fieldset>${address()}</fieldset></form>`);
    expect(report().map((group) => group.mode)).toEqual(["billing"]);
    expect(sections(`<form id="billing-form"><fieldset>${address("shipping")}</fieldset></form>`)).toEqual([]);
    expect(sections(`<form id="shipping-and-billing"><fieldset>${address()}</fieldset></form>`)).toEqual([]);
  });
  it("excludes a form when its surrounding section becomes a gift recipient", () => {
    render(`<section aria-label="Checkout"><form>${address()}</form></section>`);
    expect(report()).toHaveLength(1);
    document.querySelector("section")!.setAttribute("aria-label", "Gift recipient");
    expect(report()).toEqual([]);
    render(`<h2>Gift recipient</h2><form>${address()}</form>`);
    expect(report()).toEqual([]);
  });
  it("never takes a heading from outside the form", () => {
    render(`<h2>Shipping</h2><section aria-label="Checkout"><form id="billing-form">${address()}</form></section>`);
    expect(report().map((group) => group.mode)).toEqual(["billing"]);
  });
  it("uses explicit modes for a combined form and skips ambiguous fields", () => {
    render(`<form id="shipping-and-billing">${address("shipping")}${address("billing")}${address()}</form>`);
    expect(report().map((group) => group.mode)).toEqual(["shipping", "billing"]);
  });
  it("keeps labeled sections within one form separate even with disjoint roles", () => {
    render(`<form><section aria-label="Shipping"><input autocomplete="address-line1"><input autocomplete="address-level2"></section>
      <section aria-labelledby="bill"><span id="bill">Billing</span><input autocomplete="postal-code"><input autocomplete="country"></section></form>`);
    expect(report().map((group) => [group.mode, Object.keys(group.fields)])).toEqual([
      ["shipping", ["address-line1", "address-level2"]],
      ["billing", ["postal-code", "country"]],
    ]);
  });
  it.each(["section", "div"])("separates disjoint shipping and billing fields by %s IDs", (tag) => {
    render(`<form><${tag} id="shipping"><div id="row1"><input autocomplete="address-line1"></div>
      <div id="row2"><input autocomplete="address-level2"></div></${tag}>
      <${tag} id="billing"><input autocomplete="postal-code"><input autocomplete="country"></${tag}></form>`);
    expect(report().map((group) => [group.mode, Object.keys(group.fields)])).toEqual([
      ["shipping", ["address-line1", "address-level2"]],
      ["billing", ["postal-code", "country"]],
    ]);
  });
  it.each([
    ['aria-label="Shipping address"', 'aria-label="Billing address"'],
    ['aria-labelledby="ship-title"', 'aria-labelledby="bill-title"'],
    ['class="row shipping-address"', 'class="row billing-address"'],
    ['class="shippingAddress"', 'class="billingAddress"'],
  ])("keeps complementary address fields apart with %s", (shipping, billing) => {
    render(`<form><div ${shipping}><div id="ship-title">Shipping</div>
        <div class="row"><label>Street<input name="address"></label></div>
        <div class="row"><label>City<input name="city"></label></div></div>
        <div ${billing}><div id="bill-title">Billing</div>
        <label>ZIP<input name="zip"></label><label>State<input name="state"></label></div></form>`);
    expect(report().map((group) => [group.mode, Object.keys(group.fields)])).toEqual([
      ["shipping", ["address-line1", "address-level2"]],
      ["billing", ["postal-code", "address-level1"]],
    ]);
  });
  it.each([
    'aria-label="Gift recipient"',
    'class="giftRecipient"',
    'aria-label="Emergency contact"',
    'class="emergency-contact"',
  ])("excludes %s without hiding a neighboring address", (attr) => {
    render(
      `<form><div ${attr}><fieldset><legend>Address</legend>${address()}</fieldset></div><div class="shipping-address">${address()}</div></form>`,
    );
    expect(report().map((group) => group.mode)).toEqual(["shipping"]);
  });
  it("honors an emergency contact legend and a changed wrapper label", () => {
    render(`<form><fieldset><legend>Emergency contact</legend>
      <label>Name<input name=name></label><label>Email<input name=email></label><label>Phone<input name=phone></label></fieldset>
      <div aria-label="Shipping">${address()}</div></form>`);
    expect(report().map((group) => group.mode)).toEqual(["shipping"]);
    document.querySelector("div")!.setAttribute("aria-label", "Gift recipient");
    expect(report()).toEqual([]);
  });
  it("resolves combined form names from headings without losing fieldset boundaries", () => {
    render(`<form id="shipping-and-billing"><h2>Shipping</h2>${address()}<h2>Billing</h2>${address()}</form>`);
    expect(report().map((group) => group.mode)).toEqual(["shipping", "billing"]);
    render(`<form><h2>Shipping</h2><fieldset>${address()}</fieldset>
      <h2>Gift recipient</h2><fieldset>${address()}</fieldset>
      <fieldset><legend>Billing</legend>${address()}</fieldset></form>`);
    expect(report().map((group) => group.mode)).toEqual(["shipping", "billing"]);
  });
  it("reports only empty exposed fields with stable opaque IDs and identifies replacements", () => {
    render(
      `<form>${address("section-private shipping")}<input disabled autocomplete="section-private shipping email"><input readonly autocomplete="section-private shipping tel"></form>`,
    );
    const input = document.querySelector("input")!;
    input.value = "secret";
    const first = report();
    expect(first).toHaveLength(1);
    expect(first[0]).toMatchObject({ mode: "shipping", focused: true });
    expect(Object.keys(first[0]!.fields)).toEqual(street.slice(1));
    expect(JSON.stringify(first)).not.toMatch(/secret|private/);
    expect(report()).toEqual(first);
    input.nextElementSibling!.replaceWith(input.nextElementSibling!.cloneNode());
    expect(report()).not.toEqual(first);
  });
  it("tracks focus and mode across nested labels and an unmarked second address", () => {
    render(`<form><h3>Billing</h3><div>${address()}</div><h3>Shipping</h3><div>${address()}</div></form>`);
    expect(report().map(({ mode, focused }) => [mode, focused])).toEqual([
      ["billing", true],
      ["shipping", false],
    ]);
  });
  it("invalidates the section on an autocomplete token change even with identical elements", () => {
    render(`<form>${address("section-one")}</form>`);
    const before = report()[0]!;
    for (const el of document.querySelectorAll("input"))
      el.setAttribute("autocomplete", el.autocomplete.replace("one", "two"));
    const after = report()[0]!;
    expect(after.fields).toEqual(before.fields);
    expect(after.id).not.toBe(before.id);
  });
  it("rejects covered fields and excludes a previously masked password", () => {
    render(`<form>${address()}</form>`);
    expect(identityReport(document, null, {}, testLayout())).toEqual([]);
    // Revealing the password makes this a sign-in, even though the page
    // still advertises an address in autocomplete.
    const first = document.querySelector("input");
    expect(report((field) => field === first)).toEqual([]);
  });
  it("declines insecure pages and password-manager opt-outs", () => {
    render(`<form>${address()}</form>`);
    url("http://shop.example/");
    expect(report()).toEqual([]);
    url("https://shop.example/");
    document.querySelector("form")!.setAttribute("data-bwignore", "");
    expect(report()).toEqual([]);
  });
});

describe("identity context", () => {
  it.each([
    ["Name", "Email", "Phone"],
    ["Nome completo", "Indirizzo email", "Telefono"],
    ["First & Last Name", "Email address", "Mobile"],
    ["Your name", "Your email", "Contact number"],
    ["Naam", "E-mailadres", "Telefoonnummer"],
    ["お名前", "メールアドレス", "電話番号"],
    ["ПІБ", "Електронна пошта", "Телефон"],
  ])("recognizes %s only with supporting contact fields", (name, email, phone) => {
    const parts = [name, email, phone].map((label) => "<div><label>" + label + "<input></label></div>");
    expect(sections("<form>" + parts.join("") + "</form>")).toEqual([["name", "email", "tel"]]);
    expect(sections("<form>" + parts.reverse().join("") + "</form>")).toEqual([["tel", "email", "name"]]);
  });
  it("doesn't transfer evidence between recipients, or borrow a hidden phone", () => {
    const start = '<input name="name"><input name="email">';
    for (const end of [
      "<input name=phone hidden>",
      "<h2>Billing</h2><input name=phone>",
      '<input autocomplete="shipping tel">',
      "<input name=other><input name=phone>",
    ]) {
      expect(sections("<form>" + start + end + "</form>")).toEqual([]);
    }
  });
  it("resolves a generic name next to an explicit surname", () => {
    expect(sections("<form><input name=name><input name=surname><input name=email></form>")).toEqual([
      ["given-name", "family-name", "email"],
    ]);
  });
  it.each([
    "<input name=name>",
    '<input placeholder="Vorname"><input placeholder="Nachname">',
    '<label>Name auf der Kreditkarte<input placeholder="Vor- und Nachname"></label>',
    '<label>Nome do titular do cartão<input placeholder="Nome completo"></label>',
    '<input name="creditCard.billingContact.name" aria-label="Full name">',
  ])("doesn't promote ambiguous names next to card fields %s", (field) => {
    expect(sections('<form><input autocomplete="cc-number">' + field + address() + "</form>")).toEqual([street]);
  });
  it("respects a cardholder label even without other payment controls", () => {
    expect(
      sections(
        '<form><input aria-label="Name auf der Kreditkarte" placeholder="Vor- und Nachname">' + address() + "</form>",
      ),
    ).toEqual([street]);
  });
  it("doesn't use an unassociated trailing state label to fill the following ZIP input", () => {
    expect(
      sections("<form><input name=city><input name=zip><label>State</label><input><label>ZIP Code</label></form>"),
    ).toEqual([["address-level2", "postal-code"]]);
  });
  it.each(['<option value="+1">Canada</option>', '<option value="CA">Canada (+1)</option>'])(
    "keeps a phone prefix and local number out of an address %s",
    (option) => {
      expect(
        sections(
          "<form>" + address() + "<select name=country>" + option + "</select><input type=tel name=phone></form>",
        ),
      ).toEqual([street]);
    },
  );
  it.each(["tel-country-code", "tel-area-code", "tel-local-prefix"])(
    "doesn't send a whole number after %s",
    (prefix) => {
      expect(sections("<form>" + address() + '<input autocomplete="' + prefix + '"><input name=phone></form>')).toEqual(
        [street],
      );
    },
  );
  it("keeps the address when the phone is split", () => {
    for (const phone of [
      '<input name=phone1 aria-label="Phone"><input name=phone2>',
      "<input name=phone><input name=phone>",
    ]) {
      expect(sections("<form>" + address() + phone + "</form>")).toEqual([street]);
    }
  });
  it("crosses one known neutral field only within an address", () => {
    const city = "<input name=city>",
      gap = "<input name=county>",
      zip = "<input name=zip>";
    expect(sections("<form>" + city + gap + zip + "</form>")).toEqual([["address-level2", "postal-code"]]);
    for (const barrier of [
      gap + gap,
      gap + "<h2>Billing</h2>",
      "<input name=county autocomplete=off>",
      "<input name=county data-keyguard-ignore>",
      "<input name=other>",
    ]) {
      expect(sections("<form>" + city + barrier + zip + "</form>")).toEqual([]);
    }
  });
  it("doesn't let repeated weak hints or a high score overrule a specific conflict", () => {
    expect(
      identityMatch(
        "text",
        ["email"],
        [
          { source: "id", text: "phone" },
          { source: "label", text: "Email" },
        ],
      ),
    ).toBeNull();
    expect(
      identityMatch(
        "text",
        [],
        [
          { source: "label", text: "Name" },
          { source: "id", text: "name" },
        ],
      ),
    ).toMatchObject({ strong: false, contextual: true });
  });
});
