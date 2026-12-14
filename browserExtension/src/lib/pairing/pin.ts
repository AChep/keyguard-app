import { XX, type BrowserSuite } from "../protocol/suites";
import type { SigningMode } from "../protocol/identity";

/** The key of the app at one transport, with the minimum this pairing has agreed to. */
export type Pairing = {
  appKey: Uint8Array;
  minimumSecurityGeneration: number;
} & (
  | { kind: "classical"; lastSuccessfulSuite?: number }
  | { kind: "pending"; lastSuccessfulSuite?: never }
  | { kind: "verified"; identity: string; lastSuccessfulSuite?: number }
);

export function confirmedPin(appKey: Uint8Array, suite: BrowserSuite, identity?: string): Pairing {
  const pin = { appKey, minimumSecurityGeneration: suite.generation };
  if (identity !== undefined) return { ...pin, kind: "verified", identity, lastSuccessfulSuite: suite.id };
  return suite === XX ? { ...pin, kind: "classical" } : { ...pin, kind: "classical", lastSuccessfulSuite: suite.id };
}

/** The signed handshake fixes the purpose even if the desktop later reports an unpaired browser. */
export function signingMode(pairing: Pairing | null): SigningMode {
  if (!pairing) return { kind: "enroll" };
  return pairing.kind === "verified" ? { kind: "resume", pin: pairing.identity } : { kind: "migrate" };
}
