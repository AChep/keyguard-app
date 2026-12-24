// Finds login, sign-up, change-password and one-time-password forms, and the
// role of each field in them. Pure DOM reads: no extension APIs and no layout,
// except through [DetectOptions.rendered].
//
// Signals, strongest first:
// 1. `autocomplete` tokens: `username`, `email`, `current-password`,
//    `new-password`, `one-time-code`, and `webauthn`.
// 2. The input type: `password`, `email`, `tel`, `number`.
// 3. Words in the name, id, labels, `aria-label` and placeholder, or else in
//    the text right before the field.
// 4. The order of fields: the last text field before a password is its username.
//
// A password token counts only on a password field, and not on a form that
// puts one on an email field to keep the browser's autofill out.
//
// Fields a page opts out of password managers, on the field or its form, are
// skipped. Read-only ones count: pages lift `readonly` on focus to keep
// autofill out, and fills check again then (./fill.ts).
//
// A field that a card's or a key's classifier claims is never a login's
// ([claimOf]): the form is classified without it.
import type { FieldRole, KeyRole } from "../page/messages";
import {
  autocompleteHint,
  autocompleteTokens,
  describe,
  fieldHints,
  isIgnored,
  isTextArea,
  type FieldHint,
  type Hint,
} from "./fieldHints";
import { keyRole } from "./keys";
import { paymentFeatures, reservedForPayment } from "./paymentClassifier";
import { classifyPayments } from "./paymentContext";

export type { FieldRole };
export { autocompleteTokens, describe, isIgnored };

export type FormKind =
  /** A username (optional) and the current password. */
  | "login"
  /** The username step of a username-first sign-in. */
  | "username"
  /** The password step of a username-first sign-in. */
  | "password"
  /** A sign-up form: a new password, often with a confirmation. */
  | "new-password"
  /** The current password and a new one. */
  | "change-password"
  | "otp";

/** A form, or the inputs of one document or shadow root outside any form. */
export type FormRoot = HTMLFormElement | Document | ShadowRoot;

export interface DetectedForm {
  kind: FormKind;
  root: FormRoot;
  username: HTMLInputElement | null;
  currentPassword: HTMLInputElement | null;
  /** The new password and its confirmations. */
  newPasswords: HTMLInputElement[];
  /** One field, or one box per digit. */
  otp: HTMLInputElement[];
  /** Each digit maps to just its own group, even when a form has several codes. */
  otpGroups?: ReadonlyMap<HTMLInputElement, readonly HTMLInputElement[]>;
  /** Fields with the `webauthn` autocomplete token, for passkeys. */
  webauthn: HTMLInputElement[];
}

/** A field that takes text: an input, or a textarea as a key field (./keys.ts). */
export type TextField = HTMLInputElement | HTMLTextAreaElement;

export interface DetectOptions {
  /** Whether the field has a box. Defaults to `getClientRects().length > 0`. */
  rendered?(input: TextField): boolean;
  /** The shadow root of a host: open or, where the browser lets extensions, closed. */
  shadowRootOf?(element: Element): ShadowRoot | null;
  /** An element to skip with its subtree: the extension's own UI. */
  ignore?: Element | null;
  /**
   * Whether the input was a `type="password"` field before: a password whose
   * show/hide toggle made it text. Defaults to never.
   */
  wasPassword?(input: HTMLInputElement): boolean;
}

const TEXT_TYPES: ReadonlySet<string> = new Set(["text", "email", "tel", "number", "password", ""]);
/** The built-in elements that can host a shadow root; custom elements can too. */
const SHADOW_HOSTS: ReadonlySet<string> = new Set([
  "article",
  "aside",
  "blockquote",
  "body",
  "div",
  "footer",
  "h1",
  "h2",
  "h3",
  "h4",
  "h5",
  "h6",
  "header",
  "main",
  "nav",
  "p",
  "section",
  "span",
]);

