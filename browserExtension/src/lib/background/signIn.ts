// One sign-in per tab. The last confirmed fill outlives its automatic steps.
// Only the content script knows the fields. Only the desktop can release values.
import {
  TOTP_WINDOW_MS,
  type DocumentResult,
  type FillCommand,
  type FillTarget,
  type MenuItem,
} from "../page/messages";
import { fillValues, privateWindow, type FramePage, type SuggestItem } from "../protocol/messages";
import { ProtocolError } from "../protocol/session";
import { originOf, webUrl, type FrameRef, type TabInfo } from "./frames";
import type { PageDeps } from "./pages";

/** Prefer the last login in this tab for five minutes. */
export const CONTINUE_WINDOW_MS = 5 * 60_000;
/** Time after a username-only fill in which a report may claim the password. */
export const PASSWORD_STEP_WINDOW_MS = 2 * 60_000;

interface RecentFill {
  handle: string;
  totp: MenuItem | null;
  origin: string;
  at: number;
  sessionId: number | null;
}

interface Operation {
  tabId: number;
  sessionId: number | null;
  abort: AbortController;
}

/** Identifies a user action from before its first guard, tab lookup or probe. */
export interface SignInSelection extends Operation {
  kind: "selection";
  allowOtp: boolean;
}

interface PendingStep extends Operation {
  login: RecentFill;
  deadline: number;
}

interface PasswordStep extends PendingStep {
  kind: "waiting-password" | "filling-password";
  username: string;
  allowOtp: boolean;
}

interface TotpStep extends PendingStep {
  kind: "waiting-totp" | "filling-totp";
  id: string;
}

type Step = PasswordStep | TotpStep;

interface Delivery {
  pageOf(frame: FrameRef): Promise<FramePage>;
  fill(frame: FrameRef, command: FillCommand): Promise<Extract<DocumentResult, { ok: true }>>;
  copyTotp(code?: string): void;
  now(): number;
  randomToken(): string;
}

/** Of a login that a fill remembers, what the menu shows. */
export function toMenuItem(item: MenuItem): MenuItem {
  return {
    handle: item.handle,
    ...(item.icon && { icon: item.icon }),
    name: item.name,
    ...(item.username !== undefined ? { username: item.username } : {}),
    account: item.account,
    has_totp: item.has_totp,
    reprompt: item.reprompt,
    matched: item.matched,
    ...(item.favorite ? { favorite: true } : {}),
  };
}

/** Whether two usernames name the same account: as typed, the case and the spaces around may differ. */
function sameAccount(a: string, b: string): boolean {
  return a.trim().toLowerCase() === b.trim().toLowerCase();
}

export class SignInCoordinator {
  private readonly recent = new Map<number, RecentFill>();
  private readonly active = new Map<number, SignInSelection | Step>();
  // A shortcut might just open a picker. It must not disarm a step until it chooses a fill.
  private readonly shortcuts = new Map<number, SignInSelection>();

  constructor(
    private readonly deps: Pick<PageDeps, "app" | "tabs" | "options" | "tab">,
    private readonly delivery: Delivery,
  ) {}

  /** Newer choices win even if an older guard, app reply or document acknowledgement arrives last. */
  async select(
    tabId: number,
    source: "menu" | "popup" | "shortcut",
    action: (selection: SignInSelection) => Promise<void>,
  ): Promise<void> {
    const selection: SignInSelection = {
      kind: "selection",
      tabId,
      sessionId: this.deps.app.sessionId,
      abort: new AbortController(),
      allowOtp: true,
    };
    this.shortcuts.get(tabId)?.abort.abort();
    if (source === "shortcut") this.shortcuts.set(tabId, selection);
    else this.activate(selection);
    try {
      await action(selection);
    } finally {
      if (this.shortcuts.get(tabId) === selection) this.shortcuts.delete(tabId);
      this.end(selection);
    }
  }

  private activate(next: SignInSelection | Step): void {
    const previous = this.active.get(next.tabId);
    this.active.set(next.tabId, next);
    previous?.abort.abort();
  }

  private end(op: Operation): void {
    if (this.active.get(op.tabId) !== op) return;
    this.active.delete(op.tabId);
    op.abort.abort();
  }

