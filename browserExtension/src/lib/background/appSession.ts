// The background's session with the app, as the controller and the pairing
// flow share it, and the statuses it shows.
import type { NativeCryptoNoise, NoiseKeyPair } from "@keyguard/browser-shared/noise";
import type { VaultState } from "../protocol/messages";
import type { Handshake, ProtocolSession } from "../protocol/session";
import type { DamagedIdentity } from "../pairing/store";
import type { Pairing } from "../pairing/pin";
import type { TransportKind } from "../transport/transport";
import type { ConfirmationProgress, ExtensionStatus, PairingProgress } from "./api";

export interface ActiveSession {
  /** Counts sessions: handles die with theirs. */
  id: number;
  transport: TransportKind;
  protocol: ProtocolSession;
  noise: NativeCryptoNoise;
  keys: NoiseKeyPair;
  pairing: Pairing | null;
  handshake: Handshake | null;
  /** Whether the app knows this extension's key, after `hello` or pairing. */
  paired: boolean;
  /**
   * Identity of the current authorization. An unanswered request keeps the identity
   * it started with, so an old error cannot clear a newer grant. The run token
   * (protocol §8) grants access in v2. Pairing grants access in v1.
   */
  authorization: symbol | null;
  /** The protocol version the app answered `hello` with; `null` before. */
  version: number | null;
  /** The offered capabilities the app agreed to in `hello`. */
  capabilities: ReadonlySet<string>;
  /**
   * While a WebSocket pairing waits for the user to compare the code in the
   * browser: takes their answer, or the error that ends the wait.
   */
  codeConfirmation: ((answer: boolean | Error) => void) | null;
  /**
   * The state of the latest `vault` event before the session is paired, as
   * while the user compares the code of a WebSocket pairing: newer than the
   * vault of `pair_reveal`.
   */
  vaultEvent: VaultState | null;
}

/** Converting a legacy store can surface damage on the inactive transport. */
export function identityRecovery(error: DamagedIdentity, current: TransportKind): ExtensionStatus {
  const otherTransport = error.transport && error.transport !== current ? error.transport : undefined;
  return { kind: "identity_recovery", damage: error.damage, ...(otherTransport && { otherTransport }) };
}

export function vaultStatus(vault: VaultState): ExtensionStatus {
  return vault === "unlocked" ? { kind: "unlocked" } : { kind: "locked", unlocking: false };
}

/** The status while the run of a paired browser waits for the user's confirmation. */
export function unconfirmed(confirmation: ConfirmationProgress): ExtensionStatus {
  return { kind: "unconfirmed", confirmation };
}

/** The status of [active] while unpaired. */
export function notPaired(active: ActiveSession, pairing: PairingProgress): ExtensionStatus {
  return {
    kind: "not_paired",
    pairing,
    webSocket: active.transport === "websocket",
    ...(active.handshake?.identity
      ? {
          signed: true as const,
          ...(active.handshake.identity.purpose === "migrate" ? { upgrading: true as const } : {}),
        }
      : {}),
  };
}
