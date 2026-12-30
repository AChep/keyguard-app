// Pairs the background's session with the app (protocol/README.md §8), and
// keeps the pins of ../pairing/store.ts in step with what the app knows. The
// controller owns the session; it reaches it through [PairingHost].
import {
  InvalidResponse,
  RUN_TOKEN_VERSION,
  type RequestOf,
  type RequestType,
  type ResponseOf,
} from "../protocol/messages";
import { ProtocolError } from "../protocol/session";
import { NONCE_SIZE, pairingCode, pairingCommit, type CodePurpose } from "@keyguard/browser-shared/pairing";
import type { RunTokenStore } from "../pairing/runToken";
import { confirmedPin, type Pairing } from "../pairing/pin";
import { DamagedIdentity, type PairingStore } from "../pairing/store";
import type { TransportKind } from "../transport/transport";
import { fromBase64, randomBytes, toBase64 } from "@keyguard/browser-shared/bytes";
import type { CallError, ExtensionStatus, PairingProgress } from "./api";
import { identityRecovery, notPaired, unconfirmed, vaultStatus, type ActiveSession } from "./appSession";
import { CallFailure, callErrorOf } from "./calls";
import { protocolFailure } from "./connectionReport";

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
  halt(status: ExtensionStatus): void;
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
    /** The run tokens of this run of the browser, protocol §8. */
    private readonly runTokens: RunTokenStore,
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

  async forgetRuns(transports: TransportKind[]): Promise<void> {
    await Promise.all(transports.map((kind) => this.runTokens.forget(kind)));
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
      const name = this.browserName.slice(0, MAX_NAME_LENGTH) || "Browser";
      const purpose = handshake.identity?.purpose ?? "pair";
      const { code, extensionNonce, appNonce } = await this.exchangeCode(active, handshake, purpose, (commit) =>
        this.host.request(active, "pair_commit", { commit, name }),
      );
      active.vaultEvent = null;
      const reveal = this.host.request(active, "pair_reveal", { nonce: toBase64(extensionNonce) });
      // Over WebSocket, the user also confirms the code in the browser, before
      // or after the app answers; a mismatch fails at once (protocol §8).
      const matched =
        active.transport === "websocket" || handshake.identity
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
      const confirmed =
        handshake.identity && matched
          ? matched.then(() => this.host.request(active, "pair_confirm", { nonce: toBase64(appNonce) }))
          : matched;
      const [{ vault, token }] = await Promise.all([reveal, confirmed]);
      // From version 2 on, the same approval gives this run of the browser its token.
      const runToken = (active.version ?? 1) >= RUN_TOKEN_VERSION ? token : null;
      if (runToken === undefined) throw new InvalidResponse("pair_reveal");
      if (!this.comparing(active, code)) throw new CallFailure("disconnected");
      const pairing = confirmedPin(appKey, active.protocol.suite, handshake.identity?.pin);
      if (handshake.identity) {
        try {
          await this.store.setPairing(pairing, active.transport);
          if (!this.comparing(active, code)) throw new CallFailure("disconnected");
          await this.runTokens.save(active.transport, active.keys.publicKey, runToken!);
          if (!this.comparing(active, code)) throw new CallFailure("disconnected");
        } catch (error) {
          if (this.host.isCurrent(active)) this.pairingWriteFailed(active, error);
          throw error;
        }
      }
      // As in [afterHello]: the session and its status change before the pin
      // is written, so events that come meanwhile apply on top.
      active.pairing = pairing;
      active.paired = true;
      active.authorization = Symbol();
      // A `vault` event that came while the user compared the code is newer.
      if (this.host.isCurrent(active)) this.host.setStatus(vaultStatus(active.vaultEvent ?? vault));
      if (handshake.identity) return null;
      // Enqueue both writes before a reconnect or revocation can read or clear the pin.
      try {
        await Promise.all([
          this.store.setPairing(pairing, active.transport),
          runToken !== null ? this.runTokens.save(active.transport, active.keys.publicKey, runToken) : null,
        ]);
      } catch (error) {
        // The app paired with our key, but the pin is lost, and the app
        // refuses another `pair_commit`. Recover on the next hello, see [unpinned].
        console.error("Keyguard: failed to store the pairing", error);
        if (this.stillPaired(active, pairing)) {
          const forgetting = this.runTokens.forget(active.transport);
          this.rotatedStaleKey.delete(active.transport);
          this.pairingWriteFailed(active, error);
          await forgetting;
        }
        throw error;
      }
    } catch (error) {
      active.codeConfirmation = null;
      if (
        this.host.isCurrent(active) &&
        this.host.status.kind === "not_paired" &&
        this.host.status.pairing.phase !== "idle"
      ) {
        const code = callErrorOf(error);
        const failed = notPaired(active, { phase: "failed", error: code });
        if (code === PAIRING_MISMATCH) {
          // The app may have paired with our key, or still asks the user: end
          // the session. If it paired, the next session handles the missing pin.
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

  private pairingWriteFailed(active: ActiveSession, error: unknown) {
    if (error instanceof DamagedIdentity) this.host.halt(identityRecovery(error, active.transport));
    else this.host.restartSession(protocolFailure("pair", error));
  }

  /**
   * The code of [purpose], protocol §8: commits to our nonce with
   * [sendCommit] before learning the app's, then derives the code.
   */
  private async exchangeCode(
    active: ActiveSession,
    handshake: NonNullable<ActiveSession["handshake"]>,
    purpose: CodePurpose,
    sendCommit: (commit: string) => Promise<{ nonce: string }>,
  ): Promise<{ code: string; extensionNonce: Uint8Array; appNonce: Uint8Array }> {
    const extensionNonce = randomBytes(NONCE_SIZE);
    const commit = await pairingCommit(extensionNonce, purpose);
    const { nonce } = await sendCommit(toBase64(commit));
    const appNonce = fromBase64(nonce);
    if (appNonce?.length !== NONCE_SIZE) throw new InvalidResponse(`${purpose}_commit`);
    const { code } = await pairingCode({
      handshakeHash: handshake.handshakeHash,
      extensionPublicKey: active.keys.publicKey,
      appPublicKey: handshake.remoteStaticKey,
      appNonce,
      extensionNonce,
      purpose,
    });
    return { code, extensionNonce, appNonce };
  }

  private comparing(active: ActiveSession, code: string): boolean {
    const status = this.host.status;
    return (
      this.host.isCurrent(active) &&
      status.kind === "not_paired" &&
      status.pairing.phase === "confirm" &&
      status.pairing.code === code
    );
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
   * Resumes [active], the current paired session, with the run token that
   * this run of the browser kept, without a prompt. Without one, or with one
   * the app no longer knows, waits for the user to confirm the run: nothing
   * is asked in the app until they do.
   */
  async resume(active: ActiveSession): Promise<void> {
    const pairing = active.pairing;
    const token = await this.runTokens.load(active.transport, active.keys.publicKey);
    if (!this.stillPaired(active, pairing)) return;
    if (token !== null) {
      try {
        const { vault } = await this.host.request(active, "authorize", { token });
        if (this.stillPaired(active, pairing)) {
          active.authorization = Symbol();
          this.host.setStatus(vaultStatus(vault));
        }
        return;
      } catch (error) {
        // Revocation or an unpaired reply already cleared the pin and updated the popup.
        if (!this.stillPaired(active, pairing)) return;
        if (!(error instanceof ProtocolError && (error.code === "unauthorized" || error.code === "invalid_request"))) {
          throw error;
        }
        await this.runTokens.forget(active.transport);
      }
    }
    if (this.stillPaired(active, pairing)) this.host.setStatus(unconfirmed({ phase: "idle" }));
  }

  private stillPaired(active: ActiveSession, pairing: Pairing | null): boolean {
    return this.host.isCurrent(active) && pairing !== null && active.pairing === pairing && active.paired;
  }

  /**
   * The popup's `confirm`, in [active], the current session: confirms this
   * run of the paired browser with a code that the app shows too, and keeps
   * the run token it gets.
   */
  async confirmRun(active: ActiveSession | null): Promise<null> {
    const handshake = active?.handshake;
    if (
      active === null ||
      handshake == null ||
      !active.paired ||
      active.authorization !== null ||
      this.host.status.kind !== "unconfirmed"
    ) {
      throw new CallFailure("disconnected");
    }
    const phase = this.host.status.confirmation.phase;
    if (phase === "starting" || phase === "confirm") throw new CallFailure("busy");
    const pairing = active.pairing;
    this.host.setStatus(unconfirmed({ phase: "starting" }));
    try {
      const { code, extensionNonce } = await this.exchangeCode(active, handshake, "authorize", (commit) =>
        this.host.request(active, "authorize_commit", { commit }),
      );
      if (!this.stillPaired(active, pairing)) throw new CallFailure("disconnected");
      const reveal = this.host.request(active, "authorize_reveal", { nonce: toBase64(extensionNonce) });
      this.host.setStatus(unconfirmed({ phase: "confirm", code }));
      const { vault, token } = await reveal;
      if (!this.stillPaired(active, pairing)) throw new CallFailure("disconnected");
      active.authorization = Symbol();
      this.host.setStatus(vaultStatus(vault));
      await this.runTokens.save(active.transport, active.keys.publicKey, token);
    } catch (error) {
      if (this.stillPaired(active, pairing) && this.host.status.kind === "unconfirmed") {
        this.host.setStatus(unconfirmed({ phase: "failed", error: callErrorOf(error) }));
      }
      throw error;
    }
    return null;
  }

  /** The app no longer knows the run token of [active]: forget it, and wait for the user to confirm the run. */
  async unauthorized(active: ActiveSession): Promise<void> {
    active.authorization = null;
    const forgetting = this.runTokens.forget(active.transport);
    if (this.host.isCurrent(active)) this.host.setStatus(unconfirmed({ phase: "idle" }));
    await forgetting;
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
    if (active.handshake?.identity) {
      if (
        helloPaired &&
        (active.pairing?.kind !== "verified" || active.pairing.identity !== active.handshake.identity.pin)
      )
        throw new InvalidResponse("hello");
      if (!helloPaired) {
        this.host.setStatus(notPaired(active, this.idlePairing()));
        return this.runTokens.forget(active.transport);
      }
    }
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
    const forgettingToken = this.runTokens.forget(active.transport);
    active.pairing = null;
    // The app doesn't know this key: a later stale one may be replaced again.
    this.rotatedStaleKey.delete(active.transport);
    this.host.setStatus(notPaired(active, this.idlePairing()));
    await Promise.all([forgetting, forgettingToken]);
  }

  /** A legacy peer refuses to pair a known key again. Only replace a key that no other pairing uses. */
  private async unpinned(active: ActiveSession) {
    if (!this.rotatedStaleKey.has(active.transport)) {
      if (!(await this.store.rotateIfUnpaired(active.noise))) {
        if (this.host.isCurrent(active)) this.host.halt({ kind: "identity_conflict" });
        return;
      }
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
   * A signed session fixes the comparison purpose at handshake time. Reconnect
   * before pairing again, retaining the signing pin unless explicitly revoked.
   */
  async unpaired(active: ActiveSession, revoked = false): Promise<void> {
    active.codeConfirmation?.(new CallFailure("unpaired"));
    active.codeConfirmation = null;
    active.paired = false;
    active.authorization = null;
    if (active.handshake?.identity) {
      const forgetting = Promise.all([
        revoked ? this.store.forgetPairing(active.transport) : null,
        this.runTokens.forget(active.transport),
      ]);
      if (this.host.isCurrent(active)) this.host.restartSession({ kind: "connecting" });
      await forgetting;
      return;
    }
    active.pairing = null;
    const forgetting = Promise.all([
      this.store.forgetPairing(active.transport),
      this.runTokens.forget(active.transport),
    ]);
    if (this.host.isCurrent(active)) this.host.setStatus(notPaired(active, { phase: "idle" }));
    await forgetting;
  }
}
