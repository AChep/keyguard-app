import {
  code,
  expiry,
  local,
  name,
  number,
  standard,
  type Checkout,
  type CheckoutDocument,
  type Expected,
} from "./cases.ts";
import { embed, frame, hosted } from "./hosted.ts";

export function fields(id: string, children: CheckoutDocument[], before = "", expected: Expected[] = []) {
  return hosted(id, before + children.map((c) => embed(c)).join(""), expected, children);
}
const pan = frame("pan", number, ["number"]);
const date = frame("date", expiry, ["expiry"]);
const cvv = frame("cvv", code, ["code"]);

// Reduced from https://flow-demo.sandbox.checkout.com/ . Preserve nonstandard tokens
// and the order of the controls. Leave out the provider's off-screen duplicates.
const flow = [
  frame(
    "holder",
    '<input autocomplete="cc-name" name="cardholder-name" placeholder="Jordan Smith" aria-label="Cardholder name">',
    ["name"],
  ),
  frame(
    "pan",
    '<input autocomplete="cc-number" name="card-number" inputmode="numeric" maxlength="23" placeholder="1234 1234 1234 1234" aria-label="Card number">',
    ["number"],
  ),
  frame(
    "date",
    '<input autocomplete="cc-expiry-date" name="card-expiry-date" inputmode="numeric" placeholder="MM/YY" aria-label="Expiry date">',
    ["expiry"],
  ),
  frame(
    "code",
    '<input autocomplete="cc-cvv" name="card-cvv" inputmode="numeric" placeholder="CVV" aria-label="Security code">',
    ["code"],
  ),
];

// https://docs.worldpay.com/access/products/checkout/web/card-only
const worldpay = [
  frame("pan", '<input autocomplete="cc-number" aria-label="Card number" placeholder="Card Number">', ["number"]),
  frame("date", '<input autocomplete="cc-exp" aria-label="Expiry date" placeholder="MM/YY">', ["expiry"]),
];
const worldpayCode = frame("code", '<input autocomplete="cc-csc" aria-label="Security code" placeholder="123">', [
  "code",
]);

// https://mollie.github.io/components-examples/ examples 1 and 4. Other card
// controls sit behind or below the visible field within each one-line frame.
function mollieField(key: string, field: string, role: Expected, mirrors: string[]) {
  const hidden = mirrors
    .map((token) => `<input autocomplete="cc-${token}" type="${token === "name" ? "text" : "number"}">`)
    .join("");
  return frame(
    key,
    `<style>body{margin:0}input{display:block;height:18px}aside{position:absolute;top:0;z-index:-1;opacity:0}</style>
    <form>${field}<aside><input autocomplete="false" aria-label="hidden-input">${hidden}</aside></form>`,
    [role, null, ...mirrors.map(() => null)],
  );
}
const mollie = [
  mollieField("holder", '<input autocomplete="cc-name" aria-label="Card holder">', "name", [
    "number",
    "csc",
    "exp-month",
    "exp-year",
  ]),
  mollieField("pan", '<input autocomplete="cc-number" aria-label="Card number" inputmode="numeric">', "number", [
    "name",
    "csc",
    "exp-month",
    "exp-year",
  ]),
  mollieField("expiry", '<input autocomplete="cc-exp" aria-label="Expiry date" placeholder="MM / YY">', "expiry", [
    "name",
    "number",
    "csc",
  ]),
  mollieField("cvc", '<input autocomplete="cc-csc" aria-label="CVV" name="cvc">', "code", [
    "name",
    "number",
    "exp-month",
    "exp-year",
  ]),
];
const contact = ["Email", "Phone", "Address", "Zip code", "City"]
  .map((label) => `<label>${label}<input></label>`)
  .join("");
const linkOtp = Array.from(
  { length: 6 },
  (_, i) =>
    `<input ${i === 0 ? 'autocomplete="one-time-code"' : ""} aria-label="Security code character ${i + 1}" maxlength="1">`,
).join("");

const link = frame("link", linkOtp, Array<null>(6).fill(null));
const square = frame("card", standard + '<input autocomplete="postal-code" placeholder="ZIP">', [
  "number",
  "expiry",
  "code",
  null,
]);

