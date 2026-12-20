import {
  type Agreement,
  type Control,
  type Outgoing,
  type Profile,
  PROFILES,
  SUITE,
  WEB_LIMITS,
  check,
  decode,
  encode,
  exact,
  hello,
  negotiate,
  prologue,
  qrExtensions,
  Violation,
} from "./protocol";
import type { NativeCryptoNoise, NoiseHandshake, NoiseTransport } from "../crypto/noise";
import { hmacSha256, NONCE_SIZE, pairingCode, pairingCommit } from "../crypto/pairing";
import { bytesEqual, concatBytes, fromHex, randomBytes, toBase64, toHex, utf8 } from "../bytes";

const SETUP = 120_000;
const HEARTBEAT = 10_000;
const HEADER = 49;
const MAX_RECORD = 16_384;
export type ShareStage = "connecting" | "scan" | "code" | "confirm" | "ready" | "pending" | "ended" | "failed";
export interface ShareStatus {
  stage: ShareStage;
  seconds: number;
  invitation?: string;
}
export async function shareRoom(secret: Uint8Array, profile: Profile): Promise<string> {
  return toHex(await hmacSha256(secret, utf8(PROFILES[profile].room)));
}

/** A single-use room and a single Noise responder. Never restored after worker suspension. */
export abstract class ShareChannel {
  protected reviewDeadline = Infinity;
  protected abstract message(message: Control): void;
  protected chunk?(bytes: Uint8Array): Promise<void>;
  protected agreement?: Agreement;
  private readonly offer;
  private readonly extensions = qrExtensions(new Map());
  protected abstract cleanup(): void;

  private readonly started = Date.now();
  private readonly mark = performance.now();
  private readonly secret = randomBytes(32);
  private readonly nonce = randomBytes(NONCE_SIZE);
  private readonly keys;
  private readonly timer;
  protected stage: ShareStage = "connecting";
  protected deadline = SETUP;
  private expires = 0;
  private nextPing = HEARTBEAT;
  private lastPong = 0;
  private room = "";
  private header?: Uint8Array;
  private phase: "welcome" | "joined" | "presence" | "suite" | "first" | "third" | "nonce" | "hello" | "active" =
    "welcome";
  private invitation: string | undefined;
  private code = "";
  private handshake?: NoiseHandshake;
  private transport?: NoiseTransport;
  private hash?: Uint8Array;
  private phoneKey?: Uint8Array;
  private socket?: WebSocket;
  private opened = false;
  private queued = 0;
  private chain = Promise.resolve();
  private readonly abort = new AbortController();

  protected constructor(
    private readonly profile: Profile,
    private readonly noise: NativeCryptoNoise,
    protected readonly changed: () => void,
    private readonly keepAlive: () => void,
  ) {
    this.offer = hello(profile);
    this.keys = noise.generateKeyPair();
    this.timer = setInterval(() => this.tick(), 1000);
  }

  get signal(): AbortSignal {
    return this.abort.signal;
  }

  protected elapsed(): number {
    return Math.max(Date.now() - this.started, performance.now() - this.mark);
  }

  private remaining(now: number): number {
    return Math.min(this.deadline, this.reviewDeadline) - now;
  }

  get status(): ShareStatus {
    return {
      stage: this.stage,
      seconds: this.signal.aborted ? 0 : Math.max(0, Math.ceil(this.remaining(this.elapsed()) / 1000)),
      invitation: this.invitation,
    };
  }

  async open(connect: () => WebSocket): Promise<void> {
    check(!this.opened && !this.signal.aborted);
    this.opened = true;
    try {
      this.room = await shareRoom(this.secret, this.profile);
      if (this.signal.aborted) return;
      this.ensureLive();
      this.attach(connect());
    } catch (error) {
      this.end(true);
      throw error;
    }
  }

  private attach(socket: WebSocket) {
    if (this.signal.aborted) return socket.close();
    this.socket = socket;
    socket.binaryType = "arraybuffer";
    socket.onclose = socket.onerror = () => this.end(true);
    socket.onmessage = ({ data }: MessageEvent<unknown>) => {
      if (++this.queued > 8) return this.end(true);
      this.chain = this.chain
        .then(async () => {
          this.ensureLive();
          if (typeof data === "string") this.control(data);
          else {
            check(data instanceof ArrayBuffer);
            await this.record(new Uint8Array(data));
          }
          this.queued--;
        })
        .catch((error: unknown) => this.end(true, error instanceof Violation ? error : undefined));
    };
  }

  private control(text: string) {
    check(text.length <= 65_536);
    const frame = JSON.parse(text);
    if (frame.t === "pong") return;
    if (this.phase === "welcome") {
      check(
        frame.t === "welcome" &&
          frame.v === 1 &&
          Array.isArray(frame.features) &&
          frame.features.includes("room-forward") &&
          frame.limits.maxMessageBytes >= HEADER + MAX_RECORD,
      );
      this.phase = "joined";
      this.socket!.send(JSON.stringify({ t: "join", room: this.room }));
      return;
    }
    check(frame.room === this.room);
    if (this.phase === "joined") {
      check(frame.t === "joined" && Array.isArray(frame.peers) && frame.peers.length === 0);
      this.phase = "presence";
      this.expires = Date.now() + SETUP;
      this.deadline = this.elapsed() + SETUP;
      this.invitation =
        ["KGS1", this.profile, this.expires, toBase64(this.keys.publicKey), toBase64(this.secret)].join(":") +
        this.extensions;
      this.stage = "scan";
    } else {
      check(
        this.phase === "presence" &&
          frame.t === "presence" &&
          frame.state === "join" &&
          typeof frame.peer === "string" &&
          /^[a-f0-9]{32}$/.test(frame.peer),
      );
      this.header = concatBytes(Uint8Array.of(3), fromHex(this.room), fromHex(frame.peer));
      this.phase = "suite";
      this.invitation = undefined;
      this.stage = "connecting";
    }
    this.changed();
  }

