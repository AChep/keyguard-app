import { CallFailure } from "./calls";
import type { AppAccess } from "./pages";
import type { SignInOperation, SignInSelection } from "./signIn";

export interface FillOperation {
  tabId: number;
  sessionId: number | null;
  abort: AbortController;
}

type Owner = SignInOperation | (FillOperation & { kind: "direct" });

/** One selection or automatic step per tab. A new choice retires the previous one
 * synchronously, even when an old desktop request ignores cancellation. */
export class FillOperations {
  private readonly owners = new Map<number, Owner>();
  // A shortcut may only open a picker. It does not own the tab until it chooses a fill.
  private readonly shortcuts = new Map<number, SignInSelection>();

  constructor(private readonly app: Pick<AppAccess, "sessionId" | "snapshot">) {}

  statusChanged() {
    const { snapshot, sessionId } = this.app;
    // The shortcut itself may have started an unlock.
    const unlocking = snapshot.kind === "locked" && snapshot.unlocking;
    for (const shortcut of this.shortcuts.values())
      if (shortcut.sessionId !== sessionId || (snapshot.kind !== "unlocked" && !unlocking)) this.end(shortcut);
    for (const op of this.owners.values()) if (!this.current(op)) this.end(op);
  }

  get(tabId: number) {
    return this.owners.get(tabId);
  }

  *values() {
    yield* this.shortcuts.values();
    yield* this.owners.values();
  }

  park(shortcut: SignInSelection) {
    this.cancelShortcut(shortcut.tabId);
    this.shortcuts.set(shortcut.tabId, shortcut);
  }

  private cancelShortcut(tabId: number, except?: Owner) {
    const pending = this.shortcuts.get(tabId);
    if (pending === except) this.shortcuts.delete(tabId);
    else if (pending) this.end(pending);
  }

  activate(next: Owner) {
    // A user choice promotes its own parked shortcut and retires any other.
    if (next.kind === "selection" || next.kind === "direct") this.cancelShortcut(next.tabId, next);
    const previous = this.owners.get(next.tabId);
    this.owners.set(next.tabId, next);
    previous?.abort.abort();
  }

  current(op: Owner) {
    return (
      this.owners.get(op.tabId) === op &&
      !op.abort.signal.aborted &&
      // Phone fills own the tab, but are independent of the paired desktop session.
      ((op.kind === "selection" && op.phone) ||
        (this.app.snapshot.kind === "unlocked" && this.app.sessionId === op.sessionId))
    );
  }

  tabRemoved(tabId: number) {
    for (const op of [this.shortcuts.get(tabId), this.owners.get(tabId)]) if (op) this.end(op);
  }

  end(op: Owner) {
    if (this.shortcuts.get(op.tabId) === op) this.shortcuts.delete(op.tabId);
    else if (this.owners.get(op.tabId) === op) this.owners.delete(op.tabId);
    else return;
    op.abort.abort();
  }

  /** Direct writes have no follow-up step. Only generation can start with a locked vault. */
  async run<T>(
    tabId: number,
    action: (signal: AbortSignal) => Promise<T>,
    source: "vault" | "generate" = "vault",
  ): Promise<T> {
    if (source === "vault" && this.app.snapshot.kind !== "unlocked") throw new CallFailure("vault_locked");
    const op: Owner = { kind: "direct", tabId, sessionId: this.app.sessionId, abort: new AbortController() };
    this.activate(op);
    try {
      return await action(op.abort.signal);
    } finally {
      this.end(op);
    }
  }
}
