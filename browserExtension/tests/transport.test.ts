import { describe, expect, it } from "vitest";
import { parseHostMessage } from "../src/lib/transport/transport";
import { webSocketVectors } from "./support/vectors";

describe("parseHostMessage", () => {
  it("reads each status of the vectors", () => {
    for (const { text, status } of webSocketVectors.control.status) {
      expect(parseHostMessage(JSON.parse(text))).toEqual({ status });
    }
  });

  it("reads the native host's unverified_host", () => {
    expect(parseHostMessage({ type: "status", status: "unverified_host" })).toEqual({ status: "unverified_host" });
  });

  it("reads an unknown or malformed status as null", () => {
    expect(parseHostMessage({ type: "status", status: "unknown" })).toEqual({ status: null });
    expect(parseHostMessage({ type: "status", status: 1 })).toEqual({ status: null });
    expect(parseHostMessage({ type: "status" })).toEqual({ status: null });
  });

  it("ignores other messages", () => {
    expect(parseHostMessage({ type: "noise", data: "AA==" })).toBeUndefined();
    expect(parseHostMessage({ status: "ready" })).toBeUndefined();
    expect(parseHostMessage(["status", "ready"])).toBeUndefined();
    expect(parseHostMessage("status")).toBeUndefined();
    expect(parseHostMessage(null)).toBeUndefined();
  });
});
