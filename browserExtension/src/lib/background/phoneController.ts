import { browser, type Browser, type PublicPath } from "wxt/browser";
import { PHONE_RELAY_ORIGIN } from "../transport/endpoint";
import type { ControllerDeps } from "./controller";
import { POPUP_PAGE } from "./api";
import { isOwnPage, type FrameRef } from "./frames";
import type { MenuPhoneStatus } from "../page/messages";
import type { PageController } from "./pages";
import { PhoneSession } from "@keyguard/browser-shared/fill";

type Port = Browser.runtime.Port;
const PAGE = "/phone.html";

/** A fill from the embedded card remains bound to its original menu and document. */
export interface InlinePhoneTarget {
  frame: FrameRef;
  signal: AbortSignal;
  guard(): Promise<boolean>;
}

/** Only the dedicated setup tab receives the invitation, regardless of where setup began. */
export class PhoneController {
  private readonly popups = new Set<Port>();
  private setup?: Port;
  private setupId?: number;
  private phone?: PhoneSession;
  private starting = false;
  private preparing?: Port;

  constructor(
    private readonly pages: PageController,
    private readonly runtime: Required<Pick<ControllerDeps, "loadNoise" | "keepAlive">>,
  ) {}

  /** An automatic update must not interrupt setup or a live phone grant. */
  get busy(): boolean {
    return (
      this.starting || !!this.preparing || this.filling || (this.phone !== undefined && !this.phone.signal.aborted)
    );
  }

  connect(port: Port): boolean {
    if (port.name !== "phone") return false;
    const own = (page: string) => isOwnPage(port.sender, browser.runtime.id, page);
    if (own(POPUP_PAGE)) {
      this.popups.add(port);
      port.onDisconnect.addListener(() => this.popups.delete(port));
      port.onMessage.addListener((message: unknown) => {
        if (message === "start") void this.start().catch(() => this.failed());
        if (message === "end") this.phone?.end();
        if (
          typeof message === "object" &&
          message &&
          "fill" in message &&
          typeof message.fill === "number" &&
          "origin" in message &&
          typeof message.origin === "string"
        ) {
          void this.fillActive({ port, tabId: message.fill, origin: message.origin });
        }
      });
    } else if (
      own(PAGE) &&
      this.setupId !== undefined &&
      port.sender?.tab?.id === this.setupId &&
      port.sender.frameId === 0 &&
      !this.setup
    ) {
      this.setup = port;
      port.onDisconnect.addListener(() => {
        if (this.setup !== port) return;
        this.setup = undefined;
        this.setupId = undefined;
        if (!this.active()) this.phone?.end();
      });
      port.onMessage.addListener((message: unknown) => {
        if (this.setup !== port) return;
        try {
          if (message === "end") this.phone?.end();
          if (message === "new" && !this.active()) void this.invite(port);
          if (typeof message === "string" && /^\d{6}$/.test(message)) this.phone?.confirm(message);
        } catch {
          this.failed();
        }
      });
      void this.invite(port);
    } else port.disconnect();
    this.publish();
    return true;
  }

  private active() {
    const stage = this.phone?.status.stage;
    return stage === "ready" || stage === "pending";
  }

  get menuStatus(): MenuPhoneStatus {
    const state = this.phone?.status;
    return state && (state.stage === "ready" || state.stage === "pending")
      ? { stage: state.stage, seconds: state.seconds, deadline: this.phone?.deadlineKind }
      : { stage: "setup", seconds: 0 };
  }

  end() {
    this.phone?.end();
  }

  async start() {
    if (this.starting || this.active()) return;
    this.starting = true;
    try {
      if (this.setupId !== undefined && this.setup) {
        await browser.tabs.update(this.setupId, { active: true });
        return;
      }
      const tab = await browser.tabs.create({ url: "about:blank" });
      if (tab.id === undefined) throw new Error("No tab");
      this.setupId = tab.id;
      await browser.tabs.update(tab.id, { url: browser.runtime.getURL(PAGE as PublicPath) });
    } finally {
      this.starting = false;
    }
  }

  private async invite(port: Port) {
    if (this.preparing === port) return;
    this.preparing = port;
    try {
      this.phone?.end();
      const noise = await this.runtime.loadNoise();
      if (this.setup !== port) return;
      const phone = new PhoneSession(noise, () => this.publish(), this.runtime.keepAlive);
      this.phone = phone;
      this.publish();
      await phone.open(() => new WebSocket(`${PHONE_RELAY_ORIGIN}/v1/ws`));
    } catch {
      if (this.setup === port) this.failed();
    } finally {
      if (this.preparing === port) this.preparing = undefined;
    }
  }

  private failed() {
    this.phone?.end(true);
    this.post(this.setup, { stage: "failed", seconds: 0 });
  }

  private post(port: Port | undefined, data: unknown) {
    try {
      port?.postMessage(data);
    } catch {
      /* The page closed. */
    }
  }

  private publish() {
    const state = this.phone?.status;
    this.post(
      this.setup,
      state ? { ...state, deadline: this.phone?.deadlineKind } : { stage: "connecting", seconds: 0 },
    );
    this.pages.phoneChanged();
    for (const popup of this.popups) this.post(popup, this.menuStatus);
  }

  private filling = false;

  async fill(inline: InlinePhoneTarget): Promise<boolean> {
    return this.fillActive(inline);
  }

  private async fillActive(
    target: InlinePhoneTarget | { port: Port; tabId: number; origin: string },
  ): Promise<boolean> {
    const inline = "frame" in target ? target : undefined;
    const popup = "port" in target ? target : undefined;
    const phone = this.phone;
    if (phone?.status.stage !== "ready" || this.filling) return false;
    this.filling = true;
    let filled = false;
    const abort = new AbortController();
    let tabId: number | undefined;
    const switched = () => abort.abort();
    const removed = (id: number) => {
      if (id === tabId) switched();
    };
    const changed = (id: number, change: Browser.tabs.OnUpdatedInfo) => {
      if (id === tabId && (change.status === "loading" || change.url !== undefined)) switched();
    };
    browser.tabs.onActivated.addListener(switched);
    browser.tabs.onRemoved.addListener(removed);
    browser.tabs.onUpdated.addListener(changed);
    browser.windows.onFocusChanged.addListener(switched);
    try {
      const [tab] = await browser.tabs.query({ active: true, lastFocusedWindow: true });
      tabId = tab?.id;
      if (tabId === undefined || tab?.incognito || !tab?.url?.startsWith("https://")) throw new Error("No page");
      if (inline && inline.frame.tabId !== tabId) return false;
      if (popup && (tabId !== popup.tabId || new URL(tab.url).origin !== popup.origin)) return false;
      filled = await this.pages.fillFromPhone(tabId, phone, abort.signal, inline);
      return filled;
    } catch {
      return false;
    } finally {
      browser.tabs.onActivated.removeListener(switched);
      browser.tabs.onUpdated.removeListener(changed);
      browser.tabs.onRemoved.removeListener(removed);
      browser.windows.onFocusChanged.removeListener(switched);
      this.filling = false;
      // A result belongs only to the requesting popup and its original page.
      if (
        popup &&
        this.popups.has(popup.port) &&
        this.phone === phone &&
        !abort.signal.aborted &&
        tabId === popup.tabId
      ) {
        this.post(popup.port, { kind: "phone_result", tabId, origin: popup.origin, filled });
      }
      this.publish();
    }
  }
}
