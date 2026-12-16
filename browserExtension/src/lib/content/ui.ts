// The extension's UI in a page: one host element with a closed shadow root,
// holding the inline icon, the inline menu and the save bar. The host is a
// built-in `div`: a page that defined the name of a custom element host first
// would get its closed root through `ElementInternals`.
//
// The menu and the save bar are extension pages in iframes, so the page can't
// read what they show; the content script only hands them a one-time token
// (by `postMessage` to the frame once it loads, for the extension's origins
// only, not in its URL). The pages post nothing to the page.
// Beside the menu, a card shows the details of its selected login: a third
// extension page, whose fields copy on a click, with the checks of the menu's.
// ./detailsCard.ts places it, shows and hides it.
// They and the icon sit in popovers, in the top layer, so page elements can't
// stack over them, and ancestors' opacity and transforms don't apply. For a
// field in a modal dialog, the host goes into the dialog: the page outside it
// is inert.
import { sameBox } from "../page/geometry";
import { BIND_MESSAGE, type GuardedPopup, type MenuBox, type PopupShown } from "../page/messages";
import {
  LOGO_BACKGROUND,
  LOGO_BODY,
  LOGO_GRADIENT_CSS,
  LOGO_PATH_COLORS,
  LOGO_PATHS,
  LOGO_SHACKLE,
  LOGO_TILE_RADIUS,
  LOGO_VIEW_BOX,
} from "../ui/logo";
import type { FrameColors } from "../ui/storedTheme";
import { comboboxExpanded, watchCombobox } from "./combobox";
import type { TextField } from "./detect";
import { isTextArea } from "./fieldHints";
import { boxShadow, DetailsCard, ELEVATION_2_LAYERS, ELEVATION_3_LAYERS } from "./detailsCard";
import { flatParentOf } from "./guards";
import { digitBounds, fieldBounds, iconMetrics, iconPosition, rowEdges } from "./icon";

const MENU_WIDTH = 320;
const MENU_MIN_HEIGHT = 48;
const MENU_MAX_HEIGHT = 360;
const MENU_GAP = 4;
/** The menu shows once its page tells its height, or after this long without it. */
const MENU_REVEAL_TIMEOUT_MS = 300;
/** Frames in a row without a move, after which the UI checks its fields less often. */
const STILL_FRAMES = 30;
/** How often the UI checks fields that stay still. */
const STILL_CHECK_MS = 500;
const SAVE_BAR_WIDTH = 400;
/** The save bar's height until its page tells the height of its content. */
const SAVE_BAR_HEIGHT = 204;
const SAVE_BAR_MIN_HEIGHT = 96;
const SAVE_BAR_MAX_HEIGHT = 400;
/** The save bar's distance to the top and the right of the window, and the least to its left and bottom. */
const SAVE_BAR_MARGIN = 16;

// The pages' look (../ui/theme.css), which the shadow root can't read: the
// surface container under a frame until its page draws (unless the browser's
// theme gives another, see [ContentUi.setFrameColors]), and Material 3
// elevation levels: 1 for the hovered icon, 2 for the menu and 3 for the card
// beside it and the save bar (./detailsCard.ts: the card's gap derives from
// them). Each page draws its own border, inside the frame.
const SURFACE_CONTAINER_LIGHT = "#f5f5f5";
const SURFACE_CONTAINER_DARK = "#202121";
const ELEVATION_1 = boxShadow([
  [0, 1, 2, 0, 0.3],
  [0, 1, 3, 1, 0.15],
]);
const ELEVATION_2 = boxShadow(ELEVATION_2_LAYERS);
const ELEVATION_3 = boxShadow(ELEVATION_3_LAYERS);
const EASE_STANDARD = "cubic-bezier(0.2, 0, 0, 1)";
/** The icon scales in from this as it appears. */
const ICON_APPEAR_SCALE = 0.6;
const ICON_APPEAR_MS = 150;

// Every property the page could inherit or override is set: the host is in
// the page's DOM, the rest is in the closed shadow root.
const HOST_STYLE = [
  "all: initial",
  "position: fixed",
  "inset: 0 auto auto 0",
  "width: 0",
  "height: 0",
  "display: block",
  "opacity: 1",
  "visibility: visible",
  "filter: none",
  "transform: none",
  "z-index: 2147483647",
  "pointer-events: none",
]
  .map((rule) => `${rule} !important`)
  .join("; ");

