import { local, type Checkout, type Expected } from "./cases.ts";

// Independent reductions of gateway templates. Render dynamic prefixes with
// short, stable IDs. Keep meaningful defaults but use synthetic billing data.
// The tests cover the HTML controls before any processor JavaScript runs.
function gateway(id: string, html: string, expected: Expected[]): Checkout {
  return local("gateway/" + id, `<form>${html}</form>`, expected);
}
const years = '<option value="">Year</option><option>2030</option><option>2031</option>';

export const gatewayCases = [
  // https://github.com/AyeCode/invoicing/blob/d2b2d74d58c15df5ddfe74c554ad5a9aabfc7f1a/includes/gateways/class-getpaid-payment-gateway.php
  // "MM" and "YY" really are disabled selections without a value attribute.
  gateway(
    "getpaid",
    `<label>Card number<input id="gateway-cc-number" name="gateway[cc_number]" autocomplete="cc-number"></label>
     <label>Expiration</label>
     <select name="gateway[cc_expire_month]" autocomplete="cc-exp-month"><option disabled selected>MM</option><option value="03">March</option></select>
     <select name="gateway[cc_expire_year]" autocomplete="cc-exp-year"><option disabled selected>YY</option><option>2031</option></select>
     <label>CCV<input id="gateway-cc-cvv2" name="gateway[cc_cvv2]" autocomplete="cc-csc" maxlength="4"></label>`,
    ["number", "month", "year", "code"],
  ),
  // https://github.com/PlugnPay/shopping-cart-WooCommerce/blob/afb893e566ed70b94016f7098ce74c845ce98295/WooCommerce/src/plugnpay-api-cc-payment-gateway-for-woocommerce/index.php
  // The optional gift card section has the same CVV placeholder and length as the payment card.
  gateway(
    "plugnpay-woocommerce",
    `<fieldset><legend>Credit card details</legend>
     <label>Card number<input type="tel" name="pnp_cardnumber" maxlength="20" minlength="13" inputmode="numeric" autocomplete="cc-number" placeholder="•••• •••• •••• ••••"></label>
     <select name="pnp_cardexp_month" autocomplete="cc-exp-month"><option value="">Month</option><option value="03">March (3)</option></select>
     <select name="pnp_cardexp_year" autocomplete="cc-exp-year">${years}</select>
     <input type="tel" name="pnp_cardcvv" maxlength="4" minlength="3" inputmode="numeric" autocomplete="cc-csc" placeholder="CVV">
     <label>Gift card number<input type="tel" name="pnp_mpgiftcard" maxlength="20" inputmode="numeric" autocomplete="off"></label>
     <label>Gift card security code<input type="tel" name="pnp_mpcvv" maxlength="4" minlength="3" inputmode="numeric" autocomplete="off" placeholder="CVV"></label></fieldset>`,
    ["number", "month", "year", "code", null, null],
  ),
  // https://github.com/PlugnPay/shopping-cart-AgoraCart/blob/c4b6223b5ace2223ffaece6cdb5913a6a298d1ba/AgoraCart_v6.6.x/src/system66/payment_gateways/PlugnPayAPI-order_lib.pl
  // The holder is initialized from the billing name and expiry years have two digits.
  gateway(
    "plugnpay-agoracart",
    `<input name="Ecom_Payment_Card_Name" autocomplete="cc-name" maxlength="80" value="Alex Example">
     <input name="Ecom_Payment_Card_Number" autocomplete="cc-number" inputmode="numeric" maxlength="19">
     <select name="Ecom_Payment_Card_ExpDate_Month" autocomplete="cc-exp-month"><option value="">MM</option><option>03</option></select>
     <select name="Ecom_Payment_Card_ExpDate_Year" autocomplete="cc-exp-year"><option value="">YY</option><option>30</option><option>31</option></select>
     <input name="Ecom_Payment_Card_Verification" maxlength="4" autocomplete="cc-csc" inputmode="numeric">`,
    [null, "number", "month", ["year", "31"], "code"],
  ),
  // https://github.com/digital-pros/commerce-authorize/blob/0b60507798928a7493f1b3ae34c27ca051410c4c/src/templates/paymentForm.html
  // Accept.js branch. The two personal name inputs are inside the Card Holder fieldset.
  gateway(
    "craft-authorize",
    `<fieldset><legend>Card Holder</legend>
       <input name="firstName" maxlength="70" placeholder="First Name" autocomplete="given-name">
       <input name="lastName" maxlength="70" placeholder="Last Name" autocomplete="family-name">
     </fieldset>
     <fieldset><legend>Card</legend>
       <input name="cc-number" id="cc-number" maxlength="19" placeholder="Card Number" autocomplete="cc-number">
       <input name="month" id="month" maxlength="2" placeholder="MM" autocomplete="cc-exp-month">
       <input name="year" id="year" maxlength="4" placeholder="YYYY" autocomplete="cc-exp-year">
       <input name="cvv" id="cvv" placeholder="CVV" autocomplete="cc-csc">
     </fieldset>`,
    [["name", "Ada"], ["name", "Lovelace"], "number", "month", "year", "code"],
  ),
  // https://github.com/BitweaverCMS/commerce/blob/c58db90ce7d65f6aa77c0e3d20f8ddac52c84932/includes/modules/payment/braintree_api/braintree_api.php
  gateway(
    "bitweaver-braintree",
    `<input name="payment_owner" id="braintree-payment-owner" value="Alex Example" autocomplete="off">
     <label>Card Number</label><input type="tel" name="payment_number" id="braintree-cc-number" inputmode="numeric" autocomplete="cc-number">
     <label>CVC Code</label><input type="tel" name="payment_cvv" id="braintree-cc-cvv" maxlength="4" autocomplete="cc-csc">
     <select name="payment_expires_month" autocomplete="cc-exp-month"><option selected>02</option><option>03</option></select>
     <select name="payment_expires_year" autocomplete="cc-exp-year"><option value="30" selected>2030</option><option value="31">2031</option></select>`,
    [null, "number", "code", null, null],
  ),
  // https://github.com/GetStoreConnect/base-theme/blob/cb267cc412e1d06a165bd5d1781d85c0dc6e4b74/templates/snippets/checkout/payment_information/payment_providers/eway/form.liquid
  gateway(
    "storeconnect-eway",
    `<input name="card_number" autocomplete="cc-number" maxlength="16" data-encrypt-name="EWAY_CARDNUMBER">
     <input name="card_name" autocomplete="cc-name">
     <input name="card_month" autocomplete="cc-exp-month" maxlength="2" placeholder="MM">
     <input name="card_year" autocomplete="cc-exp-year" maxlength="4" placeholder="YYYY">
     <input name="card_verification" autocomplete="cc-csc" maxlength="4" data-encrypt-name="EWAY_CARDCVN">`,
    ["number", "name", "month", "year", "code"],
  ),
  // https://github.com/money-eu-tech/woocommerce-plugin-moneyeu/blob/880296c82b747675235e62b5bd1fef6304f89f62/woocommerce-moneyeu-payments.php
  gateway(
    "moneyeu",
    `<input id="moneyeu2-card-number" name="moneyeu2_card_number" inputmode="numeric" autocomplete="cc-number" placeholder="0000 0000 0000 0000" maxlength="19">
     <select id="moneyeu2-card-expiry-month" name="moneyeu2_card_exp_month" autocomplete="cc-exp-month"><option value="">MM</option><option>03</option></select>
     <select id="moneyeu2-card-expiry-year" name="moneyeu2_card_exp_year" autocomplete="cc-exp-year"><option value="">YYYY</option><option>2031</option></select>
     <input id="moneyeu2-card-cvv" name="moneyeu2_card_cvv" inputmode="numeric" autocomplete="cc-csc" placeholder="123" maxlength="4">`,
    ["number", "month", "year", "code"],
  ),
  // https://github.com/zeen101/leaky-paywall/blob/0f3f174e78719237768a99b5c621fdff327c8ad0/include/registration-functions.php
  gateway(
    "leaky-paywall",
    `<label>Card Number<input type="tel" id="lp-card-number" maxlength="20" name="card_num" placeholder="0000 0000 0000 0000" autocomplete="cc-number"></label>
     <label>Expiry Month<select id="lp-exp-month" name="exp_month" autocomplete="cc-exp-month"><option value="1">01 - January</option><option value="3">03 - March</option></select></label>
     <label>Year<select id="lp-exp-year" name="exp_year" autocomplete="cc-exp-year"><option>2029</option><option>2031</option></select></label>
     <label>CVC<input type="tel" id="lp-cvc" maxlength="4" name="cvc" placeholder="123" autocomplete="cc-csc"></label>`,
    ["number", null, null, "code"],
  ),
  // https://github.com/dbltoe/AuthorizeNet_Accept_Payments/blob/10e6e6a7f8a6dedc6ee86bce9ae52228784738af/zc_plugins/AuthorizeNetAccept/v1.0.7/catalog/includes/modules/payment/authorizenet_accept.php
  // The processor fields have IDs but deliberately omit form submission names.
  gateway(
    "zencart-accept",
    `<input name="authorizenet_accept_owner" id="authorizenet_accept-cc-owner" autocomplete="cc-name" maxlength="64" value="Alex Example">
     <input id="authorizenet_accept-cc-number" inputmode="numeric" autocomplete="cc-number" maxlength="23">
     <select id="authorizenet_accept-cc-expires-month" autocomplete="cc-exp-month"><option value="01" selected>January - (01)</option><option value="03">March - (03)</option></select>
     <select id="authorizenet_accept-cc-expires-year" autocomplete="cc-exp-year"><option value="29">2029</option><option value="31">2031</option></select>
     <input id="authorizenet_accept-cc-cvv" inputmode="numeric" autocomplete="cc-csc" maxlength="4">
     <input type="hidden" name="authorizenet_accept_descriptor"><input type="hidden" name="authorizenet_accept_value"><input type="hidden" name="authorizenet_accept_brand">`,
    [null, "number", null, null, "code", null, null, null],
  ),
  // https://github.com/omnipay-taiwan/woocommerce-omnipay/blob/56023c07c405dbe57da43e62e3c6ad6ed27284b2/templates/checkout/credit-card-form.php
  gateway(
    "omnipay-taiwan",
    `<fieldset><label>Card Number *</label><input name="omnipay_number" inputmode="numeric" autocomplete="cc-number" placeholder="•••• •••• •••• ••••">
     <label>Expiry Month *</label><input name="omnipay_expiryMonth" inputmode="numeric" autocomplete="cc-exp-month" placeholder="MM" maxlength="2">
     <label>Expiry Year *</label><input name="omnipay_expiryYear" inputmode="numeric" autocomplete="cc-exp-year" placeholder="YYYY" maxlength="4">
     <label>CVV *</label><input name="omnipay_cvv" inputmode="numeric" autocomplete="cc-csc" placeholder="•••" maxlength="4">
     <label>First Name *</label><input name="omnipay_firstName" autocomplete="given-name">
     <label>Last Name *</label><input name="omnipay_lastName" autocomplete="family-name"></fieldset>`,
    ["number", "month", "year", "code", null, null],
  ),
  // https://github.com/asm-products/pay-it-forward/blob/d055cd86cea1dc14b756aa29c4612f9debcba47f/app/views/fragments/pledge_form.html.erb
  gateway(
    "pay-it-forward",
    `<input name="pledge[name]" placeholder="Card Holder Name" autocomplete="name cc-name" data-stripe="name">
     <input type="email" placeholder="Email" autocomplete="email">
     <input type="tel" placeholder="Card Number" data-stripe="number" maxlength="19" autocomplete="cc-number">
     <input type="tel" placeholder="MM" data-stripe="exp_month" maxlength="2" autocomplete="cc-exp-month">
     <input type="tel" placeholder="YY" data-stripe="exp_year" maxlength="2" autocomplete="cc-exp-year">
     <input type="tel" placeholder="CVV" data-stripe="cvc" maxlength="4" autocomplete="cc-csc">`,
    ["name", null, "number", "month", ["year", "31"], "code"],
  ),
  // https://github.com/yeargin/php-stripe-donations-form/blob/ab9fd959378f3a419fdc1159ef9e168f9adabca8/index.php
  // The first of the duplicate autocomplete attributes wins in HTML.
  gateway(
    "stripe-donations",
    `<input name="name" autocomplete="cc-name">
     <input name="address" autocomplete="street-address"><input name="city" autocomplete="address-level2">
     <input name="state" autocomplete="address-level1"><input name="zip" autocomplete="postal-code">
     <div><label>Card Number</label><input autocomplete="off" class="card-number" size="20" autocomplete="cc-number"></div>
     <div><label>CVC</label><input autocomplete="off" class="card-cvc" placeholder="ex. 311" size="4" autocomplete="cc-csc"></div>
     <div><label>Expiration</label><input class="card-expiry-month" placeholder="MM" size="2" autocomplete="cc-exp-month">
     <input class="card-expiry-year" placeholder="YYYY" size="4" autocomplete="cc-exp-year"></div>`,
    ["name", null, null, null, null, "number", "code", "month", "year"],
  ),
  // https://github.com/godaddy-wordpress/wc-plugin-framework/blob/7d9bacffce1298505a23c595f42f127c409d9318/woocommerce/payment-gateway/class-sv-wc-payment-gateway-payment-form.php
  gateway(
    "godaddy-framework",
    `<label>Card Number<input type="tel" name="wc-gateway-account-number" autocomplete="cc-number" maxlength="20" placeholder="•••• •••• •••• ••••"></label>
     <label>Expiration (MM/YY)<input type="tel" name="wc-gateway-expiry" autocomplete="cc-exp" maxlength="7" placeholder="MM / YY"></label>
     <label>Card Security Code<input type="tel" name="wc-gateway-csc" autocomplete="off" maxlength="4" placeholder="CSC"></label>`,
    ["number", "expiry", "code"],
  ),
  // https://github.com/mobbexco/woocommerce/blob/b47d508ec21b1ced7e722349f34bd62c4ac124ee/src/Transparent.jsx
  gateway(
    "mobbex",
    `<input id="mobbex-card-number" placeholder="0000 0000 0000 0000" maxlength="19" autocomplete="cc-number" inputmode="numeric">
     <input id="mobbex-card-name" placeholder="Nombre Tarjeta" autocomplete="cc-name">
     <input id="mobbex-card-dni" placeholder="00000000" maxlength="15" inputmode="numeric">
     <input id="mobbex-card-expiration" placeholder="MM / AA" maxlength="7" autocomplete="cc-exp" inputmode="numeric">
     <input id="mobbex-security-code" placeholder="123" maxlength="4" autocomplete="cc-csc" inputmode="numeric">
     <select id="mobbex-installments"><option>1</option><option>3</option></select>`,
    ["number", "name", null, "expiry", "code", null],
  ),
  // https://github.com/ozguryazilimas/woocommerce-isbank/blob/bda8882f5fdcd93a601cbf62c87682aaa2f36c13/inc/class-wc-isbank-gateway-form.php
  gateway(
    "isbank",
    `<fieldset id="wc-isbank-cc-form">
     <label>Kart numarası<input type="tel" id="isbank-card-number" name="pan" inputmode="numeric" autocomplete="cc-number" placeholder="•••• •••• •••• ••••"></label>
     <label>Vade (MM / YYYY)<input type="tel" id="isbank-card-expiry" name="isbank-card-expiry" inputmode="numeric" autocomplete="cc-exp" placeholder="MM/YYYY"></label>
     <label>Güvenlik Kodu<input type="tel" id="isbank-card-cvc" name="isbank-card-cvc" inputmode="numeric" autocomplete="off" maxlength="4" placeholder="CVC"></label>
     <input type="hidden" name="amount"><input type="hidden" name="currency"></fieldset>`,
    ["number", ["expiry", "03/2031"], "code", null, null],
  ),
];
