import { local, type Checkout } from "./cases.ts";

// Nonpayment panels from the same archive as validationFirefox.ts.
// https://github.com/Firefox-AI/form-autofill/tree/e80f290ac4136a52ce576692ad017bfa35bc32a3/data
// Card-like IDs and even CVV labels appear on discounts and stored-value cards.
// Keep their surrounding context. A proposed card fill is a test failure.
function unrelated(source: string, html: string, count: number): Checkout {
  return local("firefox/" + source, html, Array<null>(count).fill(null), { refuse: "negative" });
}

export const firefoxNegatives = [
  unrelated(
    "common_crawl/CC_albertsonscompan_a9c7bedb",
    `<form>
     <label>Email Address<input name="emailId" id="input-email" autocomplete="off" maxlength="50"></label>
     <label>Password<input type="password" name="password" id="showPass" autocomplete="off" maxlength="40"></label>
     <label>Mobile Phone Number<input name="phoneNumber" id="input-clubCardNumber" autocomplete="off" maxlength="10"></label></form>`,
    3,
  ),
  unrelated(
    "testing/QA_CZ_www.alza.cz",
    `<form>
     <input id="studentName" autocomplete="name">
     <input autocomplete="none" id="isicCardNumber"></form>`,
    2,
  ),
  unrelated(
    "testing/QA_FI_secure.bauhaus.fi",
    `<div id="giftcardaccount-placer">Minulla on lahjakortti<div class="giftcard-account__inner">
     <label>Kortin numero<input type="tel" name="number" inputmode="numeric"></label>
     <label>Tarkistusluku<input type="password" name="cvv" inputmode="numeric"></label></div></div>`,
    2,
  ),
  unrelated(
    "testing/QA_GR_www.notos.gr",
    `<form>
     <label>notos Gift Card<input id="checkoutgiftcard"></label>
     <label>CVV<input type="number" id="cvv"></label></form>`,
    2,
  ),
  unrelated(
    "testing/QA_GR_www.protoporia.gr",
    `<form>
     <label>Επιβεβαίωση Πραγματικού Χρήστη<input name="verification_answer" autocomplete="off"></label></form>`,
    1,
  ),
  unrelated(
    "testing/QA_HU_www.notebook.hu",
    `<form><p>Add meg az ajándékkártya számát ha azzal szeretnél fizetni</p>
     <input name="card_number" placeholder="Kártyaszám...">
     <input name="card_pin" placeholder="Pin..."></form>`,
    2,
  ),
  unrelated(
    "testing/QA_IT_it.shein.com",
    `<form>
     <input autocomplete="off" aria-label="Codice Coupon" readonly>
     <input id="cardNo" autocomplete="off" maxlength="25" placeholder="0000 0000 0000 0000" aria-label="ID gift card:" readonly>
     <input type="password" id="cardPin" autocomplete="off" placeholder="0000" aria-label="PIN:" readonly></form>`,
    3,
  ),
  unrelated(
    "testing/QA_RS_planetasport.rs",
    `<form id="form-gift-card"><p>Enter the information from your Gift Card.</p><fieldset>
     <label>CARD NUMBER<input name="card_number" placeholder="Enter the card number" title="CARD NUMBER"></label>
     <label>PIN CARDS<input name="card_pin" placeholder="Enter the pin code card" title="Card PIN"></label></fieldset></form>`,
    2,
  ),
  unrelated(
    "testing/QA_RS_www.djaksport.com",
    `<form>
     <input name="djak_giftcard_number" placeholder="The card number">
     <input type="password" name="djak_giftcard_pin" placeholder="PIN"></form>`,
    2,
  ),
  unrelated(
    "testing/QA_UK_www.newbalance.co.uk",
    `<form>
     <label>Gift Card Number<input name="dwfrm_gcredeem_giftCertID" id="giftCertID" autocomplete="off" maxlength="26" placeholder="Gift Card Number"></label>
     <label>PIN<input type="password" name="dwfrm_gcredeem_giftCertPin" id="giftCertPin" autocomplete="new-password" maxlength="6" placeholder="PIN"></label></form>`,
    2,
  ),
  unrelated(
    "training/QA_AT_www.moebelix.at",
    `<form>
     <label>Vorteilskartennummer<input name="paymentAddress.pricepassNr" id="pricepass" autocomplete="off" inputmode="text" placeholder="Vorteilskartennummer (optional)"></label></form>`,
    1,
  ),
  // The gift card panel can be used by itself. firefoxFrames also tests it
  // next to a payment method with three hosted inputs.
  unrelated(
    "training/QA_DE_www.jack-wolfskin.de#gift-card",
    `<form>
     <label>Kartennummer<input name="giftCardNumber" id="jwsdw-checkout-giftCardNumber" autocomplete="off" maxlength="19" minlength="19"></label>
     <label>PIN<input type="password" name="giftCardPin" id="jwsdw-checkout-giftCardPin" autocomplete="off" maxlength="4" minlength="4"></label></form>`,
    2,
  ),
  unrelated(
    "training/QA_DK_nordicelectronics.dk",
    `<div class="payment-giftcertificateinput">Gavekort
     <label>Kode<input autocomplete="false" name="checkout-giftcertificate-cardnumber"></label></div>`,
    1,
  ),
  unrelated(
    "training/QA_ES_www.bauhaus.es",
    `<form>
     <label>Número PLUS CARD<input name="companyPluscardNumber"></label>
     <label>Número BAUHAUS Plus Card<input name="pluscardNumber" id="nifnie-pluscard"></label></form>`,
    2,
  ),
  unrelated(
    "training/QA_FI_jysk.fi",
    `<form>
     <label>Lahjakorttikoodi<input name="giftCardNumber" id="giftCardNumber-sumbox" autocomplete="off" placeholder="Lahjakorttikoodi"></label>
     <label>Postal code *<input name="zipCode" autocomplete="postal-code" placeholder="Postal code *"></label></form>`,
    2,
  ),
  unrelated(
    "training/QA_GR_www.atticadps.gr",
    `<form>Έχω Πιστωτικό, Δωροκάρτα ή/και Δωροεπιταγή
     <label>Barcode<input name="Barcode"></label>
     <label>CVV<input name="CVV"></label></form>`,
    2,
  ),
  unrelated(
    "training/QA_GR_www.mgmanager.gr",
    `<form>
     <input autocomplete="cardNumber" name="loyaltyMemberCardNumber" maxlength="50" title="Loyalty Member Number">
     <input autocomplete="sellerCode" name="SellerCode" maxlength="50" title="Seller Code">
     <input name="DateOfBirth" maxlength="10" title="Date of birth"></form>`,
    3,
  ),
  unrelated(
    "training/QA_IT_www.elisabettafranchi.com",
    `<form>
     <label>Coupon code<input name="code" aria-label="Coupon code"></label>
     <label>Gift card number<input name="code" aria-label="Gift card number"></label></form>`,
    2,
  ),
  unrelated(
    "training/QA_KE_www.goodlife.co.ke",
    `<form>
     <input name="pw_gift_card_number" id="pwgc-redeem-gift-card-number" placeholder="Gift card number"></form>`,
    1,
  ),
  unrelated(
    "training/QA_NZ_www.jbhifi.co.nz",
    `<form>
     <label>Coupon code<input autocomplete="on" placeholder="Coupon code"></label>
     <label>Gift card number<input type="number" name="cardNumber" autocomplete="on" inputmode="numeric" maxlength="18" placeholder="Gift card number"></label>
     <label>PIN<input type="number" name="pin" autocomplete="on" inputmode="numeric" maxlength="4" placeholder="PIN"></label></form>`,
    3,
  ),
  unrelated(
    "training/QA_UK_www.currys.co.uk",
    `<form>
     <input name="dwfrm_giftCard_giftCardNumber" id="giftCardNumber" maxlength="23" minlength="19" placeholder="Card number">
     <input name="dwfrm_giftCard_giftCardPIN" id="giftCardPIN" maxlength="4" minlength="4" placeholder="PIN"></form>`,
    2,
  ),
  unrelated(
    "training/ch",
    `<form>
     <label>Telefon<input autocomplete="tel" name="phoneNumber"></label>
     <label>Supercardnummer (ohne Leerzeichen eingeben)<input name="supercardNumber"></label>
     <label>E-Mail*<input autocomplete="email" type="email" name="email" inputmode="email"></label></form>`,
    3,
  ),
];
