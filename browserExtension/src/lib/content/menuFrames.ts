// Each document measures just the element it owns. WindowProxy exposes indexed
// children even across origins. An index locates an element, never a fill
// target: the background addresses each participating document separately.
import { mapBox, sameBox } from "../page/geometry";
import {
  MAX_MENU_DEPTH,
  randomToken,
  type ContentRequest,
  type DocumentResult,
  type MenuAnchor,
  type MenuBox,
} from "../page/messages";
import type { TextField } from "./detect";
import { framePath } from "./framePath";
import { watchCombobox } from "./combobox";
import { fieldExposure, findFrameElement, frameBox, fieldFrameVisible, type Layout } from "./guards";
import type { ContentUi } from "./ui";

interface TrackedAnchor {
  id: string;
  element: HTMLElement;
  /** The input in the innermost document, or null for a frame around it. */
  field: TextField | null;
  path: number[];
  child?: number;
  relative?: MenuBox;
  /** A focused field can have a button long before a menu opens. */
  phase: "pending" | "icon" | "menu";
  watching?: boolean;
  clipped?: boolean;
  /** Only on the source, until the background answers menu_open. */
  opening?: { focus: boolean };
  abort: AbortController;
}

export class MenuFrames {
  private tracked: TrackedAnchor | null = null;
  /** The menu goes, and focus stays where the user moved it. */
  private readonly dismissWithoutRestore = () => this.dismiss(false);

  constructor(
    private readonly win: Window,
    private readonly ui: ContentUi,
    private readonly layout: Layout,
    private readonly send: (request: ContentRequest) => Promise<unknown>,
    private readonly refreshIcon?: (field: TextField) => void,
  ) {}

  get field() {
    return this.tracked?.field ?? null;
  }

  get menuOpen() {
    return this.menuSignal !== undefined;
  }

  get menuSignal() {
    return this.tracked?.phase === "menu" ? this.tracked.abort.signal : undefined;
  }

  get id() {
    return this.tracked?.id;
  }

  get frame() {
    return this.tracked?.child !== undefined ? this.tracked.element : null;
  }

  /** The same route follows the icon, then the menu. Neither asks the page to relay anything. */
  private start(field: TextField, phase: "pending" | "menu"): TrackedAnchor | null {
    const path = framePath(this.win, MAX_MENU_DEPTH);
    if (!path?.length) return null;
    this.dismiss(false);
    const anchor = { id: randomToken(), field, element: field, path, phase, abort: new AbortController() };
    this.track(anchor);
    this.ui.showIcon(field, true);
    return anchor;
  }

  async showIcon(field: TextField) {
    if (this.field === field) return;
    const anchor = this.start(field, "pending");
    if (!anchor) {
      this.ui.showIcon(field);
      return;
    }
    const shown = await this.send({ kind: "menu_icon", id: anchor.id, path: anchor.path });
    if (this.tracked !== anchor || anchor.phase !== "pending") return;
    if (shown === true) anchor.phase = "icon";
    else this.useLocalIcon(anchor.id);
  }

  /** Turn the existing keyboard button into the pointer target without dropping focus. */
  useLocalIcon(id: string) {
    const field = this.field;
    if (this.id !== id || !field) return;
    if (field.isConnected && this.win.document.hasFocus()) this.ui.showIcon(field);
    this.stop(id);
  }

  /** A shortcut can overtake the initial discovery. Do not wait for a stale reply. */
  begin(field: TextField, keyboard: boolean): MenuAnchor | null {
    const anchor =
      this.tracked?.field === field && this.tracked.phase === "icon" ? this.tracked : this.start(field, "menu");
    if (!anchor) return null;
    anchor.phase = "menu";
    anchor.opening = { focus: false };
    watchCombobox(field, anchor.abort.signal, this.dismissWithoutRestore);
    return { id: anchor.id, path: anchor.path, keyboard, canFit: this.ui.canFitMenu(field) };
  }

  renderIcon(id: string, relative: MenuBox): MenuBox | null {
    const frame = this.frame;
    if (!frame || !this.anchorFor(id)) return null;
    const box = this.translate(relative);
    if (!box) return null;
    const shown = this.ui.showRemoteIcon(frame, box, () => {
      if (this.id === id) void this.send({ kind: "menu_icon_click", id });
    });
    return shown ? box : null;
  }

