import { code, expiry, local, name, number, standard, type Checkout, type Expected } from "./cases.ts";

const month = '<input autocomplete="cc-exp-month">';
const year = '<input autocomplete="cc-exp-year">';
const given = '<input autocomplete="cc-given-name">';
const family = '<input autocomplete="cc-family-name">';
const brand = '<input autocomplete="cc-type">';

// Skip only the unavailable detail, including one half of a split field.
// Without a writable number there must be no plan for the remaining details.
const details: [token: string, preset: string, rest: string, expected: Expected[]][] = [
  ["name", "Sam", standard, ["number", "expiry", "code"]],
  ["given-name", "Sam", family + standard, [["name", "Lovelace"], "number", "expiry", "code"]],
  ["family-name", "Lee", given + standard, [["name", "Ada"], "number", "expiry", "code"]],
  ["type", "Other", standard, ["number", "expiry", "code"]],
  ["exp", "12/39", number + code, ["number", "code"]],
  ["exp-month", "12", number + year + code, ["number", "year", "code"]],
  ["exp-year", "2039", number + month + code, ["number", "month", "code"]],
  ["csc", "999", number + expiry, ["number", "expiry"]],
  ["number", "•••• 1234", name + expiry + code, [null, null, null]],
];

const unavailable = details.flatMap(([token, preset, rest, expected]) =>
  [
    ["prefilled", `value="${preset}"`],
    ["readonly", "readonly"],
    ["disabled", "disabled"],
    ["ignored", "data-keyguard-ignore"],
    ["collapsed", 'style="display:none"'],
    ["invisible", 'style="visibility:hidden"'],
    ["transparent", 'style="opacity:0"'],
  ].map(([state, attributes]) =>
    local(
      `unavailable/${state}/${token}`,
      `<form><input autocomplete="cc-${token}" ${attributes}>${rest}</form>`,
      [null, ...expected],
      token === "number" ? { refuse: "negative" } : {},
    ),
  ),
);

const optOuts = ["data-keyguard-ignore", "data-1p-ignore", "data-lpignore", "data-bwignore", "data-protonpass-ignore"];
const preferences = optOuts.flatMap((attribute) => [
  local(`opt-out/form/${attribute}`, `<form ${attribute}="true">${name}${standard}</form>`, [null, null, null, null], {
    refuse: "negative",
  }),
  local(
    `opt-out/owner/${attribute}`,
    `<form id="checkout" ${attribute}>${expiry}${code}</form><input form="checkout" autocomplete="cc-number">`,
    [null, null, null],
    { refuse: "negative" },
  ),
  local(`opt-out/field/${attribute}`, `<form>${number}<input name="cvv" ${attribute}>${expiry}</form>`, [
    "number",
    null,
    "expiry",
  ]),
  local(
    `opt-out/false/${attribute}`,
    `<form ${attribute}="false"><input ${attribute}=" FALSE " autocomplete="cc-number">${expiry}${code}</form>`,
    ["number", "expiry", "code"],
  ),
]);

// Reject a competing destination even when the two fields use different
// descriptions for the same piece of card data.
const collisions = [
  ["number", number, '<input name="ccNumber">'],
  ["name", name, '<input name="cardHolder">'],
  ["first", given, '<input name="cardFirstName">'],
  ["last", family, '<input name="cardLastName">'],
  ["brand", brand, '<input name="cardType">'],
  ["code", code, '<input name="cvc">'],
  ["month", month, '<input name="expMonth">'],
  ["year", year, '<input name="expYear">'],
  ["expiry", expiry, '<input name="cardExpiry">'],
  ["combined-month", expiry, month],
  ["combined-year", year, expiry],
] as const;

const incomplete = ["4", "4-4", "4-4-4", "4-4-4-5", "4-5-6", "4-6-4"].map((layout) => {
  const pieces = layout.split("-");
  const fields = pieces.map((size) => `<input autocomplete="cc-number" maxlength="${size}">`).join("");
  return local(`segments/unsupported/${layout}`, fields + expiry + code, Array<null>(pieces.length + 2).fill(null), {
    refuse: "policy",
  });
});

export const fieldStates: Checkout[] = [
  ...unavailable,
  ...preferences,
  ...collisions.map(([id, first, second]) =>
    local("collision/" + id, `<form>${id === "number" ? name : number}${first}${second}</form>`, [null, null, null], {
      refuse: "policy",
    }),
  ),
  ...incomplete,
];
