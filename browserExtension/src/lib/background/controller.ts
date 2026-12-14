// Owns the transport (native messaging or WebSocket) and the protocol session
// of the background, and answers the popup's calls about the session;
// ./pages.ts answers those about a tab's page. Browser APIs come in through
// [ControllerDeps], so tests can run it against a fake host.
import type { NativeCryptoNoise, NoiseKeyPair } from "../crypto/noise";
import { WasmUnavailable } from "../crypto/wasm";
import {
  CAPABILITIES,
  checkVersion,
  privateWindow,
  PROTOCOL_VERSIONS,
  RUN_TOKEN_VERSION,
  type Capability,
  type HelloResponse,
  type PagePrivacy,
  type ProtocolEvent,
  type RequestOf,
  type RequestType,
  type ResponseOf,
} from "../protocol/messages";
import { isCancelled, ProtocolError, ProtocolSession, SessionClosed, type SessionEnd } from "../protocol/session";
import { RunTokenStore, type SessionArea } from "../pairing/runToken";
import { PairingStore, type Pairing, type StorageArea } from "../pairing/store";
import { TransportSwitch, type TransportSwitchOptions } from "../transport/switch";
import type { Disconnect, HostStatus, TransportKind, TransportListener } from "../transport/transport";
import type { CallHandlers, ExtensionStatus, PageCallMethod } from "./api";
import { vaultStatus, type ActiveSession } from "./appSession";
import { CallFailure, callErrorOf, releaseCopy } from "./calls";
import { webUrl, type TabInfo } from "./frames";
import { PairingFlow } from "./pairingFlow";
import { SharedCall } from "./sharedCall";

/** The transports' dependencies, see TransportSwitchOptions, and the session's. */
export interface ControllerDeps extends Omit<TransportSwitchOptions, "listener"> {
  loadNoise(): Promise<NativeCryptoNoise>;
  /** Where the static key and the pairing live: content scripts mustn't reach it. */
  storage: StorageArea;
  /**
   * Where the run token lives for this run of the browser: `storage.session`,
   * restricted to the extension's pages; `null` keeps it in memory only.
   */
  sessionStorage: SessionArea | null | Promise<SessionArea | null>;
  /** The extension origin of the prologue over [transport], protocol §2. */
  origin(transport: TransportKind): string;
  /** The browser's name: the `name` of `pair_commit`. */
  browserName: string;
  /** A tab, as `tabs.get` tells; its URL is `undefined` when the extension can't see it. */
  tab(tabId: number): Promise<TabInfo>;
  /** Writes the clipboard from the background, see ./clipboard.ts. */
  copyText(text: string): Promise<void>;
  /** Whether the popup may copy the password of [handle] on tab [tabId], see PageController.mayCopyPassword. */
  mayCopyPassword(tabId: number, handle: string): boolean;
  onStatus(status: ExtensionStatus): void;
}

export class BackgroundController implements TransportListener {
  private current: ExtensionStatus = { kind: "starting" };
  private readonly transports: TransportSwitch;
  private readonly store: PairingStore;
  private session: ActiveSession | null = null;
  /** Bumped as each session starts or ends; a session's own is its `id`. */
  private generation = 0;
  /** The `unlock` in flight: the app answers a second one with `busy`. */
  private readonly unlocking = new SharedCall((signal) => this.unlockOnce(signal));
  /** Pairs the session, and keeps the pins in step with what the app knows. */
  private readonly pairingFlow: PairingFlow;

  /** The popup's calls about the app session, see ./api.ts; PageController answers those about a tab's page. */
  readonly calls: Omit<CallHandlers, PageCallMethod> = {
    retry: () => this.retry(),
    pair: () => this.pairingFlow.pair(this.session),
    confirm: () => this.pairingFlow.confirmRun(this.session),
    pair_confirm: async () => this.pairingFlow.confirm(this.session, true),
    pair_reject: async () => this.pairingFlow.confirm(this.session, false),
    repair: () => this.repair(),
    unlock: () => this.unlock(),
    copy_password: async ({ tabId, handle, origin }) => {
      // Unlisted, or its collections hide the password.
      if (!this.deps.mayCopyPassword(tabId, handle)) throw new CallFailure("not_allowed");
      await this.deps.copyText(
        await releaseCopy(this, "copy_password", { handle, ...(await this.page(tabId, origin)) }),
      );
      return null;
    },
    copy_totp: async ({ tabId, handle, origin }) => {
      await this.deps.copyText(await releaseCopy(this, "copy_totp", { handle, ...(await this.page(tabId, origin)) }));
      return null;
    },
    list_links: async (args) => (this.supports("links") ? this.request("list_links", args) : null),
    generate: async ({ tabId }) => {
      const tab = tabId === undefined ? null : await this.deps.tab(tabId);
      const url = webUrl(tab?.url);
      return this.request("generate", url === null ? {} : { url: url.href, ...privateWindow(tab?.incognito) });
    },
  };

