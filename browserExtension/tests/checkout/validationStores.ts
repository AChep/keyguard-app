import { local, type Checkout, type Expected } from "./cases.ts";

// Further reductions from Chromium's input HTML and corresponding output files.
// https://chromium.googlesource.com/chromium/src/+/7fde05bc399179ac589b6369960ac6f67271b564/components/test/data/autofill/heuristics/
// Keep control order, relevant labels, IDs, masks, option values and initial
// selections. Drop inactive payment methods and shift years into the test era.
function archived(source: string, html: string, expected: Expected[], card?: Checkout["card"]) {
  return local("archive/" + source, `<form>${html}</form>`, expected, { card });
}

const months = "January February March April May June July August September October November December".split(" ");
function monthOptions(format: "digits" | "names" | "index" | "number" | "long" = "digits") {
  return months
    .map((name, i) => {
      const padded = String(i + 1).padStart(2, "0");
      const value = format === "index" ? i : format === "long" || format === "number" ? i + 1 : padded;
      const label =
        format === "long" ? padded + " - " + name : format === "number" ? i + 1 : format === "digits" ? padded : name;
      return `<option value="${value}">${label}</option>`;
    })
    .join("");
}

const years = Array.from({ length: 11 }, (_, i) => `<option>${2029 + i}</option>`).join("");
const indexedYears = Array.from({ length: 12 }, (_, i) => `<option value="${i}">${2029 + i}</option>`).join("");
const blank = '<option value=""></option>';
const peapod = "/peapod/handler/iditarod/CheckoutRegistrationHandler.";
const billing = "/bodybuilding/commerce/order/purchase/CardPaymentInfoFormHandler.billingInfo.creditCard.";

