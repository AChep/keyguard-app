import { local, type Checkout, type Expected } from "./cases.ts";

// Additional open-source checkout and billing templates. Reduce one render of
// each active panel to its controls. Server-generated IDs, translated labels
// and option lists are representative. No form actions, values or SDKs.
function template(id: string, html: string, expected: Expected[]) {
  return local("commerce/" + id, `<form>${html}</form>`, expected);
}

const month = '<option value="">Month</option><option value="3">03 - March</option>';
const year = '<option value="">Year</option><option>2031</option>';
const presetMonth = "<option>01</option><option>03</option>";
const presetYear = "<option>2029</option><option>2031</option>";

export const commerceCases: Checkout[] = [
  // https://github.com/govuk-pay/pay-frontend/blob/f23111739466afc65b77b50850f99185d2c95bd0/app/views/charge.njk
  // Standard web payment, including the optional billing address.
  template(
    "govuk-pay",
    `<input id="card-no" name="cardNo" inputmode="numeric" pattern="[0-9]*" maxlength="26" autocomplete="cc-number">
     <div id="expiry-date-lbl">Expiry date</div>
     <input id="expiry-month" name="expiryMonth" inputmode="numeric" pattern="[0-9]*" maxlength="2" autocomplete="cc-exp-month">
     <input id="expiry-year" name="expiryYear" inputmode="numeric" pattern="[0-9]*" maxlength="4" autocomplete="cc-exp-year">
     <input id="cardholder-name" name="cardholderName" maxlength="200" autocomplete="cc-name">
     <input id="cvc" name="cvc" inputmode="numeric" pattern="[0-9]*" maxlength="4" autocomplete="cc-csc">
     <input id="address-line-1" name="addressLine1" autocomplete="billing address-line1">
     <input id="address-line-2" name="addressLine2" autocomplete="billing address-line2">
     <input id="address-city" name="addressCity" autocomplete="billing address-level2">
     <select id="address-country" name="addressCountry" autocomplete="billing country-name"><option>United Kingdom</option></select>
     <input id="address-postcode" name="addressPostcode" autocomplete="billing postal-code" maxlength="10">`,
    ["number", "month", "year", "name", "code", null, null, null, null, null],
  ),
  // https://github.com/OpenMage/magento-lts/blob/ee2377afaac3d65e3a520725389fef92c10c5e97/app/design/frontend/base/default/template/payment/form/cc.phtml
  // The optional Switch/Solo/Maestro subpanel adds a second date and an issue number.
  template(
    "openmage",
    `<label>Name on Card<input name="payment[cc_owner]" id="ccsave_cc_owner" title="Name on Card"></label>
     <label>Credit Card Type<select id="ccsave_cc_type" name="payment[cc_type]"><option value="">--Please Select--</option><option value="VI">Visa</option></select></label>
     <label>Credit Card Number<input id="ccsave_cc_number" name="payment[cc_number]" title="Credit Card Number"></label>
     <label>Expiration Date<select id="ccsave_expiration" name="payment[cc_exp_month]">${month}</select></label>
     <select id="ccsave_expiration_yr" name="payment[cc_exp_year]">${year}</select>
     <label>Card Verification Number<input id="ccsave_cc_cid" name="payment[cc_cid]"></label>
     <label>Issue Number<input id="ccsave_cc_issue" name="payment[cc_ss_issue]"></label>
     <label>Start Date<select id="ccsave_start_month" name="payment[cc_ss_start_month]">${month}</select></label>
     <select id="ccsave_start_year" name="payment[cc_ss_start_year]">${year}</select>`,
    ["name", ["brand", "VI"], "number", ["month", "3"], "year", "code", null, null, null],
  ),
  // https://github.com/bigcommerce/checkout-js/blob/a2355220f586594d4124105e7d3cd10be5272a9a/packages/core/src/app/payment/creditCard/CreditCardFieldset.tsx
  // CreditCard{Number,Expiry,Name,Code}Field.tsx in the same directory supply the autocomplete hints.
  template(
    "bigcommerce",
    `<fieldset><legend>Credit Card</legend>
      <input type="tel" name="ccNumber" id="ccNumber" autocomplete="cc-number">
      <input type="tel" name="ccExpiry" id="ccExpiry" autocomplete="cc-exp" placeholder="MM / YY">
      <input name="ccName" id="ccName" autocomplete="cc-name">
      <input type="tel" name="ccCvv" id="ccCvv" autocomplete="cc-csc">
     </fieldset>`,
    ["number", "expiry", "name", "code"],
  ),
  // https://github.com/impress-org/givewp/blob/3d50641e80c101893d68d21f280c921c51ace2ac/includes/forms/template.php
  template(
    "givewp",
    `<label>Card Number<input type="tel" autocomplete="off" name="card_number" id="card_number-1" placeholder="Card Number"></label>
     <label>CVC<input type="tel" autocomplete="off" name="card_cvc" id="card_cvc-1" placeholder="CVC" size="4"></label>
     <label>Cardholder Name<input autocomplete="off" name="card_name" id="card_name-1" placeholder="Cardholder Name"></label>
     <input type="hidden" name="card_exp_month"><input type="hidden" name="card_exp_year">
     <label>Expiration<input type="tel" autocomplete="off" name="card_expiry" id="card_expiry-1" placeholder="MM / YY"></label>
     <input name="card_address"><input name="card_city"><input name="card_zip">`,
    ["number", "code", "name", null, null, "expiry", null, null, null],
  ),
  // https://github.com/strangerstudios/paid-memberships-pro/blob/f6574731469bed6e8cae1b370266261ffc1a156c/pages/checkout.php
  template(
    "paid-memberships-pro",
    `<input type="hidden" name="CardType" id="CardType">
     <label>Card Number<input name="AccountNumber" id="AccountNumber" data-encrypted-name="number" autocomplete="off"></label>
     <label>Expiration Date<select name="ExpirationMonth" id="ExpirationMonth">${presetMonth}</select></label> /
     <select name="ExpirationYear" id="ExpirationYear"><option>2028</option><option selected>2029</option><option>2031</option></select>
     <label>Security Code (CVC)<input name="CVV" id="CVV" size="4"></label>`,
    [null, "number", null, null, "code"],
  ),
  // https://github.com/craftcms/commerce/blob/7c471ef54987958ad20ed923baa201066df1164a/src/templates/_components/gateways/_creditCardFields.twig
  template(
    "craft-commerce",
    `<fieldset><legend>Card Holder</legend>
       <input name="firstName" placeholder="First Name" autocomplete="off">
       <input name="lastName" placeholder="Last Name" autocomplete="off">
     </fieldset>
     <fieldset><legend>Card</legend>
       <input name="number" maxlength="19" placeholder="Card Number" autocomplete="off">
       <input name="expiry" placeholder="MM / YYYY"><input type="tel" name="cvv" placeholder="CVV">
     </fieldset>`,
    [["name", "Ada"], ["name", "Lovelace"], "number", ["expiry", "03/2031"], "code"],
  ),
  // https://github.com/wp-e-commerce/WP-e-Commerce/blob/eb5b27d9ac66427d3add9f205a964e4d12f4e1c4/wpsc-merchants/paypal-pro.merchant.php
  template(
    "wp-e-commerce-paypal-pro",
    `<table>
       <tr><td>Credit Card Number *</td><td><input name="card_number"></td></tr>
       <tr><td>Credit Card Expiry *</td><td><select name="expiry[month]">${presetMonth}</select>
         <select name="expiry[year]">${presetYear}</select></td></tr>
       <tr><td>CVV *</td><td><input name="card_code" size="4" maxlength="4"></td></tr>
       <tr><td>Card Type *</td><td><select name="cctype"><option>Visa</option><option value="Mastercard">MasterCard</option></select></td></tr>
     </table>`,
    ["number", null, null, "code", null],
  ),
  // https://github.com/idokd/wp-simple-payment/blob/4b634d129af2bebfca7add2f5ff4bf8074cfc091/templates/form-donation.php
  template(
    "simple-payment-donation",
    `<input id="amount" name="amount"><input id="firstName"><input id="lastName" name="last_name">
     <input id="taxId" name="tax_id" placeholder="Tax ID">
     <input type="radio" id="credit" name="method" checked><input type="radio" id="debit" name="method">
     <label>Name on card<input id="cc-name"></label><label>Credit card number<input id="cc-number" maxlength="16"></label>
     <label>Expiration<select id="cc-expiry-month"><option></option>${presetMonth}</select></label>
     <select id="cc-expiry-year"><option></option>${presetYear}</select>
     <label>CVV<input id="cc-cvv" maxlength="4"></label><select id="payments"><option>1</option><option>3</option></select>`,
    [null, null, null, null, null, null, "name", "number", "month", "year", "code", null],
  ),
  // https://github.com/civicrm/civicrm-core/blob/4433782ed2362171617fa6b08f36371852aeda73/CRM/Core/Payment.php
  // https://github.com/civicrm/civicrm-core/blob/4433782ed2362171617fa6b08f36371852aeda73/CRM/Core/Payment/Form.php
  // Model the M and Y inputs of the creditCard date widget.
  template(
    "civicrm",
    `<label>Card Number<input name="credit_card_number" maxlength="20" autocomplete="off"></label>
     <label>Security Code<input name="cvv2" maxlength="10" autocomplete="off"></label>
     <label>Expiration Date<select name="credit_card_exp_date[M]"><option value="">- select -</option><option value="3">March</option></select></label>
     <select name="credit_card_exp_date[Y]">${year}</select>
     <label>Card Type<select name="credit_card_type"><option value="">- select -</option><option>Visa</option></select></label>`,
    ["number", "code", ["month", "3"], "year", "brand"],
  ),
  // https://github.com/apache/ofbiz-plugins/blob/26d28cfb2b7248a292c6621e428b328c43f2e154/ecommerce/template/customer/CreditCardFields.ftl
  // Company, title, middle name and suffix are distinct from the two personal name parts.
  template(
    "ofbiz",
    `<input name="companyNameOnCard" maxlength="60"><select name="titleOnCard"><option value="">Select One</option></select>
     <input name="firstNameOnCard" maxlength="60"><input name="middleNameOnCard" maxlength="60">
     <input name="lastNameOnCard" maxlength="60"><select name="suffixOnCard"><option value="">Select One</option></select>
     <label>Card Type</label><select name="cardType"><option value="">Select</option><option>Visa</option></select>
     <label>Card Number</label><input maxlength="30" name="cardNumber">
     <label>Expiration Date</label><select name="expMonth"><option value="">Select</option><option>03</option></select>
     <select name="expYear"><option>Select</option>${presetYear}</select>
     <input name="description">`,
    [null, null, ["name", "Ada"], null, ["name", "Lovelace"], null, "brand", "number", "month", "year", null],
  ),
  // https://github.com/smartstore/Smartstore/blob/73cac280d3c0e6e90e1cd14c77928568ab79ef9c/src/Smartstore.Modules/Smartstore.OfflinePayment/Views/Shared/Components/ManualPayment/Default.cshtml
  // https://github.com/smartstore/Smartstore/blob/73cac280d3c0e6e90e1cd14c77928568ab79ef9c/src/Smartstore.Modules/Smartstore.OfflinePayment/Components/ManualPaymentViewComponent.cs
  template(
    "smartstore-manual",
    `<input type="hidden" name="OfflinePaymentMethodType">
     <fieldset><label for="CreditCardTypes">Card type</label><select name="CreditCardType" id="CreditCardType"><option>Visa</option><option>Mastercard</option></select>
     <label>Cardholder name<input name="CardholderName"></label>
     <label>Card number<input name="CardNumber"></label>
     <label id="manual-payment-expire-label" for="ExpireMonth">Expiration date</label>
     <span id="manual-payment-expire-month">Month</span>
     <select id="ExpireMonth" name="ExpireMonth" aria-labelledby="manual-payment-expire-label manual-payment-expire-month"><option value="1">01</option><option value="3">03</option></select>
     <span id="manual-payment-expire-year">Year</span>
     <select id="ExpireYear" name="ExpireYear" aria-labelledby="manual-payment-expire-label manual-payment-expire-year">${presetYear}</select>
     <label>Card code<input name="CardCode"></label></fieldset>`,
    [null, null, "name", "number", null, null, "code"],
  ),
  // https://github.com/QuickPay/standard-branding/blob/88fb77291c162782d387cafa2ce9b1464ae2d59c/templates/form/card.liquid
  template(
    "quickpay",
    `<input name="cardholder" id="cardholder" autocomplete="cc-name" maxlength="44">
     <input type="tel" name="cardnumber" id="cardnumber" autocomplete="cc-number" inputmode="numeric">
     <div style="display:none"><input type="radio" name="brand" id="cardbrandVisa"><input type="radio" name="brand" id="cardbrandDankort"></div>
     <input type="tel" id="expiration-month" name="expiration[month]" autocomplete="cc-exp-month" placeholder="MM" maxlength="2" inputmode="numeric">
     <input type="tel" id="expiration-year" name="expiration[year]" autocomplete="cc-exp-year" placeholder="YY" maxlength="2" inputmode="numeric">
     <label>CVV/CVD<input type="tel" id="cvd" name="cvd" autocomplete="cc-csc" maxlength="4" inputmode="numeric"></label>`,
    ["name", "number", null, null, "month", ["year", "31"], "code"],
  ),
  // https://github.com/payneteasy/php-plugin-joomshopping/blob/bc0f3bebba772d0708d7a3c87fc4b9ac79ccbe9d/components/com_jshopping/payments/pm_payneteasy_sale/card_form.php
  // Joomla's integer lists start with the first real month and year.
  template(
    "payneteasy-joomshopping",
    `<input name="pne_card_owner" autocomplete="cc-name" maxlength="128">
     <input name="pne_card_number" inputmode="numeric" autocomplete="cc-number" maxlength="23">
     <select name="pne_card_expire_month" autocomplete="cc-exp-month"><option>1</option><option>3</option></select>
     <select name="pne_card_expire_year" autocomplete="cc-exp-year">${presetYear}</select>
     <input type="password" name="pne_card_cvv2" inputmode="numeric" autocomplete="cc-csc" pattern="[0-9]{3,4}" maxlength="4">`,
    ["name", "number", null, null, "code"],
  ),
  // https://github.com/Getnet-Brasil/payment-magento/blob/ccbfef03503f30fb91729b560ec981562a008fd4/view/frontend/web/template/payment/cc-form.html
  template(
    "getnet-magento",
    `<input name="payment[cc_holder_tax_document]"><input name="payment[cc_holder_phone]">
     <input type="hidden" name="payment[cc_type]">
     <input type="tel" name="payment[cc_number]" autocomplete="cc-number">
     <input type="number" name="payment[cc_cid]" autocomplete="cc-csc">
     <select name="payment[cc_exp_month]" autocomplete="cc-exp-month">${month}</select>
     <select name="payment[cc_exp_year]" autocomplete="cc-exp-year">${year}</select>
     <input name="payment[cc_cardholder_name]" autocomplete="cc-name">
     <select name="payment[cc_installments]"><option>1</option><option>3</option></select>
     <input type="checkbox" name="vault[is_enabled]">`,
    [null, null, null, "number", "code", ["month", "3"], "year", "name", null, null],
  ),
  // https://github.com/juspay/hyperswitch-web/blob/2cdfc3a800b6179831586e3bed6ced771752cfd8/src/Components/CardFields.res
  // https://github.com/juspay/hyperswitch-web/blob/2cdfc3a800b6179831586e3bed6ced771752cfd8/src/Utilities/TestUtils.res
  template(
    "hyperswitch",
    `<input name="cardNoInput" autocomplete="cc-number">
     <input name="expiryInput" autocomplete="cc-exp">
     <input name="cvvInput" autocomplete="cc-csc">`,
    ["number", "expiry", "code"],
  ),
];
