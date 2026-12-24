// The content script: finds login fields, shows the inline icon and menu,
// fills what the background sends to this frame, and reports submitted
// passwords for the save bar. It runs in the isolated world of every http(s)
// frame and of about:blank frames that inherit an http(s) origin.
//
// It never fills on its own: fills come from the background after a trusted
// click in the inline menu, a click in the popup, or the keyboard shortcut.
// The password and authenticator steps of that sign-in may follow without a
// click in the top frame, as the background decides
// (../../src/lib/content/passwordStep.ts). After a login fill, it selects
// the sign-in button when the background asks
// (../../src/lib/content/submit.ts).
import { AutoMenuController, type MenuTarget } from "../../src/lib/content/autoMenu";
import { identityReport, isIdentityField } from "../../src/lib/content/identities";
import { fillIdentity } from "../../src/lib/content/fillIdentity";
import { CardDocument } from "../../src/lib/content/cards";
import { browser } from "wxt/browser";
import type { ContentScriptContext } from "wxt/utils/content-script-context";
import { defineContentScript } from "wxt/utils/define-content-script";
import { comboboxExpanded } from "../../src/lib/content/combobox";
import {
  claimOf,
  detectFormOf,
  detectForms,
  formRootOf,
  inputOf,
  isFillableType,
  isSignupEmail,
  roleIn,
  textFieldOf,
  type DetectedForm,
  type DetectOptions,
  type FieldRole,
  type FormRoot,
  type TextField,
} from "../../src/lib/content/detect";
import {
  fillLogin,
  setFieldValue,
  fillNewPassword,
  fillOtp,
  hasWritableLogin,
  pageForm,
  type FieldCheck,
  type FillResult,
  type FilledValue,
  type LoginValues,
} from "../../src/lib/content/fill";
import {
  browserLayout,
  fieldExposure,
  fieldRefusal,
  fieldShown,
  frameElementOf,
  frameExposure,
  isOpaqueOrigin,
  MIN_SHOWN_OPACITY,
  ownOrigin,
  popupCenter,
  popupExposure,
  sameOriginFrames,
  TopLayerWatch,
  type Layout,
  type WatchedDocument,
} from "../../src/lib/content/guards";
import { isTextArea } from "../../src/lib/content/fieldHints";
import { fillKey } from "../../src/lib/content/keys";
import { MenuFrames } from "../../src/lib/content/menuFrames";
import { orphanSafe } from "../../src/lib/content/orphan";
import { paymentRole } from "../../src/lib/content/paymentClassifier";
import { TotpStepReporter } from "../../src/lib/content/totpStep";
import { PasswordStepReporter, type StepReport } from "../../src/lib/content/passwordStep";
import { SaveTracker } from "../../src/lib/content/save";
import { shadowRootReader, type ClosedRootApi } from "../../src/lib/content/shadowRoots";
import { submitAfterFill, watchSignIn, type SignInWatch, type SubmitOptions } from "../../src/lib/content/submit";
import { ContentUi } from "../../src/lib/content/ui";
import { PageWatcher, PAGE_SCAN_MS } from "../../src/lib/content/watch";
import { t, uiDirection } from "../../src/lib/i18n";
import { watchOptions, type ExtensionOptions, type ObservableStorageArea } from "../../src/lib/options/store";
import {
  documentCommandOf,
  isAutomaticMenuRole,
  MAX_MENU_QUERY,
  MENU_DETAILS_PAGE,
  MENU_PAGE,
  parseFrameCheck,
  randomToken,
  SAVE_BAR_PAGE,
  type ContentCommand,
  type ContentMessage,
  type ContentRequest,
  type DocumentResult,
  type FillCommand,
  type FillTarget,
  type GuardedPopup,
  type MenuOpenResult,
  type MenuTrigger,
  type UiToken,
} from "../../src/lib/page/messages";
import { MIN_VISIBLE_MS, tracksVisibility } from "../../src/lib/ui/clickGate";
import { frameColors, watchTheme } from "../../src/lib/ui/storedTheme";
import { extensionPageOrigins } from "../../src/lib/util/browserInfo";
import { isObject } from "../../src/lib/util/json";

export default defineContentScript({
  matches: ["http://*/*", "https://*/*"],
  allFrames: true,
  matchAboutBlank: true,
  runAt: "document_idle",
  // WXT's start message would be visible to the page.
  noScriptStartedPostMessage: true,
  main(ctx) {
    startContentScript(ctx);
  },
});

/**
 * The frame's own origin: what it really runs as, unlike its URL in a sandbox,
 * or in an about:blank or srcdoc frame, which runs as its parent's.
 */
function frameOrigin(): string | null {
  if (isOpaqueOrigin(window)) return null;
  const origin = ownOrigin(window);
  return /^https?:\/\//.test(origin) ? origin : null;
}

