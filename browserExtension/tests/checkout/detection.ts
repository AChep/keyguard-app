import { code, expiry, local, name, negative, number, type Checkout, type Expected } from "./cases.ts";

function checkout(id: string, html: string, expected: Expected[]): Checkout {
  return local("detection/" + id, `<form>${html}</form>`, expected);
}

const months = Array.from(
  { length: 12 },
  (_, i) => `<option value="${i + 1}">${String(i + 1).padStart(2, "0")}</option>`,
).join("");
const years = "<option>2030</option><option>2031</option><option>2032</option>";
const preset = `<select name="expMonth">${months}</select><select name="expYear">${years}</select>`;
const inferred = '<input aria-label="Card number">';

export const detectionCases: Checkout[] = [
  checkout("hash", `<label>Debit card #<input type="tel"></label>${expiry}<input placeholder="CVV">`, [
    "number",
    "expiry",
    "code",
  ]),
  checkout("localized-no", `<input placeholder="No. kartu debit" maxlength="16">${code}${expiry}`, [
    "number",
    "code",
    "expiry",
  ]),
  checkout("card-only-identifier", `<input name="creditCard" maxlength="19">${name}${expiry}${code}`, [
    "number",
    "name",
    "expiry",
    "code",
  ]),
  checkout("constrained-label", `<label>Numéro<input inputmode="numeric"></label>${expiry}${code}`, [
    "number",
    "expiry",
    "code",
  ]),
  checkout(
    "card-code-with-selections",
    `${inferred}${preset}<label>Card code<input name="cardCode" maxlength="4"></label>`,
    ["number", null, null, "code"],
  ),
  checkout("card-code-with-date", `${inferred}${expiry}<label>Card Code<input name="card_code" type="tel"></label>`, [
    "number",
    "expiry",
    "code",
  ]),
  checkout(
    "card-owner",
    `<label>Card owner<input name="ccOwner"></label>${inferred}${preset}<input placeholder="Card verification #" maxlength="3">`,
    ["name", "number", null, null, "code"],
  ),
  checkout("ccv-number", `${inferred}${preset}<label>CCV number<input name="ccv"></label>`, [
    "number",
    null,
    null,
    "code",
  ]),
  checkout("start-and-end", `${inferred}<label>Valid from<input placeholder="MM/YY"></label>${expiry}${code}`, [
    "number",
    null,
    "expiry",
    "code",
  ]),
  checkout(
    "issue-mask",
    `<input name="issueDate" placeholder="MM / YYYY">${inferred}<input name="cardExpiry" placeholder="MM/YY">`,
    [null, "number", "expiry"],
  ),
  checkout(
    "unrelated-masks",
    `${number}<input aria-label="Delivery month" placeholder="MM/YY"><input name="shippingDate" placeholder="MM-YY">${code}`,
    ["number", null, null, "code"],
  ),
  checkout(
    "single-caption",
    `${inferred}<label>Expiration date<input name="expirationMonth" maxlength="2"></label><input name="expirationYear" maxlength="4">`,
    ["number", "month", "year"],
  ),
  checkout(
    "reversed-caption",
    `${inferred}<input aria-label="Expiry" name="expYear" placeholder="YY"><input name="expMonth" placeholder="MM">`,
    ["number", ["year", "31"], "month"],
  ),
  checkout(
    "zero-prompts",
    `${inferred}<select name="ccMonth"><option value="0"></option>${months}</select>
     <select name="ccYear"><option value="0"></option>${years}</select>`,
    ["number", ["month", "3"], "year"],
  ),
  checkout(
    "actual-zero",
    `${number}<select autocomplete="cc-exp-month"><option value="0">Jan</option><option value="2">Mar</option></select>
     <select autocomplete="cc-exp-year"><option value="0">2029</option><option value="2">2031</option></select>`,
    ["number", null, null],
  ),
  checkout(
    "no-expiration",
    `${number}<select name="ccMonth"><option value="0">No expiry</option>${months}</select>
     <select name="ccYear"><option value="0">None</option>${years}</select>`,
    ["number", null, null],
  ),
  checkout(
    "unrelated-code",
    `${number}${expiry}<input name="giftCardCode" maxlength="4"><input name="postalCode"><input name="coupon" placeholder="Code" maxlength="4">`,
    ["number", "expiry", null, null, null],
  ),
  negative("incomplete-card-hint", `<input name="debitCard" type="tel">${expiry}`, 2),
  negative("other-number", `<input name="customerReference" aria-label="Numéro" maxlength="16">${code}${expiry}`, 3),
  negative("gift-hash", `<label>Gift card #<input maxlength="16"></label>${expiry}${code}`, 3),
  negative("loyalty-hash", `<label>Membership card #<input maxlength="16"></label>${expiry}`, 2),
  negative("card-search", `<input type="search" aria-label="Credit card #">${code}${expiry}`, 3),
];
