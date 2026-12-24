import { local, type Checkout, type Expected } from "./cases.ts";
import { frame } from "./hosted.ts";
import { fields } from "./providers.ts";

// Independently reduced field layouts from historical merchant checkouts in Mozilla's corpus.
// https://github.com/mozilla-firefox/firefox/tree/021c73e978c5625016009da3207b27551749d4ac/browser/extensions/formautofill/test/fixtures/third_party
// Keep only the field signals under test. No captured pages, scripts or customer values.
// Dates use the test card's era. An already selected date must survive a fill.
function merchant(id: string, controls: string, expected: Expected[]): Checkout {
  return local("merchant/" + id, `<form>${controls}</form>`, expected);
}

const yearOptions = '<option value="">Year</option><option value="2031">2031</option>';
const shortYears = '<option value="">YY</option><option value="2031">31</option>';
const monthOptions = '<option value="">Month</option><option value="3">03</option>';
// Some stores use a nonempty string for the prompt, with no disabled attribute.
const monthPrompt = '<option value="Month">Month</option><option value="03">03</option>';
const yearPrompt = '<option value="Year">Year</option><option value="2031">2031</option>';

// Inkbox/{number,name,expiry,verification_value}.html. Each isolated field has
// copies of the other controls. Model the visually hidden copies as tiny boxes.
const hostedInputs = [
  ["number", "cc-number", "number"],
  ["name", "cc-name", "name"],
  ["expiry_month", "cc-exp-month", null],
  ["expiry_year", "cc-exp-year", null],
  ["expiry", "cc-exp", "expiry"],
  ["verification_value", "cc-csc", "code"],
  ["issue_date", "off", null],
  ["issue_number", "off", null],
] as const;
const inkbox = hostedInputs
  .filter(([, , role]) => role)
  .map(([current]) =>
    frame(
      current,
      "<style>[aria-hidden]{position:absolute;width:1px;height:1px;padding:0;border:0;clip-path:inset(50%)}</style>" +
        hostedInputs
          .map(
            ([key, token]) =>
              `<input name="${key}" autocomplete="${token}" ${key === current ? "" : 'aria-hidden="true" tabindex="-1"'}>`,
          )
          .join(""),
      hostedInputs.map(([key, , role]) => (key === current ? role : null)),
    ),
  );

