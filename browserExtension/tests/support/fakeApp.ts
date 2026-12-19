// A stand-in for the Keyguard app's side of the protocol: a Noise XX responder
// through the same Wasm, with the pairing code derived independently with
// node:crypto, that answers with the shapes in the protocol snapshots. Plus a fake
// native messaging port and host, and their WebSocket twins.
import { NoisePattern } from "../../src/generated/proto/native_crypto_pb";
import nodeCrypto from "node:crypto";
import type { NativeCryptoNoise, NoiseHandshake, NoiseKeyPair, NoiseTransport } from "../../src/lib/crypto/noise";
import type { NativePort } from "../../src/lib/native/connection";
import { fragmentMessage, Reassembler, type JsonObject } from "../../src/lib/protocol/framing";
import type { VaultState } from "../../src/lib/protocol/messages";
import { ProtocolError } from "../../src/lib/protocol/session";
import type { WebSocketLike } from "../../src/lib/transport/webSocket";
import { concatBytes, fromBase64, toBase64, toHex, utf8 } from "../../src/lib/util/bytes";
import { exchanges, responseFields } from "./fixtures";

// The wire values (protocol/README.md §2), pinned independently of the
// extension's, like the pairing code: a change there fails the handshake.
const SUITE_ID = 0x03;
const SIGNED_SUITE_ID = 0x06;
const PROLOGUE_PREFIX = "keyguard-browser/v1\n";
const SIGNED_PROLOGUE_PREFIX = "keyguard-browser/v3\n";

export type Reply = JsonObject | { error: string };
/** `undefined`, now or later, falls through to the defaults. */
export type Handler = (request: JsonObject, app: FakeApp) => Reply | Promise<Reply | undefined> | undefined;

export interface FakeAppOptions {
  noise: NativeCryptoNoise;
  origin: string;
  keys?: NoiseKeyPair;
  /** Hex of the extension keys the app paired with. */
  pairedKeys?: Set<string>;
  /** The run token of each paired extension key, by its hex; the app keeps them until it restarts. */
  runTokens?: Map<string, string>;
  /** The protocol versions the app speaks. Default: the version of the `hello` fixture only. */
  versions?: { min: number; max: number };
  vault?: VaultState;
  /** The optional features the app supports; it agrees to those the extension offers. Default: all. */
  capabilities?: string[];
  /** Answers a request first; `undefined` falls through to the defaults. */
  handler?: Handler;
  /** Fragment size of the app's messages. */
  maxFragmentData?: number;
  /** A payload for message 2, which the protocol forbids. */
  message2Payload?: Uint8Array;
  /** Never answers message 1. */
  silent?: boolean;
  signer?: nodeCrypto.KeyObject;
  corruptProof?: boolean;
  /** Enable test-only signed suite 9 at this generation. */
  replacementGeneration?: number;
}

/** Independent of the extension's WebCrypto code: node:crypto's HKDF. */
export function nodePairingCode(input: {
  handshakeHash: Uint8Array;
  keys: [Uint8Array, Uint8Array];
  appNonce: Uint8Array;
  extensionNonce: Uint8Array;
  /** The confirmation of a new run, with its own domain. */
  authorize?: boolean;
  purpose?: string;
}): string {
  const [first, second] = [...input.keys].sort((a, b) => Buffer.compare(Buffer.from(a), Buffer.from(b)));
  const info = Buffer.concat([
    Buffer.from(
      input.authorize === true
        ? "keyguard-browser-authorize-sas/v1"
        : "keyguard-browser-" + (input.purpose ?? "") + "sas/v1",
    ),
    first!,
    second!,
    input.appNonce,
    input.extensionNonce,
  ]);
  const okm = Buffer.from(nodeCrypto.hkdfSync("sha256", Buffer.alloc(0), input.handshakeHash, info, 4));
  return String(okm.readUInt32BE(0) % 1_000_000).padStart(6, "0");
}

export class FakeApp {
  readonly keys: NoiseKeyPair;
  readonly requests: JsonObject[] = [];
  readonly pairedKeys: Set<string>;
  readonly runTokens: Map<string, string>;
  vault: VaultState;
  extensionKey: Uint8Array | null = null;
  handshakeHash: Uint8Array | null = null;
  signed = false;
  suiteId = 0;

