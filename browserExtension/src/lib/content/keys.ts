// Finds the fields that register a public SSH or GPG key, as on GitHub's
// "Add new SSH key" page, and fills them. Pure DOM reads, as ./detect.ts.
//
// Signals, strongest first:
// 1. The placeholder or description shows a key: `ssh-ed25519 …`, or begins
//    with `-----BEGIN PGP PUBLIC KEY BLOCK-----`. GitLab lists the
//    algorithms in `data-supported-algorithms`.
// 2. The field's own name, id, labels or `aria-label` say what it is:
//    `ssh_key[key]`, `gpg_key[armored_public_key]`, "SSH key", "PGP key".
//    Not the text before a field without labels: a line as "Lost your SSH
//    key?" above a comment box is no label.
// 3. A textarea that only says "key" takes its kind from its small form: a
//    hidden `type` input, as Gitea's, the form's or dialog's text, as "Add
//    SSH key", or else the page's path, as GitLab's
//    `/-/user_settings/ssh_keys`. One that says "content" only by the hidden
//    input.
//
// A field that asks for a private key, a passphrase, a host key, a
// certificate or a signature is never one: a public key must not land
// there. Nor is a box for free text, as a comment's `body`. Its own words
// tell, and a placeholder or description that shows no key: GitLab's shows
// one, then warns not to paste the private part. A GPG key is armored over
// several lines, which only a textarea keeps.
import type { FillRefusal, KeyRole } from "../page/messages";
import type { DetectOptions, TextField } from "./detect";
import {
  describe,
  fieldHints,
  identifier,
  isIgnored,
  isTextArea,
  normalized,
  referencedTexts,
  UNSHOWN,
  type FieldHint,
  type FieldSource,
} from "./fieldHints";
import { setFieldValue, type FieldCheck } from "./fill";

/** The shortest public key: `ssh-ed25519 ` and 68 Base64 characters. A field that can't hold it isn't one. */
const MIN_KEY_LENGTH = 80;
/** The controls of a key form: one with more is about something else. */
const MAX_FORM_FIELDS = 12;
/** The form's text read for its kind: a key form is short. */
const MAX_FORM_TEXT = 4000;

// Matched against normalized text, where whitespace and `_` became `-`.
const SSH_KEY_TEXT = /(^|[^a-z0-9])(ssh-(rsa|ed25519|dss|mldsa)|ecdsa-sha2-nistp|sk-(ssh|ecdsa)-)/i;
const GPG_KEY_TEXT = /begin-?pgp-?public-?key-?block/i;
const SSH_WORDS = /(^|[^a-z])ssh|authorized-?keys?/i;
const GPG_WORDS = /(^|[^a-z])(gpg|pgp|openpgp)|armou?red/i;
const KEY_WORDS = /key/i;
/** A form's text that names a kind of key, as "Add SSH key" or "New GPG keys". */
const SSH_PHRASE = /(^|[^a-z])ssh-?(public-?)?keys?([^a-z]|$)/i;
const GPG_PHRASE = /(^|[^a-z])(gpg|pgp|openpgp)-?(public-?)?keys?([^a-z]|$)/i;
/** A field that wants another key, or a signature, as Gitea's verification. */
const OTHER_KEY =
  /private|secret|pass-?phrase|password|passwd|certificate|known-?hosts?|host-?key|signature|signed|token/i;
/** The other fields of a key form, by their own name, id or labels. */
const NOT_THE_KEY =
  /finger-?print|key-?id([^a-z]|$)|title|label|comment|expir|usage|search|filter|(^|[^a-z])(name|body|description|message|notes?|reply)([^a-z]|$)/i;
/** A field that only says it holds a key, whose form tells which. */
const GENERIC_KEY = /^((public|pub)-?)?key(-?(contents?|data|text|material))?$/i;
/** A field that only says "content", as Gitea's: only a hidden kind tells. */
const CONTENT = /^content$/i;
/** A form's hidden input that names its kind, as Gitea's and Forgejo's `type`. */
const KIND_INPUT = /^(type|kind|key-?type)$/i;
/** The title of a key, filled with the item's name when the form has one. */
const TITLE_WORDS = /title|(^|[^a-z])name([^a-z]|$)|label/i;
const NOT_TITLE = /user|e-?mail|login|password|search|first|last|full|company|host/i;

