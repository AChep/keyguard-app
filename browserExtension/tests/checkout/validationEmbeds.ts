import { code, expiry, local, name, number, standard, type Checkout, type CheckoutDocument } from "./cases.ts";
import { embed, frame, hosted } from "./hosted.ts";

// Public integration code gives the mounting points, ordering, optional fields
// and fallback controls. Model the SDK-created documents with synthetic explicit
// tokens and .test origins. No payment SDK, network request or provider code.
const pan = frame("number", number, ["number"]);
const date = frame("expiry", expiry, ["expiry"]);
const cvv = frame("cvv", code, ["code"]);
const holder = frame("cardholder", name, ["name"]);
const postal = frame("postal-code", '<input autocomplete="postal-code">', [null]);
const card = frame("card", standard, ["number", "expiry", "code"]);

function mount(id: string, child: CheckoutDocument) {
  return `<div id="${id}">${embed(child)}</div>`;
}

// https://github.com/braintree/braintree-web/blob/9672fcf9dcd6100b74ca863e8691bb7bfc019dc6/test/hosted-fields/unit/internal/__snapshots__/index.js.snap
// The SDK's CVV snapshot includes four hidden autofill mirrors. Substitute
// inline positioning for its stylesheet to keep the inputs out of the layout.
const braintreeCode = frame(
  "cvv",
  `<form><input data-braintree-name="cvv" id="cvv" name="cvv" autocomplete="cc-csc" inputmode="numeric" maxlength="4">
   <div style="opacity:0">
     <input aria-hidden="true" tabindex="-1" name="cardholder-name" autocomplete="cc-name">
     <input aria-hidden="true" tabindex="-1" name="credit-card-number" autocomplete="cc-number">
     <input aria-hidden="true" tabindex="-1" name="expiration-month" autocomplete="cc-exp-month">
     <input aria-hidden="true" tabindex="-1" name="expiration-year" autocomplete="cc-exp-year">
   </div></form>`,
  ["code", null, null, null, null],
);
const braintreePan = frame("number", '<input autocomplete="cc-number" placeholder="•••• •••• •••• ••••">', ["number"]);
const paypalPan = frame("number", '<input autocomplete="cc-number" placeholder="0000 0000 0000 0000">', ["number"]);
const paypalCode = frame("cvv", '<input type="password" autocomplete="cc-csc" placeholder="123">', ["code"]);
const paypalDate = frame("expiration-date", '<input autocomplete="cc-exp" placeholder="MM/YYYY">', [
  ["expiry", "03/2031"],
]);
const paypalMonth = frame("expiration-month", '<input autocomplete="cc-exp-month" placeholder="MM">', ["month"]);
const paypalYear = frame("expiration-year", '<input autocomplete="cc-exp-year" placeholder="YYYY">', ["year"]);
const customName = '<input id="card-holder" class="card-field" placeholder="Full name">';

