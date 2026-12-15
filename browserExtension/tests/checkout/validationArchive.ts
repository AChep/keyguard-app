import { local, type Checkout, type Expected } from "./cases.ts";

// Numeric IDs refer to the HTML and expected field types in Chromium's heuristics archive.
// https://chromium.googlesource.com/chromium/src/+/7fde05bc399179ac589b6369960ac6f67271b564/components/test/data/autofill/heuristics/
// Reduce the forms to relevant fields and nearby distractors. Normalize label wiring,
// replace option lists with synthetic ranges and discard values and page scripts.
type Control = [html: string, expected: Expected];

function control(html: string, label: string, expected: Expected): Control {
  return [label ? `<label>${label}${html}</label>` : html, expected];
}

function input(expected: Expected, name: string, label = "", attributes = ""): Control {
  const key = name ? ` name="${name}"` : "";
  return control(`<input${key} ${attributes}>`, label, expected);
}

function select(expected: Expected, name: string, label: string, first: number, count: number): Control {
  const options = Array.from({ length: count }, (_, i) => `<option>${String(first + i).padStart(2, "0")}</option>`);
  return control(`<select name="${name}"><option value="">--</option>${options.join("")}</select>`, label, expected);
}

function dates(month: string, year: string, label = "", yearLabel = label): Control[] {
  return [select("month", month, label, 1, 12), select("year", year, yearLabel, 2029, 7)];
}

function archived(source: string, ...controls: Control[]): Checkout {
  const html = controls.map(([html]) => html).join("");
  const expected = controls.map(([, role]) => role);
  return local(
    "archive/" + source,
    `<form>${html}</form>`,
    expected,
    expected.every((role) => role === null) ? { refuse: "negative" } : {},
  );
}

// One layout family translated in the source corpus. Keep separate from merchant results.
function translated(id: string, holder: string, number: string, month: string, year = month, type = "text") {
  return archived(
    id,
    input("name", "c1", holder),
    input("number", "c2", number),
    input("month", "c3", month, `type="${type}"`),
    input("year", "c4", year, `type="${type}"`),
  );
}

export const translatedCases = [
  translated("000-de", "Karteninhaber", "Kartennummer", "gültig bis monat", "gültig bis jahr"),
  translated("002-en", "Name on card", "Card Number", "Expiration Month", "Expiration Year"),
  translated(
    "003-es",
    "Nombre de Tarjeta",
    "Número de Tarjeta",
    "Fecha de Expiración",
    "Fecha de Expiración",
    "search",
  ),
  translated("004-fr", "Nom complet du détenteur de la carte", "Numéro", "Date d'expiration"),
  translated("005-it", "Nome titolare carta", "Numero carta di credito", "Data di scadenza"),
  translated("006-ja", "名前（フルネーム）", "カード番号", "有効期限"),
  translated("008-pt", "Nome do cartão", "Número do cartão", "Data de validade"),
  translated("009-ru", "Имя владельца карты", "Номер кредитной карты", "Срок действия карты"),
  translated("010-zh-Hans", "持卡人姓名", "信用卡号码", "月", "年"),
  translated("011-zh-Hant", "持卡人姓名", "信用卡卡號", "月", "年"),
  translated("174-id", "Nama di kartu", "Nomor Kartu", "Masa Berlaku"),
];

