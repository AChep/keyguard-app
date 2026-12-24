import { code, expiry, name, number, standard, type Checkout, type CheckoutDocument } from "./cases.ts";
import { embed, frame, hosted } from "./hosted.ts";

// The Firefox archive preserves the merchants' fields and slot boundaries,
// but not the provider documents. Keep the field order and neighboring controls
// of the active method. Model only the listed slots, with synthetic contents.
// https://github.com/Firefox-AI/form-autofill/tree/e80f290ac4136a52ce576692ad017bfa35bc32a3/data
const pan = frame("number", number, ["number"]);
const month = frame("month", '<input autocomplete="cc-exp-month">', ["month"]);
const year = frame("year", '<input autocomplete="cc-exp-year" maxlength="4">', ["year"]);
const date = frame("expiry", expiry, ["expiry"]);
const cvv = frame("code", code, ["code"]);
const holder = frame("name", name, ["name"]);
const bundle = frame("card", standard, ["number", "expiry", "code"]);
const separate = [pan, date, cvv];
const split = [pan, month, year, cvv];

function secured(field: string, child: CheckoutDocument) {
  return `<span data-cse="${field}">${embed(child)}</span>`;
}
const cardNumber = secured("encryptedCardNumber", pan);
const expiration = secured("encryptedExpiryDate", date);
const securityCode = secured("encryptedSecurityCode", cvv);
const adyen = cardNumber + expiration + securityCode;
const focusProxy = '<input autocomplete="fake" style="position:absolute;height:1px;opacity:0;pointer-events:none">';

function braintree(field: string, container: string, child: CheckoutDocument) {
  const intercept = (where: string) =>
    `<input class="focus-intercept" id="bt-${field}-${where}" autocomplete="off" style="position:absolute;height:1px;opacity:0">`;
  return `<div id="${container}">${intercept("before")}${embed(child)}${intercept("after")}</div>`;
}