// Matched against normalized text, where whitespace and `_` became `-`. The
// `(^|[^a-z])` prefix keeps "renew" and "golden" out; camelCase still matches.
// An account holder's name alone doesn't identify a sign-in step.
export const USERNAME_WORDS =
  /user|login|log-in|logon|e-?mail|account(?!-?holder-?name\b)|identifier|sign-?in|phone|mobile/i;
const NEW_PASSWORD_WORDS =
  /(^|[^a-z])new|confirm|repeat|re-?type|re-?enter|again|verif|create|choose|sign-?up|regist|password-?2|passwd-?2|pass-?2|pwd-?2/i;
const CURRENT_PASSWORD_WORDS = /current|(^|[^a-z])old|existing/i;
const PASSWORD_WORDS = /pass|pwd/i;
const OTP_WORDS =
  /one-?time|(^|[^a-z])otp|totp|2fa|mfa|two-?factor|verification-?code|verify-?code|auth(entication|enticator)?-?code|security-?code|passcode|sms-?code/i;
/** A name or id that is a code field only when it also looks numeric or short. */
const CODE_NAME = /^(code|token|pin)$/i;
/** Fields about something else than signing in. */
const IGNORED_WORDS = /search|captcha|coupon|promo|voucher|postal|zip-?code|newsletter|subscribe/i;
function isPasswordHint(hint: Hint): hint is "current-password" | "new-password" {
  return hint === "current-password" || hint === "new-password";
}

export function isFillableType(input: HTMLInputElement): boolean {
  return TEXT_TYPES.has(input.type) && !input.disabled;
}

/** The writable ones of [inputs], or all when none is: a read-only field only stands in for a missing one. */
function preferWritable(inputs: HTMLInputElement[]): HTMLInputElement[] {
  const writable = inputs.filter((input) => !input.readOnly);
  return writable.length > 0 ? writable : inputs;
}

function defaultRendered(input: HTMLInputElement): boolean {
  return input.getClientRects().length > 0;
}

/** Whether a form root is a `<form>`. */
export function isElement(node: FormRoot): node is HTMLFormElement {
  return node.nodeType === 1;
}

/** Whether a field is for a one-time code. */
function looksLikeOtp(input: HTMLInputElement, hint: Hint, words: string): boolean {
  if (hint === "otp") return true;
  if (hint !== null || input.type === "password" || input.type === "email") return false;
  if (OTP_WORDS.test(words)) return true;
  const numeric =
    input.inputMode === "numeric" ||
    input.type === "number" ||
    input.type === "tel" ||
    /\\d|\[0-9\]/.test(input.pattern);
  const short = input.maxLength >= 4 && input.maxLength <= 10;
  return (CODE_NAME.test(input.name) || CODE_NAME.test(input.id)) && (numeric || short);
}

/**
 * Groups of 4 to 8 one-character boxes with a common parent (or grandparent,
 * as boxes are often wrapped once), as in a code entered digit by digit.
 */
function otpBoxes(inputs: HTMLInputElement[]) {
  const groups = new Map<Element | null, HTMLInputElement[]>();
  for (const input of inputs) {
    if (input.maxLength !== 1 || input.type === "password" || input.type === "email") continue;
    const parent = input.parentElement;
    const key = parent?.childElementCount === 1 ? parent.parentElement : parent;
    const group = groups.get(key ?? null) ?? [];
    group.push(input);
    groups.set(key ?? null, group);
  }
  const boxes = new Map<HTMLInputElement, HTMLInputElement[]>();
  for (const group of groups.values()) {
    if (group.length >= 4 && group.length <= 8) for (const input of group) boxes.set(input, group);
  }
  return boxes;
}

/** Whether an element can have a shadow root: a custom element or one of [SHADOW_HOSTS]. */
export function canHostShadow(element: Element): boolean {
  return element.localName.includes("-") || SHADOW_HOSTS.has(element.localName);
}