  private beginFill(selection: SignInSelection, signal?: AbortSignal): AbortSignal {
    if (selection.abort.signal.aborted || signal?.aborted || selection.sessionId !== this.deps.app.sessionId)
      throw new ProtocolError("cancelled");
    if (this.shortcuts.get(selection.tabId) === selection) {
      this.shortcuts.delete(selection.tabId);
      this.activate(selection);
    }
    return signal ? AbortSignal.any([selection.abort.signal, signal]) : selection.abort.signal;
  }

  statusChanged(): void {
    const { sessionId, snapshot } = this.deps.app;
    for (const op of this.active.values()) if (snapshot.kind !== "unlocked" || sessionId !== op.sessionId) this.end(op);
    // The shortcut itself may have started an unlock.
    const unlocking = snapshot.kind === "locked" && snapshot.unlocking;
    for (const shortcut of this.shortcuts.values())
      if (sessionId !== shortcut.sessionId || (snapshot.kind !== "unlocked" && !unlocking)) shortcut.abort.abort();
    for (const [tabId, login] of this.recent) {
      if (sessionId !== login.sessionId) this.recent.delete(tabId);
      // The handle survives a lock in the same session, but its private image does not.
      else if (snapshot.kind !== "unlocked" && login.totp) delete login.totp.icon;
    }
  }

  tabRemoved(tabId: number): void {
    this.shortcuts.get(tabId)?.abort.abort();
    this.shortcuts.delete(tabId);
    const op = this.active.get(tabId);
    if (op) this.end(op);
    this.recent.delete(tabId);
  }

  /** Disabling OTP leaves the password step and the manual menu available. */
  cancelTotpSteps(): void {
    for (const shortcut of this.shortcuts.values()) shortcut.allowOtp = false;
    for (const op of this.active.values()) {
      if ("allowOtp" in op) op.allowOtp = false;
      else this.end(op);
    }
  }

  private lastFill(tabId: number, url: string, windowMs: number): RecentFill | null {
    const login = this.recent.get(tabId);
    if (!login) return null;
    const age = this.delivery.now() - login.at;
    if (login.sessionId !== this.deps.app.sessionId || age > Math.max(TOTP_WINDOW_MS, CONTINUE_WINDOW_MS)) {
      this.recent.delete(tabId);
      return null;
    }
    return age <= windowMs && login.origin === originOf(url) ? login : null;
  }

  /**
   * [items], the matches for [url], with the login used last first, and its
   * handle. That's the login filled on the tab within CONTINUE_WINDOW_MS, as
   * on the next step of a sign-in, or else the app's `last_used` item, used
   * last on this device. The tab's own fill wins: two tabs may sign in to two
   * accounts of a site. Only reorders: one that [items] lacks isn't added.
   */
  lastFirst<T extends Pick<SuggestItem, "handle" | "last_used">>(
    tabId: number,
    url: string,
    items: readonly T[],
  ): { items: T[]; last: string | null } {
    const handle = this.lastFill(tabId, url, CONTINUE_WINDOW_MS)?.handle;
    const last = items.find((item) => item.handle === handle) ?? items.find((item) => item.last_used === true);
    if (last === undefined) return { items: [...items], last: null };
    return { items: [last, ...items.filter((item) => item !== last)], last: last.handle };
  }

  /** The item of a login fill on this tab within TOTP_WINDOW_MS, for "Fill TOTP": only one with a TOTP. */
  rememberedTotp(frame: FrameRef): MenuItem | null {
    return this.lastFill(frame.tabId, frame.url, TOTP_WINDOW_MS)?.totp ?? null;
  }

  /** Explicit code fills use the normal, interactive request. */
  async manualTotp(
    selection: SignInSelection,
    frame: FrameRef,
    handle: string,
    target: FillTarget,
    caller: AbortSignal,
  ) {
    const signal = this.beginFill(selection, caller);
    const page = await this.delivery.pageOf(frame);
    if (signal.aborted || !this.current(selection)) return;
    const { code } = await this.deps.app.request("totp", { handle, ...page }, signal);
    if (!signal.aborted && this.current(selection))
      await this.delivery.fill(frame, { kind: "fill_totp", target, code });
  }

  async login(
    selection: SignInSelection,
    frame: FrameRef,
    handle: string,
    item: MenuItem | undefined,
    target: FillTarget,
    caller?: AbortSignal,
  ) {
    const signal = this.beginFill(selection, caller);
    await this.fillLogin(selection, frame, handle, item, target, signal);
  }

