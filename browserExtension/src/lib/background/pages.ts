// The background's side of the content scripts and of the pages they embed:
// the inline menu, the save bar, the fill shortcut and the popup's calls about
// a tab's page.
//
// Rules:
// - A frame and its URL come from the browser's sender (./frames.ts).
// - Secrets go to one document with `tabs.sendMessage`, never to the embedded
//   pages: to its frame, with its `documentId` on Chromium and its token
//   (../page/messages.ts) on every browser.
// - An embedded page is bound to the frame that asked for it by a one-time
//   token, which expires in seconds and works for its tab only. The menu's
//   first matches, asked for as the token is issued, wait with the token: only
//   the page it binds gets them.
// - Fills and passkey picks follow a user gesture: a trusted click in the menu (checked by the
//   menu page, then the content scripts of the popup and the field, including
//   each parent on the route from an embedded field), a click in the
//   popup, or the keyboard shortcut. Nothing fills on page load, but the
//   password and OTP steps of a sign-in one of those started, see
//   [SignInCoordinator]. Save and Never of the save bar, and the
//   copies of the card beside the menu, take the same checks.
// - The card's copies, and a login fill's one-time password, go to the
//   clipboard from here ([PageDeps.copyText]): neither the card's page nor
//   the content script gets the value. A linked URI, which the card shows,
//   goes the same way, after the same checks.
// - What the background remembers of a page, as the login filled last on a
//   tab, is kept by the page's exact origin.
// - A request for a page in a private window says so (`private_window`): the
//   app then stores no browsing data. Like every page, such a page is kept in
//   memory only here.
// - A request whose result can't be used any more gets a `cancel`, and the
//   app's prompt closes: when the menu or the save bar that asked closes (the
//   user dismissed it, or its frame navigated), or for the shortcut and the
//   popup's fill, when the tab closes or leaves the page.
import { SignInCoordinator, toMenuItem, type SignInSelection } from "./signIn";
import { IdentityFills, identityFrame, type IdentityList } from "./identities";
import type { IdentityGroup } from "../page/messages";
import { PopupCheckout } from "./checkout";
import { FillOperations } from "./fillOperations";
import { CardFills, type CardFrame, type CardList } from "./cards";
import type { PopupTarget } from "../native/appex";
import {
  copiesPassword,
  matchedFirst,
  privateWindow,
  searchQuery,
  type Capability,
  type FramePage,
  type RequestOf,
  type RequestType,
  type ResponseOf,
  type SuggestItem,
} from "../protocol/messages";
import { ProtocolError } from "../protocol/session";
import type { OptionsStore } from "../options/store";
import {
  MENU_DETAILS_PAGE,
  MENU_DETAILS_PORT,
  MENU_PAGE,
  MENU_PORT,
  SAVE_BAR_PAGE,
  SAVE_BAR_PORT,
  isAutomaticMenuRole,
  isKeyRole,
  keyKindOf,
  parseContentRequest,
  parseDocumentResult,
  parseMenuDetailsRequest,
  parseMenuRequest,
  parseSaveBarRequest,
  randomToken,
  type ContentCommand,
  type ContentRequest,
  type DocumentCommand,
  type FillCommand,
  type FieldRole,
  type KeyRole,
  type FrameCheck,
  type GuardedPopup,
  type MenuDetailsEvent,
  type MenuDetailsRequest,
  type MenuEvent,
  type MenuItem,
  type MenuPasskey,
  type MenuPhoneStatus,
  type MenuRequest,
  type MenuView,
  type SaveBarEvent,
  type SaveBarRequest,
  type SaveCandidate,
} from "../page/messages";
import { filterSuggestions, otpChoices, type MenuFilter } from "./menuSuggestions";
import { EmailAliases } from "./aliases";
import type { CallHandlers, ExtensionStatus, PageCallMethod, PageSearch, PageSuggestions } from "./api";
import type { InlinePhoneTarget, PhoneController } from "./phoneController";
import type { PhoneSession } from "@keyguard/browser-shared/fill";
import { CallFailure, callErrorOf } from "./calls";
import {
  frameOf,
  frameTarget,
  isOwnPage,
  sameDocument,
  sameFrame,
  sameSite,
  webUrl,
  type FrameRef,
  type MessageSenderLike,
  type TabInfo,
  type TabWatch,
} from "./frames";
import { MenuRoute } from "./menuRoute";
import { MenuDetailsController, type MenuDetailsLink, type MenuDetailsSession } from "./menuDetails";

/** A token binds an embedded page for this long after the content script asked. */
export const TOKEN_TTL_MS = 10_000;
export { CONTINUE_WINDOW_MS, PASSWORD_STEP_WINDOW_MS } from "./signIn";
/** A save bar stays offered, across navigations, for this long. */
export const SAVE_TTL_MS = 2 * 60_000;
/** The username of a username-first step counts for its password step for this long. */
export const USERNAME_TTL_MS = 5 * 60_000;
/** Wrong tokens a port may send before it's dropped. */
const MAX_BIND_ATTEMPTS = 4;
/** How many parents of another origin the checks before an action ask, see [PageController.guard]. */
const MAX_PARENT_CHECKS = 8;

/** What the pages need of the app session, see ./controller.ts. */
export interface AppAccess {
  readonly snapshot: ExtensionStatus;
  /** Changes with every session; handles die with theirs. */
  readonly sessionId: number | null;
  vaultGuard(): () => boolean;
  supports(capability: Capability): boolean;
  /** When [signal] aborts, the app gets a `cancel` and the request fails with `cancelled`. */
  request<T extends RequestType>(type: T, fields: RequestOf<T>, signal?: AbortSignal): Promise<ResponseOf<T>>;
  /** Asks the app to unlock; resolves once it answered. [signal] stops waiting, as for [request]. */
  unlock(signal?: AbortSignal): Promise<unknown>;
}

/** The pages' view of the conditional passkey requests, see ./passkeys.ts. */
export interface ConditionalPasskeys {
  /** The conditional `get` that a frame's document waits on, with the RP ID to list. */
  conditionalFor(frame: FrameRef): { rpId: string } | null;
  /** Answers it with the passkey the user picked; [signal] cancels the pick. */
  pick(frame: FrameRef, handle: string, signal?: AbortSignal): Promise<void>;
}

/** The parts of `runtime.Port` the controller uses. */
export interface PagePort {
  readonly name: string;
  readonly sender?: MessageSenderLike;
  postMessage(message: unknown): void;
  disconnect(): void;
  onMessage: { addListener(callback: (message: unknown) => void): void };
  onDisconnect: { addListener(callback: () => void): void };
}

export interface PageDeps {
  readonly phone?: Pick<PhoneController, "menuStatus" | "start" | "fill" | "end"> | null;
  extensionId: string;
  locale?: string;
  app: AppAccess;
  options: OptionsStore;
  passkeys: ConditionalPasskeys;
  /** `tabs.sendMessage` to one frame, resolving with its answer. */
  sendToFrame(
    tabId: number,
    message: ContentCommand,
    target: { frameId: number; documentId?: string },
  ): Promise<unknown>;
  /** `tabs.sendMessage` to every frame of a tab; rejects when none has a content script. */
  sendToTab(tabId: number, message: ContentCommand): Promise<unknown>;
  /** Injects the content script into a tab's top frame, as for tabs open before the install. */
  injectContentScript(tabId: number): Promise<void>;
  /** A tab, as `tabs.get` tells; its URL is `undefined` when the extension can't see it. */
  tab(tabId: number): Promise<TabInfo>;
  /**
   * The URL of the icon of the site of [url], a page in tab [tabId], from what
   * the browser reports of the tab, for the popup or [inPage], see
   * ./siteIcon.ts; `null` for none.
   */
  siteIcon(tabId: number, url: string, inPage: boolean): Promise<string | null>;
  /**
   * Cancels the requests of the shortcut and of the popup's fill when their
   * tab closes or leaves the page; tells the popup's lists their tab closed.
   */
  tabs: TabWatch;
  /**
   * `action.openPopup()`, in [target]'s window or else the current one.
   * Firefox before 149 opens it only while it handles the user's input: call
   * it before anything awaits, or else as a best effort.
   */
  openPopup(target?: PopupTarget): Promise<void>;
  /** Writes [text] to the clipboard, for a copy of the card beside the menu or a login fill's one-time password, see ./clipboard.ts. */
  copyText(text: string, current: () => boolean): Promise<void>;
  /** Whether `tabs.sendMessage` takes a `documentId`: Chromium does, Firefox doesn't. */
  documentIds: boolean;
  now?(): number;
  randomToken?(): string;
  /** How long the shortcut waits for the frame with focus to answer, and a fill for the frames with a form. */
  probeTimeoutMs?: number;
  /** How long the inline menu waits for the passkeys of a page's conditional request, see [PASSKEY_WAIT_MS]. */
  passkeyWaitMs?: number;
}

/** A frame's answer to a `form_probe`: it has a login form to fill. */
interface FormReport {
  frame: FrameRef;
  /** When a field there last got focus, by `Date.now()`. */
  focusedAt: number | null;
  /** Whether its form has a username or password that isn't read-only. */
  writable: boolean;
  username: boolean;
  password: boolean;
}

/** A content script's answer to a probe. */
type ProbeReport = Extract<
  ContentRequest,
  {
    kind:
      | "identity_report"
      | "card_report"
      | "focus_report"
      | "top_report"
      | "form_report"
      | "frame_report"
      | "menu_parent";
  }
>;

/** A probe in flight, see [PageController.probeFrames]. */
interface Probe {
  tabId: number;
  /** Takes an answer of a frame of its tab; true once the probe has what it waits for. */
  report(frame: FrameRef, report: ProbeReport): boolean;
}

/** What an issued token binds, by its kind: a menu and its card share their [MenuDetailsLink]. */
type TokenKind =
  | { kind: "save_bar" }
  | {
      kind: "menu";
      input: MenuInput;
      link: MenuDetailsLink;
      rendererId: number;
      anchorId?: string;
      automatic: boolean;
      filter: boolean;
    }
  | { kind: "menu_details"; link: MenuDetailsLink };

/**
 * The child pages of an embedded page, as the card of the inline menu: their
 * tokens are issued with the parent's, and they close with it, see
 * [PageController.end]. The parent's token and session share it with the
 * children's.
 */
export interface ChildPages {
  /** The children's tokens, until their pages bind: they can't once the parent's token or session goes. */
  readonly tokens: Set<string>;
  /** The children's sessions, once bound. */
  readonly sessions: Set<PageSession>;
}

type IssuedToken = TokenKind & TokenFields & { issuedAt: number; expiry?: ReturnType<typeof setTimeout> };

/** An [IssuedToken] of [kind]. */
type TokenOf<K extends IssuedToken["kind"]> = Extract<IssuedToken, { kind: K }>;

/** Tracks discovery as well as the idle route, until a menu takes it over. */
interface InlineIcon {
  id: string;
  frame: FrameRef;
  route?: MenuRoute;
  unwatch(): void;
}

/** A menu, bound or still loading, as [PageController.dismissMenus] matches it. */
interface MenuOwner {
  automatic?: boolean;
  /** The field's document. */
  frame: FrameRef;
  rendererId: number;
  link: MenuDetailsLink;
}

/** The document that holds a menu: the top one of its route, or the field's. */
function rendererOf({ frame, link }: { frame: FrameRef; link: MenuDetailsLink }): FrameRef {
  return link.route?.renderer ?? frame;
}

interface TokenFields {
  aliasTarget?: string;
  frame: FrameRef;
  role: FieldRole | null;
  /** The field has the `webauthn` autocomplete token. */
  webauthn?: boolean;
  /** A `menu_focus` came before the menu's page bound. */
  focus?: boolean;
  /** The menu's `popup_shown` came before its page bound. */
  shown?: boolean;
  /** First matches requested on focus or as this token was issued. */
  prefetch?: MenuPrefetch;
  /** The pages that the page of this token owns. */
  children?: ChildPages;
  /** For the token of a child page: the [ChildPages] of its parent. */
  parent?: ChildPages;
}

/**
 * How long the inline menu waits for the passkeys of a page's conditional
 * request, from when it asks. The app answers at once unless it fetches a
 * related origin's `/.well-known/webauthn`; past this, the menu shows the
 * logins alone, so it never waits on a slow site. Reopening it asks again.
 */
export const PASSKEY_WAIT_MS = 1_000;

/** The requests of a menu refresh, see [PageController.fetchMenu]. */
interface MenuFetch {
  /** The logins of the page; fails as the request does. */
  logins: Promise<ResponseOf<"suggest">>;
  /** The passkeys of the page's conditional request: none once [PASSKEY_WAIT_MS] passed. Never fails. */
  passkeys: Promise<MenuPasskey[]>;
  passkeyAbort: AbortController;
  icon: Promise<string | null>;
}

/** Initial requests, owned by the focus attempt, then the token, then the bound menu. */
interface MenuPrefetch {
  fetch:
    | MenuFetch
    | { identities: Promise<IdentityList | null> }
    | { cards: Promise<CardList | null> }
    | { keys: Promise<ResponseOf<"suggest_keys">> };
  /** Cancels its requests: the token expired or was replaced, its tab closed, or the app's state changed. */
  abort: AbortController;
  /** The app session it asked; handles die with theirs. */
  sessionId: number | null;
}

/** The same input follows one opening through settings, token issuance and binding. */
interface MenuInput extends MenuFilter {
  frame: FrameRef;
  id?: string;
  role: FieldRole;
}

interface MenuPreparation {
  id: string;
  frame: FrameRef;
  role: FieldRole;
  webauthn: boolean;
  prefetch: MenuPrefetch;
  expiry: ReturnType<typeof setTimeout>;
  ready: boolean;
}

/** What every embedded page's session has, see [PageController.end]. */
export interface EmbeddedSession {
  port: PagePort;
  /** An action of the page runs, see [PageController.act]. */
  busy: boolean;
  /** Aborts when the page closes: its requests in flight get a `cancel`. */
  abort: AbortController;
  /** The pages it owns, from its token: they close with it. */
  children?: ChildPages;
  /** For a child page: the [ChildPages] of its parent, from its token. */
  parent?: ChildPages;
}