export const storeCases: Checkout[] = [
  // 087_crbug_98286. "None" is a prompt, but the year already has a selection.
  archived(
    "087-verification",
    `<label>Name on the card:<input name="txtNameOnCreditCard" id="txtNameOnCreditCard"></label>
     <label>Card number:<input name="txtCreditCardNumber" id="txtCreditCardNumber"></label>
     <label>Expiration date:<select name="drpdwnExpirationMonth"><option value="00">None</option>${monthOptions("names")}</select></label>
     <select name="drpdwnExpirationYear"><option value="None">None</option><option selected>2029</option><option>2031</option></select>
     <label>VISA Card Verification #<input name="txtVisaVerificationNumber" maxlength="3"></label>`,
    ["name", "number", "month", null, "code"],
  ),
  // 088_crbug_98338. A gift card and an ordinary card share the checkout.
  archived(
    "088-store-card",
    `<input name="giftCardNumber2" maxlength="19"><input name="giftCardPin2" maxlength="4">
     <select id="cardType" name="cardType"><option value="">select</option><option value="Z">Store card</option><option value="V">Visa</option></select>
     <input id="cardNumber" name="cardNumber" maxlength="20">
     <select name="cardMonth"><option value="">select</option><option value="00">No Expiration</option>${monthOptions()}</select>
     <select name="cardYear"><option value="">select</option><option value="0000">No Expiration</option>${years}</select>`,
    [null, null, ["brand", "V"], "number", "month", "year"],
  ),
  // 103_checkout_peapod.com. Both blank date prompts have a nonempty value.
  archived(
    "103-peapod",
    `<input name="billZip" maxlength="5">
     <select name="${peapod}creditCardType"><option value="">-- Select Type --</option><option value="AMEX">American Express</option><option value="VISA">Visa</option></select>
     <input name="cardNum" id="creditCardNumber" maxlength="16"><input name="cid" id="creditCardCid" maxlength="4">
     <select name="${peapod}expirationMonth"><option value="0"></option>${monthOptions()}</select>
     <select name="${peapod}expirationYear"><option value="0"></option>${years}</select>
     <input name="cardName" maxlength="20">`,
    [null, ["brand", "VISA"], "number", "code", "month", "year", "name"],
  ),
  // 104_checkout_m_kohls.com. Treat the four-digit Credit Card ID next to
  // expiry as the card verification field. The archive marks it unknown.
  archived(
    "104-kohls-mobile",
    `<label>Card Type<select id="payment_id_kcmselectPMtype" name="paymentType"><option value="">Choose a card</option><option value="VISA">Visa</option></select></label>
     <label>Name on Card<input id="payment_id_kcmcrdName_Txt" name="nameOnCard"></label>
     <label>Card Number<input type="tel" id="payment_id_kcmcrdNumber_Txt" name="cardNumber" maxlength="16"></label>
     <select id="payment_id_kcmselct_expMonth" name="expMonth"><option value="">Month</option>${monthOptions("names")}</select>
     <select id="payment_id_kcmselct_expYear" name="expYear"><option value="">Year</option>${years}</select>
     <label>Credit Card ID<input type="tel" name="creditCardID" id="payment_id_kcmNPcrdId_Txt" maxlength="4"></label>`,
    [["brand", "VISA"], "name", "number", "month", "year", "code"],
  ),
  // 105_checkout_m_lowes.com
  archived(
    "105-lowes-mobile",
    `<input id="ccNum" name="cardNumber" placeholder="Credit card number">
     <input type="password" id="sCode" name="sCode" placeholder="Security Code">
     <select name="cardExpiryMonth" id="ccExpMonth"><option value="">MM</option>${monthOptions()}</select>
     <select name="cardExpiryYear" id="ccExpYear"><option value="">YYYY</option>${years}</select>`,
    ["number", "code", "month", "year"],
  ),
  // 111_checkout_virgin_america.com. Preserve the nonstandard wrapper hint and
  // zero-based option values. The visible year is the option label.
  archived(
    "111-virgin-america",
    `<div data-input-label="Card number"><label><input maxlength="16" autocomplete="on" name="creditCard"></label></div>
     <label>Cardholder's name<input autocomplete="on" name="cardholderName"></label>
     <select name="expireMonth"><option value="">Month</option>${monthOptions("index")}</select>
     <select name="expireYear"><option value="">Year</option>${indexedYears}</select>
     <label>CVV Number<input maxlength="4" autocomplete="on" name="securityNumber" inputmode="numeric"></label>
     <input name="nickname" autocomplete="on" placeholder="e.g. My Visa, Corporate card, etc">`,
    ["number", "name", ["month", "2"], ["year", "2"], "code", null],
  ),
  // 129_bug_465053
  archived(
    "129-business",
    `<input type="tel" placeholder="Card number" aria-label="Card number"><input type="tel" placeholder="MM" aria-label="MM" maxlength="2">
     <input type="tel" placeholder="YY" aria-label="YY" maxlength="2"><input type="tel" placeholder="CVC" aria-label="CVC" maxlength="4">
     <input placeholder="Cardholder name" aria-label="Cardholder name"><input name="ORGANIZATION" placeholder="Business name"><input name="RECIPIENT" placeholder="Name">`,
    ["number", "month", ["year", "31"], "code", "name", null, null],
  ),
  // 130_bug_465576
  archived(
    "130-numeric",
    `<select name="cardTypeSelect" id="cardTypeSelect"><option>Visa</option><option>MasterCard</option></select>
     <label>Card Number *<input type="number" name="creditCardNumber" id="creditCardNumber" inputmode="numeric" maxlength="19"></label>
     <select name="expirationMonth" id="expirationMonth"><option value="">mm</option>${monthOptions("number")}</select>
     <select name="expirationYear" id="expirationYear"><option value="">yyyy</option>${years}</select>
     <label>security code *<input type="number" name="cvNumber" id="cvNumber" inputmode="numeric" maxlength="6"></label>`,
    [null, "number", ["month", "3"], "year", "code"],
  ),
  // 131_bug_465587. Keep the preselected brand, month and year.
  archived(
    "131-bodybuilding",
    `<select name="${billing}creditCardType" id="creditCardType"><option value="visa" selected>Visa</option></select>
     <input name="cardholder" id="cardHolderName" maxlength="40"><input id="cardnumber" maxlength="16">
     <select name="${billing}expirationMonth" id="creditCardMonth">${monthOptions()}</select>
     <select name="${billing}expirationYear" id="creditCardYear">${years}</select>
     <label>CVC/CVV<input id="secureid"></label>`,
    [null, "name", "number", null, null, "code"],
  ),
  // 132_bug_469012
  archived(
    "132-issuer",
    `<label>Card Issuer<select name="cardissuer"><option value="">Select Card Type</option><option value="AMEX">American Express</option><option value="VISA">VISA</option></select></label>
     <label>Your cardnumber<input name="cardnumber" placeholder="Your 16 digit number"></label>
     <select id="expire_month" name="expire_month"><option value="">Month</option>${monthOptions("number")}</select>
     <select id="expire_year" name="expire_year"><option value="">Year</option>${years}</select>
     <input name="zip" id="postal_code">`,
    [["brand", "VISA"], "number", ["month", "3"], "year", null],
  ),
  // 135_bug_471831. Offscreen expiry mirrors must be left alone.
  archived(
    "135-mirrors",
    `<input type="email" id="email" placeholder="Email"><input id="card_number" type="tel" placeholder="Card number"><input id="cc-exp" placeholder="MM / YY">
     <select id="cc-exp-year" style="position:absolute;left:-10000px">${blank}${years}</select>
     <select id="cc-exp-month" style="position:absolute;left:-10000px">${blank}${monthOptions()}</select>
     <input id="cc-csc" type="tel" placeholder="CVC" maxlength="4"><input type="tel" name="phone" placeholder="(555) 123-1234">`,
    [null, "number", "expiry", null, null, "code", null],
  ),
  // 138_cc_checkout_united.com. Only the active credit-card panel.
  archived(
    "138-united",
    `<select aria-label="Select card type" name="CreditCardViewModels[0].CardTypeCode" id="CreditCardViewModels_0__CardTypeCode">${blank}<option value="VI">MileagePlus Visa</option><option value="VI">Visa</option></select>
     <label>Card number*<input name="CreditCardViewModels[0].CardNumber" id="CreditCardViewModels_0__CardNumber" maxlength="20"></label>
     <select aria-label="Expiration month" name="CreditCardViewModels[0].ExpMonth" id="CreditCardViewModels_0__ExpMonth">${blank}${monthOptions("long")}</select>
     <select aria-label="Year" name="CreditCardViewModels[0].ExpYear" id="CreditCardViewModels_0__ExpYear">${blank}${years}</select>
     <label>Security code*<input type="password" name="CreditCardViewModels[0].SecurityCode" id="CreditCardViewModels_0__SecurityCode" maxlength="4"></label>
     <label>Full name as it appears on your card*<input name="CreditCardViewModels[0].CardHolderName" id="CreditCardViewModels_0__CardHolderName" maxlength="35"></label>
     <input name="CreditCardViewModels[0].PostalCode" maxlength="10">`,
    [["brand", "VI"], "number", ["month", "3"], "year", "code", "name", null],
  ),
  // 151_ticketmaster.com. The only listed network in the saved form is Amex.
  archived(
    "151-ticketmaster",
    `<input type="tel" id="cc-num" name="new_credit_card_number" autocomplete="cc-number">
     <select autocomplete="cc-type" id="card-type" name="new_credit_card_type_id">${blank}<option value="100">American Express</option></select>
     <select autocomplete="cc-exp-month" id="cc-exp-month" name="new_credit_card_expire_month">${blank}${monthOptions("number")}</select>
     <select autocomplete="cc-exp-year" id="cc-exp-year" name="new_credit_card_expire_year">${blank}${years}</select>
     <input type="password" id="cc-security-code" name="new_credit_card_cin">
     <input autocomplete="billing given-name" id="cc_first_name" name="first_name"><input autocomplete="billing family-name" id="cc_last_name" name="last_name">
     <input autocomplete="billing postal-code" id="cc_postal_code" name="postal_code">`,
    ["number", ["brand", "100"], ["month", "3"], "year", "code", null, null, null],
    { brand: "Amex", number: "378282246310005", code: "0123" },
  ),
];

