// The requests, responses and events of protocol/README.md §4–§6 and §9.
import { fromBase64, toBase64 } from "@keyguard/browser-shared/bytes";
import { isObject } from "../util/json";
import { isIdentityFields, type IdentityRole, type AddressMode } from "./identityFields";
import type { JsonObject } from "./framing";

/**
 * The protocol versions this extension speaks; `hello` offers [max]. From
 * version 2 on, a session reaches the vault only with the run token of
 * protocol/README.md §8; version 1 apps don't know it.
 */
export const PROTOCOL_VERSIONS = { min: 1, max: 2 } as const;

/** The first protocol version with run tokens. */
export const RUN_TOKEN_VERSION = 2;

/** The size of a run token, in bytes. */
const RUN_TOKEN_SIZE = 32;

/** A run token is [RUN_TOKEN_SIZE] bytes, encoded in padded Base64. */
export function isRunToken(value: unknown): value is string {
  return typeof value === "string" && value.length === 44 && fromBase64(value)?.length === RUN_TOKEN_SIZE;
}

/**
 * The app's answer to `hello`: `ok` within [versions]; `app_outdated` below
 * them; `invalid` above them, which the app never answers, as it picks the
 * lower of the two highest versions.
 */
export type VersionCheck = { kind: "ok"; version: number } | { kind: "app_outdated" } | { kind: "invalid" };

export function checkVersion(
  answered: number,
  versions: { min: number; max: number } = PROTOCOL_VERSIONS,
): VersionCheck {
  if (answered > versions.max) return { kind: "invalid" };
  if (answered < versions.min) return { kind: "app_outdated" };
  return { kind: "ok", version: answered };
}

export type VaultState = "locked" | "unlocked";
export type Capability =
  "passkeys" | "save" | "email_aliases" | "links" | "cards" | "identities" | "keys" | "totp_step" | "save_preview";

/** The optional features this extension implements, offered in every `hello`. */
export const CAPABILITIES: readonly Capability[] = [
  "passkeys",
  "save",
  "email_aliases",
  "links",
  "cards",
  "identities",
  "keys",
  "totp_step",
  "save_preview",
];

/** The error codes of §9. Unknown codes are failures without a retry. */
export const PROTOCOL_ERROR_CODES = [
  "vault_locked",
  "unpaired",
  /** The session is paired, but holds no run token of this run of the browser. */
  "unauthorized",
  "update_required",
  "user_denied",
  "approval_timeout",
  "not_allowed",
  "security",
  "not_supported",
  /** A passkey of `excludeCredentials` is already in the vault. */
  "invalid_state",
  "invalid_request",
  "too_large",
  "busy",
  /** The extension cancelled the request. */
  "cancelled",
] as const;

export type ProtocolErrorCode = (typeof PROTOCOL_ERROR_CODES)[number];

export interface HelloRequest {
  protocol: number;
  capabilities: readonly Capability[];
  supported_suites?: readonly number[];
}

export interface HelloResponse {
  protocol: number;
  capabilities: string[];
  supported_suites?: number[];
  selected_suite?: number;
  paired: boolean;
  vault: VaultState;
}

export interface PairCommitRequest {
  /** Base64 of 32 bytes. */
  commit: string;
  /** 1 to 64 characters. */
  name: string;
}

export interface PairCommitResponse {
  /** Base64 of the app's 32-byte nonce. */
  nonce: string;
}

export interface PairRevealRequest {
  /** Base64 of the extension's 32-byte nonce. */
  nonce: string;
}

/** `cancel`: stops the request in flight with the `id` of [target]. Answered with no fields. */
export interface CancelRequest {
  target: number;
}

/** The answer to `unlock` and `authorize`. */
export interface VaultResponse {
  vault: VaultState;
}

/** The answer to `pair_reveal`, and from version 2 on, the run token of this run of the browser. */
export interface PairRevealResponse extends VaultResponse {
  /** Base64 of 32 bytes. Version 1 apps don't send it. */
  token?: string;
}

/** `authorize_commit`: the commitment of the confirmation of a new run, protocol §8. */
export interface AuthorizeCommitRequest {
  /** Base64 of 32 bytes. */
  commit: string;
}