const SHADOW_CSS = `
:host { all: initial !important; }
* { box-sizing: border-box; }
.availability { position: absolute; width: 1px; height: 1px; overflow: hidden; clip-path: inset(50%); }
.notice {
  position: fixed;
  inset: auto 16px 16px;
  margin: auto;
  width: fit-content;
  max-width: min(420px, 90vw);
  padding: 12px 16px;
  border-radius: 12px;
  background: #2f3036;
  color: white;
  font: 500 14px/1.5 system-ui, sans-serif;
  pointer-events: none;
}
.icon {
  all: initial;
  position: fixed;
  width: 20px;
  height: 20px;
  padding: 0;
  border: none;
  border-radius: ${100 * LOGO_TILE_RADIUS}%;
  /* The logo's tile. A CSS gradient: an SVG one would need an id in the shadow root. */
  background: ${LOGO_GRADIENT_CSS};
  box-shadow: none;
  cursor: pointer;
  pointer-events: auto;
  visibility: visible;
  opacity: 1;
  transition: box-shadow ${ICON_APPEAR_MS}ms ${EASE_STANDARD};
}
.icon svg { display: block; width: 100%; height: 100%; pointer-events: none; }
/* The state layer, in the logo's light color: lighter on hover, darker while pressed. */
.icon::after {
  content: "";
  position: absolute;
  inset: 0;
  border-radius: inherit;
  background: transparent;
  pointer-events: none;
  transition: background-color ${ICON_APPEAR_MS}ms ${EASE_STANDARD};
}
.icon:hover { box-shadow: ${ELEVATION_1}; }
.icon:hover::after { background: color-mix(in srgb, ${LOGO_BODY} 16%, transparent); }
.icon:active { box-shadow: none; }
.icon:active::after { background: color-mix(in srgb, ${LOGO_SHACKLE} 16%, transparent); }
.icon:focus-visible, .icon.focused { outline: 2px solid ${LOGO_BACKGROUND}; outline-offset: 2px; }
/* Keep the single keyboard stop beside its input when another document paints the icon. */
.icon.delegated { pointer-events: none; clip-path: inset(50%); }
.icon[hidden] { display: none; }
.popup {
  all: initial;
  display: block;
  position: fixed;
  margin: 0;
  padding: 0;
  border: none;
  border-radius: 16px;
  overflow: hidden;
  box-shadow: ${ELEVATION_2};
  pointer-events: auto;
  visibility: visible;
  opacity: 1;
  color-scheme: light dark;
}
.popup.save-bar { border-radius: 28px; box-shadow: ${ELEVATION_3}; }
/* Beside the menu, DETAILS_GAP away; above it in the top layer, shown after it. */
.popup.menu-details { box-shadow: ${ELEVATION_3}; }
/*
 * Chromium's IntersectionObserver v2 counts the transparent backdrop of a
 * popover in the top layer as covering every one below it: the card's would
 * cover the menu beside it, the menu's the save bar, and the icon's the menu,
 * which would turn off their pages' click gates (../ui/clickGate.ts).
 */
.popup::backdrop, .icon::backdrop { display: none; }
@media (prefers-reduced-motion: reduce) {
  .icon, .icon::after { transition: none; }
}
.popup:not(:popover-open):not(.open) { display: none; }
.popup.open { display: block; z-index: 2147483647; }
.popup iframe { all: initial; display: block; width: 100%; height: 100%; border: none; color-scheme: light dark; }
/* A menu until its page tells its height: in the top layer, but neither seen nor clicked. */
.popup.pending, .popup.pending iframe { visibility: hidden; pointer-events: none; }
`;

const FRAME_COLOR = /^#[0-9a-f]{6}$/;

/**
 * The background of the frames, after SHADOW_CSS: [colors] for a light and a
 * dark page, Keyguard's where they have none. Only `#rrggbb` goes into the
 * style sheet.
 */
function frameCss(colors: FrameColors): string {
  const color = (value: string | null, fallback: string) =>
    value !== null && FRAME_COLOR.test(value) ? value : fallback;
  return `
.popup { background: ${color(colors.light, SURFACE_CONTAINER_LIGHT)}; }
@media (prefers-color-scheme: dark) {
  .popup { background: ${color(colors.dark, SURFACE_CONTAINER_DARK)}; }
}
`;
}

export interface UiCallbacks {
  /** A trusted click on the icon of [field]. */
  iconClicked(field: TextField): void;
  /**
   * A trusted ArrowDown in [field] while its icon shows. True when the menu
   * opens for it; [ContentUi.focusMenu] then moves focus into it.
   */
  arrowDownPressed(field: TextField): boolean;
  /**
   * Focus moved from the field into the menu's frame. The menu's page then
   * focuses a row only when the background tells it to: the page can focus
   * the frame too.
   */
  menuFocused(): void;
  /** The user dismissed the menu: Escape, or a click elsewhere. */
  menuDismissed(): void;
  /**
   * The frame of a popup shows now, or hides: its page's click gate starts,
   * or waits again. The menu's shows once, see [ContentUi.openMenu]. The
   * card beside it reports again when it moves to the other side of the
   * menu; one that fits on neither side, `room: false`, the UI then
   * forgets, see [DetailsCard].
   */
  popupShown(report: PopupShown): void;
}

interface Popup {
  element: HTMLDivElement;
  frame: HTMLIFrameElement;
  /** Removes the popup's listeners. */
  abort: AbortController;
}

interface Menu extends Popup {
  /** The field here, or the outermost frame containing it. */
  field: HTMLElement;
  /** For an embedded field, its box translated to this viewport. */
  remote: MenuBox | null;
  height: number;
  /** The card beside it, when its page came with the menu. */
  details: DetailsCard | null;
  /** Whether its page loaded and got the token. */
  ready: boolean;
  /** Whether focus goes into it once it's ready and shows. */
  focus: boolean;
  /** Whether it shows: it's hidden until its page tells its height. */
  shown: boolean;
}

interface SaveBar extends Popup {
  /** The height of its content, within its bounds. */
  height: number;
}

/** The kinds of popups, as their classes in SHADOW_CSS. */
type PopupKind = "menu" | "menu-details" | "save-bar";

/** `element.matches`, false for a selector the browser doesn't know. */
function matches(element: Element, selector: string): boolean {
  try {
    return element.matches(selector);
  } catch {
    return false;
  }
}

/** Whether a field left the page or its layout: disconnected, or without a box. */
function gone(field: Element, rect: MenuBox): boolean {
  return !field.isConnected || (rect.width === 0 && rect.height === 0);
}

/** A remote icon has one tab stop in the source and one pointer target in the renderer. */
type IconAnchor =
  | { kind: "local" | "delegated"; element: TextField }
  | { kind: "remote"; element: HTMLElement; box: MenuBox; activate: () => void };

/** What the UI's place depends on: the visible viewport and the boxes of the fields with the icon and the menu. */
interface Placement {
  viewport: MenuBox;
  icon: MenuBox | null;
  menu: MenuBox | null;
}

function samePlacement(a: Placement, b: Placement): boolean {
  return sameBox(a.viewport, b.viewport) && sameBox(a.icon, b.icon) && sameBox(a.menu, b.menu);
}

