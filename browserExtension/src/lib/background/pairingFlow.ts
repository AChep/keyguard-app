// Pairs the background's session with the app (protocol/README.md §8), and
// keeps the pins of ../pairing/store.ts in step with what the app knows. The
// controller owns the session; it reaches it through [PairingHost].
import { InvalidResponse, type RequestOf, type RequestType, type ResponseOf } from "../protocol/messages";
import { NONCE_SIZE, pairingCode, pairingCommit } from "../pairing/code";
import type { Pairing, PairingStore } from "../pairing/store";
import type { TransportKind } from "../transport/transport";
import { fromBase64, randomBytes, toBase64 } from "../util/bytes";
import type { CallError, ExtensionStatus, PairingProgress } from "./api";
import { notPaired, vaultStatus, type ActiveSession } from "./appSession";
import { CallFailure, callErrorOf } from "./calls";

/** `pair_commit` takes a name of 1 to 64 characters. */
const MAX_NAME_LENGTH = 64;

/** The user saw another code in the app than in the browser, over WebSocket. */
const PAIRING_MISMATCH: CallError = "pairing_mismatch";

/** What [PairingFlow] needs of the controller. */
export interface PairingHost {
  /** The status the popup shows. */
  readonly status: ExtensionStatus;
  setStatus(status: ExtensionStatus): void;
  /** Whether [session] is still the current one. */
  isCurrent(session: ActiveSession): boolean;
  /** A request of [session], which applies its pairing errors only to it. */
  request<T extends RequestType>(session: ActiveSession, type: T, fields: RequestOf<T>): Promise<ResponseOf<T>>;
  /** Ends the session and reconnects with backoff; sets [status] in between when given. */
  restartSession(status?: ExtensionStatus): void;
}

export class PairingFlow {
  /** The transports whose session replaced a static key the app knew without a pin. */
  private readonly rotatedStaleKey = new Set<TransportKind>();
  /**
   * A WebSocket pairing the user stopped: the session ended, and the next
   * unpaired one shows the failure.
   */
  private pairingFailure: CallError | null = null;

  constructor(
    private readonly store: PairingStore,
    /** The browser's name: the `name` of `pair_commit`. */
    private readonly browserName: string,
    private readonly host: PairingHost,
  ) {}

  /** The failure of a pairing the user stopped, until the next unpaired session shows it. */
  get failure(): CallError | null {
    return this.pairingFailure;
  }

  /** Forgets the failure of a stopped pairing, as the user retries. */
  reset(): void {
    this.pairingFailure = null;
  }

  /** The popup's `pair`, in [active], the current session. */
  async pair(active: ActiveSession | null): Promise<null> {
    const handshake = active?.handshake;
    if (active === null || handshake == null || active.paired || this.host.status.kind !== "not_paired") {
      throw new CallFailure("disconnected");
    }
    if (this.host.status.pairing.phase === "starting" || this.host.status.pairing.phase === "confirm") {
      throw new CallFailure("busy");
    }
    const appKey = handshake.remoteStaticKey;
    this.host.setStatus(notPaired(active, { phase: "starting" }));
    try {
      // Commit to our nonce before learning the app's, see protocol §8.
      const extensionNonce = randomBytes(NONCE_SIZE);
      const commit = await pairingCommit(extensionNonce);
      const name = this.browserName.slice(0, MAX_NAME_LENGTH) || "Browser";
      const { nonce } = await this.host.request(active, "pair_commit", { commit: toBase64(commit), name });
      const appNonce = fromBase64(nonce);
      if (appNonce?.length !== NONCE_SIZE) throw new InvalidResponse("pair_commit");
      const { code } = await pairingCode({
        handshakeHash: handshake.handshakeHash,
        extensionPublicKey: active.keys.publicKey,
        appPublicKey: appKey,
        appNonce,
        extensionNonce,
      });
      active.vaultEvent = null;
      const reveal = this.host.request(active, "pair_reveal", { nonce: toBase64(extensionNonce) });
      // Over WebSocket, the user also confirms the code in the browser, before
      // or after the app answers; a mismatch fails at once (protocol §8).
      const matched =
        active.transport === "websocket"
          ? new Promise<void>((resolve, reject) => {
              active.codeConfirmation = (answer) => {
                if (answer === true) resolve();
                else reject(answer === false ? new CallFailure(PAIRING_MISMATCH) : answer);
              };
            })
          : null;
      if (this.host.isCurrent(active)) {
        this.host.setStatus(notPaired(active, { phase: "confirm", code, matched: false }));
      }
      const [{ vault }] = await Promise.all([reveal, matched]);
      const pairing: Pairing = { appKey };
      // As in [afterHello]: the session and its status change before the pin
      // is written, so events that come meanwhile apply on top.
      active.pairing = pairing;
      active.paired = true;
      // A `vault` event that came while the user compared the code is newer.
      if (this.host.isCurrent(active)) this.host.setStatus(vaultStatus(active.vaultEvent ?? vault));
      try {
        await this.store.setPairing(pairing, active.transport);
      } catch (error) {
        // The app paired with our key, but the pin is lost, and the app
        // refuses another `pair_commit`. A new session starts over with a new
        // key, as for any key the app knows without a pin; see [afterHello].
        console.error("Keyguard: failed to store the pairing", error);
        this.rotatedStaleKey.delete(active.transport);
        if (this.host.isCurrent(active)) this.host.restartSession({ kind: "protocol_error" });
        throw error;
      }
    } catch (error) {
      active.codeConfirmation = null;
      if (this.host.isCurrent(active) && this.host.status.kind === "not_paired") {
        const code = callErrorOf(error);
        const failed = notPaired(active, { phase: "failed", error: code });
        if (code === PAIRING_MISMATCH) {
          // The app may have paired with our key, or still asks the user: end
          // the session. If it paired, the next session replaces the key, as
          // for any key the app knows without a pin.
          this.pairingFailure = PAIRING_MISMATCH;
          this.rotatedStaleKey.delete(active.transport);
          this.host.restartSession(failed);
        } else {
          this.host.setStatus(failed);
        }
      }
      throw error;
    }
    return null;
  }