/** The answer to `authorize_reveal`: the run token of this run of the browser. */
export interface AuthorizedResponse extends VaultResponse {
  /** Base64 of 32 bytes. */
  token: string;
}

/** `authorize`: presents the run token kept from earlier in this run of the browser. */
export interface AuthorizeRequest {
  /** Base64 of 32 bytes. */
  token: string;
}

/**
 * The field of the requests that name a page: `private_window` is `true` for
 * a page in a private window, such as an incognito one, and absent otherwise.
 * The app then stores no browsing data of the request (protocol/README.md,
 * "Private windows").
 */
export interface PagePrivacy {
  private_window?: boolean;
}

/** The [PagePrivacy] of a page: in a private window or not. */
export function privateWindow(isPrivate: boolean | undefined): PagePrivacy {
  return isPrivate === true ? { private_window: true } : {};
}

export interface IdentityPage extends PagePrivacy {
  origin: string;
  fields: IdentityRole[];
  mode?: AddressMode;
}

export interface IdentitySuggestion {
  handle: string;
  title: string;
  available: IdentityRole[];
  details?: { account: string; folder?: string };
}

export type IdentityValues = Partial<Record<IdentityRole, string>>;

export interface CardSuggestion {
  icon?: BrowserItemIcon;
  handle: string;
  brand?: string;
  last4: string;
  /** Vault labels requested by the toolbar popup only. */
  details?: {
    title: string;
    account: string;
    folder?: string;
    revision_date: string;
  };
}

export const CARD_FIELDS = ["number", "name", "month", "year", "code", "brand"] as const;
export type CardField = (typeof CARD_FIELDS)[number];

export function isCardField(value: unknown): value is CardField {
  return CARD_FIELDS.some((field) => field === value);
}

// Identical wire shapes carry different data. A type-only tag prevents passing
// an ID map or destination map where released values are expected.
declare const cardMapKind: unique symbol;
export type CardFieldMap<Kind extends string> = Partial<Record<CardField, string>> & { readonly [cardMapKind]?: Kind };
export type CardValues = CardFieldMap<"values">;
export type CardTargets = CardFieldMap<"origins"> & { number: string };
export interface CardPage extends PagePrivacy {
  origin: string;
  targets: CardTargets;
}

/** The public keys a key field takes, see `suggest_keys`. */
export type KeyKind = "ssh" | "gpg";

export interface SuggestKeysRequest extends PagePrivacy {
  include_icons?: boolean;
  url: string;
  kind: KeyKind;
}

/** An SSH or GPG key item of `suggest_keys`: names and its fingerprint, never the key. */
export interface KeySuggestion {
  icon?: BrowserItemIcon;
  handle: string;
  name: string;
  account: string;
  fingerprint?: string;
  reprompt: boolean;
  favorite?: boolean;
}

export interface SuggestKeysResponse {
  blocked: boolean;
  truncated: boolean;
  items: KeySuggestion[];
}

export interface FillKeyResponse {
  /** The OpenSSH public key line, or the ASCII-armored public key block. */
  public_key: string;
  /** The item's name, for the form's title field. */
  name: string;
}

/** A local, predefined symbol and/or a small, static PNG in standard Base64. */
export interface BrowserItemIcon {
  predefined?: string;
  png?: string;
}

export type SuggestKind = "login" | "passkey";

export interface SuggestRequest extends PagePrivacy {
  include_icons?: boolean;
  url: string;
  kinds?: SuggestKind[];
  rp_id?: string;
}

export interface SuggestPasskey {
  handle: string;
  user_name: string;
  user_display_name?: string;
}