  upgradeFrame?: string;
  private readonly suites = [
    { id: SIGNED_SUITE_ID, generation: 3, prefix: SIGNED_PROLOGUE_PREFIX },
    { id: SUITE_ID, generation: 1, prefix: PROLOGUE_PREFIX },
  ];
  private get offer() {
    return this.suites.map((suite) => suite.id);
  }

  // The desktop orders its own offer by generation. Ties in the selection follow the extension.
  private select(offered: number[]) {
    return offered
      .map((id) => this.suites.find((suite) => suite.id === id))
      .filter((suite) => suite !== undefined)
      .sort((a, b) => b.generation - a.generation)[0];
  }

  private identityPurpose = "";
  private peerIdentity?: nodeCrypto.KeyObject;
  paired = false;
  /** Whether the session holds the current run token of its key, from version 2 on. */
  authorized = false;
  /** The protocol version `hello` agreed on. */
  version: number | null = null;
  pairingCode: string | null = null;
  /** The code of the last confirmation of a new run. */
  authorizationCode: string | null = null;
  closed = false;
  /** The targets of `cancel` requests, in order; `cancel` itself isn't in [requests]. */
  readonly cancels: number[] = [];
  /** The IDs of requests the app still serves. */
  private readonly inFlight = new Set<number>();

  private stage: "suite" | "message1" | "message3" | "identity" | "proof" | "transport" = "suite";
  private handshake: NoiseHandshake | null = null;
  private transport: NoiseTransport | null = null;
  private readonly reassembler = new Reassembler();
  private pairing: PendingCode | null = null;
  private authorization: PendingCode | null = null;

  constructor(
    private readonly options: FakeAppOptions,
    private readonly send: (frame: Uint8Array) => void,
  ) {
    if (options.replacementGeneration !== undefined) {
      this.suites.push({ id: 9, generation: options.replacementGeneration, prefix: "test-replacement\n" });
      this.suites.sort((a, b) => b.generation - a.generation);
    }
    this.keys = options.keys ?? options.noise.generateKeyPair();
    this.pairedKeys = options.pairedKeys ?? new Set();
    // The sessions that share the paired keys share their run tokens too, as one app.
    this.runTokens = options.runTokens ?? runTokensOf(this.pairedKeys);
    this.vault = options.vault ?? "locked";
  }

