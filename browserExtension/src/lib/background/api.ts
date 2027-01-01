// The messages between the popup and the background, over a `runtime.Port`
// named [POPUP_PORT]. The background posts the status when the popup connects
// and on every change; the popup sends calls and gets one result per call.
import type { TransportKind } from "../transport/transport";
import type { IdentityDamage } from "../pairing/store";
import type { EmailAliasProvider, Requests, SearchItem, SuggestItem } from "../protocol/messages";

export type IdentityChoices = Requests["suggest_identities"][1] & {
  mode?: "shipping" | "billing";
  focusRequired?: boolean;
};

export type CardChoices = Requests["suggest_cards"][1];

export const POPUP_PORT = "popup";
/** The popup's page, the only one that may connect as [POPUP_PORT]. */
export const POPUP_PAGE = "/popup.html";

export type PairingProgress =
  | { phase: "idle" }
  | { phase: "starting" }
  /**
   * Waiting for the user to confirm `code` in the app. Over WebSocket, the
   * user also confirms it in the browser (protocol §8): `matched` tells
   * whether they did. Always `false` over native messaging.
   */
  | { phase: "confirm"; code: string; matched: boolean }
  | { phase: "failed"; error: CallError };

/**
 * The confirmation of a new run of a paired browser, protocol §8: the user
 * compares `code` with the one the app shows, and approves it there.
 */
export type ConfirmationProgress =
  | { phase: "idle" }
  | { phase: "starting" }
  | { phase: "confirm"; code: string }
  | { phase: "failed"; error: CallError };

/** Safe to show in the popup. Exceptions and protocol details stay in the background. */
export type ProtocolFailure =
  "crypto" | "storage" | "private_browsing" | "handshake" | "handshake_timeout" | "suite" | "identity_interrupted";

export type ExtensionStatus =
  | { kind: "starting" }
  | { kind: "connector_missing"; detail?: string }
  | { kind: "app_unavailable"; detail?: string }
  /** Nothing answers at the WebSocket address: the app's WebSocket is off, or the app isn't running. */
  | { kind: "websocket_unavailable"; detail?: string }
  | { kind: "integration_disabled" }
  | { kind: "update_required" }
  /** The app no longer speaks this extension's protocol versions. */
  | { kind: "extension_update_required" }
  | { kind: "app_update_required" }
  | { kind: "unverified_host" }
  | { kind: "too_many_sessions" }
  /** The browser offers no WebAssembly, which the crypto needs; waits for Retry. */
  | { kind: "wasm_unavailable"; detail?: string }
  /** Explicit recovery for damaged keys or a single transport's pairing. */
  | { kind: "identity_recovery"; damage: IdentityDamage; otherTransport?: TransportKind }
  /** The desktop has a conflicting record. The extension keeps its keys and waits for Retry. */
  | { kind: "identity_conflict" }
  /**
   * The background backs off on session failure. A bad `hello` version or missing
   * suite agreement waits for Retry.
   */
  | { kind: "protocol_error"; reason?: ProtocolFailure; detail?: string }
  | { kind: "connecting" }
  /** `webSocket`: the session is over WebSocket, which the app pairs only after the user asks there. */
  | { kind: "not_paired"; pairing: PairingProgress; webSocket: boolean; signed?: true; upgrading?: true }
  /**
   * Paired, but this run of the browser holds no run token: the user
   * confirms it in the popup. Nothing of the vault is reachable meanwhile.
   */
  | { kind: "unconfirmed"; confirmation: ConfirmationProgress }
  /** A `provisional` key came from discovery. Retry can discard it without changing any stored pin. */
  | { kind: "pinned_key_mismatch"; provisional?: true }
  | { kind: "locked"; unlocking: boolean; error?: CallError }
  | { kind: "unlocked" };

/**
 * Why a call failed: an error code of protocol/README.md §9, or
 * `disconnected` (no session), `unsupported_page` (the tab can't be filled),
 * a fill refusal of ../page/messages.ts (`no_form`, `field_covered`, …),
 * `popup_unavailable` (open the toolbar popup manually), `invalid_response`, `unknown`.
 */
export type CallError = string;

export interface RecentAlias {
  alias: string;
  expires: number;
}

export interface AliasOptions {
  providers: EmailAliasProvider[];
  recent: RecentAlias | null;
  privateWindow: boolean;
}