  private current(op: SignInSelection | Step): boolean {
    if (this.active.get(op.tabId) !== op || op.sessionId !== this.deps.app.sessionId) return false;
    if (op.kind !== "selection" && this.delivery.now() > op.deadline) {
      this.end(op);
      return false;
    }
    return true;
  }

  /** Both an explicit login and the password step can start a fresh OTP window. */
  private async fillLogin(
    op: SignInSelection | PasswordStep,
    frame: FrameRef,
    handle: string,
    item: MenuItem | undefined,
    target: FillTarget,
    signal: AbortSignal,
    step?: string,
  ): Promise<void> {
    const page = await this.delivery.pageOf(frame);
    if (signal.aborted || !this.current(op)) return;
    const response = await this.deps.app.request("fill", { handle, ...page, totp: true }, signal);
    if (signal.aborted || !this.current(op)) return;
    const actions = await this.afterLogin(frame, item);
    if (op.kind === "filling-password" && !(await this.activeTabWith(frame, "fillPasswordStep"))) return;
    if (signal.aborted || !this.current(op)) return;
    // The desktop authorizes an explicit fill. Automatic work also needs an unlocked snapshot.
    const unlocked = this.deps.app.snapshot.kind === "unlocked";
    if (step && !unlocked) return;
    const values = fillValues(step ? { password: response.password } : response);
    if (!unlocked || !op.allowOtp) delete actions.otpAttempt;
    // A successful fill closes the inline menu. Only the operation and the
    // origin watch, not the menu port, govern the acknowledgement.
    const watch = actions.otpAttempt ? this.deps.tabs.watch(frame.tabId, frame.url) : undefined;
    if (watch) op.abort.signal.addEventListener("abort", watch.stop, { once: true });
    try {
      const result = await this.delivery.fill(frame, {
        kind: "fill",
        target,
        ...(step ? { step } : {}),
        ...values,
        ...actions,
      });
      if (!this.current(op)) return;
      const login: RecentFill = {
        handle,
        totp: item?.has_totp ? toMenuItem(item) : null,
        at: this.delivery.now(),
        origin: frame.origin,
        sessionId: op.sessionId,
      };
      this.recent.set(frame.tabId, login);
      if (
        !step &&
        unlocked &&
        frame.frameId === 0 &&
        result.passwordStep &&
        values.password !== undefined &&
        values.username !== undefined
      ) {
        this.waitForPassword(frame.tabId, login, values.username);
      } else if (result.passwordFilled && actions.otpAttempt && op.allowOtp && !watch?.signal.aborted && login.totp) {
        this.waitForTotp(frame, login, actions.otpAttempt);
      }
      this.delivery.copyTotp(response.totp);
    } finally {
      if (watch) {
        op.abort.signal.removeEventListener("abort", watch.stop);
        watch.stop();
      }
    }
  }

  /** Both follow-ups require an active tab. The OTP attempt still needs an acknowledged password write. */
  private async afterLogin(frame: FrameRef, item?: MenuItem): Promise<{ submit?: true; otpAttempt?: string }> {
    try {
      const options = await this.deps.options.options();
      const otp =
        options.fillTotpStep &&
        frame.frameId === 0 &&
        frame.origin.startsWith("https://") &&
        item?.has_totp &&
        item.matched &&
        !item.reprompt &&
        this.deps.app.supports("totp_step");
      if (!otp && !options.submitAfterFill) return {};
      const tab = await this.deps.tab(frame.tabId);
      if (!tab.active) return {};
      return {
        ...(options.submitAfterFill ? { submit: true } : {}),
        ...(otp && webUrl(tab.url)?.origin === frame.origin ? { otpAttempt: this.delivery.randomToken() } : {}),
      };
    } catch {
      return {};
    }
  }

  /** The tab of [frame] when [option] is on and it's the active tab, read in that order; `null` else, or when a read fails. */
  private async activeTabWith(frame: FrameRef, option: "fillPasswordStep" | "fillTotpStep"): Promise<TabInfo | null> {
    try {
      if (!(await this.deps.options.options())[option]) return null;
      const tab = await this.deps.tab(frame.tabId);
      return tab.active === true ? tab : null;
    } catch {
      // The options can't be read, or the tab closed.
      return null;
    }
  }

