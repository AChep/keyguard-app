import { code, expiry, local, number, type Checkout, type Expected } from "./cases.ts";

function checkout(id: string, html: string, expected: Expected[]): Checkout {
  return local("identifier/" + id, `<form>${html}</form>`, expected);
}

function securityCode(id: string, html: string, expected: "code" | null) {
  return checkout(id, number + expiry + html, ["number", "expiry", expected]);
}

const uuid = "20792bfc-9459-4477-9e24-a43c14a2bd3d";

export const identifierCases = [
  securityCode("uuid", `<label>Security number<input id="${uuid}" maxlength="4"></label>`, "code"),
  securityCode("counter", '<input id="input_37" aria-label="CID" placeholder="123" maxlength="3">', "code"),
  securityCode("generated-name", '<label>CVD<input name="field[27]" maxlength="4"></label>', "code"),
  securityCode("linked", '<label for=":r2:">CCV</label><input id=":r2:" maxlength="3">', "code"),
  securityCode("localized", `<input name="${uuid}" id="control-4" aria-label="Sicherheitscode">`, "code"),
  securityCode("indexed-code", '<label>CID<input name="cid_2" maxlength="4"></label>', "code"),
  securityCode(
    "nested-code",
    '<input aria-label="Verification value" name="payment[verification_value]" maxlength="3">',
    "code",
  ),
  securityCode(
    "payment-part",
    '<label>Security number<input name="payment.card.securityNumber" maxlength="4"></label>',
    "code",
  ),
  securityCode("generated-only", `<input id="${uuid}" name="input_25" placeholder="123" maxlength="3">`, null),
  securityCode("sample-only", '<input id="input-5" name="cardCode" placeholder="123" maxlength="3">', null),
  securityCode("identifier-only", '<input name="payment[verification_value]" maxlength="3">', null),
  securityCode("account-prefix", '<label>CID<input name="account[cid]" maxlength="4"></label>', null),
  securityCode("meaningful-id", '<input id="customer-37" name="input_3" aria-label="CID" maxlength="3">', null),
  securityCode("meaningful-name", '<input name="customerId" id=":r2:" aria-label="CVD" maxlength="4">', null),
  securityCode("meaningful-suffix", `<input id="${uuid}-pin" aria-label="CID" maxlength="4">`, null),
  securityCode("unknown", '<input name="zxq9" id="input-33" aria-label="CID" maxlength="4">', null),
  securityCode("otp", '<input id="input-12" aria-label="CID" autocomplete="one-time-code" maxlength="4">', null),
  securityCode("competing-label", '<label>PIN<input id="input-9" aria-label="CID" maxlength="4"></label>', null),
  securityCode("unconstrained", '<input name="field-7" placeholder="CID">', null),
  securityCode("indexed-label", '<input id="field_5" aria-label="CID 2" maxlength="4">', null),
  checkout(
    "competing",
    `${number}${expiry}<input id="control-1" aria-label="CID" maxlength="4"><input id="control-2" aria-label="CVD" maxlength="3">`,
    ["number", "expiry", null, null],
  ),
  checkout("constrained-number", `<label>Number<input type="tel" id="${uuid}"></label>${expiry}${code}`, [
    "number",
    "expiry",
    "code",
  ]),
  checkout("generic-name", `<input aria-label="Name" id="field_45">${number}${expiry}${code}`, [
    "name",
    "number",
    "expiry",
    "code",
  ]),
  checkout("contact-name", `<input aria-label="Name" id="field_45" name="customerName">${number}${expiry}${code}`, [
    null,
    "number",
    "expiry",
    "code",
  ]),
];
