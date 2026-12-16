import type { Checkout } from "./cases.ts";
import { embed, frame, hosted } from "./hosted.ts";
import { fields } from "./providers.ts";

// https://github.com/duckduckgo/duckduckgo-autofill/tree/e48654e14f81c8ee4bc96fd11635a818c1083599/test-forms
// The source files flatten the embedded forms into merchant markup. Recreate those boundaries
// on .test origins. Frame URLs and styles are synthetic. Keep the inactive autofill mirrors.
const stripeDate =
  '<input type="tel" name="exp-date" aria-label="Credit or debit card expiration date" placeholder="MM / YY" autocomplete="cc-exp">';
const stripeCode =
  '<input type="tel" name="cvc" aria-label="Credit or debit card CVC/CVV" placeholder="CVC" autocomplete="cc-csc">';
const stripeBundle = frame(
  "card",
  '<input type="tel" name="cardnumber" aria-label="Credit or debit card number" placeholder="Card number" autocomplete="cc-number">' +
    stripeDate +
    stripeCode,
  ["number", "expiry", "code"],
);
const recurly = frame(
  "recurly",
  `<input type="tel" id="recurly-hosted-field-input" autocomplete="cc-number" placeholder="···· ···· ···· ····" aria-label="···· ···· ···· ····">
   <input type="tel" autocomplete="cc-exp" placeholder="MM / YY" aria-label="MM / YY">
   <input type="tel" autocomplete="cc-csc" placeholder="CVC" aria-label="CVC">`,
  ["number", "expiry", "code"],
);

const kroger = [
  frame(
    "number",
    `<label>card number<input type="tel" name="cardNumber" id="credit-card-number" autocomplete="cc-number" maxlength="20"></label>
     <div aria-hidden="true" style="opacity:0">
       <input type="tel" name="cardExpirationMonth" autocomplete="cc-exp-month" placeholder="MM" maxlength="2">
       <input type="tel" name="cardExpirationYear" autocomplete="cc-exp-year" placeholder="YY" maxlength="2">
       <input type="tel" name="cardCVV" autocomplete="cc-csc" maxlength="4">
       <input name="firstName" autocomplete="cc-given-name"><input name="lastName" autocomplete="cc-family-name">
       <input name="zipCode" autocomplete="postal-code">
     </div>`,
    ["number", null, null, null, null, null, null],
  ),
  frame(
    "month",
    '<input type="tel" name="cardExpirationMonth" placeholder="MM" autocomplete="cc-exp-month" maxlength="2">',
    ["month"],
  ),
  frame(
    "year",
    '<input type="tel" name="cardExpirationYear" placeholder="YY" autocomplete="cc-exp-year" maxlength="2">',
    [["year", "31"]],
  ),
  frame("cvv", '<input type="tel" name="cardCVV" id="credit-card-cvv" autocomplete="cc-csc" maxlength="4">', ["code"]),
];

const wayfairName = '<input aria-label="Text input" autocomplete="cc-name" tabindex="-1" hidden>';
const wayfairNumber = '<input type="tel" aria-label="Card Number Input" autocomplete="cc-number" tabindex="-1" hidden>';
const wayfairExpiry = '<input type="tel" aria-label="Card expiration date" autocomplete="cc-exp" tabindex="-1" hidden>';
const wayfairCode = '<input type="tel" aria-label="Card Security Code" autocomplete="cc-csc" tabindex="-1" hidden>';

const everydayOil = [
  ["number", "cc-number", "Card number", "number"],
  ["name", "cc-name", "Name on card", "name"],
  ["expiry_month", "cc-exp-month", "", null],
  ["expiry_year", "cc-exp-year", "", null],
  ["expiry", "cc-exp", "Expiration date (MM / YY)", "expiry"],
  ["verification_value", "cc-csc", "Security code", "code"],
  ["issue_date", "off", "", null],
  ["issue_number", "off", "", null],
] as const;
const braintreeNumber = frame(
  "credit-card-number",
  '<label>Credit Card Number<input name="credit-card-number" type="tel" autocomplete="cc-number" maxlength="22"></label>',
  ["number"],
);

// Qobuz includes only iframe slots. The three inputs inside those slots are stand-ins.
const qobuzNumber = frame("cardNumber", '<input autocomplete="cc-number">', ["number"]);
const qobuzDate = frame("expiryDate", '<input autocomplete="cc-exp">', ["expiry"]);
const qobuzCvv = frame("cvv", '<input autocomplete="cc-csc">', ["code"]);
const ryanair = frame("cardNumber", '<div><label>Card number *</label><input type="tel" name="cardNumber"></div>', [
  null,
]);

