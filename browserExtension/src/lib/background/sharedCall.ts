// One call in flight that callers join, such as the background's `unlock`:
// the app answers a second one with `busy`.
import { ProtocolError } from "../protocol/session";

/** The call in flight, which callers share; see [SharedCall.join]. */
interface Shared<T> {
  promise: Promise<T>;
  abort: AbortController;
  /** Callers with a signal that still wait. */
  waiters: number;
  /** A caller without a signal waits until the call settles. */
  held: boolean;
}

/** [promise], or `cancelled` once [signal] aborts, after calling [stop]. */
function unlessAborted<T>(promise: Promise<T>, signal: AbortSignal, stop: () => void): Promise<T> {
  return new Promise((resolve, reject) => {
    const abort = () => {
      stop();
      reject(new ProtocolError("cancelled"));
    };
    signal.addEventListener("abort", abort, { once: true });
    promise.then(resolve, reject).finally(() => signal.removeEventListener("abort", abort));
  });
}

export class SharedCall<T> {
  private shared: Shared<T> | null = null;

  /** [start] runs the call; its signal aborts once no caller waits. */
  constructor(private readonly start: (signal: AbortSignal) => Promise<T>) {}

  /**
   * Joins the call in flight, or starts one. Calls while one is in flight share it.
   *
   * A call with a [signal] stops waiting when it aborts, failing with
   * `cancelled`; once no caller waits, the call in flight is aborted. A call
   * without one waits until it settles.
   */
  join(signal?: AbortSignal): Promise<T> {
    if (signal?.aborted) return Promise.reject(new ProtocolError("cancelled"));
    let shared = this.shared;
    if (shared === null) {
      const abort = new AbortController();
      const started: Shared<T> = {
        promise: this.start(abort.signal).finally(() => {
          if (this.shared === started) this.shared = null;
        }),
        abort,
        waiters: 0,
        held: false,
      };
      // Callers that all stopped waiting don't see its failure.
      started.promise.catch(() => undefined);
      this.shared = shared = started;
    }
    if (signal === undefined) {
      shared.held = true;
      return shared.promise;
    }
    const waiting = shared;
    waiting.waiters++;
    return unlessAborted(waiting.promise, signal, () => {
      if (--waiting.waiters > 0 || waiting.held) return;
      // A later call starts again instead of sharing the aborted one.
      if (this.shared === waiting) this.shared = null;
      waiting.abort.abort();
    });
  }
}
