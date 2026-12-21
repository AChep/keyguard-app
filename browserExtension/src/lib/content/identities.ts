import { randomToken, type IdentityGroup } from "../page/messages";
import { classifyForms, collectElements, formRootOf, roleIn, type DetectedForm, type DetectOptions } from "./detect";
import { autocompleteTokens, fieldHints, isIgnored, referencedTexts, type FieldControl } from "./fieldHints";
import { fieldShown, isOpaqueOrigin, type Layout } from "./guards";
import { identityMatch, type IdentityMatch } from "./identityClassifier";
import { addressMode, words } from "./identityVocabulary";
import { family, resolveSections, type Candidate, type InspectIdentity } from "./identityContext";
import { dialingCodes } from "./identitySelect";
import { keyRole } from "./keys";
import { paymentFeatures, reservedForPayment } from "./paymentClassifier";
import { classifyPayments } from "./paymentContext";

interface Section {
  owner: Element;
  container: Element;
  members: Candidate[];
}

// Limit expensive hint, layout and payment classification work per probe.
const MAX_CONTROLS = 300;
const NON_PERSONAL =
  /\b(search|locator|newsletter|subscribe|gift|recipient|emergency|beneficiary|spouse|guardian|sign[- ]?in|log[- ]?in|wallet|withdrawal)\b/i;
const HOUSE_NUMBER = /^(house-?(no|number)|hausnummer|hausnr|huisnummer|numero(-da-residencia)?|numero-de-casa)$/;
const ZIP_EXTENSION = /(zip(-?code)?-?(4|plus-?4|ext(ension)?|suffix)|postal-code-?2|4-digit-ext(ension)?)$/;
const HEADING = "h1,h2,h3,h4,h5,h6,[role=heading]";
const GROUP = "fieldset, section, article, [role=form], [role=group], [role=region]";

// Generic layout rows are not sections. Treat a div as a boundary only
// when its own attributes identify an address or another recipient.
function wrapperCaption(element: Element): string {
  return [
    element.id,
    element.getAttribute("class"),
    element.getAttribute("aria-label"),
    ...referencedTexts(element, "aria-labelledby").map((text) => text?.slice(0, 160)),
  ].join(" ");
}

function closestGroup(node: Element | null): Element | null {
  while (node) {
    const group = node.closest(`${GROUP}, form, div:is([id],[class],[aria-label],[aria-labelledby])`);
    if (!group || group.localName === "form") return null;
    if (group.matches(GROUP)) return group;
    const caption = wrapperCaption(group);
    if (addressMode(caption) !== undefined || NON_PERSONAL.test(words(caption))) return group;
    node = group.parentElement;
  }
  return null;
}