  /** The user compared the code of a WebSocket pairing in the browser, in [active], the current session. */
  confirm(active: ActiveSession | null, matches: boolean): null {
    const confirmation = active?.codeConfirmation;
    if (
      active == null ||
      confirmation == null ||
      this.host.status.kind !== "not_paired" ||
      this.host.status.pairing.phase !== "confirm"
    ) {
      throw new CallFailure("disconnected");
    }
    active.codeConfirmation = null;
    if (matches) this.host.setStatus(notPaired(active, { ...this.host.status.pairing, matched: true }));
    confirmation(matches);
    return null;
  }

  /**
   * Applies the `paired` of `hello` to [active], the current session.
   * Returns `null` when [active] is paired, which the caller then marks at
   * once; otherwise the work on the store, after the status changed.
   *
   * The session and its status change before the store is written: events
   * that come meanwhile apply on top, and a session that ends meanwhile keeps
   * its new status.
   */
  afterHello(active: ActiveSession, helloPaired: boolean): Promise<void> | null {
    if (!helloPaired) return this.forgotten(active);
    if (active.pairing === null) return this.unpinned(active);
    return null;
  }

  /**
   * The app removed the pairing: forget it and offer to pair again. The
   * pairing of the other transport stays.
   */
  private async forgotten(active: ActiveSession) {
    const forgetting = active.pairing === null ? null : this.store.forgetPairing(active.transport);
    active.pairing = null;
    // The app doesn't know this key: a later stale one may be replaced again.
    this.rotatedStaleKey.delete(active.transport);
    this.host.setStatus(notPaired(active, this.idlePairing()));
    await forgetting;
  }

  /**
   * The app knows our key, but we pinned no app key over this transport:
   * start over with a new key, so the user can pair and confirm the app's
   * key. The key is shared, so the other transport's pairing goes too.
   */
  private async unpinned(active: ActiveSession) {
    if (!this.rotatedStaleKey.has(active.transport)) {
      await this.store.rotateKey(active.noise);
      // Only once the new key is stored: a failed write retries in the next session.
      this.rotatedStaleKey.add(active.transport);
      // A newer session loads the new key.
      if (!this.host.isCurrent(active)) return;
      this.host.restartSession();
      return;
    }
    this.host.setStatus(notPaired(active, this.idlePairing()));
  }

  /** Idle, or the failure of a pairing the user stopped in the session before. */
  private idlePairing(): PairingProgress {
    const error = this.pairingFailure;
    this.pairingFailure = null;
    return error === null ? { phase: "idle" } : { phase: "failed", error };
  }

  /**
   * The app no longer knows the pairing: forget it, keeping the key, and offer
   * to pair again. The status changes first, as in [afterHello].
   */
  async unpaired(active: ActiveSession): Promise<void> {
    active.paired = false;
    active.pairing = null;
    const forgetting = this.store.forgetPairing(active.transport);
    if (this.host.isCurrent(active)) this.host.setStatus(notPaired(active, { phase: "idle" }));
    await forgetting;
  }
}
