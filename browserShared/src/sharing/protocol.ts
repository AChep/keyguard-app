import { toBase64, utf8 } from "../bytes";
import { NoisePattern } from "../generated/proto/native_crypto_pb";

export const SUITE = { id: 4, pattern: NoisePattern.XX_HFS_PSK3 } as const;
export const PROFILES = {
  B1: { room: "keyguard-share-room/v1", path: "browser-fill", purpose: "share" },
  W1: { room: "keyguard-web-room/v1", path: "web-item", purpose: "web" },
} as const;
export type Profile = keyof typeof PROFILES;
export const VERSIONS = { min: 1, version: 1 } as const;
export const WEB_LIMITS = { fields: 512, files: 5, fileBytes: 10 * 1024 * 1024, manifestBytes: 256 * 1024 };
export type WebLimits = typeof WEB_LIMITS;

const errors = [
  "unsupported_version",
  "unsupported_operation",
  "invalid_request",
  "limit_exceeded",
  "cancelled",
] as const;
type ErrorCode = (typeof errors)[number];
export class Violation extends Error {
  constructor(readonly code: ErrorCode = "invalid_request") {
    super("Invalid sharing session");
  }
}
export function check(condition: unknown): asserts condition {
  if (!condition) throw new Violation();
}

export function qrExtensions(entries: ReadonlyMap<number, Uint8Array>): string {
  if (!entries.size) return "";
  const bytes = new Uint8Array(256);
  let offset = 0;
  for (const [type, data] of [...entries].sort(([a], [b]) => a - b)) {
    check(Number.isInteger(type) && type > 0 && type < 128 && offset + 3 + data.length <= bytes.length);
    bytes[offset++] = type;
    bytes[offset++] = 0;
    bytes[offset++] = data.length;
    bytes.set(data, offset);
    offset += data.length;
  }
  return ":" + toBase64(bytes.subarray(0, offset));
}

export function prologue(profile: Profile, expires: number, room: string, extensions: string): Uint8Array {
  return utf8(
    `keyguard-share/${PROFILES[profile].path}/v1/${SUITE.id}/phone-initiator/${expires}/${room}${extensions}`,
  );
}

interface Hello {
  type: "hello";
  profile: Profile;
  min: number;
  version: number;
  capabilities: readonly string[];
  limits?: WebLimits;
}

export function hello(profile: Profile): Hello {
  return { type: "hello", profile, ...VERSIONS, capabilities: [], ...(profile === "W1" && { limits: WEB_LIMITS }) };
}

export type Outgoing =
  | Hello
  | { type: "verified" | "ping" | "end" | "received" }
  | { type: "error"; code: ErrorCode }
  | { type: "fill"; id: number; origin: string; fields: ("username" | "password")[] }
  | { type: "ack"; bytes: number };

export function encode(message: Outgoing): Uint8Array {
  return utf8(JSON.stringify(message));
}

const decoder = new TextDecoder("utf-8", { fatal: true });
export function decodeText(bytes: Uint8Array): string {
  return decoder.decode(bytes);
}

function object(value: unknown): value is Record<string, unknown> {
  return typeof value === "object" && value !== null && !Array.isArray(value);
}

/** Only metadata can be skipped. No unrecognized permission or secret is accepted. */
export function exact(value: unknown, keys: string[], metadata = false): asserts value is Record<string, unknown> {
  check(object(value));
  if (metadata && Object.hasOwn(value, "meta")) {
    check(object(value.meta));
    delete value.meta;
  }
  check(Object.keys(value).length === keys.length && keys.every((key) => Object.hasOwn(value, key)));
}

export interface Control extends Record<string, unknown> {
  type: string;
}

export function decode(bytes: Uint8Array): Control {
  const value: unknown = JSON.parse(decodeText(bytes));
  check(object(value) && typeof value.type === "string");
  if (value.type === "error") {
    exact(value, ["type", "code"], true);
    check(errors.some((code) => code === value.code));
    throw new Error("Sharing peer ended the session");
  }
  return value as Control;
}

export interface Agreement {
  version: number;
  capabilities: readonly string[];
  limits?: WebLimits;
}

export function negotiate(offer: Hello, reply: Control): Agreement {
  const keys = ["type", "profile", "version", "capabilities"];
  if (offer.limits) keys.push("limits");
  exact(reply, keys, true);
  check(reply.type === "hello_ack" && reply.profile === offer.profile);
  const { version, capabilities, limits } = reply;
  check(typeof version === "number" && Number.isSafeInteger(version));
  if (version < offer.min || version > offer.version) throw new Violation("unsupported_version");
  check(Array.isArray(capabilities) && capabilities.length <= offer.capabilities.length);
  // The reply is an ordered subset. A duplicate, reordering or unsolicited name is invalid.
  let previous = -1;
  for (const name of capabilities) {
    const index = offer.capabilities.indexOf(name);
    check(index > previous);
    previous = index;
  }
  if (!offer.limits) return { version, capabilities };
  const names = Object.keys(offer.limits) as (keyof WebLimits)[];
  exact(limits, names);
  for (const name of names) {
    const value = limits[name];
    check(typeof value === "number" && Number.isSafeInteger(value) && value > 0 && value <= offer.limits[name]);
  }
  return { version, capabilities, limits: limits as WebLimits };
}
