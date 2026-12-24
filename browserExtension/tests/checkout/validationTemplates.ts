import { local, type Checkout, type Expected } from "./cases.ts";

// One model per storefront. Substitute test IDs for server-side variables,
// translate resource keys to English, and keep nonempty defaults nonempty.
// Option lists are shortened and shifted into the test card's date range.
// A preselected date or billing name is never a request to overwrite it.
function template(platform: string, controls: string, expected: Expected[]) {
  return local("template/" + platform, `<form>${controls}</form>`, expected);
}

const months = Array.from({ length: 12 }, (_, i) => `<option>${String(i + 1).padStart(2, "0")}</option>`).join("");
const years = "<option>2029</option><option>2030</option><option>2031</option>";
const abbreviated = '<option value="2029">29</option><option value="2030">30</option><option value="2031">31</option>';
const shortValues = '<option value="29">2029</option><option value="30">2030</option><option value="31">2031</option>';
const numericMonths = Array.from(
  { length: 12 },
  (_, i) => `<option value="${i + 1}">${String(i + 1).padStart(2, "0")}</option>`,
).join("");

export const templateCases: Checkout[] = [
  // https://github.com/woocommerce/woocommerce/blob/77e7ee55b5d16563a44aa78049455633f356ef09/plugins/woocommerce/includes/gateways/class-wc-payment-gateway-cc.php
  template(
    "woocommerce",
    `<fieldset id="wc-sample-cc-form">
     <p><label for="sample-card-number">Card number *</label><input id="sample-card-number" type="tel" inputmode="numeric" autocomplete="cc-number" placeholder="•••• •••• •••• ••••"></p>
     <p><label for="sample-card-expiry">Expiry (MM/YY) *</label><input id="sample-card-expiry" type="tel" inputmode="numeric" autocomplete="cc-exp" placeholder="MM / YY"></p>
     <p><label for="sample-card-cvc">Card code *</label><input id="sample-card-cvc" type="tel" inputmode="numeric" autocomplete="off" maxlength="4" placeholder="CVC"></p>
     </fieldset>`,
    ["number", "expiry", "code"],
  ),
  // https://github.com/magento/magento2/blob/75d5023a9ed3751ebe6b929afe6fb509166a669e/app/code/Magento/Payment/view/frontend/web/template/payment/cc-form.html
  template(
    "magento",
    `<fieldset><input type="hidden" name="payment[cc_type]" id="sample_cc_type">
     <label for="sample_cc_number">Credit Card Number</label><input type="number" name="payment[cc_number]" id="sample_cc_number" autocomplete="off">
     <label for="sample_expiration">Expiration Date</label>
     <select name="payment[cc_exp_month]" id="sample_expiration"><option value="">Month</option>${numericMonths}</select>
     <select name="payment[cc_exp_year]" id="sample_expiration_yr"><option value="">Year</option>${years}</select>
     <label for="sample_cc_cid">Card Verification Number</label><input type="number" name="payment[cc_cid]" id="sample_cc_cid" autocomplete="off">
     </fieldset>`,
    [null, "number", ["month", "3"], "year", "code"],
  ),
  // https://github.com/opencart/opencart/blob/21b6c7a66089d51c35c973b949e0373127433b91/upload/catalog/view/theme/default/template/extension/payment/authorizenet_aim.twig
  template(
    "opencart",
    `<label for="input-cc-owner">Card Owner</label><input name="cc_owner" id="input-cc-owner" placeholder="Card Owner">
     <label for="input-cc-number">Card Number</label><input name="cc_number" id="input-cc-number" placeholder="Card Number">
     <label for="input-cc-expire-date">Card Expiry Date</label><select name="cc_expire_date_month" id="input-cc-expire-date">${months}</select>
     <select name="cc_expire_date_year">${abbreviated}</select>
     <label for="input-cc-cvv2">Card Security Code (CVV2)</label><input name="cc_cvv2" id="input-cc-cvv2" placeholder="Card Security Code (CVV2)">`,
    ["name", "number", null, null, "code"],
  ),
  // https://github.com/whmcs/templates-six/blob/22b8c68443df2eb3193dc1aa30e767004f3f5872/payment/card/inputs.tpl
  template(
    "whmcs-six",
    `<label for="inputCardNumber">Card Number</label><input type="tel" name="ccnumber" id="inputCardNumber" autocomplete="off">
     <label for="inputCardStart">Start Date</label><input type="tel" name="ccstartdate" id="inputCardStart" placeholder="MM / YY (Start Date)">
     <label for="inputCardExpiry">Expiry Date</label><input type="tel" name="ccexpirydate" id="inputCardExpiry" placeholder="MM / YY (Expiry Date)">
     <label for="inputIssueNum">Issue Number</label><input type="number" name="ccissuenum" id="inputIssueNum">
     <label for="inputCardCvv">CVV Number</label><input type="tel" name="cccvv" id="inputCardCvv" autocomplete="off">
     <input type="checkbox" name="nostore" id="inputNoStore" checked>
     <input name="ccdescription" id="inputDescription" autocomplete="off" placeholder="Optional">`,
    ["number", null, "expiry", null, "code", null, null],
  ),
  // https://github.com/nopSolutions/nopCommerce/blob/8bdaeabfb857b990dc5e6b1a02744742f0d1e238/src/Plugins/Nop.Plugin.Payments.Manual/Views/PaymentInfo.cshtml
  template(
    "nopcommerce",
    `<select name="CreditCardType" id="CreditCardType"><option value="visa">Visa</option><option value="MasterCard">Master card</option></select>
     <label for="CardholderName">Cardholder name:</label><input name="CardholderName" id="CardholderName" autocomplete="off">
     <label for="CardNumber">Card number:</label><input name="CardNumber" id="CardNumber" autocomplete="off" maxlength="22">
     <label for="ExpireMonth">Expiration date:</label><select name="ExpireMonth" id="ExpireMonth">${numericMonths}</select>
     <select name="ExpireYear" id="ExpireYear">${years}</select>
     <label for="CardCode">Card code:</label><input name="CardCode" id="CardCode" autocomplete="off" maxlength="4">`,
    [null, "name", "number", null, null, "code"],
  ),
  // https://github.com/easyDigitalDownloads/easy-digital-downloads/blob/7fb4ce3a47757101e8d49c8533e1be0330d66e37/includes/checkout/template.php
  template(
    "easy-digital-downloads",
    `<fieldset><input type="tel" autocomplete="off" name="card_number" id="card_number" placeholder="Card number">
     <input type="tel" pattern="[0-9]{3,4}" maxlength="4" autocomplete="off" name="card_cvc" id="card_cvc" placeholder="Security code">
     <input autocomplete="off" name="card_name" id="card_name" placeholder="Card name">
     <select id="card_exp_month" name="card_exp_month">${numericMonths}</select> /
     <select id="card_exp_year" name="card_exp_year">${abbreviated}</select></fieldset>`,
    ["number", "code", "name", null, null],
  ),
  // https://github.com/django-oscar/django-oscar/blob/4890ee2a01465c6a4cf0b69302081606b1ee9eac/src/oscar/apps/payment/forms.py
  template(
    "django-oscar",
    `<label for="id_number">Card number</label><input id="id_number" name="number">
     <label for="id_start_month_0">Valid from</label><select name="start_month_0" id="id_start_month_0"><option value="">--</option>${months}</select>
     <select name="start_month_1" id="id_start_month_1"><option value="">--</option><option>2028</option><option>2029</option></select>
     <label for="id_expiry_month_0">Valid to</label><select name="expiry_month_0" id="id_expiry_month_0">${months}</select>
     <select name="expiry_month_1" id="id_expiry_month_1">${years}</select>
     <label for="id_ccv">CCV number</label><input name="ccv" id="id_ccv">`,
    ["number", null, null, null, null, "code"],
  ),
  // https://github.com/zencart/zencart/blob/81b1788dcffc1274a5a135d7c4b6eaee7c0e9f66/includes/modules/payment/authorizenet_aim.php
  template(
    "zen-cart",
    `<label>Card Owner:<input name="authorizenet_aim_cc_owner" id="authorizenet_aim-cc-owner" value="Sample Buyer" autocomplete="off"></label>
     <label>Card Number:<input name="authorizenet_aim_cc_number" id="authorizenet_aim-cc-number" autocomplete="off"></label>
     <select name="authorizenet_aim_cc_expires_month" id="authorizenet_aim-cc-expires-month"><option value="01">January - (01)</option><option value="03">March - (03)</option></select>
     <select name="authorizenet_aim_cc_expires_year" id="authorizenet_aim-cc-expires-year">${shortValues}</select>
     <label>CVV Number:<input name="authorizenet_aim_cc_cvv" id="authorizenet_aim-cc-cvv" maxlength="4" autocomplete="off"></label>`,
    [null, "number", null, null, "code"],
  ),
  // https://github.com/osCommerce/oscommerce2/blob/de0e97d15d43ac6a9a6cfb2847134a82a0148f2b/catalog/includes/modules/payment/sage_pay_direct.php
  template(
    "oscommerce",
    `<table><tbody>
     <tr><td>Card owner</td><td><input name="cc_owner" value="Sample Buyer" maxlength="50"></td></tr>
     <tr><td>Card number</td><td><input name="cc_number_nh-dns" maxlength="20"></td></tr>
     <tr><td>Valid from</td><td><select name="cc_starts_month" id="sagepay_card_date_start">${months}</select><select name="cc_starts_year"><option value="25">2025</option></select></td></tr>
     <tr><td>Expiry</td><td><select name="cc_expires_month">${months}</select><select name="cc_expires_year">${shortValues}</select></td></tr>
     <tr><td>CVC</td><td><input name="cc_cvc_nh-dns" maxlength="4"></td></tr>
     </tbody></table>`,
    [null, "number", null, null, null, null, "code"],
  ),
  // https://github.com/solidusio/solidus_frontend/blob/4f7762c7717a311c9ea92392f16c57bf0ff498c4/app/views/spree/checkout/payment/_gateway.html.erb
  template(
    "solidus",
    `<label for="name_on_card_2">Name on card</label><input id="name_on_card_2" autocomplete="cc-name" name="payment_source[2][name]" value="Sample Buyer">
     <label for="card_number">Card number</label><input type="tel" name="payment_source[2][number]" id="card_number" maxlength="19" autocomplete="cc-number">
     <label for="card_expiry">Expiration</label><input type="tel" name="payment_source[2][expiry]" id="card_expiry" placeholder="MM / YY">
     <label for="card_code">Card Code</label><input type="tel" name="payment_source[2][verification_value]" id="card_code" autocomplete="off">
     <input type="hidden" name="payment_source[2][cc_type]" id="cc_type">`,
    [null, "number", "expiry", "code", null],
  ),
  // https://github.com/drupalcommerce/commerce/blob/643bb39620c083f6d52acd41c8170d7f34b40e1c/modules/payment/src/PluginForm/PaymentMethodAddForm.php
  template(
    "drupal-commerce",
    `<div class="credit-card-form"><input type="hidden" name="payment[type]">
     <label>Card number<input name="payment[number]" autocomplete="off" maxlength="19"></label>
     <div><label>Month<select name="payment[expiration][month]">${months}</select></label> /
     <label>Year<select name="payment[expiration][year]">${abbreviated}</select></label></div>
     <label>CVV<input name="payment[security_code]" autocomplete="off" maxlength="4"></label></div>`,
    [null, "number", null, null, "code"],
  ),
];