  constructor(private readonly deps: ControllerDeps) {
    this.store = new PairingStore(deps.storage);
    this.transports = new TransportSwitch({ ...deps, listener: this });
    const current = () => this.current;
    this.pairingFlow = new PairingFlow(this.store, new RunTokenStore(deps.sessionStorage), deps.browserName, {
      get status() {
        return current();
      },
      setStatus: (status) => this.setStatus(status),
      isCurrent: (session) => this.session === session,
      request: (session, type, fields) => this.sessionRequest(session, type, fields),
      restartSession: (status) => this.restartSession(status),
    });
  }

  /** The status the popup shows. */
  get snapshot(): ExtensionStatus {
    return this.current;
  }

  /** The transport of new sessions. */
  get transport(): TransportKind {
    return this.transports.kind;
  }

  /**
   * Connects over the transport of [setTransport] if it came before, else
   * over [initial]: an option change is newer than the startup read.
   */
  start(initial: TransportKind): void {
    this.transports.start(initial);
  }

  /**
   * Switches to [transport], as the user's option changes: the other
   * transport stops, and the session ends. Its pairing stays for when it's
   * back. Before [start], only picks the transport it connects over.
   */
  setTransport(transport: TransportKind): void {
    if (this.transports.select(transport)) void this.retry();
  }

  /**
   * A browser window got focus, as when the user comes back from installing
   * the connector in the app: a dropped port reconnects now. Its backoff timer
   * may not outlive the service worker, which stops when idle without a port.
   */
  focused(): void {
    this.transports.current.reconnectNow();
  }

  /** The current session's number, or `null` without one. */
  get sessionId(): number | null {
    return this.session?.id ?? null;
  }

  /** Whether the app is answering a request of this session, as while it prompts the user. */
  get busy(): boolean {
    return this.session?.protocol.busy === true;
  }

  /** Whether the app agreed to a capability in this session's `hello`. */
  supports(capability: Capability): boolean {
    return this.session?.capabilities.has(capability) === true;
  }

  /** Creates the static key now, as on install, instead of at the first session. */
  async ensureStaticKey(): Promise<void> {
    await this.store.staticKey(await this.deps.loadNoise());
  }

  // region TransportListener

  status(host: HostStatus | null): void {
    this.endSession();
    if (host === "ready") {
      void this.openSession();
      return;
    }
    // An unknown status means not connected.
    this.setStatus({ kind: host ?? "app_unavailable" });
  }

  frame(frame: Uint8Array): void {
    this.session?.protocol.receive(frame);
  }

  disconnected(reason: Disconnect): void {
    this.endSession();
    switch (reason.cause) {
      case "connector_missing":
        this.setStatus({ kind: "connector_missing" });
        return;
      case "unreachable":
        // Only the WebSocket reports it.
        this.setStatus({ kind: "websocket_unavailable" });
        return;
      case "status":
        // The status the socket closed after still applies.
        return;
      case "closed":
        // A stopped pairing shows its failure until the next session.
        if (this.pairingFlow.failure !== null && this.current.kind === "not_paired") return;
        if (
          this.current.kind !== "protocol_error" &&
          this.current.kind !== "update_required" &&
          this.current.kind !== "unverified_host"
        ) {
          this.setStatus({ kind: "app_unavailable" });
        }
    }
  }

  // endregion

  // region Popup calls

  private async retry(): Promise<null> {
    this.pairingFlow.reset();
    this.endSession();
    this.transports.current.stop();
    // The user asked: if this session fails too, its reconnect doesn't wait long.
    this.transports.current.resetBackoff();
    this.setStatus({ kind: "starting" });
    this.transports.current.connect();
    return null;
  }

  private async repair(): Promise<null> {
    if (this.current.kind !== "pinned_key_mismatch") throw new CallFailure("invalid_request");
    // A new static key makes the next session unpaired for any app.
    await this.store.rotateKey(await this.deps.loadNoise());
    return this.retry();
  }

