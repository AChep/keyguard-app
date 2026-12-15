// Build document-local card groups and recheck their controls as the page reacts to filling.
import { collectElements, isIgnored, type DetectOptions } from "./detect";
import { autocompleteTokens, type FieldControl } from "./fieldHints";
import { paymentContainer, paymentRoles, zeroBasedMonths } from "./paymentContext";
import {
  decidePayment,
  explicitPaymentRole,
  paymentFeatures,
  paymentRole,
  paymentSection,
  type PaymentRole,
} from "./paymentClassifier";
import { fieldShown, frameExposure, opacityOf, type Layout } from "./guards";
import { setFieldValue } from "./fill";
import {
  MAX_CARD_DEPTH,
  randomToken,
  sameCardGroup,
  type CardGroup,
  type CardReport,
  type DocumentResult,
} from "../page/messages";
import { CARD_FIELDS, type CardField, type CardValues } from "../protocol/messages";

const identifiers = new WeakMap<Node, string>();
function id(node: Node): string {
  let token = identifiers.get(node);
  if (!token) {
    token = randomToken();
    identifiers.set(node, token);
  }
  return token;
}

function indexOfFrame(parent: Window, child: Window | null): number {
  for (let i = 0; i < parent.length; i++) if (parent[i] === child) return i;
  return -1;
}

// A zero value may represent January or the first year in an indexed list.
// Only treat it as a blank prompt if the other values establish a calendar.
function expiryPrompt(option: HTMLOptionElement, role: PaymentRole): boolean {
  if ((role !== "month" && role !== "year") || option.index !== 0) return false;
  const label = (option.label || option.textContent || "").trim().toLowerCase();
  const value = option.value.trim().toLowerCase();
  if (label === role && value === role) return true;
  if (label || value !== "0") return false;
  const select = option.closest("select");
  if (!select) return false;
  const options = Array.from(select.options).slice(1);
  return role === "month"
    ? options.length === 12 && options.every((o, i) => Number(o.value) === i + 1)
    : options.length >= 2 && options.every((o) => /^20\d{2}$/.test(o.value));
}

function empty(input: FieldControl, role: PaymentRole): boolean {
  if (input.value.trim() === "") return true;
  if (!(input instanceof HTMLSelectElement)) return false;
  const selected = input.selectedOptions[0];
  return !!selected && (selected.disabled || expiryPrompt(selected, role));
}

function hiddenNumberCopy(input: FieldControl, layout: Layout): boolean {
  if (opacityOf(input, layout) === 0) return true;
  if (input.getAttribute("aria-hidden") !== "true" || input.tabIndex !== -1) return false;
  const { width, height } = layout.rect(input);
  return width <= 1 && height <= 1;
}

// Some month pickers become editable on focus. setFieldValue still requires
// a writable, visible input after focus and again after the key handlers.
function monthPicker(input: FieldControl): boolean {
  return (
    input instanceof HTMLInputElement &&
    input.type === "text" &&
    input.getAttribute("role") === "combobox" &&
    explicitPaymentRole(autocompleteTokens(input)) === "month"
  );
}

function roles(role: PaymentRole): CardField[] {
  if (role === "given" || role === "family") return ["name"];
  return role === "expiry" ? ["month", "year"] : [role];
}

function numberSegment(input: FieldControl): input is HTMLInputElement {
  return input instanceof HTMLInputElement && [4, 5, 6].includes(input.maxLength);
}

function supportedSegments(segments: HTMLInputElement[]): boolean {
  if (!segments.length) return true;
  const sizes = segments.map((input) => input.maxLength).join("-");
  return sizes === "4-4-4-4" || sizes === "4-6-5";
}

interface LocalGroup {
  report: CardGroup;
  controls: Map<FieldControl, PaymentRole>;
  segments: HTMLInputElement[];
}