/** Creates elements in the isolated world: the page can't see constructors we call. */
function svgIcon(doc: Document): SVGSVGElement {
  const svg = doc.createElementNS("http://www.w3.org/2000/svg", "svg");
  svg.setAttribute("viewBox", LOGO_VIEW_BOX);
  svg.setAttribute("aria-hidden", "true");
  LOGO_PATHS.forEach((d, index) => {
    const path = doc.createElementNS("http://www.w3.org/2000/svg", "path");
    path.setAttribute("d", d);
    path.setAttribute("fill", LOGO_PATH_COLORS[index]!);
    path.setAttribute("fill-rule", "evenodd");
    svg.append(path);
  });
  return svg;
}

export class ContentUi {
  readonly host: HTMLElement;
  private readonly root: ShadowRoot;
  /** The frames' background, see [setFrameColors]. */
  private readonly frameStyle: HTMLStyleElement;
  private readonly icon: HTMLButtonElement;
  private readonly availability: HTMLElement;
  private announcementTimer?: ReturnType<typeof setTimeout>;
  private iconAnchor: IconAnchor | null = null;
  /** Only the active field's group, refreshed by form detection, never by a layout pass. */
  otpGroup?: readonly TextField[];
  private menu: Menu | null = null;
  private saveBar: SaveBar | null = null;
  private frameRequest = 0;
  /** The check of fields that stayed still, see [follow]. */
  private stillTimer: ReturnType<typeof setTimeout> | undefined;
  /** Frames in a row the placement didn't change. */
  private stillFrames = 0;
  /** What wakes [follow] while the icon or the menu shows; `null` otherwise. */
  private following: {
    abort: AbortController;
    fields: ResizeObserver | null;
    styles: MutationObserver;
    observed: Element[];
  } | null = null;
  /** The [layout] the UI was last placed for. */
  private placed: Placement | null = null;
  private anchor: { element: Element; measure: () => boolean } | null = null;
  private readonly abort = new AbortController();
  /** The `focusout` events that left the UI's frames, see [leftUi]. */
  private readonly focusouts = new WeakSet<Event>();
  /**
   * The host's container and the dialogs around it. The page moving the host,
   * or closing and reopening one of them, could put its own top layer over the
   * menu: the UI goes. And the host itself: `inert` on it goes as it comes.
   */
  private readonly placement = new MutationObserver((records) => {
    this.host.removeAttribute("inert");
    const moved = records.some(
      (record) =>
        (record.type === "attributes" && record.target !== this.host) ||
        Array.from(record.removedNodes).includes(this.host),
    );
    if (!moved) return;
    this.hideIcon();
    if (this.menu !== null) this.callbacks.menuDismissed();
  });

  constructor(
    private readonly doc: Document,
    private readonly callbacks: UiCallbacks,
    private readonly pageUrl: (path: string) => string,
    /** The origins the extension's pages may run as: only they get a token. */
    private readonly extensionOrigins: readonly string[],
    label: string,
    private readonly menuAvailable: string,
    /** The direction of the UI's language: the card beside the menu goes to its left first in "rtl". */
    private readonly direction: "ltr" | "rtl" = "ltr",
  ) {
    this.host = doc.createElement("div");
    this.host.setAttribute("style", HOST_STYLE);
    this.root = this.host.attachShadow({ mode: "closed" });
    const style = doc.createElement("style");
    style.textContent = SHADOW_CSS;
    this.frameStyle = doc.createElement("style");
    this.frameStyle.textContent = frameCss({ light: null, dark: null });
    this.icon = doc.createElement("button");
    this.icon.className = "icon";
    this.icon.type = "button";
    this.icon.hidden = true;
    if ("popover" in this.icon) this.icon.setAttribute("popover", "manual");
    this.icon.title = label;
    this.icon.setAttribute("aria-label", label);
    this.icon.setAttribute("aria-haspopup", "menu");
    this.icon.append(svgIcon(doc));
    this.availability = doc.createElement("div");
    this.availability.className = "availability";
    this.availability.setAttribute("role", "status");
    this.availability.setAttribute("aria-live", "polite");
    this.availability.setAttribute("aria-atomic", "true");
    this.root.append(style, this.frameStyle, this.icon, this.availability);

    const signal = this.abort.signal;
    this.icon.addEventListener(
      "click",
      (event) => {
        event.preventDefault();
        event.stopPropagation();
        if (!event.isTrusted) return;
        if (this.iconAnchor?.kind === "remote") this.iconAnchor.activate();
        else if (this.iconAnchor) this.callbacks.iconClicked(this.iconAnchor.element);
      },
      { signal },
    );
    // Keep the field's focus when the icon is pressed.
    this.icon.addEventListener("mousedown", (event) => event.preventDefault(), { signal });
    // Wherever the host is: the document hears a focusout from a page's
    // shadow root, closed too, as from the page's element. See [leftUi].
    this.host.addEventListener("focusout", (event) => this.focusouts.add(event), { capture: true, signal });
    const win = doc.defaultView!;
    doc.addEventListener("visibilitychange", () => this.follow(), { signal });
    win.addEventListener(
      "pointerdown",
      (event) => {
        // MenuFrames handles outside clicks on every document of a remote menu.
        if (this.menu?.remote === null && !event.composedPath().includes(this.host)) {
          if (event.composedPath()[0] !== this.menu.field) this.callbacks.menuDismissed();
        }
      },
      { capture: true, signal },
    );
    win.addEventListener(
      "keydown",
      (event) => {
        if (event.key === "Escape" && this.menu !== null && event.isTrusted) this.callbacks.menuDismissed();
      },
      { capture: true, signal },
    );
    // After the page's handlers: a field with suggestions of its own keeps the key.
    win.addEventListener("keydown", (event) => this.onKeydown(event), { signal });
  }