  /** A second ArrowDown can arrive before the renderer exists. */
  focus() {
    const anchor = this.tracked;
    if (!anchor?.field) return;
    if (anchor.opening) anchor.opening.focus = true;
    else void this.send({ kind: "menu_refocus", id: anchor.id });
  }

  /** Consume the queued request for whichever renderer was chosen. */
  finishOpen(id: string): boolean {
    const anchor = this.tracked;
    if (anchor?.id !== id || !anchor.opening) return false;
    const focus = anchor.opening.focus;
    delete anchor.opening;
    return focus;
  }

  /** Listen while locating parents too, so a late response cannot revive a dismissed anchor. */
  private track(anchor: TrackedAnchor) {
    this.tracked = anchor;
    const { signal } = anchor.abort;
    this.win.addEventListener("pagehide", this.dismissWithoutRestore, { signal });
    const dismissOutside = (event: Event) => {
      // A reveal button can keep the input focused. In the field document
      // focusout owns the idle icon; only an open menu needs outside clicks.
      if (anchor.field && !this.menuOpen) return;
      const path = event.composedPath();
      if (!path.includes(this.ui.host) && !path.includes(anchor.element)) this.dismissWithoutRestore();
    };
    this.win.addEventListener("pointerdown", dismissOutside, { capture: true, signal });
    // Tabbing out of a child need not produce a focusout on its iframe.
    if (anchor.child !== undefined) this.win.addEventListener("focusin", dismissOutside, { capture: true, signal });
    this.win.addEventListener(
      "keydown",
      (event) => {
        if (!this.menuOpen || !event.isTrusted || event.key !== "Escape") return;
        // Closing the top popover can blur a focused child in Chromium. Keep
        // the anchor until the renderer has closed, then restore that field.
        if (anchor.field && !anchor.opening) {
          void this.send({ kind: "menu_dismiss", id: anchor.id, restore: true });
        } else this.dismissWithoutRestore();
      },
      { capture: true, signal },
    );
  }

  /** Only ancestors on this path answer the discovery probe. */
  parentDepth(path: number[]): number | null {
    // Follow the requested path without scanning siblings in every probed document.
    try {
      let win: Window | null = this.win.top;
      for (let depth = 0; win && depth < path.length; depth++) {
        if (win === this.win) return depth;
        win = win[path[depth]!] ?? null;
      }
    } catch {
      // A frame on the path went.
    }
    return null;
  }

  /** Verify the path again when attaching and before acting. Sibling frames can come and go. */
  private current(anchor: TrackedAnchor): boolean {
    if (!anchor.element.isConnected) return false;
    // Every parent watches its own child. Check this path without scanning siblings on each layout.
    try {
      let current = this.win;
      for (let i = anchor.path.length - 1; i >= 0; i--) {
        const parent = current.parent;
        if (parent[anchor.path[i]!] !== current) return false;
        current = parent;
      }
      if (current !== this.win.top) return false;
      return (
        anchor.child === undefined || (anchor.element as HTMLIFrameElement).contentWindow === this.win[anchor.child]
      );
    } catch {
      return false;
    }
  }

  private box(anchor: TrackedAnchor): MenuBox | null {
    if (!anchor.field) return frameBox(anchor.element, this.layout);
    const box = this.ui.fieldBox(anchor.field, this.layout.rect(anchor.field), this.layout.style(anchor.field));
    if (this.ui.focusedIconField === anchor.field) box.icon.focused = true;
    if (anchor.clipped) box.icon.hidden = true;
    return box;
  }

  /** Keep the child's coordinates so a top-page scroll needs no background round trip. */
  translate(relative: MenuBox): MenuBox | null {
    const anchor = this.tracked!;
    anchor.relative = relative;
    const box = this.box(anchor);
    return box && mapBox(relative, box);
  }

  /** The anchor of [id], while it's still where it was. */
  private anchorFor(id: string): TrackedAnchor | null {
    const anchor = this.tracked;
    return anchor && anchor.id === id && this.current(anchor) ? anchor : null;
  }

