// Automatic continuation accepts a narrower set of challenges than the manual OTP menu.
import { TOTP_WINDOW_MS, isToken, type ContentRequest } from "../page/messages";
import {
  canHostShadow,
  collectInputs,
  detectForms,
  formInputs,
  formRootOf,
  isElement,
  isFillableType,
  isPasswordField,
  USERNAME_WORDS,
  type DetectOptions,
  type FormRoot,
} from "./detect";
import {
  autocompleteHint,
  autocompleteTokens,
  describe,
  fieldHints,
  folded,
  identifier,
  normalized,
  referencedTexts,
} from "./fieldHints";
import { setFieldValue } from "./fill";
import { fieldExposure, opacityOf, parentOf, shownStyle, type Layout } from "./guards";

const SETTLE_MS = 100;

const AUTHENTICATOR =
  /(?:^|[^a-z])totp(?:[^a-z]|$)|authenticator|authentifizierungsapp|aplicacion-de-autenticacion|application-d.authentification|застосунк[уа]-автентифікації|認証アプリ/;
// An instruction can identify the source of a generic one-time-code field.
// Merely mentioning an app (for example in a help link) is insufficient.
const APP_INSTRUCTION =
  /^(?:enter|get)-(?:the-)?(?:authentication-)?code-(?:generated-by|from)-(?:your|the)-(?:two-factor-)?(?:authenticator|authentication)-app(?:-on-your-device)?[.:!]?$/;
const SETUP_CONTROL = /(?:^|-)t?otp-?(?:secret|key)(?:-|$)/i;
const HEADINGS = "h1, h2, h3, h4, h5, h6, [role=heading]";
const OTHER_CODE =
  /sms|e-?mail|text-message|phone|backup|recovery|rescue|enroll|set-?up|activation|configure|qr-?code|payment|billing|card|cvc|cvv|courriel|correo|telefon|резервн|пошту|налаштуван|メール|バックアップ|設定/;

/** Setup and fallback titles may also name the authenticator. */
const OTHER_AUTHENTICATOR_ACTION =
  /(?:^|[^a-z])(?:register|enable|add|connect|link|reset|activate|pair|pairing|unavailable|lost|can.t|cannot|instead|alternative)(?:[^a-z]|$)/;

interface Challenge {
  url: string;
  root: FormRoot;
  fields: readonly HTMLInputElement[];
  account: string;
  accountField?: HTMLInputElement;
}

interface StepOptions extends DetectOptions {
  doc: Document;
  layout: Layout;
  signal: AbortSignal;
  send(request: ContentRequest): Promise<unknown>;
}

function hints(input: HTMLInputElement, layout: Layout): string {
  const group = input.closest("fieldset, [role=group]");
  return folded(
    [
      describe(
        input,
        fieldHints(input, (element) => {
          const style = shownStyle(element, layout);
          return style !== null && opacityOf(element, layout, style) === 1;
        }),
      ),
      identifier(input.id),
      identifier(input.name),
      ...referencedTexts(input, "aria-describedby"),
      group?.querySelector(":scope > legend")?.textContent,
      group?.getAttribute("aria-label"),
      ...(group ? referencedTexts(group, "aria-labelledby") : []),
    ]
      .join(" ")
      .replace(/[\s_]+/g, "-"),
  );
}