  /**
   * A trusted ArrowDown without modifiers in the field with the icon opens
   * the menu, as a click on the icon does, and moves focus into it. Not again
   * for each repeat of a held key.
   */
  private onKeydown(event: KeyboardEvent) {
    const field = this.iconTarget;
    if (field === null || event.key !== "ArrowDown" || !event.isTrusted || event.defaultPrevented) return;
    if (event.repeat || event.isComposing || event.altKey || event.ctrlKey || event.metaKey || event.shiftKey) return;
    // Keys go to what has focus; this sees into the field's closed shadow root too.
    if ((field.getRootNode() as Document | ShadowRoot).activeElement !== field || comboboxExpanded(field)) return;
    if (!arrowOpensMenu(field)) return;
    if (this.menu?.field === field) this.focusMenu();
    else if (!this.callbacks.arrowDownPressed(field)) return;
    event.preventDefault();
  }

  /**
   * The color under the frames of the menu, its card and the save bar until
   * their pages draw, for a light and a dark page: the browser theme's, which
   * the pages take too (../ui/storedTheme.ts), or null for Keyguard's. In the
   * closed shadow root, where the page can't change it.
   */
  setFrameColors(colors: FrameColors): void {
    this.frameStyle.textContent = frameCss(colors);
  }

  /**
   * Whether focus left the UI with [event], a `focusout`, as from the menu's
   * frame or the card's: the host may be in a page's shadow root, see
   * [containerFor], where the document hears the event as from the page's
   * element. Known once the event reached the host, after the capturing
   * listeners of the document.
   */
  leftUi(event: Event): boolean {
    return this.focusouts.has(event);
  }

  /** The field whose icon shows, if any. */
  get iconTarget(): TextField | null {
    return this.iconAnchor && this.iconAnchor.kind !== "remote" ? this.iconAnchor.element : null;
  }

  /** Tab can move focus from the field to its inline button. */
  get focusedIconField(): TextField | null {
    return this.root.activeElement === this.icon ? this.iconTarget : null;
  }

  get menuSignal() {
    return this.menu?.abort.signal;
  }

  /** The field of a local menu. A remote field stays in its original document. */
  get menuField(): TextField | null {
    return this.menu?.remote === null ? (this.menu.field as TextField) : null;
  }

  get menuHasFocus(): boolean {
    return this.menu !== null && (this.root.activeElement === this.menu.frame || this.menu.details?.focused === true);
  }

  /**
   * The field moved in a subframe, or one of the frames around it moved.
   * [place] is false from the layout watcher, which places the menu itself.
   */
  positionRemote(box: MenuBox, place = true): void {
    if (this.iconAnchor?.kind === "remote") this.iconAnchor.box = box;
    if (this.menu?.remote) this.menu.remote = box;
    if (place) this.position();
  }

  /** A local fallback in an embedded frame needs space for at least one row. */
  canFitMenu(field: TextField): boolean {
    const rect = field.getBoundingClientRect();
    return Math.max(rect.top, this.doc.defaultView!.innerHeight - rect.bottom) >= MENU_MIN_HEIGHT + 2 * MENU_GAP;
  }

  /** The popover of the menu, for the clickjacking checks. */
  get menuElement(): HTMLElement | null {
    return this.menu?.element ?? null;
  }

  /** The popover of the card beside the menu while it shows, for the clickjacking checks. */
  get menuDetailsElement(): HTMLElement | null {
    return this.menu?.details?.element ?? null;
  }

  /** The popover of the save bar, for the clickjacking checks. */
  get saveBarElement(): HTMLElement | null {
    return this.saveBar?.element ?? null;
  }

  /**
   * What the clickjacking checks of [popup] look at: its popover while it
   * shows, and the menu's field for the menu and the card beside it. `null`
   * when it doesn't show, or for an unknown popup.
   */
  guardTarget(popup: GuardedPopup): { element: HTMLElement; field: TextField | null } | null {
    let element: HTMLElement | null;
    switch (popup) {
      case "save_bar":
        element = this.saveBarElement;
        return element === null ? null : { element, field: null };
      case "menu":
        element = this.menuElement;
        break;
      case "menu_details":
        element = this.menuDetailsElement;
        break;
      default:
        return null;
    }
    const field = this.menuField;
    return element === null ? null : { element, field };
  }

  /**
   * Where the host goes for [field]: the innermost open modal dialog around
   * it, as the page outside is inert; else the root.
   */
  private containerFor(field: Element): Element {
    for (let node = flatParentOf(field); node !== null; node = flatParentOf(node)) {
      if (node.localName === "dialog" && matches(node, ":modal")) return node;
    }
    return this.doc.documentElement;
  }

  /**
   * Moves the host into [container]. False while the save bar is open: a
   * moved iframe reloads, and its one-time token is spent.
   */
  private place(container: Element): boolean {
    if (this.host.parentNode === container) return true;
    if (this.saveBar !== null && this.host.isConnected) return false;
    // Moving takes the popovers out of the top layer and reloads the menu.
    this.hideIcon();
    this.closeMenu();
    this.placement.disconnect();
    container.append(this.host);
    // Disconnecting dropped the records of an `inert` set since.
    this.host.removeAttribute("inert");
    this.placement.observe(this.host, { attributeFilter: ["inert"] });
    // The container, for the host, and every dialog around it: re-showing a
    // modal dialog over the menu needs `close()` first, which drops `open`.
    for (let node: Element | null = container; node !== null; node = flatParentOf(node)) {
      if (node === container || node.localName === "dialog") {
        this.placement.observe(node, { childList: node === container, attributeFilter: ["open"] });
      }
    }
    return true;
  }

  private originHost?: HTMLElement;
  private originLoaded = false;

  get menuOriginReady() {
    return this.originLoaded && this.originHost?.isConnected === true;
  }