export const providerCases: Checkout[] = [
  fields("provider/checkout-flow", flow),
  fields("provider/worldpay-optional-cvc", worldpay),
  fields("provider/worldpay-cvc", [...worldpay, worldpayCode]),
  fields("provider/mollie-components", mollie),
  fields("provider/mollie-address", mollie, contact, [null, null, null, null, null]),
  // The Link challenge from https://paymentcheckout.dev/playgrounds/stripe/checkout/
  { ...hosted("provider/stripe-link-otp", embed(link, true), [], [link]), refuse: "negative" },

  // Integration models. The SDKs and their internal markup are not part of these fixtures.
  // https://developer.paypal.com/expanded/card-fields
  fields(
    "provider/paypal-billing",
    [pan, date, cvv],
    '<input autocomplete="billing given-name"><input autocomplete="billing family-name"><input autocomplete="billing postal-code">',
    [null, null, null],
  ),
  // https://developer.squareup.com/reference/sdks/web/payments/card-payments
  hosted("provider/square-postal", embed(square, true), [], [square]),
  // https://docs.adyen.com/payment-methods/cards/custom-card-integration/
  local(
    "provider/adyen-split",
    '<input data-fieldtype="encryptedCardNumber"><input data-fieldtype="encryptedExpiryMonth"><input data-fieldtype="encryptedExpiryYear" maxlength="2"><input data-fieldtype="encryptedSecurityCode">',
    ["number", "month", ["year", "31"], "code"],
  ),
  // Simulated Indian checkout with separate cardholder, card and domestic verification fields.
  local(
    "provider/razorpay-style",
    '<input name="card[name]" placeholder="Name on card"><input name="card[number]" aria-label="Card number" inputmode="numeric"><input name="card[expiry]" placeholder="MM/YY"><input type="password" name="card[cvv]" placeholder="CVV"><input type="tel" autocomplete="tel">',
    ["name", "number", "expiry", "code", null],
  ),
  // https://developer.paypal.com/braintree/docs/guides/hosted-fields/styling/javascript/v3
  fields(
    "provider/braintree-postal",
    [pan, date, cvv, frame("zip", '<input autocomplete="postal-code">', [null])],
    name,
    ["name"],
  ),
];

const inside = frame(
  "inner",
  "<fieldset>" + embed(pan) + embed(date) + embed(cvv) + "</fieldset>",
  [],
  "https://shop.test",
);
const foreign = frame("outside", inside.html, [], "https://unrelated.test");
const siblingDate = frame("expiry", expiry, ["expiry"], "https://dates.provider.test");
const siblingCode = frame("cvv", code, ["code"], "https://cvv.provider.test");
const hidden = frame("old", number, [null]);

function tinyNumberFrame(id: string, attributes: string, control: string) {
  const copy = `<input autocomplete="cc-number" style="width:1px;height:1px;padding:0;border:0" ${attributes}>`;
  return frame(id, copy + control, [null, null]);
}

export const frameCases: Checkout[] = [
  hosted("frames/merchant-wrapper", name + embed(inside, true), ["name"], [inside, pan, date, cvv]),
  hosted("policy/foreign-wrapper", embed(foreign, true), [], [foreign, pan, date, cvv], true),
  hosted("policy/merchant-security-code", code + embed(pan) + embed(date), [null], [pan, date], true),
  fields("frames/three-subdomains", [pan, siblingDate, siblingCode]),
  // Each extra frame contains a second number that is too ambiguous to ignore.
  fields("frames/ambiguous-number-copies", [
    pan,
    tinyNumberFrame("focusable", 'aria-hidden="true"', name),
    tinyNumberFrame("unmarked", 'tabindex="-1"', expiry),
    tinyNumberFrame("occupied", 'aria-hidden="true" tabindex="-1" value="existing"', code),
  ]),
  hosted(
    "frames/hidden-checkout",
    `<div hidden>${embed(hidden)}</div>${embed(pan)}${embed(date)}`,
    [],
    [hidden, pan, date],
  ),
];