export const embeddedCases: Checkout[] = [
  // https://github.com/grandnode/grandnode2/blob/729d18a0cb7beea23bc062ab6673ae9aacbb2499/src/Plugins/Payments.BrainTree/Views/PaymentBrainTree/PaymentInfo.cshtml
  hosted(
    "embedded/grandnode-braintree",
    `<label for="braintree-card-number">Card number</label>${mount("braintree-card-number", braintreePan)}
     <label for="braintree-expiration-date">Expiration date</label>${mount("braintree-expiration-date", date)}
     <label for="cc-cvv">Card code</label>${mount("cc-cvv", braintreeCode)}
     <input type="hidden" name="CardNonce" id="CardNonce">`,
    [null],
    [braintreePan, date, braintreeCode],
  ),
  // https://github.com/braintree/braintree-web-drop-in/blob/99cd728a6c9a6d3eb4e675ab892933089ba5a826/src/html/main.html
  // https://github.com/braintree/braintree-web-drop-in/blob/99cd728a6c9a6d3eb4e675ab892933089ba5a826/src/views/payment-sheet-views/card-view.js
  // Merchant enables the optional name. The gateway also requests a postal code.
  hosted(
    "embedded/braintree-drop-in",
    `<div class="braintree-form-cardholder-name">${embed(holder)}</div>
     <div class="braintree-form-number">${embed(braintreePan)}</div>
     <div class="braintree-form-expiration">${embed(date)}</div>
     <div class="braintree-form-cvv">${embed(braintreeCode)}</div>
     <div class="braintree-form-postal-code">${embed(postal)}</div>`,
    [],
    [holder, braintreePan, date, braintreeCode, postal],
  ),
  // https://github.com/paypal/paypal-js/blob/7ffa7e56246a9736bcd829c03df06b253fb8f25c/packages/react-paypal-js-storybook/v5/src/stories/payPalHostedFields/codeHostedFields.ts
  // Both React examples put the merchant's name control after the hosted fields.
  hosted(
    "embedded/paypal-combined",
    `<label for="card-number">Card Number</label>${mount("card-number", paypalPan)}
     <label for="cvv">CVV</label>${mount("cvv", paypalCode)}
     <label for="expiration-date">Expiration Date</label>${mount("expiration-date", paypalDate)}
     <label>Card Holder Name${customName}</label>`,
    ["name"],
    [paypalPan, paypalCode, paypalDate],
  ),
  hosted(
    "embedded/paypal-split",
    mount("card-number", paypalPan) +
      mount("cvv", paypalCode) +
      mount("expiration-month-1", paypalMonth) +
      mount("expiration-year-1", paypalYear) +
      customName,
    ["name"],
    [paypalPan, paypalCode, paypalMonth, paypalYear],
  ),
  // https://github.com/woocommerce/woocommerce-paypal-payments/blob/4ffe0564fa2e6d1e849d1c85dca4d7ffe285e108/modules/ppcp-card-fields/resources/js/Render.js
  // https://github.com/woocommerce/woocommerce-paypal-payments/blob/4ffe0564fa2e6d1e849d1c85dca4d7ffe285e108/modules/ppcp-card-fields/src/CardFieldsModule.php
  // Each field renders beside its original hidden WooCommerce input.
  hosted(
    "embedded/woocommerce-paypal",
    `<p><input hidden id="ppcp-credit-card-gateway-card-name" placeholder="Cardholder Name (optional)">${embed(holder)}</p>
     <p><input hidden id="ppcp-credit-card-gateway-card-number" autocomplete="cc-number">${embed(pan)}</p>
     <p><input hidden id="ppcp-credit-card-gateway-card-expiry" autocomplete="cc-exp">${embed(date)}</p>
     <p><input hidden id="ppcp-credit-card-gateway-card-cvc" autocomplete="off" placeholder="CVV">${embed(cvv)}</p>`,
    [null, null, null, null],
    [holder, pan, date, cvv],
  ),
  // https://github.com/impress-org/givewp/blob/3d50641e80c101893d68d21f280c921c51ace2ac/assets/src/js/frontend/paypal-commerce/AdvancedCardFields.js
  // https://github.com/impress-org/givewp/blob/3d50641e80c101893d68d21f280c921c51ace2ac/includes/forms/template.php
  // One-time donation. The cardholder stays on the merchant's page.
  hosted(
    "embedded/givewp-paypal",
    `<input type="tel" name="card_number" id="card_number-1" autocomplete="off" style="display:none">
     ${mount("give-card_number-1", pan)}
     <input type="tel" name="card_cvc" id="card_cvc-1" autocomplete="off" style="display:none">
     ${mount("give-card_cvc-1", cvv)}
     <label>Cardholder Name<input name="card_name" id="card_name-1" autocomplete="off"></label>
     <input type="hidden" name="card_exp_month"><input type="hidden" name="card_exp_year">
     <input type="tel" name="card_expiry" id="card_expiry-1" autocomplete="off" style="display:none">
     ${mount("give-card_expiry-1", date)}<input id="card_zip" name="card_zip">`,
    [null, null, "name", null, null, null, null],
    [pan, cvv, date],
  ),
  // https://github.com/mercadopago/cart-woocommerce/blob/e07382f8f6347b4c14d27c46162d495f691ce0a6/assets/js/checkouts/custom/mp-custom-elements.js
  // The identification field has both a visible component and a hidden submit value.
  hosted(
    "embedded/woocommerce-mercadopago",
    `<div class="mp-checkout-custom-container">
       ${mount("form-checkout__cardNumber-container", pan)}
       <input id="form-checkout__cardholderName" placeholder="Titular do cartão">
       ${mount("form-checkout__expirationDate-container", date)}
       ${mount("form-checkout__securityCode-container", cvv)}
       <div id="form-checkout__identificationNumber-container">
         <input class="mp-document" inputmode="numeric"><input type="hidden" id="form-checkout__identificationNumber">
       </div>
       <input type="hidden" id="cardTokenId"><input type="hidden" id="cardInstallments">
     </div>`,
    ["name", null, null, null, null],
    [pan, date, cvv],
  ),
  // https://github.com/woocommerce/woocommerce-gateway-stripe/blob/ffab84dc7c9f325a97db9bba29486bc04facc209/assets/js/stripe.js
  // Inline mode hides the postal field. Separate mode mounts three elements.
  hosted("embedded/woocommerce-stripe-inline", `<div id="stripe-card-element">${embed(card, true)}</div>`, [], [card]),
  hosted(
    "embedded/woocommerce-stripe-separate",
    mount("stripe-card-element", pan) + mount("stripe-exp-element", date) + mount("stripe-cvc-element", cvv),
    [],
    [pan, date, cvv],
  ),
  // https://github.com/PayU-EMEA/plugin_prestashop/blob/5da88e6e14e32ce130a8e3e7b289b305928db628/payu/views/templates/front/payuCardForm.tpl
  hosted(
    "embedded/prestashop-payu",
    `<div class="payu-card-container">
       <div class="aside">Card number</div>${mount("payu-card-number", pan)}
       <div class="card-details">
         <div class="expiration"><div class="aside">Valid thru</div>${mount("payu-card-date", date)}</div>
         <div class="cvv"><div class="aside">CVV</div>${mount("payu-card-cvv", cvv)}</div>
       </div>
     </div>`,
    [],
    [pan, date, cvv],
  ),
];