function context(element: Element): string {
  const legend = element.querySelector(":scope > legend");
  return [
    wrapperCaption(element),
    element.getAttribute("name"),
    element.getAttribute("action")?.split(/[?#]/)[0],
    legend?.textContent?.slice(0, 160),
  ]
    .join(" ")
    .replace(/([a-z])([A-Z])/g, "$1 $2")
    .replaceAll("_", " ");
}

function headingBefore(element: Element): string {
  const preceding = element.previousElementSibling;
  return preceding?.matches(HEADING) ? (preceding.textContent?.slice(0, 160) ?? "") : "";
}

// Outer landmarks cannot assign a form's shipping/billing mode, but a recipient
// exclusion still applies to the entire form, including associated controls.
function excludedForm(form: Element): boolean {
  if (NON_PERSONAL.test(headingBefore(form))) return true;
  for (let group = closestGroup(form.parentElement); group; group = closestGroup(group.parentElement)) {
    if (NON_PERSONAL.test(context(group)) || NON_PERSONAL.test(headingBefore(group))) return true;
  }
  return false;
}

/** A fieldset can own a formless section without being its outermost address or recipient label. */
function inheritMode(
  match: IdentityMatch,
  explicitMode: boolean,
  scope: Element,
  owner: Element,
  contexts: Map<Element, string>,
) {
  const form = owner.localName === "form" ? owner : null;
  let current: Element | null = scope;
  while (current) {
    const caption = contexts.get(current) ?? context(current);
    contexts.set(current, caption);
    // A generic legend like "Address" does not supersede "Gift recipient" above it.
    const title = current === form ? "" : headingBefore(current);
    if (NON_PERSONAL.test(caption) || NON_PERSONAL.test(title)) return false;
    const scopeMode = addressMode(caption);
    const titleMode = addressMode(title);
    if (titleMode === null || (scopeMode && titleMode && scopeMode !== titleMode)) return false;
    const mode = titleMode ?? scopeMode;
    // A heading, explicit autocomplete mode or inner group can disambiguate a combined form.
    if (mode === null && !explicitMode) return false;
    if (mode && match.mode && mode !== match.mode) return false;
    if (mode) {
      match.mode = mode;
      explicitMode = true;
    }
    if (current === form) break;
    current = closestGroup(current.parentElement) ?? form;
  }
  return true;
}

function sectionsOf(
  owner: Element,
  controls: FieldControl[],
  detect: DetectOptions,
  logins: ReadonlyMap<DetectedForm["root"], DetectedForm>,
  shown: (field: FieldControl) => boolean,
  inspect?: InspectIdentity,
): Section[] {
  if (owner.localName === "form" && excludedForm(owner)) return [];
  const description = context(owner);
  if (NON_PERSONAL.test(description) || owner.closest('[role="search"]') || controls.some((c) => c.type === "search"))
    return [];

  const evidence = controls.map((control) => ({ tokens: autocompleteTokens(control), hints: fieldHints(control) }));
  const payments = classifyPayments(
    controls,
    controls.map((c, i) => paymentFeatures(c, evidence[i]!.hints, evidence[i]!.tokens)),
  );
  const isPrefix = (i: number) => {
    const field = controls[i];
    if (!field) return false;
    const { tokens, hints } = evidence[i]!;
    return (
      tokens.some(
        (token) => token === "tel-country-code" || token === "tel-area-code" || token === "tel-local-prefix",
      ) ||
      hints.some(({ text }) => /^(area-code|dial(-ing)?-code|phone-prefix|calling-code)$/.test(words(text))) ||
      (field instanceof HTMLSelectElement && (hints.some(({ text }) => words(text) === "code") || dialingCodes(field)))
    );
  };
  const reserved = payments.map((decision, i) => reservedForPayment(decision, evidence[i]!.tokens));
  const hasPayment = reserved.includes(true);
  const groups: Section[] = [];
  let current: Section | undefined;
  let skipped = false;
  const neighborMatches = (index: number, pattern: RegExp) =>
    [index - 1, index + 1].some((i) => evidence[i]?.hints.some(({ text }) => pattern.test(words(text))));
  // Walk headings and controls in document order. A label or help text
  // between a heading and its first field must not join two addresses.
  // Explicit form= associations can put headings and controls outside the form.
  const root = controls.every((control) => owner.contains(control))
    ? owner
    : (owner.getRootNode() as Document | ShadowRoot);
  const headings = root.querySelectorAll(HEADING);
  let nextHeading = 0;
  const scopeOf = (node: Element) => {
    const group = closestGroup(node);
    if (group && !group.contains(owner)) return group;
    return owner.contains(node) ? owner : null;
  };
  const headingOf = new Map<Element | null, Element>();
  const contexts = new Map<Element, string>([[owner, description]]);
  for (const [index, control] of controls.entries()) {
    const { tokens, hints } = evidence[index]!;
    while (nextHeading < headings.length) {
      const heading = headings[nextHeading]!;
      if (!(heading.compareDocumentPosition(control) & Node.DOCUMENT_POSITION_FOLLOWING)) break;
      if (owner.contains(heading) || !heading.closest("form")) headingOf.set(scopeOf(heading), heading);
      nextHeading++;
    }
    const boundary = scopeOf(control);
    const scope = boundary ?? owner;
    const heading = headingOf.get(boundary);
    const container = heading ?? scope;
    const titleText = heading?.textContent?.slice(0, 160) ?? "";
    const prior: Section | undefined = current;
    // Never join two fragments across another block or an unrelated field.
    // Checkbox choices like "use this address" don't start a new block.
    if (control.type === "radio" || control.type === "checkbox") continue;
    current = undefined;
    const afterGap = skipped;
    skipped = false;
    inspect?.(control, "excluded");
    if (NON_PERSONAL.test(titleText) || isIgnored(control)) continue;
    if (reserved[index]) {
      inspect?.(control, "payment");
      continue;
    }
    if (control instanceof HTMLInputElement) {
      const login = logins.get(formRootOf(control));
      if (detect.wasPassword?.(control) || (login && roleIn(login, control))) {
        inspect?.(control, "login");
        continue;
      }
    }
    if (!(control instanceof HTMLSelectElement) && keyRole(control, detect, hints)) {
      inspect?.(control, "key");
      continue;
    }
    const match = identityMatch(control.type, tokens, hints, inspect && ((reason) => inspect(control, reason)));
    if (!match) {
      if (
        prior &&
        !afterGap &&
        prior.container === container &&
        !tokens.length &&
        (control.type === "text" || control.type === "textarea" || control.type === "select-one") &&
        hints.length &&
        hints.every(({ text }) =>
          /^(address-)?county(-optional)?$|^delivery-instructions(-optional)?$/.test(words(text)),
        )
      ) {
        current = prior;
        skipped = true;
      }
      continue;
    }
    // Never infer a destination from the preceding field's trailing label.
    if (
      !tokens.length &&
      !match.strong &&
      hints.some((h) => h.source === "nearby") &&
      control.nextElementSibling?.matches("label:not([for])") &&
      control.previousElementSibling?.previousElementSibling?.matches("input,select,textarea")
    )
      continue;
    // A name inferred from placeholders beside payment controls can be
    // part of the cardholder name, even when the address follows it.
    if (
      hasPayment &&
      (match.contextual || (!match.strong && /^(name|given-name|family-name|additional-name)$/.test(match.role)))
    ) {
      inspect?.(control, "payment");
      continue;
    }
    if (
      match.contextual &&
      match.role === "name" &&
      hints.some(({ text }) => /(first|last|given|family)-?name$/.test(words(text)))
    )
      continue;
    inspect?.(control, "splitField");
    if ((family(match.role) === "country" && isPrefix(index)) || (match.role === "tel" && isPrefix(index - 1)))
      continue;
    // Don't send a whole street or postal code to just one part of it.
    if (family(match.role) === "street" && neighborMatches(index, HOUSE_NUMBER)) continue;
    if (match.role === "postal-code" && neighborMatches(index, ZIP_EXTENSION)) continue;
    inspect?.(control, "boundary");
    const headingMode = addressMode(titleText);
    if (headingMode === null || (headingMode && match.mode && headingMode !== match.mode)) continue;
    match.mode ??= headingMode;
    const explicitMode = !!headingMode || (!!match.mode && tokens.includes(match.mode));
    if (!inheritMode(match, explicitMode, scope, owner, contexts)) continue;
    const first = prior?.members[0];
    if (
      prior &&
      prior.container === container &&
      first &&
      first.section === match.section &&
      first.mode === match.mode
    ) {
      current = prior;
    } else {
      current = { owner, container, members: [] };
      groups.push(current);
    }
    current.members.push({ ...match, control });
  }
  return groups.flatMap((group) =>
    resolveSections(group.members, shown, inspect).map((members) => ({ ...group, members })),
  );
}

/** Keep DOM references local. Form owners and fieldsets separate sections even
 * when their names, autocomplete tokens and field roles are identical. */
export function identitySections(
  doc: Document,
  detect: DetectOptions,
  shown: (field: FieldControl) => boolean,
  inspect?: InspectIdentity,
): Section[] {
  const controls = collectElements(
    doc,
    (e): e is FieldControl => e.localName === "input" || e.localName === "select" || e.localName === "textarea",
    detect,
  );
  if (controls.length > MAX_CONTROLS) return [];
  // A login may span several sections on a page without a form.
  const inputs = controls.filter((c): c is HTMLInputElement => c.localName === "input");
  const logins = new Map(classifyForms(inputs, detect).map((form) => [form.root, form]));
  const buckets = new Map<Element, FieldControl[]>();
  for (const control of controls) {
    if (control.type === "hidden" || detect.ignore?.contains(control)) continue;
    inspect?.(control, "owner");
    const owner = control.form ?? closestGroup(control.parentElement) ?? control.parentElement;
    if (!owner || owner === doc.body || owner === doc.documentElement) continue;
    const group = buckets.get(owner) ?? [];
    group.push(control);
    buckets.set(owner, group);
  }
  const result: Section[] = [];
  for (const [owner, fields] of buckets) {
    if (
      fields.some(
        (field) => field instanceof HTMLInputElement && logins.get(formRootOf(field))?.currentPassword === field,
      )
    )
      continue;
    result.push(...sectionsOf(owner, fields, detect, logins, shown, inspect));
  }
  return result;
}

// Retag a section when the page reuses the same nodes under a new section-*.
const sectionIds = new WeakMap<FieldControl, { section?: string; token: string }>();
function sectionId(first: Candidate): string {
  const cached = sectionIds.get(first.control);
  if (cached && cached.section === first.section) return cached.token;
  const token = randomToken();
  sectionIds.set(first.control, { section: first.section, token });
  return token;
}

const identifiers = new WeakMap<Node, string>();

function id(node: Node): string {
  const token = identifiers.get(node) ?? randomToken();
  identifiers.set(node, token);
  return token;
}

/** The full scan cannot claim a field that fails the same local evidence check. */
export function isIdentityField(control: FieldControl, detect: DetectOptions, layout: Layout): boolean {
  if (!identityMatch(control.type, autocompleteTokens(control), fieldHints(control))) return false;
  return identityReport(control.ownerDocument, control, detect, layout).some((group) => group.focused);
}

/** An advisory report for the extension. Only opaque IDs and fixed vocabulary
 * leave the document, including when the page supplies section names. */
export function identityReport(
  doc: Document,
  focused: Element | null,
  detect: DetectOptions,
  layout: Layout,
): IdentityGroup[] {
  return identityTargets(doc, focused, detect, layout).map(({ group }) => group);
}

export function identityTargets(
  doc: Document,
  focused: Element | null,
  detect: DetectOptions,
  layout: Layout,
  written?: ReadonlyMap<FieldControl, () => boolean>,
) {
  const win = doc.defaultView;
  if (!win || win !== win.top || win.location.protocol !== "https:" || isOpaqueOrigin(win)) return [];
  const sections = identitySections(
    doc,
    detect,
    (field) => !field.matches(":disabled") && fieldShown(field, layout) === null,
  );
  const groups: { group: IdentityGroup; controls: Map<FieldControl, Candidate["role"]> }[] = [];
  for (const { owner, container, members } of sections) {
    const fields: IdentityGroup["fields"] = {};
    const controls = new Map<FieldControl, Candidate["role"]>();
    let active = false;
    for (const { control, role } of members) {
      if (control === focused) active = true;
      if (control.value !== "" && !written?.has(control)) continue;
      fields[role] = id(control);
      controls.set(control, role);
    }
    const first = members[0]!;
    if (Object.keys(fields).length)
      groups.push({
        controls,
        group: {
          id: [id(owner), id(container), sectionId(first)].join("."),
          mode: first.mode,
          fields,
          focused: active,
        },
      });
  }
  return groups;
}