/** An inline menu, from its bind until it closes. */
export interface MenuSession extends EmbeddedSession {
  input: MenuInput;
  automatic: boolean;
  /** Whether typing filters the rows, see `filterInlineMenu` of ../options/store.ts. */
  filter: boolean;
  identities?: IdentityList | null;
  cards?: CardList | null;
  /** The handles of the keys a key field's menu shows. */
  keyHandles?: Set<string>;
  aliasTarget?: string;
  kind: "menu";
  /** The field's document. Only this document can receive the fill. */
  frame: FrameRef;
  /** The document holding the menu and its details card. */
  renderer: FrameRef;
  role: FieldRole;
  webauthn: boolean;
  /** The items the menu shows, by handle. */
  items: Map<string, SuggestItem>;
  /** The view the menu shows. */
  shown: MenuView;
  /** The card beside it, see ./menuDetails.ts. */
  details: MenuDetailsLink;
  /** The passkeys the menu shows, by handle. */
  passkeys: Map<string, MenuPasskey>;
  /** Counts the refreshes of the menu: only the latest one shows its result. */
  refreshes: number;
}

interface SaveBarSession extends EmbeddedSession {
  preview?: { abort: AbortController; offer: number; current: () => boolean };
  kind: "save_bar";
  frame: FrameRef;
}

/** The session of an embedded page, from its bind until it closes. */
export type PageSession = MenuSession | SaveBarSession | MenuDetailsSession;

type PageRequest = MenuRequest | MenuDetailsRequest | SaveBarRequest;

/** What [PageController.connect] does for one kind of embedded page. */
interface EmbeddedPage<S extends PageSession, R extends PageRequest> extends PageHooks<S> {
  /** The page's path, see isOwnPage. */
  path: string;
  parse(message: unknown): R | null;
  /** The session of a page bound by [issued], or `null` when it has nothing to show. */
  bind(port: PagePort, issued: TokenOf<S["kind"]>): S | null;
  handle(session: S, request: R): Promise<void>;
}

/** What one kind of embedded page does as a page of the kind closes or acts. */
interface PageHooks<S extends PageSession> {
  /** Forgets [session], which ends, see [PageController.end]. */
  ended(session: S): void;
  /** Has the content script close the page's frame, for an end that notifies. */
  close?(session: S): void;
  /** Runs before each action of the page, see [PageController.act]. */
  beforeAction?(session: S): void;
  /** Runs after each action of the page that it stays open for. */
  afterAction?(session: S): void;
}

interface PendingSave {
  /** Tells this offer from those that replace it: the bar's actions name the offer they're for. */
  offer: number;
  /** The frame where the login was submitted: its URL is what's saved. */
  frame: FrameRef;
  /** The frame's host, which the bar shows. */
  host: string;
  candidate: SaveCandidate;
  /** The icon of the site, from its tab when the login was submitted, see [PageDeps.siteIcon]. */
  icon: string | null;
  at: number;
  /** Cancelled as soon as the offer leaves [PageController.saves]. */
  expiry: ReturnType<typeof setTimeout>;
}

/** An item the popup lists: what its fill and its copy of the password need. */
type ListedItem = MenuItem & Pick<SuggestItem, "has_password" | "password_hidden">;

/** The items the popup lists on a tab, for its fill: those of its last `suggest` and of its last `search`. */
interface Listed {
  suggest: ReadonlyMap<string, ListedItem>;
  search: ReadonlyMap<string, ListedItem>;
}

function newChildPages(): ChildPages {
  return { tokens: new Set(), sessions: new Set() };
}

/** The passkeys of an item of a `suggest` with `"passkey"`. */
function toMenuPasskeys(item: SuggestItem): MenuPasskey[] {
  return (item.passkeys ?? []).map((passkey) => ({
    handle: passkey.handle,
    user_name: passkey.user_name,
    ...(passkey.user_display_name !== undefined ? { user_display_name: passkey.user_display_name } : {}),
    item: item.name,
    account: item.account,
  }));
}

/** A field of a sign-in step, where the login filled last may continue. */
function isSignInRole(role: FieldRole | null): boolean {
  return role === "username" || role === "current-password";
}

function hostOf(url: string): string {
  return webUrl(url)?.hostname ?? "";
}

/**
 * The URL of [frame] as its content script read it, [reported]: a single-page
 * app changes it without a navigation. [frame]'s own for anything but an
 * http(s) URL, as an about:blank or srcdoc frame's; `null` for another origin.
 */
function currentUrl(frame: FrameRef, reported: string | undefined): string | null {
  const url = webUrl(reported);
  if (url === null) return frame.url;
  return url.origin === frame.origin ? url.href : null;
}

export class PageController {
  private readonly tokens = new Map<string, IssuedToken>();
  private readonly menus = new Set<MenuSession>();
  private readonly saveBars = new Set<SaveBarSession>();
  private readonly identities: IdentityFills;
  private readonly popupIdentities: PopupCheckout<IdentityList>;
  private readonly cards: CardFills;
  private readonly popupCards: PopupCheckout<CardList>;
  private readonly aliases: EmailAliases;
  private readonly signIns: SignInCoordinator;
  private readonly fills: FillOperations;
  private readonly listed = new Map<number, Listed>();
  private readonly saves = new Map<number, PendingSave>();
  /** The username of a username-first step on a tab, by the origin of its page. */
  private readonly usernames = new Map<number, { username: string; origin: string; at: number }>();
  private readonly probes = new Map<string, Probe>();
  /** The popup's `search` in flight, which a newer one cancels. */
  private searching: AbortController | null = null;
  /** The last [PendingSave.offer]. */
  private offers = 0;
  /** The copies of [copyTotp] in flight, which a reload would cut. */
  private copying = 0;
  private readonly now: () => number;
  private readonly randomToken: () => string;
  /** The cards beside the menus. */
  private readonly details: MenuDetailsController;

  /** The popup's calls about a tab's page, see ./api.ts. */
  readonly calls: Pick<CallHandlers, PageCallMethod> = {
    alias_options: async ({ tabId, origin }) => {
      const { url, incognito } = await this.popupPage(tabId, origin);
      return this.aliases.options(tabId, url, incognito);
    },
    create_alias: async ({ tabId, origin, handle }) => {
      const current = this.deps.app.vaultGuard();
      const { url, incognito } = await this.popupPage(tabId, origin);
      const alias = await this.aliases.create(tabId, url, handle, incognito);
      await this.popupPage(tabId, origin);
      const recent = this.aliases.get(tabId, origin);
      if (recent?.alias !== alias) throw new CallFailure("origin");
      const copied = await this.deps.copyText(alias, current).then(
        () => true,
        () => false,
      );
      return { ...recent, copied };
    },
    suggest_identities: (args) => this.popupIdentities.suggest(args),
    fill_identity: (args) => this.popupIdentities.fill(args),
    suggest_cards: (args) => this.popupCards.suggest(args),
    fill_card: (args) => this.popupCards.fill(args),
    suggest: ({ tabId }) => this.suggest(tabId),
    search: ({ tabId, query }) => this.search(tabId, query),
    fill: ({ tabId, handle, origin }) => this.fillPopup(tabId, handle, origin),
    create: ({ tabId, origin }) => this.createPopup(tabId, origin),
  };

  private readonly starting = new Map<number, MenuInput>();
  private readonly preparing = new Map<number, MenuPreparation>();
  private readonly routes = new Map<string, MenuRoute>();
  /** At most one passive icon per tab. A menu takes ownership of its route on open. */
  private readonly icons = new Map<number, InlineIcon>();

  private readonly menuPage: EmbeddedPage<MenuSession, MenuRequest> = {
    path: MENU_PAGE,
    parse: parseMenuRequest,
    bind: (port, issued) => this.bindMenu(port, issued),
    handle: (menu, request) => this.onMenuRequest(menu, request),
    ended: (menu) => {
      this.menus.delete(menu);
      this.stopRoute(menu.details);
      this.details.menuEnded(menu);
    },
    close: (menu) => {
      if (!menu.details.route) void this.notify(menu.frame, { kind: "menu_close" });
    },
    // The card would hide what the action brings up, as the app's prompt.
    beforeAction: (menu) => this.details.hideDetails(menu),
    // The card of the row the menu still selects shows again.
    afterAction: (menu) => this.details.actionEnded(menu),
  };

  private readonly detailsPage: EmbeddedPage<MenuDetailsSession, MenuDetailsRequest> = {
    path: MENU_DETAILS_PAGE,
    parse: parseMenuDetailsRequest,
    bind: (port, issued) => this.details.bindDetails(port, issued.link),
    handle: (card, request) => this.details.onDetailsRequest(card, request),
    ended: (card) => this.details.detailsEnded(card),
  };

  private readonly saveBarPage: EmbeddedPage<SaveBarSession, SaveBarRequest> = {
    path: SAVE_BAR_PAGE,
    parse: parseSaveBarRequest,
    bind: (port, issued) => this.bindSaveBar(port, issued),
    handle: (bar, request) => this.onSaveBarRequest(bar, request),
    ended: (bar) => {
      bar.preview?.abort.abort();
      this.saveBars.delete(bar);
    },
    close: (bar) => void this.notify(bar.frame, { kind: "save_bar_close" }),
  };

  constructor(private readonly deps: PageDeps) {
    this.fills = new FillOperations(deps.app);
    this.identities = new IdentityFills(
      deps,
      async (tabId, signal) => {
        let top: { frame: FrameRef; groups: IdentityGroup[] } | null = null;
        await this.probeFrames(
          tabId,
          (probe) => deps.sendToFrame(tabId, { kind: "identity_probe", probe }, { frameId: 0 }),
          (frame, answer) => {
            if (frame.frameId !== 0 || answer.kind !== "identity_report") return false;
            top = { frame, groups: answer.groups };
            return true;
          },
          signal,
        );
        return top;
      },
      (frame, command, signal) => this.send(frame, command, signal),
    );
    this.cards = new CardFills(
      deps,
      async (tabId, signal) => {
        const frames: CardFrame[] = [];
        await this.probeFrames(
          tabId,
          (probe) => deps.sendToTab(tabId, { kind: "card_probe", probe }),
          (frame, answer) => {
            if (answer.kind === "card_report") frames.push({ frame, report: answer.report });
            return false;
          },
          signal,
        );
        return frames;
      },
      (frame, command, signal) => this.send(frame, command, signal),
    );
    const page = this.popupPage.bind(this);
    this.popupCards = new PopupCheckout<CardList>(this.cards, deps, this.fills, page);
    this.popupIdentities = new PopupCheckout<IdentityList>(this.identities, deps, this.fills, page, {
      items: [],
      truncated: false,
      focusRequired: true,
    });
    this.now = deps.now ?? Date.now;
    this.aliases = new EmailAliases(deps.app, deps.tabs, this.now);
    this.randomToken = deps.randomToken ?? randomToken;
    this.signIns = new SignInCoordinator(deps, this.fills, {
      pageOf: (frame) => this.pageOf(frame),
      fill: (frame, command, signal) => this.fill(frame, command, signal),
      copyTotp: (code) => void this.copyTotp(code),
      now: this.now,
      randomToken: this.randomToken,
    });
    this.details = new MenuDetailsController({
      get phone() {
        return deps.phone;
      },
      post: (port, event) => this.post(port, event),
      notify: (frame, command) => this.notify(frame, command),
      hasFocus: (frame) => this.hasFocus(frame),
      focusPopup: (frame, popup) => this.focusPopup(frame, popup),
      guardMenu: (menu, popup) => this.guardMenu(menu, popup),
      act: (card, action) => this.act(card, action),
      closeMenu: (menu) => this.end(menu, { notify: true }),
      pageOf: (frame) => this.pageOf(frame),
      app: deps.app,
      copyText: (text, current) => deps.copyText(text, current),
    });
  }

  /**
   * Whether the user is in the middle of something here, which a reload of
   * the extension would cut: an inline menu or a save bar open or about to
   * bind, a save offered, a probe, a fill or list of the shortcut or the
   * popup, or the copy of a one-time password after a fill.
   */
  get busy(): boolean {
    const now = this.now();
    return (
      this.copying > 0 ||
      this.starting.size > 0 ||
      this.preparing.size > 0 ||
      this.menus.size > 0 ||
      this.saveBars.size > 0 ||
      this.saves.size > 0 ||
      this.probes.size > 0 ||
      this.deps.tabs.busy ||
      [...this.tokens.values()].some((issued) => this.live(issued, now))
    );
  }

  /**
   * Whether a blocked URI of the user blocks saving on [url], as the app's
   * `suggest` says. `false` when the app can't tell, as with the vault
   * locked: it checks again when the user saves.
   */
  private async isSaveBlocked(frame: FrameRef, signal: AbortSignal): Promise<boolean> {
    try {
      // No kinds: the app matches no logins, and answers with the blocks only.
      return (
        await this.deps.app.request(
          "suggest",
          { url: frame.url, kinds: [], ...privateWindow(frame.privateWindow) },
          signal,
        )
      ).save_blocked;
    } catch {
      return false;
    }
  }

  /** The icon of the site of [page], a page of its tab, see [PageDeps.siteIcon]; `null` on any failure. */
  private async siteIcon(page: Pick<FrameRef, "tabId" | "url">, inPage: boolean): Promise<string | null> {
    try {
      return await this.deps.siteIcon(page.tabId, page.url, inPage);
    } catch {
      // The tab closed, or the extension can't see it.
      return null;
    }
  }

  // region Content scripts

