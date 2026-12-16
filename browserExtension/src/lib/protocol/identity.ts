import { IDENTITY_KEY_SIZE, IDENTITY_SIGNATURE_SIZE, type NativeCryptoNoise } from "@keyguard/browser-shared/noise";
import type { TransportKind } from "../transport/transport";
import { concatBytes, toBase64, utf8 } from "@keyguard/browser-shared/bytes";
import { validOffer, type BrowserSuite } from "./suites";

export type SigningMode = { kind: "enroll" } | { kind: "migrate" } | { kind: "resume"; pin: string };
const MODE = { enroll: 0, migrate: 1, resume: 2 } as const;

export interface VerifiedIdentity {
  pin: string;
  offer: number[];
  purpose: "enroll" | "migrate";
}

export interface SigningIdentity {
  seed: Uint8Array;
  localStatic: Uint8Array;
  transport: TransportKind;
  mode: SigningMode;
  offer: readonly number[];
}

async function digest(...parts: Uint8Array[]) {
  return new Uint8Array(await crypto.subtle.digest("SHA-256", concatBytes(...parts) as BufferSource));
}

/** The two encrypted identity hellos have a fixed header and key followed by the ordered suite IDs. */
export function identityHello(noise: NativeCryptoNoise, identity: SigningIdentity) {
  const mode = MODE[identity.mode.kind];
  return concatBytes(Uint8Array.of(mode), noise.identityKey(identity.seed), Uint8Array.from(identity.offer));
}

export async function identityTranscript(
  suite: BrowserSuite,
  transport: TransportKind,
  origin: string,
  h: Uint8Array,
  extension: Uint8Array,
  app: Uint8Array,
  request: Uint8Array,
  response: Uint8Array,
) {
  const originBytes = utf8(origin);
  return digest(
    utf8("keyguard-browser-identity/v1\n"),
    Uint8Array.of(suite.id, 2, transport === "native" ? 0 : 1, originBytes.length >>> 8, originBytes.length),
    originBytes,
    h,
    extension,
    app,
    Uint8Array.of(request.length - IDENTITY_KEY_SIZE - 1),
    request,
    Uint8Array.of(response.length - IDENTITY_KEY_SIZE),
    response,
  );
}

export async function checkIdentity(
  noise: NativeCryptoNoise,
  identity: SigningIdentity,
  suite: BrowserSuite,
  origin: string,
  h: Uint8Array,
  app: Uint8Array,
  request: Uint8Array,
  frame: Uint8Array,
) {
  const response = frame.slice(0, -IDENTITY_SIGNATURE_SIZE);
  const offer = Array.from(response.subarray(IDENTITY_KEY_SIZE));
  if (!validOffer(offer) || !offer.includes(suite.id)) throw new Error("Invalid identity offer");
  const peer = response.subarray(0, IDENTITY_KEY_SIZE);
  const hash = await identityTranscript(
    suite,
    identity.transport,
    origin,
    h,
    identity.localStatic,
    app,
    request,
    response,
  );
  if (!noise.verifyAppProof(peer, hash, frame.slice(-IDENTITY_SIGNATURE_SIZE))) throw new Error("Invalid app proof");
  const pin = toBase64(
    await digest(utf8("keyguard-browser-keys/v1\n"), request.subarray(1, 1 + IDENTITY_KEY_SIZE), peer),
  );
  if (identity.mode.kind === "resume" && pin !== identity.mode.pin) return null;
  const purpose = identity.mode.kind === "enroll" ? "enroll" : "migrate";
  return { hash, identity: { pin, offer, purpose } satisfies VerifiedIdentity };
}
