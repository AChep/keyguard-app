import { code, expiry, local, number, type Checkout, type Expected } from "./cases.ts";

function example(id: string, controls: string, ...expected: Expected[]): Checkout {
  return local("security-code/" + id, `<form>${number}${expiry}${controls}</form>`, ["number", "expiry", ...expected]);
}

export const securityCodeCases = [
  example("indexed", '<input name="credit_card[verification_value]" type="tel">', "code"),
  example("nested", '<input name="payment[card][verification_number]" maxlength="4">', "code"),
  example("dotted", '<input name="payment.cc.validationCode" inputmode="numeric">', "code"),
  example("abbreviated", '<label>Card verification no.<input type="tel" maxlength="3"></label>', "code"),
  example("identification", '<label>Card identification number<input name="cid" maxlength="4"></label>', "code"),
  example("verification-label", '<input aria-label="Card verification" maxlength="4">', "code"),
  example("verification-value", '<label>Verification value<input name="card[verification_value]"></label>', "code"),
  example("identification-code", '<input placeholder="Card identification code" maxlength="3">', "code"),
  example("numeric-example", '<label>Security number<input placeholder="123" maxlength="3"></label>', "code"),
  example("mask", '<input aria-label="CVD" placeholder="XXXX" type="tel" maxlength="4">', "code"),
  example("pt", '<input aria-label="Código de segurança">', "code"),
  example("it", '<label>Codice di sicurezza<input type="tel"></label>', "code"),
  example("de", '<input placeholder="Sicherheitscode">', "code"),
  example("ja", '<input aria-label="セキュリティコード">', "code"),
  example("unknown-code", '<input aria-label="Code" maxlength="3" placeholder="123">', null),
  example("unlabeled", '<input placeholder="123" maxlength="3">', null),
  example("internal-id", '<input name="cid" placeholder="1234" maxlength="4">', null),
  example("unconstrained-id", '<input aria-label="Card identification number">', null),
  example("account", '<input name="account[verification_value]" maxlength="3">', null),
  example("address", '<input name="card[verification_value]" aria-label="Address code" maxlength="4">', null),
  example("challenge", '<input aria-label="Verification code" maxlength="4" placeholder="1234">', null),
  example("one-time", '<input autocomplete="one-time-code" aria-label="Codice di sicurezza" maxlength="4">', null),
  example("account-password", '<input type="password" name="card[verification_value]" maxlength="4">', null),
  example("long", '<input name="card[validation_code]" minlength="6">', null),
  example("competing", '<input name="card[verification_value]"><input aria-label="CID" maxlength="4">', null, null),
  example("explicit-wins", '<input aria-label="Código de segurança">' + code, null, "code"),
  example("different-scope", '<fieldset><input aria-label="Sicherheitscode"></fieldset>', null),
  example("different-section", '<input autocomplete="section-other" name="card[verification_value]">', null),
];
