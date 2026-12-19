import { code, expiry, name, number, shop, type Checkout, type CheckoutDocument, type Expected } from "./cases.ts";

const provider = "https://pay.provider.test";
export function frame(path: string, html: string, expected: Expected[], origin = provider): CheckoutDocument {
  return { url: origin + "/" + path, html, expected };
}
const pan = frame("number", number, ["number"]);
const date = frame("expiry", expiry, ["expiry"]);
const cvv = frame("code", code, ["code"]);
const sibling = frame("code", code, ["code"], "https://cvv.provider.test");

export function embed(doc: CheckoutDocument, wrapper = false) {
  return `<iframe src="${doc.url}" width="${wrapper ? 1060 : 300}" height="${wrapper ? 160 : 55}"></iframe>`;
}
export function hosted(
  id: string,
  top: string,
  expected: Expected[],
  children: CheckoutDocument[],
  refuse = false,
): Checkout {
  return {
    id,
    documents: [{ url: shop, html: `<form>${top}</form>`, expected }, ...children],
    refuse: refuse ? "policy" : undefined,
  };
}
function split(id: string, security: CheckoutDocument, refuse = false) {
  return hosted(id, name + expiry + embed(pan) + embed(security), ["name", "expiry"], [pan, security], refuse);
}

// Reduced from the Stripe Payment Element and Adyen Components demo observations.
// The remaining examples model the structure of hosted fields, without loading a provider SDK.
const element = frame(
  "element",
  number +
    expiry +
    code +
    '<input autocomplete="billing email"><input autocomplete="billing tel"><input autocomplete="billing name">',
  ["number", "expiry", "code", null, null, null],
);
const mirror = frame(
  "number",
  number + '<input style="opacity:0" autocomplete="cc-name"><input style="opacity:0" autocomplete="cc-exp">',
  ["number", null, null],
);
const trio = [pan, date, cvv];
const fields = trio.map((doc) => embed(doc)).join("");
const wrapper = frame("wrapper", `<form>${fields}</form>`, []);
const month = frame("month", '<input autocomplete="cc-exp-month">', ["month"]);
const year = frame("year", '<input autocomplete="cc-exp-year">', ["year"]);
const otherYear = frame("year", year.html, year.expected, "https://expiry.provider.test");
const unrelated = frame("code", code, ["code"], "https://unrelated.test");
const differentPort = frame("code", code, ["code"], provider + ":8443");
const inferred = frame("code", '<input placeholder="CVV">', ["code"], "https://cvv.provider.test");

export const hostedCases: Checkout[] = [
  hosted("provider/stripe-element", embed(element, true), [], [element]),
  hosted("provider/adyen-hosted", embed(mirror) + embed(date) + embed(cvv), [], [mirror, date, cvv]),
  hosted("provider/braintree-hosted", trio.map((doc) => `<div>${embed(doc)}</div>`).join(""), [], trio),
  hosted("frames/merchant-name", name + fields, ["name"], trio),
  hosted("frames/nested", name + embed(wrapper, true), ["name"], [wrapper, ...trio]),
  hosted("frames/split-expiry", [pan, month, year, cvv].map((doc) => embed(doc)).join(""), [], [pan, month, year, cvv]),
  split("frames/sibling-code", sibling),
  split("policy/unrelated-code", unrelated, true),
  split("policy/port", differentPort, true),
  split("policy/unmarked-code", inferred, true),
  hosted(
    "policy/different-expiry-origins",
    embed(pan) + embed(month) + embed(otherYear),
    [],
    [pan, month, otherYear],
    true,
  ),
];