function unrelated(source: string, html: string, count: number) {
  return local("archive/" + source, `<form>${html}</form>`, Array<null>(count).fill(null), { refuse: "negative" });
}

export const storeNegatives = [
  unrelated(
    "140-nike",
    `<input name="fname" id="fname_apofpo" maxlength="35"><input name="lname" id="lname_apofpo" maxlength="35">
    <input name="address1Field" id="address1Field_apofpo"><input name="postalCodeField" id="postalCodeField_apofpo" maxlength="10">
    <select id="monthDob" name="monthDob"><option value="">MM</option>${monthOptions("number")}</select>
    <select id="dayDob" name="dayDob"><option value="">DD</option><option>1</option></select>
    <select id="yearDob" name="yearDob"><option value="">YYYY</option><option>2016</option></select>`,
    7,
  ),
  unrelated(
    "150-venus",
    `<input name="ctl00$searchterm" maxlength="40" placeholder="Search keyword or item #">
    <input name="ctl00$Body1$txtPasswordEmail" placeholder="Name@yourmail.com">
    <input name="ctl00$Body1$ucShippingAddress$txtFirstName"><input name="ctl00$Body1$ucShippingAddress$txtLastName">
    <input name="ctl00$Body1$ucShippingAddress$txtZip" maxlength="10">`,
    5,
  ),
  unrelated(
    "169-dominos",
    `<label>Postleitzahl<input id="customer-postcode" name="Customer.Postcode"></label>
    <label>Straßenname<input id="customer-street-name" name="Customer.Street"></label>
    <label>Hausnummer<input id="customer-street-no" name="Customer.StreetNo"></label>`,
    3,
  ),
  unrelated(
    "179-contact",
    `<label>姓\u3000\u3000名<input name="eformstw93_00001"></label><label>聯絡電話<input name="eformstw93_00002"></label>
    <label>電子郵件<input name="eformstw93_00005"></label><label>驗證碼<input id="verifycode" name="verifycode" maxlength="5"></label>`,
    4,
  ),
];