  /**
   * In Chromium, introducing a new out-of-process frame while an embedded
   * input has focus can send the second keystroke to the top document.
   * Establish the extension origin before focus, without a menu, script,
   * port or token. This frame must stay connected while the field is in use.
   */
  prepareMenuOrigin() {
    if (this.originHost?.isConnected) return;
    this.releaseMenuOrigin();
    // The icon host moves into modal dialogs. Moving the frame with it
    // would reload it just as the input receives focus.
    const host = this.doc.createElement("div");
    host.hidden = true;
    host.inert = true;
    const frame = this.doc.createElement("iframe");
    frame.hidden = true;
    frame.inert = true;
    frame.tabIndex = -1;
    frame.referrerPolicy = "no-referrer";
    frame.src = this.pageUrl("/inline-origin.html");
    this.originHost = host;
    frame.addEventListener(
      "load",
      () => {
        if (this.originHost === host) this.originLoaded = true;
      },
      { once: true, signal: this.abort.signal },
    );
    host.attachShadow({ mode: "closed" }).append(frame);
    this.doc.documentElement.append(host);
  }

  releaseMenuOrigin() {
    this.originHost?.remove();
    this.originHost = undefined;
    this.originLoaded = false;
  }

  showIcon(field: TextField, delegated = false): void {
    this.drawIcon({ kind: delegated ? "delegated" : "local", element: field });
  }

  showRemoteIcon(frame: HTMLElement, box: MenuBox, activate: () => void): boolean {
    return this.drawIcon({ kind: "remote", element: frame, box, activate });
  }

  hideRemoteIcon(): void {
    if (this.iconAnchor && this.iconAnchor.kind !== "local") this.hideIcon();
  }

  private drawIcon(anchor: IconAnchor): boolean {
    // Kept out of the field's dialog, the icon would be inert.
    if (!this.place(this.containerFor(anchor.element))) {
      this.hideIcon();
      return false;
    }
    const changed = this.iconAnchor?.element !== anchor.element;
    const raise = changed || !matches(this.icon, ":popover-open");
    this.iconAnchor = anchor;
    const remote = anchor.kind === "remote";
    this.icon.tabIndex = remote ? -1 : 0;
    if (remote) this.icon.setAttribute("aria-hidden", "true");
    else this.icon.removeAttribute("aria-hidden");
    this.icon.classList.toggle("delegated", anchor.kind === "delegated");
    this.icon.style.visibility = "visible";
    this.icon.hidden = false;
    this.position();
    // For another field, again: over what the page opened since, as its dialog.
    if (raise && !this.icon.hidden) {
      this.show(this.icon);
      this.appear(this.icon);
    }
    if (changed) {
      this.clearAnnouncement();
      // The field document owns the keyboard button, even when a parent draws the icon.
      // Give assistive technology time to register the empty region and focus to settle.
      if (!remote && !this.icon.hidden) {
        const field = anchor.element;
        this.announcementTimer = setTimeout(() => {
          if (
            this.iconTarget === field &&
            field.isConnected &&
            this.doc.hasFocus() &&
            (field.getRootNode() as Document | ShadowRoot).activeElement === field &&
            !this.menu &&
            !comboboxExpanded(field) &&
            arrowOpensMenu(field)
          )
            this.availability.textContent = this.menuAvailable;
        }, 150);
      }
    }
    this.follow();
    return !this.icon.hidden;
  }

  announceSuggestions(message: string) {
    this.clearAnnouncement();
    this.availability.textContent = message;
  }

  clearAnnouncement() {
    clearTimeout(this.announcementTimer);
    this.availability.textContent = "";
  }

  /** Scales [element] in with a fade, unless the user asked for reduced motion. */
  private appear(element: HTMLElement) {
    const win = this.doc.defaultView;
    if (
      typeof element.animate !== "function" ||
      win?.matchMedia?.("(prefers-reduced-motion: reduce)").matches !== false
    )
      return;
    element.animate(
      [
        { opacity: 0, transform: `scale(${ICON_APPEAR_SCALE})` },
        { opacity: 1, transform: "none" },
      ],
      {
        duration: ICON_APPEAR_MS,
        easing: EASE_STANDARD,
      },
    );
  }

  hideIcon(): void {
    this.clearAnnouncement();
    this.iconAnchor = null;
    this.icon.hidden = true;
    this.hide(this.icon);
    this.watchLayout();
  }

  /**
   * Opens the menu below [field] and hands [token] to it once it loads. The
   * menu is in the top layer at once, but hidden until its page tells its
   * height, or MENU_REVEAL_TIMEOUT_MS passed: it shows at the size of its
   * rows, not of a placeholder.
   *
   * [details]: the page of the card beside it and its token. It loads with
   * the menu, in the top layer but hidden: Firefox lays out no frame that
   * isn't displayed. It shows on [showMenuDetails]. Focus moves into it on
   * the background's word only, see [focusMenuDetails].
   */
  openMenu(
    anchor: TextField | { frame: HTMLElement; box: MenuBox },
    token: string,
    page: string,
    details?: { token: string; page: string },
  ): void {
    const field = "frame" in anchor ? anchor.frame : anchor;
    const box = "frame" in anchor ? anchor.box : null;
    // A replacement already has its own focused field, possibly in another frame.
    this.closeMenu(false);
    if (!this.place(this.containerFor(field))) return;
    const popup = this.createPopup("menu", page, token, () => {
      menu.ready = true;
      this.passFocus(menu);
    });
    const menu: Menu = {
      ...popup,
      field,
      remote: box,
      height: MENU_MIN_HEIGHT * 2,
      details:
        details === undefined
          ? null
          : new DetailsCard(
              this.createPopup("menu-details", details.page, details.token),
              popup.frame,
              this.root,
              // As wide as the menu.
              { width: MENU_WIDTH, margin: MENU_GAP, rtl: this.direction === "rtl" },
              (report) => this.callbacks.popupShown(report),
            ),
      ready: false,
      focus: false,
      shown: false,
    };
    menu.element.classList.add("pending");
    const reveal = setTimeout(() => this.revealMenu(menu), MENU_REVEAL_TIMEOUT_MS);
    menu.abort.signal.addEventListener("abort", () => clearTimeout(reveal), { once: true });
    this.menu = menu;
    if (!("frame" in anchor)) watchCombobox(anchor, menu.abort.signal, () => this.closeMenu(false));
    this.position();
    if (this.menu !== menu) return;
    this.show(menu.element);
    // After the menu, above it in the top layer: the only place either is shown.
    if (menu.details !== null) this.show(menu.details.popover);
    this.follow();
  }

