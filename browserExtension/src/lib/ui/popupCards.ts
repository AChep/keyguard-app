// Suggestions belong to one form section. Searching filters this list
// without asking for new handles or dropping the current page of results.
import type { CardChoices, IdentityChoices, CallError } from "../background/api";
import { callErrorCode, type PopupClient } from "./popupClient";

interface View<T> {
  choices: T | null;
  loading: boolean;
  error: CallError | null;
}

export type CardView = View<CardChoices>;
export type IdentityView = View<IdentityChoices>;
export const emptySuggestions = { choices: null, loading: false, error: null };

type Client = Pick<PopupClient, "call">;
type Page = { tabId: number; origin: string };

class PopupSuggestions<T extends CardChoices | IdentityChoices> {
  private view: View<T> = emptySuggestions;
  private disposed = false;

  constructor(
    private readonly onView: (view: View<T>) => void,
    private readonly suggest: (more: boolean) => Promise<T | null>,
    private readonly release: (handle: string) => Promise<null>,
  ) {}

  dispose() {
    this.disposed = true;
  }

  private show(view: View<T>) {
    this.view = view;
    if (!this.disposed) this.onView(view);
  }

  async load(more = false) {
    if (this.disposed || this.view.loading) return;
    this.show({ choices: more ? this.view.choices : null, loading: true, error: null });
    try {
      const choices = await this.suggest(more);
      this.show({ choices, loading: false, error: null });
    } catch (failure) {
      this.show({ ...emptySuggestions, error: callErrorCode(failure) });
    }
  }

  async fill(handle: string) {
    if (this.disposed || this.view.loading || !this.view.choices?.items.some((item) => item.handle === handle)) return;
    try {
      await this.release(handle);
    } catch (failure) {
      // Even a declined fill consumes the background list.
      await this.load();
      throw failure;
    }
    if (!this.disposed) window.close();
  }
}

export class PopupCards extends PopupSuggestions<CardChoices> {
  constructor(client: Client, page: Page, onView: (view: CardView) => void) {
    super(
      onView,
      (more) => client.call("suggest_cards", { ...page, more }),
      (handle) => client.call("fill_card", { ...page, handle }),
    );
  }
}

export class PopupIdentities extends PopupSuggestions<IdentityChoices> {
  constructor(client: Client, page: Page, onView: (view: IdentityView) => void) {
    super(
      onView,
      (more) => client.call("suggest_identities", { ...page, more }),
      (handle) => client.call("fill_identity", { ...page, handle }),
    );
  }
}
