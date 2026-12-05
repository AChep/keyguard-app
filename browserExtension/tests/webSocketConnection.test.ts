// The WebSocket transport (src/lib/transport/webSocket.ts) against a fake
// socket, on a fake clock: protocol/README.md §1.2.
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { Disconnect, HostStatus } from "../src/lib/transport/transport";
import { PING_INTERVAL_MS, WebSocketConnection } from "../src/lib/transport/webSocket";
import { FakeWebSocket } from "./support/fakeApp";
import { webSocketVectors } from "./support/vectors";

const URL = "ws://127.0.0.1:27584/v1";

type Event = { status: HostStatus | null } | { frame: number[] } | { disconnected: Disconnect["cause"] };

function setup(options: { keepAlive?: () => void; failOpen?: boolean } = {}) {
  const sockets: FakeWebSocket[] = [];
  const events: Event[] = [];
  const connection = new WebSocketConnection({
    url: URL,
    open: (url) => {
      if (options.failOpen) throw new SyntaxError("The URL is invalid");
      const socket = new FakeWebSocket(url);
      sockets.push(socket);
      return socket;
    },
    ...(options.keepAlive ? { keepAlive: options.keepAlive } : {}),
    listener: {
      status: (status) => events.push({ status }),
      frame: (frame) => events.push({ frame: [...frame] }),
      disconnected: (reason) => events.push({ disconnected: reason.cause }),
    },
  });
  const socket = () => sockets.at(-1)!;
  return { connection, sockets, events, socket };
}

/** Lets [ms] pass: a new socket opens in its last millisecond, not before. */
async function reconnectsAfter(context: ReturnType<typeof setup>, ms: number) {
  const count = context.sockets.length;
  await vi.advanceTimersByTimeAsync(ms - 1);
  expect(context.sockets, `sockets after ${ms - 1} ms`).toHaveLength(count);
  await vi.advanceTimersByTimeAsync(1);
  expect(context.sockets, `sockets after ${ms} ms`).toHaveLength(count + 1);
}

beforeEach(() => {
  vi.useFakeTimers();
});

afterEach(() => {
  vi.useRealTimers();
});

