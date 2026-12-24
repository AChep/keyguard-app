import { readVectors } from "../../../browserShared/tests/support/vectors";
export { vectors } from "../../../browserShared/tests/support/vectors";

export const identityVector = readVectors("identity.json") as {
  origin: string;
  extension_seed: string;
  app_seed: string;
  h: string;
  extension_static: string;
  app_static: string;
  transcript: string;
  app_signature: string;
};

export const suiteRegistry = readVectors("suites.json") as {
  suites: {
    id: number;
    generation: number;
    prefix: string;
    pattern: number;
    identity: string;
    protocol_name: string;
  }[];
  upgrade: string;
  replacements: {
    generation: number;
    extension: number[];
    app: number[];
    selected: number;
    upgrade: string;
  }[];
};

/** Public XXhfs inputs shared with the native responder tests. */
export const hybridVector = readVectors("noise_xx_hfs.json") as {
  suite: number;
  origin: string;
  prologue: string;
  message1: string;
  message2_length: number;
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
