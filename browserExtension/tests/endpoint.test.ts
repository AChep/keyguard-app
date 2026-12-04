// The WebSocket address of each channel (src/lib/transport/endpoint.ts), as
// protocol/vectors/websocket.json lists the ports.
import { describe, expect, it } from "vitest";
import {
  WEBSOCKET_PAIRING_WINDOW_MINUTES,
  WEBSOCKET_PORTS,
  webSocketCspSource,
  webSocketUrl,
} from "../src/lib/transport/endpoint";
import { webSocketVectors } from "./support/vectors";

describe("WebSocket endpoint", () => {
  it("uses the ports of the vectors", () => {
    const { channels } = webSocketVectors;
    expect(WEBSOCKET_PORTS).toEqual({ release: channels.production.port, dev: channels.dev.port });
  });

  it("shows the pairing window of the vectors", () => {
    expect(WEBSOCKET_PAIRING_WINDOW_MINUTES * 60).toBe(webSocketVectors.pairing_window_seconds);
  });

  it("dials 127.0.0.1 at /v1, on the DEV port in development builds only", () => {
    expect(webSocketUrl("production")).toBe("ws://127.0.0.1:27584/v1");
    expect(webSocketUrl("test")).toBe("ws://127.0.0.1:27584/v1");
    expect(webSocketUrl("development")).toBe("ws://127.0.0.1:27585/v1");
  });

  it("allows only its own channel's port in the CSP", () => {
    expect(webSocketCspSource("production")).toBe("ws://127.0.0.1:27584");
    expect(webSocketCspSource("development")).toBe("ws://127.0.0.1:27585");
  });
});
