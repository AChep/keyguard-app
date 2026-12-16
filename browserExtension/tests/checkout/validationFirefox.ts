import { local, type Checkout, type Expected } from "./cases.ts";

// Reduced from archived forms, excluding generated examples. Case IDs give the
// subdirectory and filename under data/ without the .html extension.
// https://github.com/Firefox-AI/form-autofill/tree/e80f290ac4136a52ce576692ad017bfa35bc32a3/data
// Keep labels, active fields, relevant neighbors, selected defaults and option
// encodings. Collapse associated labels, shorten generated IDs and choice lists,
// shift years and replace personal examples. Model inactive mirrors explicitly.
// Source annotations are for review only and never enter the test DOM.
function capture(source: string, html: string, expected: Expected[]): Checkout {
  return local("firefox/" + source, `<form>${html}</form>`, expected);
}

export const firefoxCrawl = [
  // Use distinct digits per segment. The hidden merchant PAN must remain blank.
  local(
    "firefox/common_crawl/CC_commoncrawl_70097819",
    `<form><select name="cardType"><option value="0">Card Type</option><option value="1">Visa</option><option value="2">MasterCard</option></select>
     <input type="hidden" name="pan">
     <input id="input-card-number1" maxlength="4" placeholder="0000">
     <input id="input-card-number2" maxlength="4" placeholder="0000">
     <input id="input-card-number3" maxlength="4" placeholder="0000">
     <input id="input-card-number4" maxlength="4" placeholder="0000">
     <select name="Ecom_Payment_Card_ExpDate_Month" id="expdate_month"><option value="0">Month</option><option>03</option></select>
     <select name="Ecom_Payment_Card_ExpDate_Year" id="expdate_year"><option value="0">Year</option><option>2031</option></select>
     <label>Security Code<input name="cv2" maxlength="3" placeholder="000"></label></form>`,
    [
      ["brand", "1"],
      null,
      ["number", "4000"],
      ["number", "0566"],
      ["number", "5566"],
      ["number", "5556"],
      "month",
      "year",
      "code",
    ],
    { card: { number: "4000056655665556" } },
  ),
  capture(
    "common_crawl/CC_commoncrawl_09d23643",
    `<label>Card number<input name="card-number" maxlength="16"></label>
     <label>Expiry Month<select name="expiration-mm"><option></option><option>03</option></select></label>
     <label>Expiry Year<select name="expiration-yy"><option></option><option>31</option></select></label>
     <label>Security code<input name="security-code" maxlength="4" minlength="3"></label>
     <label>Billing Country<select name="billing-country"></select></label>`,
    ["number", "month", ["year", "31"], "code", null],
  ),
  capture(
    "common_crawl/CC_commoncrawl_3c57e5c3",
    `<label>*Card Number<input name="cc_number" id="cc-num" placeholder="Enter number with no spaces or dashes" aria-label="credit card number"></label>
     <label>*Expiration Date<select name="cc_exp_month" id="exp-month"><option value="1">01 - January</option><option value="3">03 - March</option></select></label>
     <select name="cc_exp_year" id="exp-year"><option>2029</option><option>2031</option></select>
     <label>*Security Code<input name="cc_cid" id="cc-cvc" aria-label="credit card security code"></label>
     <label>*First name<input name="firstname" id="first-name" aria-label="first name"></label>
     <label>*Last name<input name="lastname" id="last-name" aria-label="last name"></label>`,
    ["number", null, null, "code", null, null],
  ),
  // The cardholder’s document number is separate from the card number.
  capture(
    "common_crawl/CC_commoncrawl_4eac696c",
    `<label>Número do cartão<input type="tel" id="card-number" autocomplete="cc-number"></label>
     <label>valid. (MM/AA)<input type="tel" id="due-date" autocomplete="cc-exp"></label>
     <label>CVV<input type="tel" id="cvv-number" autocomplete="cc-csc"></label>
     <label>Nome impresso no cartão<input id="printed-name" autocomplete="cc-name"></label>
     <label>CPF do titular<input id="document" autocomplete="cc-doc"></label>`,
    ["number", "expiry", "code", "name", null],
  ),
  // The alternative bank transfer fields are not payment card targets.
  capture(
    "common_crawl/CC_commoncrawl_6e25ff9c",
    `<label>Card Number required<input name="Payment[account]" id="payment-card-number-add-payment-modal" autocomplete="off" inputmode="numeric" pattern="[0-9]*"></label>
     <label>Expiration Date required<select name="Payment[expiry][month]" id="payment-exp-month-add-payment-modal"><option value="11">11 - November</option><option value="03">03 - March</option></select></label>
     <select name="Payment[expiry][year]" id="payment-exp-year-add-payment-modal" aria-label="Expiration year"><option>2029</option><option>2031</option></select>
     <label>CVV required<input name="Payment[csc]" id="payment-cvv-add-payment-modal" autocomplete="off" inputmode="numeric" pattern="[0-9]*"></label>
     <label>Routing Number required<input name="Payment[routing_no]" id="payment-routing-number-add-payment-modal" autocomplete="off"></label>
     <label>Account Number required<input name="Payment[account_no]" id="payment-account-number-add-payment-modal" autocomplete="off"></label>`,
    ["number", null, null, "code", null, null],
  ),
  capture(
    "common_crawl/CC_commoncrawl_92febb56",
    `<input name="card_number" autocomplete="off" placeholder="Card number" title="Invalid Card Number">
     <select name="card_exp_month"><option>1</option><option>3</option></select>
     <select name="card_exp_year"><option>2029</option><option>2031</option></select>
     <input name="card_cvc" autocomplete="off" placeholder="CVV">`,
    ["number", null, null, "code"],
  ),
  capture(
    "common_crawl/CC_commoncrawl_c3727ec6",
    `<label>Total<input id="input_4_5" readonly></label>
     <label>Card Number<input name="input_18.1" id="input_4_18_1" autocomplete="off" title="Only digits are allowed" pattern="[0-9]*"></label>
     <label>Month<select name="input_18.2[]" id="input_4_18_2_month"><option value="">Month</option><option value="3">03</option></select></label>
     <label>Year<select name="input_18.2[]" id="input_4_18_2_year"><option value="">Year</option><option>2031</option></select></label>
     <label>Security Code<input name="input_18.3" id="input_4_18_3" autocomplete="off" title="Only digits are allowed" pattern="[0-9]*"></label>
     <label>Cardholder Name<input name="input_18.5" id="input_4_18_5"></label>`,
    [null, "number", ["month", "3"], "year", "code", "name"],
  ),
  capture(
    "common_crawl/CC_commoncrawl_c67e56fc",
    `<label>Phone<input type="tel" id="input_8_6"></label>
     <label>Credit Card<input name="input_7.1" id="input_8_7_1" autocomplete="off" title="Only digits are allowed" pattern="[0-9]*"></label>
     <label>Expiration Date<select name="input_7.2[]" id="input_8_7_2_month"><option value="">Month</option><option value="3">03</option></select></label>
     <select name="input_7.2[]" id="input_8_7_2_year"><option value="">Year</option><option>2031</option></select>
     <label>Security Code<input name="input_7.3" id="input_8_7_3" autocomplete="off" title="Only digits are allowed" pattern="[0-9]*"></label>
     <label>Cardholder Name<input name="input_7.5" id="input_8_7_5"></label>`,
    [null, "number", ["month", "3"], "year", "code", "name"],
  ),
  capture(
    "common_crawl/CC_commoncrawl_c96c5359",
    `<label>Card number<input type="tel" name="CARD_NUMBER" autocomplete="cc-number" placeholder="Enter numbers only" aria-label="Card number"></label>
     <label>Account holder name<input name="CARD_HOLDER" autocomplete="cc-name" placeholder="Enter name printed on the card"></label>
     <label>Month<select name="CARD_EXPIRY_MONTH" autocomplete="cc-exp-month"><option value="">MM</option><option>03</option></select></label>
     <label>Year<select name="CARD_EXPIRY_YEAR" autocomplete="cc-exp-year"><option value="">YY</option><option value="2031">31</option></select></label>
     <input name="CARD_CVV" autocomplete="cc-csc" inputmode="numeric" placeholder="CVV" aria-label="CVV">`,
    ["number", "name", "month", "year", "code"],
  ),
  capture(
    "common_crawl/CC_commoncrawl_ec296430",
    `<label>Número de la tarjeta<input type="tel" name="CARD_NUMBER" autocomplete="cc-number" placeholder="Introduce solo números" aria-label="Número de la tarjeta"></label>
     <label>Nombre del titular<input name="CARD_HOLDER" autocomplete="cc-name" placeholder="Introduce el nombre impreso en la tarjeta"></label>
     <label>Mes<select name="CARD_EXPIRY_MONTH" autocomplete="cc-exp-month"><option value="">MM</option><option>03</option></select></label>
     <label>Año<select name="CARD_EXPIRY_YEAR" autocomplete="cc-exp-year"><option value="">AA</option><option value="2031">31</option></select></label>
     <input name="CARD_CVV" autocomplete="cc-csc" inputmode="numeric" placeholder="CVV" aria-label="CVV">`,
    ["number", "name", "month", "year", "code"],
  ),
  capture(
    "common_crawl/CC_habitatmag_5ceee5c6",
    `<label>Card Number<input name="ccnumber" maxlength="18" placeholder="Card Number" pattern="[0-9]*"></label>
     <label>Expiration Date<select name="ccmonth"><option value="">Month</option><option>03</option></select></label>
     <label>Year<select name="ccyear"><option value="">Year</option><option>2031</option></select></label>
     <label>CVV Code<input name="ccv" maxlength="4" placeholder="CVV Code" pattern="[0-9]*"></label>`,
    ["number", "month", "year", "code"],
  ),
  capture(
    "common_crawl/CC_soulawakeningaca_20d98624",
    `<label>Card number *<input type="tel" name="ppcp-credit-card-gateway-card-number" autocomplete="cc-number" inputmode="numeric" placeholder="Card number"></label>
     <label>Expiry (MM/YY) *<input type="tel" name="ppcp-credit-card-gateway-card-expiry" autocomplete="cc-exp" inputmode="numeric" placeholder="MM / YY"></label>
     <label>CVV *<input type="tel" name="ppcp-credit-card-gateway-card-cvc" autocomplete="off" inputmode="numeric" maxlength="4" placeholder="CVV"></label>`,
    ["number", "expiry", "code"],
  ),
  // The year control had only a prompt. Supply the test year.
  capture(
    "common_crawl/CC_tandcs_88683244",
    `<input name="card[number]" id="card-number" placeholder="Card Number *">
     <input name="card[ccv]" id="cvv" placeholder="Security Code *">
     <select name="card[month]"><option value="">Month *</option><option value="03">March</option></select>
     <select name="card[year]" id="year_select_twig"><option value="">Year *</option><option>2031</option></select>
     <input name="person[name][first]" placeholder="First Name *">`,
    ["number", "code", "month", "year", null],
  ),
];