export const duckDuckGoHosted: Checkout[] = [
  fields(
    "duckduckgo/everydayoil_checkout",
    everydayOil
      .filter(([, , , role]) => role)
      .map(([active]) =>
        frame(
          active,
          everydayOil
            .map(([id, token, placeholder]) => {
              const state =
                id === active
                  ? `placeholder="${placeholder}"`
                  : 'aria-hidden="true" tabindex="-1" style="width:1px;height:1px;padding:0;border:0"';
              return `<input name="${id}" autocomplete="${token}" inputmode="${id === "name" ? "text" : "numeric"}" ${state}>`;
            })
            .join(""),
          everydayOil.map(([id, , , role]) => (id === active ? role : null)),
        ),
      ),
  ),
  hosted(
    "duckduckgo/kroger_checkout",
    `<input name="First Name" autocomplete="given-name"><input name="Last Name" autocomplete="family-name">
     ${kroger.map((doc) => embed(doc)).join("")}
     <input name="First Name" autocomplete="billing cc-given-name"><input name="Last Name" autocomplete="billing cc-family-name">
     <input name="Address" autocomplete="billing address-line1">`,
    [null, null, ["name", "Ada"], ["name", "Lovelace"], null],
    kroger,
  ),
  // The source has empty selects. Supply the two test options in place of the provider script.
  hosted(
    "duckduckgo/opticsplanet_checkout",
    `<label>Gift Certificate<input name="op_order_checkout[GiftCertificate]" autocomplete="off"></label>
     ${embed(braintreeNumber)}
     <label>Expiration Month<select name="expiration-month"><option value=""></option><option>03</option></select></label>
     <label>Expiration Year<select name="expiration-year"><option value=""></option><option>2031</option></select></label>
     <label>CVV<input type="tel" name="cvv" autocomplete="cc-csc" maxlength="4"></label>`,
    [null, "month", "year", "code"],
    [braintreeNumber],
  ),
  hosted(
    "duckduckgo/qobuz_com_shopping_cart",
    `<input autocomplete="fake" readonly>${embed(qobuzNumber)}
     <input name="cardHolderName" id="checkoutCardHolderName" autocomplete="cc-name">
     <input name="cardHolderStreet" id="checkoutCardHolderAddressLine1" autocomplete="cc-address">
     <input name="cardHolderZip" id="checkoutCardHolderZip"><input name="cardHolderCity" id="checkoutCardHolderCity">
     <input name="cardHolderState" id="checkoutCardHolderState"><input name="tax_payer_id" id="taxPayerId">
     <input autocomplete="fake" readonly>${embed(qobuzDate)}<input autocomplete="fake" readonly>${embed(qobuzCvv)}`,
    [null, "name", null, null, null, null, null, null, null],
    [qobuzNumber, qobuzDate, qobuzCvv],
  ),
  hosted(
    "duckduckgo/quizlet_checkout",
    `<input name="first-name" id="first_name"><input name="last-name" id="last_name">
     ${embed(recurly, true)}<input name="postal_code" placeholder="99999">`,
    [null, null, null],
    [recurly],
  ),
  // The isolated cross-origin number field has no explicit card autocomplete token.
  hosted("duckduckgo/ryanair_cc-card-name", embed(ryanair), [], [ryanair], true),
  // stripeelements_checkout.html contains both a combined widget and individual elements.
  hosted(
    "duckduckgo/stripeelements_checkout/bundle",
    `<input id="example1-name" autocomplete="name"><input type="email" autocomplete="email">
     <input type="tel" autocomplete="tel">${embed(stripeBundle, true)}`,
    [null, null, null],
    [stripeBundle],
  ),
  fields(
    "duckduckgo/stripeelements_checkout/split",
    [
      frame(
        "number",
        `<input type="tel" name="cardnumber" aria-label="Credit or debit card number" placeholder="1234 1234 1234 1234" autocomplete="cc-number">
         <input name="cc-exp-month" autocomplete="cc-exp-month" style="opacity:0">
         <input name="cc-exp-year" autocomplete="cc-exp-year" style="opacity:0">
         <input name="cc-csc" autocomplete="cc-csc" style="opacity:0">`,
        ["number", null, null, null],
      ),
      frame("date", stripeDate + '<input name="cardnumber" autocomplete="cc-number" style="opacity:0">', [
        "expiry",
        null,
      ]),
      frame("code", stripeCode, ["code"]),
    ],
    '<input id="example2-address" autocomplete="address-line1"><input id="example2-zip" autocomplete="postal-code">',
    [null, null],
  ),
  fields("duckduckgo/thermoworks_checkout", [
    frame(
      "card-number",
      `<input id="card-number" aria-label="Credit Card Number" autocomplete="cc-number">
       <input id="autocomplete-card-code" autocomplete="cc-csc" style="opacity:0">
       <input id="autocomplete-card-expiry" autocomplete="cc-exp" style="opacity:0">
       <input id="autocomplete-card-name" autocomplete="cc-name" style="opacity:0">`,
      ["number", null, null, null],
    ),
    frame(
      "card-expiry",
      '<input id="card-expiry" aria-label="Expiration" placeholder="MM / YY" autocomplete="cc-exp">',
      ["expiry"],
    ),
    frame("card-name", '<input id="card-name" aria-label="Name on Card" autocomplete="cc-name">', ["name"]),
    frame("card-code", '<input id="card-code" aria-label="CVV" autocomplete="cc-csc">', ["code"]),
  ]),
  hosted(
    "duckduckgo/vulture_signup",
    `<input type="email" name="email" placeholder="Email"><input type="password" name="password" placeholder="Choose a password" autocomplete="on">
     <input name="firstName" placeholder="First Name"><input name="lastName" placeholder="Last Name">${embed(stripeBundle, true)}`,
    [null, null, null, null],
    [stripeBundle],
  ),
  fields("duckduckgo/wayfair_checkout", [
    frame(
      "name",
      '<input aria-label="Text input" placeholder="Name on Card" autocomplete="cc-name">' +
        wayfairNumber +
        wayfairCode +
        wayfairExpiry,
      ["name", null, null, null],
    ),
    frame(
      "number",
      '<input type="tel" aria-label="Card Number Input" placeholder="Card Number" autocomplete="cc-number">' +
        wayfairExpiry +
        wayfairCode +
        wayfairName,
      ["number", null, null, null],
    ),
    frame(
      "expiry",
      '<input type="tel" aria-label="Card expiration date" placeholder="MM/YY" autocomplete="cc-exp">' +
        wayfairNumber +
        wayfairCode +
        wayfairName,
      ["expiry", null, null, null],
    ),
    frame(
      "code",
      '<input type="tel" aria-label="Card Security Code" placeholder="CVC" autocomplete="cc-csc" maxlength="4">' +
        wayfairExpiry +
        wayfairNumber +
        wayfairName,
      ["code", null, null, null],
    ),
  ]),
];
