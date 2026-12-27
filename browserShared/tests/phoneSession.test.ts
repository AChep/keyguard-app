import { readFileSync } from "node:fs";
import { VERSIONS, decode } from "../src/sharing/protocol";
import { afterEach, beforeAll, describe, expect, it, vi } from "vitest";
import { shareRoom, type ShareChannel, type ShareStage } from "../src/sharing/channel";
import { PhoneSession } from "../src/sharing/fill";
import { NoisePattern } from "../src/generated/proto/native_crypto_pb";
import { WebReceiver } from "../src/sharing/receive";
import { NoiseTransport, type NativeCryptoNoise } from "../src/crypto/noise";
import { loadNoise } from "../src/crypto/wasm";
import { pairingCode, pairingCommit } from "../src/crypto/pairing";
import { concatBytes, fromBase64, fromHex, randomBytes, utf8 } from "../src/bytes";

let noise: NativeCryptoNoise;
const cleanup: (() => void)[] = [];
beforeAll(async () => {
  noise = await loadNoise();
});
afterEach(() => {
  cleanup.splice(0).forEach((close) => close());
  vi.restoreAllMocks();
  vi.useRealTimers();
});

function phone(changed: () => void = () => {}) {
  return new PhoneSession(noise, changed, () => {});
}

const welcome = { t: "welcome", v: 1, features: ["room-forward"], limits: { maxMessageBytes: 65536 } };

// Keep polling the in-memory relay from advancing fake clocks by 50 ms per attempt.
function waitForRelay(assertion: () => void) {
  return vi.waitFor(assertion, { interval: 1 });
}

function waitForStage(session: ShareChannel, stage: ShareStage) {
  return waitForRelay(() => expect(session.status.stage).toBe(stage));
}

async function openSocket(session: ShareChannel) {
  const out: (string | Uint8Array)[] = [];
  const socket = {
    send: (message: string | Uint8Array) => out.push(message),
    readyState: 1,
    bufferedAmount: 0,
    close: vi.fn(),
  } as unknown as WebSocket;
  cleanup.push(() => session.end());
  await session.open(() => socket);
  const receive = (data: unknown) => socket.onmessage!.call(socket, { data } as MessageEvent);
  const control = (message: unknown) => receive(JSON.stringify(message));
  return { socket, out, receive, control };
}

async function joinRoom(session: ShareChannel) {
  const relay = await openSocket(session);
  relay.control(welcome);
  await waitForRelay(() => expect(relay.out.length).toBe(1));
  const { room } = JSON.parse(relay.out.shift() as string);
  return { ...relay, room };
}

async function invite<T extends ShareChannel>(session: T) {
  const { socket, out, receive, control, room } = await joinRoom(session);
  control({ t: "joined", room, peers: [] });
  await waitForStage(session, "scan");
  const peer = "01".repeat(16);
  const header = concatBytes(Uint8Array.of(3), fromHex(room), fromHex(peer));
  const write = (data: Uint8Array) => receive(concatBytes(header, data).buffer);
  const read = async () => {
    await waitForRelay(() => expect(out.length).toBeGreaterThan(0));
    const frame = out.shift() as Uint8Array;
    expect(frame.slice(0, 49)).toEqual(header);
    return frame.slice(49);
  };
  return {
    session,
    socket,
    out,
    room,
    receive,
    join: () => control({ t: "presence", state: "join", room, peer }),
    write,
    read,
  };
}