/** Nearby headings can rule a challenge out. Look for positive evidence only next to the field or form. */
function authenticatorChallenge(root: FormRoot, fields: readonly HTMLInputElement[], layout: Layout): boolean {
  const words = fields.map((field) => hints(field, layout)).join(" ");
  if (OTHER_CODE.test(words)) return false;
  const first = fields[0]!;
  const form = isElement(root) ? root : null;
  // A form attribute can associate controls outside the form with an
  // unrelated heading. Leave those controls to an explicit fill.
  if (form && fields.some((field) => !form.contains(field))) return false;
  const anchor = form ? form.parentElement : first;
  const scope = anchor?.closest("section, main, dialog, [role=dialog]") ?? form?.parentNode ?? root;
  const boundary = form ?? first;
  for (const heading of scope.querySelectorAll(HEADINGS)) {
    // Fallback instructions below the form and inactive panels describe other challenges.
    if (!boundary.contains(heading) && !(boundary.compareDocumentPosition(heading) & Node.DOCUMENT_POSITION_PRECEDING))
      continue;
    const text = folded(normalized(heading.textContent));
    if (
      (OTHER_CODE.test(text) || (AUTHENTICATOR.test(text) && OTHER_AUTHENTICATOR_ACTION.test(text))) &&
      shownStyle(heading, layout)
    )
      return false;
  }
  if (AUTHENTICATOR.test(words)) return true;
  // A numeric field alone is too weak, even under an authenticator heading.
  if (!form || (fields.length === 1 && autocompleteHint(autocompleteTokens(first)) !== "otp")) return false;
  const lead = form.firstElementChild;
  const prompt =
    lead?.matches(HEADINGS) || (lead?.matches("p") && !lead.contains(first)) ? lead : form.previousElementSibling;
  if (!(prompt instanceof HTMLElement) || !prompt.matches(HEADINGS + ", p")) return false;
  const style = shownStyle(prompt, layout);
  if (!style || opacityOf(prompt, layout, style) < 1) return false;
  const text = folded(normalized(prompt.innerText));
  if (OTHER_CODE.test(text) || OTHER_AUTHENTICATOR_ACTION.test(text)) return false;
  if (prompt.localName === "p") {
    if (fields.length !== 1 || !APP_INSTRUCTION.test(text)) return false;
  } else if (!AUTHENTICATOR.test(text)) return false;
  return !OTHER_CODE.test(folded(normalized(form.innerText)));
}

/** Focus and key handlers can add another form anywhere in the document. */
function challenge(options: StepOptions, written: string[] = []): Challenge | null {
  const forms = detectForms(options.doc, options);
  if (forms.some((form) => form.currentPassword || form.newPasswords.length)) return null;
  const [form, other] = forms.filter((form) => form.otp.length);
  if (!form || other) return null;
  const first = form.otp[0]!;
  const fields = form.otpGroups?.get(first) ?? [first];
  if (
    fields.length !== form.otp.length ||
    fields.some(
      (field, i) =>
        field !== form.otp[i] ||
        field.value !== (written[i] ?? "") ||
        (i >= written.length && fieldExposure(field, options.layout) !== null),
    )
  )
    return null;
  if (!authenticatorChallenge(form.root, fields, options.layout)) return null;
  const inputs = (
    isElement(form.root) ? formInputs(form.root) : Array.from(form.root.querySelectorAll<HTMLInputElement>("input"))
  ).filter((input) => formRootOf(input) === form.root);
  // Enrollment pages also ask for an authenticator code. Inspect only the
  // names of setup controls, never their contents.
  if (
    inputs.some(
      (input) =>
        input.type === "hidden" &&
        (SETUP_CONTROL.test(identifier(input.name)) || SETUP_CONTROL.test(identifier(input.id))),
    )
  )
    return null;
  const accounts = inputs.filter(
    (input) =>
      !fields.includes(input) &&
      ["text", "email", "tel", "number"].includes(input.type) &&
      (input.type === "email" ||
        ["username", "email"].includes(autocompleteHint(autocompleteTokens(input)) ?? "") ||
        USERNAME_WORDS.test(describe(input))) &&
      options.layout.rendered(input),
  );
  if (accounts.length > 1 || accounts.some((input) => !input.value)) return null;
  return {
    root: form.root,
    fields,
    account: accounts[0]?.value ?? "",
    accountField: accounts[0],
    url: location.href,
  };
}

function sameChallenge(report: Challenge, current: Challenge | null): boolean {
  return (
    current !== null &&
    current.root === report.root &&
    current.url === report.url &&
    current.account === report.account &&
    current.accountField === report.accountField &&
    current.fields.length === report.fields.length &&
    report.fields.every((field, i) => field === current.fields[i])
  );
}

interface Attempt {
  id?: string;
  cancelled?: boolean;
  controller: AbortController;
  report?: Challenge;
  delivering?: boolean;
}