export const firefoxFrames: Checkout[] = [
  hosted(
    "firefox/training/EN_www.magento.com",
    `<input name="postcode" placeholder="Zip/Postal Code">
     ${braintree("number", "braintree_cc_number", pan)}
     ${braintree("expirationMonth", "braintree_expirationMonth", month)}
     ${braintree("expirationYear", "braintree_expirationYear", year)}
     ${braintree("cvv", "braintree_cc_cid", cvv)}
     <label>Save for later use.<input type="checkbox" name="vault[is_enabled]"></label>`,
    Array<null>(10).fill(null),
    split,
  ),
  hosted(
    "firefox/training/EN_www.kidsfootlocker.com",
    cardNumber +
      secured("encryptedExpiryMonth", month) +
      secured("encryptedExpiryYear", year) +
      securityCode +
      `<input type="checkbox" name="sameAsShipping">
     <input name="firstName" id="BillingAddress_text_firstName">
     <input name="lastName" id="BillingAddress_text_lastName">
     <input name="postalCode" id="BillingAddress_text_postalCode">`,
    [null, null, null, null],
    split,
  ),
  hosted(
    "firefox/training/EN_www.acdsee.com",
    `<input name="CouponCode" id="promoCode">
     <input name="form[billinginfo][firstName]" placeholder="First Name">
     <input name="form[billinginfo][lastName]" placeholder="Last Name">
     <input name="form[billinginfo][postalCode]" placeholder="Zip/Postal Code">
     <input name="form[billinginfo][emailAddress]" placeholder="Email">
     <input type="email" name="form[billinginfo][confirmEmailAddress]">
     ${embed(pan)}${embed(date)}${embed(cvv)}`,
    [null, null, null, null, null, null],
    separate,
  ),
  hosted(
    "firefox/training/EN_www.mcsshop.org.uk",
    `<label>First Name<input name="billing_first_name" autocomplete="on"></label>
     <label>Surname<input name="billing_last_name" autocomplete="on"></label>
     <input type="email" name="billing_email" autocomplete="on">
     <input type="tel" name="billing_phone" autocomplete="on">
     <label>Postcode<input name="billing_zip" autocomplete="on"></label>${embed(bundle, true)}`,
    [null, null, null, null, null],
    [bundle],
  ),
  // This older Shopify layout puts the holder second. A hidden billing
  // address and a visible one share names and billing tokens.
  hosted(
    "firefox/training/FR_www.stevemadden.ca",
    `<label>Code de réduction<input name="checkout[reduction_code]" autocomplete="off"></label>
     ${embed(pan)}${embed(holder)}${embed(date)}${embed(cvv)}
     <div style="display:none"><input name="checkout[billing_address][first_name]" autocomplete="billing given-name">
       <input name="checkout[billing_address][last_name]" autocomplete="billing family-name"></div>
     <label>Prénom<input name="checkout[billing_address][first_name]" autocomplete="billing given-name"></label>
     <label>Nom<input name="checkout[billing_address][last_name]" autocomplete="billing family-name"></label>`,
    [null, null, null, null, null],
    [pan, holder, date, cvv],
  ),
  // Hosted alternative to the native card panel in the UAE capture.
  hosted(
    "firefox/training/QA_EG_uae.sharafdg.com",
    `<input id="gift_card_number" autocomplete="OFF" placeholder="Enter Gift Card Number">
     <input id="gift_card_pin" autocomplete="OFF" placeholder="Enter gift card pin">
     <input name="flexi_name" id="creditCardName" autocomplete="cc-name" placeholder="Name on Card">
     <div class="card-number-frame">${focusProxy}${embed(pan)}</div>
     <div class="expiry-date-frame">${focusProxy}${embed(date)}</div>
     <div class="cvv-frame">${focusProxy}${embed(cvv)}</div><input type="checkbox" name="save_card">`,
    [null, null, "name", null, null, null, null],
    separate,
  ),
  hosted(
    "firefox/training/QA_BR_checkout-new.dafiti.com.br",
    `<input name="firstName"><input name="lastName"><input type="tel" name="zipCode">
     ${cardNumber}<label>Name *<input name="name"></label>${expiration}${securityCode}
     <input type="checkbox" name="saveCard"><input type="checkbox" name="isDefaultCard">
     <input name="coupon" placeholder="Discount Coupon">`,
    [null, null, null, "name", null, null, null],
    separate,
  ),
  hosted(
    "firefox/training/QA_DE_www.jack-wolfskin.de",
    `${adyen}<label>Karteninhaber<input name="holderName" id="jwsdw-checkout-creditCard-holderName" autocomplete="cc-name"></label>
     <label>Kartennummer<input name="giftCardNumber" id="jwsdw-checkout-giftCardNumber" maxlength="19" autocomplete="off"></label>
     <label>PIN<input type="password" name="giftCardPin" id="jwsdw-checkout-giftCardPin" maxlength="4" autocomplete="off"></label>`,
    ["name", null, null],
    separate,
  ),
  hosted(
    "firefox/training/QA_ES_www.hawkersco.com",
    `<input name="name" placeholder="nombre"><input name="lastname" placeholder="apellido"><input name="cp" placeholder="código postal">
     ${embed(bundle, true)}
     <input name="billingName" placeholder="nombre" maxlength="20">
     <input name="billingLastname" placeholder="apellido" maxlength="40">
     <input name="billingCp" placeholder="código postal" maxlength="15">`,
    [null, null, null, null, null, null],
    [bundle],
  ),
  hosted(
    "firefox/training/QA_HU_checkout.myprotein.hu",
    `<input name="deliveryAddress.postCode" id="delivery-post-zip-code">
     <label>Kártyán szereplő név<input name="paymentCard.nameOnCard" id="credit-card-name-on-card" autocomplete="cc-name"></label>
     <div id="card-number">${embed(pan)}</div><div id="expiration-date">${embed(date)}</div>
     <div id="cvv">${embed(cvv)}</div><input type="checkbox" id="use-delivery-address-as-cardholder-address">`,
    [null, "name", null],
    separate,
  ),
  hosted(
    "firefox/training/QA_IT_www.philips.it",
    `<input name="inputVoucher" autocomplete="off"><input name="delivery-firstName" autocomplete="given-name"><input name="delivery-lastName" autocomplete="family-name">
     <input name="delivery-postalCode" autocomplete="postal-code" maxlength="5"><input type="checkbox" name="sameAsDelivery">
     ${adyen}<label>Titolare carta<input name="holderName" placeholder="Alex Example"></label>`,
    [null, null, null, null, null, "name"],
    separate,
  ),
  hosted(
    "firefox/training/QA_SE_www.jula.se",
    `<label>Gift card number *<input id="giftCardNr"></label><label>PIN code *<input id="pinCode"></label>
     ${adyen}<label>Name of card<input name="holderName" autocomplete="cc-name"></label>
     <input id="firstName"><input id="lastName"><input id="postalCode">`,
    [null, null, "name", null, null, null],
    separate,
  ),
  hosted(
    "firefox/testing/QA_ES_www.unode50.com",
    `<input id="billingZipCode" autocomplete="billing postal-code">
     <input id="cardNumber" name="dwfrm_billing_creditCardFields_cardNumber" style="display:none">
     ${adyen}<label>Nombre en la tarjeta<input name="holderName" autocomplete="cc-name" placeholder="Alex Example"></label>`,
    [null, null, "name"],
    separate,
  ),
  hosted(
    "firefox/training/QA_IT_www.newbalance.it",
    `<input name="dwfrm_gcredeem_giftCertID" id="giftCertID" autocomplete="off" maxlength="26" placeholder="Number of gift card">
     <input type="password" name="dwfrm_gcredeem_giftCertPin" autocomplete="new-password" maxlength="6" placeholder="PIN">
     <input id="couponCode" placeholder="Promotional code"><input id="cardNumber" name="dwfrm_billing_creditCardFields_cardNumber" style="display:none">
     ${adyen}<select id="giftCardSelect"><option></option></select>
     <input id="billingpostalCode" autocomplete="postal-code" placeholder="CAP">`,
    [null, null, null, null, null, null],
    separate,
  ),
];
