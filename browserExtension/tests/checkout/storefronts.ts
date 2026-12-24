import { amex, code, expiry, local, name, number, standard, type Checkout, type Expected } from "./cases.ts";

// Handwritten, synthetic checkouts. Keep the other steps' controls in DOM
// order so a complete card fill still fails if it touches another step.
function checkout(id: string, html: string, expected: Expected[], options?: Partial<Checkout>) {
  return local("storefront/" + id, html, expected, options);
}

const contact = '<input autocomplete="given-name"><input autocomplete="family-name"><input type="email">';
const address =
  '<input autocomplete="address-line1"><input autocomplete="address-level2"><input autocomplete="postal-code">';
const phone = '<input type="tel" autocomplete="tel">';
const sms = '<input type="tel" autocomplete="one-time-code" aria-label="Security code">';
const save = '<label><input type="checkbox">Save card</label>';
const dates = '<input name="expiryMonth" maxlength="2"><input name="expiryYear" maxlength="2">';
const payment = '<label>Card number<input type="tel"></label><input placeholder="MM/YY"><input placeholder="CVV">';

export const storefronts: Checkout[] = [
  checkout(
    "guest",
    `<form><fieldset>${contact}${address}</fieldset><fieldset><label>Name<input></label>${payment}${save}</fieldset></form>`,
    [null, null, null, null, null, null, "name", "number", "expiry", "code", null],
  ),
  checkout(
    "create-account",
    `<form><input type="email"><input autocomplete="new-password" type="password">
      <input type="password" name="confirmPassword">${name}${standard}${save}</form>`,
    [null, null, null, "name", "number", "expiry", "code", null],
  ),
  checkout(
    "business-invoice",
    `<form><input autocomplete="organization"><input name="taxNumber"><input name="purchaseOrderNumber">
     <label>Name on company card<input autocomplete="cc-name"></label>${payment}<input name="costCenter"></form>`,
    [null, null, null, "name", "number", "expiry", "code", null],
  ),
  checkout(
    "donation",
    `<form><input type="number" name="amount"><input type="radio" name="recurrence"><input name="donorName">
     <label>Name as embossed on card<input></label>${number}${dates}${code}<input name="dedication"></form>`,
    [null, null, null, "name", "number", "month", ["year", "31"], "code", null],
  ),
  checkout(
    "subscription",
    `<form><label>Start date<input placeholder="MM/YYYY"></label><input name="promoCode">
     <input name="cardNumber"><label>Valid through<input placeholder="MM/YYYY"></label>${code}${save}</form>`,
    [null, null, "number", ["expiry", "03/2031"], "code", null],
  ),
  checkout(
    "mobile-top-up",
    `<form>${phone}<input aria-label="Confirm mobile number" type="tel"><input name="amount">
      <input name="cardNum" inputmode="numeric"><input placeholder="MM/YY">${code}${sms}</form>`,
    [null, null, null, "number", "expiry", "code", null],
  ),
  checkout(
    "utility-bill",
    `<form><input name="accountNumber" maxlength="16"><input name="meterNumber"><input name="statementMonth">
      <input aria-label="Payment card number"><input type="month" autocomplete="cc-exp">${code}</form>`,
    [null, null, null, "number", ["expiry", "2031-03"], "code"],
  ),
  checkout(
    "delivery",
    `<form>${address}<label>Delivery month<input placeholder="MM/YY"></label><input name="gateCode" maxlength="4">
      <input name="ccHolder" autocomplete="cc-name">${payment}</form>`,
    [null, null, null, null, null, "name", "number", "expiry", "code"],
  ),
  checkout(
    "hotel",
    `<form><input name="guestName"><input type="date" name="arrival"><input type="date" name="departure">
     <input aria-label="Membership card number"><input name="cardHolder">${number}${dates}${save}</form>`,
    [null, null, null, null, "name", "number", "month", ["year", "31"], null],
  ),
  checkout(
    "flight",
    `<form><fieldset>${contact}<input autocomplete="bday"><input name="passportNumber">
      <input type="date" aria-label="Passport expiration date"></fieldset>
      <fieldset>${number}<input name="cvv2"><input name="cardName">${expiry}</fieldset></form>`,
    [null, null, null, null, null, null, "number", "code", "name", "expiry"],
  ),
  checkout(
    "train",
    `<form><label>Railcard number<input name="discount" autocomplete="off"></label>
      <input name="passengerName"><input name="ticketReference"></form>
      <form>${name}${standard}<input autocomplete="billing postal-code"></form>`,
    [null, null, null, "name", "number", "expiry", "code", null],
  ),
  checkout(
    "rental",
    `<form><input name="licenceNumber"><input placeholder="Expiration date"><input autocomplete="bday"></form>
      <form><label>Card owner<input></label>${payment}</form>`,
    [null, null, null, "name", "number", "expiry", "code"],
  ),
  checkout(
    "event-tickets",
    `<form><input name="quantity" type="number"><input name="attendee"><input placeholder="Name on ticket">
      ${number}<input placeholder="Name as shown on your card">${code}${expiry}<input type="checkbox"></form>`,
    [null, null, null, "number", "name", "code", "expiry", null],
  ),
  checkout(
    "gift-order",
    `<form><input name="recipientName"><input autocomplete="shipping name"><input name="giftMessage">
      <input autocomplete="billing name"><input autocomplete="billing cc-name">${payment}</form>`,
    [null, null, null, null, "name", "number", "expiry", "code"],
  ),
  checkout(
    "gift-balance",
    `<form><label>Gift card number<input name="cardNumber"></label><input name="giftCardPin" type="password">
     <button type="button">Apply</button>${number}${expiry}<input aria-label="Card security code"></form>`,
    [null, null, "number", "expiry", "code"],
  ),
  checkout(
    "reward-points",
    `<form><input name="loyaltyCardNumber"><input name="loyaltyCardExpiry" placeholder="MM/YY">
      <input name="rewardPoints" type="number"><input id="paymentCardNumber">${dates}${code}</form>`,
    [null, null, null, "number", "month", ["year", "31"], "code"],
  ),
  checkout(
    "bank-or-card",
    `<form><input type="radio" name="method"><input name="routingNumber"><input name="bankAccountNumber">
     <input type="radio" name="method" checked>${payment}<input type="hidden" name="methodToken"></form>`,
    [null, null, null, null, "number", "expiry", "code", null],
  ),
  checkout(
    "installments",
    `<form>${number}${expiry}${code}<select name="installments"><option>1</option><option>3</option></select>
      <input autocomplete="bday-month" placeholder="MM"><input autocomplete="bday-year" placeholder="YYYY"></form>`,
    ["number", "expiry", "code", null, null, null],
  ),
  checkout(
    "sms-before-payment",
    `<form>${phone}${sms}<button type="button">Verify</button>
     <input aria-label="Credit card number"><input placeholder="MM / YY"><input placeholder="Security code"></form>`,
    [null, null, "number", "expiry", "code"],
  ),
  checkout(
    "saved-or-new",
    `<form><input type="radio" name="method"><input autocomplete="cc-number" readonly value="•••• 1111">${code}</form>
      <form><input type="radio" name="method" checked>${name}${payment}</form>`,
    [null, null, null, null, "name", "number", "expiry", "code"],
  ),
  checkout(
    "change-card",
    `<form><input type="hidden" autocomplete="cc-number" value="old"><input type="hidden" name="expiry">
      ${payment}<input name="cardHolder" value="Existing holder">${save}</form>`,
    [null, null, "number", "expiry", "code", null, null],
  ),
  checkout(
    "express-or-manual",
    `<form><input type="email"><input autocomplete="one-time-code"></form>
     <div role="form">${name}<input placeholder="Card #">${expiry}<input placeholder="CVC2"></div>`,
    [null, null, "name", "number", "expiry", "code"],
  ),
  checkout(
    "split-billing",
    `<form><div role="group"><label>Name<input></label>${address}</div>
     <div role="group"><label>Name<input></label>${standard}</div></form>`,
    [null, null, null, null, "name", "number", "expiry", "code"],
  ),
  checkout(
    "separate-steps",
    `<form id="order"><input autocomplete="email">${address}</form>
     <form id="pay">${number}</form><input form="pay" name="expDate" placeholder="MM/YY">
     <input form="order" name="orderCode"><input form="pay" name="cvc">`,
    [null, null, null, null, "number", "expiry", null, "code"],
  ),
  checkout(
    "billing-section",
    `<form><input autocomplete="section-contact billing name">
      <input autocomplete="SECTION-PAY BILLING CC-NAME"><input autocomplete="section-pay billing cc-number">
      <input autocomplete="section-pay cc-exp" placeholder="MM/YY"><input autocomplete="section-pay cc-csc">
      <input autocomplete="section-contact cc-csc"></form>`,
    [null, "name", "number", "expiry", "code", null],
  ),
  checkout(
    "debit-with-issue-date",
    `<form><input name="debitCardNumber"><input name="issueNumber" maxlength="2">
      <label>Valid from<input placeholder="MM / YY"></label><label>Valid thru<input placeholder="MM / YY"></label>${code}</form>`,
    ["number", null, null, "expiry", "code"],
  ),
  checkout(
    "four-digit-code",
    `<form><input name="cardNumber" maxlength="15"><input name="cardExpiry" maxlength="5">
      <label>Card identification number<input maxlength="4" placeholder="0000"></label></form>`,
    ["number", "expiry", "code"],
    { card: { ...amex, code: "0007" } },
  ),
  checkout(
    "long-number",
    `<form><input type="tel" maxlength="19" autocomplete="cc-number"><input name="issuer">
      <input placeholder="MM/YYYY"><input name="cvv" maxlength="3"></form>`,
    ["number", null, ["expiry", "03/2031"], "code"],
    { card: { number: "4000000000000000006" } },
  ),
  checkout(
    "short-number",
    `<form><input aria-label="Credit card number" maxlength="13">${dates}<input name="csc" autocomplete="cc-csc"></form>`,
    ["number", "month", ["year", "31"], "code"],
    { card: { number: "4222222222222" } },
  ),
  checkout(
    "masked-number",
    `<form><input type="password" aria-label="Card number"><input type="tel" placeholder="MM/YY">
     <input type="password" aria-label="CVV"><input type="password" autocomplete="current-password"></form>`,
    ["number", "expiry", "code", null],
  ),
  checkout(
    "native-controls",
    `<form><input type="number" name="cardNumber"><input type="month" name="cardExpiry">
     <input type="tel" name="cardSecurityCode" pattern="[0-9]+"></form>`,
    ["number", ["expiry", "2031-03"], "code"],
  ),
  checkout(
    "preselected-month",
    `<form>${number}<select name="expMonth"><option value="">MM</option><option selected>07</option><option>03</option></select>
      <select name="expYear"><option value="">YY</option><option value="31">2031</option></select>${code}</form>`,
    ["number", null, ["year", "31"], "code"],
  ),
  checkout(
    "preselected-year",
    `<form>${number}<select name="expYear"><option>2035</option><option>2031</option></select>
     <select name="expMonth"><option value="">Month</option><option value="spring">Mar.</option></select>${code}</form>`,
    ["number", null, ["month", "spring"], "code"],
  ),
  checkout(
    "brand-before-number",
    `<form><select name="cardType"><option value="">Network</option>
      <optgroup label="Credit"><option value="V">Visa</option><option value="M">Mastercard</option></optgroup>
      </select>${number}${dates}<input name="card_security_code"></form>`,
    [["brand", "V"], "number", "month", ["year", "31"], "code"],
  ),
  checkout(
    "name-in-local-script",
    `<form lang="ja"><label>カード名義人<input></label><input aria-label="カード番号">
     <input aria-label="有効期限" placeholder="MM/YY"><input placeholder="セキュリティコード"></form>`,
    ["name", "number", "expiry", "code"],
    { card: { name: "山田 太郎" } },
  ),
  checkout(
    "single-name",
    `<form><input name="billingName"><input placeholder="Cardholder name">${number}${expiry}${code}</form>`,
    [null, "name", "number", "expiry", "code"],
    { card: { name: "Sasha" } },
  ),
  checkout(
    "card-and-pin",
    `<form>${payment}<input name="pin" type="password" maxlength="4"><input name="confirmPin" type="password"></form>`,
    ["number", "expiry", "code", null, null],
  ),
  checkout(
    "retained-cvv",
    `<form>${number}<input type="password" autocomplete="cc-csc" value="999">${expiry}${save}</form>`,
    ["number", null, "expiry", null],
  ),
  checkout(
    "duplicate-address",
    `<form><input autocomplete="shipping given-name" name="ccFirstName"><input autocomplete="shipping family-name" name="ccLastName">
     <input autocomplete="billing given-name" name="cardFirstName"><input autocomplete="billing family-name" name="cardLastName">
     ${name}${standard}</form>`,
    [null, null, null, null, "name", "number", "expiry", "code"],
  ),
  checkout(
    "saved-card-confirmation",
    `<form><select name="savedCard"><option>Card ending 0000</option></select>${code}${sms}</form>`,
    [null, null, null],
    { refuse: "negative" },
  ),
  checkout(
    "expiry-renewal",
    `<form><input type="hidden" name="paymentMethod"><input autocomplete="cc-name" value="Cardholder">${dates}${code}</form>`,
    [null, null, null, null, null],
    { refuse: "negative" },
  ),
  checkout(
    "installment-application",
    `<form>${contact}<input aria-label="ID card number" maxlength="16"><input placeholder="Expiration date">${sms}</form>`,
    [null, null, null, null, null, null],
    { refuse: "negative" },
  ),
  checkout(
    "wire-transfer",
    `<form><input name="accountHolder"><input name="iban"><input name="bic">
     <input name="reference" maxlength="16"><input name="transferDate" type="date">${sms}</form>`,
    [null, null, null, null, null, null],
    { refuse: "negative" },
  ),
  checkout(
    "track-order",
    `<form><input name="orderNumber" maxlength="16"><input name="cardPostalCode" autocomplete="postal-code">
      <input name="email" type="email"><input type="password" autocomplete="one-time-code"></form>`,
    [null, null, null, null],
    { refuse: "negative" },
  ),
  checkout(
    "unselected-method",
    `<form><input type="radio" name="method"><div style="display:none">${standard}</div>
      <input type="radio" name="method" checked><input autocomplete="email"></form>`,
    [null, null, null, null, null, null],
    { refuse: "negative" },
  ),
];
