import { browser, type Browser, type PublicPath } from "wxt/browser";
import { defineBackground } from "wxt/utils/define-background";
import {
  POPUP_PAGE,
  POPUP_PORT,
  type BackgroundMessage,
  type CallArgs,
  type CallHandlers,
  type CallMethod,
  type CallResult,
  type ExtensionStatus,
  type PopupMessage,
} from "../src/lib/background/api";
import {
  ClipboardWriter,
  clipboardRoute,
  OFFSCREEN_PAGE,
  type ClipboardDeps,
  type OffscreenApi,
} from "../src/lib/background/clipboard";
import { callErrorOf } from "../src/lib/background/calls";
import { connectionReport } from "../src/lib/background/connectionReport";
import { BackgroundController } from "../src/lib/background/controller";
import { isOwnPage, safariFrameTarget, TabWatch } from "../src/lib/background/frames";
import { HostAccessRequests } from "../src/lib/background/hostAccess";
import { PageController, type PagePort } from "../src/lib/background/pages";
import { PhoneController } from "../src/lib/background/phoneController";
import { PasskeyController } from "../src/lib/background/passkeys";
import { siteIconSource, siteIconUrl, type SiteIconEnv } from "../src/lib/background/siteIcon";
import { ThemeSync, type FirefoxThemeApi } from "../src/lib/background/theme";
import { ExtensionUpdater, reinjectContentScripts } from "../src/lib/background/update";
import { extensionWasmOptions } from "../src/lib/crypto/wasm";
import { loadNoise } from "@keyguard/browser-shared/wasm";
import { openActionPopup, type SendNativeMessage } from "../src/lib/native/appex";
import type { NativePort } from "../src/lib/native/connection";
import { hasSiteAccess, WEB_PAGES } from "../src/lib/options/siteAccess";
import { OPTIONS_KEY, OptionsStore, parseOptions, transportOf } from "../src/lib/options/store";
import type { ContentCommand } from "../src/lib/page/messages";
import { isCancelled } from "../src/lib/protocol/session";
import type { SessionArea } from "../src/lib/pairing/runToken";
import { IndexedDbArea } from "../src/lib/storage/indexedDb";
import type { WebSocketLike } from "../src/lib/transport/webSocket";
import { toolbarTitle, toolbarIcon } from "../src/lib/ui/statusText";
import { toolbarIconPaths, type ToolbarIcon } from "../src/lib/ui/toolbarIcons";
import { browserName, prologueOrigin } from "../src/lib/util/browserInfo";
import { isObject } from "../src/lib/util/json";
import { WEBAUTHN_PORT } from "../src/lib/webauthn/bridge";

/** The command of the fill shortcut, see wxt.config.ts. */
const FILL_COMMAND = "fill-login";
/** The content script, as WXT outputs it. */
const CONTENT_SCRIPT = "/content-scripts/content.js";

/** Safari, which has WebSocket only and an app extension for what its background can't do. */
const SAFARI = import.meta.env.SAFARI;

/** `runtime.sendNativeMessage` to Safari's app extension, see src/lib/native/appex.ts. */
const sendNativeMessage: SendNativeMessage = (application, message) =>
  browser.runtime.sendNativeMessage(application, message);

/** An event that takes a filter, as Firefox's `tabs.onUpdated` does. */
interface FilteredEvent<T> {
  addListener(callback: T, filter: { properties: string[] }): void;
}

/** A popup's call of a method that [calls] answers. */
function isCall(message: unknown, calls: CallHandlers): message is PopupMessage {
  if (!isObject(message)) return false;
  const { kind, id, method, args } = message;
  return (
    kind === "call" &&
    Number.isSafeInteger(id) &&
    typeof method === "string" &&
    Object.hasOwn(calls, method) &&
    isObject(args)
  );
}

/** Answers a popup's call. */
function answer<M extends CallMethod>(calls: CallHandlers, method: M, args: CallArgs<M>): Promise<CallResult<M>> {
  return calls[method](args);
}

function post(port: Browser.runtime.Port, message: BackgroundMessage) {
  try {
    port.postMessage(message);
  } catch {
    // The popup closed.
  }
}