export interface SuggestItem {
  icon?: BrowserItemIcon;
  handle: string;
  name: string;
  username?: string;
  account: string;
  has_password: boolean;
  has_totp: boolean;
  reprompt: boolean;
  passkeys?: SuggestPasskey[];
  /** On the first item only, when it's the login used last on this device. */
  last_used?: boolean;
  /** The item's collections hide its password: the popup doesn't copy it. A fill still releases it. */
  password_hidden?: boolean;
  /** The item is a favorite: its row shows a star. */
  favorite?: boolean;
  /**
   * A URI of the item matches the page; `false` for a login suggested as its
   * name or username looks like the page's site, which fills with a prompt.
   * Optional on the wire: older apps don't send it, and [parseResponse] reads
   * that as `true`.
   */
  matched: boolean;
  /** The item's URIs, in order, at most 5. The app leaves out URIs over 1024 characters. */
  uris?: string[];
  /** How many URIs the item has, when more than [uris] lists. */
  uri_count?: number;
  /** Positions of regular expression match rules among the listed URIs. */
  regex_uris?: number[];
  /** The name of the item's folder. */
  folder?: string;
  /** When the item was last modified, as an ISO-8601 instant. */
  revision_date?: string;
}

/** [items], the matched ones first, then the suggested ones, each in their order. */
export function matchedFirst<T extends { matched: boolean }>(items: readonly T[]): T[] {
  const matched: T[] = [];
  const suggested: T[] = [];
  for (const item of items) (item.matched ? matched : suggested).push(item);
  return matched.concat(suggested);
}

/** Whether the popup may copy the password of [item]: it has one, and its collections don't hide it. */
export function copiesPassword(item: Pick<SuggestItem, "has_password" | "password_hidden">): boolean {
  return item.has_password && item.password_hidden !== true;
}

export interface SuggestResponse {
  blocked: boolean;
  /** Saving is blocked on the page; true whenever [blocked] is. */
  save_blocked: boolean;
  truncated: boolean;
  items: SuggestItem[];
}

/** A `search` query takes 2 to 100 code points, once trimmed. */
export const SEARCH_QUERY_MIN = 2;
export const SEARCH_QUERY_MAX = 100;

/** [text] trimmed as a `search` query, or `null` when it's too short to send. */
export function searchQuery(text: string): string | null {
  const query = text.trim();
  return Array.from(query).length >= SEARCH_QUERY_MIN ? query : null;
}

/** Links for explicit navigation. No page-bound handles or credentials. */
export interface LinkPage {
  items: { name: string; uris: string[]; icon?: BrowserItemIcon }[];
  truncated: boolean;
}

export interface SearchRequest extends PagePrivacy {
  include_icons?: boolean;
  query: string;
  /** The page, as for `suggest`. */
  url: string;
}

/** A login of `search`: `matched` is false when it isn't saved for the page's site. */
export type SearchItem = Omit<SuggestItem, "passkeys" | "last_used" | "folder" | "revision_date">;

export interface SearchResponse {
  blocked: boolean;
  truncated: boolean;
  items: SearchItem[];
}

/** The page of a `fill`, `totp` or `fill_key`. */
export interface FramePage extends PagePrivacy {
  url: string;
  /** The origin of the tab's top frame, when it isn't the origin of `url`. */
  top_origin?: string;
}

export interface HandleRequest extends FramePage {
  handle: string;
}

export interface FillRequest extends HandleRequest {
  /** `true` asks for the item's current one-time password too, see [FillResponse.totp]. */
  totp?: boolean;
}

export interface FillResponse {
  username?: string;
  password?: string;
  /** The item's current one-time password, for a [FillRequest.totp]. */
  totp?: string;
}

/** The values a document fills of a `fill` response: not the response's `id`, `ok` or `totp`. */
export function fillValues(response: FillResponse): Pick<FillResponse, "username" | "password"> {
  return {
    ...(response.username !== undefined ? { username: response.username } : {}),
    ...(response.password !== undefined ? { password: response.password } : {}),
  };
}

export interface TotpResponse {
  code: string;
}

export interface EmailAliasProvider {
  handle: string;
  name: string;
  service: string;
}

export interface GenerateRequest extends PagePrivacy {
  url?: string;
}

export interface GenerateResponse {
  password: string;
}

export interface SaveRequest extends PagePrivacy {
  url: string;
  username?: string;
  password?: string;
  previous_password?: string;
}

/** `never_save`: the app blocks saving on the page's site. Answered with no fields. */
export interface NeverSaveRequest extends PagePrivacy {
  url: string;
}

export type PasskeyMediation = "silent" | "optional" | "conditional" | "required";

