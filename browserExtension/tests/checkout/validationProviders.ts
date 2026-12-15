import { local, type Checkout } from "./cases.ts";
import { embed, frame, hosted } from "./hosted.ts";
import { fields } from "./providers.ts";

// Integration models from published guides. The guides inform field grouping
// and order. Frame contents, including autocomplete tokens, are synthetic.
const moneris = frame(
  "tokenize",
  '<label>Card Number<input autocomplete="cc-number"></label><label>Expiry Date<input autocomplete="cc-exp" placeholder="MM/YY"></label><label>CVD<input autocomplete="cc-csc"></label>',
  ["number", "expiry", "code"],
);
const mercado = [
  frame("cardNumber", '<input autocomplete="cc-number" placeholder="Número do cartão">', ["number"]),
  frame("expirationDate", '<input autocomplete="cc-exp" placeholder="MM/YY">', ["expiry"]),
  frame("securityCode", '<input autocomplete="cc-csc" placeholder="Código de segurança">', ["code"]),
];

export const integrationCases: Checkout[] = [
  // https://docs.clover.com/dev/docs/using-the-clover-hosted-iframe
  fields(
    "guide/clover",
    [
      frame("card-number", '<input name="card-number" autocomplete="cc-number">', ["number"]),
      frame("card-date", '<input name="card-date" autocomplete="cc-exp" placeholder="MM/YY">', ["expiry"]),
      frame("card-cvv", '<input name="card-cvv" autocomplete="cc-csc">', ["code"]),
      frame("card-postal-code", '<input name="card-postal-code" autocomplete="postal-code">', [null]),
    ],
    '<label>Amount<input name="amount"></label>',
    [null],
  ),
  // https://developer.moneris.com/hosted-solutions/docs/setup-guide-tokenization
  hosted("guide/moneris", embed(moneris, true), [], [moneris]),
  // https://www.mercadopago.com.br/developers/en/docs/checkout-bricks/how-tos/how-to-migrate/cardform/clientside
  hosted(
    "guide/mercado-pago",
    mercado.map((child) => embed(child)).join("") +
      '<input id="form-checkout__cardholderName" placeholder="Titular do cartão"><select id="form-checkout__issuer"></select><select id="form-checkout__installments"></select><select id="form-checkout__identificationType"></select><input id="form-checkout__identificationNumber"><input id="form-checkout__cardholderEmail" type="email">',
    ["name", null, null, null, null, null],
    mercado,
  ),
  // https://docs.payplug.com/api/integratedpayments.html
  fields("guide/payplug", [
    frame("cardholder", '<input autocomplete="cc-name" aria-label="Titulaire de la carte">', ["name"]),
    frame("pan", '<input autocomplete="cc-number" aria-label="Numéro de carte">', ["number"]),
    frame("cvv", '<input autocomplete="cc-csc" aria-label="Cryptogramme">', ["code"]),
    frame("exp", '<input autocomplete="cc-exp" placeholder="MM/AA">', ["expiry"]),
  ]),
  // https://developers.bluesnap.com/reference/build-a-form
  local(
    "guide/bluesnap",
    '<form><label>Card Number<input id="creditCard"></label><label>Security Code<input id="cvv"></label><fieldset><legend>Exp (MM/YYYY)</legend><input id="exp-month" maxlength="2"><input id="exp-year" maxlength="4"></fieldset></form>',
    ["number", "code", "month", "year"],
  ),
  // https://developer.spreedly.com/docs/iframe-events
  fields(
    "guide/spreedly",
    [
      frame("number", '<input autocomplete="cc-number" inputmode="numeric">', ["number"]),
      frame("cvv", '<input autocomplete="cc-csc" inputmode="numeric">', ["code"]),
    ],
    '<input id="full_name" autocomplete="cc-name"><input id="month" autocomplete="cc-exp-month"><input id="year" autocomplete="cc-exp-year">',
    ["name", "month", "year"],
  ),
  // https://docs.pci-proxy.com/docs/secure-fields-quick-start
  fields(
    "guide/pci-proxy",
    [
      frame("cardNumber", '<input autocomplete="cc-number" type="tel">', ["number"]),
      frame("cvv", '<input autocomplete="cc-csc" type="tel" maxlength="4">', ["code"]),
    ],
    '<input type="email"><input type="tel"><input autocomplete="cc-exp" placeholder="MM/YY">',
    [null, null, "expiry"],
  ),
  // https://docs.pay.jp/v1/payjs-guidance
  fields("guide/pay-jp", [
    frame("cardNumber", '<input autocomplete="cc-number" aria-label="カード番号">', ["number"]),
    frame("cardExpiry", '<input autocomplete="cc-exp" aria-label="有効期限">', ["expiry"]),
    frame("cardCvc", '<input autocomplete="cc-csc" aria-label="セキュリティコード">', ["code"]),
  ]),
  // https://docs.verygoodsecurity.com/vault/developer-tools/vgs-collect/js/integration
  fields("guide/vgs", [
    frame("card-number", '<input autocomplete="cc-number" placeholder="Card number">', ["number"]),
    frame("cc-cvc", '<input autocomplete="cc-csc" placeholder="CVC">', ["code"]),
    frame("card-expiration-date", '<input autocomplete="cc-exp" placeholder="MM / YY">', ["expiry"]),
  ]),
];
