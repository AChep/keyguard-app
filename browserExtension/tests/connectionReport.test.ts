import { describe, expect, it } from "vitest";
import { NativeCryptoError } from "@keyguard/browser-shared/noise";
import { connectionReport, failureDetail, protocolFailure } from "../src/lib/background/connectionReport";
import { PairingStorageError } from "../src/lib/pairing/store";
import { ProtocolError } from "../src/lib/protocol/session";

describe("connection reports", () => {
  it("includes the operation and exception, omitting the database error message", () => {
    const cause = new DOMException("Private profile path", "QuotaExceededError");
    const detail = failureDetail("prepare", new PairingStorageError("write", cause));
    const report = connectionReport(
      { kind: "protocol_error", reason: "storage", detail },
      "websocket",
      "Firefox",
      "4.0.0",
    );
    expect(report).toBe("Keyguard 4.0.0 · Firefox\nwebsocket / storage\nIndexedDB.write: QuotaExceededError");
  });

  it.each([
    ["A mutation operation was attempted on a database that did not allow mutations.", "private_browsing"],
    // Another InvalidStateError: private browsing isn't to blame.
    ["Can't start a transaction on a closed database", "storage"],
  ] as const)("tells permanent private browsing from other storage failures: %s", (message, reason) => {
    const error = new PairingStorageError("read", new DOMException(message, "InvalidStateError"));
    expect(protocolFailure("prepare", error)).toEqual({
      kind: "protocol_error",
      reason,
      detail: "IndexedDB.read: InvalidStateError",
    });
  });

  it("reports the crypto operation and code", () => {
    const failure = new NativeCryptoError("noise_handshake_read", "AUTHENTICATION_FAILED");
    expect(failureDetail("handshake", failure)).toContain("operation=noise_handshake_read, code=AUTHENTICATION_FAILED");
  });

  it("keeps arbitrary exception names, messages, stack traces and peer codes out of reports", () => {
    const error = new Error("moz-extension://private-profile/file.wasm");
    error.name = "private-name";
    expect(failureDetail("loadNoise", error)).toBe("loadNoise: Error");
    expect(failureDetail("hello", new ProtocolError("private-value"))).toBe("hello: ProtocolError");
    expect(failureDetail("hello", new ProtocolError("not_allowed"))).toBe("hello: not_allowed");
  });

  it("never includes a pairing code or offers reports on successful sessions", () => {
    expect(
      connectionReport(
        { kind: "not_paired", pairing: { phase: "confirm", code: "123456", matched: false }, webSocket: true },
        "websocket",
        "Firefox",
        "4.0.0",
      ),
    ).toBeUndefined();
    expect(connectionReport({ kind: "unlocked" }, "native", "Firefox", "4.0.0")).toBeUndefined();
  });
});
