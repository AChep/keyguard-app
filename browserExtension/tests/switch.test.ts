import { describe, expect, it } from "vitest";
import { TransportSwitch } from "../src/lib/transport/switch";
import { FakeNativePort, FakeWebSocket } from "./support/fakeApp";

function transportSwitch(webSocketOnly: boolean) {
  const opened = { native: 0, websocket: 0 };
  const transports = new TransportSwitch({
    connectNative: () => {
      opened.native++;
      return new FakeNativePort();
    },
    lastError: () => undefined,
    openWebSocket: (url) => {
      opened.websocket++;
      return new FakeWebSocket(url);
    },
    webSocketOnly,
    listener: { status: () => undefined, frame: () => undefined, disconnected: () => undefined },
  });
  return { transports, opened };
}

describe("TransportSwitch", () => {
  it("is WebSocket on Safari before it starts, so an early connect never dials native messaging", () => {
    const { transports, opened } = transportSwitch(true);
    expect(transports.kind).toBe("websocket");
    transports.current.connect();
    expect(opened).toEqual({ native: 0, websocket: 1 });
  });

  it("starts over WebSocket on Safari whatever the option or a pick before start says", () => {
    const { transports, opened } = transportSwitch(true);
    transports.select("native");
    transports.start("native");
    expect(transports.kind).toBe("websocket");
    expect(opened).toEqual({ native: 0, websocket: 1 });
  });

  it("starts over the option elsewhere", () => {
    const { transports, opened } = transportSwitch(false);
    expect(transports.kind).toBe("native");
    transports.start("native");
    expect(opened).toEqual({ native: 1, websocket: 0 });
  });
});
