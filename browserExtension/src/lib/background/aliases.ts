import { privateWindow } from "../protocol/messages";
import type { AliasOptions, RecentAlias } from "./api";
import { CallFailure } from "./calls";
import type { AppAccess } from "./pages";
import type { TabWatch } from "./frames";

/** A confirmation field or a second attempt at signup can reuse the address for five minutes. */
export const ALIAS_TTL_MS = 5 * 60_000;

interface Entry {
  recent: RecentAlias;
  origin: string;
  clear(): void;
}

export class EmailAliases {
  private readonly recent = new Map<number, Entry>();
  private readonly pending = new Set<number>();
  private generation = 0;

  constructor(
    private readonly app: AppAccess,
    private readonly tabs: TabWatch,
    private readonly now: () => number,
  ) {}

  reset() {
    this.generation++;
    for (const entry of this.recent.values()) entry.clear();
  }

  get(tabId: number, origin: string): RecentAlias | null {
    const entry = this.recent.get(tabId);
    if (!entry) return null;
    if (entry.origin !== origin || this.now() >= entry.recent.expires) {
      entry.clear();
      return null;
    }
    return entry.recent;
  }

  async options(tabId: number, url: URL, incognito = false, signal?: AbortSignal): Promise<AliasOptions> {
    if (!this.app.supports("email_aliases")) throw new CallFailure("not_supported");
    const generation = this.generation;
    const { providers } = await this.app.request(
      "list_email_alias_providers",
      { url: url.href, ...privateWindow(incognito) },
      signal,
    );
    if (generation !== this.generation) throw new CallFailure("vault_locked");
    return { providers, recent: this.get(tabId, url.origin), privateWindow: incognito };
  }

  /** Once sent, let the provider finish even if the menu closes. Only the original menu may fill. */
  async create(tabId: number, url: URL, handle: string, incognito = false): Promise<string> {
    if (!this.app.supports("email_aliases")) throw new CallFailure("not_supported");
    if (this.pending.has(tabId)) throw new CallFailure("busy");
    this.pending.add(tabId);
    const generation = this.generation;
    try {
      return await this.tabs.run(tabId, url.href, async (signal) => {
        const { alias } = await this.app
          .request("create_email_alias", { url: url.href, handle, ...privateWindow(incognito) }, signal)
          .catch(() => {
            throw new CallFailure("alias_failed");
          });
        if (signal.aborted || generation !== this.generation || this.app.snapshot.kind !== "unlocked")
          throw new CallFailure("origin");
        this.remember(tabId, url, alias);
        return alias;
      });
    } finally {
      this.pending.delete(tabId);
    }
  }

  private remember(tabId: number, url: URL, alias: string) {
    this.recent.get(tabId)?.clear();
    const watch = this.tabs.watch(tabId, url.href);
    const clear = () => {
      clearTimeout(timer);
      watch.stop();
      this.recent.delete(tabId);
    };
    const timer = setTimeout(clear, ALIAS_TTL_MS);
    watch.signal.addEventListener("abort", clear, { once: true });
    const recent = { alias, expires: this.now() + ALIAS_TTL_MS };
    this.recent.set(tabId, { origin: url.origin, recent, clear });
  }
}
