import { code, expiry, local, name, number, standard, type Checkout, type Expected } from "./cases.ts";

function example(id: string, html: string, expected: Expected[], options?: Partial<Checkout>) {
  return local("classification/" + id, `<form>${html}</form>`, expected, options);
}

function details(id: string, html: string, ...expected: Expected[]) {
  return example(id, standard + html, ["number", "expiry", "code", ...expected]);
}

const combined: [string, string, string][] = [
  ["caption", "<label>Exp. MM-YY<input type=tel maxlength=5></label>", "03-31"],
  ["long", "<label>Exp MM.YYYY<input maxlength=7></label>", "03.2031"],
  ["spoken", '<input aria-label="Expiration month and year" maxlength=5>', "03/31"],
  ["reversed", '<span id="e">Expiry (YYYY / MM)</span><input aria-labelledby=e>', "2031/03"],
  ["localized", '<input aria-label="Gültig bis (MM.JJ)">', "03.31"],
  ["compact", '<input placeholder="Expiry (MMYY)">', "0331"],
  ["placeholder", '<input placeholder="Exp date MM - YYYY">', "03-2031"],
  ["explicit", "<label>Expiration (MM.YY)<input autocomplete=cc-exp></label>", "03.31"],
  ["spaces", '<input placeholder="MM YY" maxlength=4>', "0331"],
];

const address = ["Street", "Zip", "City", "State", "Country", "Address1", "Email", "Phone"];
const select = (hint: string, prompt: string, options: string) => `<select ${hint}>${prompt}${options}</select>`;
const month = "<option>03</option><option>04</option>";
const year = "<option>2031</option><option>2032</option>";
const prompts = [
  ["zero", "0", "Month", "Year"],
  ["negative", "-1", "--- MM ---", "--- YY ---"],
  ["text", "select", "Select month", "Select year"],
  ["german", "-1", "Monat", "Jahr"],
  ["french", "0", "Mois", "Année"],
  ["literal", "", "MM", "YYYY"],
] as const;

const monthMenu = select("", '<option value="-1">Mois</option>', month);
const yearMenu = select("", '<option value="0">Année</option>', year);
const payment = number + code;