// https://github.com/pagseguro/payment-magento/blob/1ee0243fa1121b2e291fc6555ffdff5d0ef3746f/view/frontend/web/template/payment/two-cc-form.html
// Two adjacent panels, neither focused. There is no unique number to fill.
function pagBank(id: string) {
  return `<fieldset class="fieldset payment items ccard payment-pagbank">
    <input type="hidden" name="payment[${id}_cc_type]">
    <select autocomplete="card-type" name="payment[${id}_card_type_transaction]"><option>Crédito</option></select>
    <input type="tel" autocomplete="cc-number" name="payment[${id}_cc_number]" maxlength="26">
    <input type="tel" autocomplete="cc-csc" name="payment[${id}_cc_cid]" maxlength="4">
    <select autocomplete="cc-exp-month" name="payment[${id}_cc_exp_month]"><option value="">Mês</option><option>03</option></select>
    <select autocomplete="cc-exp-year" name="payment[${id}_cc_exp_year]"><option value="">Ano</option><option>2031</option></select>
    <input autocomplete="cc-name" name="payment[${id}_cc_cardholder_name]" maxlength="26">
    <select autocomplete="off" name="payment[${id}_cc_installments]"><option>1</option></select>
  </fieldset>`;
}
const savedCode = frame("saved-cvc", '<input autocomplete="cc-csc" inputmode="numeric" maxlength="4">', [null]);

