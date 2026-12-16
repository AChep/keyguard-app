import { amex, code, expiry, local, name, number, standard, type Checkout } from "./cases.ts";

// "Number" on its own is ambiguous even in a numeric input. It needs a
// complete date and an independent security code in the same payment group.
const generic: [id: string, field: string, card?: Checkout["card"]][] = [
  ["label", '<label>Number<input maxlength="16"></label>'],
  ["pan", '<input name="pan" type="tel">'],
  ["credit", '<input placeholder="Credit card" maxlength="19">'],
  ["debit", '<input aria-label="Debit card" type="tel">'],
  ["numero", '<input placeholder="Número" inputmode="numeric">'],
  ["short", '<input name="number" maxlength="15">', amex],
  ["reference", '<span id="n">Number</span><input aria-labelledby="n" type="tel">'],
  ["generated", '<input aria-label="Number" id="control_40" inputmode="numeric">'],
];

const split = '<input autocomplete="cc-exp-month"><input autocomplete="cc-exp-year">';
const numbers = generic.flatMap(([id, field, card]) => [
  local(`context/number/${id}/split`, `<form>${split}${field}${code}</form>`, ["month", "year", "number", "code"], {
    card,
  }),
  local(
    `context/number/${id}/fieldset`,
    `<form><fieldset>${field}${expiry}<input type="checkbox">${code}</fieldset></form>`,
    ["number", "expiry", null, "code"],
    { card },
  ),
  local(
    `context/number/${id}/other-group`,
    `<form><div role="group">${field}${expiry}</div>${code}</form>`,
    [null, null, null],
    { refuse: "negative" },
  ),
  local(
    `context/number/${id}/weak-code`,
    `<form>${field}${expiry}<input aria-label="CID" maxlength="4"></form>`,
    [null, null, null],
    { refuse: "negative" },
  ),
  local(`context/number/${id}/explicit-wins`, `<form>${field}${standard}</form>`, [null, "number", "expiry", "code"]),
]);

// Do not treat a short challenge or account identifier as a card code.
// A code must also be scoped to the number and both parts of the expiry.
const shortLabels = [
  "CID",
  "CCV",
  "CVN",
  "CVD",
  "Security value",
  "Verification value",
  "Card identification code",
  "Card verification",
];

const codes = shortLabels.flatMap((label) => {
  const path = "context/code/" + label.toLowerCase().replaceAll(" ", "-");
  const field = `<label>${label}<input type="tel" placeholder="XXXX" maxlength="4"></label>`;
  return [
    local(path + "/split", `<form>${field}${number}${split}</form>`, ["code", "number", "month", "year"], {
      card: { ...amex, code: "0012" },
    }),
    local(path + "/month-only", `<form>${number}<input autocomplete="cc-exp-month">${field}</form>`, [
      "number",
      "month",
      null,
    ]),
    local(path + "/other-group", `<form>${number}${expiry}<fieldset>${field}</fieldset></form>`, [
      "number",
      "expiry",
      null,
    ]),
    local(
      path + "/challenge",
      `<form>${number}${expiry}<input autocomplete="one-time-code" aria-label="${label}" maxlength="4"></form>`,
      ["number", "expiry", null],
    ),
    local(
      path + "/account",
      `<form>${number}${expiry}<input name="account[id]" aria-label="${label}" maxlength="4"></form>`,
      ["number", "expiry", null],
    ),
  ];
});

// These forms collect other kinds of numbers, often next to a date and
// a short code of their own. Check both standalone and shared checkouts.
const otherNumbers = [
  ["library", '<input name="libraryCardNumber">'],
  ["student", '<label>Student card number<input inputmode="numeric"></label>'],
  ["insurance", '<input placeholder="Insurance card number">'],
  ["identity", '<input aria-label="Identity card number">'],
  ["rewards", '<input id="rewards-card-number">'],
  ["discount", '<input name="couponCardNumber" type="tel">'],
  ["bank", '<input name="accountNumber" maxlength="16">'],
  ["voucher", '<input aria-label="Voucher card number" maxlength="19">'],
  ["member", '<input name="memberCardNumber" inputmode="numeric">'],
  ["postal", '<input autocomplete="postal-code" name="cardNumber">'],
] as const;
const others = otherNumbers.flatMap(([id, field]) => [
  local(
    `context/other/${id}/alone`,
    `<form>${field}<input placeholder="Expiration date"><input placeholder="Security code"></form>`,
    [null, null, null],
    { refuse: "negative" },
  ),
  local(
    `context/other/${id}/shared`,
    `<form>${field}<input type="password" placeholder="PIN">${name}${standard}</form>`,
    [null, null, "name", "number", "expiry", "code"],
  ),
  local(
    `context/other/${id}/alternative`,
    `<form>${field}${expiry}${code}</form><form><label>Card number<input></label>${code}</form>`,
    [null, null, null, "number", "code"],
  ),
]);

export const fieldContext: Checkout[] = [...numbers, ...codes, ...others];