describe("WebSocketConnection", () => {
  it("dials the URL for binary messages, and starts a session at ready, not at open", () => {
    const context = setup();
    context.connection.connect();
    expect(context.socket().url).toBe(URL);
    expect(context.socket().binaryType).toBe("arraybuffer");
    context.socket().open();
    expect(context.events).toEqual([]);
    context.socket().text({ type: "status", status: "ready" });
    expect(context.events).toEqual([{ status: "ready" }]);
  });

  it("carries Noise frames as binary messages, both ways", () => {
    const context = setup();
    context.connection.connect();
    // Dropped while not open.
    context.connection.send(new Uint8Array([3]));
    context.socket().open();
    context.socket().text({ type: "status", status: "ready" });
    context.connection.send(new Uint8Array([3]));
    expect(context.socket().sent).toEqual([new Uint8Array([3])]);
    context.socket().receive(new Uint8Array([1, 2, 3]).buffer);
    expect(context.events.at(-1)).toEqual({ frame: [1, 2, 3] });
  });

  it("reads each status, an unknown one as null, and ignores other text", () => {
    const context = setup();
    context.connection.connect();
    context.socket().open();
    context.socket().text({ type: "unknown" });
    context.socket().text({ type: "ping" });
    context.socket().receive("not json");
    context.socket().text({ type: "status", status: "something_new" });
    expect(context.events).toEqual([{ status: null }]);
    context.socket().text({ type: "status", status: "ready" });
    expect(context.events).toEqual([{ status: null }, { status: "ready" }]);
  });

  it.each([0, 65_536])("drops a socket that sends a frame of %i bytes", async (size) => {
    const context = setup();
    context.connection.connect();
    const first = context.socket();
    first.open();
    first.text({ type: "status", status: "ready" });
    first.receive(new ArrayBuffer(size));
    expect(first.closedWith).toBe(1000);
    expect(context.events).toEqual([{ status: "ready" }, { disconnected: "closed" }]);
    await reconnectsAfter(context, 2_000);
  });

  it("reads a refused connection as unreachable, and reconnects from 2 s, backing off to 30 s", async () => {
    const context = setup();
    context.connection.connect();
    context.socket().refuse();
    expect(context.events).toEqual([{ disconnected: "unreachable" }]);
    for (const wait of [2_000, 4_000, 8_000, 16_000, 30_000, 30_000]) {
      await reconnectsAfter(context, wait);
      context.socket().refuse();
    }
    expect(context.events.every((it) => "disconnected" in it && it.disconnected === "unreachable")).toBe(true);
  });

  it("starts the backoff over once a session started", async () => {
    const context = setup();
    context.connection.connect();
    context.socket().refuse();
    await reconnectsAfter(context, 2_000);
    context.socket().refuse();
    await reconnectsAfter(context, 4_000);
    context.socket().open();
    context.socket().text({ type: "status", status: "ready" });
    context.connection.resetBackoff();
    context.socket().serverClose();
    await reconnectsAfter(context, 2_000);
  });

  it("reads an error without a close as the end, as when the CSP blocks the socket", async () => {
    const context = setup();
    context.connection.connect();
    const first = context.socket();
    first.error();
    expect(context.events).toEqual([{ disconnected: "unreachable" }]);
    expect(first.closedWith).toBe(1000);
    // The close that may come later is of the dropped socket.
    first.serverClose();
    expect(context.events).toHaveLength(1);
    await reconnectsAfter(context, 2_000);
  });

  it("reads a socket opened throws for as unreachable", async () => {
    const context = setup({ failOpen: true });
    context.connection.connect();
    expect(context.events).toEqual([{ disconnected: "unreachable" }]);
  });

  it("reads a close before any status as unreachable", () => {
    const context = setup();
    context.connection.connect();
    context.socket().open();
    context.socket().serverClose();
    expect(context.events).toEqual([{ disconnected: "unreachable" }]);
  });

  it("reads a close after ready as the session's end", () => {
    const context = setup();
    context.connection.connect();
    context.socket().open();
    context.socket().text({ type: "status", status: "ready" });
    context.socket().serverClose();
    expect(context.events).toEqual([{ status: "ready" }, { disconnected: "closed" }]);
  });

  it("reads a close after another status as that status", async () => {
    const context = setup();
    context.connection.connect();
    context.socket().open();
    context.socket().text({ type: "status", status: "integration_disabled" });
    context.socket().serverClose();
    expect(context.events).toEqual([{ status: "integration_disabled" }, { disconnected: "status" }]);
    await reconnectsAfter(context, 2_000);
  });

  it("gives up on a socket that doesn't open in 5 s", async () => {
    const context = setup();
    context.connection.connect();
    const first = context.socket();
    await vi.advanceTimersByTimeAsync(4_999);
    expect(context.events).toEqual([]);
    await vi.advanceTimersByTimeAsync(1);
    expect(context.events).toEqual([{ disconnected: "unreachable" }]);
    expect(first.closedWith).toBe(1000);
    // A late open is of the dropped socket.
    first.open();
    first.text({ type: "status", status: "ready" });
    expect(context.events).toHaveLength(1);
  });

  it("gives up on an open socket that sends no status in 35 s", async () => {
    const context = setup();
    context.connection.connect();
    await vi.advanceTimersByTimeAsync(4_000);
    context.socket().open();
    await vi.advanceTimersByTimeAsync(34_999);
    expect(context.events).toEqual([]);
    await vi.advanceTimersByTimeAsync(1);
    expect(context.events).toEqual([{ disconnected: "unreachable" }]);
  });

  it("keeps a socket that sent its status past both deadlines", async () => {
    const context = setup();
    context.connection.connect();
    context.socket().open();
    context.socket().text({ type: "status", status: "ready" });
    await vi.advanceTimersByTimeAsync(120_000);
    expect(context.events).toEqual([{ status: "ready" }]);
    expect(context.sockets).toHaveLength(1);
  });

  it("pings at the interval of the vectors", () => {
    expect(PING_INTERVAL_MS).toBe(webSocketVectors.control.ping_interval_seconds * 1000);
  });

  it("pings every 20 s and keeps the background alive, only while open", async () => {
    const keepAlive = vi.fn();
    const context = setup({ keepAlive });
    context.connection.connect();
    await vi.advanceTimersByTimeAsync(4_000);
    expect(keepAlive).not.toHaveBeenCalled();
    context.socket().open();
    context.socket().text({ type: "status", status: "ready" });
    await vi.advanceTimersByTimeAsync(19_999);
    expect(context.socket().texts).toEqual([]);
    await vi.advanceTimersByTimeAsync(1);
    expect(context.socket().texts).toEqual(['{"type":"ping"}']);
    expect(keepAlive).toHaveBeenCalledTimes(1);
    await vi.advanceTimersByTimeAsync(40_000);
    expect(context.socket().texts).toHaveLength(3);
    expect(keepAlive).toHaveBeenCalledTimes(3);

    context.connection.stop();
    await vi.advanceTimersByTimeAsync(60_000);
    expect(keepAlive).toHaveBeenCalledTimes(3);
  });

  it("ignores the events of a socket it replaced", async () => {
    const context = setup();
    context.connection.connect();
    const first = context.socket();
    first.open();
    first.text({ type: "status", status: "ready" });
    context.connection.restart();
    expect(first.closedWith).toBe(1000);
    await reconnectsAfter(context, 2_000);
    const events = context.events.length;
    first.text({ type: "status", status: "app_unavailable" });
    first.receive(new Uint8Array([1]).buffer);
    first.error();
    first.serverClose();
    await vi.advanceTimersByTimeAsync(0);
    expect(context.events).toHaveLength(events);
    expect(context.sockets).toHaveLength(2);
  });

  it("reconnects at once on request while it waits, and leaves an open socket alone", async () => {
    const context = setup();
    context.connection.connect();
    context.socket().refuse();
    context.connection.reconnectNow();
    expect(context.sockets).toHaveLength(2);
    context.connection.reconnectNow();
    expect(context.sockets).toHaveLength(2);
    context.socket().open();
    context.socket().text({ type: "status", status: "ready" });
    // The backoff's timer is gone.
    await vi.advanceTimersByTimeAsync(60_000);
    expect(context.sockets).toHaveLength(2);
  });

  it("doesn't reconnect once stopped, and reports no disconnect for it", async () => {
    const context = setup();
    context.connection.connect();
    const first = context.socket();
    first.open();
    first.text({ type: "status", status: "ready" });
    const events = context.events.length;
    context.connection.stop();
    expect(first.closedWith).toBe(1000);
    expect(context.events).toHaveLength(events);
    context.connection.reconnectNow();
    await vi.advanceTimersByTimeAsync(60_000);
    expect(context.sockets).toHaveLength(1);

    context.connection.connect();
    expect(context.sockets).toHaveLength(2);
    context.socket().refuse();
    context.connection.stop();
    await vi.advanceTimersByTimeAsync(60_000);
    expect(context.sockets).toHaveLength(2);

    context.connection.connect();
    const third = context.socket();
    context.connection.stop();
    expect(third.closedWith).toBe(1000);
    third.serverClose();
    await vi.advanceTimersByTimeAsync(60_000);
    expect(context.sockets).toHaveLength(3);
  });
});
