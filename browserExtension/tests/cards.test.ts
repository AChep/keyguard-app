// @vitest-environment happy-dom
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { filterCards } from "../src/lib/ui/filterCards";
import { CardDocument, cardValue } from "../src/lib/content/cards";
import { detectForms } from "../src/lib/content/detect";
import { paymentRole } from "../src/lib/content/paymentClassifier";
import { byId, render, testLayout, detectOptions } from "./support/dom";

const values = { name: "Test Example", number: "4242424242424242", month: "3", year: "2031", code: "012" };

function checkout(html: string) {
  render(html);
  const inputs = () => Array.from(document.querySelectorAll("input,select"));
  const layout = testLayout({ hit: (_x, y) => inputs()[Math.floor(y / 40)] ?? null });
  layout.rect = (input) => ({ left: 10, top: 40 * inputs().indexOf(input), width: 180, height: 30 });
  return new CardDocument(document, detectOptions, layout);
}

beforeEach(() => {
  (window as unknown as { happyDOM: { setURL(url: string): void } }).happyDOM.setURL("https://shop.example/cart");
});
afterEach(() => render(""));

describe("payment fields", () => {
  it("reserves a masked CVV from login saving and keeps genuine logins and OTPs", () => {
    render(`<form><input autocomplete="cc-number"><input type="password" id="cvv" autocomplete="cc-csc"></form>
      <form><input autocomplete="username"><input id="pw" type="password"></form>
      <input autocomplete="one-time-code" aria-label="Security code">`);
    const forms = detectForms(document, detectOptions);
    expect(forms.map((f) => f.kind)).toEqual(["login", "otp"]);
    expect(forms[0]!.currentPassword).toBe(byId("pw"));
  });

  it("reserves ambiguous masked card fields without offering a fill or login save", () => {
    const doc = checkout('<form><input type="password" name="cardNumber" id="cvv"></form>');
    expect(doc.report(null)!.groups).toEqual([]);
    expect(detectForms(document, detectOptions)).toEqual([]);
  });

  it("writes inferred name parts only while their pair is still present", async () => {
    const html = `<input id="given" autocomplete="given-name" aria-label="Name on card">
      <input id="family" autocomplete="family-name" aria-label="Name on card"><input autocomplete="cc-number">`;
    const doc = checkout(html);
    const group = doc.report(null)!.groups[0]!;
    expect(group.explicit).toEqual(["number"]);
    expect(await doc.fill(group, values)).toEqual({ ok: true });
    expect([byId("given").value, byId("family").value]).toEqual(["Test", "Example"]);
    render(html);
    byId("given").onfocus = () => byId("family").remove();
    expect((await doc.fill(doc.report(null)!.groups[0]!, values)).ok).toBe(false);
    expect(byId("given").value).toBe("");
  });

  it("offers inferred localized dates inline and rechecks the pair on focus", async () => {
    const doc = checkout(`<form><input id="m" aria-label="月"><input id="y" aria-label="年">
      <input autocomplete="cc-number"><input autocomplete="cc-csc"></form>`);
    const group = doc.report(null)!.groups[0]!;
    expect(group.explicit).toEqual(["code", "number"]);
    expect(doc.isCardField(byId("m"))).toBe(true);
    byId("m").onfocus = () => byId("y").setAttribute("autocomplete", "bday-year");
    expect((await doc.fill(group, values)).ok).toBe(false);
    expect(byId("m").value).toBe("");
    expect(byId("y").value).toBe("");
  });

  it("rechecks inferred code constraints and card context after focus", async () => {
    for (const change of ["length", "expiry"]) {
      const doc = checkout(`<form><input aria-label="CID" maxlength="4"><input autocomplete="cc-number">
        <input autocomplete="cc-exp"></form>`);
      const input = document.querySelector("input")!;
      const group = doc.report(input)!.groups[0]!;
      expect(doc.isCardField(input)).toBe(true);
      expect(group.fields.code).toBeDefined();
      expect(group.explicit).not.toContain("code");
      input.onfocus = () => {
        if (change === "length") input.maxLength = 8;
        else document.querySelector("[autocomplete=cc-exp]")!.remove();
      };
      expect((await doc.fill(group, values)).ok).toBe(false);
      expect(input.value).toBe("");
    }
  });

  it.each(["id", "name"])("withdraws a code when the generated %s becomes a customer identifier", async (attribute) => {
    const doc = checkout(`<form><label>CID<input ${attribute}="field-5" maxlength="4"></label>
      <input autocomplete="cc-number"><input autocomplete="cc-exp"></form>`);
    const input = document.querySelector("input")!;
    const group = doc.report(input)!.groups[0]!;
    expect(doc.isCardField(input)).toBe(true);
    expect(group.fields.code).toBeDefined();
    expect(group.explicit).not.toContain("code");
    input.onfocus = () => input.setAttribute(attribute, "customerId");
    expect((await doc.fill(group, values)).ok).toBe(false);
    expect(input.value).toBe("");
  });

  it("withdraws an inferred security code if a competing code appears on focus", async () => {
    const doc = checkout(`<form><input name="payment[card][verification_value]" placeholder="123">
      <input autocomplete="cc-number"><input autocomplete="cc-exp"></form>`);
    const input = document.querySelector("input")!;
    const group = doc.report(input)!.groups[0]!;
    expect(doc.isCardField(input)).toBe(true);
    expect(group.fields.code).toBeDefined();
    expect(group.explicit).toEqual(["month", "number", "year"]);
    input.onfocus = () => input.form!.insertAdjacentHTML("beforeend", '<input autocomplete="cc-csc">');
    expect((await doc.fill(group, values)).ok).toBe(false);
    expect(input.value).toBe("");
  });

  it("distinguishes ambiguous codes, gift cards, and security codes in payment groups", () => {
    render(`<form><input id="giftCardNumber"><input id="code"><input id="postal-code"></form>
      <form><input id="cardNumber"><input type="password" placeholder="Security code" id="security"></form>`);
    for (const key of ["giftCardNumber", "code", "postal-code", "security"]) expect(paymentRole(byId(key))).toBeNull();
    expect(paymentRole(byId("security"), true)).toBe("code");
    expect(detectForms(document, detectOptions)).toEqual([]);
  });

  it("fills one group, signals page listeners, skips existing and hidden fields and never submits", async () => {
    const doc = checkout(`<form id="pay"><input id="name" autocomplete="cc-name" value="Already entered">
      <input id="num" autocomplete="cc-number">
      <input id="date" autocomplete="cc-exp" placeholder="MM / YY">
      <input id="cvv" type="password" autocomplete="cc-csc">
      <input id="hidden" style="display:none" autocomplete="cc-number"></form>
      <form><input autocomplete="cc-number" id="other"></form>`);
    const submit = vi.fn();
    const change = vi.fn();
    byId("pay").addEventListener("submit", submit);
    byId("pay").addEventListener("change", change);
    const report = doc.report(byId("num"))!;
    expect(report.groups).toHaveLength(2);
    expect(JSON.stringify(report)).not.toContain("Already entered");
    expect(await doc.fill(report.groups[0]!, values)).toEqual({ ok: true });
    expect(change).toHaveBeenCalledTimes(3);
    expect(submit).not.toHaveBeenCalled();
    expect(["name", "num", "date", "cvv", "hidden", "other"].map((k) => byId(k).value)).toEqual([
      "Already entered",
      values.number,
      "03/31",
      "012",
      "",
      "",
    ]);
  });

  it("matches expiry dropdowns by displayed text and sends the actual option value", async () => {
    const doc = checkout(`<input autocomplete="cc-number">
      <select id="month" autocomplete="cc-exp-month"><option value="">Month</option><option value="2">03 - March</option></select>
      <select id="year" autocomplete="cc-exp-year"><option value="">Year</option><option value="31">2031</option></select>`);
    expect(await doc.fill(doc.report(null)!.groups[0]!, values)).toEqual({ ok: true });
    expect(byId("month").value).toBe("2");
    expect(byId("year").value).toBe("31");
  });

  it.each([
    ["MM/YY", "03/31"],
    ["MMYYYY", "032031"],
    ["YYYY-MM", "2031-03"],
    ["MM - YYYY", "03-2031"],
  ])("formats %s", (placeholder, expected) => {
    render(`<input id="date" placeholder="${placeholder}">`);
    expect(cardValue(byId("date"), "expiry", values)).toBe(expected);
  });

  it("recognizes provider attributes, keeps sections separate and skips a missing security code", async () => {
    const doc = checkout(`<form>
      <input autocomplete="section-a cc-number" id="first">
      <input autocomplete="section-b cc-number" id="second">
      <input data-stripe="number" id="num"><input data-recurly="cvv" type="password" id="cvv">
      <input data-stripe="exp-month" id="mm"><input data-stripe="exp-year" id="yy" maxlength="2"></form>`);
    const groups = doc.report(byId("num"))!.groups;
    expect(groups).toHaveLength(3);
    const result = await doc.fill(
      groups.find((g) => g.focused)!,
      { number: values.number, month: "3", year: "2031" },
    );
    expect(result).toEqual({ ok: false, reason: "card_incomplete" });
    expect(["first", "second", "num", "cvv", "mm", "yy"].map((key) => byId(key).value)).toEqual([
      "",
      "",
      values.number,
      "",
      "03",
      "31",
    ]);
  });

  it("detects truncation by a reactive input mask", async () => {
    const doc = checkout('<input id="num" autocomplete="cc-number">');
    const num = byId("num");
    num.oninput = () => (num.value = num.value.slice(0, 4));
    expect(await doc.fill(doc.report(null)!.groups[0]!, values)).toEqual({ ok: false, reason: "card_incomplete" });
  });

  it("rejects changed, covered, ignored and duplicate destinations", async () => {
    const doc = checkout(`<input id="num" autocomplete="cc-number"><input data-keyguard-ignore autocomplete="cc-number">
    <input style="opacity:0" autocomplete="cc-csc">`);
    const group = doc.report(null)!.groups[0]!;
    expect(Object.keys(group.fields)).toEqual(["number"]);
    byId("num").replaceWith(byId("num").cloneNode());
    expect((await doc.fill(group, values)).ok).toBe(false);
    document.body.append(byId("num").cloneNode());
    expect(doc.report(null)!.groups).toEqual([]);
  });

  it("rechecks the role after focus and after page key handlers", async () => {
    const doc = checkout('<input id="num" autocomplete="cc-number">');
    const input = byId("num");
    input.onkeydown = () => input.setAttribute("autocomplete", "one-time-code");
    expect((await doc.fill(doc.report(null)!.groups[0]!, values)).ok).toBe(false);
    expect(input.value).toBe("");
  });
});