async function unnegotiated<T extends ShareChannel>(session: T, expected: "B1" | "W1") {
  const { socket, out, room, join, write, read } = await invite(session);
  const purpose = expected === "B1" ? "share" : "web";
  const profileName = expected === "B1" ? "browser-fill" : "web-item";
  const [version, profile, expiry, key, secret] = session.status.invitation!.split(":");
  expect([version, profile]).toEqual(["KGS1", expected]);
  const psk = fromBase64(secret!)!;
  expect(await shareRoom(psk, expected)).toBe(room);
  expect(await shareRoom(psk, expected === "B1" ? "W1" : "B1")).not.toBe(room);
  const app = noise.generateKeyPair();
  const initiator = noise.xx({
    pattern: NoisePattern.XX_HFS_PSK3,
    initiator: true,
    localPrivateKey: app.privateKey,
    psk,
    prologue: utf8("keyguard-share/" + profileName + "/v1/4/phone-initiator/" + expiry + "/" + room),
  });
  cleanup.push(() => initiator.close());
  join();
  write(Uint8Array.of(4));
  write(initiator.writeMessage());
  expect(initiator.readMessage(await read())).toHaveLength(0);
  expect(initiator.remoteStaticKey()).toEqual(fromBase64(key!));
  write(initiator.writeMessage());
  const handshakeHash = initiator.handshakeHash();
  const transport = initiator.intoTransport();
  cleanup.push(() => transport.close());
  const commitment = transport.readMessage(await read());
  const appNonce = randomBytes(32);
  write(transport.writeMessage(appNonce));
  const extensionNonce = transport.readMessage(await read());
  expect(await pairingCommit(extensionNonce, purpose)).toEqual(commitment);
  const { code } = await pairingCode({
    purpose,
    appPublicKey: app.publicKey,
    extensionPublicKey: fromBase64(key!)!,
    handshakeHash,
    appNonce,
    extensionNonce,
  });
  expect(session.status.invitation).toBeUndefined();
  const send = (data: object) =>
    write(transport.writeMessage(data instanceof Uint8Array ? data : utf8(JSON.stringify(data))));
  const next = async () => JSON.parse(new TextDecoder().decode(transport.readMessage(await read())));
  const limits =
    expected === "W1" ? { limits: { fields: 512, files: 5, fileBytes: 10485760, manifestBytes: 262144 } } : {};
  const offer = await next();
  expect(offer).toEqual({
    type: "hello",
    profile: expected,
    min: 1,
    version: 1,
    capabilities: [],
    ...limits,
  });
  expect(session.status.stage).toBe("connecting");
  const agreement = { type: "hello_ack", profile: expected, version: 1, capabilities: [], ...limits };
  return { session, code, send, next, socket, out, agreement, offer };
}

async function handshake<T extends ShareChannel>(session: T, expected: "B1" | "W1") {
  const peer = await unnegotiated(session, expected);
  peer.send(peer.agreement);
  await waitForStage(session, "code");
  return peer;
}

async function connected(changed?: () => void) {
  const peer = await handshake(phone(changed), "B1");
  peer.session.confirm(peer.code);
  expect(await peer.next()).toEqual({ type: "verified" });
  peer.send({ type: "ready" });
  await waitForStage(peer.session, "ready");
  return peer;
}

it.each([{ features: [] }, { limits: { maxMessageBytes: 16432 } }])(
  "fails before showing an invitation on an incompatible relay %j",
  async (invalid) => {
    const session = phone();
    const { control } = await openSocket(session);
    control({ ...welcome, ...invalid });
    await waitForStage(session, "failed");
    expect(session.status.invitation).toBeUndefined();
  },
);

it("rejects an occupied room and a record with the wrong relay header", async () => {
  const occupied = phone();
  const { room, control } = await joinRoom(occupied);
  control({ t: "joined", room, peers: ["01".repeat(16)] });
  await waitForStage(occupied, "failed");
  const wrong = await invite(phone());
  wrong.join();
  const otherPeer = new Uint8Array(16).fill(2);
  wrong.receive(concatBytes(Uint8Array.of(3), fromHex(wrong.room), otherPeer, Uint8Array.of(4)).buffer);
  await waitForStage(wrong.session, "failed");
});

it.each([
  { reason: "an unsupported number", bytes: Uint8Array.of(5) },
  { reason: "a trailing byte", bytes: Uint8Array.of(4, 0) },
])("rejects a suite message with $reason", async ({ bytes }) => {
  const { session, join, write } = await invite(phone());
  join();
  write(bytes);
  await waitForStage(session, "failed");
});

it("terminates when the relay queue exceeds eight messages", async () => {
  const session = phone();
  const { control } = await openSocket(session);
  for (let i = 0; i < 8; i++) control({ t: "pong" });
  expect(session.signal.aborted).toBe(false);
  control({ t: "pong" });
  expect(session.status.stage).toBe("failed");
});