/** Only watches for reveals during a pending sign-in. An ordinary navigation keeps the background's attempt. */
export class TotpStepReporter {
  private attempt?: Attempt;
  private reveal?: IntersectionObserver;
  private changes?: MutationObserver;
  private readonly passwords = new Set<HTMLInputElement>();
  private timer?: ReturnType<typeof setTimeout>;

  constructor(private readonly options: StepOptions) {
    options.signal.addEventListener("abort", () => this.stop());
  }

  /** Record intervention immediately, but defer the lookup until the first fillable field. */
  prepareResume(): (enabled: Promise<boolean>, settledMs: number) => Promise<void> {
    const attempt = this.listen();
    if (this.options.doc.visibilityState !== "visible") this.cancel();
    return (enabled, settledMs) => this.resume(attempt, enabled, settledMs);
  }

  private async resume(attempt: Attempt, enabled: Promise<boolean>, settledMs: number): Promise<void> {
    if (this.options.signal.aborted || (this.attempt !== attempt && !attempt.cancelled)) return;
    const id = (await enabled) ? await this.options.send({ kind: "totp_pending" }) : null;
    if (this.attempt === attempt) {
      if (isToken(id)) this.observe(attempt, id, settledMs);
      else this.stop();
    } else if (attempt.cancelled && isToken(id) && !this.attempt) {
      void this.options.send({ kind: "totp_cancel", step: id });
    }
  }

  start(id: string): void {
    if (this.options.signal.aborted) return;
    this.stop();
    this.observe(this.listen(), id);
  }

  /** Interventions count while options and the pending step are still being read. */
  private listen(): Attempt {
    const controller = new AbortController();
    const attempt: Attempt = { controller };
    this.attempt = attempt;
    const { doc } = this.options;
    const listener = { capture: true, signal: controller.signal };
    const cancel = () => this.cancel();
    doc.addEventListener(
      "input",
      (event) => {
        const field = event.composedPath()[0];
        if (field instanceof HTMLInputElement && (field.type === "checkbox" || field.type === "radio")) return;
        if (event.isTrusted) cancel();
      },
      listener,
    );
    doc.addEventListener("paste", cancel, listener);
    doc.addEventListener(
      "keydown",
      (event) => {
        if (event.key === "Escape") cancel();
      },
      listener,
    );
    window.addEventListener("pagehide", () => this.stop(), listener);
    // Navigations dispatch pagehide first. A tab switch cancels the pending step.
    doc.addEventListener(
      "visibilitychange",
      () => {
        if (doc.visibilityState !== "visible") cancel();
      },
      listener,
    );
    return attempt;
  }

  private observe(attempt: Attempt, id: string, settledMs = 0): void {
    attempt.id = id;
    if (this.options.doc.visibilityState !== "visible") return this.cancel();
    const { controller } = attempt;
    const { doc } = this.options;
    const listener = { capture: true, signal: controller.signal };
    window.addEventListener("focus", () => this.changed(), listener);
    doc.addEventListener("focusin", () => this.changed(), listener);
    const expiry = setTimeout(() => this.stop(), TOTP_WINDOW_MS);
    controller.signal.addEventListener("abort", () => clearTimeout(expiry));
    // The ordinary page watcher reports additions. Here the old password
    // may disappear last, or CSS alone may expose an already mounted input.
    this.changes = new MutationObserver((records) => {
      let rescan = records.some((record) => record.type === "attributes");
      for (const input of this.passwords) {
        if (input.isConnected) continue;
        this.passwords.delete(input);
        const removal = records.find((record) => Array.from(record.removedNodes).some((node) => node.contains(input)));
        if (removal?.target instanceof Element) this.watchEmptyHost(removal.target, controller.signal);
        rescan = true;
      }
      if (rescan) this.changed();
    });
    if (typeof IntersectionObserver !== "undefined") {
      // The center may still be outside the viewport when the first edge appears.
      this.reveal = new IntersectionObserver(
        (entries) => {
          if (entries.some((entry) => entry.isIntersecting)) this.changed();
        },
        { threshold: [0, 0.5, 1] },
      );
    }
    this.changed(collectInputs(doc, this.options), settledMs);
  }

