import { local, type Checkout } from "./cases.ts";

// Firefox merchant archive. Preserve the collapsed panel, the table cells
// without associated labels and the absence of any payment method on step one.
// https://github.com/mozilla-firefox/firefox/tree/021c73e978c5625016009da3207b27551749d4ac/browser/extensions/formautofill/test/fixtures/third_party
const firefox: Checkout[] = [
  // Lush/index.html. Geometry matters because the gift controls are in a zero-height panel.
  local(
    "sites/lush",
    `<form id="pageform">
       <div id="pmmdetails-givex" style="height:0;overflow:hidden">
         <input name="givex.cardHolderName" maxlength="30"><input name="givex.cardNumber" maxlength="22">
         <input type="checkbox" name="givex.partialPayments">
       </div>
       <div id="pmmdetails-card" style="overflow:hidden;height:475px"><table>
         <tr><td>Card Number</td><td><input name="card.cardNumber" autocomplete="cc-number" maxlength="23"></td></tr>
         <tr><td>Card Holder Name</td><td><input name="card.cardHolderName" maxlength="30"></td></tr>
         <tr><td>Card Expiry Date</td><td>
           <select name="card.expiryMonth"><option value=""></option><option>03</option></select> /
           <select name="card.expiryYear"><option value=""></option><option>2031</option></select>
         </td></tr>
         <tr><td>CVC/CVV/CID</td><td><input name="card.cvcCode" maxlength="3"></td></tr>
       </table></div>
     </form>`,
    [null, null, null, "number", "name", "month", "year", "code"],
    { browserOnly: true },
  ),
  // BestBuy/Checkout_Payment.html actually contains only fulfillment and contact details.
  local(
    "sites/best-buy-fulfillment",
    `<form><label>First Name<input name="firstName" id="fulfillment.fulfillmentGroups.0.fulfillment.address.firstName"></label>
     <label>Last Name<input name="lastName" id="fulfillment.fulfillmentGroups.0.fulfillment.address.lastName"></label>
     <label>ZIP Code<input type="tel" name="zipcode" maxlength="5"></label>
     <label>Save this as my billing address<input type="checkbox" id="save-for-billing-address-0"></label>
     <input name="emailAddress" id="user.emailAddress"><input type="tel" name="phone" id="user.phone" maxlength="12"></form>`,
    [null, null, null, null, null, null],
    { refuse: "negative" },
  ),
];

// Both redemption forms originally produced card fill proposals. Keep these
// regressions in development, separate from the remaining Firefox samples.
// https://github.com/Firefox-AI/form-autofill/tree/e80f290ac4136a52ce576692ad017bfa35bc32a3/data
const giftCards: Checkout[] = [
  // testing/QA_DK_www.bilka.dk.html
  local(
    "sites/bilka-gift-card",
    `<div class="giftcard-payment-drawer">Betal med gavekort<form class="v-form giftcard-form">
       <div>Kortnummer<input name="card-number" inputmode="numeric" maxlength="10"></div>
       <div>CVC<input name="cvc" inputmode="numeric" maxlength="3"></div>
     </form></div>`,
    [null, null],
    { refuse: "negative" },
  ),
  // training/QA_DK_salling.dk.html
  local(
    "sites/salling-gift-card",
    `<div class="checkout-header__giftcard-form">Tilføj et gavekort<form>
       <label>* Gavekortnr.<input type="number" name="cardNumber" inputmode="numeric"></label>
       <label>* CVC<input name="cardCode" inputmode="numeric" maxlength="3"></label>
     </form></div>`,
    [null, null],
    { refuse: "negative" },
  ),
];

export const siteFixtures: Checkout[] = [...firefox, ...giftCards];