/** [target] when it's an input. */
export function inputOf(target: EventTarget | null | undefined): HTMLInputElement | null {
  return target instanceof Element && target.localName === "input" ? (target as HTMLInputElement) : null;
}

/** [target] when it's an input or a textarea. */
export function textFieldOf(target: EventTarget | null | undefined): TextField | null {
  return target instanceof Element && (target.localName === "input" || target.localName === "textarea")
    ? (target as TextField)
    : null;
}

/** The inputs of a form, with those outside it that name it in their `form` attribute. */
export function formInputs(form: HTMLFormElement): HTMLInputElement[] {
  return Array.from(form.elements).filter((element): element is HTMLInputElement => element.localName === "input");
}

/** All inputs under a root, through the shadow roots that [DetectOptions.shadowRootOf] reaches, in tree order. */
export function collectInputs(root: Document | ShadowRoot | Element, options: DetectOptions = {}): HTMLInputElement[] {
  return collectElements(root, (element): element is HTMLInputElement => element.localName === "input", options);
}

/** The elements under a root that [match] takes, through the shadow roots that [DetectOptions.shadowRootOf] reaches, in tree order. */
export function collectElements<T extends Element>(
  root: Document | ShadowRoot | Element,
  match: (element: Element) => element is T,
  options: DetectOptions = {},
): T[] {
  const shadowRootOf = options.shadowRootOf ?? ((element: Element) => element.shadowRoot);
  const result: T[] = [];
  const visit = (node: Document | ShadowRoot | Element) => {
    for (const element of Array.from(node.querySelectorAll("*"))) {
      if (element === options.ignore) continue;
      if (match(element)) result.push(element);
      if (canHostShadow(element)) {
        const shadow = shadowRootOf(element);
        if (shadow) visit(shadow);
      }
    }
  };
  visit(root);
  return result;
}

/** The form an input belongs to: its form, or else its document or shadow root. */
export function formRootOf(input: HTMLInputElement): FormRoot {
  return input.form ?? (input.getRootNode() as Document | ShadowRoot);
}

/**
 * Whether an input is a password field. Show/hide toggles turn one into a
 * text field: it stays one when it was a password field, or else, as a toggle
 * may put a new field in its place, by its hint and [words], its [describe].
 */
export function isPasswordField(input: HTMLInputElement, options: DetectOptions = {}, words?: string): boolean {
  if (input.type === "password") return true;
  if (input.type !== "text") return false;
  if (options.wasPassword?.(input)) return true;
  return isPasswordHint(autocompleteHint(autocompleteTokens(input))) && PASSWORD_WORDS.test(words ?? describe(input));
}

/**
 * Whether a form marks an email or username field `current-password` or
 * `new-password`. A page that marks an email field `new-password` uses the
 * token to keep the browser's autofill out: its password tokens say nothing
 * about its fields. Disabled fields count: a password step may still show the
 * account in one.
 */
function blindPasswordTokens(
  inputs: HTMLInputElement[],
  options: DetectOptions,
  wordsOf: (input: HTMLInputElement) => string,
): boolean {
  return inputs.some((input) => {
    if (!TEXT_TYPES.has(input.type) || isIgnored(input)) return false;
    if (!isPasswordHint(autocompleteHint(autocompleteTokens(input)))) return false;
    const words = wordsOf(input);
    if (isPasswordField(input, options, words)) return false;
    return input.type === "email" || (USERNAME_WORDS.test(words) && !PASSWORD_WORDS.test(words));
  });
}