  private send(payload: Uint8Array) {
    this.ensureLive();
    check(
      this.header &&
        payload.length <= MAX_RECORD &&
        this.socket?.readyState === 1 &&
        this.socket.bufferedAmount < 65_536,
    );
    this.socket.send(concatBytes(this.header, payload));
  }

  protected write(message: Outgoing) {
    this.writeRecord(encode(message));
  }

  private writeRecord(bytes: Uint8Array) {
    // An asynchronous verification step may have outlived the transport.
    this.ensureLive();
    check(this.transport);
    this.send(this.transport.writeMessage(bytes));
  }

  private async record(frame: Uint8Array) {
    check(
      this.header &&
        frame.length > HEADER &&
        frame.length <= HEADER + MAX_RECORD &&
        bytesEqual(frame.subarray(0, HEADER), this.header),
    );
    const bytes = frame.subarray(HEADER);
    switch (this.phase) {
      case "suite":
        check(bytes.length === 1 && bytes[0] === SUITE.id);
        this.handshake = this.noise.xx({
          initiator: false,
          pattern: SUITE.pattern,
          psk: this.secret,
          localPrivateKey: this.keys.privateKey,
          prologue: prologue(this.profile, this.expires, this.room, this.extensions),
        });
        this.secret.fill(0);
        this.keys.privateKey.fill(0);
        this.phase = "first";
        break;
      case "first":
        check(this.handshake?.readMessage(bytes).length === 0);
        this.send(this.handshake.writeMessage());
        this.phase = "third";
        break;
      case "third": {
        check(this.handshake?.readMessage(bytes).length === 0);
        this.hash = this.handshake.handshakeHash();
        this.phoneKey = this.handshake.remoteStaticKey() ?? undefined;
        check(this.phoneKey);
        this.transport = this.handshake.intoTransport();
        this.phase = "nonce";
        this.writeRecord(await pairingCommit(this.nonce, PROFILES[this.profile].purpose));
        break;
      }
      case "nonce": {
        check(this.transport && this.phoneKey && this.hash);
        const appNonce = this.transport.readMessage(bytes);
        check(appNonce.length === NONCE_SIZE);
        const { code } = await pairingCode({
          purpose: PROFILES[this.profile].purpose,
          handshakeHash: this.hash,
          extensionPublicKey: this.keys.publicKey,
          appPublicKey: this.phoneKey,
          appNonce,
          extensionNonce: this.nonce,
        });
        this.writeRecord(this.nonce);
        this.code = code;
        this.phase = "hello";
        this.write(this.offer);
        break;
      }
      case "hello": {
        check(this.transport);
        const reply = this.transport.readMessage(bytes);
        try {
          this.agreement = negotiate(this.offer, decode(reply));
        } finally {
          reply.fill(0);
        }
        this.phase = "active";
        this.lastPong = this.elapsed();
        this.stage = "code";
        this.changed();
        break;
      }
      case "active": {
        check(this.transport);
        const plain = this.transport.readMessage(bytes);
        try {
          if (plain.length && plain[0]! <= WEB_LIMITS.files) {
            check(this.chunk);
            await this.chunk(plain);
          } else {
            const message = decode(plain);
            if (message.type === "pong") {
              exact(message, ["type"], true);
              this.lastPong = this.elapsed();
            } else {
              this.message(message);
            }
          }
        } finally {
          plain.fill(0);
        }
        break;
      }
      default:
        this.end(true);
    }
  }

  confirm(digits: string) {
    if (this.stage !== "code" || !this.code || digits !== this.code) return this.end(true);
    this.code = "";
    try {
      this.write({ type: "verified" });
    } catch (error) {
      this.end(true);
      throw error;
    }
    this.stage = "confirm";
    this.changed();
  }

  /** Check cancellation, phase deadlines and peer liveness before processing a message or using a fill. */
  ensureLive() {
    const now = this.elapsed();
    check(!this.signal.aborted && this.remaining(now) > 0 && (this.phase !== "active" || now - this.lastPong < 30_000));
  }

  private tick() {
    try {
      this.ensureLive();
      if (this.elapsed() >= this.nextPing) {
        if (this.phase === "active") this.write({ type: "ping" });
        else if (this.socket?.readyState === 1 && this.phase !== "welcome") this.socket.send('{"t":"ping"}');
        this.nextPing = this.elapsed() + HEARTBEAT;
        this.keepAlive();
      }
      this.changed();
    } catch {
      this.end(true);
    }
  }

  end(failed = false, violation?: Violation) {
    if (this.signal.aborted) return;
    clearInterval(this.timer);
    this.stage = failed ? "failed" : "ended";
    this.invitation = undefined;
    this.code = "";
    this.cleanup();
    this.abort.abort();
    this.keys.privateKey.fill(0);
    this.secret.fill(0);
    this.nonce.fill(0);
    try {
      if (
        (this.phase === "active" || this.phase === "hello") &&
        this.socket?.readyState === 1 &&
        this.transport &&
        this.header
      ) {
        const notice = this.transport.writeMessage(
          encode(violation ? { type: "error", code: violation.code } : { type: "end" }),
        );
        this.socket.send(concatBytes(this.header, notice));
      }
    } catch {
      // The socket or the transport may already have closed.
    } finally {
      for (const resource of [this.handshake, this.transport, this.socket]) {
        try {
          resource?.close();
        } catch {
          // A failed close must not strand the other resources or suppress the terminal notification.
        }
      }
      this.changed();
    }
  }
}
