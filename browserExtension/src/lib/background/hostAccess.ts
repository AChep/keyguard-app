// Chromium's toolbar request for site access. Where the user withheld access
// to a site, the content script doesn't run there, and nothing says why the
// inline menu is missing. So when a tab's top frame navigates to such a site
// and the vault has logins for it, the background asks the browser to show its
// "request access" prompt in the toolbar and the extensions menu
// (`permissions.addHostAccessRequest`, Chrome 133). The browser drops it as the
// tab leaves the origin or closes.
//
// - Only with logins that match the page by a URI: a request on every site
//   would nag. A page without such logins gets its request withdrawn.
// - The check is a `suggest`, which prompts nothing; the app doesn't log it.
// - Navigations arrive from `tabs.onUpdated`, heard only while the vault is
//   unlocked and some site lacks access: a listener wakes the worker on every
//   tab update. The open native port keeps the worker running meanwhile.
//   Unlocking, or losing access, checks the open tabs again, so a page loaded
//   in between still asks. Two at a time: the app answers a few requests at
//   once, and the user's own wait behind the rest.
// - A lock or a disconnect cancels the checks and withdraws the requests: the
//   logins behind them are out of reach until the next unlock.
//
// Firefox has no such API: the popup and the options page ask there.
import { privateWindow } from "../protocol/messages";
import { webUrl, type TabInfo } from "./frames";
import type { AppAccess } from "./pages";

/** How many open tabs a check after an unlock, or a loss of access, asks about at once. */
export const SCAN_CONCURRENCY = 2;

/** `permissions.addHostAccessRequest` and `removeHostAccessRequest` of a tab. */
export interface HostAccessRequestApi {
  add(tabId: number): unknown;
  remove(tabId: number): unknown;
}

export interface HostAccessDeps {
  api: HostAccessRequestApi;
  /** Whether the extension may run on [url]'s site. */
  hasAccess(url: string): Promise<boolean>;
  /** Whether the extension may run on every website. */
  allSites(): Promise<boolean>;
  app: Pick<AppAccess, "snapshot" | "request">;
  /** The open web tabs, for the check after an unlock; not the discarded ones, which load again as they show. */
  tabs(): Promise<readonly (TabInfo & { id?: number })[]>;
  /** `tabs.get`: tab [tabId] as it is now. */
  tab(tabId: number): Promise<{ url?: string }>;
  /**
   * Hears `true` as navigations start to matter, with the vault unlocked and
   * some site without access, and `false` as they stop.
   */
  watch(active: boolean): void;
}

export class HostAccessRequests {
  /** Skips tabs that closed or navigated since a scan started listing open tabs. */
  private readonly scans = new Set<(tabId: number) => void>();
  /** Cancel a tab's login check when the tab closes or a newer check replaces it. */
  private readonly checks = new Map<number, AbortController>();
  private unlocked = false;
  /** Aborts as the vault leaves `unlocked`, which cancels the checks of the unlock. */
  private unlock: AbortController | null = null;
  /** Pending adds share a tab's prompt. The latest unlock to ask for it owns its withdrawal. */
  private readonly adding = new Map<number, { signal: AbortSignal; pending: number }>();
  /** The open tabs that got a request during this unlock, to withdraw as it ends. */
  private readonly added = new Set<number>();
  /** Access to every website, as last heard; until then, assumed missing. */
  private allSites = false;
  private watching = false;
  /** The latest check of [allSites]: an older one's answer is dropped. */
  private accessChecks = 0;
  /** A check of [accessChanged] asked to check the open tabs again. */
  private recheck = false;

  constructor(private readonly deps: HostAccessDeps) {}

  /** The browser drops the request when the tab closes. Discard any pending check too. */
  tabRemoved(tabId: number): void {
    for (const forget of this.scans) forget(tabId);
    this.checks.get(tabId)?.abort();
    this.checks.delete(tabId);
    this.adding.delete(tabId);
    this.added.delete(tabId);
  }

  /**
   * The top frame of tab [tabId] has a new URL, from `tabs.onUpdated`. Asks
   * for access to its site when the vault has logins for it. Never fails: the
   * app may go away and the tab may close meanwhile.
   */
  navigated(tabId: number, url: string, incognito?: boolean): Promise<void> {
    // A queued check of the old URL mustn't withdraw the new page's prompt.
    for (const forget of this.scans) forget(tabId);
    return this.checkTab(tabId, url, incognito);
  }