export const merchantCases: Checkout[] = [
  // DirectAsda/Payment.html. The month and year each have a name and a placeholder.
  merchant(
    "asda",
    `<input type="tel" name="cardNumber" autocomplete="on"><input name="cardHolder" autocomplete="on">
    <input type="tel" name="cvv" autocomplete="on"><input type="tel" name="month" placeholder="MM">
    <input type="tel" name="year" placeholder="YY">`,
    ["number", "name", "code", "month", ["year", "31"]],
  ),
  // GlobalDirectAsda/Payment.html
  merchant(
    "asda-global",
    `<input type="tel" name="PaymentData.cardNum" placeholder="Card number" autocomplete="off">
    <select name="PaymentData.cardExpiryMonth" aria-label="Month">${monthOptions}</select>
    <select name="PaymentData.cardExpiryYear" aria-label="Year">${yearOptions}</select>
    <input type="tel" name="PaymentData.cvdNumber" placeholder="CVV" aria-label="Security code">`,
    ["number", ["month", "3"], "year", "code"],
  ),
  // Ebay/Checkout_Payment_FR.html
  merchant(
    "ebay-fr",
    `<input type="tel" autocomplete="cc-number"><input type="tel" autocomplete="cc-exp" placeholder="MM / AA">
    <input type="tel" autocomplete="cc-csc" maxlength="3" placeholder="3 ou 4 chiffres">
    <label>Prénom<input autocomplete="cc-given-name"></label><label>Nom<input autocomplete="cc-family-name"></label>`,
    ["number", "expiry", "code", ["name", "Ada"], ["name", "Lovelace"]],
  ),
  // Euronics/Payment.html. Keep the gift-card PAN, PIN and billing name separate.
  merchant(
    "euronics",
    `<input autocomplete="cc-number" maxlength="20">
    <label>Codice di sicurezza<input id="securityCode" maxlength="4"></label>
    <select autocomplete="cc-exp-month">${monthOptions}</select><select autocomplete="cc-exp-year">${yearOptions}</select>
    <input name="billing_giftCardFields_pan" maxlength="19"><input name="billing_giftCardFields_pin" maxlength="3">
    <input name="billingFirstName" autocomplete="new-password">`,
    ["number", "code", ["month", "3"], "year", null, null, null],
  ),
  // CDW/Checkout_BillingPaymentInfo.html. The CVV label also points at the month.
  merchant(
    "cdw",
    `<input id="firstName"><input id="lastName">
    <input id="creditCardNumber" maxlength="16" autocomplete="off">
    <label for="expiryMonth">Expiration Date</label><select id="expiryMonth">${monthOptions}</select>
    <select id="expiryYear">${shortYears}</select><label for="expiryMonth">CVV</label>
    <input id="CreditCardCvvText" maxlength="4">`,
    [null, null, "number", ["month", "3"], "year", "code"],
  ),
  // HomeDepot/Checkout_ShippingPayment.html. Model the inactive expiry inputs as hidden.
  merchant(
    "home-depot",
    `<div style="display:none"><input type="tel" tabindex="-1" autocomplete="cc-exp-month">
    <input type="tel" tabindex="-1" autocomplete="cc-exp-year"></div>
    <input type="tel" id="cardNumber" maxlength="26" placeholder="Enter credit card number">
    <select id="ccMonth"><option value="">Month</option><option value="object:19">03 - March</option></select>
    <select id="ccYear"><option value="">Year</option><option value="object:31">2031</option></select>
    <input id="cvv" type="tel"><input name="promoId">`,
    [null, null, "number", ["month", "object:19"], ["year", "object:31"], "code", null],
  ),
  // Sears/PaymentOptions.html. Bank details share the page with card controls.
  merchant(
    "sears",
    `<input name="maskedCardNumber" maxlength="16" placeholder="Card Number">
    <input name="creditCardPaymentName" placeholder="Name On Card"><input name="securityCode" placeholder="CVV">
    <select name="expMonth"><option value="">Month</option><option value="3">03-March</option></select>
    <select name="expYear">${yearOptions}</select><input name="maskedBankRoutingNumber"><input name="maskedCheckingAcctNumber">`,
    ["number", "name", "code", ["month", "3"], "year", null, null],
  ),
  // Staples/PaymentBilling.html. Labels reference names without matching ids.
  merchant(
    "staples",
    `<div><label for="cardNumber">Card Number</label><input name="cardNumber" autocomplete="off"></div>
    <div><label for="expDate">Expiration Date</label><input name="expDate" placeholder="MM/YY" autocomplete="off"></div>
    <div><label for="secCode">Security Code</label><br><input name="secCode" type="password" maxlength="4" autocomplete="off"></div>`,
    ["number", "expiry", "code"],
  ),
  // CostCo/Payment.html
  merchant(
    "costco",
    `<label for="account">Card number</label><input id="account" autocomplete="off">
    <label for="expire_month">Expiration Date</label><select id="expire_month">${monthPrompt}</select>
    <select id="expire_year">${yearPrompt}</select><input name="cc_cvc" maxlength="4" autocomplete="off">
    <input name="cc_nameoncard" autocomplete="off">`,
    ["number", "month", "year", "code", "name"],
  ),
  // NewEgg/BillingInfo.html, add-new-card section
  merchant(
    "newegg",
    `<input id="Card_HolderNameNew" maxlength="80">
    <label for="Card_CCNUMBERNEW">Card Number</label><input id="Card_CCNUMBERNEW" autocomplete="off">
    <select id="Card_exp_monthNew">${monthPrompt}</select><select id="Card_exp_yearNew">${yearPrompt}</select>
    <label for="cvv2code">Security Code (CVV2)</label><input id="cvv2code" maxlength="4">`,
    ["name", "number", "month", "year", "code"],
  ),
  // Lufthansa/Checkout_Payment.html
  merchant(
    "lufthansa",
    [0, 1, 2, 3]
      .map(
        (i) =>
          `<label>Card number block ${i + 1}<input name="FLIGHT_CC_NUMBER_0${i}" maxlength="4" autocomplete="off"></label>`,
      )
      .join("") +
      `<select name="FLIGHT_CC_EXPIRY_DATE_EXPIRY_MONTH_0"><option>01</option><option>03</option></select>
    <select name="FLIGHT_CC_EXPIRY_DATE_EXPIRY_YEAR_0"><option value="30">2030</option><option value="31">2031</option></select>
    <input name="FLIGHT_CC_SECURITY_CODE_00" maxlength="4" autocomplete="off">`,
    [["number", "4242"], ["number", "4242"], ["number", "4242"], ["number", "4242"], null, null, "code"],
  ),
  // Macys/Checkout_Payment.html
  merchant(
    "macys",
    `<input id="rc-payment-card-number" name="creditCard.cardNumber" autocomplete="off">
    <select name="creditCard.expMonth"><option>01</option><option>03</option></select>
    <select name="creditCard.expYear"><option>2030</option><option>2031</option></select>
    <input type="password" name="fake-password" autocomplete="off">
    <input name="creditCard.securityCode" maxlength="4"><input autocomplete="given-name"><input autocomplete="family-name">`,
    ["number", null, null, null, "code", null, null],
  ),
  // QVC/PaymentMethod.html. A single preselected expiry date and a separate gift card.
  merchant(
    "qvc",
    `<label for="txtNewCardNumber">Number:</label><input id="txtNewCardNumber" name="NewCardNumber" maxlength="20" autocomplete="off">
    <label for="selNewCard">Expiration Date:</label><select id="selNewCard"><option>02/2030</option><option>03/2031</option></select>
    <input name="SecurityCode" maxlength="5"><label>Card Number<input type="tel" name="txtQvcGiftCardNumber" maxlength="19"></label>
    <input name="txtQvcGiftCardSecurityIdNumber" maxlength="12">`,
    ["number", null, "code", null, null],
  ),
  // Walmart/Payment.html. The labels identify the cardholder despite generic name tokens.
  merchant(
    "walmart",
    `<label for="firstName">First name on card</label><input id="firstName" autocomplete="section-payment given-name">
    <label for="lastName">Last name on card</label><input id="lastName" autocomplete="section-payment family-name">
    <input inputmode="numeric" autocomplete="section-payment cc-number" maxlength="16">
    <select autocomplete="section-payment cc-exp-month"><option value="">MM</option><option value="03">03</option></select>
    <select autocomplete="section-payment cc-exp-year">${shortYears}</select>
    <input type="password" autocomplete="section-payment cc-csc" maxlength="3"><input autocomplete="section-payment tel">`,
    [["name", "Ada"], ["name", "Lovelace"], "number", "month", "year", "code", null],
  ),
  // OfficeDepot/Payment.html. Expiry controls and a gift card, without a payment number.
  local(
    "merchant/office-depot",
    `<form>
    <select name="paymentFormInfo.creditCardExpMonth"><option value=" ">--</option><option>03</option></select>
    <select name="paymentFormInfo.creditCardExpYear"><option value="">--</option><option value="31">2031</option></select>
    <input name="loyaltyID" maxlength="10">
    <label for="gcInput">Gift card or certificate number</label><input id="gcInput" type="tel" name="paymentFormInfo.storedValueCardNumber" maxlength="19">
    <input type="tel" name="paymentFormInfo.storedValueCardPin" maxlength="4"></form>`,
    [null, null, null, null, null],
    { refuse: "negative" },
  ),
  fields("merchant/inkbox", inkbox),
  // Public Bootstrap example, independent of the archived merchant forms.
  // https://getbootstrap.com/docs/5.3/examples/checkout/
  merchant(
    "bootstrap",
    `<input id="firstName"><input id="lastName"><input placeholder="Username"><input id="zip">
    <label>Name on card<input id="cc-name"></label><label>Credit card number<input id="cc-number"></label>
    <label>Expiration<input id="cc-expiration"></label><label>CVV<input id="cc-cvv"></label>`,
    [null, null, null, null, "name", "number", "expiry", "code"],
  ),
];