export type PageSuggestions =
  | { kind: "unsupported" }
  | { kind: "blocked"; host: string }
  /**
   * `origin`: of the page the matches are for, which the popup's fill and
   * copies name. `items`: the matched logins, then the suggested ones, see
   * [matchedFirst]. `last`: the handle of the login filled last on the tab,
   * listed first of its section, for the next step of a sign-in. `icon`: the
   * URL of the icon of the page's site, for these logins, see ./siteIcon.ts;
   * `null` for none. `create`: whether the popup offers "New login", see the
   * call `create`.
   */
  | {
      kind: "items";
      origin: string;
      host: string;
      truncated: boolean;
      items: SuggestItem[];
      last: string | null;
      icon: string | null;
      create: boolean;
      aliases?: true;
    };

/**
 * No icon: the results with `matched` are for the page's site, which has the
 * icon of [PageSuggestions]; the rest may be for any site. `origin`: as for
 * [PageSuggestions].
 */
export type PageSearch =
  | { kind: "unsupported" }
  | { kind: "blocked"; host: string }
  | { kind: "items"; origin: string; truncated: boolean; items: SearchItem[] };

/** Each call with its arguments and its result. */
export interface Calls {
  /** Reconnects now, after an error or a missing connector. */
  retry: [Record<string, never>, null];
  pair: [Record<string, never>, null];
  /** Over WebSocket, the user saw the same code in the app. */
  pair_confirm: [Record<string, never>, null];
  /** Over WebSocket, the app's code differs: the pairing fails. */
  pair_reject: [Record<string, never>, null];
  /** Confirms this run of the paired browser with a code that the app shows too. */
  confirm: [Record<string, never>, null];
  /** After a pinned-key mismatch: forgets the pairing and pairs again. */
  repair: [Record<string, never>, null];
  unlock: [Record<string, never>, null];
  /** Null for a desktop version without the links capability. */
  list_links: [Requests["list_links"][0], Requests["list_links"][1] | null];
  suggest_identities: [{ tabId: number; origin: string; more?: boolean }, IdentityChoices | null];
  fill_identity: [{ tabId: number; origin: string; handle: string }, null];
  suggest_cards: [{ tabId: number; origin: string; more?: boolean }, CardChoices | null];
  fill_card: [{ tabId: number; origin: string; handle: string }, null];
  suggest: [{ tabId: number }, PageSuggestions];
  /** Searches the vault for the tab's page. A newer search cancels this one; a short query gets no items. */
  search: [{ tabId: number; query: string }, PageSearch];
  /**
   * Fills the tab through its content script: the top frame, or a frame of its
   * site with the form. `origin`: of the page the popup listed the item for;
   * the call fails with `origin` once the tab shows another.
   */
  fill: [{ tabId: number; handle: string; origin: string }, null];
  /**
   * The app opens its Save login window with a new login for the tab's page.
   * `origin` as for `fill`.
   */
  create: [{ tabId: number; origin: string }, null];
  /**
   * The background copies: the app's approval prompt takes focus and closes
   * the popup, which would lose its own write. `origin` as for `fill`.
   */
  copy_password: [{ tabId: number; handle: string; origin: string }, null];
  copy_totp: [{ tabId: number; handle: string; origin: string }, null];
  alias_options: [{ tabId: number; origin: string }, AliasOptions];
  create_alias: [{ tabId: number; origin: string; handle: string }, RecentAlias & { copied: boolean }];
  generate: [{ tabId?: number }, { password: string }];
}

export type CallMethod = keyof Calls;
export type CallArgs<M extends CallMethod> = Calls[M][0];
export type CallResult<M extends CallMethod> = Calls[M][1];
/** What answers each call. */
export type CallHandlers = { readonly [M in CallMethod]: (args: CallArgs<M>) => Promise<CallResult<M>> };
/** The calls about a tab's page, which PageController answers; BackgroundController answers the rest. */
export type PageCallMethod =
  | "suggest_identities"
  | "fill_identity"
  | "suggest_cards"
  | "fill_card"
  | "alias_options"
  | "create_alias"
  | "suggest"
  | "search"
  | "fill"
  | "create";

export type PopupMessage = { kind: "call"; id: number; method: CallMethod; args: unknown };

export type PopupStatus = ExtensionStatus & { report?: string };

export type BackgroundMessage =
  | { kind: "status"; status: PopupStatus }
  | { kind: "result"; id: number; ok: true; value: unknown }
  | { kind: "result"; id: number; ok: false; error: CallError };
