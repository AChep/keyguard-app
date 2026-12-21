import { sameIdentityGroup, type DocumentResult, type IdentityGroup } from "../page/messages";
import type { IdentityRole } from "../protocol/identityFields";
import type { IdentityValues } from "../protocol/messages";
import type { DetectOptions } from "./detect";
import type { FieldControl } from "./fieldHints";
import { setFieldValue, setSelectValue } from "./fill";
import type { Layout } from "./guards";
import { countryValue, selectIdentityValue } from "./identitySelect";
import { identityTargets } from "./identities";

const priority = (role: IdentityRole) =>
  role === "country" || role === "country-name" ? 0 : role === "address-level1" ? 1 : 2;

function fit(control: FieldControl, role: IdentityRole, raw: string, country?: string): string | null {
  if (control instanceof HTMLSelectElement) return selectIdentityValue(control, role, raw, country);
  if (role === "country" || role === "country-name") {
    const answer = countryValue(control.ownerDocument, role, raw);
    if (!answer) return null;
    raw = answer;
  }
  const value = role === "street-address" && control instanceof HTMLInputElement ? raw.replace(/\r?\n/g, ", ") : raw;
  if ((control.maxLength >= 0 && value.length > control.maxLength) || value.length < control.minLength) return null;
  if (role === "country" && !/^[A-Za-z]{2}$/.test(value)) return null;
  const probe = control.cloneNode(false) as HTMLInputElement | HTMLTextAreaElement;
  probe.value = value;
  return probe.value === value && probe.validity.valid ? value : null;
}

// Sites may format a phone on input or a postal code on blur. A changed
// digit, cleared value or different select option must still stop the fill.
function matchesWritten(role: IdentityRole, expected: string, actual: string): boolean {
  if (actual === expected) return true;
  if (!actual) return false;
  if (role === "tel") {
    const digits = (value: string) => value.replace(/[\s().-]/g, "");
    return digits(actual) === digits(expected);
  }
  if (role === "postal-code") {
    const code = (value: string) => value.replace(/[\s-]/g, "").toUpperCase();
    return code(actual) === code(expected);
  }
  return false;
}

/** Never resolve a replacement by its HTML id, even after a country change. */
export async function fillIdentity(
  doc: Document,
  detect: DetectOptions,
  layout: Layout,
  expected: IdentityGroup,
  values: IdentityValues,
  url: string,
  current: () => Promise<boolean>,
  signal?: AbortSignal,
): Promise<DocumentResult> {
  const incomplete = { ok: false, reason: "identity_incomplete" } as const;
  const written = new Map<FieldControl, () => boolean>();
  const find = () =>
    !signal?.aborted && doc.location.href === url && [...written.values()].every((matches) => matches())
      ? identityTargets(doc, null, detect, layout, written).find(({ group }) => sameIdentityGroup(group, expected))
      : undefined;
  const targets = find();
  if (!targets) return { ok: false, reason: "field_gone" };
  const fields = [...targets.controls]
    .filter(([, role]) => values[role])
    .sort((a, b) => priority(a[1]) - priority(b[1]));
  if (!fields.length || fields.length !== Object.keys(values).length) return incomplete;
  const country = values.country ?? values["country-name"];
  let skipped = false;
  for (const [control, role] of fields) {
    if (!(await current()) || !find() || control.value !== "") return incomplete;
    const raw = values[role]!;
    const value = fit(control, role, raw, country);
    if (!value) {
      if (priority(role) === 0) return incomplete;
      skipped = true;
      continue;
    }
    const valid = () =>
      control.value === "" && find()?.controls.get(control) === role && fit(control, role, raw, country) === value;
    if (control instanceof HTMLSelectElement) {
      if (!setSelectValue(control, value, valid)) return incomplete;
    } else if (await setFieldValue(control, value, () => (valid() ? null : "field_gone"), current)) return incomplete;
    // A rebuilt select may reuse an option value for a different country.
    const matches = () =>
      matchesWritten(role, value, control.value) &&
      (!(control instanceof HTMLSelectElement) || fit(control, role, raw, country) === value);
    written.set(control, matches);
    if (priority(role) === 0) await new Promise((resolve) => setTimeout(resolve, 100));
    if (!matches()) return incomplete;
  }
  return !skipped && find() ? { ok: true } : incomplete;
}
