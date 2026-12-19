import { code, expiry, local, negative, number, standard, type Checkout, type Expected } from "./cases.ts";

// Same transitions in three real frameworks. A code revealed by the number was
// absent from the initial plan. It should stay empty until the next approval.
const components = (["react", "vue", "angular"] as const).flatMap((engine) =>
  (["controlled", "mask", "reveal"] as const).map((behavior) =>
    local(
      `dynamic/${engine}-${behavior}`,
      "<payment-form></payment-form>",
      [
        behavior === "mask" ? ["number", "4242-4242-4242-4242"] : "number",
        "expiry",
        behavior === "reveal" ? null : "code",
      ],
      { framework: { engine, behavior }, browserOnly: true },
    ),
  ),
);
export function language(lang: string, label: string, format: string, value: string, security: string) {
  return local(
    "locale/" + lang,
    `<form lang="${lang}" dir="auto"><label>${label}<input inputmode="numeric"></label><input placeholder="${format}"><input aria-label="${security}"></form>`,
    ["number", ["expiry", value], "code"],
  );
}

export function mixed(id: string, other: string, count = 1) {
  return local("mixed/" + id, `<form>${standard}${other}</form>`, [
    "number",
    "expiry",
    "code",
    ...Array<null>(count).fill(null),
  ]);
}

export function scripted(id: string, html: string, expected: Expected[]) {
  return local(id, html, expected, { browserOnly: true });
}

export const additionalCases: Checkout[] = [
  ...components,
  language("ar", "رقم البطاقة", "MM/YY", "03/31", "CVV"),
  language("he", "מספר כרטיס", "MM/YY", "03/31", "CVV"),
  language("ko", "카드 번호", "MM/YY", "03/31", "CVC"),
  language("tr", "Kart numarası", "AA/YY", "03/31", "Güvenlik kodu"),
  language("nl", "Kaartnummer", "MM/JJ", "03/31", "CVC"),
  language("cs", "Číslo karty", "MM/RR", "03/31", "CVV"),
  language("ro", "Numărul cardului", "LL/AA", "03/31", "CVV"),
  language("hi", "कार्ड नंबर", "MM/YY", "03/31", "CVV"),
  language("es-MX", "Número de la tarjeta", "MM/AA", "03/31", "Código de seguridad"),

  negative("iban", '<label>IBAN<input name="iban"></label><label>Bank identifier code<input name="bic"></label>', 2),
  negative(
    "ach",
    '<input inputmode="numeric" aria-label="Routing number"><input type="tel" aria-label="Bank account number"><input aria-label="Confirm account number">',
    3,
  ),
  negative(
    "national-id",
    '<input aria-label="National identification number" maxlength="16"><input autocomplete="bday"><input autocomplete="one-time-code">',
    3,
  ),
  negative(
    "passport",
    '<input placeholder="Passport number"><input placeholder="Expiration date"><input placeholder="Issuing country">',
    3,
  ),
  negative(
    "voucher-balance",
    '<input name="voucher_card_number"><input name="voucher_cvv"><input placeholder="MM/YY">',
    3,
  ),
  negative(
    "bank-transfer-reference",
    '<input inputmode="numeric" name="reference"><input placeholder="Security code" autocomplete="one-time-code">',
    2,
  ),
  mixed("sms-challenge", '<input type="tel" autocomplete="one-time-code" aria-label="SMS verification code">'),
  mixed(
    "address-and-phone",
    '<input autocomplete="address-line1"><input autocomplete="postal-code"><input type="tel" autocomplete="tel">',
    3,
  ),
  mixed("rewards", '<input placeholder="Loyalty card number"><input placeholder="Membership PIN" type="password">', 2),
  mixed("promo", '<input name="promo" placeholder="Discount code">'),
  mixed(
    "installments",
    '<select name="installments"><option value="">Installments</option><option>3</option><option>12</option></select>',
  ),

  local(
    "controls/month-name-value",
    number +
      '<select autocomplete="cc-exp-month"><option value="">Month</option><option value="MAR">March</option></select><input autocomplete="cc-exp-year">',
    ["number", ["month", "MAR"], "year"],
  ),
  local(
    "controls/disabled-placeholder",
    number +
      '<select autocomplete="cc-exp-month"><option disabled selected value="choose">Month</option><option value="3">March</option></select><input maxlength="2" autocomplete="cc-exp-year">',
    ["number", ["month", "3"], ["year", "31"]],
  ),
  local(
    "controls/opaque-year",
    number +
      '<select autocomplete="cc-exp-year"><option value="">Year</option><option value="year-id">2031</option></select><input autocomplete="cc-exp-month">',
    ["number", ["year", "year-id"], "month"],
  ),
  scripted(
    "controls/month-combobox",
    number +
      `<input autocomplete="cc-exp-month" role="combobox" aria-controls="months"
      readonly onfocus="this.readOnly=false" oninput="this.value=this.value==='03'?'March':''">
      <div role="listbox" id="months" hidden><div role="option">March</div></div>
      <input autocomplete="cc-exp-year">`,
    ["number", ["month", "March"], "year"],
  ),
  scripted(
    "controls/masked-expiry",
    number +
      '<input autocomplete="cc-exp" placeholder="MMYY" oninput="this.value=this.value.replace(/(..)(..)/,&quot;$1 / $2&quot;)">' +
      code,
    ["number", ["expiry", "03 / 31"], "code"],
  ),

  local(
    "accessibility/multiple-labels",
    '<span id="a">Card</span><span id="b">number</span><input aria-labelledby="a b"><input aria-label="Expiry date"><input aria-label="CVV">',
    ["number", "expiry", "code"],
  ),
  local(
    "accessibility/visually-hidden-label",
    '<label for="pan" style="position:absolute;clip-path:inset(50%)">Card number</label><input id="pan">' +
      expiry +
      code,
    ["number", "expiry", "code"],
  ),
  scripted(
    "accessibility/nested-shadow",
    `<div id="outer"></div><script>
    const inner=document.createElement("div");
    document.querySelector("#outer").attachShadow({mode:"open"}).append(inner);
    inner.attachShadow({mode:"open"}).innerHTML='<form>${standard}</form>';
    </script>`,
    ["number", "expiry", "code"],
  ),
];