/** Shows each status on the toolbar button. */
function createShowStatus(): (status: ExtensionStatus, keyExchange?: string) => void {
  // The icon this worker set last. A new worker sets its first icon again,
  // even if the browser still shows it.
  let shown: ToolbarIcon | null = null;
  return (status, keyExchange) => {
    // The icon carries the state; the title is the localized status.
    const icon = toolbarIcon(status);
    if (icon !== null && icon !== shown) {
      shown = icon;
      void browser.action.setIcon({ path: toolbarIconPaths(icon) });
    }
    void browser.action.setTitle({ title: toolbarTitle(status, keyExchange) });
  };
}

function createClipboard(): ClipboardWriter {
  const offscreen = (browser as unknown as { offscreen?: OffscreenApi }).offscreen;
  const route = clipboardRoute({
    firefox: import.meta.env.FIREFOX,
    safari: SAFARI,
    offscreen: offscreen !== undefined,
    document: typeof document !== "undefined" && typeof navigator.clipboard?.writeText === "function",
  });
  const deps: ClipboardDeps =
    route === "offscreen" && offscreen !== undefined
      ? {
          route,
          offscreen,
          offscreenUrl: browser.runtime.getURL(OFFSCREEN_PAGE as PublicPath),
          sendMessage: (message) => browser.runtime.sendMessage(message),
        }
      : route === "document"
        ? { route, writeText: (text) => navigator.clipboard.writeText(text) }
        : route === "native"
          ? { route, sendNativeMessage }
          : { route: null };
  return new ClipboardWriter(deps);
}

/**
 * Firefox: stores the colors of the browser's theme for the extension's pages,
 * now and as the theme changes. The listener goes in as the event page starts,
 * as its listeners must; each start also reads the theme again, for changes
 * made while the page was suspended.
 */
function syncTheme() {
  new ThemeSync({
    theme: (browser as unknown as { theme?: FirefoxThemeApi }).theme,
    // Imported here, so the color library stays out of other browsers' builds.
    themeTokens: async (theme) => (await import("../src/lib/ui/browserTheme")).themeTokens(theme),
    area: browser.storage.local,
    // The event page's DOM, see src/lib/background/clipboard.ts.
    mirror: () => localStorage,
  }).start();
}