/** Classifies the inputs of one form root, in tree order. */
export function classifyForm(
  root: FormRoot,
  inputs: HTMLInputElement[],
  options: DetectOptions = {},
): DetectedForm | null {
  const rendered = options.rendered ?? defaultRendered;
  const visible = inputs.filter((input) => isFillableType(input) && !isIgnored(input) && rendered(input));
  const tokens = new Map(visible.map((input) => [input, autocompleteTokens(input)]));
  const read = visible.map((input) => fieldHints(input));
  const words = new Map(visible.map((input, index) => [input, describe(input, read[index])]));
  const features = visible.map((input, index) => paymentFeatures(input, read[index], tokens.get(input)));
  const payment = classifyPayments(visible, features);
  // Shown already: no need to measure them again.
  const shown = { ...options, rendered: () => true };
  const fields = visible.filter(
    (input, index) =>
      claimOf(input, () => reservedForPayment(payment[index]!, tokens.get(input)!), shown, read[index]) === null,
  );
  if (fields.length === 0) return null;

  const webauthn = fields.filter((input) => tokens.get(input)!.includes("webauthn"));
  const boxes = otpBoxes(fields);

  const passwordFields = new Set(fields.filter((input) => isPasswordField(input, options, words.get(input))));
  const isPassword = (input: HTMLInputElement) => passwordFields.has(input);
  const tokenHints = new Map(fields.map((input) => [input, autocompleteHint(tokens.get(input)!)]));
  // Only a password field's token is ignored on such a form: without one, no scan.
  const blind =
    fields.some((input) => isPassword(input) && isPasswordHint(tokenHints.get(input)!)) &&
    blindPasswordTokens(inputs, options, (input) => words.get(input) ?? describe(input));
  const hints = new Map(
    fields.map((input) => {
      const hint = tokenHints.get(input)!;
      return [input, isPasswordHint(hint) && (blind || !isPassword(input)) ? null : hint];
    }),
  );
  const isOtp = (input: HTMLInputElement) =>
    !isPassword(input) && (boxes.has(input) || looksLikeOtp(input, hints.get(input)!, words.get(input)!));
  const passwords = preferWritable(fields.filter(isPassword));
  const otp = preferWritable(fields.filter(isOtp));

  const isUsernameCandidate = (input: HTMLInputElement) =>
    !isPassword(input) && !isOtp(input) && input.type !== "number" && !IGNORED_WORDS.test(words.get(input)!);
  const strongUsername = (input: HTMLInputElement) =>
    hints.get(input) === "username" ||
    hints.get(input) === "email" ||
    tokens.get(input)!.includes("webauthn") ||
    USERNAME_WORDS.test(words.get(input)!);

  const form: DetectedForm = {
    kind: "login",
    root,
    username: null,
    currentPassword: null,
    newPasswords: [],
    otp,
    ...(boxes.size ? { otpGroups: boxes } : {}),
    webauthn,
  };

  if (passwords.length === 0) {
    if (otp.length > 0) return { ...form, kind: "otp" };
    // A read-only username without a password shows the account, as on a
    // profile page: not a step to fill.
    const candidates = fields.filter((input) => !input.readOnly && isUsernameCandidate(input));
    const username =
      candidates.find((input) => hints.get(input) === "username") ??
      candidates.find((input) => tokens.get(input)!.includes("webauthn")) ??
      candidates.find(strongUsername);
    if (username === undefined) return null;
    // A username step has the username and little else, unlike a long form
    // that happens to ask for an email.
    const explicit = hints.get(username) === "username" || tokens.get(username)!.includes("webauthn");
    if (candidates.length > 2 && !explicit) return null;
    return { ...form, kind: "username", username };
  }

  const roleOf = (input: HTMLInputElement): "current-password" | "new-password" | null => {
    const hint = hints.get(input)!;
    if (isPasswordHint(hint)) return hint;
    const text = words.get(input)!;
    if (CURRENT_PASSWORD_WORDS.test(text)) return "current-password";
    if (NEW_PASSWORD_WORDS.test(text)) return "new-password";
    return null;
  };
  const roles = passwords.map(roleOf);

  if (passwords.length === 1) {
    if (roles[0] === "new-password") form.newPasswords = [passwords[0]!];
    else form.currentPassword = passwords[0]!;
  } else {
    const current = roles.indexOf("current-password");
    if (current >= 0) {
      form.currentPassword = passwords[current]!;
      form.newPasswords = passwords.filter((_, i) => i !== current);
    } else if (passwords.length >= 3) {
      // Current, new, confirmation.
      form.currentPassword = passwords[0]!;
      form.newPasswords = passwords.slice(1);
    } else {
      // A new password and its confirmation.
      form.newPasswords = passwords;
    }
  }

  // The username: by its hint, or else the last text field before the first
  // password. A read-only one, as the account shown on a password step, only
  // when no writable one is there.
  const firstPassword = passwords[0]!;
  const before = preferWritable(
    fields.filter(
      (input) =>
        isUsernameCandidate(input) &&
        (firstPassword.compareDocumentPosition(input) & Node.DOCUMENT_POSITION_PRECEDING) !== 0,
    ),
  );
  form.username =
    before.find((input) => hints.get(input) === "username") ??
    before.find((input) => hints.get(input) === "email") ??
    before.at(-1) ??
    null;

  if (form.newPasswords.length > 0) {
    form.kind = form.currentPassword !== null ? "change-password" : "new-password";
  } else {
    form.kind = form.username !== null ? "login" : "password";
  }
  return form;
}

