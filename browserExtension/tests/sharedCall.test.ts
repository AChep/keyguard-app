import { describe, expect, it, vi } from "vitest";
import { SharedCall } from "../src/lib/background/sharedCall";
import { ProtocolError } from "../src/lib/protocol/session";

const flush = () => new Promise((resolve) => setTimeout(resolve, 0));

/** A call the test settles by hand; `signals` holds the signal of each start. */
function manual() {
  const signals: AbortSignal[] = [];
  const settle: { resolve: (value: string) => void; reject: (error: Error) => void }[] = [];
  const call = new SharedCall<string>(
    (signal) =>
      new Promise((resolve, reject) => {
        signals.push(signal);
        settle.push({ resolve, reject });
      }),
  );
  return { call, signals, settle };
}

const cancelled = (error: unknown) => error instanceof ProtocolError && error.code === "cancelled";

describe("SharedCall", () => {
  it("shares one call between callers", async () => {
    const { call, signals, settle } = manual();
    const first = call.join();
    const second = call.join(new AbortController().signal);
    expect(signals).toHaveLength(1);
    settle[0]!.resolve("done");
    await expect(first).resolves.toBe("done");
    await expect(second).resolves.toBe("done");
    // A settled call is forgotten: the next join starts anew.
    void call.join();
    expect(signals).toHaveLength(2);
  });

  it("keeps a held call running after callers with a signal abort", async () => {
    const { call, signals, settle } = manual();
    const waiter = new AbortController();
    const held = call.join();
    const waiting = call.join(waiter.signal);
    waiter.abort();
    await expect(waiting).rejects.toSatisfy(cancelled);
    expect(signals[0]!.aborted).toBe(false);
    // Still in flight: a later join shares it.
    const later = call.join();
    expect(signals).toHaveLength(1);
    settle[0]!.resolve("done");
    await expect(held).resolves.toBe("done");
    await expect(later).resolves.toBe("done");
  });

  it("aborts once no caller waits, and a later join starts anew", async () => {
    const { call, signals } = manual();
    const a = new AbortController();
    const b = new AbortController();
    const first = call.join(a.signal);
    const second = call.join(b.signal);
    a.abort();
    await expect(first).rejects.toSatisfy(cancelled);
    expect(signals[0]!.aborted).toBe(false);
    b.abort();
    await expect(second).rejects.toSatisfy(cancelled);
    expect(signals[0]!.aborted).toBe(true);
    void call.join(new AbortController().signal);
    expect(signals).toHaveLength(2);
    expect(signals[1]!.aborted).toBe(false);
  });

  it("rejects an already aborted signal without starting a call", async () => {
    const { call, signals } = manual();
    const aborted = new AbortController();
    aborted.abort();
    await expect(call.join(aborted.signal)).rejects.toSatisfy(cancelled);
    expect(signals).toHaveLength(0);
  });

  it("swallows the failure of a call nobody waits on", async () => {
    const unhandled = vi.fn();
    process.on("unhandledRejection", unhandled);
    try {
      const { call, settle } = manual();
      const waiter = new AbortController();
      const waiting = call.join(waiter.signal);
      waiter.abort();
      await expect(waiting).rejects.toSatisfy(cancelled);
      settle[0]!.reject(new Error("failed"));
      await flush();
      await flush();
      expect(unhandled).not.toHaveBeenCalled();
    } finally {
      process.off("unhandledRejection", unhandled);
    }
  });
});