export const inactiveCases: Checkout[] = [
  // https://github.com/Firefox-AI/form-autofill/tree/e80f290ac4136a52ce576692ad017bfa35bc32a3/data/training
  // Each card has its own payment amount and phone field.
  local(
    "firefox/training/EN_B331a",
    `<form>${["first", "second"]
      .map((part) => {
        const prefix = "dwfrm_billing_paymentMethods_twoCreditCards_" + part;
        return `<fieldset>
        <select name="${prefix}Card_type"><option>Visa</option></select>
        <label>Number *<input type="tel" name="${prefix}Card_number" autocomplete="off" maxlength="16"></label>
        <label>Name on Card *<input name="${prefix}Card_owner" autocomplete="off" maxlength="40"></label>
        <select name="${prefix}Card_month"><option value="1">January</option><option value="3">March</option></select>
        <select name="${prefix}Card_year"><option>2029</option><option>2031</option></select>
        <label>Security Code *<input type="tel" name="${prefix}Card_cvn" autocomplete="off" maxlength="4"></label>
        <input name="${prefix}CreditAmount" autocomplete="off">
        <label>Phone *<input type="tel" name="${prefix}Card_phone" maxlength="12"></label>
      </fieldset>`;
      })
      .join("")}</form>`,
    Array<null>(16).fill(null),
    { refuse: "policy" },
  ),
  local(
    "firefox/training/QA_NZ_www.harveynorman.co.nz",
    `<form><label>Card Number<input readonly id="card-number-tnsmh" aria-label="Enter your card number" placeholder="0000 0000 0000 0000"></label>
     <label>Expiry Date<select readonly id="expiry-month-tnsmh"><option value="01">Jan (01)</option><option value="03">Mar (03)</option></select></label>
     <select readonly id="expiry-year-tnsmh"><option value="">2029</option><option value="">2031</option></select></form>`,
    [null, null, null],
    { refuse: "policy" },
  ),
  local(
    "inactive/pagbank-two-cards",
    `<form>${pagBank("first")}${pagBank("second")}</form>`,
    Array<null>(16).fill(null),
    { refuse: "policy" },
  ),
  // https://github.com/juspay/hyperswitch-web/blob/2cdfc3a800b6179831586e3bed6ced771752cfd8/src/Payments/VGSVault.res
  // Only a verification frame is mounted for a previously saved card.
  hosted("inactive/hyperswitch-vgs-saved", mount("vgs-cc-cvc", savedCode), [], [savedCode], true),
  // https://github.com/PlugnPay/shopping-cart-WooCommerce/blob/afb893e566ed70b94016f7098ce74c845ce98295/WooCommerce/src/plugnpay-api-cc-tokenization-payment-gateway-for-woocommerce/index.php
  local(
    "inactive/plugnpay-saved",
    `<form><input type="radio" name="wc-plugnpay-payment-token" checked>
     <input type="radio" name="wc-plugnpay-payment-token" value="new">
     <fieldset class="plugnpay-cc-token-cvv-fields"><legend>Saved card security code</legend>
       <label>Security code<input name="pnp_token_cvv" type="tel" minlength="3" maxlength="4" inputmode="numeric" autocomplete="cc-csc" placeholder="CVV"></label>
     </fieldset></form>`,
    [null, null, null],
    { refuse: "policy" },
  ),
  // https://github.com/fingent-corp/gateway-woocommerce-mastercard-module/blob/43de01b41289be5544131883fb0b754203ef7ab8/src/Core/PaymentGatewayCC.php
  // The processor starts with read-only controls.
  local(
    "inactive/woocommerce-mastercard",
    `<form>
       <input readonly type="tel" id="gateway-card-number" inputmode="numeric" autocomplete="cc-number">
       <input readonly type="tel" id="gateway-card-expiry-month" inputmode="numeric" autocomplete="cc-exp-month">
       <input readonly type="tel" id="gateway-card-expiry-year" inputmode="numeric" autocomplete="cc-exp-year">
       <input readonly type="tel" id="gateway-card-cvc" inputmode="numeric" autocomplete="off" maxlength="4">
     </form>`,
    [null, null, null, null],
    { refuse: "policy" },
  ),
];