/**
 * What the classifiers that go before the login one claim [input] as, in
 * order: a card field, by [isCard], then a key field (./keys.ts). A login
 * form never takes a claimed field, and the field's menu offers the claim.
 * [hints]: the field's, when read already.
 */
export function claimOf(
  input: TextField,
  isCard: (input: HTMLInputElement) => boolean,
  options: DetectOptions = {},
  hints?: FieldHint[],
): "card" | KeyRole | null {
  if (!isTextArea(input) && isCard(input)) return "card";
  return keyRole(input, options, hints);
}

/** Classifies the form of one input. */
export function detectFormOf(input: HTMLInputElement, options: DetectOptions = {}): DetectedForm | null {
  const root = formRootOf(input);
  // Outside a form: the inputs of its own tree only, not of shadow roots in it.
  const inputs = isElement(root)
    ? formInputs(root)
    : Array.from(root.querySelectorAll("input")).filter((it) => it.form === null);
  return classifyForm(root, inputs, options);
}

/** A signup can have an email and a separate account name, or ask for the email twice. */
export function isSignupEmail(form: DetectedForm | null, input: HTMLInputElement): boolean {
  return (
    form?.kind === "new-password" &&
    !input.disabled &&
    !input.readOnly &&
    !isIgnored(input) &&
    !input.multiple &&
    input.value === "" &&
    (input.type === "email" || (input.type === "text" && autocompleteHint(autocompleteTokens(input)) === "email"))
  );
}

/** The role of an input in its form, or `null` when Keyguard has nothing for it. */
export function roleIn(form: DetectedForm, input: HTMLInputElement): FieldRole | null {
  if (form.username === input) return "username";
  if (form.currentPassword === input) return "current-password";
  if (form.newPasswords.includes(input)) return "new-password";
  if (form.otp.includes(input)) return "otp";
  if (isSignupEmail(form, input)) return "email";
  return null;
}

/** All forms under a root, through reachable shadow roots, in tree order. */
export function detectForms(root: Document | ShadowRoot, options: DetectOptions = {}): DetectedForm[] {
  return classifyForms(collectInputs(root, options), options);
}

/** Reuse a document scan when callers also need non-input controls. */
export function classifyForms(inputs: HTMLInputElement[], options: DetectOptions): DetectedForm[] {
  const groups = new Map<FormRoot, HTMLInputElement[]>();
  for (const input of inputs) {
    const formRoot = formRootOf(input);
    const group = groups.get(formRoot) ?? [];
    group.push(input);
    groups.set(formRoot, group);
  }
  const forms: DetectedForm[] = [];
  for (const [formRoot, inputs] of groups) {
    const form = classifyForm(formRoot, inputs, options);
    if (form !== null) forms.push(form);
  }
  return forms;
}