it("ends an active session without an authenticated heartbeat", async () => {
  vi.useFakeTimers();
  const { session, next } = await connected();
  vi.advanceTimersByTime(10_000);
  expect(await next()).toEqual({ type: "ping" });
  expect(session.status.stage).toBe("ready");
  vi.advanceTimersByTime(21_000);
  expect(session.status.stage).toBe("failed");
});

it("opens a single socket even when two attempts overlap", async () => {
  const session = phone();
  cleanup.push(() => session.end());
  const socket = { close: vi.fn() } as unknown as WebSocket;
  const connect = vi.fn(() => socket);
  const first = session.open(connect);
  await expect(session.open(connect)).rejects.toThrow();
  await first;
  expect(connect).toHaveBeenCalledTimes(1);
  session.end();
  expect(socket.close).toHaveBeenCalledTimes(1);
});

it("ends the session when the socket factory fails or cancels synchronously", async () => {
  const failed = phone();
  const error = new Error("Connection failed");
  await expect(
    failed.open(() => {
      throw error;
    }),
  ).rejects.toBe(error);
  expect(failed.status.stage).toBe("failed");
  const canceled = phone();
  const socket = { close: vi.fn() } as unknown as WebSocket;
  await canceled.open(() => {
    canceled.end();
    return socket;
  });
  expect(socket.close).toHaveBeenCalledOnce();
  expect(canceled.status.stage).toBe("ended");
});

it.each([{ type: "transfer_start", manifestBytes: 10 }, { type: "unexpected" }])(
  "rejects %s before the phone starts preparing",
  async (invalid) => {
    const deliver = vi.fn();
    const session = new WebReceiver(noise, () => {}, deliver);
    const { send, next, code } = await handshake(session, "W1");
    session.confirm(code);
    expect(await next()).toEqual({ type: "verified" });
    send({ type: "ready" });
    send(invalid);
    await waitForStage(session, "failed");
    expect(deliver).not.toHaveBeenCalled();
  },
);

it.each(["transport", "notification"])(
  "delivers the acknowledged item if the terminal %s callback fails",
  async (failure) => {
    vi.useFakeTimers();
    const deliver = vi.fn();
    const changed = vi.fn();
    const session = new WebReceiver(noise, changed, deliver);
    const { send, next, code, socket } = await handshake(session, "W1");
    session.confirm(code);
    expect(await next()).toEqual({ type: "verified" });
    const item = { fields: [{ label: "Name", value: "alice" }], files: [] };
    const manifest = utf8(JSON.stringify(item));
    send({ type: "ready" });
    await waitForStage(session, "ready");
    expect(session.status.seconds).toBe(180);
    vi.setSystemTime(Date.now() + 10_000);
    expect(session.status.seconds).toBe(170);
    send({ type: "preparing" });
    await waitForStage(session, "pending");
    expect(session.status.seconds).toBe(180);
    send({ type: "transfer_start", manifestBytes: manifest.length });
    send(concatBytes(new Uint8Array(4), manifest));
    expect(await next()).toEqual({ type: "ack", bytes: manifest.length });
    changed.mockClear();
    if (failure === "transport") {
      const close = NoiseTransport.prototype.close;
      vi.spyOn(NoiseTransport.prototype, "close").mockImplementationOnce(function (this: NoiseTransport) {
        close.call(this);
        throw new Error("Failed to close transport");
      });
    } else {
      changed.mockImplementation(() => {
        if (session.status.stage === "ended") throw new Error("Failed to notify host");
      });
    }
    send({ type: "finish" });
    expect(await next()).toEqual({ type: "received" });
    expect(await next()).toEqual({ type: "end" });
    expect(socket.close).toHaveBeenCalledOnce();
    expect(changed).toHaveBeenCalled();
    expect(session.status.stage).toBe("ended");
    expect(deliver).toHaveBeenCalledExactlyOnceWith(item);
  },
);

