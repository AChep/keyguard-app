// Held out of routine runs and rule development. Use only to measure generalization.
import { code, expiry, local, name, negative, number, type Checkout } from "./cases.ts";
import { language, mixed, scripted } from "./expansion.ts";
import { embed, frame, hosted } from "./hosted.ts";
import { fields } from "./providers.ts";
import { archivedNegatives, archivedPayments, translatedCases } from "./validationArchive.ts";
import { commerceCases } from "./validationCommerce.ts";
import { embeddedCases, inactiveCases } from "./validationEmbeds.ts";
import { fathomDe } from "./validationFathomDe.ts";
import { fathomEn } from "./validationFathomEn.ts";
import { fathomFr } from "./validationFathomFr.ts";
import { firefoxCrawl, firefoxTesting, firefoxTraining } from "./validationFirefox.ts";
import { firefoxFrames } from "./validationFirefoxFrames.ts";
import { firefoxNegatives } from "./validationFirefoxNegatives.ts";
import { gatewayCases } from "./validationGateways.ts";
import { integrationCases } from "./validationProviders.ts";
import { additionalNegatives, additionalStores, storeCases, storeNegatives } from "./validationStores.ts";
import { templateCases } from "./validationTemplates.ts";

const secureNumber = frame("payment-number", '<input type="tel" autocomplete="cc-number" inputmode="numeric">', [
  "number",
]);
const secureCode = frame("verify", '<input autocomplete="cc-csc" maxlength="4" aria-label="Card verification">', [
  "code",
]);
const separate = frame("date", '<input autocomplete="cc-exp" maxlength="5">', ["expiry"]);
const bundle = frame(
  "card",
  '<input placeholder="Card number"><input autocomplete="cc-exp" placeholder="MM / YYYY"><input placeholder="CVC">',
  ["number", ["expiry", "03/2031"], "code"],
);
const renew = frame("renew", number, [null]);
const secondary = frame(
  "secondary",
  "<form>" + embed(secureNumber) + embed(separate) + embed(secureCode) + "</form>",
  [],
  "https://shop.test",
);

const original: Checkout[] = [
  // https://developer.authorize.net/api/reference/features/acceptjs.html
  local(
    "validation/accept-js",
    '<form><input id="cardNumber"><input id="month" placeholder="MM"><input id="year" placeholder="YY"><input id="cardCode" placeholder="CVV"></form>',
    ["number", "month", ["year", "31"], "code"],
  ),
  fields(
    "validation/microform",
    [secureNumber, secureCode],
    name + '<input autocomplete="cc-exp-month"><input autocomplete="cc-exp-year" maxlength="2">',
    ["name", "month", ["year", "31"]],
  ),
  // https://docs.recurly.com/recurly-subscriptions/docs/elements
  fields(
    "validation/recurly-individual",
    [
      secureNumber,
      frame("mm", '<input autocomplete="cc-exp-month">', ["month"]),
      frame("yy", '<input autocomplete="cc-exp-year" maxlength="2">', [["year", "31"]]),
      secureCode,
    ],
    '<input data-recurly="name">',
    ["name"],
  ),
  hosted(
    "validation/embedded-card",
    '<input autocomplete="billing email">' + embed(bundle, true) + '<input autocomplete="billing postal-code">',
    [null, null],
    [bundle],
  ),

  scripted(
    "validation/late-options",
    '<input autocomplete="cc-number" oninput="queueMicrotask(()=>document.querySelector(\'select\').add(new Option(\'03 - March\',\'M03\')))"><select autocomplete="cc-exp-month"><option value="">Month</option></select><input autocomplete="cc-exp-year">',
    ["number", ["month", "M03"], "year"],
  ),
  scripted(
    "validation/unlock",
    '<input autocomplete="cc-number" readonly onfocus="queueMicrotask(()=>this.readOnly=false)">' + expiry + code,
    ["number", "expiry", "code"],
  ),
  local(
    "validation/replaced-input",
    '<input autocomplete="cc-number" onfocus="this.replaceWith(this.cloneNode())">',
    [null],
    { browserOnly: true, stale: true },
  ),

  negative(
    "validation-travel",
    '<input aria-label="Frequent flyer number" maxlength="16"><input placeholder="Expiry date"><input aria-label="Verification code">',
    3,
  ),
  negative(
    "validation-deposit",
    '<input name="sortCode"><input aria-label="Account no." inputmode="numeric"><input name="confirm" aria-label="Re-enter account number">',
    3,
  ),
  mixed(
    "validation-reference",
    '<input autocomplete="off" aria-label="Invoice number"><input name="taxId" inputmode="numeric">',
    2,
  ),
  mixed("validation-otp", '<label>Bank verification<input autocomplete="one-time-code" maxlength="6"></label>'),

  language("fr-CA", "Numéro de la carte", "MM/AA", "03/31", "CVC"),
  language("sv", "Kortnummer", "MM/ÅÅ", "03/31", "CVC"),
  language("pt-BR", "Número do cartão de crédito", "MM/AA", "03/31", "Código de segurança"),

  hosted(
    "validation/nested-merchant",
    "<fieldset>" + embed(secondary, true) + "</fieldset>",
    [],
    [secondary, secureNumber, separate, secureCode],
  ),
  hosted(
    "validation/hidden-renewal",
    embed(secureNumber) + embed(separate) + '<div style="display:none">' + embed(renew) + "</div>" + embed(secureCode),
    [],
    [secureNumber, separate, renew, secureCode],
  ),

  local(
    "validation/text-month",
    number +
      '<select autocomplete="cc-exp-month"><option value="">Select</option><option value="03">Mars</option></select><input autocomplete="cc-exp-year" maxlength="2">',
    ["number", "month", ["year", "31"]],
  ),
  scripted(
    "validation/brand-mask",
    '<input autocomplete="cc-number" oninput="if(this.value.startsWith(4))this.value=this.value.match(/.{1,4}/g).join(\'-\')">' +
      expiry +
      code,
    [["number", "4242-4242-4242-4242"], "expiry", "code"],
  ),

  local(
    "validation/described-field",
    '<label for="first">Credit card number</label><input id="first" aria-describedby="instruction"><small id="instruction">Use digits only</small>' +
      expiry +
      code,
    ["number", "expiry", "code"],
  ),
  scripted(
    "validation/shadow-labels",
    `<section></section><script>
    document.querySelector("section").attachShadow({mode:"open"}).innerHTML='<div role="form"><span id="pan">Card number</span><input aria-labelledby="pan"><input placeholder="MM/YY"><input placeholder="CVC"></div>';
    </script>`,
    ["number", "expiry", "code"],
  ),
];

// Keep the original sample intact for longitudinal comparisons. Never mix
// translated versions of a single form into the archive's checkout score.
export const validationGroups = {
  original,
  checkouts: archivedPayments,
  translations: translatedCases,
  integrations: integrationCases,
  negatives: archivedNegatives,
  stores: storeCases,
  templates: templateCases,
  storeNegatives,
  additionalStores,
  additionalNegatives,
  commerce: commerceCases,
  gateways: gatewayCases,
  embedded: embeddedCases,
  inactive: inactiveCases,
  firefoxCrawl,
  firefoxTesting,
  firefoxTraining,
  firefoxFrames,
  firefoxNegatives,
  fathomEn,
  fathomDe,
  fathomFr,
};
export const validationCases = Object.values(validationGroups).flat();
