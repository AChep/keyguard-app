import { ShareChannel } from "./channel";
import { check, exact, type Control } from "./protocol";
import type { NativeCryptoNoise } from "../crypto/noise";

export type { ShareStatus, ShareStage } from "./channel";
const REVIEW = 60_000;
const GRANT = 300_000;
const REQUEST_INTERVAL = 2000;
// Match ShareMessage.Fill before spending a request ID. The phone ends the session on invalid input.
const ORIGIN = /^https:\/\/[a-z0-9-]+(?:\.[a-z0-9-]+)*(?::[1-9][0-9]{0,4})?$/;
export interface PhoneFields {
  username: boolean;
  password: boolean;
}
export interface PhoneValues {
  username?: string;
  password?: string;
}

interface Pending {
  resolve: (values: PhoneValues) => void;
  reject: () => void;
  fields: PhoneFields;
}

export class PhoneSession extends ShareChannel {
  private sequence = 0;
  private nextRequest = 0;
  private pending?: Pending;
  private timed = false;
  private last = false;

  constructor(noise: NativeCryptoNoise, changed: () => void, keepAlive: () => void) {
    super("B1", noise, changed, keepAlive);
  }

  /** The local deadline behind status.seconds, including a shorter prompt inside a grant. */
  get deadlineKind(): "setup" | "review" | "access" {
    if (this.reviewDeadline < this.deadline) return "review";
    return this.timed ? "access" : "setup";
  }

  protected cleanup() {
    this.pending?.reject();
    this.pending = undefined;
  }

  async request(url: string, { username, password }: PhoneFields, signal: AbortSignal): Promise<PhoneValues> {
    this.ensureLive();
    check(this.stage === "ready" && !this.pending && this.elapsed() >= this.nextRequest && !signal.aborted);
    const { origin, href } = new URL(url);
    check(origin.length <= 267 && ORIGIN.test(origin));
    // A complete browser URL, without user information or normalization.
    check(url === href && url.startsWith(origin + "/"));
    check(url.length <= 8192 && /^[!-~]+$/.test(url) && !/["\\]/.test(url));
    check(username || password);
    this.stage = "pending";
    this.reviewDeadline = this.elapsed() + REVIEW;
    const cancel = () => this.end();
    signal.addEventListener("abort", cancel);
    try {
      return await new Promise<PhoneValues>((resolve, reject) => {
        this.pending = {
          resolve,
          reject: () => reject(new Error("Phone unavailable")),
          fields: { username, password },
        };
        const requested: ("username" | "password")[] = [];
        if (username) requested.push("username");
        if (password) requested.push("password");
        this.write({ type: "fill", id: ++this.sequence, url, fields: requested });
        this.changed();
      });
    } catch (error) {
      this.end(true);
      throw error;
    } finally {
      signal.removeEventListener("abort", cancel);
    }
  }

  protected message(message: Control) {
    if (message.type === "ready") {
      exact(message, ["type"], true);
      check(this.stage === "confirm");
      this.stage = "ready";
      this.changed();
      return;
    }
    check(this.stage === "pending" && this.pending);
    check(message.type === "fill_result");
    exact(message, ["type", "id", "remaining", "values"], true);
    const { id, remaining, values } = message;
    exact(values, ["username", "password"]);
    const { username, password } = values;
    check(
      id === this.sequence &&
        typeof remaining === "number" &&
        Number.isSafeInteger(remaining) &&
        remaining >= 0 &&
        remaining <= GRANT,
    );
    const { fields, resolve } = this.pending;
    check(
      (username === null || (fields.username && typeof username === "string")) &&
        (password === null || (fields.password && typeof password === "string")),
    );
    this.pending = undefined;
    // The review is over. The session deadline still bounds the document check and fill.
    this.reviewDeadline = Infinity;
    this.last = remaining === 0;
    if (!this.last) {
      const now = this.elapsed();
      // Only the reply proves the phone has started its own request interval.
      this.nextRequest = now + REQUEST_INTERVAL;
      const until = now + remaining;
      this.deadline = this.timed ? Math.min(this.deadline, until) : until;
      this.timed = true;
    }
    resolve({ username: username ?? undefined, password: password ?? undefined });
  }

  delivered() {
    // Only a resolved request is waiting for the host to finish the fill.
    if (this.stage !== "pending" || this.pending) return;
    if (this.last) return this.end();
    this.stage = "ready";
    this.changed();
  }
}
