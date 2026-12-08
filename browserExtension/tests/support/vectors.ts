import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";

export interface VectorMessage {
  sender?: "initiator" | "responder";
  payload: string;
  ciphertext: string;
  text?: string;
}

export interface KeyguardVector {
  protocol_name: string;
  origin: string;
  init_prologue: string;
  init_static: string;
  init_static_public: string;
  resp_static: string;
  resp_static_public: string;
  handshake_hash: string;
  messages: VectorMessage[];
  pairing: CodeVector;
  /** The confirmation of a new run, with the nonces and the handshake of [pairing]. */
  authorization: CodeVector;
}

export interface CodeVector {
  extension_nonce: string;
  commit: string;
  app_nonce: string;
  sas_info: string;
  sas_okm: string;
  code: string;
}

/** A handshake of a WebSocket origin, with the keys of {@link KeyguardVector}. */
export interface WebSocketVector {
  origin: string;
  init_prologue: string;
  resp_prologue: string;
  handshake_hash: string;
  messages: VectorMessage[];
}

/** A vector file of protocol/vectors/, shared with the Rust and Kotlin tests. */
function readVectors(name: string): unknown {
  return JSON.parse(readFileSync(fileURLToPath(new URL(`../../protocol/vectors/${name}`, import.meta.url)), "utf8"));
}

/** protocol/vectors/noise_xx.json. */
export const vectors = readVectors("noise_xx.json") as {
  keyguard: KeyguardVector;
  keyguard_websocket: WebSocketVector[];
};

/**
 * The part of protocol/vectors/websocket.json the extension tests read: each
 * channel's port, the pairing window, and the agent's statuses and pings.
 */
export interface WebSocketVectors {
  pairing_window_seconds: number;
  channels: { production: { port: number }; dev: { port: number } };
  control: {
    status: { text: string; status: string; close: number | null }[];
    ping_interval_seconds: number;
  };
}

/** protocol/vectors/websocket.json. */
export const webSocketVectors = readVectors("websocket.json") as WebSocketVectors;