/** Stable ids bind a proposal to the exact elements, including across the desktop prompt. */
export class CardDocument {
  constructor(
    private readonly doc: Document,
    private readonly detect: DetectOptions,
    private readonly layout: Layout,
  ) {}

  /** Use the same context as the popup for ambiguous numbers, names and codes. */
  isCardField(input: HTMLInputElement): boolean {
    const features = paymentFeatures(input);
    if (decidePayment(features).role) return true;
    if (!features.generic && !features.contextual.length && !features.dateInput) return false;
    return this.groups(input).some((group) => group.report.focused && group.report.fields.number);
  }

  private buckets(): Map<string, FieldControl[]> {
    const controls = collectElements(
      this.doc,
      (e): e is FieldControl => e.localName === "input" || e.localName === "select",
      this.detect,
    );
    const buckets = new Map<string, FieldControl[]>();
    for (const input of controls) {
      if (isIgnored(input) || input.disabled || !this.layout.rendered(input)) continue;
      const section = paymentSection(autocompleteTokens(input));
      const key = id(paymentContainer(input)) + section;
      const bucket = buckets.get(key) ?? [];
      bucket.push(input);
      buckets.set(key, bucket);
    }
    return buckets;
  }

  // Focus or key handlers can reveal an address field or replace a neighboring card field.
  private contextualRole(input: FieldControl): PaymentRole | null {
    for (const inputs of this.buckets().values()) {
      const index = inputs.indexOf(input);
      if (index >= 0) return paymentRoles(inputs)[index] ?? null;
    }
    return null;
  }

  private groups(focused: Element | null): LocalGroup[] {
    const result: LocalGroup[] = [];
    for (const inputs of this.buckets().values()) {
      const group = this.group(inputs, focused);
      if (group) result.push(group);
    }
    return result;
  }

  private group(inputs: FieldControl[], focused: Element | null): LocalGroup | null {
    const detected = paymentRoles(inputs);
    const fields: CardGroup["fields"] = {};
    const controls = new Map<FieldControl, PaymentRole>();
    const segments: HTMLInputElement[] = [];
    const inferred = new Set<CardField>();
    const parts: string[] = [];
    let numberMirror = false;
    for (const [index, input] of inputs.entries()) {
      const role = detected[index];
      if (!role) continue;
      const marked = explicitPaymentRole(autocompleteTokens(input)) === role;
      const blank = empty(input, role);
      if (!blank || fieldShown(input, this.layout, role === "month" && monthPicker(input)) !== null) {
        if (role !== "number") continue;
        // A hosted field can have a single hidden copy of the card number.
        const win = this.doc.defaultView!;
        if (numberMirror || win === win.top || !marked || !blank || !hiddenNumberCopy(input, this.layout)) return null;
        numberMirror = true;
        continue;
      }

      const splitName = role === "given" || role === "family";
      const segment = role === "number" && numberSegment(input);
      if (segment) {
        if (segments.length && segments.at(-1) !== inputs[index - 1]) return null;
        segments.push(input);
      }
      if (splitName) {
        const previous = Array.from(controls.values());
        if (previous.includes(role) || previous.includes("name")) return null;
      }
      if (splitName || segment) parts.push(id(input));
      for (const key of roles(role)) {
        if (fields[key] && !splitName && !(segment && segments.length > 1)) return null;
        if (!marked) inferred.add(key);
        fields[key] ??= id(input);
      }
      controls.set(input, role);
    }

    // Only one explicit non-number control may accompany a hidden copy.
    if (numberMirror && (controls.size !== 1 || fields.number || inferred.size)) return null;
    const first = controls.keys().next().value;
    if (!first || !supportedSegments(segments)) return null;
    return {
      report: {
        id: id(paymentContainer(first)),
        fields,
        ...(parts.length ? { parts } : {}),
        explicit: CARD_FIELDS.filter((key) => fields[key] && !inferred.has(key)).sort(),
        focused: inputs.some((input) => input === focused && controls.has(input)),
      },
      controls,
      segments,
    };
  }

