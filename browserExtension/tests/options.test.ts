// The options in storage.local.
import { beforeEach, describe, expect, it } from "vitest";
import { fakeBrowser } from "wxt/testing/fake-browser";
import {
  DEFAULT_OPTIONS,
  OPTIONS_KEY,
  OptionsStore,
  parseOptions,
  watchOptions,
  type ExtensionOptions,
  type ObservableStorageArea,
} from "../src/lib/options/store";

/** `storage.local` of the fake browser. */
const localArea = () => fakeBrowser.storage.local as unknown as ObservableStorageArea;
/** The options record as stored. */
const storedRecord = async () => (await localArea().get(OPTIONS_KEY))[OPTIONS_KEY];

beforeEach(() => {
  fakeBrowser.reset();
});

describe("options", () => {
  it("applies defaults and ignores malformed values", () => {
    expect(DEFAULT_OPTIONS).toEqual({
      inlineMenu: true,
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
    });
    expect(parseOptions(undefined)).toEqual(DEFAULT_OPTIONS);
    expect(parseOptions({ inlineMenu: "no", savePrompts: false })).toEqual({ ...DEFAULT_OPTIONS, savePrompts: false });
  });

  it("enables automatic suggestions only for fresh installs and remembers the choice while the icon is off", async () => {
    const store = new OptionsStore(localArea());
    expect((await store.options()).autoShowInlineMenu).toBe(false);
    await store.initializeInstall();
    expect((await store.setOptions({ inlineMenu: false })).autoShowInlineMenu).toBe(true);
    await store.setOptions({ inlineMenu: true, autoShowInlineMenu: false });
    await store.initializeInstall();
    expect((await store.options()).autoShowInlineMenu).toBe(false);
  });

  it("enables identities on install and upgrade while preserving an explicit opt-out", async () => {
    const storage = localArea();
    const fresh = new OptionsStore(storage);
    await fresh.initializeInstall();
    expect((await fresh.options()).identities).toBe(true);

    await storage.set({ [OPTIONS_KEY]: { version: 1, cards: false } });
    const upgraded = new OptionsStore(storage);
    expect(await upgraded.options()).toMatchObject({ identities: true, cards: false });
    await upgraded.setOptions({ identities: false });
    expect((await new OptionsStore(storage).options()).identities).toBe(false);
  });

  it("enables the OTP step on install and upgrade while preserving an explicit opt-out", async () => {
    const storage = localArea();
    const fresh = new OptionsStore(storage);
    await fresh.initializeInstall();
    expect((await fresh.options()).fillTotpStep).toBe(true);

    await storage.set({ [OPTIONS_KEY]: { version: 1, fillPasswordStep: false } });
    const upgraded = new OptionsStore(storage);
    expect(await upgraded.options()).toMatchObject({
      fillTotpStep: true,
      fillPasswordStep: false,
      submitAfterFill: false,
    });
    await upgraded.setOptions({ fillTotpStep: false });
    expect((await new OptionsStore(storage).options()).fillTotpStep).toBe(false);
  });

  it("reads the password step and submit options", () => {
    // Stored before these options existed.
    expect(parseOptions({ inlineMenu: false, savePrompts: true, passkeys: true })).toEqual({
      ...DEFAULT_OPTIONS,
      inlineMenu: false,
    });
    expect(parseOptions({ fillPasswordStep: "false", submitAfterFill: 1 })).toEqual(DEFAULT_OPTIONS);
    expect(parseOptions({ fillPasswordStep: null, submitAfterFill: "true" })).toEqual(DEFAULT_OPTIONS);
    expect(parseOptions({ fillPasswordStep: false, submitAfterFill: true })).toEqual({
      ...DEFAULT_OPTIONS,
      fillPasswordStep: false,
      submitAfterFill: true,
    });
    expect(parseOptions({ fillPasswordStep: true, submitAfterFill: false })).toEqual(DEFAULT_OPTIONS);
  });

  it("keeps the favorites row off until explicitly enabled and remembers the choice", async () => {
    const storage = localArea();
    await storage.set({ [OPTIONS_KEY]: { version: 1, inlineMenu: false } });
    const store = new OptionsStore(storage);
    expect((await store.options()).showFavoritesRow).toBe(false);
    expect(parseOptions({ showFavoritesRow: "true" }).showFavoritesRow).toBe(false);
    await store.setOptions({ showFavoritesRow: true });
    expect(await new OptionsStore(storage).options()).toMatchObject({ showFavoritesRow: true, inlineMenu: false });
    await store.setOptions({ showFavoritesRow: false });
    expect((await new OptionsStore(storage).options()).showFavoritesRow).toBe(false);
  });

  it("reads the WebSocket option", () => {
    expect(parseOptions({ webSocket: true })).toEqual({ ...DEFAULT_OPTIONS, webSocket: true });
    expect(parseOptions({ webSocket: "true" })).toEqual(DEFAULT_OPTIONS);
    expect(parseOptions({ version: 2, webSocket: true })).toEqual(DEFAULT_OPTIONS);
  });

  it("stores changes, which content scripts follow", async () => {
    const storage = localArea();
    const store = new OptionsStore(storage);
    const seen: ExtensionOptions[] = [];
    const stop = watchOptions(storage, (options) => seen.push(options));
    await new Promise((resolve) => setTimeout(resolve, 0));
    expect(seen).toEqual([DEFAULT_OPTIONS]);

    await store.setOptions({ inlineMenu: false });
    await store.setOptions({ passkeys: false });
    await store.setOptions({ fillPasswordStep: false, submitAfterFill: true });
    const changed = {
      ...DEFAULT_OPTIONS,
      inlineMenu: false,
      fillPasswordStep: false,
      submitAfterFill: true,
      passkeys: false,
    };
    expect(await store.options()).toEqual(changed);
    expect(seen.at(-1)).toEqual(changed);
    expect(await storedRecord()).toEqual({
      version: 1,
      inlineMenu: false,
      fillPasswordStep: false,
      submitAfterFill: true,
      passkeys: false,
    });

    stop();
    await store.setOptions({ savePrompts: false });
    expect(seen.at(-1)!.savePrompts).toBe(true);
  });

  it("stores only the options the user set, so a changed default reaches the others", async () => {
    const storage = localArea();
    await new OptionsStore(storage).setOptions({ inlineMenu: false });
    expect(await storedRecord()).toEqual({ version: 1, inlineMenu: false });

    const defaults = DEFAULT_OPTIONS as ExtensionOptions;
    defaults.submitAfterFill = true;
    try {
      expect(await new OptionsStore(storage).options()).toEqual({
        ...DEFAULT_OPTIONS,
        inlineMenu: false,
        submitAfterFill: true,
      });
    } finally {
      defaults.submitAfterFill = false;
    }
  });

  it("drops unknown and malformed options when it stores a change", async () => {
    const storage = localArea();
    await storage.set({ [OPTIONS_KEY]: { inlineMenu: "no", passkeys: false, unknown: true } });
    await new OptionsStore(storage).setOptions({ savePrompts: false });
    expect(await storedRecord()).toEqual({ version: 1, passkeys: false, savePrompts: false });
  });

  it("reads a record of a newer version as no options set, and replaces it on a change", async () => {
    const storage = localArea();
    await storage.set({ [OPTIONS_KEY]: { version: 2, inlineMenu: false } });
    const store = new OptionsStore(storage);
    expect(await store.options()).toEqual(DEFAULT_OPTIONS);
    await store.setOptions({ passkeys: false });
    expect(await storedRecord()).toEqual({ version: 1, passkeys: false });
  });

  it("drops a first read that a change overtook", async () => {
    let resolve!: (stored: Record<string, unknown>) => void;
    const listeners: ((changes: Record<string, { newValue?: unknown }>) => void)[] = [];
    const slow = {
      get: () => new Promise<Record<string, unknown>>((it) => (resolve = it)),
      set: async () => undefined,
      onChanged: {
        addListener: (it: (typeof listeners)[number]) => listeners.push(it),
        removeListener: () => undefined,
      },
    };
    const seen: ExtensionOptions[] = [];
    watchOptions(slow, (options) => seen.push(options));
    for (const listener of listeners) listener({ [OPTIONS_KEY]: { newValue: { inlineMenu: false } } });
    resolve({ [OPTIONS_KEY]: { inlineMenu: true } });
    await new Promise((it) => setTimeout(it, 0));
    expect(seen).toEqual([{ ...DEFAULT_OPTIONS, inlineMenu: false }]);
  });
});
