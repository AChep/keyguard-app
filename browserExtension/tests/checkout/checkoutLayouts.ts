import { code, expiry, local, name, number, shop, standard, type Checkout, type CheckoutDocument } from "./cases.ts";
import { embed, frame, hosted } from "./hosted.ts";
import { fields } from "./providers.ts";

const merchant = new URL(shop).origin;
const pan = frame("digits", number, ["number"]);
const date = frame("validity", expiry, ["expiry"]);
const cvv = frame("verification", code, ["code"]);

function embedAll(documents: CheckoutDocument[]) {
  return documents.map((doc) => embed(doc)).join("");
}

// Keep both levels on the same origin, varying who owns the entire panel.
function nested(id: string, editor: CheckoutDocument) {
  const panel = frame(
    "panel",
    `<iframe src="${editor.url}" width="800" height="96"></iframe>`,
    [],
    new URL(editor.url).origin,
  );
  return hosted(id, embed(panel, true), [], [panel, editor]);
}

const payment = [
  frame("primary", number, ["number"], merchant),
  frame("validity", expiry, ["expiry"], merchant),
  frame("verification", code, ["code"], merchant),
];

// Two visible sets of card details compete for the same verification field.
const alternatives = [
  frame("first", number, [null], merchant),
  frame("first-date", expiry, [null], merchant),
  frame("second", number, [null], merchant),
  frame("second-date", expiry, [null], merchant),
  frame("shared", code, [null], merchant),
];

// Fit each control into a single line. A stale title on the number frame
// must not override the actual field inside it.
const rowStyle = "<style>body{margin:0}input{box-sizing:border-box;width:100%;height:100vh}</style>";
const save = frame("preferences", '<button type="button">Remember payment</button>', []);
const row = frame(
  "inline",
  `<style>iframe{height:24px;width:200px;border:0}</style>
   <form><iframe src="${pan.url}" title="Verification digits"></iframe>${embed(cvv)}${embed(date)}${embed(save)}</form>`,
  [],
);
const compactFields = [pan, cvv, date].map((doc) => ({ ...doc, html: rowStyle + doc.html }));

// The parent describes the field, but the visible control has no hints of
// its own. Hidden controls must not contribute evidence of a checkout.
const anonymous = frame(
  "entry",
  `<input inputmode="numeric" maxlength="19"><section hidden>${name}${standard}</section>`,
  [null, null, null, null, null],
);

const mirrors = `<span style="opacity:0" aria-hidden="true">
  <input tabindex="-1" autocomplete="cc-exp-year"><input tabindex="-1" autocomplete="cc-exp-month">
</span>`;
const visible = [frame("holder", name, ["name"]), pan, cvv, date].map((doc) => ({
  ...doc,
  html: doc.html + mirrors,
  expected: [...doc.expected, null, null],
}));
const inactive = [
  frame("issued", '<label>Issue date<input placeholder="MM/YY"></label>', [null]),
  frame("serial", '<label>Issue number<input inputmode="numeric"></label>', [null]),
];

export const checkoutLayouts: Checkout[] = [
  local(
    "layout/wallet-dialog",
    `<dialog open><h2>Save a payment method</h2>${name}${number}${expiry}<button>Save</button></dialog>`,
    ["name", "number", "expiry"],
  ),
  local(
    "layout/banking-login",
    `<form><h2>Online banking</h2>
       <label>Member ID or card number<input name="member" maxlength="16"></label>
       <label>Passphrase<input type="password" autocomplete="current-password"></label>
       <label><input type="checkbox">Stay signed in</label><button>Sign in</button></form>`,
    [null, null, null],
    { refuse: "negative" },
  ),
  nested("layout/merchant-panel", frame("details", number + expiry, ["number", "expiry"], merchant)),
  nested("layout/provider-panel", frame("details", `<form>${standard}</form>`, ["number", "expiry", "code"])),
  hosted("layout/compact-row", embed(row, true), [], [row, ...compactFields, save]),
  hosted("layout/merchant-expiry", name + embed(pan) + embed(cvv) + expiry, ["name", "expiry"], [pan, cvv]),
  fields(
    "layout/merchant-cardholder",
    [pan, date, cvv],
    '<input autocomplete="billing name"><label>Cardholder name<input></label>',
    [null, "name"],
  ),
  fields("layout/expiry-first", [date, cvv, pan]),
  {
    id: "layout/gift-balance-and-payment",
    documents: [
      {
        url: shop,
        html: `<form><label>Gift card number<input name="voucher"></label><label>PIN<input type="password"></label></form>
               <form>${name}${embedAll(payment)}</form>`,
        expected: [null, null, "name"],
      },
      ...payment,
    ],
  },
  hosted(
    "layout/hidden-issue-fields",
    `<input autocomplete="shipping name"><input autocomplete="shipping postal-code">
     <section hidden>${embedAll(inactive)}</section>
     ${embedAll(visible)}<label>Promo code<input></label>`,
    [null, null, null],
    [...inactive, ...visible],
  ),
  hosted("layout/competing-cards", name + embedAll(alternatives), [null], alternatives, true),
  hosted(
    "layout/frame-title-only",
    `<iframe src="${anonymous.url}" title="Payment card number"></iframe>`,
    [],
    [anonymous],
    true,
  ),
];