  /** A `runtime.onMessage` from a content script; resolves with its answer. */
  async onContentMessage(message: unknown, sender: MessageSenderLike | undefined): Promise<unknown> {
    const request = parseContentRequest(message);
    if (request === null) return null;
    const frame = frameOf(sender, this.deps.extensionId, request.doc);
    if (frame === null) return request.kind === "menu_open" ? { error: "unsupported_page" } : null;
    switch (request.kind) {
      case "identity_supported":
        return identityFrame(frame) && this.deps.app.supports("identities");
      case "identity_continue":
        return this.identities.canContinue(request.token, frame);
      case "menu_icon":
        if (frame.frameId === 0) return false;
        return this.showIcon(frame, request);
      case "menu_filter": {
        const target = this.filterTarget(frame, request.id);
        if (!target || target.input.query === request.query) return null;
        const before = target.input.query;
        target.input.query = request.query;
        target.input.showAll = false;
        if (target.menu) this.refilterMenu(target.menu, before);
        return null;
      }
      case "menu_cancel": {
        const start = this.starting.get(frame.tabId);
        if (start?.id === request.id && sameDocument(start.frame, frame)) this.starting.delete(frame.tabId);
        const pending = this.preparing.get(frame.tabId);
        if (pending?.id === request.id && sameDocument(pending.frame, frame)) this.cancelPreparation(pending);
        for (const [key, issued] of this.tokens)
          if (issued.kind === "menu" && issued.input.id === request.id && sameDocument(issued.frame, frame))
            this.drop(key);
        return null;
      }
      case "menu_prepare":
      case "menu_open": {
        const start: MenuInput = { frame, id: request.id, role: request.role };
        if (request.kind === "menu_open") start.query = request.query;
        this.starting.set(frame.tabId, start);
        let options;
        try {
          options = await this.deps.options.options();
          if (this.starting.get(frame.tabId) !== start) return null;
        } finally {
          if (this.starting.get(frame.tabId) === start) this.starting.delete(frame.tabId);
        }
        const automatic = request.kind === "menu_prepare" || request.trigger === "focus";
        if (
          !options.inlineMenu ||
          (request.role === "identity" &&
            (!options.identities || !identityFrame(frame) || !this.deps.app.supports("identities"))) ||
          (request.role === "card" && !options.cards) ||
          (automatic && !options.autoShowInlineMenu)
        )
          return { error: "not_allowed" };
        const page = { ...frame, url: currentUrl(frame, request.url) ?? frame.url };
        if (request.kind === "menu_prepare") return this.prepareMenu(page, request);
        const prepared = this.takePreparation(page, request);
        if (automatic && !prepared) return null;
        const anchor = request.anchor;
        // Replace the menu of this field document and any sharing its renderer.
        const rendererId = anchor ? 0 : frame.frameId;
        this.dismissMenus(
          (it) => sameFrame(it.frame, frame) || (it.frame.tabId === frame.tabId && it.rendererId === rendererId),
          anchor ? undefined : frame,
        );
        const prefetch =
          prepared ??
          (request.role === "card" || request.role === "identity"
            ? undefined
            : this.prefetchMenu(page, request.webauthn, request.role));
        // The card beside the menu is its child page.
        const link = this.details.newLink();
        const children = newChildPages();
        const { role, webauthn } = request;
        const aliasTarget =
          frame.frameId === 0 && frame.origin.startsWith("https://") && (role === "username" || role === "email")
            ? request.aliasTarget
            : undefined;
        const tokens = {
          token: this.issue({
            kind: "menu",
            frame: page,
            rendererId,
            anchorId: anchor?.id,
            input: start,
            automatic,
            filter: options.filterInlineMenu,
            role,
            webauthn,
            ...(aliasTarget ? { aliasTarget } : {}),
            prefetch,
            link,
            children,
          }),
          details: this.issue({ kind: "menu_details", frame: page, role: null, link, parent: children }),
        };
        if (!anchor || frame.frameId === 0) return tokens;
        const icon = this.icons.get(frame.tabId);
        const route =
          icon?.id === anchor.id && sameDocument(icon.frame, frame) ? this.takeIcon(frame.tabId) : undefined;
        const parents = route ? null : await this.menuParents(frame, anchor.path);
        const pending = this.tokens.get(tokens.token);
        if (pending?.kind !== "menu") return null;
        const active = route ?? (parents && this.newRoute(anchor.id, parents, frame));
        if (active) {
          link.route = active;
          this.routes.set(active.id, active);
          const result = await active.mount(anchor, tokens.token, tokens.details);
          if (result === "mounted") return { mounted: true };
          if (this.tokens.get(tokens.token) !== pending) return null;
          if (result === "cancelled" || !anchor.canFit) {
            this.drop(tokens.token);
            return null;
          }
          this.routes.delete(active.id);
          delete link.route;
          active.releaseParents();
        } else if (!anchor.canFit) {
          this.drop(tokens.token);
          return null;
        }
        // A parent can lack site access or be unable to host the popup.
        pending.rendererId = frame.frameId;
        return tokens;
      }
      case "menu_field_focus": {
        const start = this.starting.get(frame.tabId);
        if (start && !sameDocument(start.frame, frame)) this.starting.delete(frame.tabId);
        const preparing = this.preparing.get(frame.tabId);
        if (preparing && !sameDocument(preparing.frame, frame)) this.cancelPreparation(preparing);
        const icon = this.icons.get(frame.tabId);
        if (icon && !sameDocument(icon.frame, frame)) void this.takeIcon(frame.tabId)?.stop(false);
        this.dismissMenus((it) => it.frame.tabId === frame.tabId && !sameDocument(it.frame, frame));
        return null;
      }
      case "menu_icon_click":
      case "menu_move":
      case "menu_dismiss":
      case "menu_refocus": {
        const icon = this.icons.get(frame.tabId);
        const idle = icon?.id === request.id;
        const route = idle ? icon.route : this.routes.get(request.id);
        if (!route) {
          if (idle) {
            if (request.kind === "menu_dismiss" && sameDocument(icon.frame, frame)) this.takeIcon(frame.tabId);
            return null;
          }
          // Escape can precede the first parent response and route creation.
          if (request.kind === "menu_dismiss") {
            for (const [key, issued] of this.tokens)
              if (issued.kind === "menu" && issued.anchorId === request.id && sameDocument(issued.frame, frame)) {
                this.drop(key);
                return null;
              }
          }
          // A suspended worker may have forgotten an idle route. Only the exact
          // anchor can respond, and only the top frame can activate its button.
          if (
            request.kind === "menu_dismiss" ||
            (request.kind === "menu_move" && request.iconOnly) ||
            (request.kind === "menu_icon_click" && frame.frameId === 0)
          )
            await this.deps
              .sendToTab(frame.tabId, {
                kind: "menu_reset",
                id: request.id,
                action:
                  request.kind === "menu_icon_click" ? "activate" : request.kind === "menu_move" ? "refresh" : "stop",
              })
              .catch(() => undefined);
          return null;
        }
        const depth = route.depth(frame);
        if (depth < 0) return null;
        if (request.kind === "menu_icon_click") {
          if (depth === 0) await this.notify(route.source, { kind: "menu_activate", id: route.id });
        } else if (request.kind === "menu_move") route.move(depth, request.box);
        else if (request.kind === "menu_refocus") {
          await this.notify(route.renderer, { kind: "menu_take_focus", id: route.id });
        } else {
          if (idle) this.takeIcon(frame.tabId);
          void route.stop(request.restore === true && (depth === 0 || sameDocument(route.source, frame)));
          this.dismissMenus((it) => it.link.route === route);
        }
        return null;
      }
      case "save_candidate":
        // The offer can follow a navigation, but its tab may close while the app checks the site.
        await this.deps.tabs.run(frame.tabId, undefined, (signal) => this.offerSave(frame, request.candidate, signal));
        return null;
      case "username_step":
        this.usernames.set(frame.tabId, { username: request.username, origin: frame.origin, at: this.now() });
        return null;
      case "totp_pending":
        return this.signIns.pendingTotp(frame);
      case "totp_cancel":
        this.signIns.cancelTotp(frame, request.step);
        return null;
      case "totp_step":
      case "password_step": {
        const url = currentUrl(frame, request.url);
        if (!url) return null;
        const page = { ...frame, url };
        if (request.kind === "totp_step") await this.signIns.totpStep(page, request.step, request.account);
        else await this.signIns.passwordStep(page, request.step, request.account);
        return null;
      }
      case "save_bar_open":
        if (frame.frameId !== 0 || this.pendingSave(frame.tabId) === null) return null;
        return { token: this.issue({ kind: "save_bar", frame, role: null }) };
      case "menu_focus":
        // Only the menu of the sender's document; one still binding gets it once bound.
        for (const menu of this.menus) if (sameDocument(menu.renderer, frame)) this.post(menu.port, { kind: "focus" });
        for (const issued of this.tokens.values())
          if (issued.kind === "menu" && sameDocument(rendererOf(issued), frame)) issued.focus = true;
        return null;
      case "popup_shown":
        // As for menu_focus: the popup of the sender's document.
        if (request.popup === "menu_details") {
          for (const menu of this.menus)
            if (sameDocument(menu.renderer, frame)) this.details.detailsShown(menu, request);
          return null;
        }
        // The menu's click gate starts now: the frame was hidden till then.
        for (const menu of this.menus) if (sameDocument(menu.renderer, frame)) this.post(menu.port, { kind: "shown" });
        for (const issued of this.tokens.values())
          if (issued.kind === "menu" && sameDocument(rendererOf(issued), frame)) issued.shown = true;
        return null;
      case "menu_blur":
        for (const menu of this.menus) if (sameDocument(menu.renderer, frame)) this.details.dropSelection(menu);
        return null;
      case "menu_parent":
      case "focus_report":
      case "top_report":
      case "identity_report":
      case "card_report":
      case "form_report":
      case "frame_report": {
        const probe = this.probes.get(request.probe);
        if (probe?.tabId === frame.tabId) probe.report(frame, request);
        return null;
      }
    }
  }

  /**
   * Close both bound menus and those still loading without taking focus back.
   * A local replacement takes down the old popup itself, in the same document.
   */
  private dismissMenus(matches: (menu: MenuOwner) => boolean, localReplacement?: FrameRef) {
    const close = ({ frame, rendererId, link }: MenuOwner) => {
      if (link.route) void link.route.stop(false);
      else if (rendererId === frame.frameId && (!localReplacement || !sameDocument(frame, localReplacement)))
        void this.notify(frame, { kind: "menu_close", restore: false });
    };
    for (const menu of this.menus) {
      const owner = {
        automatic: menu.automatic,
        frame: menu.frame,
        rendererId: menu.renderer.frameId,
        link: menu.details,
      };
      if (!matches(owner)) continue;
      close(owner);
      this.end(menu, { notify: false });
    }
    for (const [key, issued] of this.tokens) {
      if (issued.kind !== "menu" || !matches(issued)) continue;
      close(issued);
      this.drop(key);
    }
  }

  private stopRoute(link: MenuDetailsLink) {
    if (!link.route) return;
    this.routes.delete(link.route.id);
    void link.route.stop();
  }

  private newRoute(id: string, parents: FrameRef[], frame: FrameRef) {
    return new MenuRoute(id, [...parents, frame], (target, command) => this.send(target, command));
  }

  private takeIcon(tabId: number): MenuRoute | undefined {
    const icon = this.icons.get(tabId);
    if (!icon) return;
    this.icons.delete(tabId);
    icon.unwatch();
    return icon.route;
  }

  private async showIcon(frame: FrameRef, { id, path }: Extract<ContentRequest, { kind: "menu_icon" }>) {
    const { tabId } = frame;
    void this.takeIcon(tabId)?.stop(false);
    const watch = this.deps.tabs.watch(tabId, frame.topOrigin ?? undefined);
    const icon: InlineIcon = { id, frame, unwatch: watch.stop };
    this.icons.set(tabId, icon);
    watch.signal.addEventListener("abort", () => void this.takeIcon(tabId)?.stop(false));
    const parents = await this.menuParents(frame, path);
    if (this.icons.get(tabId) !== icon) return false;
    if (parents) {
      icon.route = this.newRoute(id, parents, frame);
      if (await icon.route.showIcon(path)) return true;
    }
    if (this.icons.get(tabId) === icon) this.takeIcon(tabId)?.releaseParents();
    return false;
  }

  /** Resolve the ancestor chain once. Subsequent messages target those exact documents. */
  private async menuParents(source: FrameRef, path: number[]): Promise<FrameRef[] | null> {
    const parents = new Map<number, FrameRef>();
    await this.probeFrames(
      source.tabId,
      (probe) => this.deps.sendToTab(source.tabId, { kind: "menu_probe", probe, path }).catch(() => undefined),
      (parent, report) => {
        if (
          report.kind !== "menu_parent" ||
          report.depth >= path.length ||
          (report.depth === 0) !== (parent.frameId === 0) ||
          sameFrame(parent, source)
        )
          return false;
        parents.set(report.depth, parent);
        return parents.size === path.length;
      },
    );
    return parents.size === path.length ? path.map((_, i) => parents.get(i)!) : null;
  }

  private issue(token: TokenKind & TokenFields): string {
    const now = this.now();
    for (const [key, issued] of this.tokens) if (!this.live(issued, now)) this.drop(key);
    const key = this.randomToken();
    const issued: IssuedToken = { ...token, issuedAt: now };
    this.tokens.set(key, issued);
    issued.parent?.tokens.add(key);
    if (issued.kind === "menu") {
      // A blocked or unloaded menu page must leave no layout watches behind.
      issued.expiry = setTimeout(() => {
        if (this.tokens.get(key) === issued) this.drop(key);
      }, TOKEN_TTL_MS);
    }
    return key;
  }

  /** Takes a token once: for its kind and tab, and before it expires. */
  private take<K extends IssuedToken["kind"]>(key: string, kind: K, tabId: number | undefined): TokenOf<K> | null {
    const issued = this.tokens.get(key);
    if (issued === undefined || issued.kind !== kind || issued.frame.tabId !== tabId) return null;
    if (!this.live(issued)) {
      this.drop(key);
      return null;
    }
    this.removeToken(key, issued);
    return issued as TokenOf<K>;
  }

