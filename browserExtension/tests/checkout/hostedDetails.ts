import { code, expiry, name, number, shop, type Checkout, type Expected } from "./cases.ts";
import { embed, frame, hosted } from "./hosted.ts";

const merchant = new URL(shop).origin;
const pan = frame("number", number, ["number"]);

// Hold the number in a provider frame. Move just the accompanying detail
// between destinations, without changing its markup. Only the two columns
// below vary by detail. The merchant allowance is for the top document.
const details: [id: string, html: string, expected: Expected[], top: boolean, sibling: boolean][] = [
  ["code", code, ["code"], false, true],
  ["expiry", expiry, ["expiry"], true, true],
  ["name", name, ["name"], true, false],
  ["brand", '<input autocomplete="cc-type">', ["brand"], true, false],
  ["split", '<input autocomplete="cc-exp-month"><input autocomplete="cc-exp-year">', ["month", "year"], true, true],
  ["alias", '<input autocomplete="cc-cvc">', ["code"], false, false],
  ["provider", '<input data-fieldtype="encryptedExpiryDate">', ["expiry"], false, false],
  ["label", '<label>CVV<input type="password" maxlength="3"></label>', ["code"], false, false],
];

export const hostedDetails: Checkout[] = details.flatMap(([id, html, expected, top, sibling]) => {
  const path = "hosted-detail/" + id;
  const together = frame("details", html, expected);
  const related = frame("details", html, expected, "https://fields.provider.test");
  const independent = frame("details", html, expected, "https://other.test");
  const firstParty = frame("details", html, expected, merchant);
  return [
    hosted(path + "/provider", embed(pan) + embed(together, true), [], [pan, together]),
    hosted(path + "/merchant", html + embed(pan), expected, [pan], !top),
    hosted(path + "/sibling", embed(pan) + embed(related, true), [], [pan, related], !sibling),
    hosted(path + "/unrelated", embed(pan) + embed(independent, true), [], [pan, independent], true),
    hosted(path + "/merchant-frame", embed(pan) + embed(firstParty, true), [], [pan, firstParty], true),
    hosted(path + "/first-party", number + embed(firstParty, true), ["number"], [firstParty]),
  ];
});