  receive(frame: Uint8Array): void {
    if (this.closed) return;
    switch (this.stage) {
      case "suite": {
        const bound = frame[0] === 0;
        const suite = this.suites.find((it) => it.id === frame[bound ? 1 : 0]);
        if (!suite || (!bound && frame.length !== 1)) throw new Error("Expected the suite ID");
        this.suiteId = suite.id;
        this.signed = suite.id !== SUITE_ID;
        if (bound) {
          const offered = [...frame.slice(3, 3 + frame[2]!)];
          const choice = this.select(offered);
          const expected = Uint8Array.of(0, suite.id, offered.length, ...offered, this.offer.length, ...this.offer);
          this.upgradeFrame = toHex(frame);
          if (choice !== suite || this.upgradeFrame !== toHex(expected))
            throw new Error("Unexpected suite negotiation");
        }
        this.handshake = this.options.noise.xx({
          pattern: this.signed ? NoisePattern.XX_HFS : NoisePattern.XX,
          initiator: false,
          localPrivateKey: this.keys.privateKey,
          prologue: concatBytes(utf8(suite.prefix), bound ? frame : new Uint8Array(), utf8(this.options.origin)),
        });
        this.stage = "message1";
        return;
      }
      case "message1": {
        const handshake = this.handshake!;
        handshake.readMessage(frame);
        if (this.options.silent) return;
        this.send(handshake.writeMessage(this.options.message2Payload));
        this.stage = "message3";
        return;
      }
      case "message3": {
        const handshake = this.handshake!;
        handshake.readMessage(frame);
        this.extensionKey = handshake.remoteStaticKey();
        this.handshakeHash = handshake.handshakeHash();
        this.paired = this.pairedKeys.has(toHex(this.extensionKey!));
        this.transport = handshake.intoTransport();
        this.stage = this.signed ? "identity" : "transport";
        return;
      }
      case "identity": {
        const request = this.transport!.readMessage(frame);
        const signer = this.options.signer!;
        const spki = nodeCrypto.createPublicKey(signer).export({ type: "spki", format: "der" });
        const response = Buffer.concat([spki.subarray(-2592), Buffer.from(this.offer)]);
        this.peerIdentity = nodeCrypto.createPublicKey({
          key: Buffer.concat([spki.subarray(0, -2592), request.slice(1, 2593)]),
          type: "spki",
          format: "der",
        });
        this.identityPurpose = request[0] === 0 ? "enroll-" : "migrate-";
        if (request[0] !== 2) this.paired = false;
        const origin = this.options.origin;
        const ws = origin.startsWith("chrome-extension://") && !origin.endsWith("/");
        this.handshakeHash = nodeCrypto
          .createHash("sha256")
          .update(
            Buffer.concat([
              Buffer.from("keyguard-browser-identity/v1\n"),
              Buffer.from([this.suiteId, 2, ws ? 1 : 0, 0, origin.length]),
              Buffer.from(origin),
              this.handshakeHash!,
              this.extensionKey!,
              this.keys.publicKey,
              Buffer.from([request.length - 2593]),
              request,
              Buffer.from([response.length - 2592]),
              response,
            ]),
          )
          .digest();
        const proof = nodeCrypto.sign(
          null,
          Buffer.concat([Buffer.from("keyguard-browser-proof/v1\n\x00"), this.handshakeHash]),
          signer,
        );
        if (this.options.corruptProof) proof[0] = proof[0]! ^ 1;
        this.stage = "proof";
        this.send(this.transport!.writeMessage(Buffer.concat([response, proof])));
        return;
      }
      case "proof": {
        const message = Buffer.concat([Buffer.from("keyguard-browser-proof/v1\n\x01"), this.handshakeHash!]);
        if (!nodeCrypto.verify(null, message, this.peerIdentity!, this.transport!.readMessage(frame)))
          throw new Error("Wrong extension signature");
        this.stage = "transport";
        return;
      }
      case "transport": {
        const message = this.reassembler.push(this.transport!.readMessage(frame));
        if (message !== null) void this.answer(message);
      }
    }
  }

  /** Sends an event to the extension. */
  event(event: JsonObject): void {
    this.write(event);
  }

  /** Answers request [id] now, ahead of its handler, which then answers nothing. */
  respond(id: number, reply: JsonObject): void {
    if (this.inFlight.delete(id)) this.write({ id, ok: true, ...reply });
  }

  write(message: JsonObject): void {
    for (const fragment of fragmentMessage(message, this.options.maxFragmentData)) {
      this.send(this.transport!.writeMessage(fragment));
    }
  }

  close(): void {
    this.closed = true;
    this.transport?.close();
    this.handshake?.close();
  }

  private async answer(request: JsonObject) {
    if (request.type === "cancel") {
      // Answered at once (protocol §5); a target in flight answers `cancelled`.
      const target = request.target as number;
      this.cancels.push(target);
      this.write({ id: request.id, ok: true });
      if (this.inFlight.delete(target)) this.write({ id: target, ok: false, error: "cancelled" });
      return;
    }
    const id = request.id as number;
    this.requests.push(request);
    this.inFlight.add(id);
    const reply = (await this.options.handler?.(request, this)) ?? this.defaultReply(request);
    // Cancelled meanwhile: already answered.
    if (this.closed || !this.inFlight.delete(id)) return;
    if ("error" in reply && typeof reply.error === "string") {
      this.write({ id: request.id, ok: false, error: reply.error });
    } else {
      this.write({ id: request.id, ok: true, ...reply });
    }
  }