export interface PasskeyGetRequest extends PagePrivacy {
  origin: string;
  options: JsonObject;
  mediation: PasskeyMediation;
  same_origin_with_ancestors: boolean;
  handle?: string;
}

export interface PasskeyCreateRequest extends PagePrivacy {
  origin: string;
  options: JsonObject;
  same_origin_with_ancestors: boolean;
}

export interface PasskeyResponse {
  /** `AuthenticationResponseJSON` or `RegistrationResponseJSON`. */
  credential: JsonObject;
}

/** Each request type with its fields and its response. */
export interface Requests {
  hello: [HelloRequest, HelloResponse];
  pair_commit: [PairCommitRequest, PairCommitResponse];
  pair_confirm: [PairRevealRequest, Record<string, never>];
  pair_reveal: [PairRevealRequest, PairRevealResponse];
  authorize_commit: [AuthorizeCommitRequest, PairCommitResponse];
  authorize_reveal: [PairRevealRequest, AuthorizedResponse];
  authorize: [AuthorizeRequest, VaultResponse];
  unlock: [Record<string, never>, VaultResponse];
  suggest_cards: [
    CardPage & { offset: number; include_details?: boolean; include_icons?: boolean },
    { items: CardSuggestion[]; truncated: boolean },
  ];
  fill_card: [CardPage & { handle: string }, CardValues & { number: string }];
  suggest_identities: [
    IdentityPage & { offset: number; include_details?: boolean },
    { items: IdentitySuggestion[]; truncated: boolean },
  ];
  fill_identity: [IdentityPage & { handle: string }, { values: IdentityValues }];
  suggest_keys: [SuggestKeysRequest, SuggestKeysResponse];
  fill_key: [HandleRequest, FillKeyResponse];
  suggest: [SuggestRequest, SuggestResponse];
  search: [SearchRequest, SearchResponse];
  list_links: [{ query?: string; offset?: number; include_icons?: boolean }, LinkPage];
  fill: [FillRequest, FillResponse];
  totp_step: [HandleRequest, TotpResponse];
  totp: [HandleRequest, TotpResponse];
  list_email_alias_providers: [PagePrivacy & { url: string }, { providers: EmailAliasProvider[] }];
  create_email_alias: [PagePrivacy & { url: string; handle: string }, { alias: string }];
  generate: [GenerateRequest, GenerateResponse];
  save_preview: [PagePrivacy & { url: string; username: string }, { icon?: BrowserItemIcon }];
  save: [SaveRequest, Record<string, never>];
  never_save: [NeverSaveRequest, Record<string, never>];
  passkey_get: [PasskeyGetRequest, PasskeyResponse];
  passkey_create: [PasskeyCreateRequest, PasskeyResponse];
}

export type RequestType = keyof Requests;
export type RequestOf<T extends RequestType> = Requests[T][0];
export type ResponseOf<T extends RequestType> = Requests[T][1];

export type ProtocolEvent = { event: "vault"; state: VaultState } | { event: "revoked" } | { event: "disabled" };

// region Validation
//
// The app is authenticated, but a response is still checked before use, so a
// broken app fails with a protocol error instead of a TypeError later.

/** A response that doesn't have the shape of §5. */
export class InvalidResponse extends Error {
  constructor(type: string) {
    super(`The response to ${type} is malformed`);
    this.name = "InvalidResponse";
  }
}

type Check = (value: unknown) => boolean;

const isString: Check = (value) => typeof value === "string";
const isBoolean: Check = (value) => typeof value === "boolean";
const isInteger: Check = (value) => Number.isSafeInteger(value);
const optional =
  (check: Check): Check =>
  (value) =>
    value === undefined || check(value);
const arrayOf =
  (check: Check): Check =>
  (value) =>
    Array.isArray(value) && value.every(check);
const shape =
  (fields: Record<string, Check>): Check =>
  (value) =>
    isObject(value) && Object.entries(fields).every(([name, check]) => check(value[name]));

