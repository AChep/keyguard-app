// These are HTML detail tokens. Keep them distinct even when the vault derives
// two answers from the same data (country name vs code, street vs one line).
export const identityRoles = [
  "honorific-prefix",
  "given-name",
  "additional-name",
  "family-name",
  "name",
  "organization",
  "email",
  "tel",
  "street-address",
  "address-line1",
  "address-line2",
  "address-line3",
  "address-level2",
  "address-level1",
  "postal-code",
  "country",
  "country-name",
] as const;

export type IdentityRole = (typeof identityRoles)[number];
export type AddressMode = "shipping" | "billing";

export function isIdentityRole(value: unknown): value is IdentityRole {
  return identityRoles.some((role) => role === value);
}

export function isIdentityFields(value: unknown): value is IdentityRole[] {
  return (
    Array.isArray(value) &&
    value.length > 0 &&
    value.length <= identityRoles.length &&
    value.every(isIdentityRole) &&
    new Set(value).size === value.length
  );
}
