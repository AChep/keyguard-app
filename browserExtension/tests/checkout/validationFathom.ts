import { local, type Checkout, type Expected } from "./cases.ts";

// Mozilla's cleaned, annotated field observations, not an archive of complete pages.
// https://huggingface.co/datasets/Mozilla/autofill-dataset/tree/2249dd0fd10b7f6b767a363f4fabc4135adb45dc
// Rows are zero-based offsets in data/train-00000-of-00001.parquet. There are no
// form IDs. Reconstruct a plausible group only from neighboring payment annotations
// in the same language and dataset split. Split at repeated numbers or changes in
// field family. Exclude incomplete, ambiguous and duplicate groups, inactive fields,
// generated suffixes, customer values, styles and scripts. Prefer the fuller
// version in validationFirefox.ts for matching field groups. Keep one number
// and at least a code or an expiration date. A profile cannot identify a site.
type Observation = [row: number, expected: Expected, html: string];

export function input(row: number, expected: Expected, attributes: string): Observation {
  return [row, expected, `<input ${attributes}>`];
}

// The dataset generally retains just one option label and strips its value.
// Supply two synthetic choices and an empty prompt. Avoid full date sequences
// that would let the synthetic choices identify otherwise unmarked controls.
export const months = "<option>02</option><option>03</option>";
export const years = "<option>2030</option><option>2031</option>";
export const shortYears = "<option>30</option><option>31</option>";
export const combined = "<option>02/2030</option><option>03/2031</option>";
export const brands = "<option>Mastercard</option><option>Visa</option>";
function monthLabels(february: string, march: string) {
  return `<option value="02">${february}</option><option value="03">${march}</option>`;
}
export const monthName = monthLabels("February", "March");
export const monthWithName = monthLabels("02 - February", "03 - March");
export const monthAbbreviated = monthLabels("02 - Feb", "03 - Mar");
export const monthFrench = monthLabels("Février", "Mars");
export const monthGerman = monthLabels("Februar", "März");

export function select(row: number, expected: Expected, attributes: string, options: string): Observation {
  return [row, expected, `<select ${attributes}><option value=""></option>${options}</select>`];
}

export function profile(language: "en" | "de" | "fr", ...fields: Observation[]): Checkout {
  const rows = fields.map(([row]) => row).join("-");
  const html = fields.map(([, , control]) => control).join("");
  return local(
    `fathom/${language}/${rows}`,
    `<form lang="${language}">${html}</form>`,
    fields.map(([, expected]) => expected),
  );
}