  /** Shows the menu that [openMenu] hid; its page's click gate starts. */
  private revealMenu(menu: Menu) {
    if (menu.shown || this.menu !== menu) return;
    menu.shown = true;
    menu.element.classList.remove("pending");
    // The card of a row selected meanwhile.
    menu.details?.menuRevealed();
    this.callbacks.popupShown({ popup: "menu", shown: true });
    this.passFocus(menu);
  }

  /**
   * Moves focus from the field into the menu once its page loaded and it
   * shows: the frame takes it, and the page hands it to its first row on the
   * background's word (see [UiCallbacks.menuFocused]).
   */
  focusMenu(): void {
    const menu = this.menu;
    if (menu === null) return;
    menu.focus = true;
    this.passFocus(menu);
  }

  /** Moves focus into the menu, if asked for, once it's ready and shows: a hidden frame takes none. */
  private passFocus(menu: Menu) {
    if (!menu.focus || !menu.ready || !menu.shown) return;
    menu.focus = false;
    // Not when the user went on from the field since, also to another frame:
    // this document keeps its active element then.
    if (this.doc.hasFocus() && (menu.field.getRootNode() as Document | ShadowRoot).activeElement === menu.field) {
      menu.frame.focus({ preventScroll: true });
      this.callbacks.menuFocused();
    }
  }

  /** Sizes the menu to the [height] of its page's content; the first one shows it, see [openMenu]. */
  resizeMenu(height: number): void {
    const menu = this.menu;
    if (menu === null) return;
    menu.height = Math.min(Math.max(Math.round(height), MENU_MIN_HEIGHT), MENU_MAX_HEIGHT);
    this.position();
    this.revealMenu(menu);
  }

  /**
   * Shows the card beside the menu, level with its selected row: [top] and
   * [row], the row's top and height in the menu's frame; [height], the height
   * of the card's content. See [DetailsCard.show].
   */
  showMenuDetails(top: number, row: number, height: number): void {
    this.menu?.details?.show(top, row, height);
  }

  hideMenuDetails(): void {
    this.menu?.details?.hide();
  }

  /** Moves focus into the frame of [popup], see [focusMenuDetails] and [focusMenuFrame]; false for an unknown one. */
  focusPopup(popup: "menu" | "menu_details"): boolean {
    switch (popup) {
      case "menu":
        return this.focusMenuFrame();
      case "menu_details":
        return this.focusMenuDetails();
      default:
        return false;
    }
  }

  /**
   * Moves focus from the menu's frame into the card's, which shows: on the
   * background's word, after a trusted key in the menu. The card's page then
   * focuses a field when the background tells it to: the page can focus the
   * frame too. False when focus isn't in the menu, or the card doesn't show.
   */
  focusMenuDetails(): boolean {
    return this.menu?.details?.focus() ?? false;
  }

  /** Moves focus from the card's frame back into the menu's, as [focusMenuDetails]. False when focus isn't in the card. */
  focusMenuFrame(): boolean {
    return this.menu?.details?.focusMenu() ?? false;
  }

  closeMenu(restoreFocus = true): void {
    const menu = this.menu;
    if (menu === null) return;
    // Focus in the menu or its card goes back to its field: Escape, Tab or an action closed it.
    const focused = this.menuHasFocus;
    menu.abort.abort();
    menu.element.remove();
    menu.details?.remove();
    this.menu = null;
    this.watchLayout();
    if (restoreFocus && focused && !menu.remote) menu.field.focus({ preventScroll: true });
  }

  /** A short, non-interactive notice in the merchant document, even if the popup closed. */
  showNotice(text: string): void {
    if (!this.host.isConnected) this.place(this.doc.documentElement);
    this.root.querySelector(".notice")?.remove();
    const notice = this.doc.createElement("div");
    notice.className = "notice";
    notice.dir = this.direction;
    notice.setAttribute("role", "alert");
    notice.textContent = text;
    this.root.append(notice);
    setTimeout(() => notice.remove(), 8000);
  }

  /** Opens the save bar at the top right of the window. */
  openSaveBar(token: string, page: string): void {
    this.closeSaveBar();
    // At the root: a dialog may close or go while the bar shows.
    this.place(this.doc.documentElement);
    const bar: SaveBar = { ...this.createPopup("save-bar", page, token), height: SAVE_BAR_HEIGHT };
    const style = bar.element.style;
    style.top = `${SAVE_BAR_MARGIN}px`;
    style.right = `${SAVE_BAR_MARGIN}px`;
    style.left = "auto";
    this.saveBar = bar;
    this.placeSaveBar();
    this.doc.defaultView!.addEventListener("resize", () => this.placeSaveBar(), { signal: bar.abort.signal });
    this.show(bar.element);
  }

  /** Sizes the save bar to the [height] of its content, within its bounds and the window. */
  resizeSaveBar(height: number): void {
    if (this.saveBar === null) return;
    this.saveBar.height = Math.min(Math.max(Math.round(height), SAVE_BAR_MIN_HEIGHT), SAVE_BAR_MAX_HEIGHT);
    this.placeSaveBar();
  }

  /** Fits the save bar in the window, less the margins: a taller page scrolls in it. */
  private placeSaveBar() {
    const bar = this.saveBar;
    if (bar === null) return;
    const win = this.doc.defaultView!;
    const width = Math.min(SAVE_BAR_WIDTH, win.innerWidth - 2 * SAVE_BAR_MARGIN);
    const height = Math.max(Math.min(bar.height, win.innerHeight - 2 * SAVE_BAR_MARGIN), SAVE_BAR_MIN_HEIGHT);
    bar.element.style.width = `${Math.round(Math.max(width, 0))}px`;
    bar.element.style.height = `${Math.round(height)}px`;
  }