export default defineBackground(() => {
  if (import.meta.env.FIREFOX) syncTheme();
  const showStatus = createShowStatus();
  const popups = new Set<Browser.runtime.Port>();
  const clipboard = createClipboard();
  const options = new OptionsStore(browser.storage.local);
  const extensionId = browser.runtime.id;
  const getTab = (tabId: number) => browser.tabs.get(tabId);
  // Chromium serves icons with the `favicon` permission, see wxt.config.ts.
  const siteIcons: SiteIconEnv = {
    source: siteIconSource({
      firefox: import.meta.env.FIREFOX,
      permissions: browser.runtime.getManifest().permissions ?? [],
    }),
    getURL: (path) => browser.runtime.getURL(path as PublicPath),
  };

  // Cancels the requests of fills that have no port to the page when their
  // tab closes or leaves the page. Tab updates wake the worker only while it
  // watches one.
  const onUpdated = (tabId: number, change: Browser.tabs.OnUpdatedInfo) => {
    if (change.url !== undefined) tabs.navigated(tabId, change.url);
  };
  const tabs = new TabWatch((watching) => {
    const updates = browser.tabs.onUpdated;
    if (!watching) {
      updates.removeListener(onUpdated);
    } else if (import.meta.env.FIREFOX) {
      // Firefox sends only the updates asked for.
      (updates as unknown as FilteredEvent<typeof onUpdated>).addListener(onUpdated, { properties: ["url", "status"] });
    } else {
      updates.addListener(onUpdated);
    }
  });

  const sessionRuntime = {
    // Firefox suspends the event page after 30 seconds with only WebSocket
    // traffic; an extension API call on each ping keeps it running.
    keepAlive: () => void browser.runtime.getPlatformInfo().catch(() => undefined),
    // The Wasm loads from the extension's files: wxt.config.ts copies the file there, outside the typed public paths.
    loadNoise: () =>
      loadNoise(() => extensionWasmOptions((path) => browser.runtime.getURL(path as PublicPath), SAFARI)),
  };

  const postStatus = (port: Browser.runtime.Port, status: ExtensionStatus) => {
    const report = connectionReport(status, controller.transport, browserName(), browser.runtime.getManifest().version);
    post(port, { kind: "status", status: { ...status, report } });
  };
  const controller: BackgroundController = new BackgroundController({
    connectNative: (application) => browser.runtime.connectNative(application) as unknown as NativePort,
    lastError: () => browser.runtime.lastError?.message,
    // The cast: `send` takes no SharedArrayBuffer views, which no frame is.
    openWebSocket: (url) => new WebSocket(url) as WebSocketLike,
    ...sessionRuntime,
    // Safari's app extension can't reach the agent's socket.
    webSocketOnly: SAFARI,
    // Content scripts can read `storage.local`, but not the extension origin's IndexedDB.
    storage: new IndexedDbArea(indexedDB),
    // The run token lives as long as this run of the browser (protocol §8).
    sessionStorage: runTokenArea(),
    // Native messaging: what the browser passes to the host. WebSocket: the
    // upgrade's `Origin`, as the browser sends it, or Safari's constant (protocol §2).
    origin: (transport) => prologueOrigin(transport, browser.runtime, self.location.origin, SAFARI),
    browserName: browserName(),
    tab: getTab,
    copyText: (text, current) => clipboard.write(text, current),
    mayCopyPassword: (tabId, handle) => pages.mayCopyPassword(tabId, handle),
    onStatus: (status) => {
      showStatus(status, controller.keyExchange);
      for (const port of popups) postStatus(port, status);
      passkeys.statusChanged();
      pages.statusChanged();
      hostAccess?.statusChanged();
      updater.statusChanged(status);
    },
  });

  // Chromium 133+: the toolbar asks for access to a site with logins, see
  // src/lib/background/hostAccess.ts. Firefox has no such request.
  const onNavigated = (tabId: number, change: Browser.tabs.OnUpdatedInfo, tab: Browser.tabs.Tab) => {
    if (change.url !== undefined) void hostAccess?.navigated(tabId, change.url, tab.incognito);
  };
  const hostAccess =
    !import.meta.env.FIREFOX && typeof browser.permissions.addHostAccessRequest === "function"
      ? new HostAccessRequests({
          api: {
            add: (tabId) => browser.permissions.addHostAccessRequest({ tabId }),
            remove: (tabId) => browser.permissions.removeHostAccessRequest({ tabId }),
          },
          hasAccess: (url) => hasSiteAccess(browser, url),
          allSites: () => hasSiteAccess(browser),
          app: controller,
          tabs: () => browser.tabs.query({ url: [...WEB_PAGES], discarded: false }),
          tab: getTab,
          watch: (active) => {
            if (active) browser.tabs.onUpdated.addListener(onNavigated);
            else browser.tabs.onUpdated.removeListener(onNavigated);
          },
        })
      : null;
  void hostAccess?.accessChanged();

  const passkeys = new PasskeyController({
    extensionId,
    app: controller,
    options,
    conditionalChanged: (frame) => pages.conditionalChanged(frame),
  });

  const pages: PageController = new PageController({
    get phone() {
      return phone;
    },
    extensionId,
    locale: browser.i18n.getUILanguage(),
    app: controller,
    options,
    passkeys,
    sendToFrame: (tabId, message: ContentCommand, target) =>
      browser.tabs.sendMessage(tabId, message, SAFARI ? safariFrameTarget(target) : target),
    sendToTab: (tabId, message: ContentCommand) => browser.tabs.sendMessage(tabId, message),
    injectContentScript: async (tabId) => {
      await browser.scripting.executeScript({ target: { tabId, frameIds: [0] }, files: [CONTENT_SCRIPT as never] });
    },
    tab: getTab,
    siteIcon: async (tabId, url, inPage) => {
      const tab = await browser.tabs.get(tabId);
      return siteIconUrl({ url, tabUrl: tab.url, favIconUrl: tab.favIconUrl, inPage }, siteIcons);
    },
    tabs,
    // Firefox before 149 needs the user's input. The fill shortcut can call
    // this directly. The inline menu can only ask over its port, so it
    // shows toolbar instructions if the browser refuses.
    openPopup: (target) => openActionPopup(browser, SAFARI, target),
    // The card beside the inline menu, and a login fill's one-time password, copy as the popup does: through the background.
    copyText: (text, current) => clipboard.write(text, current),
    // Firefox has no `documentId` in `tabs.sendMessage`, and rejects it.
    documentIds: !import.meta.env.FIREFOX,
  });

  const phone = new PhoneController(pages, sessionRuntime);
  const updater = new ExtensionUpdater({
    idle: () => popups.size === 0 && !controller.busy && !pages.busy && !passkeys.busy && !phone.busy,
    reload: () => browser.runtime.reload(),
    // Firefox and Safari have none.
    requestUpdateCheck:
      import.meta.env.FIREFOX || typeof browser.runtime.requestUpdateCheck !== "function"
        ? undefined
        : () => browser.runtime.requestUpdateCheck(),
  });

  /**
   * Starts the content scripts in open tabs, only those of [origins] when set,
   * past those of [exclude].
   */
  const reinject = (origins?: readonly string[], exclude?: readonly string[]) =>
    reinjectContentScripts({
      contentScripts: browser.runtime.getManifest().content_scripts ?? [],
      origins,
      exclude,
      tabs: (query) => browser.tabs.query(query),
      inject: (tabId, files, allFrames) =>
        browser.scripting.executeScript({ target: { tabId, allFrames }, files: files as never[] }),
    });

  const calls: CallHandlers = { ...controller.calls, ...pages.calls };

  browser.runtime.onConnect.addListener((port) => {
    if (phone.connect(port)) return;
    if (port.name === WEBAUTHN_PORT) {
      // A passkey request of a content script: PasskeyController checks the sender.
      passkeys.connect(port as unknown as PagePort);
      return;
    }
    if (port.name !== POPUP_PORT) {
      // The inline menu and the save bar: PageController checks the sender.
      pages.connect(port as unknown as PagePort);
      return;
    }
    // Only the popup: not content scripts, and not the inline menu or the save
    // bar, which on Firefox are extension pages a web page can load.
    if (!isOwnPage(port.sender, browser.runtime.id, POPUP_PAGE)) {
      port.disconnect();
      return;
    }
    popups.add(port);
    port.onDisconnect.addListener(() => popups.delete(port));
    port.onMessage.addListener((message: unknown) => {
      if (!isCall(message, calls)) return;
      updater.track(answer(calls, message.method, message.args as never)).then(
        (value) => post(port, { kind: "result", id: message.id, ok: true, value }),
        (error: unknown) => post(port, { kind: "result", id: message.id, ok: false, error: callErrorOf(error) }),
      );
    });
    postStatus(port, controller.snapshot);
  });

  // Content scripts. Extension pages get no answer here.
  browser.runtime.onMessage.addListener((message, sender, sendResponse) => {
    if (sender.tab === undefined) return false;
    updater.track(pages.onContentMessage(message, sender)).then(sendResponse, (error: unknown) => {
      console.warn("Keyguard: a content script request failed", error);
      sendResponse(null);
    });
    return true;
  });

  browser.commands.onCommand.addListener((command, tab) => {
    if (command !== FILL_COMMAND || tab?.id === undefined) return;
    // At once, in the handler of the user's key: it may open the popup, see PageController.fillCommand.
    pages.fillCommand(tab.id).catch((error: unknown) => {
      // The tab closed or left the page while the app asked.
      if (!isCancelled(error)) console.warn("Keyguard: the fill shortcut failed", error);
    });
  });

  browser.tabs.onRemoved.addListener((tabId) => {
    tabs.removed(tabId);
    pages.tabRemoved(tabId);
    hostAccess?.tabRemoved(tabId);
  });
  if (hostAccess) {
    browser.tabs.onReplaced?.addListener((_, removedTabId) => hostAccess.tabRemoved(removedTabId));
  }

  // Turning passkeys off hands the waiting conditional requests to the browser.
  // The event's value applies at once: a pick that comes next must see it.
  // The transport switches too; before the controller starts, the change is
  // newer than the startup read.
  browser.storage.onChanged.addListener((changes, area) => {
    if (area !== "local" || !(OPTIONS_KEY in changes)) return;
    options.invalidate();
    const changed = parseOptions(changes[OPTIONS_KEY]?.newValue);
    if (!changed.fillTotpStep) pages.cancelTotpSteps();
    passkeys.optionsChanged(changed);
    controller.setTransport(transportOf(changed));
  });

  // Coming back to the browser reconnects a dropped port at once.
  browser.windows.onFocusChanged.addListener((windowId) => {
    if (windowId !== browser.windows.WINDOW_ID_NONE) controller.focused();
  });

  // A downloaded update installs once the extension is idle, see src/lib/background/update.ts.
  // Optional: Safari has no `onUpdateAvailable`, the app's update brings the extension's.
  browser.runtime.onUpdateAvailable?.addListener(() => updater.updateAvailable());
  browser.runtime.onSuspend?.addListener(() => updater.suspending());

  browser.runtime.onInstalled.addListener(({ reason }) => {
    if (reason === "install") void options.initializeInstall().catch(() => undefined);
    // The extension creates its static key on install (protocol §2).
    controller.ensureStaticKey().catch((error: unknown) => console.error("Keyguard: no static key", error));
    // Open tabs get this version's content scripts in place of the copies the
    // update orphaned. Firefox starts the manifest's content scripts in open
    // tabs itself as the extension starts.
    if (reason === "update" && !import.meta.env.FIREFOX) void reinject();
  });
  // A grant of site access doesn't start the content scripts in tabs already
  // open, so the inline menu would wait for a reload. Where the browser starts
  // them too, the older copy tears down as the new one starts. Tabs of the
  // access held before the grant keep theirs, so "Allow on all websites"
  // closes no menu open on a site allowed earlier. With access to every
  // website, the toolbar has no access to ask for; as a site's access goes,
  // its open tabs may ask again.
  // The origins held, changed in the order of the events. A worker woken by a
  // grant reads them after it, so the grant's own origins never count as held
  // before.
  let held = browser.permissions.getAll().then(
    ({ origins = [] }) => new Set(origins),
    () => new Set<string>(),
  );
  // Optional calls: Safari may lack the events.
  browser.permissions.onAdded?.addListener(({ origins = [] }) => {
    held = held.then((before) => {
      if (origins.length) {
        // `tabs.query` takes web patterns only.
        const exclude = [...before].filter((it) => !origins.includes(it) && /^(\*|https?):\/\//.test(it));
        void reinject(origins, exclude);
      }
      return new Set([...before, ...origins]);
    });
    void hostAccess?.accessChanged();
  });
  browser.permissions.onRemoved?.addListener(({ origins = [] }) => {
    held = held.then((before) => new Set([...before].filter((it) => !origins.includes(it))));
    void hostAccess?.accessChanged({ recheck: true });
  });
  // A startup listener starts the worker with the browser, so the toolbar
  // button shows the status before the popup opens.
  browser.runtime.onStartup.addListener(() => undefined);

  showStatus(controller.snapshot, controller.keyExchange);
  // Over the transport of the options; native messaging if they can't be read.
  void options
    .options()
    .then(transportOf, () => "native" as const)
    .then((transport) => controller.start(transport));
});

/**
 * `storage.session`, which the browser clears when it quits, restricted to
 * the extension's own pages: content scripts never read the run token.
 * Chromium and Safari restrict it so by default, and Firefox exposes it to
 * no content script; the call makes sure. `null` where the browser has none.
 */
async function runTokenArea(): Promise<SessionArea | null> {
  const area = (browser.storage as { session?: typeof browser.storage.session }).session;
  if (area === undefined) return null;
  try {
    await area.setAccessLevel?.({ accessLevel: "TRUSTED_CONTEXTS" });
  } catch {
    // If the browser offers access control but refuses it, use background memory.
    return null;
  }
  return area;
}
