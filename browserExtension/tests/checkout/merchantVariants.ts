import { code, expiry, local, name, number, type Checkout, type Expected } from "./cases.ts";

// Synthetic rewrites of common merchant controls. Keep account, address and
// verification controls in the same form to catch overly broad matches.
function variant(id: string, controls: string, expected: Expected[]): Checkout {
  return local("merchant-variant/" + id, `<form>${controls}</form>`, expected);
}

function withCode(id: string, control: string) {
  return variant(id, number + control + expiry, ["number", "code", "expiry"]);
}

const months =
  '<option value="">Choose</option>' + Array.from({ length: 12 }, (_, i) => `<option>${i + 1}</option>`).join("");
const years = '<option value="">Choose</option><option>2030</option><option>2031</option><option>2032</option>';

export const merchantVariants: Checkout[] = [
  withCode("spaced-code", '<label>C V C 2<input type="tel"></label>'),
  withCode("punctuated-code", '<input type="password" aria-label="C.V.V.">'),
  withCode("card-verification", '<input name="payment[cardVerificationValue]">'),
  withCode("card-security", '<label>Credit card security number<input type="tel"></label>'),
  withCode("card-value", '<input id="ccSecurityValue">'),
  withCode("short-code", '<input name="cardSecCode">'),
  withCode("identification", '<input name="creditCard.cid">'),
  withCode("security-number", '<input type="tel" aria-label="Security number" maxlength="3">'),
  withCode("short-cid", '<input placeholder="CID" maxlength="4">'),
  withCode("verification-abbreviation", '<label>CCV<input maxlength="3"></label>'),
  variant(
    "printed-name",
    `<input autocomplete="name"><label>Name as printed on your card<input></label>${number}${expiry}`,
    [null, "name", "number", "expiry"],
  ),
  variant("name-as-shown", `${number}<input placeholder="Name as it appears on the card">${code}`, [
    "number",
    "name",
    "code",
  ]),
  variant("full-name", `${number}<input name="ccFullName"><input name="billingFullName">${expiry}`, [
    "number",
    "name",
    null,
    "expiry",
  ]),
  variant("short-expiry", `${number}${code}<input name="exp_date" maxlength="5">`, ["number", "code", "expiry"]),
  variant("valid-thru", `${number}<input aria-label="Valid thru">${code}`, ["number", "expiry", "code"]),
  variant("month-options", `${number}<select>${months}</select><select autocomplete="cc-exp-year">${years}</select>`, [
    "number",
    ["month", "3"],
    "year",
  ]),
  variant("year-options", `${number}<select>${years}</select><select name="expMonth">${months}</select>`, [
    "number",
    "year",
    ["month", "3"],
  ]),
  variant(
    "quantity",
    `${number}<select name="quantity">${months}</select><select autocomplete="cc-exp-year">${years}</select>`,
    ["number", null, "year"],
  ),
  variant(
    "unrelated-dates",
    `${number}<select name="deliveryMonth">${months}</select><select autocomplete="cc-exp-year">${years}</select>`,
    ["number", null, "year"],
  ),
  variant(
    "other-codes",
    `${number}${expiry}<input name="pin" maxlength="4"><input name="accountVerificationCode" maxlength="4"><input aria-label="Social Security Number" maxlength="4"><input placeholder="Verification number" maxlength="4">`,
    ["number", "expiry", null, null, null, null],
  ),
  variant(
    "other-identifiers",
    `${number}${expiry}<input name="cid"><input name="customerId" maxlength="4"><input name="securityNumber" autocomplete="one-time-code" maxlength="4">`,
    ["number", "expiry", null, null, null],
  ),
  variant("weak-code-no-expiry", `${number}${name}<input aria-label="Security number" maxlength="4">`, [
    "number",
    "name",
    null,
  ]),
  variant(
    "competing-codes",
    `${number}${expiry}<input placeholder="CID" maxlength="4"><input placeholder="Security number" maxlength="3">`,
    ["number", "expiry", null, null],
  ),
  variant("explicit-code-wins", `${number}${expiry}<input placeholder="CID" maxlength="4">${code}`, [
    "number",
    "expiry",
    null,
    "code",
  ]),
  variant(
    "distractors",
    `${number}${expiry}<input name="giftCardSecurityValue"><input aria-label="Name as printed on your ticket"><input name="rewardsCardVerificationCode">`,
    ["number", "expiry", null, null, null],
  ),
];