describe("checkout compatibility", () => {
  it("filters masked choices by network and trailing digits, excluding opaque handles", () => {
    const items = [
      { handle: "secret", brand: "Visa", last4: "4242" },
      { handle: "other", last4: "1212" },
    ];
    expect(filterCards(items, "vISa 42")).toEqual([items[0]]);
    expect(filterCards(items, "1212")).toEqual([items[1]]);
    expect(filterCards(items, "secret")).toEqual([]);
  });

  it("uses the same contextual card number for inline and popup suggestions", () => {
    const doc = checkout(
      '<input id="number" type="tel" maxlength="16"><input autocomplete="cc-exp"><input autocomplete="cc-csc">',
    );
    expect(doc.isCardField(byId("number"))).toBe(true);
    document.querySelector("[autocomplete=cc-exp]")!.remove();
    expect(doc.isCardField(byId("number"))).toBe(false);
  });

  it("offers the same card on an adjacent generic name only while the form is payment-only", () => {
    const doc = checkout(`<form><input autocomplete="cc-number"><label>Name<input id="name"></label>
      <input autocomplete="cc-exp-month"><input autocomplete="cc-exp-year"><input autocomplete="cc-csc"></form>`);
    const input = byId("name");
    expect(doc.isCardField(input)).toBe(true);
    expect(doc.report(input)!.groups[0]!.fields.name).toBeDefined();
    input.form!.append(document.createElement("input"));
    expect(doc.isCardField(input)).toBe(false);
    expect(doc.report(input)!.groups[0]!.fields.name).toBeUndefined();
  });
  it("stops before writing a generic name if focus reveals account fields", async () => {
    const doc = checkout(
      '<form><input id="name"><input autocomplete="cc-number"><input autocomplete="cc-exp"><input autocomplete="cc-csc"></form>',
    );
    const input = byId("name");
    input.onfocus = () => {
      const email = document.createElement("input");
      email.type = "email";
      input.form!.append(email);
    };
    expect((await doc.fill(doc.report(input)!.groups[0]!, values)).ok).toBe(false);
    expect(input.value).toBe("");
  });
  it("rechecks an inferred name when its autocomplete changes on focus", async () => {
    const doc = checkout(
      '<form><input id="name"><input autocomplete="cc-number"><input autocomplete="cc-exp"><input autocomplete="cc-csc"></form>',
    );
    const input = byId("name");
    input.onfocus = () => input.setAttribute("autocomplete", "shipping name");
    expect((await doc.fill(doc.report(input)!.groups[0]!, values)).ok).toBe(false);
    expect(input.value).toBe("");
  });
  it.each([
    "Número do cartão",
    "Номер карты",
    "Número de tarjeta",
    "Numéro de carte",
    "Kartennummer",
    "Номер картки",
    "カード番号",
  ])("recognizes %s", (label) => {
    render('<input id="num">');
    byId("num").setAttribute("aria-label", label);
    expect(paymentRole(byId("num"))).toBe("number");
  });
  it("recognizes hosted controls without treating provider metadata as explicit autocomplete", async () => {
    const doc = checkout(`<input id="n" data-fieldtype="encryptedCardNumber">
      <input id="e" data-braintree-name="expirationDate" placeholder="ММ/РРРР">
      <input id="c" type="password" data-fieldtype="encryptedSecurityCode">
      <input id="otp" autocomplete="one-time-code" data-braintree-name="cvv">
      <input id="conflict" autocomplete="cc-csc cc-number">`);
    const group = doc.report(null)!.groups[0]!;
    expect(group.explicit).toEqual([]);
    expect(await doc.fill(group, values)).toEqual({ ok: true });
    expect(["n", "e", "c", "otp", "conflict"].map((id) => byId(id).value)).toEqual([
      values.number,
      "03/2031",
      values.code,
      "",
      "",
    ]);
  });
  it("keeps nonstandard provider tokens inferred and rejects conflicting hints", () => {
    const doc = checkout(`<input autocomplete="cc-number">
      <input autocomplete="billing cc-expiry-date"><input autocomplete="cc-cvv" type="password">
      <input autocomplete="cc-cvv one-time-code"><input autocomplete="cc-cvc cc-number">
      <input autocomplete="cc-cvv" aria-label="Gift card CVV"><input autocomplete="cc-unknown" placeholder="CVV">`);
    const group = doc.report(null)!.groups[0]!;
    expect(group.explicit).toEqual(["number"]);
    expect(Object.keys(group.fields)).toEqual(["number", "month", "year", "code"]);
    const controls = Array.from(document.querySelectorAll("input"));
    expect(controls.map((input) => paymentRole(input))).toEqual(["number", "expiry", "code", null, null, null, null]);
  });
  it.each([
    "מספר כרטיס מתנה",
    "Číslo karty dárkové",
    "Hediye kart numarası",
    "Numărul cardului cadou",
    "Klantenkaartnummer",
  ])("does not infer a payment number from %s", (label) => {
    render(`<input id="num" aria-label="${label}">`);
    expect(paymentRole(byId("num"), true)).toBeNull();
  });
  it("joins accessible names in reference order without joining unrelated attributes", () => {
    render(`<span id="b">number</span><span id="a">Card</span><span id="g">Gift</span>
      <input id="ordered" aria-labelledby="a missing b"><input id="reversed" aria-labelledby="b a">
      <input id="other" aria-label="Card" placeholder="number"><input id="third" aria-labelledby="g a b">`);
    expect(paymentRole(byId("ordered"))).toBe("number");
    for (const id of ["reversed", "other", "third"]) expect(paymentRole(byId(id))).toBeNull();
  });
  it.each([
    ["AA - YYYY", "03-2031"],
    ["LL.AA", "03.31"],
  ])("recognizes %s only in a payment context and respects the separator", (placeholder, expected) => {
    render(`<input id="date" placeholder="${placeholder}">`);
    const date = byId("date");
    expect(paymentRole(date)).toBeNull();
    expect(paymentRole(date, true)).toBe("expiry");
    expect(cardValue(date, "expiry", values)).toBe(expected);
  });
  it("matches month names and abbreviations and avoids ambiguous labels", () => {
    render(`<select id="month"><option value="index-2">Mar.</option><option value="APR">Avril</option></select>`);
    const month = byId<HTMLSelectElement>("month");
    expect(cardValue(month, "month", values)).toBe("index-2");
    expect(cardValue(month, "month", { month: "04" })).toBe("APR");
    month.insertAdjacentHTML("beforeend", '<option value="3">March</option>');
    expect(cardValue(month, "month", values)).toBeNull();
  });
  it("recognizes repeated date hints only in card context and leaves unrelated dates alone", () => {
    render(`<input name="month" placeholder="MM"><input name="year" placeholder="YY">
      <input name="month" placeholder="MM" autocomplete="bday-month">
      <input name="year" placeholder="YY" aria-label="Delivery year">
      <input name="month" placeholder="YY">`);
    const inputs = Array.from(document.querySelectorAll("input"));
    expect(inputs.map((input) => paymentRole(input))).toEqual([null, null, null, null, null]);
    expect(inputs.map((input) => paymentRole(input, true))).toEqual(["month", "year", null, null, null]);
  });
  it("excludes nonempty month prompts from zero-based month indices", async () => {
    const options = Array.from({ length: 12 }, (_, i) => `<option value="${i}">Choice ${i + 1}</option>`).join("");
    const doc = checkout(`<input autocomplete="cc-number"><select id="month" autocomplete="cc-exp-month">
      <option value="Month">Month</option>${options}</select>`);
    expect(await doc.fill(doc.report(null)!.groups[0]!, values)).toEqual({ ok: true });
    expect(byId("month").value).toBe("2");
  });
  it.each([
    '<option value="Month">July</option>',
    '<option value="07">Month</option>',
    '<option value="07">July</option><option selected value="Month">Month</option>',
  ])("preserves selections that are not matching first-option prompts (%s)", async (options) => {
    const doc = checkout(`<input autocomplete="cc-number"><select id="month" autocomplete="cc-exp-month">
      ${options}<option value="03">March</option></select>`);
    const before = byId("month").value;
    const group = doc.report(null)!.groups[0]!;
    expect(Object.keys(group.fields)).toEqual(["number"]);
    expect(await doc.fill(group, values)).toEqual({ ok: true });
    expect(byId("month").value).toBe(before);
  });
  it("preserves an unlabeled zero in indexed month and year lists", async () => {
    const months = Array.from({ length: 11 }, (_, i) => `<option value="${i + 1}">${i + 2}</option>`).join("");
    const doc = checkout(`<input autocomplete="cc-number"><select id="m" autocomplete="cc-exp-month">
      <option value="0"></option>${months}</select><select id="y" autocomplete="cc-exp-year">
      <option value="0"></option><option value="1">2030</option><option value="2">2031</option></select>`);
    const group = doc.report(null)!.groups[0]!;
    expect(Object.keys(group.fields)).toEqual(["number"]);
    expect(await doc.fill(group, values)).toEqual({ ok: true });
    expect([byId("m").value, byId("y").value]).toEqual(["0", "0"]);
  });
  it("rechecks a blank zero prompt if the page relabels it on focus", async () => {
    const months = Array.from({ length: 12 }, (_, i) => `<option>${i + 1}</option>`).join("");
    const doc = checkout(`<select id="m" autocomplete="cc-exp-month"><option value="0"></option>${months}</select>`);
    const month = byId<HTMLSelectElement>("m");
    month.onfocus = () => (month.options[0]!.textContent = "January");
    expect((await doc.fill(doc.report(null)!.groups[0]!, values)).ok).toBe(false);
    expect(month.value).toBe("0");
  });
  it("preserves a date selected by the page when the prompt gains focus", async () => {
    const doc = checkout(`<select id="month" autocomplete="cc-exp-month">
      <option value="Month">Month</option><option value="03">March</option><option value="07">July</option></select>`);
    const month = byId<HTMLSelectElement>("month");
    month.onfocus = () => (month.value = "07");
    expect((await doc.fill(doc.report(null)!.groups[0]!, values)).ok).toBe(false);
    expect(month.value).toBe("07");
  });
  it("distinguishes split cardholder labels from contact names and keeps the roles inferred", async () => {
    const doc = checkout(`<input autocomplete="given-name" aria-label="First name">
      <input autocomplete="family-name" aria-label="Last name">
      <input autocomplete="given-name" aria-label="First name on card">
      <input autocomplete="family-name" aria-label="Last name on card">
      <input name="newCardNumber"><input autocomplete="cc-exp">`);
    const group = doc.report(null)!.groups[0]!;
    expect(group.explicit).toEqual(["month", "year"]);
    expect(await doc.fill(group, values)).toEqual({ ok: true });
    expect(Array.from(document.querySelectorAll("input"), (input) => input.value)).toEqual([
      "",
      "",
      "Test",
      "Example",
      values.number,
      "03/31",
    ]);
  });
  it("rejects duplicate cardholder parts and unrelated new card numbers", () => {
    const doc = checkout(`<input name="newCardNumber"><input autocomplete="cc-exp">
      <input aria-label="First name on card"><input aria-label="First name on card">
      <input id="reward" name="newCardNumber" aria-label="Loyalty card number">`);
    expect(paymentRole(byId("reward"))).toBeNull();
    expect(doc.report(null)!.groups).toEqual([]);
  });
  it("never writes a month picker that remains read-only", async () => {
    const doc = checkout(`<input id="month" role="combobox" autocomplete="cc-exp-month" readonly>
      <input readonly autocomplete="cc-exp-year"><input readonly role="combobox" autocomplete="cc-csc">`);
    const group = doc.report(null)!.groups[0]!;
    expect(Object.keys(group.fields)).toEqual(["month"]);
    expect(await doc.fill(group, values)).toEqual({ ok: false, reason: "not_editable" });
    expect(byId("month").value).toBe("");
  });
  it("rechecks month pickers that change role when they become writable", async () => {
    const doc = checkout('<input id="month" role="combobox" autocomplete="cc-exp-month" readonly>');
    const month = byId("month");
    month.onfocus = () => {
      month.readOnly = false;
      month.setAttribute("autocomplete", "bday-month");
    };
    expect((await doc.fill(doc.report(null)!.groups[0]!, values)).ok).toBe(false);
    expect(month.value).toBe("");
  });
  it.each([
    ["Mes de vencimiento", "Año de vencimiento"],
    ["Mois d’expiration", "Année d’expiration"],
  ])("distinguishes split expiry labels starting with %s", async (month, year) => {
    const doc = checkout(
      `<input autocomplete="cc-number"><input id="m" aria-label="${month}"><input id="y" aria-label="${year}">`,
    );
    expect(await doc.fill(doc.report(null)!.groups[0]!, values)).toEqual({ ok: true });
    expect([byId("m").value, byId("y").value]).toEqual(["03", "2031"]);
  });
  it.each(["ММ/РР", "ММ/ГГ", "MM/RR"])("recognizes the expiry placeholder %s", (placeholder) => {
    render(`<input id="date" placeholder="${placeholder}">`);
    expect(paymentRole(byId("date"))).toBe("expiry");
  });
  it("requires all number segments to have explicit autocomplete", () => {
    const doc = checkout(
      '<input maxlength="4" autocomplete="cc-number">'.repeat(3) + '<input maxlength="4" name="card-number">',
    );
    expect(doc.report(null)!.groups[0]!.explicit).toEqual([]);
  });
  it("stops when a field loses explicit autocomplete on focus despite an unchanged label", async () => {
    const doc = checkout('<input id="cvv" autocomplete="cc-csc">');
    byId("cvv").addEventListener("focus", () => byId("cvv").removeAttribute("autocomplete"));
    expect(await doc.fill(doc.report(null)!.groups[0]!, values)).toMatchObject({ ok: false });
    expect(byId("cvv").value).toBe("");
  });
  it("uses nearby payment evidence for a generic number, excluding account fields", () => {
    const doc = checkout(
      '<form><input type="tel" maxlength="16" placeholder="Number"><input placeholder="MM/AA"><input placeholder="CVV"></form><form><input type="tel" placeholder="Account number"><input autocomplete="cc-exp"><input autocomplete="cc-csc"></form>',
    );
    const groups = doc.report(null)!.groups;
    expect(groups.map((g) => !!g.fields.number)).toEqual([true, false]);
  });
  it("matches an unlabeled adjacent month/year pair without filling birthday fields", async () => {
    const options = (count: number, start: number) =>
      '<option value=""></option>' +
      Array.from({ length: count }, (_, i) => "<option>" + String(start + i) + "</option>").join("");
    const month = options(12, 1),
      now = new Date().getFullYear(),
      year = options(8, now);
    const doc = checkout(
      '<input autocomplete="cc-number"><select id="m">' +
        month +
        '</select><select id="y">' +
        year +
        '</select><select id="dob">' +
        month +
        '</select><select id="birth-year">' +
        year +
        "</select>",
    );
    expect(await doc.fill(doc.report(null)!.groups[0]!, { ...values, year: String(now + 2) })).toEqual({ ok: true });
    expect(["m", "y", "dob", "birth-year"].map((k) => byId(k).value)).toEqual(["3", String(now + 2), "", ""]);
  });
  it("recognizes named months with zero-based values beside future years and ignores birth dates", async () => {
    const options = (labels: string[], start: number) =>
      '<option value=""></option>' +
      labels.map((label, i) => `<option value="${start + i}">${label}</option>`).join("");
    const now = new Date().getFullYear();
    const months = options("Jan Feb Mar Apr May Jun Jul Aug Sep Oct Nov Dec".split(" "), 0);
    const years = options([now, now + 1, now + 2].map(String), now);
    const doc =
      checkout(`<input autocomplete="cc-number"><select id="m">${months}</select><select id="y">${years}</select>
      <input id="b" autocomplete="bday" placeholder="ММ/РР"><input id="dob" placeholder="MM/RR">`);
    expect(await doc.fill(doc.report(null)!.groups[0]!, { ...values, year: String(now + 1) })).toEqual({ ok: true });
    expect(["m", "y", "b", "dob"].map((id) => byId(id).value)).toEqual(["2", String(now + 1), "", ""]);
  });
  it("fills explicit name parts and a network by displayed label", async () => {
    const doc = checkout(
      '<input id="first" autocomplete="cc-given-name"><input id="last" autocomplete="cc-family-name"><input autocomplete="cc-number"><select id="brand" autocomplete="cc-type"><option value=""></option><option value="1">Master Card</option><option value="2">Visa</option></select>',
    );
    expect(await doc.fill(doc.report(null)!.groups[0]!, { ...values, brand: "Mastercard" })).toEqual({ ok: true });
    expect(["first", "last", "brand"].map((key) => byId(key).value)).toEqual(["Test", "Example", "1"]);
  });
  it("skips transparent autofill mirrors inside Adyen-style frames", () => {
    const doc = checkout(
      '<input autocomplete="cc-number" data-fieldtype="encryptedCardNumber"><input autocomplete="cc-name" style="opacity:0"><input autocomplete="cc-exp" style="opacity:0">',
    );
    expect(Object.keys(doc.report(null)!.groups[0]!.fields)).toEqual(["number"]);
  });
  it.each([0, 3, 4, 6, 8, 10, 11])("rejects an isolated %i-digit number before offering any card details", (size) => {
    const doc = checkout(`<input autocomplete="cc-number" maxlength="${size}"><input autocomplete="cc-csc">`);
    expect(doc.report(null)!.groups).toEqual([]);
  });
  it("accepts a single number at the lower end of the desktop's supported range", async () => {
    const doc = checkout('<input id="pan" autocomplete="cc-number" maxlength="12">');
    const number = values.number.slice(0, 12);
    expect(await doc.fill(doc.report(null)!.groups[0]!, { number })).toEqual({ ok: true });
    expect(byId("pan").value).toBe(number);
  });
  it.each([
    [16, [4, 4, 4, 4]],
    [15, [4, 6, 5]],
  ] as const)("fills %i digits in one bound group", async (length, widths) => {
    const doc = checkout(
      widths.map((width, i) => '<input autocomplete="cc-number" id="s' + i + '" maxlength="' + width + '">').join(""),
    );
    const group = doc.report(null)!.groups[0]!;
    const number = values.number.slice(0, length);
    expect(await doc.fill(group, { number })).toEqual({ ok: true });
    const pieces = widths.map((_, i) => byId("s" + i).value);
    expect(pieces.map((p) => p.length)).toEqual(widths);
    expect(pieces.join("")).toEqual(number);
  });
  it("declines incompatible lengths and replacement segments before any writes", async () => {
    const doc = checkout('<input maxlength="4" autocomplete="cc-number">'.repeat(4));
    const group = doc.report(null)!.groups[0]!;
    expect((await doc.fill(group, { number: values.number.slice(1) })).ok).toBe(false);
    const segment = document.querySelectorAll("input")[2]!;
    segment.replaceWith(segment.cloneNode());
    expect((await doc.fill(group, values)).ok).toBe(false);
    expect([...document.querySelectorAll("input")].every((input) => input.value === "")).toBe(true);
  });
});