  private removeToken(key: string, issued: IssuedToken) {
    this.tokens.delete(key);
    issued.parent?.tokens.delete(key);
    clearTimeout(issued.expiry);
  }

  /** Whether [issued] has not expired yet. */
  private live(issued: IssuedToken, now = this.now()): boolean {
    return now - issued.issuedAt <= TOKEN_TTL_MS;
  }

  /**
   * Forgets a token: its menu's early requests stop, and its child pages
   * close, see [closeChildren]: its page never binds now.
   */
  private drop(key: string) {
    const issued = this.tokens.get(key);
    if (issued === undefined) return;
    this.removeToken(key, issued);
    if (issued.kind === "menu") this.stopRoute(issued.link);
    this.dropPrefetch(issued);
    if (issued.children !== undefined) this.closeChildren(issued.children);
  }

  /** Cancels the early requests of a token's menu, which then asks again once bound. */
  private dropPrefetch(issued: IssuedToken) {
    issued.prefetch?.abort.abort();
    issued.prefetch = undefined;
  }

  // endregion

  // region Embedded pages

  /** A `runtime.onConnect` port of an embedded page. */
  connect(port: PagePort): void {
    if (port.name === MENU_PORT) this.serve(port, "menu", this.menuPage);
    else if (port.name === MENU_DETAILS_PORT) this.serve(port, "menu_details", this.detailsPage);
    else if (port.name === SAVE_BAR_PORT) this.serve(port, "save_bar", this.saveBarPage);
    else port.disconnect();
  }

  /** Binds [port] with a token of [kind], then hands the page's requests to its session. */
  private serve<S extends PageSession, R extends PageRequest>(
    port: PagePort,
    kind: S["kind"],
    page: EmbeddedPage<S, R>,
  ) {
    // Only our own page, in a tab: the token then ties it to a frame of that tab.
    if (!isOwnPage(port.sender, this.deps.extensionId, page.path) || port.sender?.tab?.id === undefined) {
      port.disconnect();
      return;
    }
    let session: S | null = null;
    let attempts = 0;
    port.onMessage.addListener((raw) => {
      const request = page.parse(raw);
      if (request === null) return;
      if (session !== null) {
        void page.handle(session, request);
        return;
      }
      const bind: PageRequest = request;
      if (bind.kind !== "bind") return;
      const issued = this.take(bind.token, kind, port.sender?.tab?.id);
      if (issued === null) {
        // The page may post tokens of its own to the frame; only ours bind.
        if (++attempts >= MAX_BIND_ATTEMPTS) port.disconnect();
        return;
      }
      session = page.bind(port, issued);
      if (session === null) return;
      // It owns the child pages of its token, or joins those of its parent.
      session.children = issued.children;
      session.parent = issued.parent;
      issued.parent?.sessions.add(session);
    });
    port.onDisconnect.addListener(() => {
      if (session !== null) this.end(session, { notify: false });
    });
  }

  /** The app's status changed: menus show the new state, and those still binding ask again for another session or state. */
  statusChanged(): void {
    this.popupIdentities.clear();
    this.popupCards.clear();
    this.aliases.reset();
    const { snapshot, sessionId } = this.deps.app;
    this.fills.statusChanged();
    this.signIns.statusChanged();
    for (const pending of this.preparing.values())
      if (snapshot.kind !== "unlocked" || pending.prefetch.sessionId !== sessionId) this.cancelPreparation(pending);
    if (snapshot.kind !== "unlocked") {
      this.dismissMenus((owner) => !!owner.automatic);
      this.listed.clear();
      for (const menu of this.menus) {
        menu.items.clear();
        menu.identities = null;
        menu.passkeys.clear();
        menu.cards = null;
      }
    }
    for (const issued of this.tokens.values()) {
      if (snapshot.kind !== "unlocked" || issued.prefetch?.sessionId !== sessionId) this.dropPrefetch(issued);
    }
    for (const bar of this.saveBars) {
      const save = this.pendingSave(bar.frame.tabId);
      if (!save && !bar.busy) this.end(bar, { notify: true });
      else void this.previewSave(bar, save);
    }
    for (const menu of this.menus) void this.refreshMenu(menu);
  }

  /** A frame's conditional passkey request came or went: its `webauthn` menus list passkeys or stop. */
  conditionalChanged(frame: FrameRef): void {
    // A conditional request may arrive while logins are loading. Keep those
    // results and replace only the passkeys, up to the point the menu binds.
    const update = (source: FrameRef, prefetch?: MenuPrefetch) => {
      if (!prefetch || !("logins" in prefetch.fetch) || !sameFrame(source, frame)) return;
      const { fetch, abort } = prefetch;
      fetch.passkeyAbort.abort();
      fetch.passkeyAbort = new AbortController();
      fetch.passkeys = this.suggestPasskeys(source, true, abort.signal, fetch.passkeyAbort);
    };
    const pending = this.preparing.get(frame.tabId);
    if (pending?.webauthn) update(pending.frame, pending.prefetch);
    for (const issued of this.tokens.values()) {
      if (issued.kind === "menu" && issued.webauthn) update(issued.frame, issued.prefetch);
    }
    for (const menu of this.menus) if (menu.webauthn && sameFrame(menu.frame, frame)) void this.refreshMenu(menu);
  }

  /** A tab closed: forget it. */
  tabRemoved(tabId: number): void {
    this.starting.delete(tabId);
    const pending = this.preparing.get(tabId);
    if (pending) this.cancelPreparation(pending);
    this.signIns.tabRemoved(tabId);
    this.fills.tabRemoved(tabId);
    this.popupIdentities.remove(tabId);
    this.popupCards.remove(tabId);
    this.listed.delete(tabId);
    this.dropSave(tabId);
    this.usernames.delete(tabId);
    for (const [key, issued] of this.tokens) if (issued.frame.tabId === tabId) this.drop(key);
    for (const menu of this.menus) if (menu.frame.tabId === tabId) this.end(menu, { notify: false });
    for (const bar of this.saveBars) if (bar.frame.tabId === tabId) this.end(bar, { notify: false });
  }

  private post(port: PagePort, event: MenuEvent | MenuDetailsEvent | SaveBarEvent) {
    try {
      port.postMessage(event);
    } catch {
      // The page closed.
    }
  }

  /** The [PageHooks] of [kind]. */
  private hooks(kind: PageSession["kind"]): PageHooks<PageSession> {
    switch (kind) {
      case "menu":
        return this.menuPage;
      case "menu_details":
        return this.detailsPage;
      case "save_bar":
        return this.saveBarPage;
    }
  }

  /**
   * Ends a page's session, and those of its child pages first: nothing waits
   * for their answers any more, and their requests in flight get a `cancel`.
   * With [notify], the content script closes the page's frame, and its
   * children's with it.
   */
  private end(session: PageSession, { notify }: { notify: boolean }) {
    const page = this.hooks(session.kind);
    page.ended(session);
    if (session.children !== undefined) this.closeChildren(session.children);
    session.parent?.sessions.delete(session);
    session.abort.abort();
    if (notify) page.close?.(session);
    this.disconnect(session.port);
  }

  /** The parent of [children] closed or was replaced: their tokens can't bind any more, and their pages close. */
  private closeChildren(children: ChildPages) {
    for (const key of children.tokens) this.drop(key);
    for (const child of children.sessions) this.end(child, { notify: false });
  }

  private disconnect(port: PagePort) {
    try {
      port.disconnect();
    } catch {
      // Already closed.
    }
  }

  // endregion

  // region Inline menu

  /** Usually already bound. Only look through unbound tokens for early input. */
  private filterTarget(frame: FrameRef, id: string): { input: MenuInput; menu?: MenuSession } | undefined {
    const matches = (input: MenuInput) =>
      input.id === id && input.role === "username" && sameDocument(input.frame, frame);
    for (const menu of this.menus) if (matches(menu.input)) return { input: menu.input, menu };
    const start = this.starting.get(frame.tabId);
    if (start && matches(start)) return { input: start };
    for (const issued of this.tokens.values())
      if (issued.kind === "menu" && matches(issued.input)) return { input: issued.input };
  }

  private bindMenu(port: PagePort, issued: TokenOf<"menu">): MenuSession {
    const menu: MenuSession = {
      kind: "menu",
      port,
      frame: issued.frame,
      renderer: rendererOf(issued),
      role: issued.role ?? "username",
      input: issued.input,
      automatic: issued.automatic,
      filter: issued.filter,
      ...(issued.aliasTarget ? { aliasTarget: issued.aliasTarget } : {}),
      webauthn: issued.webauthn === true,
      items: new Map(),
      shown: { kind: "loading" },
      details: issued.link,
      passkeys: new Map(),
      busy: false,
      refreshes: 0,
      abort: new AbortController(),
    };
    this.details.menuBound(menu);
    this.menus.add(menu);
    this.post(port, { kind: "bound" });
    if (issued.focus === true) this.post(port, { kind: "focus" });
    if (issued.shown === true) this.post(port, { kind: "shown" });
    // The early requests are the menu's now: closing it cancels them.
    const prefetch = issued.prefetch;
    issued.prefetch = undefined;
    if (prefetch !== undefined) {
      // Keep only the controller, so a locked menu can release the initial results.
      const { abort } = prefetch;
      menu.abort.signal.addEventListener("abort", () => abort.abort(), { once: true });
    }
    void this.refreshMenu(menu, prefetch);
    return menu;
  }

  /** Shows [view] in the menu, then in the card beside it, see [MenuDetailsController.viewShown]. */
  private showMenu(menu: MenuSession, view: MenuView) {
    if (menu.abort.signal.aborted) return;
    menu.shown = view;
    this.presentMenu(menu);
  }

  /** Shows the menu's rows for its new input; [before] is the query it had. */
  private refilterMenu(menu: MenuSession, before = menu.input.query) {
    if (menu.shown.kind !== "items") return;
    // Unfiltered, only the aliases go as the field gets text, or come back as
    // it's cleared: the rows stay.
    if (!menu.filter) {
      if (!before !== !menu.input.query) this.presentMenu(menu);
      return;
    }
    this.details.deselectDetails(menu);
    this.presentMenu(menu, true);
  }

  /** The view the menu shows: its rows that the typed username kept, unless it doesn't filter. */
  private shownView(menu: MenuSession): MenuView {
    const input = menu.filter ? menu.input : { ...menu.input, showAll: true };
    const view = filterSuggestions(menu.shown, input, this.deps.locale);
    // Only a list that filters can tell what it kept by its height.
    return view.kind === "items" ? { ...view, fixedHeight: menu.filter } : view;
  }

  private phoneStage: MenuPhoneStatus["stage"] = "setup";

  phoneChanged() {
    const stage = this.deps.phone?.menuStatus.stage ?? "setup";
    for (const menu of this.menus) {
      if (stage !== this.phoneStage && this.details.offersPhone(menu)) {
        this.post(menu.port, { kind: "phone_stage", stage });
      }
      this.details.phoneChanged(menu);
    }
    this.phoneStage = stage;
  }

  private presentMenu(menu: MenuSession, refiltered = false) {
    const view = this.shownView(menu);
    this.post(menu.port, {
      kind: "view",
      view,
      ...(refiltered ? { refiltered } : {}),
      ...(this.details.offersPhone(menu) ? { phone: this.deps.phone?.menuStatus.stage } : {}),
    });
    this.details.viewShown(menu, view);
  }

