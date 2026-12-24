import type { PaymentRole } from "./paymentClassifier";
import { monthPart, yearPart } from "./paymentVocabulary";

export function zeroBasedMonths(options: HTMLOptionElement[]): boolean {
  return options.length === 12 && options.every((o, i) => Number(o.value) === i);
}

function caption(option: HTMLOptionElement): string {
  return (option.label || option.textContent || "")
    .toLowerCase()
    .normalize("NFD")
    .replace(/[\u0300-\u036f]/g, "")
    .replace(/^[\s-]+|[\s-]+$/g, "")
    .replace(/\s+/g, " ");
}

export function promptPart(option: HTMLOptionElement) {
  const text = caption(option).replace(/^(?:please )?(?:choose|select) (?:a )?/, "");
  if (monthPart.test(text)) return "month";
  if (yearPart.test(text)) return "year";
  return undefined;
}

// A first option can be a prompt even when it has a value. Require agreement
// between the value, the displayed prompt and the available choices.
export function selectPrompt(option: HTMLOptionElement, role: PaymentRole): boolean {
  if (option.index !== 0 || (role !== "month" && role !== "year" && role !== "brand")) return false;
  const select = option.closest("select");
  if (!select) return false;
  const label = caption(option);
  const value = option.value.trim().toLowerCase();
  if (
    !/^(?:0|-1|select|choose)?$/.test(value) &&
    value !== (option.label || option.textContent || "").trim().toLowerCase()
  )
    return false;
  const choices = Array.from(select.options)
    .slice(1)
    .filter((o) => !o.disabled && o.value !== "");
  // A blank zero might be January or an indexed year. Only the other values
  // can establish that zero lies outside this calendar.
  if (!label && value === "0") {
    if (role === "month") return choices.length === 12 && choices.every((o, i) => Number(o.value) === i + 1);
    return role === "year" && choices.length >= 2 && choices.every((o) => /^20\d{2}$/.test(o.value));
  }
  const generic = /^(?:please )?(?:select|choose)(?: one)?$/.test(label);
  if (role === "brand") {
    if (!generic && !/^(?:(?:please )?(?:select|choose) (?:a )?)?(?:credit )?card type$/.test(label)) return false;
    return choices.some((o) => /^(?:visa|master ?card|amex|american express|discover)$/i.test(caption(o)));
  }
  if (!generic && promptPart(option) !== role) return false;
  const valid = role === "month" ? /^(?:0?[1-9]|1[0-2])$/ : /^(?:20)?\d{2}$/;
  return choices.some((o) => valid.test(o.value) || valid.test(caption(o).split(/[\s-]/)[0]!));
}