  report(focused: Element | null): CardReport | null {
    const win = this.doc.defaultView!;
    if (win.location.protocol !== "https:") return null;
    const path: number[] = [];
    for (let current: Window = win; current !== win.top; current = current.parent) {
      if (path.length >= MAX_CARD_DEPTH) return null;
      const index = indexOfFrame(current.parent, current);
      if (index < 0) return null;
      path.unshift(index);
    }
    const children: CardReport["children"] = [];
    if (path.length < MAX_CARD_DEPTH) {
      for (const frame of collectElements(
        this.doc,
        (e): e is HTMLIFrameElement => e.localName === "iframe",
        this.detect,
      )) {
        const url = URL.parse(frame.src);
        if (url?.protocol !== "https:" || frame.hasAttribute("srcdoc")) continue;
        const rect = this.layout.rect(frame);
        if (
          rect.width < 4 ||
          rect.height < 4 ||
          !frameExposure(frame, { x: rect.width / 2, y: rect.height / 2 }, this.layout, this.doc)
        )
          continue;
        const parent = paymentContainer(frame);
        children.push({
          index: indexOfFrame(win, frame.contentWindow),
          id: id(frame),
          // Unrelated frames sharing only the document must never combine.
          group: id(parent === frame.getRootNode() ? frame : parent),
          origin: url.origin,
        });
      }
    }
    return { path, groups: this.groups(focused).map(({ report }) => report), children };
  }

  async fill(expected: CardGroup, values: CardValues): Promise<DocumentResult> {
    const group = this.groups(null).find(({ report }) => sameCardGroup(report, expected));
    if (!group) return { ok: false, reason: "field_gone" };
    const lengths = group.segments.map((input) => input.maxLength);
    if (lengths.length && lengths.reduce((total, n) => total + n, 0) !== values.number?.length)
      return { ok: false, reason: "card_incomplete" };
    let offset = 0;
    let incomplete = false;
    for (const [input, role] of group.controls) {
      const explicit = roles(role).some((key) => expected.explicit.includes(key));
      const valid = (beforeFocus = false) =>
        empty(input, role) &&
        !isIgnored(input) &&
        fieldShown(input, this.layout, beforeFocus && role === "month" && monthPicker(input)) === null &&
        id(paymentContainer(input)) === expected.id &&
        (!explicit || explicitPaymentRole(autocompleteTokens(input)) === role) &&
        (explicit ? paymentRole(input) : this.contextualRole(input)) === role &&
        group.segments.every((part, i) => part.maxLength === lengths[i]);
      if (!valid(true)) return { ok: false, reason: "card_incomplete" };
      let value = cardValue(input, role, values);
      if (role === "number" && input instanceof HTMLInputElement && group.segments.length) {
        value = values.number!.slice(offset, offset + input.maxLength);
        offset += input.maxLength;
      }
      if (!value) {
        incomplete = true;
        continue;
      }
      if (input instanceof HTMLSelectElement) {
        input.focus({ preventScroll: true });
        if (!valid() || cardValue(input, role, values) !== value) return { ok: false, reason: "card_incomplete" };
        const setter = Object.getOwnPropertyDescriptor(HTMLSelectElement.prototype, "value")!.set!;
        setter.call(input, value);
        input.dispatchEvent(new Event("input", { bubbles: true, composed: true }));
        input.dispatchEvent(new Event("change", { bubbles: true }));
      } else {
        const refusal = await setFieldValue(input, value, () => (valid() ? null : "field_gone"));
        if (refusal) return { ok: false, reason: refusal };
      }
      if (!input.value || (role === "number" && input.value.replace(/[\s-]/g, "") !== value)) incomplete = true;
    }
    return incomplete ? { ok: false, reason: "card_incomplete" } : { ok: true };
  }
}

