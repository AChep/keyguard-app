import type { FieldRole } from "../page/messages";

export type FieldControl = HTMLInputElement | HTMLSelectElement | HTMLTextAreaElement;
export type FieldSource = "name" | "id" | "aria" | "placeholder" | "label" | "nearby";
export interface FieldHint {
  source: FieldSource;
  text: string;
}

/** A hint is cut to this many characters. */
const HINT_MAX = 200;
/** Text before a field longer than this is prose, not its label. */
const NEARBY_TEXT_MAX = 64;
/** Nodes read for the text before a field: a label has few. */
const NEARBY_NODES_MAX = 32;
const CONTROLS: ReadonlySet<string> = new Set(["input", "select", "textarea", "button"]);
/** Elements whose text the page doesn't show, as a form's inline JSON. */
export const UNSHOWN: ReadonlySet<string> = new Set(["script", "style", "template", "noscript"]);

export function isTextArea(field: Element): field is HTMLTextAreaElement {
  return field.localName === "textarea";
}

/** The text of each element that [field]'s [attribute] names, as `aria-labelledby`. */
export function referencedTexts(field: Element, attribute: string): (string | null | undefined)[] {
  const ids = field.getAttribute(attribute)?.trim();
  if (!ids) return [];
  const root = field.getRootNode() as Document | ShadowRoot;
  return ids.split(/\s+/).map((id) => root.getElementById?.(id)?.textContent);
}
/**
 * Attributes that opt a field or form out of password managers: Keyguard's,
 * 1Password's, LastPass's, Bitwarden's and Proton Pass's. Any value but
 * "false" counts; React writes `data-lpignore={false}` as "false".
 */
const IGNORE_ATTRIBUTES = [
  "data-keyguard-ignore",
  "data-1p-ignore",
  "data-lpignore",
  "data-bwignore",
  "data-protonpass-ignore",
];

function optsOut(element: Element): boolean {
  return IGNORE_ATTRIBUTES.some((name) => {
    const value = element.getAttribute(name);
    return value !== null && value.trim().toLowerCase() !== "false";
  });
}

/** Whether the page opts a field out of password managers, on the field or its form. */
export function isIgnored(input: FieldControl): boolean {
  return optsOut(input) || (input.form !== null && optsOut(input.form));
}

/** The `autocomplete` tokens of an input, lowercase. */
export function autocompleteTokens(input: FieldControl): string[] {
  return (input.getAttribute("autocomplete") ?? "").toLowerCase().trim().split(/\s+/).filter(Boolean);
}

export type Hint = FieldRole | "email" | null;

/** The role that `autocomplete` gives, skipping `webauthn` and section tokens. */
export function autocompleteHint(tokens: string[]): Hint {
  for (const token of tokens) {
    switch (token) {
      case "username":
        return "username";
      case "email":
        return "email";
      case "current-password":
        return "current-password";
      case "new-password":
        return "new-password";
      case "one-time-code":
        return "otp";
    }
  }
  return null;
}

// The text forms every classifier matches its words against.

/** [text] trimmed, each run of whitespace or `_` a `-`: "Card number" is "Card-number". */
export function normalized(text: string | null | undefined): string {
  return (text ?? "").trim().replace(/[\s_]+/g, "-");
}

/** A name or id normalized, its camelCase words apart: `sshKeyName` is `ssh-Key-Name`, `CVCCode` is `CVC-Code`. */
export function identifier(text: string): string {
  return normalized(text.replace(/([a-z0-9])([A-Z])/g, "$1-$2").replace(/([A-Z])([A-Z][a-z])/g, "$1-$2"));
}

/** [text] in lowercase, without accents: "Número" is "numero". */
export function folded(text: string): string {
  return text
    .toLowerCase()
    .normalize("NFD")
    .replace(/[\u0300-\u036f]/g, "")
    .normalize("NFC");
}

function hintText(text: string | null | undefined): string {
  return normalized(text).slice(0, HINT_MAX);
}

