import { amex, card, code, expiry, local, name, number, standard, type Checkout, type Expected } from "./cases.ts";

// Cardholder parts can come from standard tokens, an identifier, a label,
// or a pair of identical captions disambiguated by contact-name tokens.
const holders = [
  ["tokens", 'autocomplete="cc-given-name"', 'autocomplete="cc-family-name"', "Ada", "Lovelace"],
  ["billing", 'autocomplete="billing cc-given-name"', 'autocomplete="billing cc-family-name"', "Jean Luc", "Roy"],
  ["identifier", 'name="cardFirstName"', 'name="cardLastName"', "María José", "López"],
  ["path", 'name="order[cc_first_name]"', 'name="order[cc_last_name]"', "Jin", "Li"],
  ["label", 'aria-label="First name on card"', 'aria-label="Last name on card"', "Anne-Marie", "O’Neil"],
  ["hint", 'placeholder="Given name on card"', 'placeholder="Family name on card"', "Андрій", "Сокіл"],
  [
    "pair",
    'aria-label="Cardholder" autocomplete="given-name"',
    'aria-label="Cardholder" autocomplete="family-name"',
    "Taro",
    "Yamada",
  ],
  ["owner", 'id="cardHolderGivenName"', 'id="cardHolderFamilyName"', "Noor", "El-Amin"],
] as const;

const names = holders.flatMap(([id, first, last, given, family]) => {
  const options = { card: { name: `${given} ${family}` } };
  const contact = '<input autocomplete="billing given-name"><input autocomplete="billing family-name">';
  return [
    local(
      "holder/contact/" + id,
      `<form>${contact}<input ${first}><input ${last}>${standard}</form>`,
      [null, null, ["name", given], ["name", family], "number", "expiry", "code"],
      options,
    ),
    local(
      "holder/reversed/" + id,
      `<form>${number}<input ${last}><input ${first}>${expiry}</form>`,
      ["number", ["name", family], ["name", given], "expiry"],
      options,
    ),
    local(
      "holder/prefilled/" + id,
      `<form><input ${first} value="Sam"><input ${last}>${number}${code}</form>`,
      [null, ["name", family], "number", "code"],
      options,
    ),
    local(
      "holder/competing/" + id,
      `<form>${number}<input ${first}><input ${last}>${name}${expiry}</form>`,
      [null, null, null, null, null],
      { refuse: "policy" },
    ),
  ];
});

// Synthetic cards only. Compare display labels with the actual values that
// a checkout submits. An existing selection must remain intact.
const networks = [
  ["visa", "Visa", "VISA", card.number],
  ["mc", "Mastercard", "MC", "5555555555554444"],
  ["master-card", "MC", "Master Card", "5555555555554444"],
  ["amex", "American Express", "AMEX", amex.number],
  ["american-express", "Amex", "American Express", amex.number],
  ["discover", "Discover", "DISCOVER", "6011111111111117"],
  ["jcb", "JCB", "J.C.B.", "3530111333300000"],
  ["diners", "Diners Club", "DinersClub", "30569309025904"],
] as const;

const brands = networks.flatMap(([id, brand, alias, pan]) => {
  const options = { card: { brand, number: pan, code: pan === amex.number ? amex.code : card.code } };
  const prompt = '<option value="">Choose card type</option>';
  const label = `<option value="network-id">${alias}</option>`;
  const other = '<option value="other">Other</option>';
  return [
    local(
      "network/label/" + id,
      `<select autocomplete="cc-type">${prompt}${other}${label}</select>${standard}`,
      [["brand", "network-id"], "number", "expiry", "code"],
      options,
    ),
    local(
      "network/value/" + id,
      `${number}<select name="cardNetwork">${prompt}<option value="${alias}">Credit</option>${other}</select>${code}`,
      ["number", ["brand", alias], "code"],
      options,
    ),
    local(
      "network/disabled/" + id,
      `${number}<select aria-label="Card brand">${prompt}<option disabled>${brand}</option>${label}</select>${expiry}`,
      ["number", ["brand", "network-id"], "expiry"],
      options,
    ),
    local(
      "network/preset/" + id,
      `<select autocomplete="cc-type">${other}${label}</select>${number}${expiry}`,
      [null, "number", "expiry"],
      options,
    ),
  ];
});

// Use different digits in each segment so that reordering or repeating a
// slice fails.
const segments = [
  ["four", ["4000", "0566", "5566", "5556"], { number: "4000056655665556" }],
  ["amex", ["3782", "822463", "10005"], amex],
] as const;
const hints = [
  ["token", () => 'autocomplete="cc-number"'],
  ["indexed", (i: number) => `name="card_number_${i}"`],
  ["label", (i: number) => `aria-label="Card number block ${i}"`],
  ["provider", () => 'data-stripe="number"'],
  ["mixed", (i: number) => (i === 1 ? 'autocomplete="cc-number"' : `id="ccNumber${i}"`)],
  ["telephone", (i: number) => `type="tel" name="cc_num_${i}"`],
] as const;
const splitNumbers = segments.flatMap(([layout, parts, data]) =>
  hints.flatMap(([id, hint]) => {
    const path = `segments/${layout}/${id}`;
    const controls = parts.map((part, i) => `<input ${hint(i + 1)} maxlength="${part.length}">`);
    const expected = parts.map<Expected>((part) => ["number", part]);
    const options = { card: data };
    return [
      local(
        path + "/group",
        `<form>${name}<fieldset>${controls.join(" - ")}</fieldset>${expiry}${code}</form>`,
        ["name", ...expected, "expiry", "code"],
        options,
      ),
      local(
        path + "/after-code",
        `<form>${code}${controls.join("")}<input autocomplete="cc-exp" maxlength="4"></form>`,
        ["code", ...expected, ["expiry", "0331"]],
        options,
      ),
      local(
        path + "/interrupted",
        `<form>${controls[0]}<input autocomplete="postal-code">${controls.slice(1).join("")}${expiry}</form>`,
        Array<null>(parts.length + 2).fill(null),
        { refuse: "policy" },
      ),
    ];
  }),
);

export const cardDetails: Checkout[] = [...names, ...brands, ...splitNumbers];
