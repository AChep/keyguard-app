import type { CardField, CardValues } from "../../src/lib/protocol/messages";

export const shop = "https://shop.test/";
export const card = {
  number: "4242424242424242",
  name: "Ada Lovelace",
  brand: "Visa",
  month: "03",
  year: "2031",
  code: "012",
};
export const amex = { number: "378282246310005", code: "0123", brand: "Amex" };

// One expectation per input/select in document order. null means preserve its original value.
// A tuple specifies the exact formatted value, including the actual value of a select option.
export type Role = CardField | "expiry";
export type Expected = Role | [Role, string] | null;
export interface CheckoutDocument {
  url: string;
  html: string;
  expected: Expected[];
}

export interface Checkout {
  id: string;
  documents: CheckoutDocument[];
  card?: CardValues;
  /** Expect no fill plan for an unrelated form or a deliberately unsupported destination. */
  refuse?: "negative" | "policy";
  /** Expect the content script to reject a formerly valid target during fill. */
  stale?: boolean;
  browserOnly?: boolean;
  framework?: {
    engine: "react" | "vue" | "angular";
    behavior: "controlled" | "mask" | "reveal";
  };
}

export function local(id: string, html: string, expected: Expected[], options: Partial<Checkout> = {}): Checkout {
  return { id, documents: [{ url: shop, html, expected }], ...options };
}

export const number = '<input autocomplete="cc-number">';
export const expiry = '<input autocomplete="cc-exp" placeholder="MM/YY">';
export const code = '<input autocomplete="cc-csc" type="password">';
export const name = '<input autocomplete="cc-name">';
export const standard = number + expiry + code;
const months = "Jan Feb Mar Apr May Jun Jul Aug Sep Oct Nov Dec"
  .split(" ")
  .map((label, i) => `<option value="${i}">${label}</option>`)
  .join("");
const year = new Date().getFullYear();
const years = [year, year + 1, year + 2, year + 3].map((y) => `<option>${y}</option>`).join("");

function localized(id: string, label: string, hint: string, expected: string) {
  return local("locale/" + id, `<label>${label}<input></label><input placeholder="${hint}"><input placeholder="CVV">`, [
    "number",
    ["expiry", expected],
    "code",
  ]);
}

export function negative(id: string, html: string, count = 1) {
  return local("negative/" + id, html, Array<null>(count).fill(null), { refuse: "negative" });
}