  /**
   * Asks the app to unlock. Calls while one is in flight share it.
   *
   * A call with a [signal] stops waiting when it aborts, failing with
   * `cancelled`; once no caller waits, the request is cancelled and the app's
   * prompt closes. A call without one, such as the popup's, which the prompt
   * closes as it takes focus, waits until the app answers.
   */
  unlock(signal?: AbortSignal): Promise<null> {
    return this.unlocking.join(signal);
  }

  private async unlockOnce(signal: AbortSignal): Promise<null> {
    if (this.current.kind === "unlocked") return null;
    if (this.current.kind !== "locked") throw new CallFailure("disconnected");
    const active = this.session;
    const authorization = active?.authorization;
    if (active === null || authorization == null) throw new CallFailure("disconnected");
    const stillAuthorized = () => this.session === active && active.authorization === authorization;
    this.setStatus({ kind: "locked", unlocking: true });
    try {
      const { vault } = await this.request("unlock", {}, signal);
      if (stillAuthorized()) this.setStatus(vaultStatus(vault));
    } catch (error) {
      if (stillAuthorized() && this.current.kind === "locked") {
        this.setStatus(
          isCancelled(error)
            ? { kind: "locked", unlocking: false }
            : { kind: "locked", unlocking: false, error: callErrorOf(error) },
        );
      }
      throw error;
    }
    return null;
  }

  /**
   * The page of a tab, as a request names it: its URL, and whether it's in a
   * private window. Fails with `origin` when it isn't of [origin], the page
   * the popup listed the item for: the tab went on since.
   */
  private async page(tabId: number, origin: unknown): Promise<{ url: string } & PagePrivacy> {
    const tab = await this.deps.tab(tabId);
    const url = webUrl(tab.url);
    if (url === null) throw new CallFailure("unsupported_page");
    if (url.origin !== origin) throw new CallFailure("origin");
    return { url: url.href, ...privateWindow(tab.incognito) };
  }

  /**
   * A request of a paired session. When [signal] aborts, the app gets a
   * `cancel` and the request fails with `cancelled`.
   */
  async request<T extends RequestType>(type: T, fields: RequestOf<T>, signal?: AbortSignal): Promise<ResponseOf<T>> {
    const active = this.session;
    if (active === null || !active.paired) throw new CallFailure("disconnected");
    if (active.authorization === null) throw new CallFailure("unauthorized");
    return this.sessionRequest(active, type, fields, signal);
  }

  /** Applies pairing errors only to the session that received them. */
  private async sessionRequest<T extends RequestType>(
    active: ActiveSession,
    type: T,
    fields: RequestOf<T>,
    signal?: AbortSignal,
  ): Promise<ResponseOf<T>> {
    const pairing = active.pairing;
    const authorization = active.authorization;
    try {
      return await active.protocol.request(type, fields, signal);
    } catch (error) {
      if (this.session === active && error instanceof ProtocolError) {
        if (error.code === "update_required") this.halt({ kind: "app_update_required" });
        if (error.code === "unpaired" && active.paired && active.pairing === pairing)
          await this.pairingFlow.unpaired(active);
        // Another run of the browser confirmed itself since: the token ended.
        if (error.code === "unauthorized" && authorization !== null && active.authorization === authorization)
          await this.pairingFlow.unauthorized(active);
      }
      throw error;
    }
  }

  // endregion

  // region Session

  private async openSession() {
    const generation = ++this.generation;
    this.setStatus({ kind: "connecting" });
    let noise: NativeCryptoNoise;
    let keys: NoiseKeyPair;
    let pairing: Pairing | null;
    const transport = this.transports.kind;
    try {
      // Only the static key needs the crypto, to create it on first use.
      noise = await this.deps.loadNoise();
      ({ keys, pairing } = await this.store.load(noise, transport));
    } catch (error) {
      if (error instanceof WasmUnavailable) {
        // Only the user can allow it, and the browser applies it on restart.
        console.warn("Keyguard: the browser blocks WebAssembly");
        if (generation === this.generation) this.halt({ kind: "wasm_unavailable" });
        return;
      }
      console.error("Keyguard: failed to load the crypto or the static key", error);
      if (generation === this.generation) this.setStatus({ kind: "protocol_error" });
      return;
    }
    if (generation !== this.generation) return;

    const protocol: ProtocolSession = new ProtocolSession({
      noise,
      staticPrivateKey: keys.privateKey,
      origin: this.deps.origin(transport),
      pinnedAppKey: pairing?.appKey ?? null,
      send: (frame) => this.transports.send(transport, frame),
      onEvent: (event) => {
        this.onEvent(active, event).catch((error: unknown) =>
          console.error("Keyguard: failed to apply an event", error),
        );
      },
      onEnd: (end) => this.onSessionEnd(active, end),
    });
    const active: ActiveSession = {
      id: generation,
      transport,
      protocol,
      noise,
      keys,
      pairing,
      handshake: null,
      paired: false,
      authorization: null,
      version: null,
      capabilities: new Set(),
      codeConfirmation: null,
      vaultEvent: null,
    };
    this.session = active;
    protocol.start();
    try {
      active.handshake = await protocol.established;
      const hello = await this.sessionRequest(active, "hello", {
        protocol: PROTOCOL_VERSIONS.max,
        capabilities: CAPABILITIES,
      });
      if (this.session !== active) return;
      await this.afterHello(active, hello);
      // A successful handshake can still be followed by a failed run authorization.
      if (this.session === active) this.transports.current.resetBackoff();
    } catch (error) {
      if (this.session !== active || error instanceof SessionClosed) return;
      // `hello` failed: an app whose lowest version is above our highest
      // answers `not_supported`, so the extension needs an update.
      if (active.version === null && error instanceof ProtocolError && error.code === "not_supported") {
        this.halt({ kind: "extension_update_required" });
      } else {
        console.warn("Keyguard: the session failed to start", error);
        this.failSession();
      }
    }
  }

