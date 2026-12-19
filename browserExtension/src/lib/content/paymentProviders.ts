import type { PaymentRole } from "./paymentClassifier";
import type { FieldControl } from "./fieldHints";

export const providerContainer = ".adyen-checkout__card__form";

// Nonstandard provider hints never count as explicit permission to split fields across origins.
const PROVIDER_TOKENS = new Map<string, PaymentRole>([
  ["cc-expiry-date", "expiry"],
  ["cc-cvv", "code"],
  ["cc-cvc", "code"],
]);

const HOSTED_FIELDS = new Map<string, PaymentRole>([
  ["encryptedCardNumber", "number"],
  ["encryptedSecurityCode", "code"],
  ["encryptedExpiryDate", "expiry"],
  ["encryptedExpiryMonth", "month"],
  ["encryptedExpiryYear", "year"],
]);

const PROVIDER_FIELDS = new Map<string, PaymentRole>([
  ["number", "number"],
  ["name", "name"],
  ["cvc", "code"],
  ["cvv", "code"],
  ["exp-month", "month"],
  ["exp-year", "year"],
  ["month", "month"],
  ["year", "year"],
  ["expirationdate", "expiry"],
  ["expirationmonth", "month"],
  ["expirationyear", "year"],
  ["cardholdername", "name"],
]);

/** Provider metadata supplies evidence only. It never authorizes another origin. */
export function providerRole(input: FieldControl, token: string): PaymentRole | undefined {
  const alias = PROVIDER_TOKENS.get(token);
  if (alias || token.startsWith("cc-")) return alias;
  const hosted = HOSTED_FIELDS.get(input.getAttribute("data-fieldtype") ?? "");
  if (hosted) return hosted;
  for (const attribute of ["data-stripe", "data-recurly", "data-braintree-name"]) {
    const value = input.getAttribute(attribute);
    if (value !== null) return PROVIDER_FIELDS.get(value.toLowerCase());
  }
  return undefined;
}
