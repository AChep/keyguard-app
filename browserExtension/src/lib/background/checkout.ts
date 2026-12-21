import type { CardList } from "./cards";
import type { IdentityList } from "./identities";
import { CallFailure } from "./calls";
import type { FillOperations } from "./fillOperations";
import type { FrameRef } from "./frames";
import type { PageDeps } from "./pages";

export async function activeTab(deps: PageDeps, frame: FrameRef) {
  const tab = await deps.tab(frame.tabId).catch(() => null);
  return tab?.active === true && tab.url === frame.url && !!tab.incognito === !!frame.privateWindow;
}

type Page = { tabId: number; origin: string };
interface Checkout<L> {
  list(tabId: number, anchor?: FrameRef, previous?: L, signal?: AbortSignal): Promise<L | "focus" | null>;
  fill(list: L, handle: string, signal: AbortSignal): Promise<void>;
}

/** Each popup list belongs to the latest lookup on its tab and can authorize one selection. */
export class PopupCheckout<L extends CardList | IdentityList> {
  private readonly entries = new Map<number, { abort: AbortController; list?: L }>();

  constructor(
    private readonly checkout: Checkout<L>,
    private readonly deps: PageDeps,
    private readonly fills: FillOperations,
    private readonly page: (tabId: number, origin: string) => Promise<{ url: URL }>,
    private readonly focus?: L["response"],
  ) {}

  remove(tabId: number) {
    const previous = this.entries.get(tabId);
    this.entries.delete(tabId);
    previous?.abort.abort();
  }

  clear() {
    for (const tabId of this.entries.keys()) this.remove(tabId);
  }

  async suggest({ tabId, origin, more }: Page & { more?: boolean }): Promise<L["response"] | null> {
    const previous = this.entries.get(tabId)?.list;
    this.remove(tabId);
    const pending: { abort: AbortController; list?: L } = { abort: new AbortController() };
    const { signal } = pending.abort;
    this.entries.set(tabId, pending);
    try {
      await this.page(tabId, origin);
      if (signal.aborted) throw new CallFailure("cancelled");
      const list = await this.checkout.list(tabId, undefined, more ? previous : undefined, signal);
      if (signal.aborted) throw new CallFailure("cancelled");
      if (list === "focus") return this.focus ?? null;
      if (!list || list.plan.top.origin !== origin) return null;
      if (!list.current()) throw new CallFailure("disconnected");
      pending.list = list;
      return list.response;
    } finally {
      if (!pending.list && this.entries.get(tabId) === pending) this.entries.delete(tabId);
    }
  }

  fill({ tabId, origin, handle }: Page & { handle: string }) {
    return this.fills.run(tabId, async (owner) => {
      const list = this.entries.get(tabId)?.list;
      const { url } = await this.page(tabId, origin);
      if (owner.aborted) throw new CallFailure("cancelled");
      if (!list || list !== this.entries.get(tabId)?.list || list.plan.top.url !== url.href || !list.current())
        throw new CallFailure("origin");
      this.entries.delete(tabId);
      await this.deps.tabs.run(tabId, url.href, (signal) =>
        this.checkout.fill(list, handle, AbortSignal.any([signal, owner])),
      );
      return null;
    });
  }
}