function network(text: string | null | undefined): string | undefined {
  const key = text?.toLowerCase().replace(/[^a-z0-9]/g, "");
  if (key === "americanexpress" || key === "amex") return "amex";
  if (key === "mastercard" || key === "mc") return "mastercard";
  return key;
}

const monthNames = "january february march april may june july august september october november december".split(" ");

/** Select by label first, so a zero-based month value still selects the month the user sees. */
export function cardValue(input: FieldControl, role: PaymentRole, values: CardValues): string | null {
  const month = /^(?:0?[1-9]|1[0-2])$/.test(values.month ?? "") ? values.month!.padStart(2, "0") : null;
  const year = /^(?:\d{2}|\d{4})$/.test(values.year ?? "") ? values.year!.padStart(4, "20") : null;
  if (input instanceof HTMLSelectElement) {
    const options = Array.from(input.options).filter((o) => !o.disabled && o.value !== "" && !expiryPrompt(o, role));
    if (role === "brand") {
      const brand = network(values.brand);
      if (!brand) return null;
      const matches = options.filter((o) => network(o.label || o.textContent) === brand || network(o.value) === brand);
      return matches.length === 1 ? matches[0]!.value : null;
    }
    const matches = (text: string) => {
      if (role !== "month") return !!year && (text === year || text === year.slice(-2));
      if (!month) return false;
      if (/^\d{1,2}$/.test(text)) return Number(text) === Number(month);
      const name = monthNames[Number(month) - 1]!;
      const label = text.toLowerCase().replace(/\.$/, "");
      return label === name || label === name.slice(0, 3);
    };
    const byLabel = options.filter((o) => matches((o.label || o.textContent || "").trim().split(/\s|-/)[0]!));
    if (byLabel.length) return byLabel.length === 1 ? byLabel[0]!.value : null;
    if (role === "month" && month && zeroBasedMonths(options)) return options[Number(month) - 1]!.value;
    const byValue = options.filter((o) => matches(o.value));
    return byValue.length === 1 ? byValue[0]!.value : null;
  }
  const hint = input.placeholder
    .toLowerCase()
    .replaceAll(/\s/g, "")
    .replaceAll("м", "m")
    .replace(/^(?:aa(?=[./-]?yy)|ll(?=[./-]?aa))/, "mm")
    .replace(/aa|jj|rr|рр|гг/g, "yy");
  const max = input.maxLength;
  let value: string | null;
  switch (role) {
    case "number":
      value = values.number ?? null;
      break;
    case "brand":
      value = values.brand ?? null;
      break;
    case "given":
    case "family": {
      const names = values.name?.trim().split(/\s+/);
      if (!names || names.length < 2) return null;
      value = role === "given" ? names.slice(0, -1).join(" ") : names.at(-1)!;
      break;
    }
    case "name":
      value = values.name ?? null;
      break;
    case "code":
      value = /^\d{3,4}$/.test(values.code ?? "") ? values.code! : null;
      break;
    case "month":
      value = month;
      break;
    case "year":
      value = year && (max === 2 || hint === "yy" ? year.slice(-2) : year);
      break;
    case "expiry": {
      if (!month || !year) return null;
      // Browsers without a month picker expose type="month" as a text input.
      if (input.getAttribute("type")?.toLowerCase() === "month") {
        value = year + "-" + month;
        break;
      }
      const pattern = /^(mm|yy(?:yy)?)([./-]?)(mm|yy(?:yy)?)$/.exec(hint);
      const full = pattern ? hint.includes("yyyy") : max === 7 || max === 6;
      const separator = pattern?.[2] ?? (max === 4 || max === 6 ? "" : "/");
      const parts = [month, full ? year : year.slice(-2)];
      value = (pattern?.[1]?.startsWith("y") ? parts.reverse() : parts).join(separator);
    }
  }
  return value && (max < 0 || value.length <= max) ? value : null;
}
