// @vitest-environment happy-dom
import { afterEach, expect, it } from "vitest";
import { countryValue, selectIdentityValue } from "../../src/lib/content/identitySelect";

afterEach(() => document.documentElement.removeAttribute("lang"));

function select(options: string) {
  const control = document.createElement("select");
  control.innerHTML = '<option value="">Choose</option>' + options;
  return control;
}
it("translates a country code into the document language and accepts English or local names", () => {
  document.documentElement.lang = "de";
  expect(countryValue(document, "country-name", "DE")).toBe("Deutschland");
  expect(countryValue(document, "country", "Deutschland")).toBe("DE");
  expect(countryValue(document, "country", "Unknown")).toBeNull();
  expect(countryValue(document, "country", "ZZ")).toBeNull();
  const control = select('<option value="1">Deutschland</option>');
  expect(selectIdentityValue(control, "country", "Germany")).toBe("1");
  document.documentElement.lang = "invalid tag";
  expect(countryValue(document, "country-name", "DE")).toBe("Germany");
});
it("uses only a released country for region aliases", () => {
  const control = select('<option value="1">California</option>');
  expect(selectIdentityValue(control, "address-level1", "CA")).toBeNull();
  expect(selectIdentityValue(control, "address-level1", "CA", "Canada")).toBeNull();
  expect(selectIdentityValue(control, "address-level1", "CA", "US")).toBe("1");
  expect(selectIdentityValue(select('<option value="1">Québec</option>'), "address-level1", "QC", "CA")).toBe("1");
});
it.each([
  '<option value="CA">France</option>',
  '<option value="CA">Canada</option><option value="2">Canada</option>',
  '<option value="CA">Canada</option><option disabled value="CA">Canada</option>',
  '<optgroup hidden><option value="CA">Canada</option></optgroup>',
])("rejects ambiguous, conflicting and hidden options %s", (options) => {
  expect(selectIdentityValue(select(options), "country", "Canada")).toBeNull();
});