  closeSaveBar(): void {
    this.saveBar?.abort.abort();
    this.saveBar?.element.remove();
    this.saveBar = null;
  }

  /** Removes everything from the page. */
  destroy(): void {
    this.clearAnnouncement();
    this.abort.abort();
    this.placement.disconnect();
    this.stopFollowing();
    this.releaseMenuOrigin();
    this.host.remove();
    this.menu = null;
    this.saveBar = null;
    this.iconAnchor = null;
  }

  /** [onReady]: its page loaded, and has the token. */
  private createPopup(kind: PopupKind, page: string, token: string, onReady?: () => void): Popup {
    const element = this.doc.createElement("div");
    element.className = `popup ${kind}`;
    if ("popover" in element) element.setAttribute("popover", "manual");
    const frame = this.doc.createElement("iframe");
    frame.src = this.pageUrl(page);
    frame.setAttribute("referrerpolicy", "no-referrer");
    frame.setAttribute("allow", "");
    const abort = new AbortController();
    this.abort.signal.addEventListener("abort", () => abort.abort(), { signal: abort.signal });
    // The token goes to this frame once its page loaded, which listens by
    // then, and only while it shows one of the extension's pages: the page may
    // navigate the frame, but then the origin is another, and the browser
    // drops the message. The extension's page sends it to the background.
    frame.addEventListener(
      "load",
      () => {
        const target = frame.contentWindow;
        if (target === null) return;
        for (const origin of this.extensionOrigins) {
          try {
            target.postMessage({ type: BIND_MESSAGE, token }, origin);
          } catch {
            // Not an origin the browser takes.
          }
        }
        onReady?.();
      },
      { signal: abort.signal },
    );
    element.append(frame);
    this.root.append(element);
    return { element, frame, abort };
  }

  /** Shows a popover at the top of the top layer: an open one again, to be over what opened since. */
  private show(element: HTMLElement) {
    if (typeof element.showPopover === "function") {
      try {
        this.hide(element);
        element.showPopover();
        return;
      } catch {
        // Not connected, or the browser refused: fall back to a fixed box.
      }
    }
    element.classList.add("open");
  }

  private hide(element: HTMLElement) {
    if (matches(element, ":popover-open")) element.hidePopover();
  }

  /**
   * Follows the fields while the icon or the menu shows, in a document the
   * user sees. Once a frame while they move: pages move fields without a
   * scroll too, as for a message shown above them. After STILL_FRAMES frames
   * without a move, every STILL_CHECK_MS, until a scroll, a resize of the
   * window or of a field, a focus change or a change of the page (see
   * [pageChanged]) has it check every frame again.
   */
  private follow() {
    if (this.watchLayout()) this.wake();
  }

  /** Share the layout watcher with the field or frame of a menu in the top document. */
  followAnchor(element: Element, measure: () => boolean, signal: AbortSignal): void {
    this.anchor = { element, measure };
    signal.addEventListener("abort", () => {
      this.anchor = null;
      this.watchLayout();
    });
    this.follow();
  }

  /** The page changed, as the content script's watcher saw: its fields may have moved. */
  pageChanged(): void {
    this.wake();
  }

  /** Checks every frame again, while [follow] follows. */
  private wake() {
    if (this.following === null) return;
    this.stillFrames = 0;
    if (this.stillTimer !== undefined) clearTimeout(this.stillTimer);
    this.stillTimer = undefined;
    if (this.frameRequest === 0) this.frameRequest = this.doc.defaultView!.requestAnimationFrame(() => this.onFrame());
  }

  private onFrame() {
    this.frameRequest = 0;
    const moved = this.reposition();
    if (this.following === null) return;
    this.stillFrames = moved ? 0 : this.stillFrames + 1;
    if (this.stillFrames < STILL_FRAMES)
      this.frameRequest = this.doc.defaultView!.requestAnimationFrame(() => this.onFrame());
    else this.stillTimer = setTimeout(() => this.onStillCheck(), STILL_CHECK_MS);
  }

  private onStillCheck() {
    this.stillTimer = undefined;
    const moved = this.reposition();
    if (this.following === null) return;
    if (moved) this.wake();
    else this.stillTimer = setTimeout(() => this.onStillCheck(), STILL_CHECK_MS);
  }

  /** Places the UI again if the [layout] changed; whether it did. */
  private reposition(): boolean {
    if (!this.watchLayout()) return false;
    const moved = this.anchor?.measure() ?? false;
    const layout = this.layout();
    if (this.placed !== null && samePlacement(layout, this.placed) && this.menu?.field.isConnected !== false)
      return moved;
    this.placed = layout;
    this.position(layout);
    return true;
  }

  /**
   * Keeps what wakes [follow] while the icon or the menu shows in a document
   * the user sees: listeners for scrolls, resizes and focus changes, and an
   * observer of the size of the fields. Otherwise stops it all, and returns
   * false.
   */
  private watchLayout(): boolean {
    const fields: Element[] = [];
    for (const field of [this.iconAnchor?.element, this.menu?.field, this.anchor?.element])
      if (field && !fields.includes(field)) fields.push(field);
    // The outer digits can move or resize without changing the focused field.
    if (this.otpGroup?.some((digit) => fields.includes(digit))) {
      for (const digit of this.otpGroup) if (digit.isConnected && !fields.includes(digit)) fields.push(digit);
    }
    if (this.doc.hidden || fields.length === 0) {
      this.stopFollowing();
      return false;
    }
    if (this.following === null) {
      const abort = new AbortController();
      const win = this.doc.defaultView!;
      const wake = () => this.wake();
      const options = { capture: true, passive: true, signal: abort.signal };
      win.addEventListener("scroll", wake, options);
      win.addEventListener("resize", wake, options);
      win.visualViewport?.addEventListener("scroll", wake, options);
      win.visualViewport?.addEventListener("resize", wake, options);
      this.doc.addEventListener("focusin", wake, options);
      this.doc.addEventListener("focusout", wake, options);
      const resize = typeof ResizeObserver === "function" ? new ResizeObserver(wake) : null;
      this.following = { abort, fields: resize, styles: new MutationObserver(wake), observed: [] };
    }
    const following = this.following;
    if (
      fields.length !== following.observed.length ||
      fields.some((field, index) => field !== following.observed[index])
    ) {
      following.fields?.disconnect();
      following.styles.disconnect();
      for (const field of fields) {
        following.fields?.observe(field);
        following.styles.observe(field, { attributes: true, attributeFilter: ["style", "class", "dir"] });
      }
      following.observed = fields;
    }
    return true;
  }

