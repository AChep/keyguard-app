// The user's options, in `storage.local`. The content scripts read them and
// follow changes; only the background, the options page and the popup write. Nothing
// secret goes here: content scripts can read it, so the pairing lives
// elsewhere (../pairing/store.ts).
import type { TransportKind } from "../transport/transport";
import { isObject } from "../util/json";
import { SerialQueue } from "../util/serial";

export const OPTIONS_KEY = "options";

export interface ExtensionOptions {
  /** The inline icon and menu on supported fields. */
  inlineMenu: boolean;
  /** Expand the inline menu on focus when there are matches. */
  autoShowInlineMenu: boolean;
  /**
   * Typing in a username field filters the inline menu's rows. The list then
   * keeps one height, whatever its rows: a page can't measure it to tell which
   * rows the filter kept. Unfiltered, the rows don't depend on what's typed.
   */
  filterInlineMenu: boolean;
  /** Saved payment cards in the inline menu and toolbar popup. */
  cards: boolean;
  /** Identity suggestions in the inline menu and toolbar popup. */
  identities: boolean;
  /** After a fill of only a username, fills the password on the sign-in's next page. */
  fillPasswordStep: boolean;
  /** After a password fill, fill the next authenticator challenge once. */
  fillTotpStep: boolean;
  /** Selects the form's sign-in or next button after a login fill. */
  submitAfterFill: boolean;
  /** The save bar after a sign-in or sign-up with a new password. */
  savePrompts: boolean;
  /** Keyguard answers passkey requests of pages (protocol `passkeys`). */
  passkeys: boolean;
  /** The favorites row above the current page's logins in the popup. */
  showFavoritesRow: boolean;
  /** Reaches the app over WebSocket instead of native messaging (protocol §1.2). */
  webSocket: boolean;
}

export const DEFAULT_OPTIONS: Readonly<ExtensionOptions> = {
  inlineMenu: true,
  // Older installations have no stored value. Only fresh installs opt in by default.
  autoShowInlineMenu: false,
  filterInlineMenu: true,
  cards: true,
  identities: true,
  fillPasswordStep: true,
  fillTotpStep: true,
  submitAfterFill: false,
  savePrompts: true,
  passkeys: true,
  showFavoritesRow: false,
  webSocket: false,
};

/** The transport the user chose in the options. */
export function transportOf(options: ExtensionOptions): TransportKind {
  return options.webSocket ? "websocket" : "native";
}

const OPTION_KEYS = Object.keys(DEFAULT_OPTIONS) as (keyof ExtensionOptions)[];

/**
 * The stored record: only the options the user set, so a changed default
 * reaches everyone who didn't set that option. A later format has a greater
 * `version`; a record without one is version 1.
 */
interface StoredOptions extends Partial<ExtensionOptions> {
  version: 1;
}

/** The part of `storage.local` the store uses. */
export interface OptionsArea {
  get(keys: string | string[]): Promise<Record<string, unknown>>;
  set(items: Record<string, unknown>): Promise<void>;
}

/** `storage.local` with change events. */
export interface ObservableStorageArea extends OptionsArea {
  onChanged: {
    addListener(callback: (changes: Record<string, { newValue?: unknown }>) => void): void;
    removeListener(callback: (changes: Record<string, { newValue?: unknown }>) => void): void;
  };
}

/**
 * The options the user set in a stored value: its known keys with boolean
 * values. None in a record of another version, which the next change replaces.
 */
function userOptions(value: unknown): Partial<ExtensionOptions> {
  if (!isObject(value) || (value.version !== undefined && value.version !== 1)) return {};
  return Object.fromEntries(
    OPTION_KEYS.filter((key) => typeof value[key] === "boolean").map((key) => [key, value[key]]),
  );
}

/** Options from a stored value, with defaults for what's missing or malformed. */
export function parseOptions(value: unknown): ExtensionOptions {
  return { ...DEFAULT_OPTIONS, ...userOptions(value) };
}

export class OptionsStore {
  // Serializes read-modify-write of the options.
  private readonly queue = new SerialQueue();
  /** The options as last read, until [invalidate]. */
  private cached: Promise<ExtensionOptions> | null = null;

  constructor(private readonly area: OptionsArea) {}

  /** The options, read once until they change, see [invalidate]. */
  options(): Promise<ExtensionOptions> {
    if (this.cached === null) {
      const read = this.stored().then(parseOptions);
      this.cached = read;
      read.catch(() => {
        if (this.cached === read) this.cached = null;
      });
    }
    return this.cached;
  }

  /** The stored options changed, as `storage.onChanged` tells: [options] reads them again. */
  invalidate(): void {
    this.cached = null;
  }

  /** Called only for a new install. Never overwrite a restored preference. */
  initializeInstall(): Promise<void> {
    return this.queue.run(async () => {
      const stored = await this.stored();
      if (stored === undefined) await this.write(stored, { autoShowInlineMenu: true });
    });
  }

  /** Stores [patch] with the options the user set before; returns the options. */
  setOptions(patch: Partial<ExtensionOptions>): Promise<ExtensionOptions> {
    return this.queue.run(async () => this.write(await this.stored(), patch));
  }

  /** Runs in [queue]. */
  private async write(previous: unknown, patch: Partial<ExtensionOptions>): Promise<ExtensionOptions> {
    const user = { ...userOptions(previous), ...patch };
    const stored: StoredOptions = { version: 1, ...user };
    await this.area.set({ [OPTIONS_KEY]: stored });
    const next = { ...DEFAULT_OPTIONS, ...user };
    this.cached = Promise.resolve(next);
    return next;
  }

  private async stored(): Promise<unknown> {
    return (await this.area.get(OPTIONS_KEY))[OPTIONS_KEY];
  }
}

/** Calls [listener] with the options now and on every change; returns a function that stops it. */
export function watchOptions(area: ObservableStorageArea, listener: (options: ExtensionOptions) => void): () => void {
  let stopped = false;
  // A change that comes first is newer than what the first read gets.
  let changed = false;
  const onChanged = (changes: Record<string, { newValue?: unknown }>) => {
    if (!(OPTIONS_KEY in changes)) return;
    changed = true;
    listener(parseOptions(changes[OPTIONS_KEY]!.newValue));
  };
  area.onChanged.addListener(onChanged);
  void area.get(OPTIONS_KEY).then((stored) => {
    if (!stopped && !changed) listener(parseOptions(stored[OPTIONS_KEY]));
  });
  return () => {
    stopped = true;
    area.onChanged.removeListener(onChanged);
  };
}