/** The last segment of a name such as `ssh_key[key]`: what the field is in its form. */
function ownName(name: string): string {
  const segments = name.split(/[[\]]+/).filter(Boolean);
  return identifier(segments.at(-1) ?? "");
}

/** The text of the elements that `aria-describedby` names: a hint as "Begins with 'ssh-rsa'". */
function description(field: Element): string {
  return referencedTexts(field, "aria-describedby")
    .map((text) => normalized(text?.slice(0, MAX_FORM_TEXT)))
    .join(" ");
}

/** Whether [input] is a plain text input: not an email, a number or a password. */
function isPlainText(input: HTMLInputElement): boolean {
  return input.type === "text" || input.type === "";
}

/** Whether the user could type into [field]: shown, enabled, writable, and not opted out. */
function writableShown(field: TextField, options: DetectOptions): boolean {
  if (field.disabled || field.readOnly || isIgnored(field)) return false;
  return options.rendered?.(field) ?? field.getClientRects().length > 0;
}

/** Whether [field] could hold a key: a shown, writable text field long enough for one. */
function canHoldKey(field: TextField, options: DetectOptions): boolean {
  // A password that a show/hide toggle made text stays a password.
  if (!isTextArea(field) && (!isPlainText(field) || options.wasPassword?.(field))) return false;
  if (field.maxLength >= 0 && field.maxLength < MIN_KEY_LENGTH) return false;
  return writableShown(field, options);
}

/** The kind that [ssh] and [gpg] find in [text], `null` for none or both. */
function kindIn(text: string, ssh = SSH_WORDS, gpg = GPG_WORDS): KeyRole | null {
  const isSsh = ssh.test(text);
  return isSsh === gpg.test(text) ? null : isSsh ? "ssh-key" : "gpg-key";
}

/** The kind that a hidden input of [form] names, as Gitea's `type`. */
function hiddenKind(form: HTMLFormElement | null): KeyRole | null {
  for (const element of Array.from(form?.elements ?? [])) {
    if (element.localName !== "input" || (element as HTMLInputElement).type !== "hidden") continue;
    const input = element as HTMLInputElement;
    if (!KIND_INPUT.test(ownName(input.name))) continue;
    const value = input.value.trim().toLowerCase();
    if (value === "ssh") return "ssh-key";
    if (value === "gpg" || value === "pgp") return "gpg-key";
  }
  return null;
}

/** The kind of key that the path of [field]'s page names, as `/-/user_settings/ssh_keys`. */
function pathKind(field: TextField): KeyRole | null {
  return kindIn(normalized(field.ownerDocument.defaultView?.location.pathname), SSH_PHRASE, GPG_PHRASE);
}

/**
 * The kind that the text around [field] names, as an "Add SSH key" button:
 * of its form, or without one, of its dialog or small container; and only
 * when that holds few fields.
 */
function textKind(field: TextField): KeyRole | null {
  const fields = formFields(field);
  if (fields.length === 0 || fields.length > MAX_FORM_FIELDS) return null;
  const dialog = field.form === null ? field.closest(DIALOG) : null;
  if (dialog !== null && fieldsIn(dialog).length > MAX_FORM_FIELDS) return null;
  const container = field.form ?? dialog ?? commonAncestor(fields);
  // Not the whole page's, as its navigation's "SSH keys".
  if (container === null || container.localName === "body") return null;
  return kindIn(normalized(textOf(container)), SSH_PHRASE, GPG_PHRASE);
}

/**
 * The start of [element]'s shown text, its nodes apart: a page built
 * without whitespace has `<h2>Add SSH key</h2><label>Key</label>`.
 */