  private defaultReply(request: JsonObject): Reply {
    const type = request.type as string;
    if (type === "hello") {
      const versions = this.options.versions ?? {
        min: responseFields("hello").protocol as number,
        max: responseFields("hello").protocol as number,
      };
      const version = Math.min(request.protocol as number, versions.max);
      if (version < versions.min) return { error: "not_supported" };
      this.version = version;
      const capabilities = ((request.capabilities as string[] | undefined) ?? []).filter((it) =>
        (this.options.capabilities ?? ["passkeys", "save"]).includes(it),
      );
      const offered = request.supported_suites as number[] | undefined;
      const negotiated = this.options.signer && offered;
      const selected = negotiated ? this.select(negotiated)?.id : this.suiteId;
      if (selected === undefined || (negotiated && !negotiated.includes(this.suiteId)))
        return { error: "invalid_request" };
      const discovery = this.suiteId !== selected;
      return {
        protocol: version,
        ...(negotiated ? { supported_suites: this.offer, selected_suite: selected } : {}),
        capabilities,
        paired: discovery ? false : this.paired,
        vault: discovery ? "locked" : this.vault,
      };
    }
    if (type === "pair_confirm" && this.signed) return {};
    if (type === "pair_commit" || type === "pair_reveal") {
      if (this.paired) return { error: "invalid_request" };
      // Pairing needs an unlocked vault (protocol §8).
      if (this.vault === "locked") return { error: "vault_locked" };
      return type === "pair_commit" ? this.receiveCommit(request, "pairing") : this.pairReveal(request);
    }
    if (!this.paired) return { error: "unpaired" };
    if (type === "authorize_commit" || type === "authorize_reveal" || type === "authorize") {
      if (this.authorized) return { error: "invalid_request" };
      if (type === "authorize") {
        const current = this.runTokens.get(toHex(this.extensionKey!));
        if (current === undefined || current !== request.token) return { error: "unauthorized" };
        this.authorized = true;
        return { vault: this.vault };
      }
      return type === "authorize_commit" ? this.receiveCommit(request, "authorization") : this.authorizeReveal(request);
    }
    if ((this.version ?? 1) >= 2 && !this.authorized) return { error: "unauthorized" };
    if (type === "unlock") {
      this.vault = "unlocked";
      return { vault: this.vault };
    }
    // The fixture's response, whatever the request names. A `fill` has its
    // one-time password only when it asks for it, as the app's does.
    if (!Object.hasOwn(exchanges, type)) return { error: "not_supported" };
    const fields = responseFields(type);
    if (type === "fill" && request.totp !== true) delete fields.totp;
    return fields;
  }

  private receiveCommit(request: JsonObject, purpose: PendingPurpose): Reply {
    const commit = fromBase64(request.commit as string);
    if (commit?.length !== 32) return { error: "invalid_request" };
    const appNonce = new Uint8Array(nodeCrypto.randomBytes(32));
    this[purpose] = { commit, appNonce };
    return { nonce: toBase64(appNonce) };
  }

  private pairReveal(request: JsonObject): Reply {
    const code = this.revealCode(request, "pairing");
    if (typeof code !== "string") return code;
    this.pairingCode = code;
    this.paired = true;
    this.pairedKeys.add(toHex(this.extensionKey!));
    if ((this.version ?? 1) < 2) return { vault: this.vault };
    return { vault: this.vault, token: this.mintRunToken() };
  }

  /** Ends the run token of this session's key, as a restart of the app does. */
  forgetRunToken(): void {
    this.runTokens.delete(toHex(this.extensionKey!));
  }

  private authorizeReveal(request: JsonObject): Reply {
    const code = this.revealCode(request, "authorization");
    if (typeof code !== "string") return code;
    this.authorizationCode = code;
    return { vault: this.vault, token: this.mintRunToken() };
  }

  /** Checks a reveal against its pending commitment and derives the code for that purpose. */
  private revealCode(request: JsonObject, purpose: PendingPurpose): string | Reply {
    const pending = this[purpose];
    const extensionNonce = fromBase64(request.nonce as string);
    if (pending === null || extensionNonce === null) return { error: "invalid_request" };
    this[purpose] = null;
    const authorize = purpose === "authorization";
    const domain = authorize
      ? "keyguard-browser-authorize-commit/v1\n"
      : "keyguard-browser-" + this.identityPurpose + "commit/v1\n";
    const expected = nodeCrypto
      .createHash("sha256")
      .update(Buffer.concat([Buffer.from(domain), extensionNonce]))
      .digest();
    if (!nodeCrypto.timingSafeEqual(expected, pending.commit)) return { error: "security" };
    return nodePairingCode({
      handshakeHash: this.handshakeHash!,
      keys: [this.keys.publicKey, this.extensionKey!],
      appNonce: pending.appNonce,
      extensionNonce,
      authorize,
      purpose: this.identityPurpose,
    });
  }

