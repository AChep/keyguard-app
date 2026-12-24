import { local, type Checkout, type Expected } from "./cases.ts";

// Field reductions from DuckDuckGo's archived test forms. IDs use the source basename without .html.
// https://github.com/duckduckgo/duckduckgo-autofill/tree/e48654e14f81c8ee4bc96fd11635a818c1083599/test-forms
// Keep active controls, labels, adjacent nonpayment fields and select semantics.
// Omit dynamic IDs, page scripts, values and unrelated options. Shift years to the test card's era.
function merchant(file: string, html: string, expected: Expected[]) {
  return local("duckduckgo/" + file, `<form>${html}</form>`, expected);
}

function unrelated(file: string, html: string, count: number) {
  return local("duckduckgo/" + file, `<form>${html}</form>`, Array<null>(count).fill(null), { refuse: "negative" });
}

// Preserve both the minimal reproduction and the original 12 × 14 option counts.
// Shift the full calendar and test card together so it still represents future years.
function malta(full: boolean): Checkout {
  const now = new Date().getFullYear();
  const chosen = full ? now + 2 : 2031;
  const options = (count: number, start: number) =>
    Array.from({ length: count }, (_, i) => `<option>${String(start + i).padStart(2, "0")}</option>`).join("");
  const months = full ? options(12, 1) : options(1, 3);
  const years = full ? options(14, now) : options(1, chosen);
  const fixture = merchant(
    full ? "malta-taxes-full-calendar" : "malta-taxes-payment-form",
    `<div>Card Type *<select name="ddlType"><option value="">--- Select Card Type ---</option><option>CASHLINK</option><option>MASTERCARD</option><option>VISA</option></select></div>
     <div>Card Number *<input name="txtCardNum" maxlength="20"></div>
     <div>Expiry *<select name="ddlMonth"><option value="">--- Month ---</option>${months}</select>
     <select name="ddlYear"><option value="">--- Year ---</option>${years}</select></div>
     <input type="password" name="txtCVV" maxlength="4" style="display:none">
     <div>Card Holder Name *<input name="txtCardHolder"></div>
     <div>E-mail *<input name="txtEmail"></div>
     <input name="txtAmount" disabled>`,
    [["brand", "VISA"], "number", "month", ["year", String(chosen)], null, "name", null, null],
  );
  fixture.card = { year: String(chosen) };
  return fixture;
}