  private async checkTab(tabId: number, url: string, incognito?: boolean): Promise<void> {
    this.checks.get(tabId)?.abort();
    const check = new AbortController();
    this.checks.set(tabId, check);
    try {
      const page = webUrl(url);
      const { app, api } = this.deps;
      if (page === null || app.snapshot.kind !== "unlocked") return;
      const unlock = (this.unlock ??= new AbortController());
      const signal = AbortSignal.any([unlock.signal, check.signal]);
      if ((await this.deps.hasAccess(page.href)) || signal.aborted) return;
      const response = await app.request("suggest", { url: page.href, ...privateWindow(incognito) }, signal);
      if (signal.aborted) return;
      if (response.blocked || !response.items.some((item) => item.matched)) {
        await api.remove(tabId);
        // Keep the request for lock-time cleanup if withdrawal fails. A
        // newer check may already have asked for the prompt again.
        if (!check.signal.aborted) {
          this.adding.delete(tabId);
          this.added.delete(tabId);
        }
        return;
      }
      // The request is for the tab's page now: a check of the open tabs may
      // have listed it before it left [url].
      const tab = await this.deps.tab(tabId);
      if (webUrl(tab.url)?.origin !== page.origin || signal.aborted) return;
      await this.add(tabId, unlock.signal);
    } catch {
      // The app disconnected, the vault locked, or the tab closed.
    } finally {
      if (this.checks.get(tabId) === check) this.checks.delete(tabId);
    }
  }

  /** A new check on the same site can start while an earlier request is still being added. */
  private async add(tabId: number, signal: AbortSignal): Promise<void> {
    let adding = this.adding.get(tabId);
    if (adding) {
      adding.signal = signal;
    } else {
      adding = { signal, pending: 0 };
      this.adding.set(tabId, adding);
    }
    adding.pending++;
    try {
      await this.deps.api.add(tabId);
      // The tab closed or the request was withdrawn while the browser added it.
      if (this.adding.get(tabId) !== adding) return;
      if (adding.signal.aborted) await this.deps.api.remove(tabId);
      else this.added.add(tabId);
    } finally {
      adding.pending--;
      if (adding.pending === 0 && this.adding.get(tabId) === adding) this.adding.delete(tabId);
    }
  }

  /**
   * The app's status changed: on an unlock, starts watching navigations and
   * checks every open tab, unless every website has access; on a lock or a
   * disconnect, stops watching, cancels the checks, and withdraws the
   * requests.
   */
  statusChanged(): void {
    const unlocked = this.deps.app.snapshot.kind === "unlocked";
    if (!unlocked) this.endUnlock();
    if (unlocked === this.unlocked) return;
    this.unlocked = unlocked;
    this.updateWatch();
    if (unlocked && !this.allSites) void this.checkTabs();
  }

  /**
   * The extension's site access may have changed, from `permissions.onAdded`
   * or `onRemoved`, or isn't known yet, at the start. With every website
   * allowed, stops watching navigations; without, starts again and checks
   * every open tab while unlocked. With [recheck], as a site's access goes,
   * checks them while unlocked even when every website was already without
   * access. Never fails.
   */
  async accessChanged({ recheck = false }: { recheck?: boolean } = {}): Promise<void> {
    const check = ++this.accessChecks;
    // Kept for the check that wins, should a later one drop this one.
    if (recheck) this.recheck = true;
    let allSites: boolean;
    try {
      allSites = await this.deps.allSites();
    } catch {
      return;
    }
    if (check !== this.accessChecks) return;
    const changed = allSites !== this.allSites;
    const checkTabs = changed || this.recheck;
    this.recheck = false;
    if (!checkTabs) return;
    this.allSites = allSites;
    this.updateWatch();
    if (!allSites && this.unlocked) await this.checkTabs();
  }

  /** Tells [HostAccessDeps.watch] when its answer changes. */
  private updateWatch(): void {
    const watching = this.unlocked && !this.allSites;
    if (watching === this.watching) return;
    this.watching = watching;
    this.deps.watch(watching);
  }

  /** Cancels the checks of the unlock, and withdraws the requests they added. */
  private endUnlock(): void {
    this.unlock?.abort();
    this.unlock = null;
    this.scans.clear();
    for (const tabId of this.added) void this.withdraw(tabId);
    this.added.clear();
  }

  private async withdraw(tabId: number): Promise<void> {
    try {
      await this.deps.api.remove(tabId);
    } catch {
      // The tab closed.
    }
  }

  /** Checks the open tabs, [SCAN_CONCURRENCY] at a time, until the vault locks. */
  private async checkTabs(): Promise<void> {
    const { signal } = (this.unlock ??= new AbortController());
    const queue = new Map<number, { url: string; incognito?: boolean }>();
    // Remember outdated tab IDs only until the browser answers. After that,
    // remove them directly from the queue while the workers check the others.
    let skipped: Set<number> | null = new Set();
    const forget = (tabId: number) => {
      if (skipped) skipped.add(tabId);
      else queue.delete(tabId);
    };
    this.scans.add(forget);
    try {
      const tabs = await this.deps.tabs();
      if (signal.aborted) return;
      for (const { id, url, incognito } of tabs) {
        if (id !== undefined && url !== undefined && !skipped.has(id)) queue.set(id, { url, incognito });
      }
      skipped = null;
      const remaining = queue.entries();
      const next = async () => {
        for (const [id, tab] of remaining) {
          if (signal.aborted) return;
          queue.delete(id);
          await this.checkTab(id, tab.url, tab.incognito);
        }
      };
      await Promise.all(Array.from({ length: SCAN_CONCURRENCY }, next));
    } catch {
      // The browser couldn't list the tabs.
    } finally {
      this.scans.delete(forget);
    }
  }
}