export const classificationCases: Checkout[] = [
  example(
    "date/explicit-part",
    number + "<label>Expiration MM/YY<input autocomplete=cc-exp-month maxlength=2></label>" + code,
    ["number", "month", "code"],
  ),
  ...combined.map(([id, html, value]) =>
    example("date/" + id, number + html + code, ["number", ["expiry", value], "code"]),
  ),
  details(
    "other-dates",
    '<input aria-label="Issue date MM.YY"><input name="birthDate" placeholder="MM-YY"><input aria-label="Valid from MM/YY">',
    null,
    null,
    null,
  ),
  example(
    "shared-caption",
    number +
      '<input aria-label="Expiration date" placeholder="MM"><input aria-label="Expiration date" placeholder="YY">' +
      code,
    ["number", "month", ["year", "31"], "code"],
  ),
  details(
    "address",
    name + address.map((suffix) => `<input name="cardHolder${suffix}">`).join(""),
    "name",
    ...address.map(() => null),
  ),
  ...[
    "billingAddress.cardHolderName",
    "billing[address][cardHolderName]",
    "address.card_name",
    "billing.card[holder][name]",
  ].map((path) => details("nested/" + path, `<input name="${path}">`, "name")),
  ...["payment[name]", "payment.name", "payment_name"].map((path) =>
    details("name/" + path, `<label>Name<input name="${path}"></label>`, "name"),
  ),
  details("competing-name", '<label>Name<input name="payment[name]"></label>' + name, null, "name"),
  details("unknown-name", '<input name="payment[name]">', null),
  details("mixed-name", '<label>Name<input name="payment[name]"></label><input name="address">', null, null),
  details("account-name", '<label>Name<input name="account[name]"></label>', null),
  example("missing-code", number + expiry + '<label>Name<input name="payment.name"></label>', [
    "number",
    "expiry",
    null,
  ]),
  details(
    "split-label",
    '<label>Cardholder<input name="cardHolderFirstName"></label><label>Cardholder<input name="cardHolderLastName"></label>',
    ["name", "Ada"],
    ["name", "Lovelace"],
  ),
  details(
    "split-path",
    '<input name="billing[credit_card][first_name]"><input name="billing[credit_card][last_name]">',
    ["name", "Ada"],
    ["name", "Lovelace"],
  ),
  details(
    "split-contact",
    '<input autocomplete="shipping given-name" name="card[first_name]"><input autocomplete="billing family-name" name="card[last_name]">',
    null,
    null,
  ),
  ...prompts.map(([id, value, m, y]) => {
    const prompt = (text: string) => `<option${value ? ` value="${value}"` : ""}>${text}</option>`;
    return example(
      "prompt/" + id,
      number +
        select("autocomplete=cc-exp-month", prompt(m), month) +
        select("autocomplete=cc-exp-year", prompt(y), year),
      ["number", "month", "year"],
    );
  }),
  details(
    "brand",
    '<select autocomplete=cc-type><option value="-1">Select Card Type</option><option value="v">Visa</option></select>',
    ["brand", "v"],
  ),
  example(
    "selected",
    number +
      select("autocomplete=cc-exp-month", '<option value="0">January</option>', month) +
      select("autocomplete=cc-exp-year", '<option value="0">2030</option>', year),
    ["number", null, null],
  ),
  example(
    "none",
    number +
      select("autocomplete=cc-exp-month", '<option value="-1">None</option>', month) +
      select("autocomplete=cc-exp-year", '<option value="0">No expiry</option>', year),
    ["number", null, null],
  ),
  example(
    "short",
    number +
      select("", '<option value="">Choose</option>', month) +
      select("", '<option value="">Choose</option>', year) +
      code,
    ["number", null, null, "code"],
  ),
  example("menus/reversed", payment + yearMenu + monthMenu, ["number", "code", "year", "month"]),
  example("menus/unconfirmed", number + monthMenu + yearMenu, ["number", null, null]),
  example("menus/competing", payment + monthMenu + yearMenu + monthMenu, ["number", "code", null, null, null]),
  example("menus/not-adjacent", payment + monthMenu + "<input name=amount>" + yearMenu, [
    "number",
    "code",
    null,
    null,
    null,
  ]),
  example("menus/scope", payment + monthMenu + `<fieldset>${yearMenu}</fieldset>`, ["number", "code", null, null]),
  example("menus/address", payment + monthMenu.replace("<select ", "<select name=deliveryMonth ") + yearMenu, [
    "number",
    "code",
    null,
    null,
  ]),
  example("menus/unrelated", payment + monthMenu.replace("<select ", "<select name=quantity ") + yearMenu, [
    "number",
    "code",
    null,
    null,
  ]),
  example("menus/conflict", payment + monthMenu + yearMenu.replace("2031", "April").replace("2032", "May"), [
    "number",
    "code",
    null,
    null,
  ]),
  details(
    "part-hints",
    '<input aria-label="Name on card" placeholder="First name"><input aria-label="Name on card" placeholder="Last name">',
    ["name", "Ada"],
    ["name", "Lovelace"],
  ),
  details("lone-part", '<input aria-label="Cardholder" autocomplete="given-name">', null),
  details(
    "conflicting-part",
    '<input aria-label="Cardholder" autocomplete="family-name" placeholder="First name">',
    null,
  ),
  details(
    "split-credit",
    "<label>First name on credit card<input></label><label>Last name on credit card<input></label>",
    ["name", "Ada"],
    ["name", "Lovelace"],
  ),
  details(
    "unrelated-path",
    '<input name="library[card][number]"><input name="identity[card][name]"><input name="student.card.number">',
    null,
    null,
    null,
  ),
  details(
    "unrelated-local",
    '<input aria-label="Numéro de carte de fidélité"><input aria-label="Kundenkartennummer">',
    null,
    null,
  ),
  example(
    "extra-short",
    '<input name="ccNumber"><input name="cc_exp_m"><input name="cc_exp_y"><input name="cc_fname"><input name="cc_lname">',
    ["number", "month", "year", ["name", "Ada"], ["name", "Lovelace"]],
  ),
  example(
    "french",
    '<label>Numéro de CB<input></label><label>Nom du porteur<input></label><input placeholder="MM/AA"><label>Cryptogramme visuel<input></label><input name="iban">',
    ["number", "name", "expiry", "code", null],
  ),
  example(
    "german",
    '<label>Kreditkarten-Nr.<input></label><input placeholder="Name des Karteninhabers"><input placeholder="MM/JJ"><label>Kartenprüfnummer<input></label><input name="bankCode">',
    ["number", "name", "expiry", "code", null],
  ),
  example(
    "nested",
    '<input name="checkout[card][number]"><input name="checkout[card][expiry][month]"><input name="checkout[card][expiry][year]"><input name="checkout[card][cvv2]">',
    ["number", "month", "year", "code"],
  ),
  example("abbreviated", '<input name="ccNr"><input name="cc_exp_mo"><input name="cc_exp_yr"><input name="cc_cvv2">', [
    "number",
    "month",
    "year",
    "code",
  ]),
  example(
    "date-parts",
    '<input name="cardNumber"><input name="expirationDateMonth"><input name="expDateYear"><input aria-label="CV2" maxlength=3>',
    ["number", "month", "year", "code"],
  ),
  details(
    "unrelated",
    '<input name="voucher[card][number]"><input name="loyalty[card][name]"><input name="bank[account][number]"><input name="PIN" maxlength=4><input name="verification" maxlength=3><input autocomplete=one-time-code aria-label="CV2">',
    null,
    null,
    null,
    null,
    null,
    null,
  ),
];
