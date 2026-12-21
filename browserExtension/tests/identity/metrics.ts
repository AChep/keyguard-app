import type { IdentityReason, InspectIdentity } from "../../src/lib/content/identityContext";

// Collect only aggregate outcomes. Unannotated controls and unsupported roles
// are tracked separately by the corpus runner, never counted as correct.
export class IdentityMetrics {
  private readonly reasons = new WeakMap<Element, IdentityReason>();
  readonly inspect: InspectIdentity = (field, reason) => this.reasons.set(field, reason);
  readonly missed: Record<string, number> = {};
  readonly byRole: Record<string, number> = {};
  readonly captures = { complete: 0, partial: 0, none: 0 };
  correct = 0;
  supported = 0;

  capture(expected: Map<Element, string>, correct: Set<Element>) {
    if (!expected.size) return;
    this.captures[!correct.size ? "none" : correct.size === expected.size ? "complete" : "partial"]++;
    this.supported += expected.size;
    this.correct += correct.size;
    for (const [field, role] of expected) {
      if (correct.has(field)) this.byRole[role] = (this.byRole[role] ?? 0) + 1;
      else {
        const reason = this.reasons.get(field) ?? "unseen";
        const key = reason === "matched" ? "wrongRole" : reason;
        this.missed[key] = (this.missed[key] ?? 0) + 1;
      }
    }
  }
  report() {
    const { correct, supported, captures, missed, byRole } = this;
    console.log({ correct, supported, captures, missed, byRole });
  }
}
