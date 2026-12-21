import type { IdentityRole } from "../protocol/identityFields";
import { folded } from "./fieldHints";

function normalized(text: string) {
  return folded(text.trim()).replace(/\s+/g, " ");
}

function optionLabel(option: HTMLOptionElement) {
  return option.label || option.textContent || "";
}

// Do not confuse dialing prefixes (including labels like "Canada (+1)") with an address.
export function dialingCodes(control: HTMLSelectElement): boolean {
  for (const option of control.options) {
    if (/\+\s*\d/.test(optionLabel(option)) || /^\s*\+\s*\d/.test(option.value)) return true;
  }
  return false;
}

// Only accept assigned ISO 3166-1 alpha-2 codes. Intl also names territories
// such as "EU" and "ZZ", which aren't valid country answers.
const countries = (
  "AD AE AF AG AI AL AM AO AQ AR AS AT AU AW AX AZ BA BB BD BE BF BG BH BI BJ BL BM BN BO BQ BR BS BT BV BW BY BZ " +
  "CA CC CD CF CG CH CI CK CL CM CN CO CR CU CV CW CX CY CZ DE DJ DK DM DO DZ EC EE EG EH ER ES ET FI FJ FK FM FO FR " +
  "GA GB GD GE GF GG GH GI GL GM GN GP GQ GR GS GT GU GW GY HK HM HN HR HT HU ID IE IL IM IN IO IQ IR IS IT JE JM JO JP " +
  "KE KG KH KI KM KN KP KR KW KY KZ LA LB LC LI LK LR LS LT LU LV LY MA MC MD ME MF MG MH MK ML MM MN MO MP MQ MR MS MT MU MV MW MX MY MZ " +
  "NA NC NE NF NG NI NL NO NP NR NU NZ OM PA PE PF PG PH PK PL PM PN PR PS PT PW PY QA RE RO RS RU RW SA SB SC SD SE SG SH SI SJ SK SL SM SN SO SR SS ST SV SX SY SZ " +
  "TC TD TF TG TH TJ TK TL TM TN TO TR TT TV TW TZ UA UG UM US UY UZ VA VC VE VG VI VN VU WF WS YE YT ZA ZM ZW"
).split(" ");

// Only used during an approved write. Cache one page language, never page
// options or vault values. Invalid language tags fall back to English.
let cached: { language: string; codes: Map<string, string>; names: Intl.DisplayNames } | undefined;
function countryNames(doc: Document) {
  const language = doc.documentElement.lang || doc.defaultView?.navigator.language || "en";
  if (cached?.language === language) return cached;
  const english = new Intl.DisplayNames(["en"], { type: "region" });
  let names = english;
  try {
    names = new Intl.DisplayNames([language, "en"], { type: "region" });
  } catch {
    /* malformed page language */
  }
  const codes = new Map<string, string>([
    ["usa", "US"],
    ["uk", "GB"],
    ["united states of america", "US"],
  ]);
  for (const code of countries) {
    for (const name of [code, english.of(code), names.of(code)]) {
      if (!name) continue;
      const key = normalized(name);
      // A translated name can conflict with another country's code.
      codes.set(key, codes.has(key) && codes.get(key) !== code ? "" : code);
    }
  }
  return (cached = { language, codes, names });
}

const regions = {
  US: "AL Alabama|AK Alaska|AZ Arizona|AR Arkansas|CA California|CO Colorado|CT Connecticut|DE Delaware|DC District of Columbia|FL Florida|GA Georgia|HI Hawaii|ID Idaho|IL Illinois|IN Indiana|IA Iowa|KS Kansas|KY Kentucky|LA Louisiana|ME Maine|MD Maryland|MA Massachusetts|MI Michigan|MN Minnesota|MS Mississippi|MO Missouri|MT Montana|NE Nebraska|NV Nevada|NH New Hampshire|NJ New Jersey|NM New Mexico|NY New York|NC North Carolina|ND North Dakota|OH Ohio|OK Oklahoma|OR Oregon|PA Pennsylvania|RI Rhode Island|SC South Carolina|SD South Dakota|TN Tennessee|TX Texas|UT Utah|VT Vermont|VA Virginia|WA Washington|WV West Virginia|WI Wisconsin|WY Wyoming",
  CA: "AB Alberta|BC British Columbia|MB Manitoba|NB New Brunswick|NL Newfoundland and Labrador|NS Nova Scotia|NT Northwest Territories|NU Nunavut|ON Ontario|PE Prince Edward Island|QC Quebec|SK Saskatchewan|YT Yukon",
};

const regionCodes = new Map<string, Map<string, string>>();
for (const [country, entries] of Object.entries(regions)) {
  const codes = new Map<string, string>();
  for (const entry of entries.split("|")) {
    const code = entry.slice(0, 2).toLowerCase(),
      name = entry.slice(3).toLowerCase();
    for (const key of [name, code, country.toLowerCase() + "-" + code, code + " - " + name]) codes.set(key, code);
  }
  regionCodes.set(country, codes);
}

export function countryValue(doc: Document, role: IdentityRole, value: string) {
  const { codes, names } = countryNames(doc);
  const code = codes.get(normalized(value));
  if (role === "country") return code || null;
  return code && /^[a-z]{2}$/i.test(value.trim()) ? (names.of(code) ?? value) : value;
}

export function selectIdentityValue(
  control: HTMLSelectElement,
  role: IdentityRole,
  raw: string,
  country?: string,
): string | null {
  const key = normalized(raw);
  const geographic = role === "country" || role === "country-name";
  const codes = geographic || country ? countryNames(control.ownerDocument).codes : undefined;
  const scope = country && codes?.get(normalized(country));
  const resolve = (text: string) =>
    geographic ? codes?.get(text) : role === "address-level1" && scope ? regionCodes.get(scope)?.get(text) : undefined;
  const wanted = resolve(key);
  let value: string | null = null;
  const options = Array.from(control.options);
  for (const option of options) {
    if (
      !option.value ||
      option.disabled ||
      option.closest("optgroup:disabled") ||
      option.hidden ||
      option.closest("optgroup[hidden]")
    )
      continue;
    const id = normalized(option.value),
      label = normalized(optionLabel(option));
    const byId = resolve(id),
      byLabel = resolve(label);
    if (byId && byLabel && byId !== byLabel) continue;
    if (key !== id && key !== label && !(wanted && (wanted === byId || wanted === byLabel))) continue;
    if (value !== null) return null;
    value = option.value;
  }
  // Setting .value would otherwise select the first duplicate, even if disabled.
  return value && options.filter((o) => o.value === value).length === 1 ? value : null;
}