  watch(id: string, path: number[], child?: number, iconOnly = false): MenuBox | null {
    let measured: MenuBox | null = null;
    if (child !== undefined && this.id !== id) {
      const target = this.win[child];
      if (!target) return null;
      const element = findFrameElement(
        this.win.document,
        this.ui.host,
        this.layout,
        (node) => node.contentWindow === target,
      );
      if (!element) return null;
      measured = frameBox(element, this.layout);
      if (!measured) return null;
      this.dismiss();
      this.track({
        id,
        path,
        child,
        element,
        field: null,
        phase: iconOnly ? "icon" : "menu",
        abort: new AbortController(),
      });
    }
    const anchor = this.anchorFor(id);
    if (!anchor || anchor.child !== child) return null;
    if (!iconOnly) anchor.phase = "menu";
    if (anchor.watching) {
      this.ui.pageChanged();
      return this.box(anchor);
    }
    let last = measured ?? this.box(anchor);
    if (!last) return null;
    anchor.watching = true;
    const { signal } = anchor.abort;
    if (anchor.field) {
      // The implicit root includes clipping by scroll containers and every
      // ancestor viewport, including frames from another origin.
      const visibility = new IntersectionObserver((entries) => {
        if (signal.aborted) return;
        anchor.clipped = entries.at(-1)?.isIntersecting === false;
        if (anchor.clipped && this.menuOpen) this.dismissWithoutRestore();
        else this.ui.pageChanged();
      });
      visibility.observe(anchor.field);
      signal.addEventListener("abort", () => visibility.disconnect());
    } else anchor.element.addEventListener("load", this.dismissWithoutRestore, { signal });
    this.ui.followAnchor(
      anchor.element,
      () => {
        const box = this.box(anchor);
        if (!box || !this.current(anchor) || box.width <= 0 || box.height <= 0) {
          this.dismissWithoutRestore();
          return false;
        }
        // A sibling's pointer and focus events stay in its own document.
        // The parent still knows which child owns focus, even across origins.
        if (anchor.child !== undefined) {
          const active = (anchor.element.getRootNode() as Document | ShadowRoot).activeElement;
          if (active !== anchor.element && (active?.localName === "iframe" || active?.localName === "frame")) {
            this.dismissWithoutRestore();
            return false;
          }
        }
        if (sameBox(last, box)) return false;
        last = box;
        if (anchor.relative) this.ui.positionRemote(mapBox(anchor.relative, box), false);
        void this.send({ kind: "menu_move", id, box, ...(this.menuOpen ? {} : { iconOnly: true }) });
        return true;
      },
      signal,
    );
    return last;
  }

  check(id: string, box: MenuBox, point?: { x: number; y: number }): DocumentResult {
    const anchor = this.anchorFor(id);
    if (!anchor || !sameBox(box, this.box(anchor))) return { ok: false, reason: "frame_unchecked" };
    if (anchor.field) {
      const refusal = fieldExposure(anchor.field, this.layout);
      return refusal ? { ok: false, reason: refusal } : { ok: true, url: this.win.location.href };
    }
    return point && fieldFrameVisible(anchor.element, this.layout, this.win.document, { box, point })
      ? { ok: true }
      : { ok: false, reason: "frame_hidden" };
  }

  dismiss(restoreFocus = true) {
    const id = this.id;
    if (id === undefined) return;
    const restore = this.stop(id) && restoreFocus;
    void this.send({ kind: "menu_dismiss", id, restore });
  }

  stop(id: string, restore = false, refresh = false): boolean {
    const anchor = this.tracked;
    if (!anchor || anchor.id !== id) return false;
    this.tracked = null;
    anchor.abort.abort();
    // A local replacement can already be open when the old route stops.
    this.ui.hideRemoteIcon();
    if (this.win === this.win.top) {
      if (this.ui.menuField || anchor.phase !== "menu") return false;
      const focused = this.ui.menuHasFocus;
      this.ui.closeMenu(false);
      return focused;
    }
    const field = anchor.field;
    if (restore && field?.isConnected) field.focus({ preventScroll: true });
    if (field && (anchor.phase === "menu" || refresh) && this.refreshIcon) {
      this.win.requestAnimationFrame(() => {
        if (!this.tracked && field.isConnected) this.refreshIcon?.(field);
      });
    }
    return false;
  }
}