describe("temporary phone session", () => {
  const fields = { username: true, password: false };
  const site = "https://login.example/";
  it("rejects invalid page URLs and empty requests without spending a request ID or ending access", async () => {
    const { session, next, send } = await connected();
    const signal = new AbortController().signal;
    for (const url of [
      "http://example.org/",
      "https://example.org",
      "https://user:secret@example.org/sign-in",
      "https://[::1]/",
      "https://example.org./",
      "https://example.org:443/",
      "https://example.org:99999/",
      "https://" + "a".repeat(260) + "/",
      "https://login.example/".padEnd(8193, "x"),
    ]) {
      await expect(session.request(url, fields, signal)).rejects.toThrow();
    }
    await expect(session.request(site, { username: false, password: false }, signal)).rejects.toThrow();
    expect(session.status.stage).toBe("ready");
    const url = "https://login.example:8443/".padEnd(8192, "x");
    const result = session.request(url, fields, signal);
    expect(await next()).toEqual({ type: "fill", id: 1, url, fields: ["username"] });
    send({ type: "fill_result", id: 1, remaining: 0, values: { username: "alice", password: null } });
    await expect(result).resolves.toEqual({ username: "alice" });
    session.delivered();
  });
  it("rejects a request canceled synchronously by the pending notification", async () => {
    const abort = new AbortController();
    const changed = vi.fn();
    const { session } = await connected(changed);
    changed.mockImplementation(() => {
      if (session.status.stage === "pending") abort.abort();
    });
    await expect(session.request(site, fields, abort.signal)).rejects.toThrow("Phone unavailable");
    expect(session.status.stage).toBe("ended");
  });
  it("exchanges a single minimal fill through the real Wasm transport", async () => {
    const { session, send, next } = await connected();
    const response = session.request(site, fields, new AbortController().signal);
    expect(await next()).toEqual({ type: "fill", id: 1, url: site, fields: ["username"] });
    send({ type: "fill_result", id: 1, remaining: 0, values: { username: "alice", password: null } });
    expect(await response).toEqual({ username: "alice" });
    session.delivered();
    expect(await next()).toEqual({ type: "end" });
    expect(session.signal.aborted).toBe(true);
    await expect(session.request(site, fields, new AbortController().signal)).rejects.toThrow();
  });
  it("checks the deadline before encrypting confirmation and closes on failure", async () => {
    vi.useFakeTimers();
    const { session, code, socket } = await handshake(phone(), "B1");
    const write = vi.spyOn(NoiseTransport.prototype, "writeMessage");
    vi.setSystemTime(Date.now() + 120_001);
    expect(() => session.confirm(code)).toThrow();
    expect(write).not.toHaveBeenCalledWith(utf8('{"type":"verified"}'));
    expect(session.status.stage).toBe("failed");
    expect(socket.close).toHaveBeenCalledOnce();
  });
  it("ends a session immediately if confirmation cannot be sent", async () => {
    const { session, code, socket } = await handshake(phone(), "B1");
    Object.defineProperty(socket, "bufferedAmount", { value: 65_536 });
    expect(() => session.confirm(code)).toThrow();
    expect(session.status.stage).toBe("failed");
    expect(socket.close).toHaveBeenCalledOnce();
  });
  it("terminates on a wrong code or another peer", async () => {
    const { session, code } = await handshake(phone(), "B1");
    session.confirm(code === "000000" ? "111111" : "000000");
    expect(session.status.stage).toBe("failed");
    const another = await invite(phone());
    another.join();
    another.join();
    await waitForStage(another.session, "failed");
  });
  it("rejects unrequested fields and stale results", async () => {
    for (const result of [
      { id: 1, password: "unrequested" },
      { id: 2, password: null },
    ]) {
      const { session, send, next } = await connected();
      const response = session.request(site, fields, new AbortController().signal);
      await next();
      send({
        type: "fill_result",
        id: result.id,
        values: { username: "alice", password: result.password },
        remaining: 0,
      });
      await expect(response).rejects.toThrow();
      expect(session.signal.aborted).toBe(true);
    }
  });
  it("cancels a request while the owner is reviewing it", async () => {
    const { session, next } = await connected();
    const signal = new AbortController();
    const response = session.request(site, fields, signal.signal);
    await next();
    signal.abort();
    await expect(response).rejects.toThrow();
    expect(session.signal.aborted).toBe(true);
  });
  async function nearlyExpiredReview() {
    vi.useFakeTimers();
    const { session, send, next } = await connected();
    expect(session.deadlineKind).toBe("setup");
    const response = session.request(site, fields, new AbortController().signal);
    expect(session.deadlineKind).toBe("review");
    await next();
    for (let i = 0; i < 5; i++) {
      await vi.advanceTimersByTimeAsync(10_000);
      expect(await next()).toEqual({ type: "ping" });
      send({ type: "pong" });
    }
    await vi.advanceTimersByTimeAsync(9000);
    expect(session.status.stage).toBe("pending");
    return { session, send, response };
  }

  it("keeps the one-minute review limit despite heartbeats and a premature delivery callback", async () => {
    const { session, response } = await nearlyExpiredReview();
    const rejected = expect(response).rejects.toThrow("Phone unavailable");
    session.delivered();
    expect(session.status.stage).toBe("pending");
    await vi.advanceTimersByTimeAsync(2000);
    expect(session.status.stage).toBe("failed");
    await rejected;
  });
  it.each([
    { remaining: 0, after: "ended" },
    { remaining: 300_000, after: "ready" },
  ])(
    "allows document checks after a last-second approval with $remaining ms remaining",
    async ({ remaining, after }) => {
      const { session, send, response } = await nearlyExpiredReview();
      send({ type: "fill_result", id: 1, values: { username: "alice", password: null }, remaining });
      await response;
      expect(session.deadlineKind).toBe(remaining ? "access" : "setup");
      await vi.advanceTimersByTimeAsync(2000);
      expect(session.status.stage).toBe("pending");
      expect(() => session.ensureLive()).not.toThrow();
      session.delivered();
      expect(session.status.stage).toBe(after);
    },
  );
  it("keeps a delayed reply from making a retry arrive too soon at the phone", async () => {
    vi.useFakeTimers();
    const { session, send, next, out } = await connected();
    const signal = new AbortController().signal;
    const first = session.request(site, fields, signal);
    expect((await next()).id).toBe(1);
    vi.setSystemTime(Date.now() + 500);
    send({ type: "fill_result", id: 1, values: { username: "alice", password: null }, remaining: 5000 });
    await first;
    session.delivered();
    const reply = Date.now();

    vi.setSystemTime(reply + 1600);
    const early = session.request(site, fields, signal).catch((error: unknown) => error);
    expect(out).toHaveLength(0);
    expect(await early).toBeInstanceOf(Error);
    expect(session.status.stage).toBe("ready");
    vi.setSystemTime(reply + 2000);
    const second = session.request(site, fields, signal);
    // The five-second grant expires sooner than the next review window.
    expect(session.deadlineKind).toBe("access");
    expect((await next()).id).toBe(2);
    send({ type: "fill_result", id: 2, values: { username: null, password: null }, remaining: 300000 });
    await second;
    session.delivered();
    vi.setSystemTime(reply + 5000);
    expect(() => session.ensureLive()).toThrow();
  });
  it("rejects an expired grant before a timer or heartbeat timeout", async () => {
    vi.useFakeTimers();
    const { session, send, next, out } = await connected();
    const response = session.request(site, fields, new AbortController().signal);
    await next();
    send({ type: "fill_result", id: 1, values: { username: "alice", password: null }, remaining: 5000 });
    await response;
    session.delivered();
    expect(session.status.stage).toBe("ready");
    expect(out).toHaveLength(0);
    const reply = Date.now();
    vi.setSystemTime(reply + 4999);
    expect(() => session.ensureLive()).not.toThrow();
    vi.setSystemTime(reply + 5000);
    expect(() => session.ensureLive()).toThrow();
  });
});

