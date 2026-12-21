import { t, type I18nKey } from "../i18n";
import type { AddressMode, IdentityRole } from "../protocol/identityFields";

const labels: Record<IdentityRole, I18nKey> = {
  "honorific-prefix": "identity_title",
  "given-name": "identity_first_name",
  "additional-name": "identity_middle_name",
  "family-name": "identity_last_name",
  name: "identity_full_name",
  organization: "company",
  email: "email",
  tel: "phone",
  "street-address": "address",
  "address-line1": "address1",
  "address-line2": "address2",
  "address-line3": "address3",
  "address-level2": "city",
  "address-level1": "state",
  "postal-code": "postal_code",
  country: "country",
  "country-name": "country",
};

export const identityLabels = (roles: IdentityRole[]) => [...new Set(roles.map((role) => t(labels[role])))].join(", ");

export function sectionLabel(mode?: AddressMode) {
  if (mode === "shipping") return t("browser_extension_approval_identity_shipping");
  if (mode === "billing") return t("browser_extension_approval_identity_billing");
  return t("browser_extension_approval_identity_fields");
}