  private pending(tabId: number, login: RecentFill, windowMs: number): PendingStep {
    return { tabId, login, sessionId: login.sessionId, deadline: login.at + windowMs, abort: new AbortController() };
  }

  private waitForPassword(tabId: number, login: RecentFill, username: string): void {
    this.wait({
      ...this.pending(tabId, login, PASSWORD_STEP_WINDOW_MS),
      kind: "waiting-password",
      username,
      allowOtp: true,
    });
  }

  private waitForTotp(frame: FrameRef, login: RecentFill, id: string): void {
    const step: TotpStep = { ...this.pending(frame.tabId, login, TOTP_WINDOW_MS), kind: "waiting-totp", id };
    // Leaving the origin ends automatic OTP, even if the tab comes back.
    const watch = this.deps.tabs.watch(frame.tabId, frame.url);
    watch.signal.addEventListener("abort", () => this.end(step), { once: true });
    step.abort.signal.addEventListener("abort", watch.stop, { once: true });
    this.wait(step);
  }

  private wait(step: Step): void {
    const timer = setTimeout(() => this.end(step), step.deadline - this.delivery.now() + 1);
    step.abort.signal.addEventListener("abort", () => clearTimeout(timer), { once: true });
    this.activate(step);
  }

  private stepFor(frame: FrameRef): Step | undefined {
    if (frame.frameId !== 0) return;
    const op = this.active.get(frame.tabId);
    if (
      !op ||
      op.kind === "selection" ||
      op.login.origin !== frame.origin ||
      originOf(frame.url) !== frame.origin ||
      !this.current(op)
    )
      return;
    return op;
  }

  /** A mismatched or background password report can be followed by a valid one. */
  async passwordStep(frame: FrameRef, token: string, account?: string): Promise<void> {
    const step = this.stepFor(frame);
    if (step?.kind !== "waiting-password" || (account !== undefined && !sameAccount(account, step.username))) return;
    const tab = await this.activeTabWith(frame, "fillPasswordStep");
    if (
      !tab ||
      this.deps.app.snapshot.kind !== "unlocked" ||
      this.stepFor(frame) !== step ||
      step.kind !== "waiting-password"
    )
      return;
    step.kind = "filling-password";
    try {
      await this.deps.tabs.run(frame.tabId, tab.url, (signal) =>
        this.fillLogin(
          step,
          frame,
          step.login.handle,
          step.login.totp ?? undefined,
          "step",
          AbortSignal.any([signal, step.abort.signal]),
          token,
        ),
      );
    } catch {
      // The tab closed, the user declined, or the page changed.
    } finally {
      this.end(step);
    }
  }

  pendingTotp(frame: FrameRef): string | null {
    const step = this.stepFor(frame);
    return step?.kind === "waiting-totp" ? step.id : null;
  }

  cancelTotp(frame: FrameRef, id: string): void {
    const step = this.stepFor(frame);
    if (step && "id" in step && step.id === id) this.end(step);
  }

  /** Claim before any wait. An ambiguous page never reports. A reported conflict consumes the attempt. */
  async totpStep(frame: FrameRef, id: string, account?: string): Promise<void> {
    const step = this.stepFor(frame);
    if (step?.kind !== "waiting-totp" || step.id !== id) return;
    step.kind = "filling-totp";
    try {
      if (account && !sameAccount(account, step.login.totp?.username ?? "")) return;
      if (!this.totpHolds(frame, step, await this.activeTabWith(frame, "fillTotpStep"))) return;
      const { code } = await this.deps.app.request(
        "totp_step",
        { handle: step.login.handle, url: frame.url, ...privateWindow(frame.privateWindow) },
        step.abort.signal,
      );
      if (!this.totpHolds(frame, step, await this.activeTabWith(frame, "fillTotpStep"))) return;
      await this.delivery.fill(frame, { kind: "fill_totp", target: "step", step: id, code });
    } catch {
      // No retry or interactive fallback. The user can still choose a code.
    } finally {
      this.end(step);
    }
  }

  /** Keep the check synchronous so cancellation cannot interleave before the request or fill. */
  private totpHolds(frame: FrameRef, step: TotpStep, tab: TabInfo | null): boolean {
    return (
      webUrl(tab?.url)?.origin === frame.origin &&
      this.deps.app.snapshot.kind === "unlocked" &&
      this.deps.app.supports("totp_step") &&
      this.current(step)
    );
  }
}
