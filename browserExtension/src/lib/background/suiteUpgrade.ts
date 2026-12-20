import type { Pairing } from "../pairing/pin";
import type { PairingStore } from "../pairing/store";
import { checkVersion, RUN_TOKEN_VERSION, type HelloResponse } from "../protocol/messages";
import { requiresSigningPin, XX, type BrowserSuite, type BrowserSuites } from "../protocol/suites";
import type { TransportKind } from "../transport/transport";
import { bytesEqual } from "@keyguard/browser-shared/bytes";
import type { Handshake } from "../protocol/session";

interface PendingUpgrade {
  suite: BrowserSuite;
  appKey: Uint8Array;
  binding?: Uint8Array;
}

interface PreparedSuite {
  transport: TransportKind;
  suite: BrowserSuite;
  pairing: Pairing | null;
  binding?: Uint8Array;
  pinnedAppKey: Uint8Array | null;
}

type Decision = { kind: "reject" } | { kind: "reconnect" } | { kind: "ready"; pairing: Pairing | null };

/** Keep the agreed key and minimum across reconnects, including retries after a failed write. */
export class SuiteUpgrade {
  private readonly pending = new Map<TransportKind, PendingUpgrade>();

  constructor(
    private readonly suites: BrowserSuites,
    private readonly store: Pick<PairingStore, "setPairing">,
  ) {}

  get offer() {
    return this.suites.offer;
  }

  clear(transport: TransportKind) {
    this.pending.delete(transport);
  }

  /** A desktop update may change its offer. Keep the provisional key and minimum. */
  renegotiate(transport: TransportKind) {
    const upgrade = this.pending.get(transport);
    if (upgrade) delete upgrade.binding;
  }

  isBound(transport: TransportKind) {
    return this.pending.get(transport)?.binding !== undefined;
  }

  /** Retry any outstanding write before opening a session with the stored pin. */
  async prepare(transport: TransportKind, pairing: Pairing | null): Promise<PreparedSuite | null> {
    const pending = this.pending.get(transport);
    if (
      pending &&
      pairing &&
      (!bytesEqual(pending.appKey, pairing.appKey) || pending.suite.generation < pairing.minimumSecurityGeneration)
    )
      return null;
    const suite =
      pending?.suite ?? this.suites.initial(pairing?.minimumSecurityGeneration, pairing?.lastSuccessfulSuite);
    if (pairing && pairing.minimumSecurityGeneration < suite.generation)
      pairing = await this.raiseMinimum(pairing, suite, transport);
    return {
      transport,
      suite,
      pairing,
      binding: pending?.binding,
      pinnedAppKey: pairing?.appKey ?? pending?.appKey ?? null,
    };
  }

  /** Only a final, matching hello can resume a run or confirm a compatible suite replacement. */
  async negotiate(prepared: PreparedSuite, handshake: Handshake, hello: HelloResponse): Promise<Decision> {
    const { transport, pairing, suite: current, binding } = prepared;
    const selection = this.suites.negotiate(current, hello);
    if (
      !selection ||
      (requiresSigningPin(current.identity) &&
        (!hello.supported_suites ||
          !handshake.identity ||
          !bytesEqual(Uint8Array.from(hello.supported_suites), Uint8Array.from(handshake.identity.offer)))) ||
      (selection.suite !== XX && (hello.protocol < RUN_TOKEN_VERSION || checkVersion(hello.protocol).kind !== "ok")) ||
      (binding && (current !== selection.suite || !bytesEqual(binding, selection.binding)))
    )
      return { kind: "reject" };

    if (selection.suite !== current) {
      // Discovery's paired and vault fields are placeholders. Remember agreement before any fallible write.
      this.pending.set(transport, { ...selection, appKey: handshake.remoteStaticKey });
      if (pairing) await this.raiseMinimum(pairing, selection.suite, transport);
      return { kind: "reconnect" };
    }
    if (
      hello.paired &&
      pairing?.kind === "verified" &&
      pairing.identity === handshake.identity?.pin &&
      pairing.lastSuccessfulSuite !== current.id
    ) {
      const confirmed = { ...pairing, lastSuccessfulSuite: current.id };
      await this.store.setPairing(confirmed, transport);
      return { kind: "ready", pairing: confirmed };
    }
    return { kind: "ready", pairing };
  }

  /** Persist a stronger minimum before reconnecting. Only a change of keys needs enrollment. */
  private async raiseMinimum(pairing: Pairing, suite: BrowserSuite, transport: TransportKind): Promise<Pairing> {
    const minimum = pairing.minimumSecurityGeneration;
    if (minimum >= suite.generation) return pairing;
    const sameProfile = this.suites.profile(minimum) === suite.identity;
    const next: Pairing = sameProfile
      ? { ...pairing, minimumSecurityGeneration: suite.generation }
      : { appKey: pairing.appKey, minimumSecurityGeneration: suite.generation, kind: "pending" };
    await this.store.setPairing(next, transport);
    return next;
  }

  /** Called only while the session is still current. Unpaired browsers retain their provisional key. */
  complete(transport: TransportKind, pairing: Pairing | null) {
    if (pairing) this.clear(transport);
    else this.renegotiate(transport);
  }
}
