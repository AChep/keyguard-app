// @vitest-environment happy-dom
import { afterEach, expect, it } from "vitest";
import { classifyPayments } from "../src/lib/content/paymentContext";
import { paymentRole, explicitPaymentRole } from "../src/lib/content/paymentClassifier";
import { byId, render } from "./support/dom";

afterEach(() => render(""));

function classify(html: string) {
  render(`<form>${html}</form>`);
  return classifyPayments(Array.from(document.querySelectorAll<HTMLInputElement | HTMLSelectElement>("input,select")));
}

it("reports independent competing roles without retaining labels, IDs or values", () => {
  const [decision] = classify(
    `<label>Private card number<input id="internalCvv" name="checkoutCvv" value="do-not-log"></label>`,
  );
  expect(decision!.role).toBe("number");
  expect(decision!.candidates.map((c) => c.role)).toEqual(["number", "code"]);
  expect(decision!.candidates[1]!.evidence.map((e) => e.source)).toEqual(["name", "id"]);
  expect(JSON.stringify(decision)).not.toMatch(/Private|internal|checkout|do-not-log/);
});

it("abstains on ties and narrow leads, irrespective of source order", () => {
  const decisions = classify(`<input name="ccNumber" id="cvv"><input name="cvv" id="ccNumber">
    <label>Expiry date<input aria-label="Card number"></label>`);
  for (const decision of decisions) {
    expect(decision.role).toBeNull();
    expect(decision.candidates).toHaveLength(2);
  }
});

it("preserves explicit hints and keeps provider evidence inferred", () => {
  const decisions = classify(`<input autocomplete="cc-name" data-stripe="number" placeholder="Card number">
    <input data-stripe="number"><input autocomplete="one-time-code" data-stripe="cvv">`);
  expect(decisions.map((d) => d.role)).toEqual(["name", "number", null]);
  expect(decisions[1]!.candidates[0]!.evidence[0]!.source).toBe("provider");
  expect(explicitPaymentRole(["cc-cvv"])).toBeUndefined();
});

it("uses only same-section corroboration for a constrained generic number", () => {
  const decisions = classify(`<input name="number" type="tel" autocomplete="section-a">
    <input autocomplete="section-b cc-exp"><input autocomplete="section-b cc-csc">
    <input name="pan" inputmode="numeric" autocomplete="section-b">`);
  expect(decisions.map((d) => d.role)).toEqual([null, "expiry", "code", "number"]);
  expect(decisions[3]!.candidates[0]!.evidence.map((e) => e.source)).toEqual(["name", "numericInput", "cardDetails"]);
});

it("leaves competing generic numbers unassigned", () => {
  const decisions = classify(`<input name="number" type="tel"><input autocomplete="cc-exp">
    <input name="pan" type="tel"><input autocomplete="cc-csc">`);
  expect(decisions.map((d) => d.role)).toEqual([null, "expiry", null, "code"]);
});

it("requires a unique constrained number in the same section as both details", () => {
  const details = '<input autocomplete="cc-exp"><input autocomplete="cc-csc">';
  for (const html of [
    '<input name="creditCard">',
    '<input name="debitCard" type="tel" autocomplete="section-b">',
    '<input aria-label="Número" maxlength="16"><input name="creditCard" type="tel">',
  ])
    expect(
      classify(details + html)
        .slice(2)
        .every((d) => d.role === null),
    ).toBe(true);
});

it("does not interpret unrelated card codes or owner contact fields as payment details", () => {
  const decisions = classify(`<input autocomplete="cc-number"><input autocomplete="cc-exp">
    <input name="discountCardCode" maxlength="4"><input name="cardOwnerAddress">`);
  expect(decisions.map((d) => d.role)).toEqual(["number", "expiry", null, null]);
});

it("distinguishes an issue date from an issuer prefix and respects explicit date roles", () => {
  const decisions = classify(`<input autocomplete="cc-number"><input name="issueDate" placeholder="MM/YY">
    <input name="issuerExpirationYear"><input name="startMonth" autocomplete="cc-exp-month">`);
  expect(decisions.map((d) => d.role)).toEqual(["number", null, "year", "month"]);
});

it("recognizes complementary cardholder hints without borrowing names from billing", () => {
  const decisions = classify(`<input autocomplete="billing given-name"><input autocomplete="billing family-name">
    <input autocomplete="family-name" aria-label="Name on card"><input autocomplete="cc-number">
    <input autocomplete="given-name" aria-label="Name on card">`);
  expect(decisions.map((d) => d.role)).toEqual([null, null, "family", "number", "given"]);
  expect(decisions[2]!.candidates[0]!.evidence[0]!.source).toBe("namePair");
});

