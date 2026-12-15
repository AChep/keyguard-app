import { code, expiry, local, number, type Checkout, type Expected } from "./cases.ts";

// Stable IDs and reproducible markup. Each permutation carries its own answer
// in DOM order, independent of the classifier's prediction.
type Control = [html: string, expected: Expected];
function layout(id: string, controls: Control[], offset = 0): Checkout {
  const ordered = controls.slice(offset).concat(controls.slice(0, offset));
  return local(
    "variation/" + id,
    "<form>" + ordered.map(([html], i) => (i % 2 ? html : "<div><span>" + html + "</span></div>")).join("") + "</form>",
    ordered.map(([, role]) => role),
  );
}

const date: Control = [expiry, "expiry"];
const cvv: Control = [code, "code"];
const pan: Control = [number, "number"];
const checkbox: Control = ['<input type="checkbox">', null];

export const variations: Checkout[] = [
  ...["checkoutCardNumber", "checkout_card_number", "payment[cardNumber]", "order.CCNumber"].flatMap((name, i) =>
    [0, 1, 2].map((position) =>
      layout(`identifier/${i}-${position}`, [[`<input name="${name}">`, "number"], date, cvv], position),
    ),
  ),
  ...["memberPayment", "f1", "checkout_84e", "control-12"].map((id, i) =>
    layout(
      "label/" + i,
      [
        [`<label>Card number<input id="${id}"></label>`, "number"],
        ['<input type="tel" name="month" placeholder="MM" id="f1m">', "month"],
        ['<input type="tel" name="year" placeholder="YY" id="f1y">', ["year", "31"]],
        cvv,
      ],
      i,
    ),
  ),
  ...[0, 1, 2, 5].flatMap((n) =>
    [false, true].map((reverse) => {
      const controls: Control[] = [
        ['<input type="tel" name="pan">', "number"],
        date,
        ...Array<Control>(n).fill(checkbox),
        cvv,
      ];
      return layout(`spacing/${n}-${reverse}`, reverse ? controls.reverse() : controls);
    }),
  ),
  ...["Name on card", "Cardholder name", "Card holder"].map((label, i) =>
    layout(
      "unmarked/" + i,
      [
        [`<input aria-label="${label}">`, "name"],
        ['<input aria-label="Card number">', "number"],
        ['<input placeholder="MM/YY">', "expiry"],
        ['<input aria-label="CVV">', "code"],
      ],
      i,
    ),
  ),
  ...["giftCardNumber", "membershipCardNumber", "loyaltyCardNumber", "bankAccountNumber"].map((name, i) =>
    layout("mixed/" + i, [pan, [`<input name="${name}" type="tel" maxlength="16">`, null], date, cvv], i),
  ),
  local(
    "variation/separate-groups",
    `<form><fieldset><input type="tel" name="number"></fieldset>
    <fieldset>${expiry}${code}</fieldset></form>`,
    [null, null, null],
    { refuse: "negative" },
  ),
];