const isPasskey = shape({ handle: isString, user_name: isString, user_display_name: optional(isString) });
const ITEM_FIELDS = {
  handle: isString,
  name: isString,
  username: optional(isString),
  account: isString,
  has_password: isBoolean,
  has_totp: isBoolean,
  reprompt: isBoolean,
  password_hidden: optional(isBoolean),
  favorite: optional(isBoolean),
  uris: optional(arrayOf(isString)),
  uri_count: optional(isInteger),
  regex_uris: optional(arrayOf(isInteger)),
};
const isItem = shape({
  ...ITEM_FIELDS,
  passkeys: optional(arrayOf(isPasskey)),
  last_used: optional(isBoolean),
  matched: optional(isBoolean),
  folder: optional(isString),
  revision_date: optional(isString),
});
const isSearchItem = shape({ ...ITEM_FIELDS, matched: isBoolean });

const RESPONSE_SHAPES: { [T in RequestType]: Check } = {
  hello: shape({
    protocol: isInteger,
    capabilities: arrayOf(isString),
    paired: isBoolean,
    vault: isString,
    supported_suites: optional(arrayOf(isInteger)),
    selected_suite: optional(isInteger),
  }),
  pair_commit: shape({ nonce: isString }),
  pair_confirm: shape({}),
  pair_reveal: shape({ vault: isString, token: optional(isRunToken) }),
  authorize_commit: shape({ nonce: isString }),
  authorize_reveal: shape({ vault: isString, token: isRunToken }),
  authorize: shape({ vault: isString }),
  unlock: shape({ vault: isString }),
  suggest_cards: shape({
    truncated: isBoolean,
    items: arrayOf(
      shape({
        handle: isString,
        details: optional(
          shape({
            title: isString,
            account: isString,
            folder: optional(isString),
            revision_date: isString,
          }),
        ),
        brand: optional(isString),
        last4: (v) => typeof v === "string" && /^\d{4}$/.test(v),
      }),
    ),
  }),
  fill_card: shape({
    brand: optional(isString),
    number: isString,
    name: optional(isString),
    month: optional(isString),
    year: optional(isString),
    code: optional(isString),
  }),
  suggest_identities: shape({
    truncated: isBoolean,
    items: arrayOf(
      shape({
        handle: isString,
        title: isString,
        available: isIdentityFields,
        details: optional(shape({ account: isString, folder: optional(isString) })),
      }),
    ),
  }),
  fill_identity: shape({
    values: (value) =>
      isObject(value) &&
      isIdentityFields(Object.keys(value)) &&
      Object.values(value).every((v) => typeof v === "string" && v.trim() !== ""),
  }),
  suggest_keys: shape({
    blocked: isBoolean,
    truncated: isBoolean,
    items: arrayOf(
      shape({
        handle: isString,
        name: isString,
        account: isString,
        fingerprint: optional(isString),
        reprompt: isBoolean,
        favorite: optional(isBoolean),
      }),
    ),
  }),
  fill_key: shape({ public_key: isString, name: isString }),
  suggest: shape({ blocked: isBoolean, save_blocked: isBoolean, truncated: isBoolean, items: arrayOf(isItem) }),
  list_links: shape({ truncated: isBoolean, items: arrayOf(shape({ name: isString, uris: arrayOf(isString) })) }),
  search: shape({ blocked: isBoolean, truncated: isBoolean, items: arrayOf(isSearchItem) }),
  fill: shape({ username: optional(isString), password: optional(isString), totp: optional(isString) }),
  totp_step: shape({ code: isString }),
  totp: shape({ code: isString }),
  list_email_alias_providers: shape({
    providers: arrayOf(shape({ handle: isString, name: isString, service: isString })),
  }),
  create_email_alias: shape({ alias: isString }),
  generate: shape({ password: isString }),
  save_preview: shape({}),
  save: shape({}),
  never_save: shape({}),
  passkey_get: shape({ credential: isObject }),
  passkey_create: shape({ credential: isObject }),
};

/** A vault state; an unknown one is `locked`, so the app may add states. */
function vaultState(value: string): VaultState {
  return value === "unlocked" ? "unlocked" : "locked";
}