/** Preserve the source of each hint. Attributes never concatenate into a label. */
export function fieldHints(input: FieldControl, nearbyShown?: (element: Element) => boolean): FieldHint[] {
  const hints: FieldHint[] = [];
  const add = (source: FieldSource, value: string | null) => {
    const text = hintText(value);
    if (text) hints.push({ source, text });
  };
  add("name", input.name);
  add("id", input.id);
  add("aria", input.getAttribute("aria-label"));
  add("placeholder", input.getAttribute("placeholder"));
  const labels = Array.from(input.labels ?? []);
  for (const label of labels) add("label", label.textContent);
  if (input.getAttribute("aria-labelledby")) {
    const text = referencedTexts(input, "aria-labelledby").map(hintText).filter(Boolean).join("-");
    if (text) hints.push({ source: "aria", text });
  } else if (!labels.length) add("nearby", nearbyText(input, nearbyShown));
  return hints;
}

/** Login and OTP detection still use a combined description. */
export function describe(input: FieldControl, hints = fieldHints(input)): string {
  return hints.map((hint) => hint.text).join(" ");
}

/**
 * The shown text of a node before an input: "" when it has none, `null` when
 * it can't be the input's label: a field, a link, another field's label, or
 * more text than a label has.
 */
function labelText(node: Node): string | null {
  if (node.nodeType === Node.TEXT_NODE) return shortText(node.textContent ?? "");
  if (node.nodeType !== Node.ELEMENT_NODE) return "";
  const element = node as Element;
  if (UNSHOWN.has(element.localName) || element.hasAttribute("hidden")) return "";
  if (element.localName === "a" || (element.localName === "label" && (element as HTMLLabelElement).control !== null)) {
    return null;
  }
  let text = "";
  let count = 0;
  const walker = element.ownerDocument.createTreeWalker(element, NodeFilter.SHOW_ELEMENT | NodeFilter.SHOW_TEXT);
  for (let current: Node | null = walker.currentNode; current !== null; current = walker.nextNode()) {
    if (++count > NEARBY_NODES_MAX) return null;
    if (current.nodeType === Node.TEXT_NODE) text += current.textContent ?? "";
    else if (isControl(current as Element)) return null;
  }
  return shortText(text);
}

/** [text] with its whitespace collapsed, or `null` when it's longer than a label. */
function shortText(text: string): string | null {
  const collapsed = text.replace(/\s+/g, " ").trim();
  return collapsed.length > NEARBY_TEXT_MAX ? null : collapsed;
}

function isControl(element: Element): boolean {
  return CONTROLS.has(element.localName) && (element as HTMLInputElement).type !== "hidden";
}

/**
 * The nearest text before an input in its parent, or before the wrapper that
 * holds the input alone. Never the input's own value or placeholder.
 */
function nearbyText(input: FieldControl, shown?: (element: Element) => boolean): string {
  let node: Element = input;
  for (let level = 0; level < 2; level++) {
    for (let sibling = node.previousSibling; sibling !== null; sibling = sibling.previousSibling) {
      const text = labelText(sibling);
      if (text === null) return "";
      if (text === "") continue;
      if (shown && sibling.nodeType === Node.ELEMENT_NODE && !shown(sibling as Element)) continue;
      const own = [input.value, input.getAttribute("placeholder") ?? ""].map((it) => it.trim().toLowerCase());
      return own.includes(text.toLowerCase()) ? "" : text;
    }
    const parent = node.parentElement;
    if (parent === null || /^(body|html|form)$/.test(parent.localName) || !wrapsAlone(parent, input)) return "";
    node = parent;
  }
  return "";
}

/** Whether [wrapper] is small and holds no field but [input]. */
function wrapsAlone(wrapper: Element, input: FieldControl): boolean {
  const walker = wrapper.ownerDocument.createTreeWalker(wrapper, NodeFilter.SHOW_ELEMENT);
  let count = 0;
  for (let current = walker.nextNode(); current !== null; current = walker.nextNode()) {
    if (++count > NEARBY_NODES_MAX || (current !== input && isControl(current as Element))) return false;
  }
  return true;
}