export const duckDuckGoCases: Checkout[] = [
  merchant(
    "acehardware_com_checkout",
    `<label>Card number *<input name="cc-number" autocomplete="cc-number" placeholder="Card number *" inputmode="numeric" maxlength="19"></label>
     <label>MM/YY *<input name="cc-exp" autocomplete="cc-exp" placeholder="MM/YY *" inputmode="numeric" maxlength="5"></label>
     <label>CVC *<input name="cc-cvc" autocomplete="off" placeholder="CVC *" inputmode="numeric" maxlength="4"></label>
     <label>First name*<input name="firstName" id="new_firstName" autocomplete="given-name" placeholder="First name*"></label>
     <label>Last name*<input name="lastNameOrSurname" id="new_lastNameOrSurname" autocomplete="family-name" placeholder="Last name*"></label>
     <label>ZIP code*<input name="postalOrZipCode" id="new_postalOrZipCode" autocomplete="postal-code" placeholder="ZIP code*" inputmode="numeric" maxlength="10"></label>`,
    ["number", "expiry", "code", null, null, null],
  ),
  merchant(
    "alaskaair_checkout",
    `<label>Code<input name="GiftCardsAndCertificatesInformation.GiftCardOrCertificateEntries[0].Code" autocomplete="off" maxlength="23"></label>
     <label>PIN<input type="password" name="GiftCardsAndCertificatesInformation.GiftCardOrCertificateEntries[0].PIN" autocomplete="off" maxlength="6"></label>
     <input name="CreditCardInformation.BillingCreditCardEntry.CardNumber" aria-label="Card number" maxlength="24">
     <select name="CreditCardInformation.BillingCreditCardEntry.ExpirationMonths_Selected" aria-label="Expiration month"><option value="">Month</option><option>3</option><option value="">None</option></select>
     <select name="CreditCardInformation.BillingCreditCardEntry.ExpirationYears_Selected" aria-label="Expiration year"><option value="">Year</option><option>2031</option><option value="">None</option></select>
     <input name="CreditCardInformation.BillingCreditCardEntry.SecurityCode" aria-label="Security code" maxlength="4">
     <input name="CreditCardInformation.BillingCreditCardEntry.CardPersonName" aria-label="Name on card" maxlength="38">
     <label>Zip/postal code<input name="CreditCardInformation.BillingAddressEntry.PostalCode" maxlength="10"></label>`,
    [null, null, "number", ["month", "3"], "year", "code", "name", null],
  ),
  merchant(
    "amazon-mobile-payment-form",
    `<input type="tel" name="addCreditCardNumber" autocomplete="off" placeholder="Card number">
     <input type="tel" name="ppw-expirationDate_combinedMonthYear" autocomplete="off" placeholder="MM / YY" maxlength="7">
     <input type="tel" name="addCreditCardVerificationNumber" autocomplete="off" placeholder="3-4 digit code" maxlength="4">
     <input name="ppw-accountHolderName" autocomplete="off" placeholder="First and last name" maxlength="50">
     <input type="tel" name="ppw-addCreditCardPostalCode" autocomplete="off" placeholder="Enter Postal Code" maxlength="8">`,
    ["number", "expiry", "code", "name", null],
  ),
  // A default month and year are selected before the user adds the card.
  merchant(
    "amazon_card",
    `<label>Card number<input type="tel" name="addCreditCardNumber" autocomplete="off"></label>
     <label>Name on card<input name="ppw-accountHolderName" autocomplete="off" maxlength="50"></label>
     <label>Expiration date<select name="ppw-expirationDate_month" autocomplete="off"><option value="1" selected>01</option><option value="3">03</option></select></label>
     <select name="ppw-expirationDate_year" autocomplete="off"><option selected>2029</option><option>2031</option></select>
     <label>Set as default payment method<input type="checkbox" name="ppw-updateEverywhereAddCreditCard"></label>`,
    ["number", "name", null, null, null],
  ),
  // The input named "Expiration Month" takes the whole date.
  merchant(
    "att_credit_card",
    `<select><option value="-1">Select</option><option value="0">Credit card</option><option value="1">Debit card</option></select>
     <input type="tel" name="cardNumber" autocomplete="none" aria-label="tel Card number" maxlength="19">
     <input type="tel" name="Expiration Month" autocomplete="none" placeholder="mm/yy" aria-label="tel EXPIRATION" maxlength="5">
     <input type="tel" name="CVV" autocomplete="none" placeholder="3 digits" aria-label="tel Security code" maxlength="3">
     <input type="tel" name="zipCode" autocomplete="none" aria-label="tel Billing ZIP Code" maxlength="5">
     <input name="nameOnCard" autocomplete="none" placeholder="Cardholder name" aria-label="text Name on card" maxlength="35">`,
    [null, "number", "expiry", "code", null, "name"],
  ),
  merchant(
    "bestbuy_checkout",
    `<label>Phone Number<input type="tel" id="user.phone" autocomplete="off" maxlength="12"></label>
     <label>Credit Card or Debit Card Number<input type="tel" id="optimized-cc-card-number" autocomplete="cc-number" maxlength="19"></label>
     <label>Expiration Date Month<select name="expiration-month" autocomplete="off"><option value="">MM</option><option>03</option></select></label>
     <label>Expiration Date Year<select name="expiration-year" autocomplete="off"><option value="">YYYY</option><option>2031</option></select></label>
     <label>Security Code<input type="tel" id="credit-card-cvv" autocomplete="off" maxlength="3"></label>
     <label>First Name<input name="firstName" autocomplete="off" maxlength="50"></label>
     <label>Last Name<input name="lastName" autocomplete="off" maxlength="50"></label>
     <label>ZIP Code<input type="tel" name="zipcode" autocomplete="off" maxlength="5"></label>`,
    [null, "number", "month", "year", "code", null, null, null],
  ),
  merchant(
    "brickit_payment-form",
    `<label>Card No<input name="payment[card_no]" id="payment_card_no"></label>
     <label>Name<input name="payment[name]" id="payment_name"></label>
     <label>Expiration Date<select name="payment[exp_month]" id="payment_exp_month"><option value=""></option><option>03</option></select></label>
     <select name="payment[exp_year]" id="payment_exp_year"><option value=""></option><option>2031</option></select>
     <label>CSC<input name="payment[csc]" id="payment_csc"></label>
     <input type="checkbox" name="policy-consent">`,
    ["number", "name", "month", "year", "code", null],
  ),
  merchant(
    "chewy_checkout",
    `<label>Full Name<input id="shipping-full-name-textbox" autocomplete="name" maxlength="35"></label>
     <label>Apply Chewy Gift Card<input type="checkbox" name="gc" id="gift-card-checkbox"></label>
     <label>Credit or Debit Card<input type="radio" name="PaymentMethod" id="creditCardRadio"></label>
     <label>Name on Card<input name="creditCard.cardholderName" id="credit-card-name-textbox" autocomplete="cc-name" maxlength="50"></label>
     <label>Card Number<input type="tel" name="creditCard.accountNumber" id="credit-card-number-textbox" autocomplete="cc-number"></label>
     <label>Exp. Month<select name="creditCard.expirationMonth" id="credit-card-expMonth-dropdown" autocomplete="cc-exp-month"><option value=""></option><option value="3">03</option></select></label>
     <label>Exp. Year<select name="creditCard.expirationYear" id="credit-card-expYear-dropdown" autocomplete="cc-exp-year"><option value=""></option><option>2031</option></select></label>
     <label>CVV<input type="tel" id="cc-cvv-code" autocomplete="cc-csc" maxlength="4"></label>
     <label>Billing address same as shipping address<input type="checkbox" name="useExistingAddress" id="billing-address-checkbox"></label>`,
    [null, null, null, "name", "number", ["month", "3"], "year", "code", null],
  ),
  merchant(
    "containerstore_checkout",
    `<input type="tel">
     <input type="tel" name="giftCardPin">
     <label>Payment Card<input type="radio" name="paymentMethod" id="billing-cc" checked></label>
     <input type="tel" name="creditCardForm.ccNumber" placeholder="1234 1234 1234 1234" maxlength="19">
     <input name="creditCardForm.expDate" placeholder="MM/YY">
     <input type="password" name="creditCardForm.cvv" placeholder="...">
     <label>Billing Address for card is same as Shipping<input type="checkbox" name="copyShipAddress" id="copy-ship-address" checked></label>
     <input name="promoCode" placeholder="Enter promo code">`,
    [null, null, null, "number", "expiry", "code", null, null],
  ),
  // Flattened fields with inactive, read-only card inputs and visually hidden mirrors.
  merchant(
    "costco_checkout",
    `<label>Card Number<input id="account" autocomplete="off" maxlength="19" readonly style="display:none"></label>
     <label>Card Number<input type="tel" id="number" maxlength="22"></label>
     <input id="nameOnCard" style="display:none">
     <input id="expiryMonth" style="display:none">
     <input id="expiryYear" style="display:none">
     <label>Expiration Date<input name="cc_expiry_date" autocomplete="off" placeholder="MM/YY" maxlength="5" title="Expiration Date"></label>
     <label>CVV Code<input id="cc_cvc" autocomplete="off" maxlength="4" readonly style="display:none"></label>
     <label>Security Code<input type="tel" id="securityCode" maxlength="4"></label>
     <label>Cardholder Name<input name="cc_nameoncard" autocomplete="off" title="Cardholder Name"></label>
     <label>Save as Default Payment Method<input type="checkbox" name="save_CC"></label>
     <label>Membership Number<input name="add-membership-number" maxlength="12"></label>`,
    [null, "number", null, null, null, "expiry", null, "code", "name", null, null],
  ),
  merchant(
    "ebay_checkout",
    `<label>Card number<input type="tel" name="cardNumber" autocomplete="cc-number"></label>
     <label>Expiration date<input type="tel" name="cardExpiryDate" autocomplete="cc-exp" placeholder="MM / YY"></label>
     <label>Security code<input type="tel" name="securityCode" autocomplete="cc-csc" placeholder="3 or 4 digits" maxlength="4"></label>
     <label>First name<input name="cardHolderFirstName" autocomplete="cc-given-name" placeholder="Enter first name on card"></label>
     <label>Last name<input name="cardHolderLastName" autocomplete="cc-family-name" placeholder="Enter last name on card"></label>
     <label>Remember this card for future orders<input type="checkbox" id="rememberCard" checked></label>`,
    ["number", "expiry", "code", ["name", "Ada"], ["name", "Lovelace"], null],
  ),
  merchant(
    "etsy_checkout",
    `<label>Name on card<input name="card[name]" id="cc-name--paymentstep"></label>
     <label>Card number<input type="tel" name="card[number]" id="cc-num--paymentstep" aria-label="Credit card number"></label>
     <label>Credit card expiration month<select name="card[exp_mon]"><option>1</option><option>3</option></select></label>
     <label>Credit card expiration year<select name="card[exp_year]"><option>2029</option><option>2031</option></select></label>
     <input type="tel" name="card[ccv]" id="cc-ccv--paymentstep" autocomplete="off" aria-label="Security code" maxlength="4">
     <label>My billing address is the same as my delivery address<input type="checkbox" name="card[billing_address_id]" id="same-shipping-address-checkbox--paymentstep" checked></label>
     <label>Full name<input name="name" id="name37-input" autocomplete="name"></label>`,
    ["name", "number", null, null, "code", null, null],
  ),
  merchant(
    "google_store_checkout",
    `<span id="ariaId_10">Card number</span><input type="tel" name="cardnumber" autocomplete="cc-number" aria-labelledby="ariaId_10">
     <span id="ariaId_12">MM</span><input type="tel" name="ccmonth" autocomplete="cc-exp-month" maxlength="2" aria-labelledby="ariaId_12">
     <span id="ariaId_14">YY</span><input type="tel" name="ccyear" autocomplete="cc-exp-year" maxlength="2" aria-labelledby="ariaId_14">
     <span id="ariaId_16">CVC</span><input type="tel" name="cvc" autocomplete="cc-csc" maxlength="4" aria-labelledby="ariaId_16">
     <span id="ariaId_18">Cardholder name</span><input name="ccname" autocomplete="cc-name" aria-labelledby="ariaId_18">`,
    ["number", "month", ["year", "31"], "code", "name"],
  ),
  // The CVV label is a sibling of an unnamed field, with no for attribute.
  merchant(
    "lakeshorelearning_checkout",
    `<input maxlength="80" style="display:none">
     <div><label>Card #</label><input id="cc-num" maxlength="16"></div>
     <div><label>Exp. Date</label><select id="dd-new-cc-month"><option value="">MM</option><option>03</option></select>
     <select id="dd-new-cc-year"><option value="">YY</option><option value="2031">31</option></select></div>
     <div><label>CVV</label><input maxlength="4"></div>`,
    [null, "number", "month", "year", "code"],
  ),
  merchant(
    "lowes_checkout",
    `<label>Credit Card Number<input name="cardNumber" autocomplete="off"></label>
     <label>Exp. Date<input name="expiryDate" autocomplete="off" maxlength="5"></label>
     <label>CVV<input name="cvv" autocomplete="off" maxlength="3"></label>
     <label>Email<input name="email"></label>
     <label>Phone Number<input name="phone" maxlength="12"></label>`,
    ["number", "expiry", "code", null, null],
  ),
  // The CVV container starts hidden until a card type is chosen.
  malta(false),
  malta(true),
  merchant(
    "netflix_payment-form",
    `<label>Card number<input type="tel" name="creditCardNumber" id="id_creditCardNumber" autocomplete="cc-number" maxlength="19"></label>
     <label>Expiration date<input type="tel" name="creditExpirationMonth" id="id_creditExpirationMonth" autocomplete="cc-exp" placeholder="MM/YY"></label>
     <label>CVV<input type="tel" name="creditCardSecurityCode" id="id_creditCardSecurityCode" autocomplete="cc-csc" maxlength="4"></label>
     <label>First name<input name="firstName" id="id_firstName" autocomplete="cc-given-name" maxlength="100"></label>
     <label>Last name<input name="lastName" id="id_lastName" autocomplete="cc-family-name"></label>`,
    ["number", "expiry", "code", ["name", "Ada"], ["name", "Lovelace"]],
  ),
  merchant(
    "peacocktv_payment-form",
    `<label>Card Number<input type="tel" name="card_number" autocomplete="cc-number" inputmode="numeric" maxlength="22" title="credit card number"></label>
     <label>MM/YY<input type="tel" name="expiry" autocomplete="on"></label>
     <label>CVV<input type="tel" id="cvv" autocomplete="cc-csc" inputmode="numeric" maxlength="3" title="cvv number"></label>`,
    ["number", "expiry", "code"],
  ),
  merchant(
    "samash_credit-card",
    `<label>Card Number<input type="number" name="payment[cc_number]" id="chcybersource_cc_number" title="Credit Card Number"></label>
     <label>Expiration (MM/YY)<select name="payment[cc_exp_month]" id="chcybersource_expiration"><option value="">Month</option><option value="3">03 - March</option></select></label>
     <select name="payment[cc_exp_year]" id="chcybersource_expiration_yr"><option value="">Year</option><option>2031</option></select>
     <label>Card Security Code<input type="number" name="payment[cc_cid]" id="chcybersource_cc_cid" autocomplete="off" title="Card Verification Number"></label>`,
    ["number", ["month", "3"], "year", "code"],
  ),
  // The list labels are stringified objects. Both dates default to the first real option.
  merchant(
    "sams_club_credit_card",
    `<label>Name on card<input name="ccname" id="inputbox1" autocomplete="cc-name" aria-label="Name on card"></label>
     <label>Card number<input id="inputbox2" autocomplete="cc-number" aria-label="Card number" maxlength="17"></label>
     <select name="month-selector"><option value="01">[object Object]</option><option value="03">[object Object]</option></select>
     <select name="year-selector"><option value="2029">[object Object]</option><option value="2031">[object Object]</option></select>
     <label>Security code<input id="inputbox3" autocomplete="off" aria-label="Security code" maxlength="4"></label>`,
    ["name", "number", null, null, "code"],
  ),
  // Custom date menus store selections in hidden inputs.
  merchant(
    "steam_checkout",
    `<label>Card number<input name="card_number" autocomplete="off" maxlength="16"></label>
     <label>Expiration date<input type="hidden" name="expiration_month"></label>
     <input type="hidden" name="expiration_year">
     <label>Security code<input name="security_code" autocomplete="off" maxlength="4"></label>
     <label>First name<input name="first_name" autocomplete="cc-given-name" maxlength="100"></label>
     <label>Last name<input name="last_name" autocomplete="cc-family-name" maxlength="100"></label>
     <label>Billing address<input name="billing_address" autocomplete="address-line1" maxlength="128"></label>`,
    ["number", null, null, "code", ["name", "Ada"], ["name", "Lovelace"], null],
  ),
  merchant(
    "target_checkout",
    `<label>Card number<input name="cardnumber" id="creditCardInput-cardNumber" autocomplete="autocomplete-disabled" maxlength="19"></label>
     <label>Exp MM/YY<input type="tel" name="cc-exp" id="creditCardInput-expiration" autocomplete="autocomplete-disabled" maxlength="5"></label>
     <label>Name on card<input name="ccname" id="creditCardInput-cardName" autocomplete="autocomplete-disabled" maxlength="40"></label>
     <label>Save as default payment card<input type="checkbox" name="creditCard-saveAsDefault"></label>`,
    ["number", "expiry", "name", null],
  ),
  merchant(
    "uhaul_payment-form",
    `<label>Credit Card Number<input name="CardNumber" inputmode="numeric"></label>
     <label>Exp. Month<select name="CardExpirationMonth" id="CardExpirationMonth"><option value="January">January (01)</option><option value="March">March (03)</option></select></label>
     <label>Exp. Year<select name="CardExpirationYear" id="CardExpirationYear"><option>2029</option><option>2031</option></select></label>
     <label>CSC<input type="password" name="CardSecurityNumber" inputmode="numeric" maxlength="4"></label>`,
    ["number", null, null, "code"],
  ),
  merchant(
    "victoriassecret_payment-form",
    `<label>Card Number *<input type="tel" id="cNumber" autocomplete="off" aria-label="Enter card number" maxlength="19"></label>
     <label>Expiration Date *<input type="tel" id="exDate" autocomplete="off" aria-label="Enter Expiration month and year" maxlength="5"></label>
     <label>Security Code *<input type="tel" id="secCode" autocomplete="off" aria-label="Enter CVV" maxlength="3"></label>
     <label>Save as my preferred Credit Card.<input type="checkbox" id="checkBoxInp"></label>`,
    ["number", "expiry", "code", null],
  ),
  merchant(
    "walmart_checkout",
    `<label>First name *<input name="firstName" id="react-aria-8" autocomplete="cc-given-name" maxlength="25"></label>
     <label>Last name *<input name="lastName" id="react-aria-9" autocomplete="cc-family-name" maxlength="25"></label>
     <label>Card number *<input id="cc-number" autocomplete="cc-number" inputmode="numeric"></label>
     <label>MM *<select id="react-aria-4" autocomplete="cc-exp-month"><option value="">MM</option><option>03</option></select></label>
     <label>YY *<select id="react-aria-5" autocomplete="cc-exp-year"><option value="">YY</option><option value="2031">31</option></select></label>
     <label>CVV *<input type="password" name="cvv" id="react-aria-6" autocomplete="cc-csc" inputmode="numeric" maxlength="3"></label>
     <label>Phone number*<input type="tel" id="react-aria-7" autocomplete="tel-national" maxlength="14"></label>
     <label>Same as delivery address<input type="checkbox" id="ld_checkbox_0" checked></label>`,
    [["name", "Ada"], ["name", "Lovelace"], "number", "month", "year", "code", null, null],
  ),
  // The payment form has two transparent date mirrors in addition to its combined expiry.
  merchant(
    "wikipedia_donation",
    `<label>Card number<input type="tel" name="cardNumber" autocomplete="cc-number" placeholder="0000 0000 0000 0000"></label>
     <label>Expiry date<input type="tel" name="expiryDate" placeholder="MM/YY"></label>
     <label>CVV<input type="tel" name="cvv" autocomplete="off" placeholder="123"></label>
     <label>Remember my details for future purchases<input type="checkbox" name="remember" id="rememberme"></label>
     <input name="expiryDateMonth" autocomplete="cc-exp-month" style="opacity:0">
     <input name="expiryDateYear" autocomplete="cc-exp-year" style="opacity:0">`,
    ["number", "expiry", "code", null, null, null],
  ),
  merchant(
    "wired_checkout",
    `<label>First Name<input name="ship_first_name" id="ship-first-name" autocomplete="given-name"></label>
     <label>Last Name<input name="ship_last_name" id="ship-last-name" autocomplete="family-name"></label>
     <label>Recipient Email<input name="ship_email" id="ship-email" autocomplete="email"></label>
     <label>Credit/Debit Card #<input type="number" name="credit_card_number" id="creditcard" autocomplete="cc-number" maxlength="16"></label>
     <label>Exp. Month<select name="credit_card_exp_month" id="month" autocomplete="cc-exp-month"><option value=""></option><option value="03">Mar</option></select></label>
     <label>Exp. Year<select name="credit_card_exp_year" id="year" autocomplete="cc-exp-year"><option value=""></option><option value="31">2031</option></select></label>
     <label>CVV<input type="number" name="credit_card_cvv" id="cvv" autocomplete="cc-csc" maxlength="4"></label>
     <label>First Name<input name="first_name" id="bill-first-name" autocomplete="given-name"></label>
     <label>Last Name<input name="last_name" id="bill-last-name" autocomplete="family-name"></label>`,
    [null, null, null, "number", "month", ["year", "31"], "code", null, null],
  ),
  merchant(
    "yahoo_payment-form",
    `<label>Card number<input type="tel" id="cc-number" autocomplete="off" placeholder="e.g 00000 0000 0000 0000"></label>
     <label>Expiry date (MM/YY)<input type="tel" id="cc-exp" autocomplete="off" placeholder="MM/YY"></label>
     <label>Security code<input type="tel" id="cc-cvc" autocomplete="off" placeholder="Security code"></label>`,
    ["number", "expiry", "code"],
  ),

  // Card-like fields in hotel, loyalty and bank account forms are not payment destinations.
  unrelated(
    "accor_hotel-booking",
    `<label>Check-In e.g.: 29/09/2023<input name="search.dateIn" id="booking-date-in"></label>
     <label>Check-out e.g.: 29/09/2023<input name="search.dateOut" id="booking-date-out" disabled></label>
     <label>Loyalty or subscription number 16-digit number on your card<input name="identification.fidelityCard.number" id="loyalty-card"></label>
     <label>Preferential code<input name="identification.preferredCode.code" id="pref-code"></label>
     <label>Business client with contract Client code (SC, AS...)<input name="identification.reserverId" id="client-code" placeholder="10 characters"></label>
     <label>Access code 10 characters<input name="identification.reserverContract" id="access-code"></label>`,
    6,
  ),
  unrelated(
    "kroger_signup",
    `<label>First Name<input name="firstName" autocomplete="given-name" maxlength="40"></label>
     <label>Last Name<input name="lastName" autocomplete="family-name" maxlength="40"></label>
     <label>Email Address<input type="email" name="email" autocomplete="email" maxlength="50"></label>
     <label>Password<input type="password" name="password" autocomplete="new-password" maxlength="125"></label>
     <label>Plus Card Number or Alt ID Number (Optional)<input name="physicalCard" placeholder="Enter Card or Alt ID Number" maxlength="13"></label>`,
    5,
  ),
  unrelated(
    "cibc_com_login",
    `<label>Card number<input name="card-number-1" autocomplete="off" maxlength="19"></label>
     <label>Card number<select id="saved-card-1"></select></label>
     <label>Remember my card<input type="checkbox" id="remember-card-1"></label>
     <label>Password<input type="password" id="password-1" autocomplete="off" maxlength="32"></label>`,
    4,
  ),
  unrelated(
    "online_simplii_com_login",
    `<label>Card Number:<input name="cardNumber" id="ember808-field" autocomplete="off" maxlength="16"></label>
     <label>Save Bank Card<input type="checkbox" id="ember828-field"></label>
     <label>Password:<input type="password" id="ember847-field" autocomplete="true" maxlength="32"></label>
     <label>Show password<input type="checkbox" id="ember849-field"></label>`,
    4,
  ),
  unrelated(
    "simplii_login",
    `<label>Card number<input name="card-number-1" autocomplete="off" maxlength="16"></label>
     <label>Remember my card<input type="checkbox" id="remember-card-1"></label>
     <label>Card description (optional)<input name="card-description-1" maxlength="25"></label>
     <label>Card number<select id="saved-card-1"></select></label>
     <label>Password<input type="password" id="password-1" autocomplete="off" maxlength="32"></label>`,
    5,
  ),
  unrelated(
    "vancity_login",
    `<label>MEMBER CARD number (enter last 10 digits without spaces)<input name="username" id="okta-signin-username" autocomplete="username" disabled></label>
     <label>Password<input type="password" name="password" id="okta-signin-password" autocomplete="current-password"></label>`,
    2,
  ),
  unrelated(
    "www_singaporeair_com_signup",
    `<input name="kfNumber" id="membership-1" placeholder="KrisFlyer number / Email Address " aria-label="KrisFlyer number / Email Address ">
     <input type="password" name="pin" id="membership-2" placeholder="Password" aria-label="Password" maxlength="16">`,
    2,
  ),
];