export const firefoxTesting = [
  // The displayed MM / YY caption differs from the input's accessible name.
  capture(
    "testing/EN_B103b",
    `<div>Card number<input id="card_number" name="cc-number" aria-label="Card ending in"></div>
     <div>MM / YY<input id="card_expiration" name="cc-exp" aria-label="Month / Year" maxlength="7"></div>
     <div>CVC<input id="card_cvc" name="cvc" aria-label="CVC Number" maxlength="4"></div>
     <label>First Name *<input name="firstName" id="first-name" maxlength="40"></label>
     <label>Last Name *<input name="lastName" id="last-name" maxlength="40"></label>
     <label>Zip Code *<input name="zip" maxlength="11"></label>`,
    ["number", "expiry", "code", null, null, null],
  ),
  capture(
    "testing/DE_de.shein.com",
    `<input name="cardnum" maxlength="24">
     <select><option value="0">Monat</option><option>3</option></select>
     <select><option value="0">Jahr</option><option>2031</option></select>
     <input maxlength="4" placeholder="CVV/CVC/CID">`,
    ["number", ["month", "3"], "year", "code"],
  ),
  capture(
    "testing/DE_www.ebay.de",
    `<label>Kartennummer<input type="tel" name="cardNumber" autocomplete="cc-number"></label>
     <label>Gültig bis<input type="tel" name="cardExpiryDate" autocomplete="cc-exp"></label>
     <label>Prüfnummer<input type="tel" name="securityCode" autocomplete="cc-csc" maxlength="4" pattern="[0-9]*"></label>
     <label>Vorname<input name="cardHolderFirstName" autocomplete="cc-given-name"></label>
     <label>Nachname<input name="cardHolderLastName" autocomplete="cc-family-name"></label>`,
    ["number", "expiry", "code", ["name", "Ada"], ["name", "Lovelace"]],
  ),
  capture(
    "testing/EN_A36b",
    `<label>Cardholder Full Name<input name="billing_record[full_name]" id="billing_record_full_name" autocomplete="cc-name"></label>
     <label>Card Number<input name="billing_record[number]" id="billing_record_number" autocomplete="cc-number"></label>
     <label>Expiration Date<input name="billing_record[expiry]" id="billing_record_expiration" placeholder="Expires MM/YY"></label>
     <label>Security Code<input name="billing_record[cvv]" id="billing_record_cvv" autocomplete="cc-csc" maxlength="4"></label>
     <label>Postal Code<input name="billing_record[zip]" id="billing_record_zip" autocomplete="billing postal-code"></label>`,
    ["name", "number", "expiry", "code", null],
  ),
  capture(
    "testing/EN_A42a",
    `<label>Name on card<input name="name" maxlength="50" placeholder="Name on card"></label>
     <label>Card number<input name="cc" maxlength="23" placeholder="Card number"></label>
     <label>Month<select name="expirationMonth" autocomplete="cc-exp-month"><option value="">Month</option><option value="03">03 - Mar</option></select></label>
     <label>Year<select name="expirationYear" autocomplete="cc-exp-year"><option value="">Year</option><option>2031</option></select></label>`,
    ["name", "number", "month", "year"],
  ),
  capture(
    "testing/EN_B144b",
    `<label>Card Type<select name="paymentMethod" id="payment-info-add-card-type"><option value="">Select a credit card</option><option value="11052,VISA,VISA">VISA</option></select></label>
     <label>Card Number<input type="tel" name="qc_pay_account" id="payment-info-add-card-number" maxlength="16" title="Enter a valid card number"></label>
     <label>Expiration<select name="qc_pay_expire_month" id="payment-info-add-exp-month"><option value="">Month</option><option>03</option></select></label>
     <select name="qc_pay_expire_year" id="payment-info-add-exp-year"><option value="">Year</option><option>2031</option></select>
     <label>Security Code<input type="tel" name="qc_pay_cc_cvc" id="pay_data_cvvNumber" autocomplete="off" maxlength="4" title="Please enter a valid security code."></label>`,
    [["brand", "11052,VISA,VISA"], "number", "month", "year", "code"],
  ),
  capture(
    "testing/EN_B348a",
    `<input name="/roadrunner/commerce/profile/B2CProfileFormHandler.editValue.cardHolderName" id="cardHolderName" autocomplete="nope" placeholder="Name on Card" title="Please enter the Card Holder Name">
     <input name="/roadrunner/commerce/profile/B2CProfileFormHandler.editValue.creditCardNumber" id="cc-number" autocomplete="nope" placeholder="Card Number" title="Please enter a valid credit card number">
     <select name="/roadrunner/commerce/profile/B2CProfileFormHandler.editValue.expirationMonth" id="cc_expire_mo" autocomplete="nope" title="Please enter a valid credit card expiry date"><option value="01">01 - January</option><option value="03">03 - March</option></select>
     <select name="/roadrunner/commerce/profile/B2CProfileFormHandler.editValue.expirationYear" id="cc_expire_yr" autocomplete="nope" title="Please enter a valid credit card expiry year"><option>2029</option><option>2031</option></select>
     <input name="/roadrunner/commerce/profile/B2CProfileFormHandler.editValue.CVN" id="cc_cvn" autocomplete="nope" maxlength="4" placeholder="CVN" title="Please enter a valid CVN">
     <input name="/atg/commerce/order/purchase/PaymentGroupFormHandler.giftCardNumber" id="giftcard-number" autocomplete="nope" maxlength="25" title="Please enter a valid gift card number">
     <input name="redeemGiftNumber" id="second-rewards-card-number" autocomplete="nope" maxlength="25" title="Please enter a valid gift card number">
     <input name="redeemGiftPin" id="second-rewards-cvn-number" autocomplete="nope" maxlength="4" title="Please enter a valid PIN number">`,
    ["name", "number", null, null, "code", null, null, null],
  ),
  // Masked and unmasked copies of the number and code coexist.
  capture(
    "testing/EN_B356a",
    `<input name="card_number_masked" style="display:none">
     <label>Card Number *<input type="tel" name="card_number"></label>
     <label>Expiration Date *<select name="card_expiry_month"><option></option><option>03</option></select></label>
     <select name="card_expiry_year"><option></option><option>2031</option></select>
     <input name="card_cvn_masked" style="display:none">
     <label>CVN *<input type="tel" name="card_cvn" maxlength="3"></label>`,
    [null, "number", "month", "year", null, "code"],
  ),
  capture(
    "testing/EN_B362b",
    `<label>Name on Card *<input name="dwfrm_billing_paymentMethods_creditCard_owner" autocomplete="off" maxlength="40"></label>
     <select name="dwfrm_billing_paymentMethods_creditCard_type" style="display:none"><option>Visa</option></select>
     <label>Card Number *<input name="dwfrm_billing_paymentMethods_creditCard_number" autocomplete="off" maxlength="16"></label>
     <select name="dwfrm_billing_paymentMethods_creditCard_month" style="display:none"><option value="">MM</option><option value="3">03</option></select>
     <select name="dwfrm_billing_paymentMethods_creditCard_year" style="display:none"><option value="">YYYY</option><option>2031</option></select>
     <label>Security Code *<input name="dwfrm_billing_paymentMethods_creditCard_cvn" autocomplete="off"></label>`,
    ["name", null, "number", null, null, "code"],
  ),
  capture(
    "testing/EN_B373a",
    `<label>Credit Card Number<input name="creditCardNumber" id="kardNumber" autocomplete="off"></label>
     <label>Expiration Date<input name="expirationDate" autocomplete="off"></label>
     <label>Security Code<input name="securityCode" id="cardSecurityCode" autocomplete="off" maxlength="4"></label>`,
    ["number", "expiry", "code"],
  ),
  capture(
    "testing/EN_B404a",
    `<label>Credit Card Number<input type="number" name="payment[cc_number]" id="cjponyparts_creditcard_cc_number" title="Credit Card Number"></label>
     <label>Expiration Date<select name="payment[cc_exp_month]" id="cjponyparts_creditcard_expiration"><option value="">Month</option><option value="3">03 - March</option></select></label>
     <select name="payment[cc_exp_year]" id="cjponyparts_creditcard_expiration_yr"><option value="">Year</option><option>2031</option></select>
     <label>Card Verification Number<input type="number" name="payment[cc_cid]" id="cjponyparts_creditcard_cc_cid" autocomplete="off" title="Card Verification Number"></label>`,
    ["number", ["month", "3"], "year", "code"],
  ),
  capture(
    "testing/EN_B419a",
    `<label>Credit Card Number:<input name="cardNumber" id="ccNum" autocomplete="off"></label>
     <label>Expiration Date:<select name="cardExpirationMonth" id="ccMonth" title="Month:"><option value="">Month</option><option value="3">March</option></select></label>
     <select name="cardExpirationYear" id="ccYear" title="Year:"><option value="">Year</option><option>2031</option></select>
     <label>Card Security Code:<input name="cardSecurityCode" autocomplete="off"></label>`,
    ["number", ["month", "3"], "year", "code"],
  ),
  capture(
    "testing/EN_B427a",
    `<label>Credit Card Number *<input name="ccNumber" id="ccNumberId" maxlength="16"></label>
     <label>Credit Card Type *<select name="ccType"><option value="">Select Type</option><option value="VI">Visa</option></select></label>
     <label>Name on Card *<input name="ccName" id="ccNameId" maxlength="80"></label>
     <label>Choose your card's expiration month<select name="ccMonth" id="ccMonthId"><option value="">Month</option><option value="3">March (03)</option></select></label>
     <label>Choose your card's expiration year<select name="ccYear" id="ccYearId"><option value="">Year</option><option>2031</option></select></label>
     <label>Security Code *<input name="ccSecurityCode" id="ccSc" maxlength="4"></label>
     <label>Enter your promo code<input name="promoCode" maxlength="26"></label>
     <label>Add or edit your gift card number<input name="giftCard" maxlength="19"></label>`,
    ["number", ["brand", "VI"], "name", ["month", "3"], "year", "code", null, null],
  ),
  capture(
    "testing/EN_B443a",
    `<label>Card Number<input name="dwfrm_billing_creditCardFields_cardNumber" id="cardNumber" autocomplete="cc-number" maxlength="20"></label>
     <label>Expiration Month<select name="dwfrm_billing_creditCardFields_expirationMonth" id="expirationMonth" autocomplete="cc-exp-month"><option value="">month</option><option value="3">03</option></select></label>
     <label>Expiration Year<select name="dwfrm_billing_creditCardFields_expirationYear" id="expirationYear" autocomplete="cc-exp-year"><option value="">year</option><option>2031</option></select></label>
     <label>Security Code<input name="dwfrm_billing_creditCardFields_securityCode" id="securityCode" maxlength="4"></label>`,
    ["number", ["month", "3"], "year", "code"],
  ),
  capture(
    "testing/EN_B447a",
    `<label>* Name on Card:<input name="ccname" maxlength="50"></label>
     <label>* Card Number:<input type="number" name="ccnum" maxlength="50" pattern="[0-9]*"></label>
     <label>* CVV2:<input type="number" name="cvv2" maxlength="4" pattern="[0-9]*"></label>
     <label>* Expiration Date:<select name="ccexpm"><option>01</option><option>03</option></select></label>
     <select name="ccexpy"><option>2029</option><option>2031</option></select>
     <input name="gift_certificate" maxlength="50" style="display:none">`,
    ["name", "number", "code", null, null, null],
  ),
  capture(
    "testing/EN_B467a",
    `<label>Card Number *<input name="paypal_pro_payflow-card-number" autocomplete="off" maxlength="20" placeholder="•••• •••• •••• ••••"></label>
     <label>Expiry (MM/YY) *<input name="paypal_pro_payflow-card-expiry" autocomplete="off" placeholder="MM / YY"></label>
     <label>Card Code *<input name="paypal_pro_payflow-card-cvc" autocomplete="off" placeholder="CVC"></label>`,
    ["number", "expiry", "code"],
  ),
  capture(
    "testing/EN_B484a",
    `<label>Card Number<input type="tel" name="card_number" aria-label="Card Number, This field is required."></label>
     <select name="exp_month" style="display:none"><option value="01">01 - Jan</option><option value="03">03 - Mar</option></select>
     <select name="exp_year" style="display:none"><option>2029</option><option>2031</option></select>
     <label>Security Code<input type="tel" name="cvvNumber" aria-label="Security Code"></label>
     <label>Coupon (Limit 1)<input name="couponCode" aria-label="Coupon (Limit 1)"></label>
     <label>Gift Card Number<input name="giftCardNumber" maxlength="19" minlength="10" aria-label="Gift Card Number"></label>`,
    ["number", null, null, "code", null, null],
  ),
  // A different card brand and a year are already selected.
  capture(
    "testing/EN_B491b",
    `<label>• Name (As It Appears On Card) (required)<input name="dwfrm_paymentinstruments_creditcards_newcreditcard_owner" autocomplete="off" maxlength="40" minlength="0"></label>
     <label>• Type (required)<select name="dwfrm_paymentinstruments_creditcards_newcreditcard_type"><option>Discover</option><option>Visa</option></select></label>
     <label>• Card Number (required)<input type="tel" name="dwfrm_paymentinstruments_creditcards_newcreditcard_number" autocomplete="off" maxlength="16" minlength="0"></label>
     <label>• Month (required)<select name="dwfrm_paymentinstruments_creditcards_newcreditcard_month"><option value="">Month</option><option value="3">03 (Mar)</option></select></label>
     <label>• Year (required)<select name="dwfrm_paymentinstruments_creditcards_newcreditcard_year"><option>2029</option><option>2031</option></select></label>`,
    ["name", null, "number", ["month", "3"], null],
  ),
  capture(
    "testing/EN_B61a",
    `<label>Credit Card Number<input type="tel" name="creditCardNumber" autocomplete="off" aria-label="Credit Card Number"></label>
     <label>Expiration Date<input type="tel" name="expirationDate" autocomplete="cc-exp" aria-label="Expiration Date"></label>
     <label>Security Code<input type="tel" name="securityCode" autocomplete="off" aria-label="Security Code"></label>
     <label>Gift Card Number<input type="tel" name="giftCardNumber" autocomplete="off" aria-label="Gift Card Number"></label>
     <label>PIN<input type="tel" name="giftCardPin" autocomplete="off" aria-label="PIN"></label>`,
    ["number", "expiry", "code", null, null],
  ),
  capture(
    "testing/EN_B84a",
    `<label>* Name on Card<input name="card-name"></label>
     <label>* Card Number<input type="tel" name="card-num" maxlength="19"></label>
     <label>* Security Code<input type="tel" name="card-code" maxlength="4"></label>
     <label>Expiration Month<select name="exp-month"><option value="">month</option><option value="3">03</option></select></label>
     <select name="exp-year" id="exp-Year" aria-label="Credit Card Expiry Year"><option value="">year</option><option>2031</option></select>
     <label>* Enter Code<input type="tel" name="giftcard-num"></label>
     <label>* Enter Pin<input type="tel" name="giftcard-pin"></label>`,
    ["name", "number", "code", ["month", "3"], "year", null, null],
  ),
  capture(
    "testing/EN_B93b",
    `<label>Card Type (required)<select name="payType"><option value="">Please Select</option><option value="VISA">Visa</option></select></label>
     <label>Card Number (required)<input name="cardNumber" autocomplete="off" maxlength="20"></label>
     <label>Expiration (required)<select name="cardExpMonth"><option value="">Month</option><option value="3">March</option></select></label>
     <select name="cardExpYr"><option value="">Year</option><option>2031</option></select>`,
    [["brand", "VISA"], "number", ["month", "3"], "year"],
  ),
  capture(
    "testing/EN_www.cdw.com",
    `<label>Card Number<input name="CreditCardPaymentMethod.CreditCardNumber" id="CreditCardPaymentMethod_CreditCardNumber" autocomplete="off" maxlength="16"></label>
     <label>Expiration<select name="CreditCardPaymentMethod.ExpiryMonth" id="CreditCardPaymentMethod_ExpiryMonth" autocomplete="off"><option value="">MM</option><option value="3">03</option></select></label>
     <select name="CreditCardPaymentMethod.ExpiryYear" id="CreditCardPaymentMethod_ExpiryYear" autocomplete="off"><option value="">YY</option><option value="2031">31</option></select>
     <label>CVV<input name="CreditCardPaymentMethod.CardVerificationValue" id="CreditCardPaymentMethod_CardVerificationValue" autocomplete="off" maxlength="4"></label>`,
    ["number", ["month", "3"], "year", "code"],
  ),
  capture(
    "testing/EN_www.irei.com",
    `<label>Card Number *<input type="tel" id="wc-authorize-net-cim-credit-card-account-number" autocomplete="cc-number" maxlength="20" placeholder="•••• •••• •••• ••••"></label>
     <label>Expiration (MM/YY) *<input type="tel" name="wc-authorize-net-cim-credit-card-expiry" autocomplete="cc-exp" maxlength="7" placeholder="MM / YY"></label>
     <label>Card Security Code *<input type="tel" id="wc-authorize-net-cim-credit-card-csc" autocomplete="off" maxlength="4" placeholder="CSC"></label>`,
    ["number", "expiry", "code"],
  ),
  capture(
    "testing/EN_www.johnlewis.com",
    `<label>Card number<input type="tel" name="cardNumber" autocomplete="cc-number" maxlength="23"></label>
     <label>Name on card (As written on card)<input name="cardholderName" autocomplete="cc-name" maxlength="50"></label>
     <label>Expiry date<input type="tel" name="expiryDate" autocomplete="cc-exp" maxlength="5" placeholder="MM/YY"></label>
     <label>Security code<input type="tel" name="securityCode" autocomplete="cc-csc" maxlength="3"></label>`,
    ["number", "name", "expiry", "code"],
  ),
  capture(
    "testing/FR_www.dell.com",
    `<select name="DataModel-CardTypeCode"><option value="">* Type de carte de crédit</option><option value="V">Visa</option></select>
     <input type="tel" name="DataModel-CardNumber" maxlength="19" placeholder="*Numéro de carte">
     <select name="DataModel-ExpirationMonth"><option value="">*Exp. mois</option><option>3</option></select>
     <select name="DataModel-ExpirationYear"><option value="">* Exp. année</option><option>2031</option></select>
     <input name="DataModel-NameAsOnCard" maxlength="40" placeholder="*Nom sur la carte">
     <input type="tel" name="DataModel-CardIdentificationNumber" placeholder="*Code de sécurité">
     <input type="tel" name="DataModel-CardPhone-PhoneNumber" maxlength="28" placeholder="*Numéro de téléphone">`,
    [["brand", "V"], "number", ["month", "3"], "year", "name", "code", null],
  ),
  capture(
    "testing/FR_www.gianttiger.com",
    `<input type="number" name="account-attribute-tenant~loyalty-sms-phone" placeholder="Loyalty SMS Phone" aria-label="Numéro de téléphone SMS de fidélité" style="display:none">
     <input name="credit-card-number" id="mz-payment-credit-card-number" autocomplete="on" maxlength="16" placeholder="Numéro de carte de crédit*">
     <input name="credit-card-name" id="mz-payment-credit-card-name" maxlength="80" placeholder="Nom du détenteur de la carte*">
     <select name="expiration-month" id="mz-payment-expiration-month"><option value="">Mois d’expiration*</option><option value="03">03 - mars</option></select>
     <select name="mz-payment-expiration-year"><option value="">Année d’expiration*</option><option>2031</option></select>
     <input type="tel" name="security-code" id="mz-payment-security-code" autocomplete="off" maxlength="4" placeholder="Code de sécurité (CVV2)*">`,
    [null, "number", "name", "month", "year", "code"],
  ),
  capture(
    "testing/FR_www.leroymerlin.fr",
    `<label>Titulaire de la carte*<input name="Ecom_Payment_Card_Name" maxlength="35"></label>
     <label>Numéro de la carte*<input name="Ecom_Payment_Card_Number" autocomplete="Off" maxlength="20"></label>
     <label>Date d'expiration (mm<select name="Ecom_Payment_Card_ExpDate_Month" title="Date d'expiration (mm/aaaa) (mois)"><option></option><option>03</option></select></label>
     <label>aaaa)*<select name="Ecom_Payment_Card_ExpDate_Year" title="Date d'expiration (mm/aaaa) (année)"><option></option><option>2031</option></select></label>
     <label>Code de vérification de la carte* :<input name="Ecom_Payment_Card_Verification" autocomplete="Off" maxlength="10"></label>`,
    ["name", "number", "month", "year", "code"],
  ),
  // Keep the new-card panel and the first gift card, omit the saved payment panel.
  capture(
    "testing/FR_www.softmoc.com",
    `<label>N° de carte de crédit : Numéro de carte de crédit invalide.<input type="tel" name="CC" maxlength="19" placeholder="0000 0000 0000 0000"></label>
     <select name="ED_M"><option value="">MM</option><option value="03">03 - mar</option></select>
     <select name="ED_Y"><option value="">YYYY</option><option value="31">2031</option></select>
     <label>Security Code Required<input type="tel" name="CCCardID" maxlength="4" placeholder="000"></label>
     <label>Carte-cadeau : Gift Card Required<input type="tel" name="RealGiftCardNumber1" maxlength="20" placeholder="0000 0000 0000 0000"></label>
     <label>NIP : Gift Card Pin<input type="tel" name="RealGiftCardPwd1" maxlength="10" placeholder="000"></label>`,
    ["number", "month", ["year", "31"], "code", null, null],
  ),
  capture(
    "testing/QA_AE_www.centrepointstores.com",
    `<input name="cardnum" maxlength="19" placeholder="Enter your card number">
     <input name="expMonthYear" maxlength="5" placeholder="MM / YY">
     <input type="password" name="cvv" maxlength="4" placeholder="CVV">
     <input name="namecard" placeholder="Cardholder's Name (e.g., Alex Example)">`,
    ["number", "expiry", "code", "name"],
  ),
  capture(
    "testing/QA_DK_www.24hshop.dk",
    `<label>Kortnummer<input type="tel" name="cardNumber" id="CreditCardNumber" autocomplete="cc-number"></label>
     <label>Udløber (mm/åå)<input type="tel" name="expiryDate" id="cardExpiryInput" autocomplete="cc-exp" maxlength="5"></label>
     <label>CVC<input type="tel" name="cardVerificationCode" id="cardCvcInput" autocomplete="cc-csc" maxlength="4"></label>`,
    ["number", "expiry", "code"],
  ),
  // Two hidden inputs mirror the visible Japanese expiration date.
  capture(
    "testing/QA_JP_www.katespade.jp",
    `<label>カード番号<input name="dwfrm_billing_gmoCreditCardFields_cardNumber" id="cardNumber" autocomplete="cc-number" inputmode="numeric" maxlength="20" placeholder="カード番号"></label>
     <input type="tel" name="dwfrm_billing_gmoCreditCardFields_expiration_expirationDate" id="ccexpirationDate" autocomplete="cc-exp" maxlength="5" placeholder="月/年">
     <input type="tel" name="dwfrm_billing_gmoCreditCardFields_expiration_expirationMonth" id="expirationMonth" maxlength="2" style="display:none">
     <input type="tel" name="dwfrm_billing_gmoCreditCardFields_expiration_expirationYear" id="expirationYear" maxlength="4" style="display:none">
     <label>セキュリティコード<input name="dwfrm_billing_gmoCreditCardFields_securityCode" id="securityCode" autocomplete="off" placeholder="セキュリティコード"></label>
     <label>カード名義<input name="dwfrm_billing_gmoCreditCardFields_cardHolderName" id="cardHolderName" maxlength="30" placeholder="カード名義"></label>
     <select name="dwfrm_billing_gmoCreditCardFields_cardPayInfo" id="cardPayInfoForAdd" autocomplete="cc-payInfo" style="display:none"></select>
     <select name="dwfrm_billing_gmoCreditCardFields_cardPayTime" id="cardPayTimeForAdd" autocomplete="cc-payTime" style="display:none"></select>`,
    ["number", "expiry", null, null, "code", "name", null, null],
  ),
  capture(
    "testing/QA_NZ_www.thewarehouse.co.nz",
    `<label>Card Number<input name="dwfrm_billing_creditCardFields_cardNumber" id="creditCardNumber" autocomplete="cc-number" inputmode="numeric" maxlength="20"></label>
     <label>Name on card<input name="dwfrm_billing_creditCardFields_cardOwner" id="creditCardOwner" autocomplete="cc-name" maxlength="32"></label>
     <input type="hidden" name="dwfrm_billing_creditCardFields_expirationMonth">
     <input type="hidden" name="dwfrm_billing_creditCardFields_expirationYear">
     <label>Expiry<input name="dwfrm_billing_creditCardFields_expirationDate" id="expirationDate" autocomplete="cc-exp" inputmode="numeric" maxlength="5" placeholder="MM/YY"></label>
     <label>CVC<input name="dwfrm_billing_creditCardFields_securityCode" id="creditSecurityCode" autocomplete="cc-csc" inputmode="numeric" maxlength="4"></label>`,
    ["number", "name", null, null, "expiry", "code"],
  ),
];

