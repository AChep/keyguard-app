// Browser IDs identify complete handshakes independently of the native Noise pattern.
import { NoisePattern } from "../../generated/proto/native_crypto_pb";
import type { HelloResponse } from "./messages";

export type IdentityProfile = "x25519" | "x25519_ml_dsa_87";

export function requiresSigningPin(profile: IdentityProfile): boolean {
  switch (profile) {
    case "x25519":
      return false;
    case "x25519_ml_dsa_87":
      return true;
  }
}

export interface BrowserSuite {
  readonly id: number;
  readonly generation: number;
  readonly pattern: NoisePattern;
  readonly prefix: string;
  readonly label: string;
  readonly identity: IdentityProfile;
}

export const XX: BrowserSuite = {
  id: 3,
  generation: 1,
  pattern: NoisePattern.XX,
  prefix: "keyguard-browser/v1\n",
  label: "X25519",
  identity: "x25519",
};

// Browser ID 0x05 is reserved. Native pattern 5 still provides the signed suite's key exchange.
export const RETIRED_GENERATION = 2;
export const SIGNED: BrowserSuite = {
  id: 6,
  generation: 3,
  pattern: NoisePattern.XX_HFS,
  prefix: "keyguard-browser/v3\n",
  label: "X25519 + ML-KEM-1024 + ML-DSA-87",
  identity: "x25519_ml_dsa_87",
};

export interface Selection {
  suite: BrowserSuite;
  /** Bound on the upgrade reconnect. Empty for peers predating suite lists. */
  binding: Uint8Array;
}

export function validOffer(ids: readonly number[]): boolean {
  return (
    ids.length > 0 &&
    ids.length <= 16 &&
    new Set(ids).size === ids.length &&
    ids.every((id) => Number.isInteger(id) && id >= 1 && id <= 255)
  );
}

export class BrowserSuites {
  readonly offer: number[];
  // Reading older generations remains possible even if their suites are no longer enabled.
  private readonly profiles = new Map<number, IdentityProfile>([
    [XX.generation, XX.identity],
    [RETIRED_GENERATION, XX.identity],
    [SIGNED.generation, SIGNED.identity],
  ]);

  constructor(readonly enabled: readonly BrowserSuite[]) {
    this.offer = enabled.map((suite) => suite.id);
    if (!validOffer(this.offer)) throw new Error("Invalid browser suite registry");
    for (const suite of enabled) {
      const profile = this.profile(suite.generation);
      if (profile && profile !== suite.identity) throw new Error("Conflicting identity profiles in one generation");
      this.profiles.set(suite.generation, suite.identity);
    }
  }

  profile(generation: number): IdentityProfile | undefined {
    return this.profiles.get(generation);
  }

  requiresPin(generation: number): boolean {
    const profile = this.profile(generation);
    return profile !== undefined && requiresSigningPin(profile);
  }

  /** Highest generation first. Both peers break ties in the extension's bound offer order. */
  select(offered: readonly number[], minimum: number): BrowserSuite | undefined {
    let best: BrowserSuite | undefined;
    for (const suite of this.enabled) {
      if (suite.generation >= minimum && offered.includes(suite.id) && (!best || suite.generation > best.generation))
        best = suite;
    }
    return best;
  }

  initial(minimum = XX.generation, last?: number): BrowserSuite {
    if (!this.profile(minimum)) throw new Error("Unknown security generation");
    const start =
      this.enabled.find((suite) => suite.id === last && suite.generation >= minimum) ??
      this.enabled.find((suite) => suite.generation === minimum) ??
      this.select(this.offer, minimum);
    if (!start) throw new Error("No enabled starting suite");
    return start;
  }

  /** Validate the peer's choice independently. Bind both original offers on an upgrade reconnect. */
  negotiate(current: BrowserSuite, hello: HelloResponse): Selection | null {
    const peer = hello.supported_suites;
    const selected = hello.selected_suite;
    if (peer === undefined && selected === undefined) {
      return current === XX && this.enabled.includes(XX) ? { suite: XX, binding: new Uint8Array() } : null;
    }
    if (!peer || !validOffer(peer) || !peer.includes(current.id)) return null;
    const suite = this.select(peer, current.generation);
    if (!suite || suite.id !== selected) return null;
    return {
      suite,
      binding: Uint8Array.of(0, suite.id, this.offer.length, ...this.offer, peer.length, ...peer),
    };
  }
}

export const SUITES = new BrowserSuites([SIGNED, XX]);