  /** A new run token of this session's key, which replaces its earlier one. */
  private mintRunToken(): string {
    const token = toBase64(new Uint8Array(nodeCrypto.randomBytes(32)));
    this.runTokens.set(toHex(this.extensionKey!), token);
    this.authorized = true;
    return token;
  }
}

const runTokensByPairings = new WeakMap<Set<string>, Map<string, string>>();

function runTokensOf(pairedKeys: Set<string>): Map<string, string> {
  let tokens = runTokensByPairings.get(pairedKeys);
  if (tokens === undefined) {
    tokens = new Map();
    runTokensByPairings.set(pairedKeys, tokens);
  }
  return tokens;
}

type PendingPurpose = "pairing" | "authorization";

/** The extension's commitment and the app's nonce for the exchange. */
interface PendingCode {
  commit: Uint8Array;
  appNonce: Uint8Array;
}

/**
 * For fakes of the app session: [value], or `cancelled` once [signal] aborts,
 * as ProtocolSession.request fails.
 */
export function abortable<T>(value: T | Promise<T>, signal: AbortSignal | undefined): Promise<T> {
  if (signal === undefined) return Promise.resolve(value);
  return new Promise((resolve, reject) => {
    const abort = () => reject(new ProtocolError("cancelled"));
    if (signal.aborted) abort();
    signal.addEventListener("abort", abort, { once: true });
    Promise.resolve(value).then(resolve, reject);
  });
}

type Listener<T> = (value: T) => void;

/** A native messaging port; the test plays the host. */
export class FakeNativePort implements NativePort {
  readonly posted: unknown[] = [];
  disconnected = false;
  error: { message?: string } | null = null;
  onPost: ((message: unknown) => void) | null = null;

  private readonly messageListeners: Listener<unknown>[] = [];
  private readonly disconnectListeners: Listener<NativePort>[] = [];

  readonly onMessage = { addListener: (listener: Listener<unknown>) => void this.messageListeners.push(listener) };
  readonly onDisconnect = {
    addListener: (listener: Listener<NativePort>) => void this.disconnectListeners.push(listener),
  };

  postMessage(message: unknown): void {
    if (this.disconnected) throw new Error("Attempting to use a disconnected port object");
    this.posted.push(message);
    this.onPost?.(message);
  }

  disconnect(): void {
    this.disconnected = true;
  }

  /** A message from the host. */
  emit(message: unknown): void {
    for (const listener of this.messageListeners) listener(message);
  }

  /** The browser closed the port, as when the host exits. */
  close(error?: string): void {
    this.disconnected = true;
    this.error = error === undefined ? null : { message: error };
    for (const listener of this.disconnectListeners) listener(this);
  }
}

/**
 * The host and the app behind a port: noise frames go to the current app,
 * whose frames come back asynchronously, like real messaging.
 */
export class FakeHost {
  app: FakeApp | null = null;
  readonly sent: Uint8Array[] = [];

  constructor(
    readonly port: FakeNativePort,
    private readonly appOptions: () => FakeAppOptions,
  ) {
    port.onPost = (message) => {
      const { type, data } = message as { type: string; data: string };
      if (type !== "noise") return;
      const frame = fromBase64(data)!;
      this.sent.push(frame);
      this.app?.receive(frame);
    };
  }

  /** Connects to a new app session and reports `ready`. */
  ready(): FakeApp {
    this.app?.close();
    this.sent.length = 0;
    const app = new FakeApp(this.appOptions(), (frame) => {
      queueMicrotask(() => {
        if (!this.port.disconnected && this.app === app) this.port.emit({ type: "noise", data: toBase64(frame) });
      });
    });
    this.app = app;
    this.port.emit({ type: "status", status: "ready" });
    return app;
  }