function textOf(element: Element): string {
  let text = "";
  const walker = element.ownerDocument.createTreeWalker(element, NodeFilter.SHOW_TEXT);
  for (let node = walker.nextNode(); node !== null && text.length < MAX_FORM_TEXT; node = walker.nextNode()) {
    if (UNSHOWN.has(node.parentElement?.localName ?? "")) continue;
    text += ` ${(node as Text).data}`;
  }
  return text.slice(0, MAX_FORM_TEXT);
}

/** The closest element that holds all of [fields]. */
function commonAncestor(fields: readonly Element[]): Element | null {
  let ancestor = fields[0]?.parentElement ?? null;
  while (ancestor !== null && !fields.every((field) => ancestor!.contains(field))) ancestor = ancestor.parentElement;
  return ancestor;
}

/**
 * The role of [field] when it takes a public key: `ssh-key` or `gpg-key`;
 * `null` when it's no key field, or when Keyguard can't tell which. [hints]:
 * the field's, when read already.
 */
export function keyRole(field: TextField, options: DetectOptions = {}, hints?: FieldHint[]): KeyRole | null {
  if (!canHoldKey(field, options)) return null;
  const role = kindOf(field, hints ?? fieldHints(field));
  return role === "gpg-key" && !isTextArea(field) ? null : role;
}

const LABEL_SOURCES: readonly FieldSource[] = ["aria", "label", "nearby"];

function kindOf(field: TextField, hints: FieldHint[]): KeyRole | null {
  // The name's last segment only: `ssh_key[title]` is a title. The text
  // before a field without labels is its label, which can say what it isn't.
  const name = ownName(field.name);
  const id = identifier(field.id);
  const labels = hints.filter((hint) => LABEL_SOURCES.includes(hint.source));
  const words = [name, id, ...labels.map((hint) => hint.text)];
  const own = words.join(" ");
  if (OTHER_KEY.test(`${identifier(field.name)} ${own}`) || NOT_THE_KEY.test(own)) return null;
  const placeholder = normalized(field.getAttribute("placeholder"));
  const hint = `${placeholder} ${description(field)}`;
  // GitLab lists its SSH algorithms. A hint that shows both kinds tells neither.
  const algorithms = normalized(field.getAttribute("data-supported-algorithms"));
  const showsSsh = SSH_KEY_TEXT.test(hint) || SSH_KEY_TEXT.test(algorithms);
  const showsGpg = GPG_KEY_TEXT.test(hint);
  if (showsSsh || showsGpg) return showsSsh === showsGpg ? null : showsSsh ? "ssh-key" : "gpg-key";
  // A private key or a signature, as `-----BEGIN PGP SIGNATURE-----`, or a
  // search of the keys.
  if (OTHER_KEY.test(hint) || NOT_THE_KEY.test(placeholder)) return null;
  // The whole name too, as GitHub's `gpg_key[armored_public_key]`, but not
  // the text before the field: that may be a sentence about keys.
  const stated = labels.filter((hint) => hint.source !== "nearby").map((hint) => hint.text);
  const named = [identifier(field.name), id, ...stated, placeholder].join(" ");
  if (KEY_WORDS.test(named)) {
    const kind = kindIn(named);
    if (kind !== null) return kind;
  }
  // A textarea that only says it holds a key, or its content.
  if (!isTextArea(field)) return null;
  const says = (pattern: RegExp) => words.some((text) => pattern.test(text));
  if (says(GENERIC_KEY)) return hiddenKind(field.form) ?? textKind(field) ?? pathKind(field);
  if (says(CONTENT)) return hiddenKind(field.form);
  return null;
}

/**
 * The fields of [field]'s form, but hidden ones: its `<form>`'s, or else
 * those outside any `<form>` of the nearest small container with another
 * field, up to its dialog. Empty when that holds too many to be a key form.
 */