it("recognizes reversed expiry controls with intervening checkboxes but declines competing sequences", () => {
  const select = (n: number, start: number) =>
    "<select>" + Array.from({ length: n }, (_, i) => `<option>${i + start}</option>`).join("") + "</select>";
  const month = select(12, 1);
  const form =
    select(4, new Date().getFullYear()) + '<input type="checkbox">' + month + '<input autocomplete="cc-number">';
  expect(classify(form).map((d) => d.role)).toEqual(["year", null, "month", "number"]);
  expect(classify(form + month).map((d) => d.role)).toEqual([null, null, null, "number", null]);
});

it.each(["libraryCardNumber", "idCardNumber", "membershipCardNumber", "insuranceCardNumber"])(
  "keeps %s out of payment candidates",
  (name) => {
    render(`<input id="field" name="${name}">`);
    expect(paymentRole(byId("field"))).toBeNull();
  },
);

it("keeps label and placeholder evidence when a rerender regenerates opaque IDs", () => {
  render(`<form><label>Card number<input></label><input name="month" placeholder="MM">
    <input name="year" placeholder="YY"><input aria-label="CVV"></form>`);
  const inputs = Array.from(document.querySelectorAll("input"));
  for (let i = 0; i < 10; i++) {
    for (const input of inputs) input.id = crypto.randomUUID();
    expect(classifyPayments(inputs).map((decision) => decision.role)).toEqual(["number", "month", "year", "code"]);
  }
});

it("attributes inferred roles to labels and keeps scores stable across regenerated IDs", () => {
  const html = `<label>Number<input type="tel"></label><input autocomplete="cc-exp"><input autocomplete="cc-csc">
    <fieldset><input autocomplete="cc-number"><input autocomplete="cc-exp">
    <input aria-label="CID" maxlength="4"><input placeholder="Name"></fieldset>`;
  const initial = classify(html);
  expect(initial.map((d) => d.role)).toEqual(["number", "expiry", "code", "number", "expiry", "code", "name"]);
  const controls = Array.from(document.querySelectorAll("input"));
  for (const id of [crypto.randomUUID(), crypto.randomUUID().toUpperCase(), "field[12]", "_r_2_", "control-17"]) {
    for (const i of [0, 5, 6]) {
      controls[i]!.id = id;
      expect(classifyPayments(controls)).toEqual(initial);
      controls[i]!.removeAttribute("id");
    }
  }
});

it("keeps conflicting and uncorroborated identifiers out of generic number matches", () => {
  const details = '<input autocomplete="cc-exp"><input autocomplete="cc-csc">';
  for (const attributes of [
    'id="input-1" name="reference" aria-label="Number"',
    'name="field_1" id="number"',
    'id="field-4" aria-label="Number" autocomplete="section-other"',
  ]) {
    expect(classify(`<input type="tel" ${attributes}>` + details)[0]!.role).toBeNull();
  }
});

const payment = '<input autocomplete="cc-number"><input autocomplete="cc-csc">';
const shared = '<input aria-label="Expiry date">';

it("requires a second card detail for a repeated expiry label without part hints", () => {
  const pair = shared + shared;
  const alone = classify('<input autocomplete="cc-number">' + pair);
  expect(alone.map((d) => d.role)).toEqual(["number", "expiry", "expiry"]);
  const dates = classify(payment + pair).slice(2);
  expect(dates.map((d) => d.role)).toEqual(["month", "year"]);
  for (const date of dates)
    expect(date.candidates[0]!.evidence).toContainEqual(expect.objectContaining({ source: "datePair" }));
});

it.each([
  shared + '<input aria-label="Expiry date" name="confirmExpiry">',
  shared + '<input aria-label="Expiry date" autocomplete="cc-exp">',
  shared + '<input aria-label="Expiry date" data-stripe="exp-month">',
  shared + '<input aria-label="Expiration date">',
  shared + '<input aria-label="Expiry date" autocomplete="section-other">',
  shared + '<input aria-label="Expiry date" autocomplete="bday-month">',
  shared + '<input aria-label="Expiry date" placeholder="MM/YY">',
  shared + '<input aria-label="Expiry date" pattern="[0-9]{2}/[0-9]{2}">',
  shared + '<input aria-label="Expiry date" name="month" placeholder="YY">',
  shared + '<input type="email">' + shared,
  shared.repeat(3),
  '<input aria-label="Expiry date" maxlength="4">'.repeat(2),
  '<input aria-label="Expiry date" placeholder="MM">'.repeat(2),
  "<fieldset>" + shared + "</fieldset><fieldset>" + shared + "</fieldset>",
])("does not infer a split date for competing evidence in %s", (html) => {
  for (const { candidates } of classify(payment + html))
    expect(candidates.flatMap((c) => c.evidence).some((e) => e.source === "datePair")).toBe(false);
});