  status(status: string): void {
    this.app?.close();
    this.app = null;
    this.port.emit({ type: "status", status });
  }
}

type SocketEvent = "open" | "message" | "error" | "close";

/**
 * A WebSocket; the test plays the agent. Like a browser's, a `close()` of the
 * extension fires `close` later, which the connection must ignore.
 */
export class FakeWebSocket implements WebSocketLike {
  binaryType: "arraybuffer" | "blob" = "blob";
  state: "connecting" | "open" | "closed" = "connecting";
  /** The messages the extension sent; binary ones as copies. */
  readonly sent: (string | Uint8Array)[] = [];
  /** The code the extension closed with. */
  closedWith: number | undefined;
  onSend: ((data: string | Uint8Array) => void) | null = null;

  private readonly listeners = new Map<SocketEvent, ((event: { data: unknown }) => void)[]>();

  constructor(readonly url: string) {}

  /** `WebSocket.readyState`: CONNECTING, OPEN or CLOSED. */
  get readyState(): number {
    return { connecting: 0, open: 1, closed: 3 }[this.state];
  }

  addEventListener(type: SocketEvent, listener: (event: { data: unknown }) => void): void {
    this.listeners.set(type, [...(this.listeners.get(type) ?? []), listener]);
  }

  send(data: string | Uint8Array): void {
    if (this.state !== "open") throw new Error("InvalidStateError");
    const copy = typeof data === "string" ? data : new Uint8Array(data);
    this.sent.push(copy);
    this.onSend?.(copy);
  }

  close(code?: number): void {
    if (this.state === "closed") return;
    this.state = "closed";
    this.closedWith = code;
    queueMicrotask(() => this.emit("close"));
  }

  /** The upgrade succeeded. */
  open(): void {
    this.state = "open";
    this.emit("open");
  }

  /** A message from the agent: text, or binary as an ArrayBuffer. */
  receive(data: string | ArrayBuffer): void {
    this.emit("message", data);
  }

  /** A JSON text message from the agent. */
  text(message: unknown): void {
    this.receive(JSON.stringify(message));
  }

  /** Refused, or the upgrade failed: `error`, then `close`. */
  refuse(): void {
    this.state = "closed";
    this.emit("error");
    this.emit("close");
  }

  /** `error` alone, as Chromium when the CSP blocks the socket. */
  error(): void {
    this.emit("error");
  }

  /** The agent closed the connection. */
  serverClose(): void {
    this.state = "closed";
    this.emit("close");
  }

  /** The text messages the extension sent. */
  get texts(): string[] {
    return this.sent.filter((it) => typeof it === "string");
  }

  private emit(type: SocketEvent, data?: unknown) {
    for (const listener of this.listeners.get(type) ?? []) listener({ data });
  }
}

/**
 * The agent and the app behind a WebSocket, the twin of [FakeHost]: binary
 * messages go to the current app, whose frames come back asynchronously.
 */
export class FakeAgent {
  app: FakeApp | null = null;

  constructor(
    readonly socket: FakeWebSocket,
    private readonly appOptions: () => FakeAppOptions,
  ) {
    socket.onSend = (data) => {
      if (typeof data !== "string") this.app?.receive(data);
    };
  }

  /** Accepts the upgrade if it's pending, connects to a new app session and reports `ready`. */
  ready(): FakeApp {
    if (this.socket.state === "connecting") this.socket.open();
    this.app?.close();
    const app = new FakeApp(this.appOptions(), (frame) => {
      queueMicrotask(() => {
        if (this.socket.state === "open" && this.app === app) this.socket.receive(new Uint8Array(frame).buffer);
      });
    });
    this.app = app;
    this.socket.text({ type: "status", status: "ready" });
    return app;
  }

  /** Reports a status other than `ready` and closes, as the agent does. */
  status(status: string): void {
    if (this.socket.state === "connecting") this.socket.open();
    this.app?.close();
    this.app = null;
    this.socket.text({ type: "status", status });
    this.socket.serverClose();
  }

  /** Closes the connection, as when the app closes the stream. */
  close(): void {
    this.app?.close();
    this.app = null;
    this.socket.serverClose();
  }
}