  private stopFollowing() {
    if (this.frameRequest !== 0) this.doc.defaultView?.cancelAnimationFrame(this.frameRequest);
    this.frameRequest = 0;
    if (this.stillTimer !== undefined) clearTimeout(this.stillTimer);
    this.stillTimer = undefined;
    this.stillFrames = 0;
    this.following?.abort.abort();
    this.following?.fields?.disconnect();
    this.following?.styles.disconnect();
    this.following = null;
  }

  /** Shared by the local renderer and the field document of an embedded menu. */
  fieldBox(
    field: TextField,
    { left, top, width, height }: MenuBox,
    style = this.doc.defaultView!.getComputedStyle(field),
  ) {
    const box: MenuBox & { icon: NonNullable<MenuBox["icon"]> } = {
      left,
      top,
      width,
      height,
      icon: iconMetrics(style),
    };
    if (this.otpGroup?.includes(field)) box.group = digitBounds(field, box, this.otpGroup);
    return box;
  }

  /** The [Placement] now. */
  private layout(): Placement {
    const win = this.doc.defaultView!;
    // The delegated button is keyboard-only. MenuFrames measures its input once.
    const local = this.iconAnchor?.kind === "local" ? this.iconAnchor.element : null;
    const rect = local && this.fieldBox(local, local.getBoundingClientRect());
    const icon = this.iconAnchor?.kind === "remote" ? this.iconAnchor.box : rect;
    const field = this.menuField;
    // Read once when the icon is on the menu's field.
    const menu =
      this.menu?.remote ??
      (field === null ? null : field === local ? rect : this.fieldBox(field, field.getBoundingClientRect()));
    // Pinching and panning change the visible area without moving the field
    // in layout viewport coordinates, where fixed popovers are positioned.
    const visual = win.visualViewport;
    const viewport = {
      left: visual?.offsetLeft ?? 0,
      top: visual?.offsetTop ?? 0,
      width: visual?.width ?? win.innerWidth,
      height: visual?.height ?? win.innerHeight,
    };
    return { viewport, icon, menu };
  }

  private position(layout: Placement = this.layout()) {
    const field = this.iconAnchor?.element;
    if (field && layout.icon) {
      if (gone(field, layout.icon)) {
        this.hideIcon();
      } else {
        this.icon.classList.toggle("focused", layout.icon.icon?.focused === true);
        const position = iconPosition(layout.icon, layout.viewport);
        this.icon.style.visibility = position ? "visible" : "hidden";
        if (position) {
          this.icon.style.width = this.icon.style.height = `${position.size}px`;
          this.icon.style.left = `${position.left}px`;
          this.icon.style.top = `${position.top}px`;
        }
      }
    }
    const menu = this.menu;
    if (menu !== null && layout.menu !== null) {
      const rect = fieldBounds(layout.menu);
      const fieldBottom = rect.top + rect.height;
      const { viewport } = layout;
      const right = viewport.left + viewport.width;
      const bottom = viewport.top + viewport.height;
      // IntersectionObserver uses the layout viewport even while the user pans.
      if (
        gone(menu.field, rect) ||
        rect.left + rect.width <= viewport.left ||
        fieldBottom <= viewport.top ||
        rect.left >= right ||
        rect.top >= bottom
      ) {
        this.callbacks.menuDismissed();
        return;
      }
      const { start, end } = rowEdges(rect);
      const width = Math.min(Math.max(end - start, MENU_WIDTH), viewport.width - 2 * MENU_GAP);
      // The space below and above the field, less the gaps to it and to the
      // frame's edge. In a small frame, as an embedded sign-in page, the menu
      // gets the larger and scrolls.
      const below = bottom - fieldBottom - 2 * MENU_GAP;
      const above = rect.top - viewport.top - 2 * MENU_GAP;
      const downwards = below >= menu.height || below >= above;
      const height = Math.round(Math.max(Math.min(menu.height, downwards ? below : above), MENU_MIN_HEIGHT));
      const top = downwards ? fieldBottom + MENU_GAP : rect.top - MENU_GAP - height;
      // The menu follows the text edge, opposite the icon, even for a whole row of digits.
      const aligned = rect.icon?.left ? end - width : start;
      const left = Math.min(Math.max(aligned, viewport.left + MENU_GAP), right - width - MENU_GAP);
      const box = {
        left: Math.round(left),
        top: Math.round(Math.max(viewport.top + MENU_GAP, Math.min(top, bottom - height - MENU_GAP))),
        width: Math.round(width),
        height,
      };
      const style = menu.element.style;
      style.left = `${box.left}px`;
      style.top = `${box.top}px`;
      style.width = `${box.width}px`;
      style.height = `${box.height}px`;
      // After the menu: the card follows it, as when it flips above the field.
      menu.details?.menuPlaced(box, viewport);
    }
  }
}

/** Whether ArrowDown in [field] may open its menu: in a textarea with text, it moves the caret through a key's lines. */
function arrowOpensMenu(field: TextField): boolean {
  return !isTextArea(field) || field.value === "";
}