  /**
   * Shows the app's status, or the matches for the menu's page: the logins and
   * the passkeys in one view, so no row moves once it shows. A failure or a
   * blocked page shows at once; the passkeys get [PASSKEY_WAIT_MS] at most.
   * Refreshes may finish out of order: an older one, still waiting for the
   * app, shows nothing. Closing the menu cancels its requests. The first
   * refresh takes the requests [prefetch] started with the token, unless the
   * app's state changed since.
   */
  private async refreshMenu(menu: MenuSession, prefetch?: MenuPrefetch) {
    const refresh = ++menu.refreshes;
    const latest = () => refresh === menu.refreshes && !menu.abort.signal.aborted;
    const status = this.deps.app.snapshot;
    const early =
      prefetch !== undefined &&
      status.kind === "unlocked" &&
      prefetch.sessionId === this.deps.app.sessionId &&
      !prefetch.abort.signal.aborted
        ? prefetch.fetch
        : null;
    if (early === null) prefetch?.abort.abort();
    if (menu.automatic && status.kind !== "unlocked") return this.end(menu, { notify: true });
    if (status.kind === "locked") {
      this.showMenu(menu, { kind: "locked", unlocking: status.unlocking });
      return;
    }
    if (status.kind !== "unlocked") {
      // A reconnect can report the same failure. Keep the pending click and any toolbar instructions.
      if (menu.shown.kind === "status" && JSON.stringify(menu.shown.status) === JSON.stringify(status)) return;
      this.showMenu(menu, { kind: "status", status });
      return;
    }
    if (!menu.automatic && menu.items.size === 0 && menu.passkeys.size === 0) this.showMenu(menu, { kind: "loading" });
    if (menu.role === "card" || menu.role === "identity") {
      menu.cards = null;
      menu.identities = null;
      try {
        if (menu.role === "identity") {
          const list = await (early && "identities" in early
            ? early.identities
            : this.identities.inline(menu.frame, menu.abort.signal));
          if (!latest()) return;
          if (menu.automatic && !list?.response.items.length) return this.end(menu, { notify: true });
          menu.identities = list;
          this.showMenu(menu, { kind: "identities", ...(list?.response ?? { items: [], truncated: false }) });
          return;
        }
        const list = await (early && "cards" in early
          ? early.cards
          : this.cards.list(menu.frame.tabId, menu.frame, undefined, menu.abort.signal));
        if (!latest()) return;
        if (menu.automatic && !list?.response.items.length) return this.end(menu, { notify: true });
        menu.cards = list;
        this.showMenu(menu, { kind: "cards", ...(list?.response ?? { items: [], truncated: false }) });
      } catch (error) {
        if (!latest()) return;
        if (menu.automatic) return this.end(menu, { notify: true });
        this.post(menu.port, { kind: "error", error: callErrorOf(error) });
      }
      return;
    }
    if (isKeyRole(menu.role)) return this.refreshKeys(menu, menu.role, latest, early);
    const host = hostOf(menu.frame.url);
    const {
      logins,
      passkeys,
      icon: iconRequest,
    } = early && "logins" in early ? early : this.fetchMenu(menu.frame, menu.webauthn, menu.abort.signal);
    let response: ResponseOf<"suggest">;
    let icon: string | null;
    try {
      [response, icon] = await Promise.all([logins, iconRequest]);
    } catch (error) {
      if (latest()) {
        if (menu.automatic) return this.end(menu, { notify: true });
        console.warn("Keyguard: the menu's suggest failed", error);
        this.post(menu.port, { kind: "error", error: callErrorOf(error) });
      }
      return;
    }
    if (!latest()) return;
    if (response.blocked) {
      if (menu.automatic) return this.end(menu, { notify: true });
      menu.items.clear();
      menu.passkeys.clear();
      this.showMenu(menu, { kind: "blocked", host });
      return;
    }
    const keys = await passkeys;
    if (!latest()) return;
    const { matches, remembered, useful } = this.menuChoices(menu.role, menu.frame, response, keys);
    if (menu.automatic && !useful) return this.end(menu, { notify: true });
    const { items, last } = isSignInRole(menu.role)
      ? this.lastFirst(menu.frame.tabId, menu.frame.url, matches)
      : { items: matches, last: null };
    const ordered = matchedFirst(items);
    menu.items = new Map(ordered.map((item) => [item.handle, item]));
    menu.passkeys = new Map(keys.map((passkey) => [passkey.handle, passkey]));
    this.showMenu(menu, {
      kind: "items",
      role: menu.role,
      host,
      items: ordered.map(toMenuItem),
      last,
      truncated: response.truncated,
      // Prefer the latest artwork while this login is still listed.
      totp:
        remembered === null
          ? null
          : toMenuItem(response.items.find((item) => item.handle === remembered.handle && item.has_totp) ?? remembered),
      passkeys: keys,
      icon,
      create: this.canCreate(response),
    });
    if (menu.aliasTarget && this.deps.app.supports("email_aliases")) {
      const frame = menu.frame;
      const aliases = await this.aliases
        .options(frame.tabId, new URL(frame.url), frame.privateWindow, menu.abort.signal)
        .catch(() => null);
      if (latest() && aliases && (aliases.providers.length || aliases.recent) && menu.shown.kind === "items") {
        this.showMenu(menu, { ...menu.shown, aliases });
      }
    }
  }

  /**
   * The keys of a key field's menu, see [refreshMenu]: an automatic menu
   * without any closes, as on a blocked page.
   */
  private async refreshKeys(
    menu: MenuSession,
    role: KeyRole,
    latest: () => boolean,
    early: MenuPrefetch["fetch"] | null,
  ) {
    menu.keyHandles = new Set();
    let response: ResponseOf<"suggest_keys">;
    try {
      response = await (early && "keys" in early ? early.keys : this.suggestKeys(menu.frame, role, menu.abort.signal));
    } catch (error) {
      if (!latest()) return;
      if (menu.automatic) return this.end(menu, { notify: true });
      this.post(menu.port, { kind: "error", error: callErrorOf(error) });
      return;
    }
    if (!latest()) return;
    if (menu.automatic && (response.blocked || response.items.length === 0)) return this.end(menu, { notify: true });
    if (response.blocked) {
      this.showMenu(menu, { kind: "blocked", host: hostOf(menu.frame.url) });
      return;
    }
    menu.keyHandles = new Set(response.items.map((item) => item.handle));
    this.showMenu(menu, { kind: "keys", role, items: response.items });
  }

  /** The keys of [role] for [frame]'s page; `not_supported` from an app without the `keys` capability. */
  private async suggestKeys(frame: FrameRef, role: KeyRole, signal: AbortSignal) {
    if (!this.deps.app.supports("keys")) throw new CallFailure("not_supported");
    return this.deps.app.request(
      "suggest_keys",
      { url: frame.url, include_icons: true, kind: keyKindOf(role), ...privateWindow(frame.privateWindow) },
      signal,
    );
  }

  /** Leave the icon alone until there is a useful first view. An explicit open can
   * take the same requests while they are still in flight. */
  private async prepareMenu(
    frame: FrameRef,
    { id, role, webauthn }: Extract<ContentRequest, { kind: "menu_prepare" }>,
  ) {
    if (!isAutomaticMenuRole(role)) return false;
    const previous = this.preparing.get(frame.tabId);
    if (previous) this.cancelPreparation(previous);
    const prefetch = this.prefetchMenu(frame, webauthn, role);
    if (!prefetch) return false;
    const pending: MenuPreparation = {
      id,
      role,
      frame,
      webauthn,
      prefetch,
      ready: false,
      expiry: setTimeout(() => this.cancelPreparation(pending), TOKEN_TTL_MS),
    };
    this.preparing.set(frame.tabId, pending);
    try {
      const { fetch } = prefetch;
      if ("cards" in fetch) pending.ready = !!(await fetch.cards)?.response.items.length;
      else if ("identities" in fetch) pending.ready = !!(await fetch.identities)?.response.items.length;
      else if ("keys" in fetch) {
        const response = await fetch.keys;
        pending.ready = !response.blocked && response.items.length > 0;
      } else {
        const response = await fetch.logins;
        if (response.blocked) return false;
        let lookup: Promise<MenuPasskey[]>;
        let passkeys: MenuPasskey[];
        do {
          lookup = fetch.passkeys;
          passkeys = await lookup;
        } while (lookup !== fetch.passkeys);
        pending.ready = this.menuChoices(role, frame, response, passkeys).useful;
      }
      return pending.ready && this.preparing.get(frame.tabId) === pending;
    } catch {
      // Automatic opens never raise connection errors or unlock prompts.
      return false;
    } finally {
      if (!pending.ready) this.cancelPreparation(pending);
    }
  }

  /**
   * The logins a menu of [role] lists, with its remembered TOTP item. Preparing
   * and refreshing apply the same `useful` threshold, before filtering rows.
   */
  private menuChoices(role: FieldRole, frame: FrameRef, response: ResponseOf<"suggest">, passkeys: MenuPasskey[]) {
    const { matches, remembered } =
      role === "otp"
        ? otpChoices(this.signIns.rememberedTotp(frame), response)
        : { matches: role === "email" ? [] : response.items, remembered: null };
    const useful = matches.some((item) => item.matched) || passkeys.length > 0 || remembered !== null;
    return { matches, remembered, useful };
  }

  /** Transfer the lookup only to the same opening, document, page and app session. */
  private takePreparation(
    frame: FrameRef,
    request: Extract<ContentRequest, { kind: "menu_open" }>,
  ): MenuPrefetch | undefined {
    const pending = this.preparing.get(frame.tabId);
    if (!pending) return;
    if (
      pending.id !== request.id ||
      !sameDocument(pending.frame, frame) ||
      pending.frame.url !== frame.url ||
      pending.role !== request.role ||
      pending.webauthn !== request.webauthn ||
      (request.trigger === "focus" && !pending.ready) ||
      this.deps.app.snapshot.kind !== "unlocked" ||
      pending.prefetch.sessionId !== this.deps.app.sessionId
    ) {
      // A stale automatic reply must leave a newer field's lookup alone.
      if (request.trigger !== "focus") this.cancelPreparation(pending);
      return;
    }
    clearTimeout(pending.expiry);
    this.preparing.delete(frame.tabId);
    return pending.prefetch;
  }

  private cancelPreparation(pending: MenuPreparation) {
    if (this.preparing.get(pending.frame.tabId) !== pending) return;
    clearTimeout(pending.expiry);
    this.preparing.delete(pending.frame.tabId);
    pending.prefetch.abort.abort();
  }

  /** Starts the requests of a menu refresh for [frame]: the logins, the passkeys and the site's icon, at once. */
  private fetchMenu(frame: FrameRef, webauthn: boolean, signal: AbortSignal): MenuFetch {
    const passkeyAbort = new AbortController();
    const passkeys = this.suggestPasskeys(frame, webauthn, signal, passkeyAbort);
    const icon = this.siteIcon(frame, true);
    const logins = this.deps.app.request(
      "suggest",
      { url: frame.url, include_icons: true, ...privateWindow(frame.privateWindow) },
      signal,
    );
    return { logins, passkeys, passkeyAbort, icon };
  }

  /**
   * Prepares automatic suggestions or overlaps a manual open with the first lookup.
   * Only explicit menus show locked and disconnected states.
   */
  private prefetchMenu(frame: FrameRef, webauthn: boolean, role: FieldRole): MenuPrefetch | undefined {
    if (this.deps.app.snapshot.kind !== "unlocked") return undefined;
    if (isKeyRole(role) && !this.deps.app.supports("keys")) return undefined;
    const abort = new AbortController();
    const fetch: MenuPrefetch["fetch"] =
      role === "card"
        ? { cards: this.cards.list(frame.tabId, frame, undefined, abort.signal) }
        : role === "identity"
          ? { identities: this.identities.inline(frame, abort.signal) }
          : isKeyRole(role)
            ? { keys: this.suggestKeys(frame, role, abort.signal) }
            : this.fetchMenu(frame, webauthn, abort.signal);
    // A token nobody takes leaves its failure unread.
    if ("logins" in fetch) fetch.logins.catch(() => undefined);
    if ("keys" in fetch) fetch.keys.catch(() => undefined);
    return { fetch, abort, sessionId: this.deps.app.sessionId };
  }

  /**
   * The passkeys for the page's conditional request, on `webauthn` fields only.
   * A `suggest` of its own: with `"passkey"` alone, the app lists just the
   * logins with passkeys for the RP ID, which may not match the page and so
   * aren't offered for filling. An RP ID the app refuses lists none. Past
   * [PASSKEY_WAIT_MS], the request is cancelled and lists none.
   */
  private async suggestPasskeys(
    frame: FrameRef,
    webauthn: boolean,
    signal: AbortSignal,
    abort: AbortController,
  ): Promise<MenuPasskey[]> {
    const conditional =
      webauthn && this.deps.app.supports("passkeys") ? this.deps.passkeys.conditionalFor(frame) : null;
    if (conditional === null) return [];
    const cancel = () => abort.abort();
    signal.addEventListener("abort", cancel, { once: true });
    const timer = setTimeout(cancel, this.deps.passkeyWaitMs ?? PASSKEY_WAIT_MS);
    try {
      const response = await this.deps.app.request(
        "suggest",
        { url: frame.url, kinds: ["passkey"], rp_id: conditional.rpId, ...privateWindow(frame.privateWindow) },
        abort.signal,
      );
      return response.blocked ? [] : response.items.flatMap(toMenuPasskeys);
    } catch {
      return [];
    } finally {
      clearTimeout(timer);
      signal.removeEventListener("abort", cancel);
    }
  }