  /** Attaching a shadow root emits no mutation. When the password step left
   * an empty container, the replacement can reveal itself by resizing it. */
  private watchEmptyHost(host: Element, signal: AbortSignal) {
    if (typeof ResizeObserver === "undefined" || !host.isConnected || host.childElementCount || !canHostShadow(host))
      return;
    const observer = new ResizeObserver(() => {
      const root = this.options.layout.shadowRoot(host);
      if (!root && host.isConnected && !host.childElementCount) return;
      observer.disconnect();
      if (root && !signal.aborted) this.changed(collectInputs(root, this.options));
    });
    signal.addEventListener("abort", () => observer.disconnect(), { once: true });
    observer.observe(host);
  }

  cancel(): void {
    if (!this.attempt) return;
    this.attempt.cancelled = true;
    const step = this.attempt.id;
    this.stop();
    if (step) void this.options.send({ kind: "totp_cancel", step });
  }

  private stop(): void {
    this.attempt?.controller.abort();
    this.attempt = undefined;
    this.passwords.clear();
    this.changes?.disconnect();
    this.changes = undefined;
    this.reveal?.disconnect();
    this.reveal = undefined;
    clearTimeout(this.timer);
    this.timer = undefined;
  }

  changed(inputs: readonly HTMLInputElement[] = [], settledMs = 0): void {
    const attempt = this.attempt;
    if (!attempt?.id || attempt.report) return;
    for (const input of inputs) {
      if (!isFillableType(input)) continue;
      const exposure = fieldExposure(input, this.options.layout);
      const hidden = exposure === "field_hidden" || exposure === "field_off_screen";
      if (hidden) this.reveal?.observe(input);
      if (isPasswordField(input, this.options)) this.passwords.add(input);
      else if (!hidden) continue;
      // Observe only these paths, never all attribute edits in the page.
      for (let node: Element | null = input; node; node = parentOf(node)) {
        if (node.parentNode instanceof ShadowRoot) this.changes?.observe(node.parentNode, { childList: true });
        this.changes?.observe(node, {
          attributes: true,
          attributeFilter: ["class", "style", "hidden"],
          childList: true,
        });
      }
    }
    // The page watcher already waited for this batch. A field added near
    // the end of the batch still needs the rest of its settling time.
    if (this.timer === undefined)
      this.timer = setTimeout(
        () => {
          this.timer = undefined;
          void this.report(attempt);
        },
        Math.max(0, SETTLE_MS - settledMs),
      );
  }

  private visible(): boolean {
    const { doc } = this.options;
    return doc.visibilityState === "visible" && doc.hasFocus();
  }

  private async report(attempt: Attempt): Promise<void> {
    if (attempt !== this.attempt || !attempt.id || attempt.report || !this.visible()) return;
    const target = challenge(this.options);
    if (!target) return;
    attempt.report = target;
    try {
      await this.options.send({
        kind: "totp_step",
        step: attempt.id,
        url: target.url,
        ...(target.account ? { account: target.account } : {}),
      });
    } finally {
      if (this.attempt === attempt) this.stop();
    }
  }

  /** Recheck the exact controls after the desktop reply, then stop on the first change during input events. */
  async fill(step: string, code: string): Promise<boolean> {
    const attempt = this.attempt;
    const report = attempt?.report;
    if (!report || !attempt || attempt.delivering || step !== attempt.id || !code || !this.visible()) return false;
    attempt.delivering = true;
    if (!sameChallenge(report, challenge(this.options))) return false;
    const { fields } = report;
    const values = fields.length === 1 ? [code] : Array.from(code);
    if (
      fields.length !== values.length ||
      fields.some((field, i) => field.maxLength >= 0 && field.maxLength < values[i]!.length)
    )
      return false;
    const written: string[] = [];
    for (const [i, field] of fields.entries()) {
      const value = values[i]!;
      const check = () =>
        this.attempt !== attempt ||
        !this.visible() ||
        (field.maxLength >= 0 && field.maxLength < value.length) ||
        !sameChallenge(report, challenge(this.options, written))
          ? "field_gone"
          : null;
      if (fieldExposure(field, this.options.layout) || (await setFieldValue(field, value, check))) return false;
      written.push(value);
    }
    return true;
  }
}
