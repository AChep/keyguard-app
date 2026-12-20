// The pairing commitment and code of protocol/README.md §8, with WebCrypto.
import { compareBytes, concatBytes, utf8 } from "../bytes";

export const NONCE_SIZE = 32;
const CODE_DIGITS = 6;

/**
 * Desktop pairing and authorization, enrollment, migration, browser fill (B1)
 * and web transfer (W1) each use distinct commitment and verification labels.
 */
export type CodePurpose = "pair" | "authorize" | "enroll" | "migrate" | "share" | "web";

const DOMAINS: Record<CodePurpose, { commit: string; code: string }> = {
  web: { commit: "keyguard-web-commit/v1\n", code: "keyguard-web-sas/v1" },
  share: { commit: "keyguard-share-commit/v1\n", code: "keyguard-share-sas/v1" },
  enroll: { commit: "keyguard-browser-enroll-commit/v1\n", code: "keyguard-browser-enroll-sas/v1" },
  migrate: { commit: "keyguard-browser-migrate-commit/v1\n", code: "keyguard-browser-migrate-sas/v1" },
  pair: { commit: "keyguard-browser-commit/v1\n", code: "keyguard-browser-sas/v1" },
  authorize: { commit: "keyguard-browser-authorize-commit/v1\n", code: "keyguard-browser-authorize-sas/v1" },
};

async function sha256(data: Uint8Array): Promise<Uint8Array> {
  return new Uint8Array(await crypto.subtle.digest("SHA-256", data as BufferSource));
}

/** `SHA-256("keyguard-browser-commit/v1\n" || extension_nonce)`, or the domain of [purpose]. */
export function pairingCommit(extensionNonce: Uint8Array, purpose: CodePurpose = "pair"): Promise<Uint8Array> {
  return sha256(concatBytes(utf8(DOMAINS[purpose].commit), extensionNonce));
}

export interface PairingCodeInput {
  /** The handshake hash `h`. */
  handshakeHash: Uint8Array;
  extensionPublicKey: Uint8Array;
  appPublicKey: Uint8Array;
  appNonce: Uint8Array;
  extensionNonce: Uint8Array;
  /** `pair` when absent. */
  purpose?: CodePurpose;
}

/** Verification label for this purpose, sorted public keys, app nonce and extension nonce. */
export function pairingCodeInfo(input: PairingCodeInput): Uint8Array {
  const [first, second] =
    compareBytes(input.extensionPublicKey, input.appPublicKey) <= 0
      ? [input.extensionPublicKey, input.appPublicKey]
      : [input.appPublicKey, input.extensionPublicKey];
  const domain = DOMAINS[input.purpose ?? "pair"].code;
  return concatBytes(utf8(domain), first, second, input.appNonce, input.extensionNonce);
}

export async function hmacSha256(key: Uint8Array, data: Uint8Array): Promise<Uint8Array> {
  const hmacKey = await crypto.subtle.importKey("raw", key as BufferSource, { name: "HMAC", hash: "SHA-256" }, false, [
    "sign",
  ]);
  return new Uint8Array(await crypto.subtle.sign("HMAC", hmacKey, data as BufferSource));
}

/**
 * RFC 5869 HKDF-SHA256 with an empty input key, for at most 32 bytes. Spelled
 * out with HMAC, as browsers differ on importing an empty HKDF key.
 */
async function hkdfEmptyIkm(salt: Uint8Array, info: Uint8Array, length: number): Promise<Uint8Array> {
  const prk = await hmacSha256(salt, new Uint8Array(0));
  const block = await hmacSha256(prk, concatBytes(info, Uint8Array.of(1)));
  return block.slice(0, length);
}

/** The six-digit code both sides compute, with the HKDF output it comes from. */
export async function pairingCode(input: PairingCodeInput): Promise<{ code: string; okm: Uint8Array }> {
  const okm = await hkdfEmptyIkm(input.handshakeHash, pairingCodeInfo(input), 4);
  const value = new DataView(okm.buffer, okm.byteOffset, okm.byteLength).getUint32(0, false);
  return { code: String(value % 10 ** CODE_DIGITS).padStart(CODE_DIGITS, "0"), okm };
}