  private async onMenuRequest(menu: MenuSession, request: MenuRequest) {
    const { frame } = menu;
    switch (request.kind) {
      case "bind":
        return;
      case "show_all":
        if (menu.busy || menu.shown.kind !== "items" || !menu.input.query?.trim() || menu.input.showAll) return;
        menu.input.showAll = true;
        this.refilterMenu(menu);
        return;
      case "more_identities":
      case "fill_identity": {
        const list = menu.identities;
        if (!list || menu.shown.kind !== "identities") return;
        const current = this.deps.app.vaultGuard();
        const refresh = menu.refreshes;
        return this.actFill(menu, request.kind, async (signal) => {
          if (!(await this.guardMenu(menu)) || signal.aborted || !current() || refresh !== menu.refreshes) return;
          if (request.kind === "more_identities") {
            const next = await this.identities.inline(frame, signal, list);
            if (!current() || refresh !== menu.refreshes) return;
            if (!next) throw new CallFailure("origin");
            menu.identities = next;
            this.showMenu(menu, { kind: "identities", ...next.response });
          } else {
            try {
              await this.identities.fill(list, request.handle, signal, frame);
            } catch (error) {
              // The document already got the notice. A partial write invalidates the list.
              if (callErrorOf(error) !== "identity_incomplete") throw error;
            }
            this.end(menu, { notify: true });
          }
        });
      }
      case "more_cards":
      case "fill_card": {
        const current = this.deps.app.vaultGuard();
        const refresh = menu.refreshes;
        const list = menu.cards;
        if (!list || menu.shown.kind !== "cards") return;
        return this.actFill(menu, request.kind, async (signal) => {
          if (!(await this.guardMenu(menu)) || signal.aborted || !current() || refresh !== menu.refreshes) return;
          if (request.kind === "more_cards") {
            const next = await this.cards.list(frame.tabId, frame, list, signal);
            if (!current() || refresh !== menu.refreshes) return;
            if (!next) throw new CallFailure("origin");
            menu.cards = next;
            this.showMenu(menu, { kind: "cards", ...next.response });
          } else {
            await this.cards.fill(list, request.handle, signal, frame);
            this.end(menu, { notify: true });
          }
        });
      }
      case "fill_key": {
        const shown = menu.shown;
        if (shown.kind !== "keys" || !menu.keyHandles?.has(request.handle))
          return this.post(menu.port, { kind: "error", error: "invalid_request" });
        const { role } = shown;
        const current = this.deps.app.vaultGuard();
        return this.actFill(menu, request.kind, async (signal) => {
          if (!(await this.guardMenu(menu))) return;
          const page = await this.pageOf(frame);
          if (signal.aborted || !current()) return;
          const response = await this.deps.app.request("fill_key", { handle: request.handle, ...page }, signal);
          if (signal.aborted || !current()) return;
          await this.fill(frame, { kind: "fill_key", role, key: response.public_key, name: response.name }, signal);
          this.end(menu, { notify: true });
        });
      }
      case "fill": {
        const current = this.deps.app.vaultGuard();
        const item = menu.role === "otp" ? undefined : menu.items.get(request.handle);
        if (item === undefined) return this.post(menu.port, { kind: "error", error: "invalid_request" });
        return this.act(menu, (signal) =>
          this.signIns.select(frame.tabId, "menu", async (selection) => {
            if (!(await this.guardMenu(menu)) || !current()) return;
            await this.signIns.login(selection, frame, item.handle, item, "menu", signal);
          }),
        );
      }
      case "totp": {
        const item = menu.items.get(request.handle) ?? this.signIns.rememberedTotp(frame) ?? undefined;
        if (item === undefined || item.handle !== request.handle || !item.has_totp) {
          return this.post(menu.port, { kind: "error", error: "invalid_request" });
        }
        return this.act(menu, (signal) =>
          this.signIns.select(frame.tabId, "menu", async (selection) => {
            if (!(await this.guardMenu(menu))) return;
            await this.signIns.manualTotp(selection, frame, item.handle, "menu", signal);
          }),
        );
      }
      case "passkey": {
        const { handle } = request;
        if (!menu.passkeys.has(handle)) return this.post(menu.port, { kind: "error", error: "invalid_request" });
        const current = this.deps.app.vaultGuard();
        return this.act(menu, async (signal) => {
          // As for a fill, the URL and the unlocked vault must still match after the page check.
          if (!(await this.guardMenu(menu)) || !current()) return;
          // The credential goes to the page through its passkey port, not this
          // menu: the page's request, not the menu, waits for it. Closing the
          // menu cancels the pick.
          await this.deps.passkeys.pick(frame, handle, signal);
          this.end(menu, { notify: true });
        });
      }
      case "create_alias":
      case "reuse_alias": {
        const target = menu.aliasTarget;
        // Only the aliases the menu shows: a username query hides them.
        const shown = this.shownView(menu);
        const options = shown.kind === "items" ? shown.aliases : undefined;
        if (
          !target ||
          !options ||
          (request.kind === "create_alias" && !options.providers.some((it) => it.handle === request.handle))
        ) {
          return this.post(menu.port, { kind: "error", error: "invalid_request" });
        }
        return this.actFill(menu, request.kind, async (signal) => {
          const current = async () =>
            !signal.aborted &&
            (await this.deps.tab(frame.tabId)).active === true &&
            (await this.guardMenu(menu, "menu", target)) &&
            !signal.aborted &&
            menu.frame === frame;
          if (!(await current())) return;
          const url = new URL(frame.url);
          const alias =
            request.kind === "create_alias"
              ? await this.aliases.create(frame.tabId, url, request.handle, frame.privateWindow)
              : (await this.aliases.options(frame.tabId, url, frame.privateWindow, signal)).recent?.alias;
          if (request.kind === "reuse_alias" && alias !== options.recent?.alias) {
            void this.refreshMenu(menu);
            return;
          }
          if (!alias || !(await current()) || this.aliases.get(frame.tabId, frame.origin)?.alias !== alias) {
            if (!signal.aborted) void this.refreshMenu(menu);
            return;
          }
          await this.fill(
            frame,
            {
              kind: "fill_email_alias",
              target: "menu",
              aliasTarget: target,
              url: frame.url,
              alias,
            },
            signal,
          );
        });
      }
      case "generate":
        if (menu.role !== "new-password") return this.post(menu.port, { kind: "error", error: "invalid_request" });
        return this.actFill(menu, request.kind, async (signal) => {
          if (!(await this.guardMenu(menu))) return;
          const { password } = await this.deps.app.request(
            "generate",
            { url: frame.url, ...privateWindow(frame.privateWindow) },
            signal,
          );
          await this.fill(frame, { kind: "fill_password", target: "menu", password }, signal);
        });
      case "create":
        // Offered for the page the menu shows.
        if (menu.shown.kind !== "items" || !menu.shown.create) {
          return this.post(menu.port, { kind: "error", error: "invalid_request" });
        }
        return this.act(menu, async (signal) => {
          if (!(await this.guardMenu(menu))) return;
          await this.createLogin(menu.frame.url, menu.frame.privateWindow, signal);
          // The app's window takes over.
          this.end(menu, { notify: true });
        });
      case "unlock":
        return this.act(menu, async (signal) => {
          await this.deps.app.unlock(signal);
        });
      case "open_popup": {
        const shown = menu.shown;
        if (shown.kind !== "status") return;
        return this.act(menu, async (signal) => {
          const current = () => !signal.aborted && menu.shown === shown;
          try {
            if (!(await this.guardMenu(menu))) throw new CallFailure("origin");
            if (!current()) return;
            const tab = await this.deps.tab(frame.tabId).catch(() => null);
            if (!current() || !tab?.active) return;
            await this.deps.openPopup({ tabId: frame.tabId, windowId: tab.windowId, current });
          } catch (error) {
            if (!current()) return;
            // Keep actionable page errors. A fill refusal would be misleading here.
            if (error instanceof CallFailure && ["popup_covered", "origin", "cancelled"].includes(error.code))
              throw error;
            throw new CallFailure("popup_unavailable", { cause: error });
          }
        });
      }
      case "close":
        this.end(menu, { notify: true });
        return;
      case "resize":
        // The content script keeps the menu's frame within its bounds.
        await this.notify(menu.renderer, { kind: "menu_resize", height: request.height });
        return;
      case "phone":
        await this.details.phoneAction(menu, request);
        return;
      case "select":
        this.details.selectDetails(menu, request);
        return;
      case "deselect":
        this.details.deselectDetails(menu);
        return;
      case "details_focus":
        await this.details.focusDetails(menu, request.handle);
        return;
      case "blurred":
        await this.details.blurred(menu);
        return;
    }
  }

  /** Pagination leaves an active fill alone. A selection claims the tab before checking its menu. */
  private actFill(menu: MenuSession, kind: MenuRequest["kind"], action: (signal: AbortSignal) => Promise<void>) {
    if (kind === "more_cards" || kind === "more_identities") return this.act(menu, action);
    return this.act(menu, (signal) =>
      this.fills.run(
        menu.frame.tabId,
        (owner) => action(AbortSignal.any([signal, owner])),
        kind === "generate" ? "generate" : "vault",
      ),
    );
  }

  /** Runs one action at a time. Closing the embedded page aborts the action. */
  private async act(session: PageSession, action: (signal: AbortSignal) => Promise<void>) {
    if (session.busy || session.abort.signal.aborted) return;
    session.busy = true;
    const page = this.hooks(session.kind);
    page.beforeAction?.(session);
    this.post(session.port, { kind: "busy", busy: true });
    const signal = session.abort.signal;
    try {
      await action(signal);
    } catch (error) {
      // A cancelled request is no failure: the page closed.
      if (!signal.aborted && callErrorOf(error) !== "cancelled") {
        console.warn(`Keyguard: an action in the ${session.kind} failed`, error);
        this.post(session.port, { kind: "error", error: callErrorOf(error) });
      }
    } finally {
      session.busy = false;
      if (!signal.aborted) {
        this.post(session.port, { kind: "busy", busy: false });
        page.afterAction?.(session);
      }
    }
  }

  /**
   * The content script's clickjacking checks for the menu and its field, or
   * for the save bar, then those of each parent of another origin that it
   * names, see [parentShows]. Resolves with the frame's URL now, as its
   * content script reads it: an about:blank or srcdoc frame, whose own URL
   * isn't the page's, keeps [frame]'s.
   */
  private async guard(frame: FrameRef, popup: GuardedPopup = "menu", aliasTarget?: string): Promise<string> {
    let answer: unknown;
    try {
      answer = await this.send(frame, { kind: "guard", popup, ...(aliasTarget ? { aliasTarget } : {}) });
    } catch {
      // The frame navigated or closed since, as for [fill].
      throw new CallFailure("origin");
    }
    // A missing or malformed answer: as from a document that's gone.
    const result = parseDocumentResult(answer, "origin");
    if (!result.ok) throw new CallFailure(result.reason);
    const url = currentUrl(frame, result.url);
    // The document answers for its origin only, see ../page/messages.ts.
    if (url === null) throw new CallFailure("origin");
    let parent = result.parent;
    for (let checks = 0; parent !== undefined; checks++) {
      if (checks === MAX_PARENT_CHECKS) throw new CallFailure("frame_unchecked");
      parent = await this.parentShows(frame.tabId, parent);
    }
    return url;
  }

  /**
   * Asks the content script of the parent of frame [check.frame], of another
   * origin, whether it shows the frame where the popup is; resolves with the
   * next parent of another origin to ask, if any. Without an answer in time,
   * as from a parent without a content script or of an opaque origin, the
   * action is refused: the popup and the shortcut still fill.
   */
  private async parentShows(tabId: number, check: FrameCheck): Promise<FrameCheck | undefined> {
    let answer = null as Extract<ProbeReport, { kind: "frame_report" }> | null;
    await this.probeFrames(
      tabId,
      // Frames that don't hold it don't answer, which may fail the send.
      (probe) => this.deps.sendToTab(tabId, { kind: "frame_guard", probe, ...check }).catch(() => undefined),
      (_frame, report) => {
        if (report.kind !== "frame_report") return false;
        answer = report;
        return true;
      },
    );
    if (answer === null) throw new CallFailure("frame_unchecked");
    if (!answer.ok) throw new CallFailure(answer.reason);
    return answer.parent;
  }

  /**
   * The checks before a fill from the menu, or a copy from the card beside
   * it, [popup]. A single-page app may have moved to another URL since the
   * menu opened, as one a blocked URI covers: the menu forgets the matches of
   * the old URL at once, and its selection, so the card hides; then it shows
   * the matches for the new one, and Space shows a card again. Nothing fills
   * or copies till they come, nor after a refresh that fails. False then.
   */
  private async guardMenu(menu: MenuSession, popup: GuardedPopup = "menu", aliasTarget?: string): Promise<boolean> {
    const route = menu.details.route;
    const reported = route
      ? (await Promise.all([route.check(), this.guard(menu.renderer, popup)]))[0]
      : await this.guard(menu.frame, popup, aliasTarget);
    const url = currentUrl(menu.frame, reported);
    if (url === null) throw new CallFailure("origin");
    if (url === menu.frame.url) return true;
    menu.frame = { ...menu.frame, url };
    // The passkeys too: the old URL's `suggest` listed them, past its blocked URIs.
    menu.items.clear();
    menu.passkeys.clear();
    this.details.dropSelection(menu);
    void this.refreshMenu(menu);
    return false;
  }

  /** Has the content script of [frame] move focus into the frame of [popup], the menu or its card; whether it did. */
  private async focusPopup(frame: FrameRef, popup: "menu" | "menu_details"): Promise<boolean> {
    try {
      return parseDocumentResult(await this.send(frame, { kind: "focus_popup", popup }), "popup_covered").ok;
    } catch {
      return false;
    }
  }

  /** Whether the document of [frame] still has focus, as its content script tells; false when it's gone. */
  private async hasFocus(frame: FrameRef): Promise<boolean> {
    try {
      return parseDocumentResult(await this.send(frame, { kind: "has_focus" }), "popup_covered").ok;
    } catch {
      return false;
    }
  }

  // endregion

  // region Fills

  /** Sends [command] to the document of [frame], with its token and origin: another document refuses it. */
  private send(frame: FrameRef, command: DocumentCommand, signal?: AbortSignal): Promise<unknown> {
    if (frame.doc === undefined) return Promise.reject(new CallFailure("origin"));
    const destination = { doc: frame.doc, origin: frame.origin };
    const target = frameTarget(frame, this.deps.documentIds);
    if (!signal) return this.deps.sendToFrame(frame.tabId, { ...command, ...destination }, target);
    // The caller combines ownership, menu and navigation cancellation before dispatch.
    // A delayed cancellation must never interrupt a newer document write.
    if (signal.aborted) return Promise.reject(new CallFailure("cancelled"));
    const writeId = randomToken();
    const stop = () => void this.notify(frame, { kind: "cancel_fill", writeId });
    const result = this.deps.sendToFrame(frame.tabId, { ...command, ...destination, writeId }, target);
    if (signal.aborted) stop();
    else signal.addEventListener("abort", stop, { once: true });
    return result.finally(() => signal.removeEventListener("abort", stop));
  }

  /** Sends values to one document. Only its reply can confirm what was actually written. */
  private async fill(
    frame: FrameRef,
    command: FillCommand | Extract<DocumentCommand, { kind: "fill_key" }>,
    signal: AbortSignal,
  ) {
    let answer: unknown;
    try {
      answer = await this.send(frame, command, signal);
    } catch (error) {
      if (signal.aborted) throw new CallFailure("cancelled");
      if (error instanceof CallFailure) throw error;
      // The frame navigated or closed since.
      throw new CallFailure("origin");
    }
    // `null`: the content script's fill threw, and it logged why.
    if (answer === null) throw new CallFailure("unknown");
    const result = parseDocumentResult(answer, "no_form");
    // Success may itself close the inline menu before its acknowledgement arrives.
    if (!result.ok) throw new CallFailure(signal.aborted ? "cancelled" : result.reason);
    return result;
  }

  /** Sends a command that has no answer, ignoring a document that's gone. */
  private async notify(frame: FrameRef, command: DocumentCommand) {
    await this.send(frame, command).catch(() => undefined);
  }

  /**
   * The page of a `fill`, `totp` or `fill_key` for [frame]: its URL, and the origin of the
   * tab's top frame when the frame is embedded in another origin's page, for
   * the app's prompt. Both from the browser's senders: when the tab's URL
   * doesn't tell, the top frame's answer to a probe does. Refuses, before
   * anything is released, a frame whose top frame doesn't answer.
   */
  private async pageOf(frame: FrameRef): Promise<FramePage> {
    let top = frame.topOrigin;
    if (top === null) {
      top = await this.topOrigin(frame.tabId);
      if (top === null) throw new CallFailure("unsupported_page");
    }
    return {
      url: frame.url,
      ...(top !== undefined && top !== frame.origin ? { top_origin: top } : {}),
      ...privateWindow(frame.privateWindow),
    };
  }