describe("encrypted sharing negotiation", () => {
  it.each([
    { reply: { version: 2 }, code: "unsupported_version" },
    { reply: { version: 0 }, code: "unsupported_version" },
    { reply: { profile: "W1" }, code: "invalid_request" },
    { reply: { capabilities: ["otp"] }, code: "invalid_request" },
    { reply: { type: "ready" }, code: "invalid_request" },
    { reply: { permission: true }, code: "invalid_request" },
    { reply: { limits: {} }, code: "invalid_request" },
  ])("refuses $reply before displaying a code", async ({ reply, code }) => {
    const peer = await unnegotiated(phone(), "B1");
    peer.send({ ...peer.agreement, ...reply });
    await waitForStage(peer.session, "failed");
    expect(await peer.next()).toEqual({ type: "error", code });
  });

  it("never accepts a second hello, even after verification", async () => {
    const peer = await connected();
    peer.send(peer.agreement);
    await waitForStage(peer.session, "failed");
  });

  it("enforces the agreed receiver limit before allocation", async () => {
    const deliver = vi.fn();
    const session = new WebReceiver(noise, () => {}, deliver);
    const peer = await unnegotiated(session, "W1");
    peer.send({ ...peer.agreement, limits: { ...peer.agreement.limits, manifestBytes: 20 } });
    await waitForStage(session, "code");
    session.confirm(peer.code);
    await peer.next();
    peer.send({ type: "ready" });
    peer.send({ type: "preparing" });
    peer.send({ type: "transfer_start", manifestBytes: 21 });
    await waitForStage(session, "failed");
    expect(await peer.next()).toEqual({ type: "error", code: "limit_exceeded" });
    expect(deliver).not.toHaveBeenCalled();
  });
});