function formFields(field: TextField): TextField[] {
  if (field.form !== null) {
    const fields = Array.from(field.form.elements).filter(isField);
    return fields.length <= MAX_FORM_FIELDS ? fields : [];
  }
  // A form without `<form>`, as in a dialog of a single-page app.
  const dialog = field.closest(DIALOG);
  let parent = field.parentElement;
  for (let level = 0; parent !== null && level < 6; level++, parent = parent.parentElement) {
    if (parent.localName === "body") break;
    const fields = fieldsIn(parent).filter((other) => other.form === null);
    if (fields.length > 1 || parent === dialog) return fields.length <= MAX_FORM_FIELDS ? fields : [];
  }
  return [field];
}

const DIALOG = "dialog,[role=dialog],[aria-modal=true]";

function isField(element: Element): element is TextField {
  return isTextArea(element) || (element.localName === "input" && (element as HTMLInputElement).type !== "hidden");
}

/** The fields under [root], but hidden ones. */
function fieldsIn(root: Element): TextField[] {
  return Array.from(root.querySelectorAll("input,textarea")).filter(isField);
}

/** The empty title field of [field]'s form, for the item's name; `null` when it has none, or several. */
export function titleFieldOf(field: TextField, options: DetectOptions = {}): HTMLInputElement | null {
  const prefix = namePrefix(field.name);
  const candidates = formFields(field).filter((other): other is HTMLInputElement => {
    if (other === field || isTextArea(other) || !isPlainText(other) || !writableShown(other, options)) return false;
    // Another key's, as `ssh_key[title]` for `gpg_key[key]`.
    const otherPrefix = namePrefix(other.name);
    if (prefix !== null && otherPrefix !== null && otherPrefix !== prefix) return false;
    const words = [ownName(other.name), identifier(other.id), describe(other)].join(" ");
    return TITLE_WORDS.test(words) && !NOT_TITLE.test(words);
  });
  // Else GitHub's `ssh_key[title]` beside `ssh_key[key]`.
  const siblings = prefix === null ? [] : candidates.filter((other) => namePrefix(other.name) === prefix);
  const title = candidates.length === 1 ? candidates[0]! : siblings.length === 1 ? siblings[0]! : null;
  // One the page filled, as GitLab does from the key's comment, stays.
  return title?.value === "" ? title : null;
}

/** The part of a name such as `keys[0][key]` before its last segment: `keys[0][`. */
function namePrefix(name: string): string | null {
  const bracket = name.lastIndexOf("[");
  return bracket > 0 ? name.slice(0, bracket + 1) : null;
}

/** [text] cut to [max] UTF-16 units, as a field's `maxlength` counts, but not inside a character; whole without one. */
function truncated(text: string, max: number): string {
  if (max < 0 || text.length <= max) return text;
  const last = text.charCodeAt(max - 1);
  return text.slice(0, last >= 0xd800 && last <= 0xdbff ? max - 1 : max);
}

/**
 * Fills [key] into [field], when it still takes a key of [role], then
 * [name] into its form's empty title field, if any. A title that the page
 * filled meanwhile, as GitLab does from the key's comment, stays. `null`
 * once the key is written; else why not.
 */
export async function fillKey(
  field: TextField,
  role: KeyRole,
  key: string,
  name: string,
  check: FieldCheck,
  options: DetectOptions = {},
): Promise<FillRefusal | null> {
  // Why a field that no longer takes the key doesn't: the page's checks first.
  const stillKey: FieldCheck = (input) =>
    check(input) ?? (keyRole(input, options) === role ? null : input.readOnly ? "not_editable" : "field_gone");
  // A read-only field first gets focus, which may make it writable: see setFieldValue.
  const refusal = (field.readOnly ? check(field) : stillKey(field)) ?? (await setFieldValue(field, key, stillKey));
  if (refusal !== null) return refusal;
  const title = name === "" ? null : titleFieldOf(field, options);
  if (title === null) return null;
  // Gitea takes a name of 50 characters at most.
  const text = truncated(name, title.maxLength);
  if (text === "") return null;
  // Only while it's still the form's empty title.
  await setFieldValue(title, text, (input) => (titleFieldOf(field, options) === input ? check(input) : "field_gone"));
  // Focus ends on the key, which the user picked.
  field.focus({ preventScroll: true });
  return null;
}