  /**
   * Copies [totp], the one-time password of a login fill's response, once
   * the document filled: the app sends it when the user wants it copied. The
   * fill doesn't wait for it, and a failed copy doesn't fail the fill.
   */
  private async copyTotp(totp: string | undefined) {
    if (totp === undefined) return;
    this.copying++;
    try {
      await this.deps.copyText(totp, this.deps.app.vaultGuard());
    } catch (error) {
      console.warn("Keyguard: the one-time password's copy failed", error);
    } finally {
      this.copying--;
    }
  }

  /**
   * The popup's fill: picks the frame to fill for the tab's URL [url] (see
   * [formFrame]), then fills its best login form with [handle], an item the
   * popup listed. A tab with nothing to fill releases nothing.
   */
  async fillTab(tabId: number, url: string, handle: string, signal?: AbortSignal): Promise<void> {
    await this.signIns.select(tabId, "popup", (selection) => this.fillPage(selection, url, handle, signal));
  }

  /** A manual phone fill never acquires a desktop handle or schedules a follow-up. */
  async fillFromPhone(
    tabId: number,
    phone: Pick<PhoneSession, "signal" | "request" | "ensureLive" | "delivered">,
    cancel: AbortSignal,
    inline?: InlinePhoneTarget,
  ): Promise<boolean> {
    let filled = false;
    await this.signIns.select(tabId, "phone", async (selection) => {
      const signal = AbortSignal.any([
        selection.abort.signal,
        phone.signal,
        cancel,
        ...(inline ? [inline.signal] : []),
      ]);
      const top = async () => {
        const tab = await this.deps.tab(tabId);
        if (!tab.active || tab.incognito || !tab.url?.startsWith("https://")) throw new CallFailure("origin");
        const page = new URL(tab.url);
        let reports = await this.probeForms(tabId, signal, !!inline);
        if (reports === null && !inline) {
          await this.deps.injectContentScript(tabId);
          reports = await this.probeForms(tabId, signal);
        }
        signal.throwIfAborted();
        const report = reports?.find(({ frame }) => frame.frameId === 0);
        if (
          !report?.frame.doc ||
          (inline && (!sameDocument(inline.frame, report.frame) || report.frame.origin !== inline.frame.origin)) ||
          report.frame.url !== page.href ||
          report.frame.origin !== page.origin ||
          !report.writable ||
          !(report.username || report.password)
        )
          throw new CallFailure("no_form");
        return report;
      };
      const before = await top();
      const { frame, username, password } = before;
      const values = await phone.request(frame.url, { username, password }, signal);
      try {
        if (!values.username && !values.password) return;
        const after = await top();
        if (
          !sameDocument(frame, after.frame) ||
          frame.origin !== after.frame.origin ||
          frame.url !== after.frame.url ||
          after.username !== username ||
          after.password !== password
        )
          throw new CallFailure("origin");
        if (inline && !(await inline.guard())) throw new CallFailure("origin");
        phone.ensureLive();
        signal.throwIfAborted();
        await this.fill(
          frame,
          { kind: "fill", target: inline ? "menu" : "page", expectedUrl: frame.url, ...values },
          signal,
        );
        filled = true;
      } finally {
        phone.delivered();
      }
    });
    return filled;
  }

  private async fillPage(selection: SignInSelection, url: string, handle: string, signal?: AbortSignal): Promise<void> {
    const probeSignal = signal ? AbortSignal.any([signal, selection.abort.signal]) : selection.abort.signal;
    const frame = await this.formFrame(selection.tabId, url, probeSignal);
    const listed = this.listed.get(selection.tabId);
    await this.signIns.login(
      selection,
      frame,
      handle,
      listed?.suggest.get(handle) ?? listed?.search.get(handle),
      "page",
      signal,
    );
  }

  /**
   * The frame of a tab with a login form: the top frame if it has one, else
   * the one focused last, as an embedded sign-in page. Frames whose form
   * has a writable username or password go first: a read-only one may be an
   * account the page only shows. Only frames on the site of [url], which the
   * popup suggested for, loosely: a pre-filter only, as the app then checks
   * the frame's URL against the handle's site. Injects the content script once
   * if the tab has none.
   */
  private async formFrame(tabId: number, url: string, signal: AbortSignal): Promise<FrameRef> {
    let reports = await this.probeForms(tabId, signal);
    if (reports === null) {
      try {
        await this.deps.injectContentScript(tabId);
      } catch {
        throw new CallFailure("unsupported_page");
      }
      reports = await this.probeForms(tabId, signal);
      if (reports === null) throw new CallFailure("unsupported_page");
    }
    const [best] = reports
      .filter((report) => sameSite(report.frame.url, url))
      .sort(
        (a, b) =>
          Number(b.writable) - Number(a.writable) ||
          Number(b.frame.frameId === 0) - Number(a.frame.frameId === 0) ||
          (b.focusedAt ?? -1) - (a.focusedAt ?? -1),
      );
    if (best === undefined) throw new CallFailure("no_form");
    return best.frame;
  }

  /**
   * The fill shortcut uses the best match for the focused form. On a
   * username or password field it prefers the login used last, see [lastFirst].
   * On a code field it fills only a code, from the recent login or a single
   * match, see [otpChoices]. Prompts close when the tab closes or leaves the page.
   *
   * Matched logins only: with none, or on a blocked page, it opens the inline
   * menu of the focused login field, with focus in it; else, or when the menu
   * doesn't open, it tries the popup, which lists the suggested ones. See
   * [openPicker]. An email, card or key field opens its menu at once.
   *
   * Without a vault to fill from, as when Keyguard isn't paired or running,
   * it opens the popup instead: at once, before anything awaits, so call it
   * from the command's handler. A locked vault asks to unlock first.
   */
  async fillCommand(tabId: number): Promise<void> {
    const status = this.deps.app.snapshot.kind;
    if (status !== "locked" && status !== "unlocked") {
      await this.deps.openPopup().catch(() => undefined);
      return;
    }
    await this.signIns.select(tabId, "shortcut", async (selection) => {
      const tab = await this.deps.tab(tabId);
      if (selection.abort.signal.aborted) return;
      await this.deps.tabs.run(tabId, tab.url, (signal) =>
        this.fillFocused(selection, tab, AbortSignal.any([signal, selection.abort.signal])),
      );
    });
  }

  private async fillFocused(selection: SignInSelection, tab: TabInfo, signal: AbortSignal): Promise<void> {
    const { tabId } = selection;
    const app = this.deps.app;
    if (app.snapshot.kind === "locked") await app.unlock(signal);
    if (app.snapshot.kind !== "unlocked") return;
    const current = this.deps.app.vaultGuard();
    const report = await this.probe(tabId, signal);
    if (signal.aborted || !current()) return;
    if (report === null) {
      // No content script has focus, as in a tab opened before the install:
      // the best login form of the tab, as for the popup.
      const url = tab.url;
      const best = url === undefined || webUrl(url) === null ? null : await this.bestItem(url, tab.incognito, signal);
      if (!current()) return;
      if (best === null || url === undefined) return this.openPicker(tabId, null, signal);
      const frame = await this.formFrame(tabId, url, signal);
      if (current()) await this.signIns.login(selection, frame, best.handle, best, "page", signal);
      return;
    }
    const { frame, role } = report;
    if (role === "email" || role === "card" || role === "identity" || (role !== null && isKeyRole(role)))
      return this.openPicker(tabId, frame, signal);
    if (role === "otp") {
      const remembered = this.signIns.rememberedTotp(frame);
      const response = remembered
        ? undefined
        : await this.deps.app.request("suggest", { url: frame.url, ...privateWindow(frame.privateWindow) }, signal);
      const { shortcut } = otpChoices(remembered, response);
      if (!shortcut) return this.openPicker(tabId, frame, signal);
      return this.signIns.manualTotp(selection, frame, shortcut.handle, "focused", signal);
    }
    const best = await this.bestItem(frame.url, frame.privateWindow, signal, isSignInRole(role) ? tabId : undefined);
    if (!current()) return;
    if (best === null) await this.openPicker(tabId, role === null ? null : frame, signal);
    else await this.signIns.login(selection, frame, best.handle, best, "focused", signal);
  }

  /**
   * The matched login for [url], a page in a private window or not, to fill:
   * on a sign-in step of tab [tabId], the login used last, see [lastFirst],
   * then one with a password, then the first. `null` for none, or when the
   * page is blocked: a suggested login isn't one to fill without a look.
   */
  private async bestItem(
    url: string,
    isPrivate: boolean | undefined,
    signal: AbortSignal,
    tabId?: number,
  ): Promise<SuggestItem | null> {
    // The code step may no longer list this login. Remember its artwork for Fill TOTP.
    const response = await this.deps.app.request(
      "suggest",
      { url, include_icons: true, ...privateWindow(isPrivate) },
      signal,
    );
    if (response.blocked) return null;
    const matched = response.items.filter((item) => item.matched);
    const last = tabId === undefined ? null : this.lastFirst(tabId, url, matched).last;
    return (
      matched.find((item) => item.handle === last) ?? matched.find((item) => item.has_password) ?? matched[0] ?? null
    );
  }

  /**
   * The shortcut with nothing to fill: the inline menu of the focused login
   * field of [focused], with focus in it; else, or when it doesn't open, the
   * popup, best effort, see [PageDeps.openPopup]: only while tab [tabId] is
   * still the selected one, and in its window, as the popup shows the selected
   * tab's page. Nothing once [signal] aborts.
   */
  private async openPicker(tabId: number, focused: FrameRef | null, signal: AbortSignal): Promise<void> {
    if (signal.aborted) return;
    if (focused !== null && (await this.openFocusedMenu(focused))) return;
    const tab = await this.deps.tab(tabId).catch(() => null);
    if (signal.aborted || tab?.active !== true) return;
    await this.deps.openPopup({ tabId, windowId: tab.windowId, current: () => !signal.aborted }).catch(() => undefined);
  }

  /** Has the content script of [frame] open the menu of its focused field, see `menu_open_focused`; whether it did. */
  private async openFocusedMenu(frame: FrameRef): Promise<boolean> {
    try {
      return parseDocumentResult(await this.send(frame, { kind: "menu_open_focused" }), "field_gone").ok;
    } catch {
      return false;
    }
  }

  /** Asks every frame of a tab which one has focus. */
  private async probe(tabId: number, signal: AbortSignal): Promise<{ frame: FrameRef; role: FieldRole | null } | null> {
    let focused = null as { frame: FrameRef; role: FieldRole | null } | null;
    await this.probeFrames(
      tabId,
      // Frames without focus don't answer, which may fail the send.
      (probe) => this.deps.sendToTab(tabId, { kind: "focus_probe", probe }).catch(() => undefined),
      (frame, report) => {
        if (report.kind !== "focus_report") return false;
        focused = { frame, role: report.role };
        return true;
      },
      signal,
    );
    return focused;
  }

  /**
   * Asks the top frame of a tab for its origin, which its answer's sender
   * tells as [frameOf] does: an about:blank page has its opener's. `null`
   * when no answer comes in time: no content script, an opaque or data:
   * page, or an about: page whose origin the browser doesn't report.
   */
  private async topOrigin(tabId: number): Promise<string | null> {
    let origin = null as string | null;
    await this.probeFrames(
      tabId,
      // The answer comes as a message of its own, see [frameOf].
      (probe) => this.deps.sendToFrame(tabId, { kind: "top_probe", probe }, { frameId: 0 }).catch(() => undefined),
      (frame, report) => {
        // Only the tab's top frame; its origin is its sender's, see frameOf.
        if (report.kind !== "top_report" || frame.frameId !== 0) return false;
        origin = frame.origin;
        return true;
      },
    );
    return origin;
  }

  /**
   * Asks every frame of a tab for a login form. Resolves with the frames that
   * have one once the top frame answers with a writable form or the time is
   * up; `null` when no frame has a content script.
   */
  private async probeForms(tabId: number, signal: AbortSignal, menu = false): Promise<FormReport[] | null> {
    const reports: FormReport[] = [];
    const sent = await this.probeFrames(
      tabId,
      (probe) => this.deps.sendToTab(tabId, { kind: "form_probe", probe, ...(menu ? { menu: true } : {}) }),
      (frame, report) => {
        if (report.kind !== "form_report") return false;
        reports.push({
          frame,
          focusedAt: report.focused_at,
          writable: report.writable,
          username: report.username === true,
          password: report.password === true,
        });
        return frame.frameId === 0 && report.writable;
      },
      signal,
    );
    if (signal.aborted) throw new ProtocolError("cancelled");
    // As in a tab opened before the install.
    return sent ? reports : null;
  }

  /**
   * Sends a probe with [send], then hands the answers of the frames of tab
   * [tabId] to [report] until it returns true or the time is up. False, at
   * once, when [send] fails or the caller cancels.
   */
  private probeFrames(
    tabId: number,
    send: (probe: string) => Promise<unknown>,
    report: Probe["report"],
    signal?: AbortSignal,
  ): Promise<boolean> {
    if (signal?.aborted) return Promise.resolve(false);
    const probe = this.randomToken();
    return new Promise((resolve) => {
      const cancel = () => done(false);
      const done = (sent: boolean) => {
        signal?.removeEventListener("abort", cancel);
        clearTimeout(timer);
        this.probes.delete(probe);
        resolve(sent);
      };
      const timer = setTimeout(() => done(true), this.deps.probeTimeoutMs ?? 300);
      this.probes.set(probe, {
        tabId,
        report: (frame, answer) => {
          if (!report(frame, answer)) return false;
          done(true);
          return true;
        },
      });
      signal?.addEventListener("abort", cancel, { once: true });
      send(probe).catch(cancel);
    });
  }

  cancelTotpSteps(): void {
    this.signIns.cancelTotpSteps();
  }