export const localCases: Checkout[] = [
  local("standard/autocomplete", `<form>${name}${standard}<button>Pay</button></form>`, [
    "name",
    "number",
    "expiry",
    "code",
  ]),
  local(
    "standard/billing-section",
    '<input autocomplete="section-pay billing cc-number"><input autocomplete="section-pay billing cc-exp-month"><input autocomplete="section-pay billing cc-exp-year" maxlength="2"><input autocomplete="section-pay billing cc-csc">',
    ["number", "month", ["year", "31"], "code"],
  ),
  local(
    "standard/labels",
    '<label for="p">Card number</label><input id="p"><label>Expiration date<input></label><label>Security code<input type="password"></label>',
    ["number", "expiry", "code"],
  ),
  local(
    "standard/accessible-names",
    '<span id="a">Name on card</span><input aria-labelledby="a"><input aria-label="Credit card number"><input aria-label="Expiration date"><input aria-label="CVC">',
    ["name", "number", "expiry", "code"],
  ),
  local(
    "standard/form-owner",
    '<form id="pay"></form><input form="pay" name="cc_number"><input form="pay" name="exp_month"><input form="pay" name="exp_year">',
    ["number", "month", "year"],
  ),
  local(
    "standard/contextual-number",
    '<input type="tel" maxlength="16" placeholder="Number"><input placeholder="MM/YY"><input placeholder="CVC">',
    ["number", "expiry", "code"],
  ),
  local("standard/generic-name", `<form><label>Name<input></label>${standard}</form>`, [
    "name",
    "number",
    "expiry",
    "code",
  ]),
  local(
    "provider/stripe-attributes",
    '<input data-stripe="number"><input data-stripe="exp-month"><input data-stripe="exp-year"><input data-stripe="cvc">',
    ["number", "month", "year", "code"],
  ),
  local(
    "provider/recurly-attributes",
    '<input data-recurly="number"><input data-recurly="month"><input data-recurly="year"><input data-recurly="cvv">',
    ["number", "month", "year", "code"],
  ),
  local(
    "provider/adyen-attributes",
    '<input data-fieldtype="encryptedCardNumber"><input data-fieldtype="encryptedExpiryDate"><input data-fieldtype="encryptedSecurityCode">',
    ["number", "expiry", "code"],
  ),
  local(
    "provider/braintree-attributes",
    '<input data-braintree-name="cardholderName"><input data-braintree-name="number"><input data-braintree-name="expirationDate"><input data-braintree-name="cvv">',
    ["name", "number", "expiry", "code"],
  ),
  localized("de", "Kartennummer", "MM/JJ", "03/31"),
  localized("es", "Número de tarjeta", "MM/AA", "03/31"),
  localized("fr", "Numéro de carte", "MM/AAAA", "03/2031"),
  localized("it", "Numero carta", "MM/AA", "03/31"),
  localized("pt", "Número do cartão", "MM/AA", "03/31"),
  localized("pl", "Numer karty", "MM/RR", "03/31"),
  localized("uk", "Номер картки", "ММ/РР", "03/31"),
  localized("ru", "Номер карты", "ММ/ГГ", "03/31"),
  localized("ja", "カード番号", "MM/YY", "03/31"),
  localized("zh", "卡号", "MM/YY", "03/31"),
  local(
    "locale/es-split",
    '<input aria-label="Número de tarjeta"><input aria-label="Mes de vencimiento"><input aria-label="Año de vencimiento"><input aria-label="Código de seguridad">',
    ["number", "month", "year", "code"],
  ),
  local(
    "locale/fr-split",
    '<input aria-label="Numéro de carte"><input aria-label="Mois d’expiration"><input aria-label="Année d’expiration"><input aria-label="Cryptogramme">',
    ["number", "month", "year", "code"],
  ),
  local(
    "locale/de-holder",
    '<input placeholder="Karteninhaber"><input placeholder="Kartennummer"><input placeholder="Gültig bis"><input placeholder="Prüfnummer">',
    ["name", "number", "expiry", "code"],
  ),
  local(
    "controls/segments-and-name",
    '<input autocomplete="cc-given-name"><input autocomplete="cc-family-name">' +
      '<input maxlength="4" autocomplete="cc-number">'.repeat(4) +
      '<select autocomplete="cc-type"><option value=""></option><option value="v">Visa</option></select>',
    [
      ["name", "Ada"],
      ["name", "Lovelace"],
      ["number", "4242"],
      ["number", "4242"],
      ["number", "4242"],
      ["number", "4242"],
      ["brand", "v"],
    ],
  ),
  local(
    "controls/amex",
    [4, 6, 5].map((n) => `<input maxlength="${n}" autocomplete="cc-number">`).join("") + code,
    [["number", "3782"], ["number", "822463"], ["number", "10005"], "code"],
    { card: amex },
  ),
  local("controls/native-month", number + '<input type="month" autocomplete="cc-exp">', [
    "number",
    ["expiry", "2031-03"],
  ]),
  local(
    "controls/option-label",
    number +
      '<select autocomplete="cc-exp-month"><option value="">Month</option><option value="2">03 - March</option></select><select autocomplete="cc-exp-year"><option value="">Year</option><option value="31">2031</option></select>' +
      code,
    ["number", ["month", "2"], ["year", "31"], "code"],
  ),
  local(
    "controls/indexed-months",
    number +
      `<select><option value="">Choose</option>${months}</select><select><option value="">Choose</option>${years}</select>`,
    ["number", ["month", "2"], "year"],
    { card: { year: String(year + 2) } },
  ),
  local("controls/year-first", number + '<input autocomplete="cc-exp" placeholder="YYYY-MM">', [
    "number",
    ["expiry", "2031-03"],
  ]),
  local("controls/compact", number + '<input autocomplete="cc-exp" maxlength="4">', ["number", ["expiry", "0331"]]),
  local("controls/filled-name", '<input autocomplete="cc-name" value="Keep me">' + standard, [
    null,
    "number",
    "expiry",
    "code",
  ]),
  // A second rendered number makes the checkout ambiguous even when transparent.
  local(
    "policy/transparent-number",
    '<input style="opacity:0" autocomplete="cc-number">' + standard,
    [null, null, null, null],
    { refuse: "policy" },
  ),
  local("controls/foreign-section", number + expiry + '<input autocomplete="section-two cc-csc">', [
    "number",
    "expiry",
    null,
  ]),
  local(
    "controls/focused-form",
    `<form>${standard}</form><form>${number}${expiry}<input autofocus autocomplete="cc-csc"></form><script>document.querySelector("[autofocus]").focus()</script>`,
    [null, null, null, "number", "expiry", "code"],
    { browserOnly: true },
  ),
  negative("pt-gift-card", '<input aria-label="Número do cartão presente"><input placeholder="MM/AA">', 2),
  negative("ru-loyalty-card", '<input aria-label="Номер карты лояльности"><input placeholder="ММ/ГГ">', 2),
  negative("gift-card", '<input placeholder="Gift card number"><input placeholder="PIN">', 2),
  negative("loyalty", '<input aria-label="Loyalty card number"><input placeholder="Expiry">', 2),
  negative("membership", '<input name="membership_card_number"><input placeholder="CVV">', 2),
  negative(
    "bank-account",
    '<input type="tel" maxlength="16" placeholder="Account number"><input placeholder="MM/YY"><input placeholder="CVC">',
    3,
  ),
  negative("coupon", '<input placeholder="Coupon code">'),
  negative("postal-code", '<input autocomplete="postal-code" placeholder="Security code">'),
  negative("sms", '<input autocomplete="one-time-code" placeholder="Security code">'),
  negative("password", '<input type="password" autocomplete="current-password" name="cvv">'),
  negative("birthday", '<input autocomplete="bday" placeholder="MM/YY">'),
  negative("unrelated-number", '<input type="tel" maxlength="16" placeholder="Number">' + code, 2),
  negative("standalone-cvv", code),
  negative("ignored-form", `<form data-keyguard-ignore>${standard}</form>`, 3),
  negative("prefilled-number", '<input autocomplete="cc-number" value="Existing">' + expiry + code, 3),
  local(
    "mixed/login-otp",
    standard +
      '<input autocomplete="username"><input type="password" autocomplete="current-password"><input autocomplete="one-time-code" aria-label="Security code">',
    ["number", "expiry", "code", null, null, null],
  ),
  local(
    "mixed/contact-names",
    `<form>${standard}
      <label>First name<input name="cardFirstName" autocomplete="billing given-name"></label>
      <label>Last name<input name="cardLastName" autocomplete="billing family-name"></label></form>`,
    ["number", "expiry", "code", null, null],
  ),
  local("mixed/billing-name", `<form><label>Name<input autocomplete="billing name"></label>${standard}</form>`, [
    null,
    "number",
    "expiry",
    "code",
  ]),
  local(
    "mixed/shipping-fieldset",
    `<form><fieldset><legend>Shipping</legend><label>Name<input></label></fieldset>${standard}</form>`,
    [null, "number", "expiry", "code"],
  ),
  local("mixed/account-name", `<form><input autocomplete="email"><label>Name<input></label>${standard}</form>`, [
    null,
    null,
    "number",
    "expiry",
    "code",
  ]),
  local("mixed/explicit-cardholder", `<form><label>Name<input></label>${standard}${name}</form>`, [
    null,
    "number",
    "expiry",
    "code",
    "name",
  ]),
  local("mixed/weak-name", `<form><label>Name<input></label>${number}${expiry}</form>`, [null, "number", "expiry"]),
  local("mixed/shipping", '<input autocomplete="shipping name"><input autocomplete="postal-code">' + standard, [
    null,
    null,
    "number",
    "expiry",
    "code",
  ]),
  local("mixed/birthday", number + expiry + '<input autocomplete="bday" placeholder="MM/YY">', [
    "number",
    "expiry",
    null,
  ]),
  local(
    "policy/two-checkouts",
    `<form>${standard}</form><form>${standard}</form>`,
    [null, null, null, null, null, null],
    { refuse: "policy" },
  ),
  local("policy/duplicate-cvv", number + code + code, [null, null, null], { refuse: "policy" }),
  local(
    "dynamic/shadow",
    `<div id="root"></div><script>document.querySelector("#root").attachShadow({mode:"open"}).innerHTML='<form>${number}<input type="month" autocomplete="cc-exp" placeholder="YYYY-MM"></form>'</script>`,
    ["number", ["expiry", "2031-03"]],
    { browserOnly: true },
  ),
  local(
    "dynamic/number-mask",
    `<input autocomplete="cc-number" oninput="this.value=this.value.match(/.{1,4}/g).join(' ')">${expiry}${code}`,
    [["number", "4242 4242 4242 4242"], "expiry", "code"],
    { browserOnly: true },
  ),
  local(
    "dynamic/conditional",
    `<button onclick="this.nextElementSibling.hidden=false">Card</button><form hidden>${standard}</form><script>document.querySelector('button').click()</script>`,
    ["number", "expiry", "code"],
    { browserOnly: true },
  ),
  local(
    "dynamic/controlled",
    `<form>${standard}</form><script>document.addEventListener("input",e=>{e.target.dataset.model=e.target.value}); document.addEventListener("change",e=>{e.target.value=(e.target.dataset.model || "").replace("/", "-")})</script>`,
    ["number", ["expiry", "03-31"], "code"],
    { browserOnly: true },
  ),
  local(
    "dynamic/changed-role",
    '<input autocomplete="cc-number" onfocus="this.autocomplete=\'postal-code\'">',
    [null],
    { browserOnly: true, stale: true },
  ),
  local(
    "dynamic/removed-marker",
    '<input aria-label="Card number" autocomplete="cc-number" onfocus="this.removeAttribute(\'autocomplete\')">',
    [null],
    { browserOnly: true, stale: true },
  ),
];