export const archivedPayments = [
  archived(
    "018-ae",
    input("number", "ccNumber", "Card Number", 'maxlength="16"'),
    ...dates("expMonth", "expYear", "Expiration"),
    input("code", "ccSecCode", "Security Code", 'maxlength="4"'),
    input(null, "birthMonthBMLField", "Birthday"),
    input(null, "birthYearBMLField"),
  ),
  archived(
    "020-cafepress",
    input("number", "txtCCAccount", "Credit Card No.", 'maxlength="16"'),
    ...dates("ccExp$MonthDrop", "ccExp$YearDrop", "Expiration Date"),
  ),
  archived(
    "025-hsn",
    input("number", "Body$CCNumber", "Card Number"),
    ...dates("Body$CCExpirationDateMonth", "Body$CCExpirationDateYear", "Expiration Date"),
    input("name", "Body$CCNameOnCard", "Name on Card"),
    input(null, "Body$NewPassword", "", 'type="password"'),
  ),
  archived(
    "034-overstock",
    input("number", "CC_number", "Credit Card #", 'maxlength="20"'),
    ...dates("exp_month", "exp_year", "Expiration Date"),
    input(null, "GiftCardNumber0"),
    input(null, "PINNumber0"),
  ),
  archived(
    "040-urbanoutfitters",
    input("number", "payment_acctnum", "Card Number (no spaces or dashes)", 'maxlength="16"'),
    ...dates("expmonth", "expyear"),
    input("code", "payment_cidnew", "CID / Security Code", 'maxlength="3"'),
    input(null, "giftCardNumberFromBalance"),
    input(null, "giftCardPIN"),
  ),
  archived(
    "078-bug40687",
    input("number", "payment[cc_number]", "Credit Card Number", 'maxlength="19"'),
    input("month", "payment[cc_expmo]", "Expiration Month", 'maxlength="2"'),
    input("year", "payment[cc_expyr]", "Expiration Year", 'maxlength="4"'),
    input("code", "payment[sigpanel]", "CVV2/Panel Code", 'maxlength="4"'),
  ),
  archived(
    "081-bug64569",
    input("name", "ccFullName", "(as it appears on the card)"),
    input("number", "ccNumber", "(no dashes or spaces)"),
    ...dates("ccExpMonth", "ccExpYear", "Expiration date", ""),
    input("code", "ccSecurity", "Security code", 'maxlength="4"'),
    input(null, "addrFirstName"),
    input(null, "addrLastName"),
  ),
  archived(
    "083-bug87517",
    input(null, "dnrfirst", "Name"),
    input(null, "dnrlast", "Last name"),
    input(null, "amt", "Amount"),
    input("number", "ccard", "Credit Card Number"),
    input("code", "csc", "CSC Number"),
    ...dates("ExpMon", "ExpYear", "Month", "Year"),
  ),
  archived(
    "084-bug93595",
    input("number", "cc_number"),
    input("name", "cc_name"),
    input("expiry", "cc_exp", "Expiration date (MM/YY)"),
    input("code", "cc_cvv2", "CVV2 / Security Code"),
    input(null, "age"),
  ),
  archived(
    "085-bug98152",
    input("number", "CCForm.cardNumber", "Card number"),
    ...dates("CCForm.expirationMonth", "CCForm.expirationYear"),
    input("name", "CCForm.name", "Name as it appears on card"),
    input("code", "CCForm.cid"),
  ),
  archived(
    "092-alaskaair",
    input("number", "CreditCardInformation.BillingCreditCardEntry.CardNumber", "Card Number"),
    ...dates(
      "CreditCardInformation.BillingCreditCardEntry.ExpirationMonths_Selected",
      "CreditCardInformation.BillingCreditCardEntry.ExpirationYears_Selected",
      "Expiration",
    ),
    input("name", "CreditCardInformation.BillingCreditCardEntry.CardPersonName", "Name on Card"),
  ),
  archived(
    "101-bestbuy-mobile",
    input("number", "cardNumber", "Card Number", 'type="tel" maxlength="17"'),
    ...dates("expirery-month", "expirery-year"),
    input("code", "securityCode", "Security Code", 'type="tel"'),
    input(null, "TxtRzMembershipId", "Member ID"),
  ),
  archived(
    "106-amazon-mobile",
    input("name", "name", "Name on card"),
    input("number", "addCreditCardNumber", "", 'type="tel" placeholder="Card number"'),
    ...dates("month", "year", "Expiration date"),
    input(null, "GateCode", "Security Access Code"),
  ),
  archived(
    "107-apple-mobile",
    input(null, "payment-credit-user-address-firstName"),
    input(null, "payment-credit-user-address-lastName"),
    input("number", "payment-credit-method-cc0-cardNumber", "Card Number"),
    input("code", "", "Card code", 'id="payment-credit-method-cc0-security-code" maxlength="4"'),
    ...dates(
      "payment-credit-method-cc0-expirationMonth",
      "payment-credit-method-cc0-expirationYear",
      "Credit card expiration month",
      "Credit card expiration year",
    ),
  ),
  archived(
    "110-harryanddavid",
    input(null, "GiftCardNumber"),
    input(null, "GiftCardPin"),
    input("number", "clearTextAccount", "Card Number"),
    ...dates("expire_month", "expire_year", "Expiration Date"),
  ),
  archived(
    "114-wayfair",
    input("number", "credit_card[card_number]", "Card number"),
    ...dates("credit_card[expiration_month]", "credit_card[expiration_year]", "Expiration Month", "Expiration Year"),
    input("code", "credit_card[security_code]", "What is this?"),
    input("name", "credit_card[card_holder_name]", "Name on card"),
    input(null, "GiftPromo", "Enter a gift card number"),
  ),
  archived(
    "116-walgreens",
    input("number", "addcardnumber", "Card Number", 'type="tel"'),
    ...dates("addmonth", "addyear"),
    input(null, "addfirstName"),
    input(null, "addlastName"),
  ),
  archived(
    "127-bug463986",
    input("number", "cardNumber", "Card Number"),
    input("name", "ccHolder", "Card holder"),
    ...dates("accountExpiryMonth", "accountExpiryYear"),
    input("code", "accountVerification", "Verification Number", 'maxlength="4"'),
  ),
  archived(
    "128-bug464002",
    input("name", "paymentMethodForm.newCreditCardCustomerName", "Name on card"),
    input("number", "paymentMethodForm.cardNumber", "Card number", 'maxlength="19"'),
    input("code", "paymentMethodForm.cardVerificationNumber", "Security code"),
    ...dates("paymentMethodForm.expirationMonth", "paymentMethodForm.expirationYear"),
    input(null, "zip", "Card billing ZIP Code"),
    input(null, "custCode", "Customer code"),
  ),
  archived(
    "134-bug471748",
    input("number", "cardnum", "Card #", 'maxlength="19"'),
    input("expiry", "expdate", "Expire Date", 'maxlength="5"'),
    input("code", "cvv2", "CCV2", 'maxlength="4"'),
  ),
  archived(
    "136-bug497850",
    input("number", "ipcPayment$txtCcNumber", "Card number"),
    input("name", "ipcPayment$txtCcHolder", "Card holder name"),
    ...dates("ipcPayment$ddlCcExpiryMonth", "ipcPayment$ddlCcExpiryYear"),
    input("code", "ipcPayment$txtCcCvc", "Verification Code (CVC)"),
  ),
  archived(
    "141-keurig",
    input(["name", "Ada"], "card_firstNameOnCard", "First Name"),
    input(["name", "Lovelace"], "card_lastNameOnCard", "Last Name"),
    input("number", "card_accountNumber", "Card Number"),
    ...dates("card_expirationMonth", "card_expirationYear"),
    input("code", "card_cvNumber", "Security Code"),
  ),
  archived(
    "142-netaporter",
    input("number", "cardNumber", "Card Number", 'type="tel"'),
    input("name", "cardHoldersName", "Name on card"),
    input("code", "cVSNumber", "Security Number", 'type="tel" maxlength="4"'),
    ...dates("expiryMonth", "expiryYear"),
  ),
  archived(
    "143-efollet",
    input("name", "CCHolderName_CC", "Name on Card"),
    input("number", "cardNumber_CC", "Account Number"),
    ...dates("cardExpiryMonth_CC", "cardExpiryYear_CC"),
    input("code", "cardPin_CC", "Card Security Code"),
  ),
  archived(
    "144-jcp-mobile",
    input("number", "card-number-guest", "", 'placeholder="enter cc number" type="tel"'),
    ...dates("month-guest", "year-guest"),
    input("code", "c-v-v-guest", "", 'placeholder="C V V" type="tel"'),
    input(null, "first-name-guest"),
    input(null, "last-name-guest"),
  ),
  archived(
    "148-dickblick",
    input("number", "CreditCardNumber", "", 'maxlength="19"'),
    input("name", "CreditCardHolderName"),
    ...dates("CreditCardMonth", "CreditCardYear"),
    input("code", "CreditCardSecurityValue", "Card Security Value", 'maxlength="4"'),
    input(null, "BillingAddressCompanyName"),
  ),
  archived(
    "157-opentable",
    input("name", "creditCardName", "", 'autocomplete="cc-name"'),
    input("number", "creditCardNumber", "", 'autocomplete="cc-number"'),
    input("expiry", "creditCardExpiry", "", 'autocomplete="cc-exp" placeholder="MM / YY"'),
    input("code", "creditCardCode", "CVC", 'autocomplete="cc-csc"'),
  ),
  archived(
    "160-birthday",
    input(null, "name"),
    select(null, "day", "DOB", 1, 31),
    select(null, "month", "", 1, 12),
    select(null, "year", "DOB", 1970, 40),
    input("name", "ccholder", "Credit card holder"),
    input("number", "credit-card-number", "Credit card number"),
    input("month", "expiration_month", "Credit card expiration"),
    input("year", "expiration_year"),
  ),
  archived(
    "163-hotels",
    input(null, "giftCardNumber", "", 'type="tel"'),
    input(null, "giftCardPinCode", "", 'type="tel"'),
    input(null, "paymentAmount"),
    input(["name", "Ada"], "billingFirstName", "", 'autocomplete="cc-given-name"'),
    input(["name", "Lovelace"], "billingLastName", "", 'autocomplete="cc-family-name"'),
    input("number", "payments.submittedPayments[0].cardNumber", "", 'autocomplete="cc-number"'),
    input("month", "expiry-month", "", 'autocomplete="cc-exp-month" placeholder="MM"'),
    input(["year", "31"], "expiry-year", "", 'autocomplete="cc-exp-year" maxlength="2" placeholder="YY"'),
    input("code", "securityCode", "", 'autocomplete="cc-csc"'),
    input(null, "nickName"),
  ),
  archived(
    "176-shopee",
    input("name", "", "", 'placeholder="Nama Tertera di Kartu"'),
    input("number", "", "", 'placeholder="No. Kartu Kredit" maxlength="19"'),
    input("expiry", "", "", 'placeholder="MM/YY" maxlength="5"'),
    input("code", "", "", 'placeholder="000" maxlength="4"'),
    input(null, "", "", 'placeholder="Alamat Tagihan"'),
    input(null, "", "", 'placeholder="Kode Pos"'),
  ),
];

