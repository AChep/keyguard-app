// The background's session with the app, as the controller and the pairing
// flow share it, and the statuses it shows.
import type { NativeCryptoNoise, NoiseKeyPair } from "../crypto/noise";
import type { VaultState } from "../protocol/messages";
import type { Handshake, ProtocolSession } from "../protocol/session";
import type { Pairing } from "../pairing/store";
import type { TransportKind } from "../transport/transport";
import type { ExtensionStatus, PairingProgress } from "./api";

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

export function vaultStatus(vault: VaultState): ExtensionStatus {
  return vault === "unlocked" ? { kind: "unlocked" } : { kind: "locked", unlocking: false };
}

/** The status of [active] while unpaired. */
export function notPaired(active: ActiveSession, pairing: PairingProgress): ExtensionStatus {
  return { kind: "not_paired", pairing, webSocket: active.transport === "websocket" };
}