  lastFirst<T extends Pick<SuggestItem, "handle" | "last_used">>(tabId: number, url: string, items: readonly T[]) {
    return this.signIns.lastFirst(tabId, url, items);
  }

  // endregion

  // region The popup

  /**
   * The popup's matches for a tab's page: the matched logins, then the
   * suggested ones, each with its login used last first; see [lastFirst].
   */
  private async suggest(tabId: number): Promise<PageSuggestions> {
    const info = await this.deps.tab(tabId);
    const url = webUrl(info.url);
    if (url === null) return { kind: "unsupported" };
    // The tab may close while the app answers, see [list].
    return this.deps.tabs.run(tabId, undefined, async (tab): Promise<PageSuggestions> => {
      const current = this.deps.app.vaultGuard();
      const iconRequest = this.siteIcon({ tabId, url: url.href }, false);
      const response = await this.deps.app.request("suggest", {
        url: url.href,
        include_icons: true,
        ...privateWindow(info.incognito),
      });
      if (response.blocked) return { kind: "blocked", host: url.hostname };
      const icon = await iconRequest;
      if (!current()) throw new CallFailure("disconnected");
      this.list(tabId, "suggest", response.items, tab);
      const { items, last } = this.lastFirst(tabId, url.href, response.items);
      return {
        kind: "items",
        origin: url.origin,
        host: url.hostname,
        truncated: response.truncated,
        items: matchedFirst(items),
        last,
        icon,
        create: this.canCreate(response),
        ...(this.deps.app.supports("email_aliases") ? { aliases: true as const } : {}),
      };
    });
  }

  /** The popup's search of the vault for a tab's page. A newer search cancels this one; a short query gets no items. */
  private async search(tabId: number, text: string): Promise<PageSearch> {
    this.searching?.abort();
    const abort = new AbortController();
    this.searching = abort;
    try {
      const query = searchQuery(text);
      const info = await this.deps.tab(tabId);
      const url = webUrl(info.url);
      if (url === null) return { kind: "unsupported" };
      if (query === null) return { kind: "items", origin: url.origin, truncated: false, items: [] };
      return await this.deps.tabs.run(tabId, undefined, async (tab): Promise<PageSearch> => {
        const current = this.deps.app.vaultGuard();
        const response = await this.deps.app.request(
          "search",
          { query, url: url.href, include_icons: true, ...privateWindow(info.incognito) },
          abort.signal,
        );
        if (response.blocked) return { kind: "blocked", host: url.hostname };
        if (!current()) throw new CallFailure("disconnected");
        this.list(tabId, "search", response.items, tab);
        return { kind: "items", origin: url.origin, truncated: response.truncated, items: response.items };
      });
    } finally {
      if (this.searching === abort) this.searching = null;
    }
  }

  /**
   * The popup lists [items] on a tab: they replace those of its last call of
   * the kind. Not once [tab] aborts: the tab closed while the app answered,
   * and nothing would forget them.
   */
  private list(tabId: number, call: keyof Listed, items: readonly ListedItem[], tab: AbortSignal) {
    if (tab.aborted) return;
    const listed = this.listed.get(tabId) ?? { suggest: new Map(), search: new Map() };
    this.listed.set(tabId, { ...listed, [call]: new Map(items.map((item) => [item.handle, item])) });
  }

  /**
   * Whether the popup may copy the password of [handle] on a tab: an item it
   * listed there whose collections don't hide the password. The app releases
   * that password to a fill all the same, so the copy is refused here.
   */
  mayCopyPassword(tabId: number, handle: string): boolean {
    const listed = this.listed.get(tabId);
    const item = listed?.suggest.get(handle) ?? listed?.search.get(handle);
    return item !== undefined && copiesPassword(item);
  }

  /**
   * The popup's fill, see [fillTab], for the page of [origin] it listed the
   * item for: a tab that went on to another origin since fails with `origin`.
   * The popup closes as the app prompts: the tab is what still waits.
   */
  private async fillPopup(tabId: number, handle: string, origin: unknown): Promise<null> {
    await this.signIns.select(tabId, "popup", async (selection) => {
      const { url } = await this.popupPage(tabId, origin);
      if (selection.abort.signal.aborted) return;
      await this.deps.tabs.run(tabId, url.href, (signal) => this.fillPage(selection, url.href, handle, signal));
    });
    return null;
  }

  /** The popup's "New login", for the page of [origin] it listed the logins for, as [fillPopup]. */
  private async createPopup(tabId: number, origin: unknown): Promise<null> {
    const { url, incognito } = await this.popupPage(tabId, origin);
    await this.deps.tabs.run(tabId, url.href, (signal) => this.createLogin(url.href, incognito, signal));
    return null;
  }

  /** The tab's page for an action of the popup, which listed the page of [origin]: another one fails with `origin`. */
  private async popupPage(tabId: number, origin: unknown): Promise<{ url: URL; incognito: boolean | undefined }> {
    const info = await this.deps.tab(tabId);
    const url = webUrl(info.url);
    if (url === null) throw new CallFailure("unsupported_page");
    if (url.origin !== origin) throw new CallFailure("origin");
    return { url, incognito: info.incognito };
  }

  // endregion

  // region Save

  private async offerSave(frame: FrameRef, candidate: SaveCandidate, signal: AbortSignal) {
    const url = webUrl(frame.url);
    if (url === null || !this.deps.app.supports("save")) return;
    if (!(await this.deps.options.options()).savePrompts || signal.aborted) return;
    // From the tab of the submitted page: the bar may show on the page that follows.
    const [blocked, icon] = await Promise.all([this.isSaveBlocked(frame, signal), this.siteIcon(frame, true)]);
    // Saving is blocked there, as after "Never for this site": the app would refuse this one.
    if (blocked || signal.aborted) return;
    // The username step of the same origin only.
    const recent = this.usernames.get(frame.tabId);
    const username =
      candidate.username ??
      (recent !== undefined && this.now() - recent.at <= USERNAME_TTL_MS && recent.origin === frame.origin
        ? recent.username
        : undefined);
    this.dropSave(frame.tabId);
    const offer = ++this.offers;
    const save: PendingSave = {
      offer,
      frame,
      host: url.hostname,
      candidate: username === undefined ? candidate : { ...candidate, username },
      icon,
      at: this.now(),
      expiry: this.scheduleSaveExpiry(frame.tabId, offer),
    };
    this.saves.set(frame.tabId, save);
    let shown = false;
    for (const bar of this.saveBars) {
      if (bar.frame.tabId !== frame.tabId) continue;
      this.showSaveBar(bar, save);
      shown = true;
    }
    // A bar that shows takes the newer offer: a new frame would replace it,
    // and cancel its Save or Never. When its page goes, as on a navigation,
    // the page that follows asks for the offer as it loads.
    if (shown) return;
    // The top frame shows the bar: now, or after the navigation that follows.
    await this.deps.sendToFrame(frame.tabId, { kind: "save_bar_show" }, { frameId: 0 }).catch(() => undefined);
  }

  /**
   * Drop an unanswered offer and close its idle bar. Capture only the IDs
   * so the timer can't keep a replaced offer's passwords in memory.
   */
  private scheduleSaveExpiry(tabId: number, offer: number) {
    return setTimeout(() => {
      if (!this.dropSave(tabId, offer)) return;
      // An action in flight can finish even after its offer expires.
      for (const bar of this.saveBars) if (bar.frame.tabId === tabId && !bar.busy) this.end(bar, { notify: true });
    }, SAVE_TTL_MS);
  }

  /** A late action or timer must leave a newer offer and its timer alone. */
  private dropSave(tabId: number, offer?: number): boolean {
    const save = this.saves.get(tabId);
    if (!save || (offer !== undefined && save.offer !== offer)) return false;
    clearTimeout(save.expiry);
    this.saves.delete(tabId);
    return true;
  }

  private pendingSave(tabId: number): PendingSave | null {
    const save = this.saves.get(tabId);
    if (save === undefined) return null;
    if (this.now() - save.at > SAVE_TTL_MS) {
      this.dropSave(tabId, save.offer);
      return null;
    }
    return save;
  }

  private bindSaveBar(port: PagePort, issued: IssuedToken): SaveBarSession | null {
    const save = this.pendingSave(issued.frame.tabId);
    if (save === null) {
      port.disconnect();
      return null;
    }
    // One bar per tab: a newer one replaces the old.
    for (const bar of this.saveBars) if (bar.frame.tabId === issued.frame.tabId) this.end(bar, { notify: true });
    const bar: SaveBarSession = {
      kind: "save_bar",
      port,
      frame: issued.frame,
      busy: false,
      abort: new AbortController(),
    };
    this.saveBars.add(bar);
    this.post(port, { kind: "bound" });
    this.showSaveBar(bar, save);
    return bar;
  }

  private showSaveBar(bar: SaveBarSession, save: PendingSave) {
    // A view replaces its artwork, even when re-showing the same offer.
    bar.preview?.abort.abort();
    bar.preview = undefined;
    this.post(bar.port, {
      kind: "view",
      offer: save.offer,
      host: save.host,
      username: save.candidate.username ?? null,
      icon: save.icon,
    });
    void this.previewSave(bar, save);
  }

  /** The original frame and username only. Never send a password to preview an update. */
  private async previewSave(bar: SaveBarSession, save: PendingSave | null) {
    const { app } = this.deps;
    const username = save?.candidate.username;
    const eligible = username && app.snapshot.kind === "unlocked" && app.supports("save_preview");
    if (bar.preview) {
      if (eligible && bar.preview.current() && bar.preview.offer === save?.offer) return;
      bar.preview.abort.abort();
      this.post(bar.port, { kind: "artwork", offer: bar.preview.offer, icon: null });
      bar.preview = undefined;
    }
    if (!save || !username || !eligible) return;
    const abort = new AbortController();
    const { offer, frame } = save;
    const current = this.deps.app.vaultGuard();
    bar.preview = { abort, offer, current };
    const result = await app
      .request("save_preview", { url: frame.url, username, ...privateWindow(frame.privateWindow) }, abort.signal)
      .catch(() => null);
    if (abort.signal.aborted || !current() || this.pendingSave(bar.frame.tabId)?.offer !== offer) return;
    if (result?.icon) this.post(bar.port, { kind: "artwork", offer, icon: result.icon });
  }

  private async onSaveBarRequest(bar: SaveBarSession, request: SaveBarRequest) {
    const tabId = bar.frame.tabId;
    const save = this.pendingSave(tabId);
    if (request.kind === "bind") return;
    if (request.kind === "resize") {
      // Layout only: an offer that expired meanwhile ends on the next action, as before.
      // The content script keeps the bar's frame within its bounds.
      await this.notify(bar.frame, { kind: "save_bar_resize", height: request.height });
      return;
    }
    // Save or Never runs, and the offer may expire meanwhile: the bar takes no
    // other action, not even an Escape's dismiss, which would cancel it.
    if (bar.busy) return;
    if (save === null) {
      this.end(bar, { notify: true });
      return;
    }
    if (request.offer !== save.offer) {
      // A newer offer replaced the one the user acted on: the action is
      // dropped, and the bar shows the newer offer again.
      this.showSaveBar(bar, save);
      return;
    }
    switch (request.kind) {
      case "save":
        // A bar that closes first, as on a navigation, cancels: the offer stays
        // for the next page.
        await this.act(bar, async (signal) => {
          await this.guard(bar.frame, "save_bar");
          const { username, password, previous_password: previous } = save.candidate;
          const fields: RequestOf<"save"> = {
            url: save.frame.url,
            ...(username !== undefined ? { username } : {}),
            password,
            ...(previous !== undefined ? { previous_password: previous } : {}),
            ...privateWindow(save.frame.privateWindow),
          };
          await this.requestUnlocked("save", fields, signal);
          this.dropSave(tabId, save.offer);
          // A newer offer, submitted meanwhile, stays on the bar, which shows it since it came.
          if (this.pendingSave(tabId) === null) this.end(bar, { notify: true });
        });
        break;
      case "dismiss":
        this.dropSave(tabId, save.offer);
        this.end(bar, { notify: true });
        return;
      case "never":
        // The app adds a blocked URI of saving only for the site, which every
        // later offer's check sees. A bar that closes first cancels, as for save.
        await this.act(bar, async (signal) => {
          await this.guard(bar.frame, "save_bar");
          await this.requestUnlocked(
            "never_save",
            { url: save.frame.url, ...privateWindow(save.frame.privateWindow) },
            signal,
          );
          this.dropSave(tabId, save.offer);
          this.end(bar, { notify: true });
        });
        break;
    }
    // Save or Never failed after its offer expired: the bar's buttons would only
    // close it. A newer offer stays on the bar, as above.
    if (this.saveBars.has(bar) && this.pendingSave(tabId) === null) this.end(bar, { notify: true });
  }

  /**
   * Whether "New login" shows for the page of a `suggest` [response]: the app
   * refuses a `save` where saving is blocked.
   */
  private canCreate(response: ResponseOf<"suggest">): boolean {
    return this.deps.app.supports("save") && !response.save_blocked;
  }

  /**
   * "New login" of the popup or the inline menu: a `save` with the page's URL
   * alone, for which the app opens its Save login window with a new login.
   */
  private async createLogin(url: string, isPrivate: boolean | undefined, signal: AbortSignal) {
    await this.requestUnlocked("save", { url, ...privateWindow(isPrivate) }, signal);
  }

  /** A request that needs the vault unlocked: when the vault locked meanwhile, it unlocks and asks again. */
  private async requestUnlocked<T extends RequestType>(
    type: T,
    fields: RequestOf<T>,
    signal: AbortSignal,
  ): Promise<ResponseOf<T>> {
    try {
      return await this.deps.app.request(type, fields, signal);
    } catch (error) {
      if (!(error instanceof ProtocolError) || error.code !== "vault_locked") throw error;
      await this.deps.app.unlock(signal);
      return this.deps.app.request(type, fields, signal);
    }
  }

  // endregion
}