  /**
   * Applies `hello` to [active], the current session. The session and its
   * status change before the store is written, see [PairingFlow.afterHello].
   */
  private async afterHello(active: ActiveSession, hello: HelloResponse) {
    const version = checkVersion(hello.protocol);
    switch (version.kind) {
      case "app_outdated":
        // As the host's `update_required`: reconnects with backoff, and at once on focus.
        this.restartSession({ kind: "update_required" });
        return;
      case "invalid":
        // Above the version we offered: the app broke the protocol.
        this.halt({ kind: "protocol_error" });
        return;
      case "ok":
        active.version = version.version;
    }
    active.capabilities = new Set(hello.capabilities.filter((it) => (CAPABILITIES as readonly string[]).includes(it)));
    const unpaired = this.pairingFlow.afterHello(active, hello.paired);
    if (unpaired !== null) {
      await unpaired;
      return;
    }
    active.paired = true;
    if (version.version >= RUN_TOKEN_VERSION) {
      // Resumes with the run token of this run of the browser, if it has one.
      await this.pairingFlow.resume(active);
      return;
    }
    active.authorization = Symbol();
    this.setStatus(vaultStatus(hello.vault));
  }

  private async onEvent(active: ActiveSession, event: ProtocolEvent) {
    if (this.session !== active) return;
    switch (event.event) {
      case "vault":
        // The app paired at `pair_reveal`, while the user may still compare the code.
        if (!active.paired) active.vaultEvent = event.state;
        if (active.paired && (this.current.kind === "locked" || this.current.kind === "unlocked")) {
          this.setStatus(vaultStatus(event.state));
        }
        return;
      case "revoked":
        await this.pairingFlow.unpaired(active);
        return;
      case "disabled":
        this.endSession();
        this.setStatus({ kind: "integration_disabled" });
        return;
    }
  }

  private onSessionEnd(active: ActiveSession, end: SessionEnd) {
    if (this.session !== active) return;
    // A pairing that waits for the user's answer fails with the session.
    active.codeConfirmation?.(new SessionClosed(end));
    active.codeConfirmation = null;
    this.session = null;
    switch (end.reason) {
      case "pinned_key_mismatch":
        this.halt({ kind: "pinned_key_mismatch" });
        return;
      case "violation":
      case "handshake_timeout":
        console.warn("Keyguard: the session ended", end);
        this.failSession();
        return;
      case "closed":
        return;
    }
  }

  /** Ends the session and reconnects with backoff; sets [status] in between when given. */
  private restartSession(status?: ExtensionStatus) {
    this.endSession();
    if (status !== undefined) this.setStatus(status);
    this.transports.current.restart();
  }

  /** Ends the session and reconnects with backoff. */
  private failSession() {
    this.restartSession({ kind: "protocol_error" });
  }

  /** Ends the session and waits for the user; stopping reports no disconnect. */
  private halt(status: ExtensionStatus) {
    this.endSession();
    this.setStatus(status);
    this.transports.current.stop();
  }

  private endSession() {
    this.generation++;
    const active = this.session;
    this.session = null;
    active?.protocol.close();
    active?.codeConfirmation?.(new SessionClosed({ reason: "closed" }));
  }

  // endregion

  private setStatus(status: ExtensionStatus) {
    this.current = status;
    this.deps.onStatus(status);
  }
}