export const archivedNegatives = [
  archived("007-ko", input(null, "not_ln2", "성명"), input(null, "zc2", "우편 번호"), input(null, "ph", "전화 번호")),
  archived(
    "017-advanceautoparts",
    input(null, "zipCode"),
    input(null, "logonId"),
    input(null, "logonPassword", "", 'type="password"'),
    input(null, "billFirstName"),
    input(null, "billLastName"),
  ),
  archived(
    "026-ikea",
    input(null, "FirstName"),
    input(null, "lastName"),
    input(null, "address1"),
    input(null, "address2"),
    input(null, "state"),
    input(null, "zipCode"),
  ),
  archived(
    "039-target",
    input(null, "name", "Full Name"),
    input(null, "address1"),
    input(null, "city"),
    input(null, "zip"),
    input(null, "phone"),
  ),
  archived(
    "152-garbarino",
    input(null, "id_type", "Tipo"),
    input(null, "id_value", "Número de documento"),
    select(null, "day_select", "Fecha de Nacimiento", 1, 31),
    select(null, "month_select", "", 1, 12),
    select(null, "year_select", "", 1970, 40),
  ),
  archived(
    "156-bandcamp",
    input(null, "userPrice", "Name your price"),
    input(null, "purchase-note-input"),
    input(null, "postcode"),
  ),
  archived(
    "159-transavia",
    input(null, "retrieveBookingByLastname.RecordLocator", "Numéro de réservation"),
    input(null, "LastName", "Nom de famille"),
    select(null, "Day", "", 1, 31),
    select(null, "Month", "", 1, 12),
    select(null, "Year", "", 2029, 7),
  ),
  archived(
    "161-tr",
    input(null, "al", "Adres Başlığı"),
    input(null, "ln", "Soyad"),
    input(null, "fn", "Ad"),
    input(null, "ct", "İlçe"),
    input(null, "zc", "Posta Kodu"),
  ),
  archived(
    "175-alfacart",
    input(null, "txtNameNewAddress", "Nama Penerima"),
    input(null, "txtHandphoneNewAddress", "Telepon"),
    input(null, "txtPostalCodeNewAddress", "Kode pos"),
  ),
  archived(
    "184-otp",
    input(null, "email"),
    input(null, "otp_field", "OTP"),
    input(null, "verification_code", "Verification Code"),
    input(null, "sms_code", "One Time Password"),
  ),
];