function fixture(name: string) {
  return JSON.parse(
    readFileSync(new URL("../../feature/vault-sharing/protocol/" + name + ".json", import.meta.url), "utf8"),
  );
}

const snapshots = [
  { name: "current", B1: fixture("fixtures/B1"), W1: fixture("fixtures/W1"), control: fixture("fixtures/control") },
  ...Array.from({ length: VERSIONS.version - VERSIONS.min + 1 }, (_, i) => {
    const name = "v" + (VERSIONS.min + i);
    return { name, ...fixture("compatibility/" + name) };
  }),
];

describe.each(snapshots)("sharing fixtures $name", ({ B1, W1, control }) => {
  it("sends the full URL and accepts approved and unavailable responses", async () => {
    for (const answer of [B1.response, B1.unavailable]) {
      const session = phone();
      const peer = await unnegotiated(session, "B1");
      expect(peer.offer).toEqual(B1.hello);
      peer.send(B1.agreement);
      await waitForStage(session, "code");
      session.confirm(peer.code);
      expect(await peer.next()).toEqual(control.commands[0]);
      peer.send(control.commands[1]);
      await waitForStage(session, "ready");
      const pending = session.request(
        "https://login.example/sign-in?account=work#login",
        { username: true, password: true },
        new AbortController().signal,
      );
      expect(await peer.next()).toEqual(B1.request);
      peer.send(answer);
      expect(await pending).toEqual(
        answer === B1.response
          ? { username: "alice", password: "synthetic" }
          : { username: undefined, password: undefined },
      );
      session.delivered();
      expect(await peer.next()).toEqual(control.commands[4]);
    }
  });

  it("replays the web manifest, data, cumulative acknowledgements and receipt", async () => {
    const deliver = vi.fn();
    const session = new WebReceiver(noise, () => {}, deliver);
    const peer = await unnegotiated(session, "W1");
    expect(peer.offer).toEqual(W1.hello);
    peer.send(W1.agreement);
    await waitForStage(session, "code");
    session.confirm(peer.code);
    expect(await peer.next()).toEqual(control.commands[0]);
    peer.send(control.commands[1]);
    peer.send(control.commands[5]);
    peer.send(W1.start);
    peer.send(concatBytes(new Uint8Array(4), utf8(JSON.stringify(W1.manifest))));
    expect(await peer.next()).toEqual(W1.metadataAck);
    peer.send(fromHex(W1.packet));
    expect(await peer.next()).toEqual(W1.fileAck);
    peer.send(control.commands[6]);
    expect(await peer.next()).toEqual(control.commands[7]);
    expect(deliver).toHaveBeenCalledExactlyOnceWith({
      fields: W1.manifest.fields,
      files: [{ name: "sample.bin", data: Uint8Array.of(1, 2, 3) }],
    });
  });

  it("accepts only the documented error codes as peer termination", () => {
    for (const message of control.errors) {
      expect(() => decode(utf8(JSON.stringify(message)))).toThrow("Sharing peer ended the session");
    }
    for (const message of [
      { type: "error", code: "timeout" },
      { ...control.errors[0], reason: "timeout" },
    ]) {
      expect(() => decode(utf8(JSON.stringify(message)))).toThrow("Invalid sharing session");
    }
  });
});
