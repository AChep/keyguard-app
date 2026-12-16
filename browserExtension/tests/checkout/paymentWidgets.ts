import { code, local, name, type Checkout, type Expected } from "./cases.ts";
import { embed, frame, hosted } from "./hosted.ts";
import { fields } from "./providers.ts";

// Synthetic integrations. Exercise the same hints inline, inside one hosted
// widget, and in a separate frame per detail. No provider SDK is loaded.
const widgets: [id: string, number: string, date: string, expected: Expected[], code: string][] = [
  [
    "stripe",
    '<input data-stripe="number" type="tel">',
    '<input data-stripe="exp-month"><input data-stripe="exp-year" maxlength="2">',
    ["month", ["year", "31"]],
    '<input type="password" data-stripe="cvc">',
  ],
  [
    "recurly",
    '<input data-recurly="number">',
    '<input data-recurly="year"><input data-recurly="month">',
    ["year", "month"],
    '<input data-recurly="cvv" maxlength="4">',
  ],
  [
    "braintree",
    '<input data-braintree-name="number" inputmode="numeric">',
    '<input data-braintree-name="expirationDate" placeholder="MM/YYYY">',
    [["expiry", "03/2031"]],
    '<input data-braintree-name="cvv">',
  ],
  [
    "encrypted",
    '<input data-fieldtype="encryptedCardNumber">',
    '<input data-fieldtype="encryptedExpiryMonth"><input data-fieldtype="encryptedExpiryYear">',
    ["month", "year"],
    '<input type="tel" data-fieldtype="encryptedSecurityCode">',
  ],
  [
    "aliases",
    '<input name="card-number" aria-label="Card number">',
    '<input autocomplete="cc-expiry-date" maxlength="4">',
    [["expiry", "0331"]],
    '<input autocomplete="cc-cvv">',
  ],
  [
    "standard",
    '<input autocomplete="billing cc-number" type="tel">',
    '<input autocomplete="billing cc-exp" placeholder="MM-YY">',
    [["expiry", "03-31"]],
    '<input autocomplete="billing cc-csc" maxlength="3">',
  ],
];

export const paymentWidgets: Checkout[] = widgets.flatMap(([id, number, date, expected, security]) => {
  const path = "widget/" + id;
  const html = number + date + security;
  const roles: Expected[] = ["number", ...expected, "code"];
  const untouched = roles.map(() => null);
  const pan = frame("number", number, ["number"]);
  const expiry = frame("date", date, expected);
  const cvv = frame("code", security, ["code"]);
  const widget = frame("widget", html, roles);
  const wrapper = frame("wrapper", `<fieldset>${embed(pan)}${embed(expiry)}${embed(cvv)}</fieldset>`, []);
  const sibling = frame("security", code, ["code"], "https://codes.provider.test");
  return [
    local(
      path + "/inline",
      `<form><input autocomplete="billing name">${html}<input autocomplete="billing postal-code"></form>`,
      [null, ...roles, null],
    ),
    local(
      path + "/saved",
      `<form>${number.replace("<input", '<input value="•••• 0000"')}${date}${security}</form>`,
      untouched,
      { refuse: "negative" },
    ),
    local(path + "/inactive", `<form><div style="display:none">${html}</div><div>${html}</div></form>`, [
      ...untouched,
      ...roles,
    ]),
    hosted(path + "/single", name + embed(widget, true), ["name"], [widget]),
    fields(path + "/separate", [pan, cvv, expiry], '<input autocomplete="billing email">', [null]),
    hosted(path + "/nested", embed(wrapper, true), [], [wrapper, pan, expiry, cvv]),
    hosted(
      path + "/merchant-holder",
      '<input autocomplete="cc-given-name"><input autocomplete="cc-family-name">' +
        embed(pan) +
        embed(expiry) +
        embed(cvv),
      [
        ["name", "Ada"],
        ["name", "Lovelace"],
      ],
      [pan, expiry, cvv],
    ),
    // Provider attributes and field names do not authorize a code at a
    // different origin. Only the standard number carries that permission.
    hosted(
      path + "/sibling-code",
      embed(pan) + embed(expiry) + embed(sibling),
      [],
      [pan, expiry, sibling],
      id !== "standard",
    ),
  ];
});
