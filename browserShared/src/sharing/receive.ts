import type { NativeCryptoNoise } from "../crypto/noise";
import { toHex } from "../bytes";
import { ShareChannel } from "./channel";
import { check, decodeText, exact, type Control, type WebLimits, WEB_LIMITS, Violation } from "./protocol";

export type { ShareStatus, ShareStage } from "./channel";

const CHUNK = 15 * 1024;
const WINDOW = 4;
const PHASE_MS = 180_000;

interface Field {
  label: string;
  value: string;
}
interface FileInfo {
  name: string;
  size: number;
  sha256: string;
}
interface Manifest {
  fields: Field[];
  files: FileInfo[];
}
export interface Received {
  fields: Field[];
  files: { name: string; data: Uint8Array<ArrayBuffer> }[];
}

function parse(data: Uint8Array, limits: WebLimits): Manifest {
  const manifest = JSON.parse(decodeText(data)) as Manifest;
  exact(manifest, ["fields", "files"], true);
  const { fields, files } = manifest;
  check(Array.isArray(fields) && Array.isArray(files));
  if (fields.length > limits.fields || files.length > limits.files) throw new Violation("limit_exceeded");
  check(fields.length + files.length > 0);
  for (const field of fields) {
    exact(field, ["label", "value"], true);
    check(typeof field.label === "string" && typeof field.value === "string");
  }
  let total = 0;
  for (const file of files) {
    exact(file, ["name", "size", "sha256"], true);
    check(typeof file.name === "string" && typeof file.sha256 === "string" && /^[0-9a-f]{64}$/.test(file.sha256));
    check(Number.isSafeInteger(file.size) && file.size >= 0);
    if (file.size > limits.fileBytes - total) throw new Violation("limit_exceeded");
    total += file.size;
  }
  return { fields, files };
}

/** W1 is a push. Ordinal zero is the manifest, followed by its files in order. */
export class IncomingItem {
  private manifest?: Manifest;
  private files: Received["files"] = [];
  private buffer: Uint8Array<ArrayBuffer>;
  private ordinal = 0;
  private offset = 0;
  private window = 0;
  private received = 0;
  private total = 0;
  private closed = false;

  constructor(
    size: number,
    private readonly limits = WEB_LIMITS,
  ) {
    check(Number.isSafeInteger(size) && size > 0);
    if (size > limits.manifestBytes) throw new Violation("limit_exceeded");
    this.buffer = new Uint8Array(size);
  }

  get progress() {
    return this.total > 0 ? Math.floor((100 * this.received) / this.total) : undefined;
  }

  async accept(data: Uint8Array): Promise<number | undefined> {
    check(!this.closed && data.length > 4 && data[0] === this.ordinal);
    check(!this.manifest || this.ordinal <= this.manifest.files.length);
    const offset = data[1]! * 65536 + data[2]! * 256 + data[3]!;
    const chunk = data.subarray(4);
    check(offset === this.offset && chunk.length === Math.min(CHUNK, this.buffer.length - offset));
    this.buffer.set(chunk, offset);
    this.offset += chunk.length;
    this.received += chunk.length;
    this.window++;
    if (this.offset === this.buffer.length) {
      if (!this.manifest) {
        this.manifest = parse(this.buffer, this.limits);
        this.total = this.received + this.manifest.files.reduce((sum, file) => sum + file.size, 0);
        this.buffer.fill(0);
      } else await this.completeFile();
      this.ordinal++;
      this.offset = 0;
      while (this.ordinal <= this.manifest.files.length) {
        this.buffer = new Uint8Array(this.manifest.files[this.ordinal - 1]!.size);
        if (this.buffer.length) break;
        await this.completeFile();
        this.ordinal++;
      }
    } else if (this.window < WINDOW) return;
    this.window = 0;
    return this.received;
  }

  private async completeFile() {
    const file = this.manifest!.files[this.ordinal - 1]!;
    const digest = await crypto.subtle.digest("SHA-256", this.buffer);
    check(!this.closed && toHex(new Uint8Array(digest)) === file.sha256);
    this.files.push({ name: file.name, data: this.buffer });
  }

  finish(): Received {
    check(
      !this.closed && this.manifest && this.received === this.total && this.files.length === this.manifest.files.length,
    );
    this.closed = true;
    return { fields: this.manifest.fields, files: this.files };
  }

  discard() {
    this.closed = true;
    this.manifest = undefined;
    // After the last acknowledgement, the active buffer is already the final file.
    this.buffer.fill(0);
    for (const file of this.files) {
      if (file.data !== this.buffer) file.data.fill(0);
    }
    this.files = [];
  }
}

export class WebReceiver extends ShareChannel {
  private incoming?: IncomingItem;
  constructor(
    noise: NativeCryptoNoise,
    changed: () => void,
    private readonly deliver: (item: Received) => void,
  ) {
    super("W1", noise, changed, () => {});
  }

  get progress() {
    return this.incoming?.progress;
  }

  protected cleanup() {
    this.incoming?.discard();
    this.incoming = undefined;
  }

  protected override async chunk(bytes: Uint8Array) {
    check(this.incoming);
    const previous = this.incoming.progress;
    const ack = await this.incoming.accept(bytes);
    if (ack !== undefined) this.write({ type: "ack", bytes: ack });
    if (this.incoming.progress !== previous) this.changed();
  }

  protected message(message: Control) {
    if (message.type === "transfer_start") {
      exact(message, ["type", "manifestBytes"], true);
      check(
        this.stage === "pending" &&
          !this.incoming &&
          typeof message.manifestBytes === "number" &&
          this.agreement?.limits,
      );
      this.incoming = new IncomingItem(message.manifestBytes, this.agreement.limits);
      return;
    }
    exact(message, ["type"], true);
    if (this.stage === "confirm" && message.type === "ready") {
      this.stage = "ready";
      this.deadline = this.elapsed() + PHASE_MS;
    } else if (this.stage === "ready" && message.type === "preparing") {
      this.stage = "pending";
      this.deadline = this.elapsed() + PHASE_MS;
    } else {
      check(this.incoming && message.type === "finish");
      const item = this.incoming.finish();
      this.write({ type: "received" });
      this.incoming = undefined;
      try {
        this.end();
      } finally {
        this.deliver(item);
      }
      return;
    }
    this.changed();
  }
}