it("uses the same scoped payment name inline and on the toolbar, then rechecks it after focus", async () => {
  const doc = checkout(`<form><label>Name<input name="payment[name]"></label>
    <input autocomplete="cc-number"><input autocomplete="cc-exp"><input autocomplete="cc-csc"></form>`);
  const input = document.querySelector("input")!;
  expect(doc.isCardField(input)).toBe(true);
  const group = doc.report(null)!.groups[0]!;
  expect(group.fields.name).toBeDefined();
  expect(group.explicit).not.toContain("name");
  input.onfocus = () => input.form!.insertAdjacentHTML("beforeend", '<input name="shippingStreet">');
  expect((await doc.fill(group, values)).ok).toBe(false);
  expect(input.value).toBe("");
  expect(doc.isCardField(input)).toBe(false);
});

it("leaves a conflicting expiry mask or one too long for the control empty", () => {
  render(`<input id="ambiguous" placeholder="MM/YY" aria-label="Expiry MM-YYYY">
    <input id="short" maxlength="4" aria-label="Exp MM/YY">`);
  for (const id of ["ambiguous", "short"]) expect(cardValue(byId(id), "expiry", values)).toBeNull();
});

it("preserves a preselection made while a textual month prompt gains focus", async () => {
  const doc = checkout(`<select id="m" autocomplete=cc-exp-month><option value="-1">MM</option>
    <option value="0">January</option><option value="2">March</option></select>`);
  const month = byId<HTMLSelectElement>("m");
  month.onfocus = () => (month.value = "0");
  expect((await doc.fill(doc.report(null)!.groups[0]!, values)).ok).toBe(false);
  expect(month.value).toBe("0");
});
