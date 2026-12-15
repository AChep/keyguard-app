// Some sites put the combobox role on a wrapper around the editable input.
function comboboxOf(field: HTMLInputElement) {
  return field.closest('[role="combobox"]');
}

export function comboboxExpanded(field: HTMLInputElement): boolean {
  return comboboxOf(field)?.getAttribute("aria-expanded") === "true";
}

/** Yield when the site's list opens. A later explicit click or shortcut can reopen Keyguard. */
export function watchCombobox(field: HTMLInputElement, signal: AbortSignal, dismiss: () => void) {
  const control = comboboxOf(field);
  if (!control) return;
  // A render that repeats the same value must not undo a user's explicit reopen.
  const observer = new MutationObserver((changes) => {
    if (control.getAttribute("aria-expanded") === "true" && changes.some((change) => change.oldValue !== "true"))
      dismiss();
  });
  observer.observe(control, { attributeFilter: ["aria-expanded"], attributeOldValue: true });
  signal.addEventListener("abort", () => observer.disconnect(), { once: true });
}
