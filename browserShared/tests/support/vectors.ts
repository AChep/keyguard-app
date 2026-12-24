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
export function readVectors(name: string): unknown {
  return JSON.parse(
    readFileSync(fileURLToPath(new URL(`../../../browserExtension/protocol/vectors/${name}`, import.meta.url)), "utf8"),
  );
}

/** protocol/vectors/noise_xx.json. */
export const vectors = readVectors("noise_xx.json") as {
  keyguard: KeyguardVector;
  keyguard_websocket: WebSocketVector[];
};