export const firefoxTraining = [
  // The expiration menus render spans, with no native date controls.
  capture(
    "training/EN_B50b",
    `<label>Card Number<input name="cardNumber" maxlength="16" autocomplete="off" placeholder="Card Number"></label>
     <label>Name on Card<input name="nameOnCard" maxlength="61" placeholder="Name on Card"></label>
     <span>Month</span><span>Year</span>`,
    ["number", "name"],
  ),
  capture(
    "training/DE_B378b",
    `<label>Kartennummer:<input type="number" name="creditcardnumber" id="card-number" maxlength="25"></label>
     <select name="expirymonth" aria-label="Monat:"><option>01</option><option>03</option></select>
     <select name="expiryyear" aria-label="Jahr:"><option>2029</option><option>2031</option></select>
     <label>Karteninhaber<input name="nameoncard" id="cardholder-name" maxlength="50"></label>`,
    ["number", null, null, "name"],
  ),
  capture(
    "training/DE_www.mediamarkt.de",
    `<label>Kartennummer<input name="MMSKKNr" maxlength="25"></label>
     <label>MM / YY<input name="MMSExpiry" maxlength="5"></label>
     <label>CVC<input name="MMSCCCVC" autocomplete="off" maxlength="5"></label>
     <label>Karteninhaber<input name="MMScreditCardHolder" maxlength="30"></label>`,
    ["number", "expiry", "code", "name"],
  ),
  capture(
    "training/DE_www.soliver.de",
    `<label>Kartentyp<select name="dwfrm_cov2checkout_billing_creditcard_type"><option value="VI">Visa</option></select></label>
     <label>Kartennummer<input name="dwfrm_cov2checkout_billing_creditcard_number" maxlength="16" pattern="[0-9]*"></label>
     <label>Gültig bis<input name="dwfrm_cov2checkout_billing_creditcard_month" maxlength="2" placeholder="MM"></label>
     <label>forms.creditcard.year<input name="dwfrm_cov2checkout_billing_creditcard_year" maxlength="4" placeholder="JJJJ"></label>
     <label>Prüfziffer<input name="dwfrm_cov2checkout_billing_creditcard_cvn" maxlength="4" pattern="[0-9]*"></label>
     <label>Karteninhaber<input name="dwfrm_cov2checkout_billing_creditcard_owner" maxlength="40"></label>
     <label>Gutschein-Code<input name="dwfrm_cov2checkout_billing_couponCode" maxlength="30"></label>
     <label>Kartennummer<input name="dwfrm_cov2checkout_billing_giftcardPrefix" maxlength="10" readonly></label>
     <input name="dwfrm_cov2checkout_billing_giftcardNumber" maxlength="9">`,
    [null, "number", "month", "year", "code", "name", null, null, null],
  ),
  // The processor stores dates as string-prefixed values.
  capture(
    "training/DE_www.zooplus.de",
    `<label>Kontoinhaber<input name="ownerName" maxlength="30"></label>
     <label>IBAN<input name="iban" maxlength="40"></label>
     <label>Kreditkartennummer<input type="tel" name="cardNumber" id="card.cardNumber" maxlength="23" pattern="[0-9]*"></label>
     <label>Name des Karteninhabers<input name="cardName" id="card.cardHolderName" maxlength="30"></label>
     <select name="cardMonth" id="card.expiryMonth"><option value="?"></option><option value="string:03">03</option></select>
     <select name="cardYear" id="card.expiryYear"><option value="?"></option><option value="string:2031">2031</option></select>
     <label>Prüfziffer (CVC/CVV)<input name="cardCode" id="card.cardCode" maxlength="3"></label>`,
    [null, null, "number", "name", ["month", "string:03"], ["year", "string:2031"], "code"],
  ),
  capture(
    "training/EN_A10",
    `<input name="cardNumber" maxlength="26" minlength="3" placeholder="Enter credit card number">
     <select name="cardExpiryMonth"><option value="0">Month</option><option value="03">03 - March</option></select>
     <select name="cardExpiryYear"><option value="0">Year</option><option>2031</option></select>
     <input type="password" name="cvvField" id="cvv" maxlength="3" minlength="3" placeholder="–––">`,
    ["number", "month", "year", "code"],
  ),
  capture(
    "training/EN_A2",
    `<label>First Name<input name="firstName" id="id_firstName" autocomplete="cc-given-name" maxlength="100" minlength="1"></label>
     <label>Last Name<input name="lastName" id="id_lastName" autocomplete="cc-family-name"></label>
     <label>Card Number<input type="tel" name="creditCardNumber" id="id_creditCardNumber" autocomplete="off" maxlength="19" minlength="12"></label>
     <label>Expiration Date (MM/YY)<input type="tel" name="creditExpirationMonth" id="id_creditExpirationMonth" autocomplete="off"></label>
     <label>Security Code (CVV)<input type="tel" name="creditCardSecurityCode" id="id_creditCardSecurityCode" autocomplete="off" maxlength="4" minlength="3"></label>`,
    [["name", "Ada"], ["name", "Lovelace"], "number", "expiry", "code"],
  ),
  capture(
    "training/EN_A3",
    `<input type="tel" name="cardNumber" autocomplete="off" aria-label="Card Number. Supported Card Types: VISA, MasterCard, American Express, Discover">
     <label>Expiration date<input type="tel" name="cardExp" autocomplete="off" maxlength="7"></label>
     <label>Security code<input type="tel" name="securityCode" autocomplete="off" maxlength="4"></label>
     <label>First name<input name="cardHolderFirstName"></label>
     <label>Last name<input name="cardHolderLastName"></label>`,
    ["number", "expiry", "code", ["name", "Ada"], ["name", "Lovelace"]],
  ),
  capture(
    "training/EN_A32b",
    `<input name="cc-holder" maxlength="32" placeholder="Full Name (As it appears on card)" aria-label="Full Name (As it appears on card)">
     <input name="cc-number" maxlength="19" placeholder="Card Number" aria-label="Card Number">
     <input name="cc-expiry" placeholder="MM / YY" aria-label="Expiration Date">`,
    ["name", "number", "expiry"],
  ),
  capture(
    "training/EN_B102b",
    `<label>* Card Type:<select id="mz-payment-credit-card-type"><option></option><option value="VISA">Visa</option></select></label>
     <label>Card Number<input name="credit-card-number" id="mz-payment-credit-card-number" inputmode="numeric" placeholder="Card Number" pattern="[0-9]*"></label>
     <label>Name On Card<input name="credit-card-name" id="mz-payment-credit-card-name" placeholder="Name On Card"></label>
     <label>Expires (MM/YYYY)<input id="expireDate" placeholder="Expires (MM/YYYY)"></label>`,
    [["brand", "VISA"], "number", "name", ["expiry", "03/2031"]],
  ),
  capture(
    "training/EN_B126b",
    `<label>Name<input name="name" id="payment-add-name" autocomplete="on" maxlength="41"></label>
     <label>Card Number<input type="tel" name="number" id="payment-add-card-number" autocomplete="nope" maxlength="16" pattern="[0-9]*"></label>
     <select name="month" autocomplete="off"><option value="">Month</option><option value="3">03 - March</option></select>
     <select name="year" autocomplete="off"><option value="">Year</option><option>2031</option></select>`,
    ["name", "number", ["month", "3"], "year"],
  ),
  capture(
    "training/EN_B128a",
    `<select name="CreditCardFormLightViewModel.Type" id="CreditCardFormLightViewModel_Type" style="display:none"><option value="">Card type</option><option>Visa</option></select>
     <label>Card number *<input type="tel" name="CreditCardFormLightViewModel.Number" id="creditCardNumber"></label>
     <label>Cardholder’s First Name *<input name="CreditCardFormLightViewModel.Name" id="CreditCardFormLightViewModel_Name"></label>
     <label>Cardholder’s Last Name *<input name="CreditCardFormLightViewModel.Surname" id="CreditCardFormLightViewModel_Surname"></label>
     <select name="CreditCardFormLightViewModel.ExpirationMonth" id="CardExpirationMonth" style="display:none"><option value="">month</option><option>03</option></select>
     <select name="CreditCardFormLightViewModel.ExpirationYear" id="CardExpirationYear" style="display:none"><option value="">year</option><option>2031</option></select>`,
    [null, "number", ["name", "Ada"], ["name", "Lovelace"], null, null],
  ),
  capture(
    "training/EN_B131a",
    `<label>Credit card number *<input type="tel" name="payment.cardNumber" id="payment-cardNumber"></label>
     <label>Security Code *<input type="tel" name="payment.ccv" id="payment-ccv"></label>
     <label>Name on Card *<input name="payment.accountHolderName" id="payment-accountHolderName"></label>
     <select name="payment.expiryMonth" id="payment-expiryMonth" aria-label="payment.expiryMonth" style="display:none"><option value="-1"></option><option value="03">3</option></select>
     <select name="payment.expiryYear" id="payment-expiryYear" aria-label="payment.expiryYear" style="display:none"><option value="-1"></option><option>2031</option></select>`,
    ["number", "code", "name", null, null],
  ),
  capture(
    "training/EN_B154a",
    `<input type="tel" name="ctl00$PaymentsControl$CreditCardInput$creditCardNumber" placeholder="Credit Card Number">
     <input type="tel" name="ctl00$PaymentsControl$CreditCardInput$expiryDate" placeholder="MM / YY">
     <input type="tel" name="ctl00$PaymentsControl$CreditCardInput$securityCode" autocomplete="off" placeholder="CCV">`,
    ["number", "expiry", "code"],
  ),
  capture(
    "training/EN_B169a",
    `<label>Card number<input name="cardNum" maxlength="23" placeholder="0000 0000 0000 0000 000"></label>
     <input name="dateM" maxlength="2" placeholder="MM">
     <input name="dateY" maxlength="2" placeholder="YY">
     <input name="cvv2" id="Security-code" maxlength="4" placeholder="000">
     <input name="cardHolderF" id="Cardholder-First-name" maxlength="50" placeholder="First Name">
     <input name="cardHolderL" id="Cardholder-Last-name" maxlength="50" placeholder="Last Name">`,
    ["number", "month", ["year", "31"], "code", ["name", "Ada"], ["name", "Lovelace"]],
  ),
  // The start date and issue number are not the expiration date.
  capture(
    "training/EN_B190a",
    `<label>Card number<input name="CreditCard.NewCreditCard.CardNumber" id="CreditCard_NewCreditCard_CardNumber" autocomplete="off" pattern="\\d*"></label>
     <select name="CreditCard.NewCreditCard.StartMonth" id="CreditCard_NewCreditCard_StartMonth"><option value="">MM</option><option>03</option></select>
     <label>Start date<select name="CreditCard.NewCreditCard.StartYear" id="CreditCard_NewCreditCard_StartYear"><option value="">YY</option><option>12</option></select></label>
     <label>Issue number<input name="CreditCard.NewCreditCard.IssueNumber" id="CreditCard_NewCreditCard_IssueNumber" autocomplete="off" maxlength="2" title="1 or 2 numbers"></label>
     <select name="CreditCard.NewCreditCard.ExpiryMonth" id="CreditCard_NewCreditCard_ExpiryMonth"><option value="">MM</option><option>03</option></select>
     <label>Expiry date<select name="CreditCard.NewCreditCard.ExpiryYear" id="CreditCard_NewCreditCard_ExpiryYear"><option value="">YY</option><option>31</option></select></label>
     <label>Security code<input name="CreditCard.NewCreditCard.SecurityNumber" id="CreditCard_NewCreditCard_SecurityNumber" autocomplete="off" title="3 or 4 numbers" pattern="\\d*"></label>
     <label>Card holder's name as it appears on card<input name="CreditCard.NewCreditCard.CardholderName" id="CreditCard_NewCreditCard_CardholderName" autocomplete="off"></label>`,
    ["number", null, null, null, "month", ["year", "31"], "code", "name"],
  ),
  capture(
    "training/EN_B208a",
    `<label>Custom Donation<input name="Donations[2].Price" id="Give With Us Custom Amount"></label>
     <label>Gift Card Number<input type="tel" name="CardNumber" placeholder="Gift Card Number"></label>
     <label>PIN<input type="tel" name="PIN" placeholder="PIN"></label>
     <label>Credit Card Number<input type="tel" name="CreditCard.CardNumber" id="CreditCard_CardNumber"></label>
     <label>Expiration Date<select name="CreditCard.ExpirationMonth" id="CreditCard_ExpirationMonth" title="Please select your card expiration month"><option value="">Month</option><option value="3">03 - March</option></select></label>
     <label>Expiration Year<select name="CreditCard.ExpirationYear" id="CreditCard_ExpirationYear" title="Please select your card expiration year"><option value="">Year</option><option>2031</option></select></label>
     <label>CVV Code<input type="tel" name="CreditCard.CVVCode" id="CreditCard_CVVCode"></label>`,
    [null, null, null, "number", ["month", "3"], "year", "code"],
  ),
  capture(
    "training/EN_B255a",
    `<label>First Name Please enter your first name.<input id="firstName" autocomplete="cc-given-name" maxlength="40"></label>
     <label>Last Name Please enter your last name.<input id="lastName" autocomplete="cc-family-name" maxlength="40"></label>
     <label>Card Number<input id="cardNumber" autocomplete="cc-number"></label>
     <select name="expirationMonth" autocomplete="cc-exp-month"><option value="-1">-</option><option value="3">03</option></select>
     <select name="expirationYear" autocomplete="cc-exp-year"><option value="-1">-</option><option>2031</option></select>
     <label>CVV CVV required.<input id="securityCode" autocomplete="cc-csc" maxlength="4" pattern="\\d*"></label>`,
    [["name", "Ada"], ["name", "Lovelace"], "number", ["month", "3"], "year", "code"],
  ),
  // Both date selects use opaque option IDs, including for prompts.
  capture(
    "training/EN_B268a",
    `<input name="cardProfile:actionForm:cardContainer:card:firstName" maxlength="32">
     <input name="cardProfile:actionForm:cardContainer:card:lastName" maxlength="32">
     <input name="cardProfile:actionForm:cardContainer:card:cardNumber" autocomplete="off" maxlength="19">
     <select name="cardProfile:actionForm:cardContainer:card:panel.expiration:expirationMonth" autocomplete="off"><option value="option65">Month</option><option value="option68">March</option></select>
     <select name="cardProfile:actionForm:cardContainer:card:panel.expiration:expirationYear" autocomplete="off"><option value="option78">Year</option><option value="option90">2031</option></select>
     <input name="cardProfile:actionForm:cardContainer:card:panel.cvc:cvcInput:cvcCode" id="idca" autocomplete="off" maxlength="4">`,
    [["name", "Ada"], ["name", "Lovelace"], "number", ["month", "option68"], ["year", "option90"], "code"],
  ),
  capture(
    "training/EN_B310a",
    `<label>I'm shipping to:<select name="bfx-cc-countries" id="bfx-cc-countries-select"><option value="US">United States</option></select></label>
     <label>I'd like to see prices in:<select name="bfx-cc-currencies" id="bfx-cc-currencies-select"><option value="USD">US Dollar</option></select></label>
     <label>Name on Card *<input name="dwfrm_billing_paymentMethods_creditCard_owner" maxlength="40"></label>
     <label>Type *<select name="dwfrm_billing_paymentMethods_creditCard_type"><option>Visa</option></select></label>
     <label>Number *<input name="dwfrm_billing_paymentMethods_creditCard_number" maxlength="16"></label>
     <label>Month *<select name="dwfrm_billing_paymentMethods_creditCard_expiration_month" minlength="0"><option value="">Month</option><option value="3">March</option></select></label>
     <label>Year *<select name="dwfrm_billing_paymentMethods_creditCard_expiration_year" minlength="0"><option value="">Year</option><option>2031</option></select></label>
     <label>Security Code *<input name="dwfrm_billing_paymentMethods_creditCard_cvn" maxlength="4"></label>`,
    [null, null, "name", null, "number", ["month", "3"], "year", "code"],
  ),
  capture(
    "training/EN_B316a",
    `<label>Card Number<input type="tel" name="paymentCard.creditCardNumber" id="credit-card-num" autocomplete="cc-number"></label>
     <label>Name on card<input name="paymentCard.nameOnCard" id="credit-card-name-on-card" autocomplete="cc-name"></label>
     <label>Expiry Date<select name="paymentCard.expirationMonth" id="expiration-month" autocomplete="cc-exp-month"><option value="">Month</option><option>03</option></select></label>
     <label>Expiry Year<select name="paymentCard.expirationYear" id="expiration-year" autocomplete="cc-exp-year"><option value="">Year</option><option value="2031">31</option></select></label>
     <label>Security Code (CV2)<input type="tel" name="paymentCard.cv2" id="credit-card-cv2" autocomplete="cc-csc"></label>`,
    ["number", "name", "month", "year", "code"],
  ),
  capture(
    "training/EN_B333a",
    `<select name="card_id_sig" aria-label="Saved Cards"></select>
     <input name="card_number" aria-label="Card Number">
     <select name="expmonth" aria-label="Expiration Month"><option>01</option><option>03</option></select>
     <select name="expyear" aria-label="Expiration Year"><option value="29">2029</option><option value="31">2031</option></select>
     <input name="cid" aria-label="CID or CCV">`,
    [null, "number", null, null, "code"],
  ),
  capture(
    "training/EN_B334a",
    `<input name="gift_card_number" id="gift-card-number" placeholder="Gift Card Number" aria-label="submit gift card">
     <input name="gift_card_pin" id="gift-card-pin" placeholder="PIN" aria-label="Pin">
     <input name="cc_number" maxlength="19" placeholder="Credit Card Number" aria-label="Credit Card Number">
     <select name="exp_month" aria-label="Expiration Month"><option value="">Month</option><option value="03">March</option></select>
     <select name="exp_year" aria-label="Expiration Year"><option value="">Year</option><option>2031</option></select>
     <input name="ccv_code" maxlength="4" placeholder="CCV Code" aria-label="CCV Code">
     <input name="avs_name" maxlength="50" placeholder="Name On Card" aria-label="Name on Card">
     <input name="avs_address" maxlength="50" placeholder="Billing Street Address" aria-label="Billing Street Address">`,
    [null, null, "number", "month", "year", "code", "name", null],
  ),
  // The security code next to the newsletter field is a CAPTCHA.
  capture(
    "training/EN_B355a",
    `<input name="card_number" autocomplete="new-password" placeholder="Credit/Debit Card Number (numbers only)">
     <input name="expiration_month" autocomplete="new-password" maxlength="2" placeholder="Expiration Month (MM)">
     <input name="expiration_year" autocomplete="new-password" maxlength="2" placeholder="Expiration Year (YY)">
     <input name="cvv" autocomplete="new-password" placeholder="Security (CVV) Code">
     <input type="tel" id="captcha" placeholder="enter security code">`,
    ["number", "month", ["year", "31"], "code", null],
  ),
  capture(
    "training/EN_B357a",
    `<input name="card.cardNumber" autocomplete="cc-number" maxlength="23">
     <input name="card.cardHolderName" maxlength="30">
     <select name="card.expiryMonth"><option></option><option>03</option></select>
     <select name="card.expiryYear"><option></option><option>2031</option></select>
     <input name="card.cvcCode" maxlength="3">`,
    ["number", "name", "month", "year", "code"],
  ),
  // The month and year prompts themselves have numeric values.
  capture(
    "training/EN_B367b",
    `<input name="nameoncard" maxlength="150">
     <input name="cardnumber" maxlength="16" placeholder="Card Number">
     <select name="month" id="expiremonth"><option value="01">MM</option><option>03</option></select>
     <select name="year" id="expireyear"><option value="2001">YYYY</option><option value="31">2031</option></select>
     <input name="cvcnumber" maxlength="4">`,
    ["name", "number", "month", ["year", "31"], "code"],
  ),
  capture(
    "training/EN_B368a",
    `<input name="cardnumber" placeholder="Card Number">
     <select name="cardexpmonth"><option value="">Month</option><option>03</option></select>
     <select name="cardexpyear"><option value="">Year</option><option value="31">2031</option></select>`,
    ["number", "month", ["year", "31"]],
  ),
  capture(
    "training/EN_B372a",
    `<label>Card Number<input type="number" name="payment[cc_number]" id="chcybersource_cc_number"></label>
     <label>Expiration Date<select name="payment[cc_exp_month]" id="chcybersource_expiration"><option value="">Month*</option><option value="3">03</option></select></label>
     <select name="payment[cc_exp_year]" id="chcybersource_expiration_yr"><option value="">Year*</option><option>2031</option></select>
     <label>Security Code<input type="number" name="payment[cc_cid]" id="chcybersource_cc_cid" autocomplete="off"></label>
     <label>Enter discount code<input name="discount_code" id="discount-code"></label>
     <label>Enter the gift card code<input name="giftcard_code" id="giftcard-code"></label>`,
    ["number", ["month", "3"], "year", "code", null, null],
  ),
  capture(
    "training/EN_B388a",
    `<label>Card number<input type="tel" id="payment-credit_card-number" autocomplete="off" title="Please enter a valid credit card number."></label>
     <label>CVV<input type="tel" name="payment[credit_card][cvv]" id="payment-credit_card-cvv" autocomplete="off" title="Please enter the CVV of your credit card."></label>
     <select name="payment[credit_card][expires_on][month]" id="payment-credit_card-expires_on-month" aria-label="Expiration Month" title="Expiration Month"><option></option><option value="3">03 - March</option></select>
     <select name="payment[credit_card][expires_on][year]" id="payment-credit_card-expires_on-year" aria-label="Expiration Year" title="Expiration Year"><option></option><option>2031</option></select>`,
    ["number", "code", ["month", "3"], "year"],
  ),
  capture(
    "training/EN_B400a",
    `<input name="ctl00$cphMain$tbCardNum" maxlength="19">
     <input name="ctl00$cphMain$tbName">
     <select name="ctl00$cphMain$ddExpMonth"><option value="0">Select Month</option><option value="3">03 - March</option></select>
     <select name="ctl00$cphMain$ddExpYear"><option value="0">Select Year</option><option value="31">2031</option></select>
     <input name="ctl00$cphMain$tbCVV" maxlength="4">`,
    ["number", "name", ["month", "3"], ["year", "31"], "code"],
  ),
  capture(
    "training/EN_B402a",
    `<input type="tel" name="ctl00$ContentPlaceHolder$creditCardControl$txtCardNumber" maxlength="19" placeholder="XXXXXXXXXXXXXXXX">
     <input type="tel" name="ctl00$ContentPlaceHolder$creditCardControl$txtExpiryDate" maxlength="5" placeholder="MM/YY">
     <input type="tel" name="ctl00$ContentPlaceHolder$creditCardControl$txtCVV" maxlength="4" placeholder="CVV">`,
    ["number", "expiry", "code"],
  ),
  capture(
    "training/EN_B445a",
    `<label>Redeem Gift Certificate<input name="dwfrm_billing_giftCertCode" autocomplete="new-password" inputmode="numeric" placeholder="Redeem gift card number" pattern="[0-9]*"></label>
     <label>Redeem Gift Certificate<input name="dwfrm_billing_giftCertPIN" autocomplete="new-password" inputmode="numeric" placeholder="PIN" pattern="[0-9]*"></label>
     <label>Name on Card *<input name="dwfrm_billing_paymentMethods_creditCard_owner" placeholder="Name on Card"></label>
     <label>Type *<select name="dwfrm_billing_paymentMethods_creditCard_type"><option>Visa</option></select></label>
     <label>Number *<input name="dwfrm_billing_paymentMethods_creditCard_number" inputmode="numeric" maxlength="20" pattern="[0-9]*"></label>
     <label>Month *<select name="dwfrm_billing_paymentMethods_creditCard_expiration_month" minlength="0"><option value="1">January</option><option value="3">March</option></select></label>
     <label>Year *<select name="dwfrm_billing_paymentMethods_creditCard_expiration_year" minlength="0"><option>2029</option><option>2031</option></select></label>
     <label>Security Code *<input name="dwfrm_billing_paymentMethods_creditCard_cvn" inputmode="numeric" placeholder="CVV / CVC" pattern="[0-9]*"></label>
     <label>Enter coupon code<input name="dwfrm_billing_couponCode" placeholder="Enter promo code"></label>`,
    [null, null, "name", null, "number", null, null, "code", null],
  ),
  capture(
    "training/EN_B449b",
    `<input name="/atg/store/order/purchase/BillingFormHandler.creditCardNickname" id="atg_store_nickNameInput" maxlength="40" style="display:none">
     <select name="/atg/store/order/purchase/BillingFormHandler.creditCardType" id="atg_store_cardTypeSelect"><option value="">Choose Card Type*</option><option>Visa</option></select>
     <label>Card Number*<input name="/atg/store/order/purchase/BillingFormHandler.creditCardNumber" id="atg_store_cardNumberInput" autocomplete="off" maxlength="16"></label>
     <select name="/atg/store/order/purchase/BillingFormHandler.creditCardExpirationMonth" id="atg_store_expirationDateMonthSelect" title="Select Month"><option value="">Month*</option><option value="3">03 - Mar</option></select>
     <select name="/atg/store/order/purchase/BillingFormHandler.creditCardExpirationYear" id="atg_store_expirationDateYearSelect" title="Select Year"><option value="">Year*</option><option>2031</option></select>`,
    [null, "brand", "number", ["month", "3"], "year"],
  ),
  capture(
    "training/EN_B458a",
    `<label>Credit/Debit Card<input type="tel" name="addCreditCardNumber" id="cc-number" autocomplete="cc-number" placeholder="Credit/Debit Card"></label>
     <label>Exp. Date MM/YY<input type="tel" name="expiry_date" id="cc-exp-date" autocomplete="cc-exp" placeholder="Exp. Date MM/YY"></label>
     <label>Security Code<input type="tel" id="cc-cvc" autocomplete="off" maxlength="4" minlength="3" placeholder="Security Code"></label>
     <label>Promo &amp; Reward Codes<input id="promo-code" placeholder="Promo &amp; Reward Codes"></label>`,
    ["number", "expiry", "code", null],
  ),
  // The tax ID and installment count share the card field prefix.
  capture(
    "training/EN_B485a",
    `<label>Name on Card *<input name="dwfrm_checkout_paymentMethods_creditCard_owner" maxlength="40"></label>
     <label>Number *<input name="dwfrm_checkout_paymentMethods_creditCard_number" maxlength="16"></label>
     <label>Month *<select name="dwfrm_checkout_paymentMethods_creditCard_expiration_month"><option value="1">January</option><option value="3">March</option></select></label>
     <label>Year *<select name="dwfrm_checkout_paymentMethods_creditCard_expiration_year"><option>2029</option><option>2031</option></select></label>
     <label>Security Code *<input name="dwfrm_checkout_paymentMethods_creditCard_cvn" maxlength="4"></label>
     <label>Tax Registration number<input name="dwfrm_checkout_paymentMethods_creditCard_cpf" autocomplete="off" maxlength="25"></label>
     <label>Number of Installments<input name="dwfrm_checkout_paymentMethods_creditCard_installments" autocomplete="off" maxlength="2"></label>`,
    ["name", "number", null, null, "code", null, null],
  ),
  capture(
    "training/EN_B487a",
    `<select name="ctl00$MainContent$uxCardType" id="uxCardType"><option>Visa</option></select>
     <input name="ctl00$MainContent$uxCreditCardNumber" id="uxCreditCardNumber" maxlength="256">
     <input name="ctl00$MainContent$uxCardHolderName" id="uxCardHolderName" maxlength="100">
     <select name="ctl00$MainContent$uxExpirationMonth" id="uxExpirationMonth" aria-label="Credit card expiration month"><option value="1">January (1)</option><option value="3">March (3)</option></select>
     <select name="ctl00$MainContent$uxExpirationYear" id="uxExpirationYear" aria-label="Credit card expiration year"><option>2029</option><option>2031</option></select>
     <input name="ctl00$MainContent$uxCSCNumber" id="uxCSCNumber" maxlength="4">`,
    [null, "number", "name", null, null, "code"],
  ),
  capture(
    "training/EN_B500a",
    `<input name="form[cc_first_name]">
     <input name="form[cc_last_name]">
     <input name="form[cc_number]">
     <select name="form[cc_expiration_month]"><option value="01">1</option><option value="03">3</option></select>
     <select name="form[cc_expiration_year]"><option>2029</option><option>2031</option></select>
     <input name="form[cc_cvv2]" maxlength="4">`,
    [["name", "Ada"], ["name", "Lovelace"], "number", null, null, "code"],
  ),
  capture(
    "training/EN_B52b",
    `<label>Label this card<input name="ccInfo[cc_stripe_label]" id="ccLabel" maxlength="20" placeholder="eg. Travel Card"></label>
     <label>Name on card*<input name="ccInfo[fullName]" id="ccName" placeholder="Alex Example" data-stripe="name"></label>
     <label>Card number*<input id="ccNum" autocomplete="off" placeholder="XXXX XXXX XXXX XXXX" data-stripe="number"></label>
     <input name="ccInfo[cc_month_exp]" id="ccExpMonth" autocomplete="off" maxlength="2" placeholder="MM" data-stripe="exp_month">
     <input name="ccInfo[cc_year_exp]" id="ccExpYear" autocomplete="off" maxlength="2" placeholder="YY" data-stripe="exp_year">
     <label>Security Code*<input id="ccSecurity" autocomplete="off" placeholder="000" data-stripe="cvc"></label>`,
    [null, "name", "number", "month", ["year", "31"], "code"],
  ),
  capture(
    "training/EN_B56b",
    `<label>Card Number<input name="cardNumber"></label>
     <label>CVN<input name="cvv"></label>`,
    ["number", "code"],
  ),
  capture(
    "training/EN_B96b",
    `<label>* Name on Card<input name="dwfrm_paymentinstruments_creditcards_newcreditcard_owner" maxlength="40" placeholder="Name on Card"></label>
     <label>* Type<select name="dwfrm_paymentinstruments_creditcards_newcreditcard_type" aria-label="Type"><option>Visa</option></select></label>
     <label>* Number<input type="tel" name="dwfrm_paymentinstruments_creditcards_newcreditcard_number" maxlength="16" placeholder="Number"></label>
     <label>* Expiration Date<input name="dwfrm_paymentinstruments_creditcards_newcreditcard_expirationdate_date" autocomplete="cc-exp" maxlength="5" placeholder="MM/YY"></label>
     <label>* CVV<input type="tel" name="dwfrm_paymentinstruments_creditcards_newcreditcard_cvn" maxlength="4" minlength="3" placeholder="CVV"></label>`,
    ["name", null, "number", "expiry", "code"],
  ),
  capture(
    "training/EN_www.bme.com",
    `<label>Phone number:<input name="billing-phone_number" id="id_billing-phone_number" maxlength="50"></label>
     <label>Credit type:<select name="cc-credit_type" id="id_cc-credit_type"><option>MasterCard</option><option>Visa</option></select></label>
     <label>Card Holder Name:<input name="cc-card_holder_name" id="id_cc-card_holder_name" maxlength="60"></label>
     <label>Credit number:<input name="cc-credit_number" id="id_cc-credit_number" maxlength="20"></label>
     <label>Month expires:<select name="cc-month_expires" id="id_cc-month_expires"><option value="1">01</option><option value="3">03</option></select></label>
     <label>Year expires:<select name="cc-year_expires" id="id_cc-year_expires"><option>2029</option><option>2031</option></select></label>
     <label>CCV code:<input name="cc-ccv" id="id_cc-ccv" maxlength="4"></label>`,
    [null, null, "name", "number", null, null, "code"],
  ),
  // The date pickers are read-only text boxes.
  capture(
    "training/EN_www.imaonlinestore.com",
    `<input name="ctl00$CheckoutPaymentInformationControl$CustomerPaymentsControl$tbCreditCardNumber">
     <input name="ctl00$CheckoutPaymentInformationControl$CustomerPaymentsControl$tbNameOnCard">
     <input name="ctl00$CheckoutPaymentInformationControl$CustomerPaymentsControl$cbMonth" id="ctl00_CheckoutPaymentInformationControl_CustomerPaymentsControl_cbMonth_Input" autocomplete="off" readonly>
     <input name="ctl00$CheckoutPaymentInformationControl$CustomerPaymentsControl$cbYear" id="ctl00_CheckoutPaymentInformationControl_CustomerPaymentsControl_cbYear_Input" autocomplete="off" readonly>
     <input name="ctl00$CheckoutPaymentInformationControl$CustomerPaymentsControl$tbCvv2">`,
    ["number", "name", null, null, "code"],
  ),
  capture(
    "training/EN_www.jbox.com",
    `<label>* Credit Card Type<select name="payment[cc_type]" id="transarmor_cc_type" autocomplete="off"><option value="">--Please Select--</option><option value="VI">Visa</option></select></label>
     <label>* Credit Card Number<input name="payment[cc_number]" id="transarmor_cc_number" autocomplete="off" title="Credit Card Number"></label>
     <label>* Expiration Date<select name="payment[cc_exp_month]" id="transarmor_expiration" autocomplete="off"><option value="">Month</option><option value="3">03 - March</option></select></label>
     <select name="payment[cc_exp_year]" id="transarmor_expiration_yr" autocomplete="off"><option value="">Year</option><option>2031</option></select>
     <label>* Card Verification Number<input name="payment[cc_cid]" id="transarmor_cc_cid" autocomplete="off" title="Card Verification Number"></label>`,
    [["brand", "VI"], "number", ["month", "3"], "year", "code"],
  ),
  capture(
    "training/EN_www.pro.imdb.com",
    `<label>Name on card<input name="ppw-accountHolderName" autocomplete="off" maxlength="50"></label>
     <label>Card number<input type="tel" name="addCreditCardNumber" autocomplete="off"></label>
     <label>Expiration date<select name="ppw-expirationDate_month" autocomplete="off"><option value="1">01</option><option value="3">03</option></select></label>
     <select name="ppw-expirationDate_year" autocomplete="off"><option>2029</option><option>2031</option></select>`,
    ["name", "number", null, null],
  ),
  capture(
    "training/EN_www.store.volusion.com",
    `<select name="PaymentMethodType" style="display:none"><option>Credit Card</option></select>
     <select name="CreditCardType" style="display:none"><option value="5">Visa</option></select>
     <label>Card Type<input name="CreditCardNumber" id="card_number" autocomplete="off" maxlength="20" placeholder="Card Number"></label>
     <label>Name on Card<input name="CardHoldersName" id="card_name" maxlength="128" placeholder="Name on Card"></label>
     <label>Expiration Date<select name="CC_ExpDate_Month" id="card_exp_month"><option value="">Month</option><option value="03">03 - March</option></select></label>
     <select name="CC_ExpDate_Year" id="card_exp_year"><option value="">Year</option><option>2031</option></select>
     <label>Security Code<input name="CVV2" id="card_cvv" autocomplete="off" maxlength="64" placeholder="Security Code"></label>`,
    [null, null, "number", "name", "month", "year", "code"],
  ),
  capture(
    "training/EN_www.thebay.com",
    `<label>Name on Card<input name="dwfrm_billing_creditCardFields_cardOwner" id="cardOwner" autocomplete="cc-name" maxlength="50"></label>
     <label>Credit Card Number<input type="tel" name="dwfrm_billing_creditCardFields_cardNumber" id="cardNumber" autocomplete="cc-number"></label>
     <label>Expiry Date<input type="tel" name="dwfrm_billing_creditCardFields_cardExpiration" id="cardExpiration" autocomplete="off" maxlength="5"></label>
     <select name="dwfrm_billing_creditCardFields_expirationMonth" id="expirationMonth" autocomplete="cc-exp-month" style="display:none"><option value="">month</option></select>
     <select name="dwfrm_billing_creditCardFields_expirationYear" id="expirationYear" autocomplete="cc-exp-year" style="display:none"><option value="">year</option></select>
     <label>CVV<input type="number" name="dwfrm_billing_creditCardFields_securityCode" id="securityCode" maxlength="4"></label>
     <label>Card Number<input type="tel" id="gcCardNumber" maxlength="16" minlength="11"></label>
     <label>PIN<input type="tel" id="accessNumber" maxlength="4" minlength="4"></label>`,
    ["name", "number", "expiry", null, null, "code", null, null],
  ),
  capture(
    "training/FR_www.ebay.fr",
    `<label>Numéro de carte<input type="tel" name="cardNumber" autocomplete="cc-number"></label>
     <label>Date d'expiration<input type="tel" name="cardExpiryDate" autocomplete="cc-exp" placeholder="MM / AA"></label>
     <label>Code de sécurité<input type="tel" name="securityCode" autocomplete="cc-csc" maxlength="4" placeholder="3 ou 4 chiffres" pattern="[0-9]*"></label>
     <label>Prénom<input name="cardHolderFirstName" autocomplete="cc-given-name" placeholder="Saisissez le prénom sur la carte"></label>
     <label>Nom<input name="cardHolderLastName" autocomplete="cc-family-name" placeholder="Saisissez le nom sur la carte"></label>`,
    ["number", "expiry", "code", ["name", "Ada"], ["name", "Lovelace"]],
  ),
  capture(
    "training/FR_www.gammvert.fr",
    `<label>Card number:<input type="tel" name="cardNumberField" autocomplete="OFF" maxlength="19"></label>
     <label>Month:<select name="expirydatefield-month"><option>01</option><option>03</option></select></label>
     <label>Year:<select name="expirydatefield-year"><option>2029</option><option>2031</option></select></label>
     <label>Security code:<input type="tel" name="cvvfield" autocomplete="OFF" maxlength="3"></label>`,
    ["number", null, null, "code"],
  ),
  // Visible proxies sit next to hidden controls. The proxy selects have no choices.
  capture(
    "training/FR_www.thomann.fr",
    `<input id="paymentCCNr" autocomplete="cc-number" style="display:none">
     <label>Numéro de la carte<input name="ccnr" autocomplete="cc-number"></label>
     <select name="ccvalidmn" id="paymentCCValidMnth" style="display:none"><option value="">Mois</option><option value="3">03</option></select>
     <label>Mois<select></select></label>
     <select name="ccvalidyr" id="paymentCCValidYear" style="display:none"><option value="">Année</option><option>2023</option></select>
     <label>Année<select></select></label>
     <input id="paymentCCPZ" autocomplete="cc-csc" style="display:none">
     <label>Code de sécurité (CSC2)<input name="ccpz" autocomplete="cc-csc"></label>
     <input id="paymentCCOwner" autocomplete="cc-name" style="display:none">
     <label>Nom du détenteur<input name="ccinhaber" autocomplete="cc-name"></label>
     <label>Numéro de chèque-cadeau<input id="couponAddNumber" autocomplete="off" maxlength="40"></label>`,
    [null, "number", null, null, null, null, null, "code", null, "name", null],
  ),
  capture(
    "training/FR_www.yesstyle.ca",
    `<label>Numéro de carte<input name="creditCardNumber"></label>
     <label>CVC<input name="cvc" autocomplete="off"></label>
     <select name="expirationMonth" style="display:none"><option></option></select>
     <select name="expirationYear" style="display:none"><option></option></select>
     <label>Prénom<input name="cardHolderFirstName"></label>
     <label>Nom<input name="cardHolderLastName"></label>`,
    ["number", "code", null, null, ["name", "Ada"], ["name", "Lovelace"]],
  ),
  capture(
    "training/QA_AE_uae.sharafdg.com",
    `<input name="gift_card_number" autocomplete="OFF" placeholder="Enter Gift Card Number">
     <input name="gift_card_pin" autocomplete="OFF" placeholder="Enter gift card pin">
     <input autocomplete="off" maxlength="50" placeholder="Name on Card">
     <input autocomplete="off" inputmode="numeric" maxlength="19" placeholder="Card Number">
     <input autocomplete="off" inputmode="numeric" maxlength="2" placeholder="MM">
     <input autocomplete="off" inputmode="numeric" maxlength="2" placeholder="YY">
     <input autocomplete="off" inputmode="numeric" maxlength="4" placeholder="CVV">`,
    [null, null, "name", "number", "month", ["year", "31"], "code"],
  ),
  capture(
    "training/QA_AE_www.homeboxstores.com",
    `<label>Card number<input name="cardNumber" id="num2-field2" autocomplete="off" placeholder="Enter your card number"></label>
     <label>Expiry Date<input type="tel" name="expiryDate" id="expDate-field31" maxlength="5" placeholder="MM / YY"></label>
     <label>CVV<input type="password" name="cvvNumber" id="cvv-field3" autocomplete="off" maxlength="4" minlength="3" placeholder="CVV"></label>
     <label>Name on Card<input name="nameOnCard" id="ncard2-field13" autocomplete="off" maxlength="30" placeholder="Name on card"></label>`,
    ["number", "expiry", "code", "name"],
  ),
  capture(
    "training/QA_CA_www.urbanbarn.com",
    `<label>Card Number<input name="dwfrm_billing_paymentMethods_creditCard_number" inputmode="numeric" maxlength="19" pattern="[0-9]*"></label>
     <label>MM/YY<input name="dwfrm_billing_paymentMethods_creditCard_expiration_expdate" inputmode="numeric" maxlength="5" pattern="[0-9]*"></label>
     <select name="dwfrm_billing_paymentMethods_creditCard_type" style="display:none"><option>Visa</option></select>
     <label>CVC<input name="dwfrm_billing_paymentMethods_creditCard_cvn" inputmode="numeric" maxlength="4" pattern="[0-9]*"></label>
     <label>Name on Card<input name="dwfrm_billing_paymentMethods_creditCard_owner"></label>
     <label>Gift Card Number Required<input id="giftCardNumber" maxlength="30"></label>
     <label>PIN Required<input id="giftCardPin" maxlength="10"></label>`,
    ["number", "expiry", null, "code", "name", null, null],
  ),
  // The expiration and security code panel is collapsed at capture time.
  capture(
    "training/QA_ES_www.kohls.com",
    `<label>Name on Card<input name="nameOnCard" id="cardholder-name" maxlength="90" minlength="2"></label>
     <input type="tel" name="cardNum" maxlength="16" minlength="12" aria-label="Card number">
     <input name="expMonth" maxlength="5" minlength="5" placeholder="MM/YY" aria-label="Expiration date" style="display:none">
     <input type="tel" name="cvv" maxlength="4" minlength="3" placeholder="3-4 digit code" aria-label="CVV" style="display:none">`,
    ["name", "number", null, null],
  ),
  capture(
    "training/QA_FI_www.partioaitta.fi",
    `<label>Kortinhaltija*<input name="ccname" id="credit-card-holder" autocomplete="section-pay cc-name" placeholder="Kortinhaltija"></label>
     <label>Kortin numero*<input type="tel" name="cardnumber" id="creditcard-cardnumber" autocomplete="section-pay cc-number" placeholder="Kortin numero"></label>
     <label>CVC*<input type="tel" name="cvc" id="creditcard-securitynumber" autocomplete="section-pay cc-csc" maxlength="3" placeholder="CVC"></label>
     <label>Ablaufmonat<select name="ccmonth" id="creditcard-expire-month-id" autocomplete="section-pay cc-exp-month"><option value="">Kuukausi</option><option>03</option></select></label>
     <select name="ccyear" autocomplete="section-pay cc-exp-year"><option value="">Vuosi</option><option>2031</option></select>`,
    ["name", "number", "code", "month", "year"],
  ),
  capture(
    "training/QA_GR_www.sephora.gr",
    `<label>Αριθμός Giftcard *<input name="dwfrm_billing_paymentMethods_prosodieGiftCard_number" maxlength="13" minlength="0" pattern="[0-9]*"></label>
     <label>Κωδικός *<input name="dwfrm_billing_paymentMethods_prosodieGiftCard_pin" maxlength="4" minlength="0" pattern="[0-9]*"></label>
     <label>Ονοματεπώνυμο στην κάρτα *<input name="dwfrm_billing_paymentMethods_creditCard_owner" maxlength="40" minlength="0"></label>
     <label>Type *<select name="dwfrm_billing_paymentMethods_creditCard_type" minlength="0"><option>Visa</option></select></label>
     <label>Αριθμός κάρτας *<input name="dwfrm_billing_paymentMethods_creditCard_number" autocomplete="cc-number" maxlength="19" minlength="15" pattern="[0-9]*"></label>
     <label>MM *<input type="tel" name="dwfrm_billing_paymentMethods_creditCard_expiration_month" autocomplete="cc-exp-month" maxlength="2" minlength="2" placeholder="MM"></label>
     <label>ΕΕ *<input type="tel" name="dwfrm_billing_paymentMethods_creditCard_expiration_year" autocomplete="cc-exp-year" maxlength="2" minlength="2" placeholder="ΕΕ"></label>
     <label>CVV *<input type="tel" name="dwfrm_billing_paymentMethods_creditCard_cvn" autocomplete="off" maxlength="4" minlength="3" placeholder="000" pattern="[0-9]*"></label>`,
    [null, null, "name", null, "number", "month", ["year", "31"], "code"],
  ),
  capture(
    "training/QA_IT_checkout.lookfantastic.it",
    `<label>Card number<input name="paymentCard.creditCardNumber" id="credit-card-num" autocomplete="cc-number"></label>
     <label>Name on the card<input name="paymentCard.nameOnCard" id="credit-card-name-on-card" autocomplete="cc-name"></label>
     <label>Expiration date<select name="paymentCard.expirationMonth" id="expiration-month" autocomplete="cc-exp-month"><option value="">Mese</option><option>03</option></select></label>
     <label>Year of expiry<select name="paymentCard.expirationYear" id="expiration-year" autocomplete="cc-exp-year"><option value="">Anno</option><option value="2031">31</option></select></label>
     <label>Security Code (CV2)<input name="paymentCard.cv2" id="credit-card-cv2" autocomplete="cc-csc"></label>`,
    ["number", "name", "month", "year", "code"],
  ),
  capture(
    "training/QA_IT_www.euronics.it",
    `<label>Numero di carta*<input name="dwfrm_billing_creditCardFields_cardNumber" id="cardNumber" autocomplete="cc-number" maxlength="20"></label>
     <label>Codice di sicurezza<input name="dwfrm_billing_creditCardFields_securityCode" id="securityCode" maxlength="4"></label>
     <label>Mese di scadenza<select name="dwfrm_billing_creditCardFields_expirationMonth" id="expirationMonth" autocomplete="cc-exp-month"><option value="">mese</option><option value="3">03</option></select></label>
     <label>Anno di scadenza<select name="dwfrm_billing_creditCardFields_expirationYear" id="expirationYear" autocomplete="cc-exp-year"><option value="">anno</option><option>2031</option></select></label>
     <label>Numero di telefono<input type="tel" name="dwfrm_billing_creditCardFields_phone" id="phoneNumber" maxlength="20"></label>`,
    ["number", "code", ["month", "3"], "year", null],
  ),
  capture(
    "training/QA_IT_www.patriziapepe.com",
    `<label>*Numero carta<input name="dwfrm_billing_creditCardFields_cardNumber" id="cardNumber" maxlength="20"></label>
     <label>*Mese di scadenza<select name="dwfrm_billing_creditCardFields_expirationMonth" id="expirationMonth" autocomplete="cc-exp-month"><option></option><option value="3">03</option></select></label>
     <label>*Anno di scadenza<select name="dwfrm_billing_creditCardFields_expirationYear" id="expirationYear" autocomplete="cc-exp-year"><option></option><option>2031</option></select></label>
     <label>*CVV<input name="dwfrm_billing_creditCardFields_securityCode" id="securityCode" maxlength="4"></label>
     <label>*Intestatario carta<input name="dwfrm_billing_creditCardFields_cardOwner" id="cardOwner" maxlength="100"></label>`,
    ["number", ["month", "3"], "year", "code", "name"],
  ),
  // The store card panel uses two cardholder name fields.
  capture(
    "training/QA_MX_www.elpalaciodehierro.com",
    `<label>Número de la Tarjeta<input type="tel" name="dwfrm_billing_palacioCardFields_cardNumber" autocomplete="cc-number" maxlength="20" minlength="14"></label>
     <label>MM/YY<input type="tel" name="dwfrm_billing_palacioCardFields_expirationDate" maxlength="5"></label>
     <label>CVV<input type="password" name="dwfrm_billing_palacioCardFields_securityCode" autocomplete="new-password" inputmode="numeric" maxlength="3" pattern="[0-9]*"></label>
     <label>Primer Nombre<input name="dwfrm_billing_palacioCardFields_cardOwner" maxlength="90"></label>
     <label>Apellido Paterno<input name="dwfrm_billing_palacioCardFields_cardOwner2" maxlength="90"></label>`,
    ["number", "expiry", "code", ["name", "Ada"], ["name", "Lovelace"]],
  ),
  capture(
    "training/QA_PL_www.lacoste.pl",
    `<input name="card_holder" autocomplete="off">
     <input type="tel" name="card_number" autocomplete="off">
     <select name="card_month"><option>1</option><option>3</option></select>
     <select name="card_year"><option>2029</option><option>2031</option></select>
     <input type="tel" name="card_cvv" autocomplete="off" maxlength="3">`,
    ["name", "number", null, null, "code"],
  ),
  capture(
    "training/QA_SA_www.faces.sa",
    `<input type="tel" name="dwfrm_qwikcilverForm_qwikcilverCardNumber" maxlength="16" minlength="16" placeholder="Enter Gift Card code" aria-label="Apply Gift Card">
     <input name="dwfrm_billing_creditCardFields_cardOwner" id="id_dwfrm_billing_creditCardFields_cardOwner" minlength="2" style="display:none">
     <input name="dwfrm_billing_creditCardFields_cardNumber" id="id_dwfrm_billing_creditCardFields_cardNumber" autocomplete="cc-number" inputmode="decimal" maxlength="20" minlength="15">
     <label>Expiry Date<input id="inputExpDate" maxlength="7" placeholder="Expires (MM/YY)"></label>
     <select name="dwfrm_billing_creditCardFields_expirationMonth" id="expirationMonth" autocomplete="cc-exp-month" style="display:none"><option value="">MM</option></select>
     <select name="dwfrm_billing_creditCardFields_expirationYear" id="expirationYear" autocomplete="cc-exp-year" style="display:none"><option value="">YYYY</option></select>
     <label>Security code<input type="password" name="dwfrm_billing_creditCardFields_securityCode" id="securityCode" inputmode="decimal" maxlength="4" minlength="3"></label>`,
    [null, null, "number", "expiry", null, null, "code"],
  ),
  capture(
    "training/QA_TR_www.boyner.com.tr",
    `<label>Kart Numarası<input name="cardNumber"></label>
     <label>Kart Üzerindeki Ad Soyad<input name="cardName" maxlength="36"></label>
     <label>Son Kullanma Tarihi<input name="expireDate"></label>
     <label>CVV<input name="secureCode"></label>`,
    ["number", "name", "expiry", "code"],
  ),
  capture(
    "training/QA_TR_www.pttavm.com",
    `<label>Card Number *<input name="cardNumber" inputmode="numeric" maxlength="200" pattern="[0-9]*"></label>
     <label>Name on Card *<input name="cardName" maxlength="200"></label>
     <label>Expiration Date *<input name="expiryDate" inputmode="numeric" maxlength="5" pattern="[0-9]*"></label>
     <label>CVC *<input name="cvc" inputmode="numeric" maxlength="3" pattern="[0-9]*"></label>`,
    ["number", "name", "expiry", "code"],
  ),
  capture(
    "training/QA_UK_www.peacocks.co.uk",
    `<label>Enter your gift card number<input id="giftCertCode" placeholder="Enter 19 digit gift card number..."></label>
     <label>Gift card pin number<input id="giftCertPin" placeholder="4 digit pin..."></label>
     <label>Card holder name<input name="dwfrm_billing_creditCardFields_cardOwner" id="cardOwner" maxlength="50" placeholder="Enter the name on your card..."></label>
     <label>Card number<input name="dwfrm_billing_creditCardFields_cardNumber" id="cardNumber" autocomplete="cc-number" maxlength="23" placeholder="e.g 0000 0000 0000 0000"></label>
     <label>Expiry date<select name="dwfrm_billing_creditCardFields_expirationMonth" id="expirationMonth" autocomplete="cc-exp-month"><option value="">Month</option><option value="3">03</option></select></label>
     <select name="dwfrm_billing_creditCardFields_expirationYear" id="expirationYear" autocomplete="cc-exp-year" aria-label="Choose a year"><option value="">Year</option><option>2031</option></select>
     <label>Security code<input name="dwfrm_billing_creditCardFields_securityCode" id="securityCode" maxlength="4" placeholder="e.g. 123"></label>`,
    [null, null, "name", "number", ["month", "3"], "year", "code"],
  ),
];