/** Ignore malformed artwork independently of the item it decorates. Never forward arbitrary fields. */
function withItemIcon(item: JsonObject): JsonObject {
  if (item.icon === undefined) return item;
  const { icon, ...rest } = item;
  if (!isObject(icon)) return rest;
  const predefined =
    typeof icon.predefined === "string" && /^[A-Za-z]{1,40}$/.test(icon.predefined) ? icon.predefined : undefined;
  const png = typeof icon.png === "string" && validPng(icon.png) ? icon.png : undefined;
  return predefined || png ? { ...rest, icon: { ...(predefined && { predefined }), ...(png && { png }) } } : rest;
}

/** The app validates the image. Recheck bounds before handing it to a browser decoder (IconPng.kt). */
function validPng(text: string): boolean {
  if (text.length > 2732) return false;
  const bytes = fromBase64(text);
  if (!bytes || bytes.length < 45 || bytes.length > 2048 || toBase64(bytes) !== text) return false;
  const data = new DataView(bytes.buffer, bytes.byteOffset, bytes.length);
  if (
    data.getUint32(0) !== 0x89504e47 ||
    data.getUint32(4) !== 0x0d0a1a0a ||
    data.getUint32(8) !== 13 ||
    data.getUint32(12) !== 0x49484452
  )
    return false;
  const width = data.getUint32(16),
    height = data.getUint32(20);
  if (width < 1 || width > 64 || height < 1 || height > 64) return false;
  let pixels = false;
  for (let i = 33; i + 12 <= bytes.length; i += data.getUint32(i) + 12) {
    const tag = String.fromCharCode(...bytes.subarray(i + 4, i + 8));
    if (tag === "IEND") return pixels && data.getUint32(i) === 0 && i + 12 === bytes.length;
    if (tag === "IDAT") pixels = true;
    else if (!["PLTE", "tRNS", "sRGB", "gAMA", "pHYs", "cHRM"].includes(tag)) return false;
  }
  return false;
}

/** Checks the fields of a successful response and returns it typed. */
export function parseResponse<T extends RequestType>(
  type: T,
  message: JsonObject,
  request?: RequestOf<T>,
): ResponseOf<T> {
  if (!RESPONSE_SHAPES[type](message)) throw new InvalidResponse(type);
  let response = typeof message.vault === "string" ? { ...message, vault: vaultState(message.vault) } : message;
  if (type === "suggest_identities" || type === "fill_identity") {
    // A successful response can only narrow the requested set of roles.
    const page = request as IdentityPage | undefined;
    const { id, ok } = message;
    const requested = page && new Set<string>(page.fields);
    if (type === "fill_identity") {
      const values = response.values as IdentityValues;
      if (requested && Object.keys(values).some((field) => !requested.has(field))) throw new InvalidResponse(type);
      return { id, ok, values } as ResponseOf<T>;
    }
    const items = (response.items as IdentitySuggestion[]).map(({ handle, title, available, details }) => {
      if (requested && available.some((field) => !requested.has(field))) throw new InvalidResponse(type);
      const item: IdentitySuggestion = { handle, title, available };
      if (details && (!page || ("include_details" in page && page.include_details))) {
        item.details = {
          account: details.account,
          ...(details.folder !== undefined ? { folder: details.folder } : {}),
        };
      }
      return item;
    });
    return { id, ok, items, truncated: response.truncated } as ResponseOf<T>;
  }
  if (type === "save_preview") response = withItemIcon(response);
  if (["suggest", "search", "list_links", "suggest_cards", "suggest_keys"].includes(type)) {
    const items = (response.items as JsonObject[]).map(withItemIcon);
    // An older app's `suggest` item has no `matched`: it matches.
    response = {
      ...response,
      items: type === "suggest" ? items.map((item) => ({ ...item, matched: item.matched ?? true })) : items,
    };
  }
  return response as unknown as ResponseOf<T>;
}

/** Returns a known event, or `null` for one to ignore. */
export function parseEvent(message: JsonObject): ProtocolEvent | null {
  switch (message.event) {
    case "vault":
      return typeof message.state === "string" ? { event: "vault", state: vaultState(message.state) } : null;
    case "revoked":
      return { event: "revoked" };
    case "disabled":
      return { event: "disabled" };
    default:
      return null;
  }
}

// endregion