it("keeps isolated localized date parts out of account and shipping forms", () => {
  expect(classify('<input aria-label="月"><input aria-label="年">').map((d) => d.role)).toEqual([null, null]);
  expect(
    classify(payment + '<input aria-label="月" name="shippingMonth"><input aria-label="年" name="shippingYear">').map(
      (d) => d.role,
    ),
  ).toEqual(["number", "code", null, null]);
});

it("requires independent evidence for a short code and a generic card number", () => {
  const weakCode = '<input maxlength="4" placeholder="CID">';
  const date = '<input autocomplete="cc-exp">';
  const number = '<input autocomplete="cc-number">';
  const results = classify(number + date + weakCode);
  expect(results[2]!.role).toBe("code");
  expect(results[2]!.candidates[0]!.evidence.map((e) => e.source)).toEqual(["placeholder", "cardDetails"]);
  expect(classify('<input type="tel" name="number">' + date + weakCode).map((d) => d.role)).toEqual([
    null,
    "expiry",
    null,
  ]);
  expect(classify(number + date + "<fieldset>" + weakCode + "</fieldset>")[2]!.role).toBeNull();
  expect(classify(number + date + '<input name="card[cid]" maxlength="16">')[2]!.role).toBeNull();
  expect(classify(number + date + '<input name="customer" placeholder="CID" maxlength="4">')[2]!.role).toBeNull();
  expect(classify(number + date + '<input name="card[cid]" autocomplete="one-time-code">')[2]!.role).toBeNull();
});

it("uses the code label as evidence and never the example digits", () => {
  const code = '<label>CID<input placeholder="123" maxlength="3"></label>';
  const number = '<input autocomplete="cc-number">';
  const date = '<input autocomplete="cc-exp">';
  const result = classify(code + number + date)[0]!;
  expect(result.role).toBe("code");
  expect(result.candidates[0]!.evidence.map((e) => e.source)).toEqual(["label", "cardDetails"]);
  expect(classify(code + number)[0]!.role).toBeNull();
  expect(classify(code + date)[0]!.role).toBeNull();
});

it.each(['name="card[verification_value]"', 'aria-label="Código de segurança"'])(
  "requires independent card details for %s",
  (hint) => {
    const code = `<input ${hint}>`;
    const number = '<input autocomplete="cc-number">';
    const date = '<input autocomplete="cc-exp">';
    expect(classify(number + code)[1]!.role).toBeNull();
    expect(classify(date + code)[1]!.role).toBeNull();
    expect(classify('<input type="tel" name="number">' + date + code).map((d) => d.role)).toEqual([
      null,
      "expiry",
      null,
    ]);
  },
);

it("does not borrow a date dropdown from another section or across unrelated fields", () => {
  const month = "<select>" + Array.from({ length: 12 }, (_, i) => `<option>${i + 1}</option>`).join("") + "</select>";
  const year = '<select autocomplete="cc-exp-year"></select>';
  expect(classify(payment + month + '<input type="email">' + year)[2]!.role).toBeNull();
  expect(classify(payment + month + '<select autocomplete="section-x cc-exp-year"></select>')[2]!.role).toBeNull();
  expect(classify(payment + month + year + month).map((d) => d.role)).toEqual(["number", "code", null, "year", null]);
});

it.each(["billing", "shipping"])("respects %s contact names even under misleading payment identifiers", (scope) => {
  const decisions = classify(`<input autocomplete="section-x ${scope} name" id="cardName">
    <input autocomplete="section-x ${scope} given-name" name="ccFirstName">
    <input autocomplete="section-x ${scope} family-name" id="cardLastName">
    <input autocomplete="section-x ${scope} cc-name">
    <input autocomplete="section-x ${scope} cc-given-name">
    <input autocomplete="section-x ${scope} cc-family-name">`);
  expect(decisions.map((d) => d.role)).toEqual([null, null, null, "name", "given", "family"]);
});

it("distinguishes exclusions, missing hints, weak evidence and ties", () => {
  const decisions = classify(`<input autocomplete=one-time-code name=cvv><input name=reference>
    <input aria-label="CID" maxlength=3><input id=cvv name=cardNumber>`);
  expect(decisions.map((d) => d.reason)).toEqual(["excluded", "noMatch", "weak", "ambiguous"]);
});

it("does not infer a whole expiry from a date with a day", () => {
  expect(
    classify(payment + '<input placeholder="DD/MM/YYYY"><input placeholder="YYYY-MM-DD">').map((d) => d.role),
  ).toEqual(["number", "code", null, null]);
});
