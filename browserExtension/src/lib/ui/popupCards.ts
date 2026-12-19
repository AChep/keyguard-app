// Card suggestions belong to one checkout. Searching filters this list
// without asking for new handles or dropping the current page of results.
import type { CardChoices, CallError } from "../background/api";
import { callErrorCode, type PopupClient } from "./popupClient";

export interface CardView {
  choices: CardChoices | null;
  loading: boolean;
  error: CallError | null;
}

export const emptyCards: CardView = { choices: null, loading: false, error: null };

export class PopupCards {
  private view = emptyCards;
  private disposed = false;

  constructor(
    private readonly client: Pick<PopupClient, "call">,
    private readonly page: { tabId: number; origin: string },
    private readonly onView: (view: CardView) => void,
  ) {}

  dispose() {
    this.disposed = true;
  }

  private show(view: CardView) {
    this.view = view;
    if (!this.disposed) this.onView(view);
  }

  async load(more = false) {
    if (this.disposed || this.view.loading) return;
    this.show({ choices: more ? this.view.choices : null, loading: true, error: null });
    try {
      const choices = await this.client.call("suggest_cards", { ...this.page, more });
      this.show({ choices, loading: false, error: null });
    } catch (failure) {
      this.show({ ...emptyCards, error: callErrorCode(failure) });
    }
  }

  async fill(handle: string) {
    if (this.disposed || this.view.loading || !this.view.choices?.items.some((item) => item.handle === handle)) return;
    try {
      await this.client.call("fill_card", { ...this.page, handle });
    } catch (failure) {
      // Even a declined fill consumes the background list.
      await this.load();
      throw failure;
    }
    if (!this.disposed) window.close();
  }
}