function startContentScript(ctx: ContentScriptContext) {
  // A sandboxed or opaque frame gets nothing (CVE-2025-65203).
  const origin = frameOrigin();
  if (origin === null) return;

  // This document's token, in the isolated world only. Requests carry it, and
  // commands for another document of this frame are refused as for another
  // origin, see ../../src/lib/page/messages.ts.
  const documentToken = randomToken();
  const sendMessage = orphanSafe(ctx, (message: ContentMessage) => browser.runtime.sendMessage(message));
  function send<T>(request: ContentRequest): Promise<T | undefined> {
    return sendMessage({ ...request, doc: documentToken }) as Promise<T | undefined>;
  }

  const doc = document;
  const isTop = window === window.top;
  const needsMenuOrigin = !isTop && !import.meta.env.FIREFOX && !import.meta.env.SAFARI;
  const abort = new AbortController();
  const signal = abort.signal;
  ctx.onInvalidated(() => abort.abort());

  // Observe dismissal before ContentUi or MenuFrames closes the menu.
  window.addEventListener("pointerdown", onMenuPress, { capture: true, signal });
  window.addEventListener("keydown", onMenuKey, { capture: true, signal });

  const ui: ContentUi = new ContentUi(
    doc,
    {
      iconClicked: (field) => toggleMenu(field),
      // The UI focuses a local menu of the field itself: this is for the rest.
      arrowDownPressed: (field) => {
        if (menuField() !== field) return openMenu(field, "keyboard") !== null;
        focusMenu();
        return true;
      },
      menuFocused: () => void send({ kind: "menu_focus" }),
      menuDismissed: () => closeMenu(),
      popupShown: (report) => void send({ kind: "popup_shown", ...report }),
    },
    (path) => browser.runtime.getURL(path as never),
    extensionPageOrigins(browser.runtime),
    t("browser_extension_name"),
    t("browser_extension_menu_available"),
    // The UI's language, not the page's: the card beside the menu reads in it.
    uiDirection(),
  );
  ctx.onInvalidated(() => ui.destroy());

  const dom = (browser as unknown as { dom?: ClosedRootApi }).dom;
  const shadowRootOf = shadowRootReader(dom, ui.host, { everyHost: false });
  const layout = browserLayout(doc, shadowRootOf);
  // The checks before an action, and the watch of the page's top layer while a
  // popup is open, look into closed roots of built-in elements too.
  const guardReader = shadowRootReader(dom, ui.host, { everyHost: true });
  const guardLayout = browserLayout(doc, guardReader);
  const remote = new MenuFrames(window, ui, guardLayout, send, (field) => {
    if (!signal.aborted && !ui.menuField && focusedInput() === field) evaluate(field);
  });
  signal.addEventListener("abort", () => remote.dismiss());

  function menuField() {
    return remote.menuOpen ? remote.field : ui.menuField;
  }

  // Restoring the input from a menu is not a new request for suggestions.
  let restoring = false;
  function closeMenu() {
    releaseFieldMenu();
    remote.dismiss();
    closeLocalMenu();
  }

  function closeLocalMenu(restore = true) {
    whileRestoring(restore, () => ui.closeMenu(restore));
  }

  function whileRestoring<T>(restore: boolean, run: () => T): T {
    restoring = restore;
    try {
      return run();
    } finally {
      restoring = false;
    }
  }

  function focusMenu() {
    if (remote.field) remote.focus();
    else ui.focusMenu();
  }

  /**
   * The frame elements that hold this frame, up through the ancestors of its
   * origin, each with its document; `null` when there are too many to check.
   * A parent of another origin isn't among them, see [checkAncestors].
   */
  function ancestors(): (WatchedDocument & { layout: Layout })[] | null {
    return (
      sameOriginFrames(window)?.map((frame) => ({
        doc: frame.ownerDocument,
        host: frame,
        layout: browserLayout(frame.ownerDocument, guardReader),
      })) ?? null
    );
  }

  const topLayer = new TopLayerWatch({
    // Each document on a remote menu's path watches its own top layer.
    documents: () => [{ doc, host: ui.host, layout: guardLayout }, ...(remote.menuOpen ? [] : (ancestors() ?? []))],
    open: () => remote.menuOpen || ui.menuElement !== null || ui.saveBarElement !== null,
  });
  signal.addEventListener("abort", () => topLayer.stop());

  function startMenuWatch() {
    // A child can switch between local and remote without an idle frame.
    // Only the local menu needs to watch its same-origin ancestors too.
    if (!isTop) topLayer.stop();
    topLayer.start();
  }

  /** The password fields seen on the page, as show/hide toggles make them text: the [PageWatcher] adds them. */
  const passwordFields = new WeakSet<HTMLInputElement>();
  const detect: DetectOptions = {
    shadowRootOf,
    rendered: (input) => layout.rendered(input),
    ignore: ui.host,
    wasPassword: (input) => passwordFields.has(input),
  };
  /** Why a fill may not write into a field, see [fieldRefusal]: one from the menu or of a password step. */
  const fieldCheck: FieldCheck = (input) => fieldRefusal(input, layout);
  /** Whether a fill may write into a field: for detection, password steps and the sign-in too. */
  const canFill = (input: HTMLInputElement) => fieldCheck(input) === null;
  /** Why the popup's fill may not write into a field: a faded one still takes it. */
  const pageFieldCheck: FieldCheck = (input) => fieldRefusal(input, layout, MIN_SHOWN_OPACITY);
  /** Whether the popup's fill may write into a field: it picks the form it fills by this. */
  const pageCanFill = (input: HTMLInputElement) => pageFieldCheck(input) === null;

  // Only our own menu may cover subsequent fields, including in shadow roots.
  const formLayout = browserLayout(doc, guardReader, ui.host);
  const cards = new CardDocument(doc, detect, formLayout);

  /** Values Keyguard filled from the vault, to tell them from typed ones. */
  const filled = new WeakMap<HTMLInputElement, string>();
  const filledValue: FilledValue = (input) => filled.get(input);
  /** The last field with a role that had focus. */
  let lastField: TextField | null = null;
  /** When [lastField] got focus, by `Date.now()`: the popup fills the frame focused last. */
  let focusedAt: number | null = null;

  // region Options

  /** The options, read lazily once a frame has fields to handle. */
  let options: ExtensionOptions | null = null;
  let optionsRead: Promise<void> | null = null;

  /** Reads the options, then follows their changes; resolves on the first read. */
  function readOptions(): Promise<void> {
    optionsRead ??= new Promise((resolve) => {
      if (signal.aborted) return;
      // A menu opens only once the options are read: its frame's color comes with them.
      watchFrameTheme();
      const stop = watchOptions(browser.storage.local as unknown as ObservableStorageArea, (next) => {
        if (options?.fillTotpStep && !next.fillTotpStep) totpSteps.cancel();
        options = next;
        resolve();
        const field = remote.field ?? ui.menuField;
        if (!next.inlineMenu || !next.autoShowInlineMenu) autoMenu.cancel();
        if (!next.inlineMenu) ui.releaseMenuOrigin();
        else prepareEmbeddedForm();
        if (
          !next.inlineMenu ||
          (!next.identities && currentMenu?.role === "identity") ||
          (!next.cards && field && !isTextArea(field) && cards.isCardField(field))
        ) {
          ui.hideIcon();
          closeMenu();
        } else if (!next.autoShowInlineMenu && currentMenu?.trigger === "focus") closeMenu();
        // The first read shows the icon of the field that asked for them.
        const active = textFieldOf(deepActiveElement());
        if (next.inlineMenu && active !== null) evaluate(active);
      });
      signal.addEventListener("abort", stop);
    });
    return optionsRead;
  }

  // endregion

  // region Theme

  let themeWatched = false;

  /**
   * Firefox: follows the browser's theme for the color under the frames of
   * the menu and the save bar while their pages load. Once one may open: most
   * frames never show one.
   */
  function watchFrameTheme() {
    if (!import.meta.env.FIREFOX || themeWatched || signal.aborted) return;
    themeWatched = true;
    const stop = watchTheme(browser.storage.local as unknown as ObservableStorageArea, (theme) =>
      ui.setFrameColors(frameColors(theme)),
    );
    signal.addEventListener("abort", stop);
  }

  // endregion

  // region Fields and the inline icon

  function deepActiveElement(): Element | null {
    let element = doc.activeElement;
    for (let depth = 0; element !== null && depth < 32; depth++) {
      const inner = shadowRootOf(element)?.activeElement ?? null;
      if (inner === null) break;
      element = inner;
    }
    return element;
  }

  /**
   * The form of [input], [form] when detected already, and the input's role
   * in it. A card field or a key field has no login form, as in [claimOf].
   * A textarea can hold a public key or a street address.
   */
  function roleOf(input: TextField, form?: DetectedForm | null): { form: DetectedForm | null; role: FieldRole } | null {
    const isCard = (field: HTMLInputElement) =>
      location.protocol === "https:" && !field.value && cards.isCardField(field);
    const claim = claimOf(input, isCard, detect);
    if (claim !== null) return { form: null, role: claim };
    if (
      isTop &&
      location.protocol === "https:" &&
      !input.value &&
      !filling &&
      options?.identities !== false &&
      ["text", "email", "tel", "textarea"].includes(input.type) &&
      isIdentityField(input, detect, formLayout)
    )
      return { form: null, role: "identity" };
    if (isTextArea(input)) return null;
    const found = form === undefined ? detectFormOf(input, detect) : form;
    const role = found === null ? null : roleIn(found, input);
    return found === null || role === null ? null : { form: found, role };
  }

  function menuEnabled(role: FieldRole): boolean {
    return !!options?.inlineMenu && (role !== "card" || options.cards) && (role !== "identity" || options.identities);
  }

  /** Shows the icon on a focused field with a role, if the page shows the field. [form]: its form, when detected already. */
  function evaluate(input: TextField, form?: DetectedForm | null) {
    // An update of the extension may have orphaned this script: the read then
    // tears it down, rather than show an icon that does nothing. See
    // ../../src/lib/content/orphan.ts.
    if (ctx.isInvalid) return;
    const found = roleOf(input, form);
    if (found === null) {
      if (remote.field === input) remote.dismiss(false);
      if (ui.iconTarget === input) ui.hideIcon();
      return;
    }
    lastField = input;
    // A style change can reveal a form without a watcher notification.
    if (needsMenuOrigin && isAutomaticMenuRole(found.role) && originWanted !== "login")
      originWanted = found.role === "card" ? "card" : "login";
    // The first read evaluates the focused field again.
    if (options === null) {
      void readOptions();
      return;
    }
    if (!menuEnabled(found.role) || fieldShown(input, layout) !== null) {
      if (remote.field === input && !remote.menuOpen) remote.dismiss(false);
      ui.hideIcon();
      return;
    }
    ui.otpGroup = isTextArea(input) ? undefined : found.form?.otpGroups?.get(input);
    if (remote.field === input) return;
    if (found.role === "identity") {
      void send<boolean>({ kind: "identity_supported" }).then((supported) => {
        if (signal.aborted || deepActiveElement() !== input || !menuEnabled("identity")) return;
        if (supported && !input.value && fieldShown(input, layout) === null) ui.showIcon(input);
        else if (ui.iconTarget === input) ui.hideIcon();
      });
      return;
    }
    if (isTop || ui.iconTarget === input || ui.menuField === input) ui.showIcon(input);
    else if (doc.hasFocus() && !filling) void remote.showIcon(input);
  }

  // Remember what the watcher found, without keeping the inputs alive.
  // A login can use the frame even if card suggestions are disabled.
  let originWanted: "login" | "card" | undefined;
  function prepareEmbeddedForm(seen?: readonly HTMLInputElement[]) {
    if (!needsMenuOrigin || ui.menuOriginReady || signal.aborted) return;
    if (seen && originWanted !== "login") {
      const roots = new Set<FormRoot>();
      for (const input of seen) {
        if (!input.isConnected || input.disabled || input.type === "hidden") continue;
        if (!originWanted && location.protocol === "https:" && paymentRole(input) && layout.rendered(input))
          originWanted = "card";
        if (!isFillableType(input)) continue;
        const root = formRootOf(input);
        if (roots.has(root)) continue;
        roots.add(root);
        const form = detectFormOf(input, detect);
        if (form?.username || form?.currentPassword || form?.otp.length) {
          originWanted = "login";
          break;
        }
      }
    }
    // Introducing a new frame while typing can redirect the next keystroke.
    if (!originWanted || (doc.hasFocus() && doc.activeElement !== doc.body)) return;
    if (!options) void readOptions();
    else if (options.inlineMenu && (originWanted === "login" || options.cards)) ui.prepareMenuOrigin();
  }

  function menuTarget(field: TextField): MenuTarget | null {
    const found = roleOf(field);
    if (!found || !menuEnabled(found.role) || fieldShown(field, layout) !== null) return null;
    return { ...found, webauthn: !isTextArea(field) && (found.form?.webauthn.includes(field) ?? false) };
  }

  const autoMenu = new AutoMenuController(
    send,
    (field) => {
      if (
        !options?.autoShowInlineMenu ||
        filling ||
        signal.aborted ||
        menuField() ||
        focusedInput() !== field ||
        field.disabled ||
        field.readOnly
      )
        return null;
      const target = menuTarget(field);
      return target && isAutomaticMenuRole(target.role) ? target : null;
    },
    (field, id, target) => void openMenu(field, "focus", { id, target }),
  );
  signal.addEventListener("abort", () => {
    autoMenu.cancel();
    releaseFieldMenu();
  });

  // A browser may replay focusin when returning to the window. Only a
  // dismissal suppresses that retry, so unlocking elsewhere still works.
  let dismissedField: WeakRef<TextField> | undefined;
  doc.addEventListener(
    "focusin",
    (event) => {
      // An orphaned script tears down here, before it takes in shadow roots; see [evaluate].
      if (ctx.isInvalid) return;
      // Focus can return from the top menu to another control without a local focusout.
      if (!filling && remote.field) {
        const active = deepActiveElement();
        if (active !== remote.field && active !== ui.host) remote.dismiss(false);
      }
      // A closed shadow root shows up as its host; look inside where reachable.
      const input = textFieldOf(event.composedPath()[0]) ?? textFieldOf(deepActiveElement());
      if (event.relatedTarget || input !== dismissedField?.deref()) dismissedField = undefined;
      if (input === null) return;
      const form = isTextArea(input) ? null : detectFormOf(input, detect);
      // A password step may show without a change the watcher sees, as by a
      // style. Not as a fill moves focus: it asks again once answered. Its
      // reads go before the icon's writes.
      if (!isTextArea(input) && input.type === "password" && !filling) passwordSteps.focused(input, form);
      if (!filling) totpSteps.changed();
      if (filling?.kind === "fill_identity") return;
      evaluate(input, form);
      if (lastField === input) {
        focusedAt = Date.now();
        // A pointer event in this document doesn't reach a menu in another one.
        if (!filling && !remote.menuOpen && doc.hasFocus()) {
          void send({ kind: "menu_field_focus" });
          if (
            event.isTrusted &&
            !dismissedField &&
            !restoring &&
            menuField() !== input &&
            options?.autoShowInlineMenu !== false &&
            (!needsMenuOrigin || ui.menuOriginReady)
          )
            autoMenu.focus(input);
        }
      }
      // A shadow root attached after its host was added makes no mutation
      // record: take in the roots around the field.
      watcher.adopt(input);
    },
    { capture: true, signal },
  );
  doc.addEventListener(
    "focusout",
    (event) => {
      if (filling?.kind === "fill_identity") return;
      // After focus settles. A window losing focus (to Keyguard's prompt) keeps
      // the UI here: the card hides on its frames' word, see `has_focus`. Focus
      // moving into the menu or between its frames lands on the host, which
      // the deepest active element is, also in a page's shadow root.
      setTimeout(() => {
        if (signal.aborted) return;
        prepareEmbeddedForm();
        if (!doc.hasFocus()) return;
        const active = deepActiveElement();
        if (active === ui.host) return;
        if (ui.iconTarget && active !== ui.iconTarget) ui.hideIcon();
        if (active !== (remote.frame ?? remote.field ?? ui.menuField ?? currentMenu?.field)) closeMenu();
        // Focus left the menu or the card beside it for the field: the menu
        // stays, and the card hides. Their frames are in the host.
        else if (ui.leftUi(event)) void send({ kind: "menu_blur" });
      }, 0);
    },
    { capture: true, signal },
  );

  // Both opening and typing use a freshly classified role. Never include a
  // password a reveal button changed to text.
  function usernameQuery(field: TextField, target?: MenuTarget) {
    if (isTextArea(field) || passwordFields.has(field) || !["text", "email", "tel"].includes(field.type)) return;
    if ((target ?? roleOf(field))?.role !== "username") return;
    return field.value.slice(0, MAX_MENU_QUERY);
  }

  function filterMenu(event: Event) {
    const active = currentMenu;
    if (!active || filling || !event.isTrusted || focusedInput() !== active.field) return;
    const { field, id, role, trigger } = active;
    if (menuField() !== field && !active.opening) return;
    const query = role === "username" ? usernameQuery(field) : undefined;
    if (query !== undefined) {
      if (event instanceof InputEvent && event.isComposing) return;
      // Composition can finish with both compositionend and an identical input.
      if (query === active.lastQuery) return;
      active.lastQuery = query;
      void send({ kind: "menu_filter", id, query });
    } else if (trigger === "focus") closeMenu();
  }
  doc.addEventListener("input", filterMenu, { capture: true, signal });
  doc.addEventListener("compositionend", filterMenu, { capture: true, signal });

  // A floating label may move off the field once it has focus, by a style
  // the watcher doesn't see: the focused field with a role is checked again
  // once the page's transitions and animations settle. Their events stay in
  // the shadow root they happen in: each root found listens too.
  let settleTimer: ReturnType<typeof setTimeout> | undefined;
  const onSettled = () => {
    if (lastField === null || options?.inlineMenu !== true) return;
    clearTimeout(settleTimer);
    settleTimer = setTimeout(() => {
      if (signal.aborted) return;
      const active = textFieldOf(deepActiveElement());
      if (active !== null && active === lastField) evaluate(active);
    }, PAGE_SCAN_MS);
  };
  function listenSettled(root: Document | ShadowRoot) {
    root.addEventListener("transitionend", onSettled, { capture: true, signal });
    root.addEventListener("animationend", onSettled, { capture: true, signal });
  }
  listenSettled(doc);
  signal.addEventListener("abort", () => clearTimeout(settleTimer));

  /** Only the document with the original field decides what a trusted icon click opens. */
  function activateIcon(id: string) {
    const field = remote.field;
    if (!field || remote.id !== id || !field.isConnected) return;
    // A click on the top document or tabbing to its button can blur the child
    // even when the button prevents the default mousedown action.
    if (!doc.hasFocus()) field.focus({ preventScroll: true });
    if (focusedInput() === field && remote.id === id) toggleMenu(field);
  }

  function stopRemoteMenu(id: string, restore = false) {
    if (id === remote.id && remote.field) {
      // A parent can dismiss the delegated icon before the lookup completes,
      // even when its pointer press leaves this input focused.
      autoMenu.cancel();
      if (remote.menuOpen) releaseFieldMenu();
    }
    return whileRestoring(restore, () => remote.stop(id, restore));
  }

  function toggleMenu(field: TextField) {
    // An embedded route tracks the field before the renderer is visible.
    if (menuField() === field && !(currentMenu?.opening && currentMenu.trigger === "focus")) closeMenu();
    else void openMenu(field, "icon");
  }

  interface FieldMenu {
    id: string;
    field: TextField;
    role: FieldRole;
    trigger: MenuTrigger;
    opening?: Promise<boolean>;
    lastQuery?: string;
  }
  let currentMenu: FieldMenu | null = null;

  function releaseFieldMenu() {
    if (currentMenu?.opening) void send({ kind: "menu_cancel", id: currentMenu.id });
    if (currentMenu?.trigger === "focus" && ui.iconTarget === currentMenu.field) ui.clearAnnouncement();
    currentMenu = null;
  }

  function automaticField() {
    return autoMenu.pendingField ?? (currentMenu?.trigger === "focus" ? currentMenu.field : undefined);
  }

  function onMenuPress(event: PointerEvent) {
    const field = automaticField();
    const dismissed = dismissedField?.deref();
    if (!field && !dismissed && !currentMenu?.opening) return;
    const path = event.composedPath();
    if (event.isTrusted && dismissed && path.includes(dismissed)) dismissedField = undefined;
    if (path.includes(ui.host)) return;
    if (field && !path.includes(field)) {
      if (event.isTrusted) dismissedField = new WeakRef(field);
      autoMenu.cancel();
    }
    if (currentMenu?.opening && !remote.menuOpen && !path.includes(currentMenu.field)) closeMenu();
  }

  function onMenuKey(event: KeyboardEvent) {
    if (!event.isTrusted || event.key !== "Escape") return;
    const field = automaticField();
    if (field) dismissedField = new WeakRef(field);
    autoMenu.cancel();
    if (currentMenu?.opening) closeMenu();
  }

  /**
   * Opens the menu of [field], with focus in it for a keyboard request. `null` when
   * the field gets none; else resolves with whether it opened.
   */
  function openMenu(
    field: TextField,
    trigger: MenuTrigger,
    prepared?: { id: string; target: MenuTarget },
  ): Promise<boolean> | null {
    // The automatic path has just revalidated the field after its lookup.
    const found = prepared?.target ?? menuTarget(field);
    if (!found) return null;
    if (currentMenu?.field === field && currentMenu.opening && trigger !== "focus") {
      currentMenu.trigger = trigger;
      return currentMenu.opening;
    }
    const id = prepared?.id ?? autoMenu.take(field) ?? randomToken();
    releaseFieldMenu();
    const active: FieldMenu = { field, role: found.role, trigger, id };
    if (trigger !== "focus") active.lastQuery = usernameQuery(field, found);
    currentMenu = active;
    active.opening = requestMenu(active, found).then((opened) => {
      active.opening = undefined;
      if (currentMenu !== active) return false;
      // Subscribe after any fallback. Either renderer can close on its own,
      // e.g. when the site's combobox expands while the field keeps focus.
      const lifetime = remote.menuSignal ?? ui.menuSignal;
      if (!opened || !lifetime || menuField() !== field) {
        currentMenu = null;
        void send({ kind: "menu_cancel", id });
        return false;
      }
      lifetime.addEventListener(
        "abort",
        () => {
          if (currentMenu === active) releaseFieldMenu();
        },
        { once: true },
      );
      if (active.trigger === "focus" && focusedInput() === field)
        ui.announceSuggestions(t("browser_extension_suggestions_shown"));
      return true;
    });
    return active.opening;
  }

  let aliasTarget: string | undefined;

  function acceptsAlias(field: TextField | null, token: string, form?: DetectedForm): field is HTMLInputElement {
    return (
      token === aliasTarget &&
      field !== null &&
      !isTextArea(field) &&
      field === menuField() &&
      field.isConnected &&
      isSignupEmail(form ?? detectFormOf(field, detect), field)
    );
  }

  function canShowEmbeddedMenu(field: TextField): boolean {
    return (
      (focusedInput() === field || (doc.hasFocus() && ui.focusedIconField === field)) &&
      fieldShown(field, layout) === null
    );
  }

  async function requestMenu(active: FieldMenu, { form, webauthn }: MenuTarget): Promise<boolean> {
    const { field, role, id, trigger } = active;
    let keyboard = trigger === "keyboard";
    const token =
      !isTextArea(field) && isSignupEmail(form, field) && window === window.top && location.protocol === "https:"
        ? randomToken()
        : undefined;
    ui.otpGroup = isTextArea(field) ? undefined : form?.otpGroups?.get(field);
    if (isTop) remote.dismiss(false);
    const anchor = isTop ? null : remote.begin(field, keyboard);
    ui.clearAnnouncement();
    // A deep or unindexed child can still show its own menu if a row fits.
    if (!isTop && !anchor && !ui.canFitMenu(field)) return false;
    const wasExpanded = comboboxExpanded(field);
    const result = await send<MenuOpenResult>({
      ...(anchor ? { anchor } : {}),
      ...(token ? { aliasTarget: token } : {}),
      ...(active.lastQuery ? { query: active.lastQuery } : {}),
      kind: "menu_open",
      id,
      trigger,
      role,
      webauthn,
      url: location.href,
    });
    if (currentMenu !== active) return false;
    keyboard ||= active.trigger === "keyboard";
    if (anchor) {
      if (remote.id !== anchor.id) return false;
      const queued = remote.finishOpen(anchor.id);
      if (result && "mounted" in result) {
        if (queued && !keyboard) remote.focus();
        return true;
      }
      keyboard ||= queued;
      remote.useLocalIcon(anchor.id);
      if (!ui.canFitMenu(field) || !canShowEmbeddedMenu(field)) return false;
    }
    // `null` when the background failed.
    if (!result || !("token" in result) || signal.aborted || !field.isConnected || !menuEnabled(role)) return false;
    // Focus left the field, or the page covered it, while the background
    // answered: no menu that would take focus back or show over the cover.
    if ((keyboard || trigger === "focus") && (focusedInput() !== field || fieldShown(field, layout) !== null))
      return false;
    // A site list opened while we waited for the local menu's tokens.
    if (!wasExpanded && comboboxExpanded(field)) return false;
    aliasTarget = token;
    ui.openMenu(
      field,
      result.token,
      MENU_PAGE,
      typeof result.details === "string" ? { token: result.details, page: MENU_DETAILS_PAGE } : undefined,
    );
    startMenuWatch();
    if (keyboard) ui.focusMenu();
    // The UI may have had no place for it.
    return menuField() === field;
  }

  /** The field with focus, while this document has it: not after focus moved to another frame. */
  function focusedInput(): TextField | null {
    return doc.hasFocus() ? textFieldOf(deepActiveElement()) : null;
  }

  /**
   * The fill shortcut's menu, see PageController.fillCommand: of the focused
   * field, with focus in it. The one open there already takes focus.
   */
  async function openFocusedMenu(): Promise<DocumentResult> {
    // The options: a field focused before this script ran didn't read them.
    if (options === null && !signal.aborted) await readOptions();
    const field = focusedInput();
    if (field === null) return { ok: false, reason: "field_gone" };
    if (menuField() === field) {
      focusMenu();
      return { ok: true };
    }
    const opened = openMenu(field, "keyboard");
    if (opened !== null && (await opened)) return { ok: true };
    return { ok: false, reason: fieldShown(field, layout) ?? "no_form" };
  }

  // endregion

  // region Fills

  function bestPageForm(): DetectedForm | null {
    const recent = lastField?.isConnected ? (roleOf(lastField)?.form ?? null) : null;
    return pageForm(recent, () => detectForms(doc, detect), pageCanFill);
  }

  /**
   * Why a fill for [target] may not write into a field, see the opacity each
   * takes in ../../src/lib/content/guards.ts. Read before the fill moves focus.
   */
  function fieldCheckOf(target: FillTarget): FieldCheck {
    switch (target) {
      case "page":
        return pageFieldCheck;
      case "focused": {
        // The field the user focused, as an invisible code input under drawn boxes.
        const focused = textFieldOf(deepActiveElement());
        return (input) => fieldRefusal(input, layout, input === focused ? 0 : MIN_SHOWN_OPACITY);
      }
      default:
        // The menu's and a password step's: fully opaque.
        return fieldCheck;
    }
  }

  function targetForm(
    command: FillCommand,
  ): { form: DetectedForm; field: TextField | null; report?: StepReport } | null {
    switch (command.target) {
      case "menu":
      case "focused": {
        const field =
          command.target === "menu"
            ? menuField()
            : // A login's: focus in a textarea, as a comment box, leaves it to the last field.
              (inputOf(deepActiveElement()) ?? (lastField?.isConnected ? lastField : null));
        const form = field === null ? null : roleOf(field)?.form;
        return form ? { form, field } : null;
      }
      case "page": {
        const form = bestPageForm();
        return form === null ? null : { form, field: null };
      }
      case "step": {
        // The field of that report, once, if it's still one: the page may have changed since.
        if (command.kind !== "fill" || typeof command.step !== "string") return null;
        const report = passwordSteps.take(command.step);
        if (report === undefined) return null;
        const form = passwordSteps.formOf(report);
        return form === null ? null : { form, field: report.field, report };
      }
    }
  }

  /** The sign-in after the last login fill: the next fill, or the end of this script, cancels it. */
  let submitting: SignInWatch | null = null;
  // Only one extension writer may move focus in this document at a time.
  type WriteKind = FillCommand["kind"] | "fill_identity" | "fill_card" | "fill_key";
  let filling: { kind: WriteKind; id: string | undefined; abort: AbortController } | null = null;

  function beginWrite(kind: WriteKind, id?: string) {
    const abort = new AbortController();
    filling = { kind, id, abort };
    return abort;
  }

  function liveCheck(check: FieldCheck, expectedUrl?: string): FieldCheck {
    return (input) =>
      signal.aborted || filling?.abort.signal.aborted || (expectedUrl !== undefined && location.href !== expectedUrl)
        ? "field_gone"
        : check(input);
  }
  const submitOptions: SubmitOptions = { ...detect, layout, canFill, filledValue };

  /**
   * A fill, and what follows its answer: the sign-in when the command asks,
   * and after the username alone of a sign-in, a look for its password step.
   */
  async function fill(command: FillCommand): Promise<{ result: DocumentResult; after?: () => void }> {
    // A login fill: the look for a password step after it takes those found since it began.
    const since = command.kind === "fill" ? passwordSteps.beginFill() : Infinity;
    submitting?.stop();
    submitting = null;
    if (command.kind === "fill_totp" && command.target === "step") {
      const ok = command.step && (await totpSteps.fill(command.step, command.code));
      if (ok) closeMenu();
      return { result: ok ? { ok: true } : { ok: false, reason: "field_gone" } };
    }
    totpSteps.cancel();
    const check = liveCheck(fieldCheckOf(command.target), command.kind === "fill" ? command.expectedUrl : undefined);
    const found = targetForm(command);
    if (found === null) return { result: { ok: false, reason: "no_form" } };
    const { form, field, report } = found;
    // Snapshot before input events can synchronously replace the password form.
    const otpAttempt =
      command.kind === "fill" &&
      command.otpAttempt &&
      isTop &&
      (form.kind === "login" || form.kind === "password") &&
      form.currentPassword &&
      !detectForms(doc, detect).some((candidate) => candidate.otp.some((input) => fieldCheck(input) !== "field_hidden"))
        ? command.otpAttempt
        : null;
    // Watched from before the first field is written: the page's handlers
    // of the fill's events may sign in on their own, and then nothing is clicked.
    const watch = command.kind === "fill" && command.submit === true ? watchSignIn(form.root) : null;
    submitting = watch;
    let values: LoginValues = {};
    let result: FillResult = { written: [], refusal: null };
    try {
      switch (command.kind) {
        case "fill":
          // A password step's username is the one on the page. Its field must
          // still be the step the user sees, up to the moment it's written: a
          // step it shows passes [check], which tells why one it hides doesn't.
          values = report ? { password: command.password } : { username: command.username, password: command.password };
          result = await fillLogin(
            form,
            values,
            report
              ? (input) =>
                  input !== report.field
                    ? "field_gone"
                    : (check(input) ?? (passwordSteps.formOf(report) === null ? "field_gone" : null))
              : check,
          );
          for (const input of result.written) filled.set(input, input.value);
          break;
        case "fill_email_alias": {
          if (!acceptsAlias(field, command.aliasTarget, form)) return { result: { ok: false, reason: "field_gone" } };
          const refusal = await setFieldValue(field, command.alias, (input) =>
            location.href === command.url && acceptsAlias(input, command.aliasTarget) ? check(input) : "field_gone",
          );
          result = { written: refusal === null ? [field] : [], refusal };
          break;
        }
        case "fill_totp":
          result = await fillOtp(form, command.code, check, field && !isTextArea(field) ? field : null);
          break;
        case "fill_password": {
          // A password field the detector didn't take as new still gets the
          // value; when it gets none either, its refusal tells why.
          const password = field !== null && !isTextArea(field) && field.type === "password" ? field : null;
          result = await fillNewPassword(form, command.password, check);
          if (result.written.length === 0 && password !== null) {
            result = await fillNewPassword({ ...form, newPasswords: [password] }, command.password, check);
          }
          // The user asked for it: offer to save it like a typed one.
          for (const input of result.written) tracker.track(input);
          break;
        }
      }
    } finally {
      if (result.written.length === 0) watch?.stop();
    }
    if (signal.aborted || filling?.abort.signal.aborted) {
      watch?.stop();
      return { result: { ok: false, reason: "field_gone" } };
    }
    const fields = result.written;
    if (fields.length === 0) return { result: { ok: false, reason: result.refusal ?? "nothing_to_fill" } };
    closeMenu();
    if (command.kind !== "fill") return { result: { ok: true } };
    const wrote = (input: HTMLInputElement | null) => input !== null && fields.includes(input);
    // The username alone of a username step, or of a sign-in form whose password it couldn't write.
    const arms =
      wrote(form.username) && !wrote(form.currentPassword) && (form.kind === "username" || form.kind === "login");
    const sameLogin =
      report ||
      !form.username?.value ||
      form.username.value.trim().toLowerCase() === command.username?.trim().toLowerCase();
    const continuation = otpAttempt && sameLogin && wrote(form.currentPassword) ? otpAttempt : null;
    return {
      result: arms
        ? { ok: true, passwordStep: true }
        : continuation
          ? { ok: true, passwordFilled: true }
          : { ok: true },
      after: () => {
        if (continuation) totpSteps.start(continuation);
        // Once the background took this answer, it may fill a password step
        // it refused before, as one a single-page app showed meanwhile.
        if (arms) setTimeout(() => passwordSteps.rescan(since), PAGE_SCAN_MS);
        if (watch !== null) {
          const step = report === undefined ? {} : { step: { account: report.account } };
          void submitAfterFill({ form, written: fields, values, ...step }, submitOptions, signal, watch);
        }
      },
    };
  }

  /** Firefox's `runtime.getFrameId`; Chromium has IntersectionObserver v2 instead. */
  const runtime = browser.runtime as unknown as { getFrameId?(target: Element | Window): number };
  const frameIdOf =
    typeof runtime.getFrameId === "function" ? (target: Element | Window) => runtime.getFrameId!(target) : null;

  /**
   * Checks that the same-origin ancestors show this frame at [point] of its
   * viewport, each in its parent, see [frameExposure]: a page can fade or
   * cover the frame that holds the menu. A parent of another origin above
   * them is named in `parent`, with the point in the viewport of the frame it
   * holds, for the background to ask its content script: on Chromium the
   * menu's click gate sees it (../../src/lib/ui/clickGate.ts) and nothing is
   * named. A frame that can't be named fails closed.
   */
  function checkAncestors(point: { x: number; y: number }): DocumentResult {
    const levels = ancestors();
    if (levels === null) return { ok: false, reason: "frame_unchecked" };
    let at: { x: number; y: number } | null = point;
    for (const { host: frame, doc: parent, layout } of levels) {
      at = frameExposure(frame, at, layout, parent);
      if (at === null) return { ok: false, reason: "frame_hidden" };
    }
    // The outermost window of this origin: its parent, if any, is of another.
    const outer = levels.at(-1)?.doc.defaultView ?? window;
    if (outer === outer.top || tracksVisibility(window)) return { ok: true };
    let frame = -1;
    try {
      frame = frameIdOf?.(outer) ?? -1;
    } catch {
      // A window the browser doesn't name.
    }
    return frame > 0 ? { ok: true, parent: { frame, x: at.x, y: at.y } } : { ok: false, reason: "frame_unchecked" };
  }

  /**
   * The clickjacking checks before the background acts on a click in the
   * menu, the card beside it or the save bar, in this frame and in its
   * same-origin ancestors: the menu's field too, for the menu and the card. A
   * page element in the top layer within the click gate's wait counts as one
   * there now. In this document, one open since before the popup doesn't. With the frame's URL now, which a single-page app may have
   * changed since the menu opened.
   */
  function guard(popup: GuardedPopup): DocumentResult {
    const target = ui.guardTarget(popup);
    // The menu's field left the document, or the popup closed.
    if (target === null) return { ok: false, reason: "field_gone" };
    const { element: shown, field } = target;
    const refusal =
      (field === null ? null : fieldExposure(field, guardLayout)) ??
      popupExposure(ui.host, shown, guardLayout, doc, topLayer.baseline);
    if (refusal !== null) return { ok: false, reason: refusal };
    if (topLayer.seenWithin(MIN_VISIBLE_MS)) return { ok: false, reason: "popup_covered" };
    const result = checkAncestors(popupCenter(shown, guardLayout));
    return result.ok ? { ...result, url: location.href } : result;
  }

  /**
   * The checks of a child frame of another origin, `frame_guard`: whether this
   * document shows its frame element [frame] at [point] of the child's
   * viewport, then this frame through its own ancestors.
   */
  function frameGuard(frame: Element, point: { x: number; y: number }): DocumentResult {
    const at = frameExposure(frame, point, guardLayout, doc);
    return at === null ? { ok: false, reason: "frame_hidden" } : checkAncestors(at);
  }

  // endregion

  // region The password step

  const totpSteps = new TotpStepReporter({ ...detect, doc, layout, signal, send });
  let resumeTotp = isTop && location.protocol === "https:" ? totpSteps.prepareResume() : undefined;
  const passwordSteps = new PasswordStepReporter({
    ...detect,
    doc,
    layout,
    canFill,
    filledValue,
    isTop,
    off: () => options?.fillPasswordStep === false,
    // The options are read once a form is one.
    send: (request) =>
      readOptions().then(async () => {
        if (!signal.aborted && options?.fillPasswordStep) await send(request);
      }),
    signal,
  });
  passwordSteps.listen();

  // endregion

  // region Save

  const tracker = new SaveTracker({
    ...detect,
    filledValue,
    // The options are read once a field with a role had focus; else now.
    report: (candidate) =>
      void readOptions().then(() => {
        if (options?.savePrompts) void send({ kind: "save_candidate", candidate });
      }),
    reportUsername: (username) =>
      void readOptions().then(() => {
        if (options?.savePrompts) void send({ kind: "username_step", username });
      }),
  });
  tracker.listen(doc, signal);
  // Only what was submitted, or typed in a form the user clicked in or pressed Enter in just before.
  window.addEventListener("pagehide", () => tracker.flush(), { capture: true, signal });

  async function openSaveBar() {
    if (!isTop) return;
    const result = await send<UiToken | null>({ kind: "save_bar_open" });
    if (!result || signal.aborted) return;
    watchFrameTheme();
    ui.openSaveBar(result.token, SAVE_BAR_PAGE);
    topLayer.start();
  }

  // endregion

  // region Dynamic pages

  // Listens in shadow roots as they're found. After DOM changes, forgets
  // removed fields; after changes to inputs or labels, re-checks the focused
  // one: its form may have changed.
  const watcher = new PageWatcher({
    shadowRootOf,
    found: (root) => {
      tracker.listen(root, signal);
      listenSettled(root);
      topLayer.adopt(root);
    },
    changed: (inputs, seen, settledMs) => {
      // The changes may have moved the field with the icon or the menu.
      ui.pageChanged();
      tracker.prune();
      if (lastField !== null && !lastField.isConnected) lastField = null;
      // The password steps' reads go before the icon's writes.
      if (inputs && isTop && location.protocol === "https:") {
        if (resumeTotp && seen.some(isFillableType)) {
          void resumeTotp(
            readOptions().then(() => !signal.aborted && options?.fillTotpStep === true),
            settledMs,
          );
          resumeTotp = undefined;
        }
        totpSteps.changed(seen, settledMs);
      }
      if (inputs) passwordSteps.report(seen);
      if (seen.length) prepareEmbeddedForm(seen);
      const active = inputs ? textFieldOf(deepActiveElement()) : null;
      if (active !== null) evaluate(active);
      else if (ui.iconTarget && !ui.iconTarget.isConnected) ui.hideIcon();
    },
    debounceMs: PAGE_SCAN_MS,
    passwords: passwordFields,
  });
  signal.addEventListener("abort", () => watcher.stop());
  watcher.start(doc);

  // endregion

  // region Messages from the background

  const onMessage = (message: unknown, sender: { id?: string }, sendResponse: (response?: unknown) => void) => {
    if (sender.id !== browser.runtime.id || !isObject(message)) return false;
    const command = message as ContentCommand;
    // A command for one document and origin: a frame that navigated since gets
    // nothing, and one that expects an answer gets `origin`.
    const forDocument = documentCommandOf(command.kind);
    if (forDocument !== null && (message.doc !== documentToken || message.origin !== frameOrigin())) {
      if (forDocument === "answer") sendResponse({ ok: false, reason: "origin" } satisfies DocumentResult);
      return false;
    }
    /** One extension write at a time, and none once this script ends. */
    const refuseWrite = (refused = false) => {
      if (!filling && !signal.aborted && !refused) return false;
      sendResponse({ ok: false, reason: "field_gone" } satisfies DocumentResult);
      return true;
    };
    switch (command.kind) {
      case "cancel_fill":
        if (filling && filling.id === command.writeId) {
          filling.abort.abort();
          if (filling.kind === "fill_totp") totpSteps.cancel();
        }
        return false;
      case "fill":
      case "fill_totp":
      case "fill_password":
      case "fill_email_alias":
        if (refuseWrite()) return false;
        // Answers once the fields are filled; `true` keeps the channel open till then.
        autoMenu.cancel();
        beginWrite(command.kind, command.writeId);
        fill(command)
          .finally(() => (filling = null))
          .then(
            ({ result, after }) => {
              sendResponse(result);
              // Only then: a sign-in may navigate, and the answer would go with the page.
              after?.();
            },
            (error: unknown) => {
              console.warn("Keyguard: a fill failed", error);
              sendResponse(null);
            },
          );
        return true;
      case "menu_probe": {
        const depth = remote.parentDepth(command.path);
        if (depth !== null) void send({ kind: "menu_parent", probe: command.probe, depth });
        return false;
      }
      case "menu_reset":
        if (command.action === "activate") activateIcon(command.id);
        else if (command.action === "refresh") remote.stop(command.id, false, true);
        else stopRemoteMenu(command.id);
        return false;
      case "menu_activate":
        activateIcon(command.id);
        return false;
      case "menu_show_icon":
        sendResponse(isTop && remote.renderIcon(command.id, command.box) !== null);
        return false;
      case "menu_watch": {
        if (command.child === undefined && (!remote.field || !canShowEmbeddedMenu(remote.field))) {
          sendResponse(null);
          return false;
        }
        const box = remote.watch(command.id, command.path, command.child, command.iconOnly);
        if (box && !isTop && !command.iconOnly) startMenuWatch();
        sendResponse(box);
        return false;
      }
      case "menu_render": {
        const frame = remote.frame;
        if (!isTop || command.id !== remote.id || !frame) {
          sendResponse(null);
          return false;
        }
        const box = remote.renderIcon(command.id, command.box);
        if (!box) {
          sendResponse(false);
          return false;
        }
        watchFrameTheme();
        ui.openMenu({ frame, box }, command.token, MENU_PAGE, {
          token: command.details,
          page: MENU_DETAILS_PAGE,
        });
        startMenuWatch();
        if (command.keyboard) ui.focusMenu();
        sendResponse(ui.menuElement !== null);
        return false;
      }
      case "menu_position":
        if (command.id === remote.id) {
          const box = remote.translate(command.box);
          if (box) ui.positionRemote(box);
          else remote.dismiss(false);
        }
        return false;
      case "menu_take_focus":
        if (command.id === remote.id) ui.focusMenu();
        return false;
      case "menu_check":
        sendResponse(
          topLayer.seenWithin(MIN_VISIBLE_MS)
            ? { ok: false, reason: "popup_covered" }
            : remote.check(command.id, command.box, command.point),
        );
        return false;
      case "menu_stop":
        sendResponse(stopRemoteMenu(command.id, command.restore));
        return false;
      case "guard":
        // An unknown popup is refused: see [ContentUi.guardTarget].
        sendResponse(
          command.aliasTarget !== undefined && !acceptsAlias(menuField(), command.aliasTarget)
            ? ({ ok: false, reason: "field_gone" } satisfies DocumentResult)
            : guard(command.popup),
        );
        return false;
      case "focus_popup":
        sendResponse(
          (ui.focusPopup(command.popup)
            ? { ok: true }
            : { ok: false, reason: "popup_covered" }) satisfies DocumentResult,
        );
        return false;
      case "has_focus":
        // After focus settles, as for `focusout`: the frame of the menu or the
        // card that lost focus may ask before this document hears where it went.
        // `hasFocus()` holds too while focus is in a frame of the page, theirs included.
        setTimeout(
          () =>
            sendResponse(
              (doc.hasFocus() ? { ok: true } : { ok: false, reason: "popup_covered" }) satisfies DocumentResult,
            ),
          0,
        );
        return true;
      case "menu_open_focused":
        openFocusedMenu().then(sendResponse, (error: unknown) => {
          console.warn("Keyguard: the menu failed to open", error);
          sendResponse(null);
        });
        return true;
      case "menu_resize":
        if (typeof command.height === "number") ui.resizeMenu(command.height);
        return false;
      case "menu_close":
        if (ui.menuField) {
          releaseFieldMenu();
          closeLocalMenu(command.restore);
        }
        return false;
      case "menu_details":
        if (typeof command.top === "number" && typeof command.row === "number" && typeof command.height === "number")
          ui.showMenuDetails(command.top, command.row, command.height);
        return false;
      case "menu_details_hide":
        ui.hideMenuDetails();
        return false;
      case "save_bar_show":
        void openSaveBar();
        return false;
      case "save_bar_resize":
        if (typeof command.height === "number") ui.resizeSaveBar(command.height);
        return false;
      case "save_bar_close":
        ui.closeSaveBar();
        return false;
      case "identity_probe": {
        if (isTop) {
          const groups = identityReport(doc, menuField() ?? deepActiveElement(), detect, formLayout);
          void send({ kind: "identity_report", probe: command.probe, groups });
        }
        sendResponse(null);
        return false;
      }
      case "identity_incomplete":
        if (isTop) ui.showNotice(t("browser_extension_identity_incomplete"));
        return false;
      case "card_probe": {
        const report = cards.report(menuField() ?? deepActiveElement());
        if (report && (isTop || report.groups.length || report.children.length))
          void send({ kind: "card_report", probe: command.probe, report });
        sendResponse(null);
        return false;
      }
      case "card_incomplete":
        if (isTop) ui.showNotice(t("browser_extension_card_incomplete"));
        return false;
      case "fill_identity":
      case "fill_card": {
        const identity = command.kind === "fill_identity";
        const incomplete: DocumentResult = { ok: false, reason: identity ? "identity_incomplete" : "card_incomplete" };
        if (refuseWrite(identity && !isTop)) return false;
        submitting?.stop();
        autoMenu.cancel();
        const interaction = beginWrite(command.kind, command.writeId);
        const lifetime = AbortSignal.any([signal, interaction.signal]);
        // A new user action takes priority over the rest of an identity fill.
        if (identity) {
          const interrupt = (event: Event) => {
            if (event.isTrusted) interaction.abort();
          };
          for (const type of ["pointerdown", "keydown", "input", "pagehide"])
            window.addEventListener(type, interrupt, { capture: true, signal: interaction.signal });
        }
        let completed = false;
        const action = identity
          ? fillIdentity(
              doc,
              detect,
              formLayout,
              command.group,
              command.values,
              command.url,
              async () =>
                !signal.aborted && (await send<boolean>({ kind: "identity_continue", token: command.token })) === true,
              lifetime,
            )
          : cards.fill(command.group, command.values, lifetime);
        action
          .then((result) => {
            completed = result.ok;
            return result;
          })
          .finally(() => {
            const resync = identity && (!completed || interaction.signal.aborted);
            interaction.abort();
            filling = null;
            // We ignored focus events while moving between the approved fields.
            if (resync && !signal.aborted) {
              const active = textFieldOf(deepActiveElement());
              if (ui.menuField && ui.menuField !== active) closeLocalMenu(false);
              ui.hideIcon();
              if (active) evaluate(active);
            }
          })
          .then(
            (result) => {
              sendResponse(result);
              if (result.ok) {
                // A popup fill can leave a delegated icon in the top document.
                // An open route belongs to the background until all frames answer.
                if (remote.field && !remote.menuOpen) remote.dismiss(false);
                if (ui.menuField) ui.closeMenu();
                if (!remote.frame) ui.hideIcon();
              }
            },
            () => sendResponse(incomplete),
          );
        return true;
      }
      case "fill_key": {
        if (refuseWrite()) return false;
        submitting?.stop();
        autoMenu.cancel();
        // Only into the menu's field, while it still takes the key: see fillKey.
        const field = menuField();
        if (field === null) {
          sendResponse({ ok: false, reason: "field_gone" } satisfies DocumentResult);
          return false;
        }
        beginWrite(command.kind, command.writeId);
        fillKey(field, command.role, command.key, command.name, liveCheck(fieldCheck), detect)
          .finally(() => (filling = null))
          .then(
            (refusal) => {
              if (refusal === null) closeMenu();
              sendResponse((refusal === null ? { ok: true } : { ok: false, reason: refusal }) satisfies DocumentResult);
            },
            (error: unknown) => {
              console.warn("Keyguard: a key fill failed", error);
              sendResponse(null);
            },
          );
        return true;
      }
      case "focus_probe": {
        const active = deepActiveElement();
        // `hasFocus()` holds for every frame on the way to the focused one; the
        // focused frame is the one whose active element isn't a frame.
        if (doc.hasFocus() && !(active instanceof Element && /^(iframe|frame|object|embed)$/.test(active.localName))) {
          const input = textFieldOf(active);
          void send({
            kind: "focus_report",
            probe: command.probe,
            role: input === null ? null : (roleOf(input)?.role ?? null),
          });
        }
        return false;
      }
      case "form_probe": {
        // Inline phone approval is for the form that opened the menu, even on a page with several logins.
        const field = menuField();
        const form = command.menu ? field && roleOf(field)?.form : bestPageForm();
        if (form) {
          void send({
            kind: "form_report",
            probe: command.probe,
            focused_at: focusedAt,
            writable: hasWritableLogin(form),
            username: form.username !== null && !form.username.readOnly,
            password: form.currentPassword !== null && !form.currentPassword.readOnly,
          });
        }
        sendResponse(null);
        return false;
      }
      case "top_probe":
        // A message of its own, not an answer: the background reads this frame's origin from its sender.
        void send({ kind: "top_report", probe: command.probe });
        return false;
      case "frame_guard": {
        // Only the document that holds the frame answers, with a message of its own.
        const check = parseFrameCheck(command);
        const frame =
          check === null || frameIdOf === null
            ? null
            : frameElementOf(doc, ui.host, guardLayout, check.frame, frameIdOf);
        if (check === null || frame === null) return false;
        const result = frameGuard(frame, check);
        void send({
          kind: "frame_report",
          probe: command.probe,
          ...(result.ok
            ? { ok: true, ...(result.parent ? { parent: result.parent } : {}) }
            : { ok: false, reason: result.reason }),
        });
        return false;
      }
      default:
        return false;
    }
  };
  browser.runtime.onMessage.addListener(onMessage);
  signal.addEventListener("abort", () => browser.runtime.onMessage.removeListener(onMessage));

  // endregion

  // A save bar of the page before a navigation shows on the next one.
  void openSaveBar();
}
