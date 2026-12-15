import { randomToken, type ContentRequest, type FieldRole } from "../page/messages";
import type { DetectedForm } from "./detect";
import { comboboxExpanded, watchCombobox } from "./combobox";

interface Attempt {
  field: HTMLInputElement;
  abort: AbortController;
  id?: string;
}

export type MenuTarget = { role: FieldRole; webauthn: boolean; form: DetectedForm | null };

/** One attempt per focus event. Layout and icon refreshes never schedule a second one. */
export class AutoMenuController {
  private pending?: Attempt;

  constructor(
    private readonly send: (message: ContentRequest) => Promise<unknown>,
    private readonly eligible: (field: HTMLInputElement) => MenuTarget | null,
    private readonly open: (field: HTMLInputElement, id: string, target: MenuTarget) => void,
  ) {}

  get pendingField() {
    return this.pending?.field;
  }

  focus(field: HTMLInputElement) {
    this.cancel();
    if (field.value || field.readOnly || field.disabled || comboboxExpanded(field)) return;
    const attempt: Attempt = { field, abort: new AbortController() };
    this.pending = attempt;
    const { signal } = attempt.abort;
    const cancel = () => this.cancel();
    const win = field.ownerDocument.defaultView!;
    field.addEventListener("blur", cancel, { signal });
    field.addEventListener("input", cancel, { signal });
    win.addEventListener("blur", cancel, { signal });
    win.addEventListener("pagehide", cancel, { signal });
    watchCombobox(field, signal, cancel);
    const timer = setTimeout(() => void this.prepare(attempt), 150);
    signal.addEventListener("abort", () => clearTimeout(timer));
  }

  private async prepare(attempt: Attempt) {
    const { field } = attempt;
    const target = this.eligible(field);
    if (!target || field.value || comboboxExpanded(field)) return this.cancel();
    const { role, webauthn } = target;
    const url = field.ownerDocument.URL;
    const id = randomToken();
    attempt.id = id;
    const available = await this.send({ kind: "menu_prepare", id, url, role, webauthn });
    if (attempt !== this.pending) return;
    if (available !== true) {
      this.take(field);
      return;
    }
    const current = this.eligible(field);
    if (
      field.value ||
      comboboxExpanded(field) ||
      field.ownerDocument.URL !== url ||
      current?.role !== role ||
      current.webauthn !== webauthn
    )
      return this.cancel();
    this.take(field);
    this.open(field, id, current);
  }

  /** A click or keyboard open can promote an in-flight lookup. */
  take(field: HTMLInputElement) {
    const pending = this.pending;
    if (!pending || pending.field !== field) return;
    this.pending = undefined;
    pending.abort.abort();
    return pending.id;
  }

  cancel() {
    if (!this.pending) return;
    const id = this.take(this.pending.field);
    if (id) void this.send({ kind: "menu_cancel", id });
  }
}
