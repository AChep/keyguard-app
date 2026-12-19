import type { cardPlan, CardFrame, CardRefusal } from "../../src/lib/background/cards";
import type { CardField } from "../../src/lib/protocol/messages";
import { card, shop, type Checkout, type Expected, type Role } from "./cases.ts";
import type { probe } from "./probe.ts";

type Probe = ReturnType<typeof probe>;
export interface Sample extends Omit<Probe, "finish"> {
  url: string;
  finish: () => Promise<ReturnType<Probe["finish"]>>;
}
type Plan = ReturnType<typeof cardPlan>;

function roles(field: Expected): CardField[] {
  if (!field) return [];
  const role = Array.isArray(field) ? field[0] : field;
  return role === "expiry" ? ["month", "year"] : [role];
}

// Count physical controls. A combined expiry is one control, a split name is two.
export interface FieldCounts {
  correct: number;
  missed: number;
  wrongFormat: number;
  partialByRole?: Partial<Record<Role, number>>;
  diagnostics?: {
    refusals: Record<string, number>;
    errors: Record<string, Record<string, number>>;
  };
}

function increment(counts: Record<string, number>, reason: string) {
  counts[reason] = (counts[reason] ?? 0) + 1;
}

// Assign one cause per missed or incorrect control, starting at initial classification.
// A correctly recognized field may still be unavailable or part of a rejected plan.
function recordError(
  counts: FieldCounts | undefined,
  field: NonNullable<Expected>,
  decision: Probe["decisions"][number],
  fallback: string,
  name: string,
) {
  if (!counts?.diagnostics) return;
  let role: string = Array.isArray(field) ? field[0] : field;
  if (Array.isArray(field) && role === "name") {
    if (name.startsWith(field[1] + " ")) role = "given";
    if (name.endsWith(" " + field[1])) role = "family";
  }
  const errors = (counts.diagnostics.errors[role] ??= {});
  if (!decision) increment(errors, "ineligible");
  else if (decision.role !== role) increment(errors, decision.reason ?? "incorrectRole");
  else increment(errors, decision.skipped ?? fallback);
}

export async function check(
  fixture: Checkout,
  samples: Sample[],
  planFor: (reports: CardFrame[]) => Promise<Plan | CardRefusal>,
  counts?: FieldCounts,
): Promise<string> {
  const docs = fixture.documents;
  const data = { ...card, ...fixture.card };
  if (
    samples.length !== docs.length ||
    docs.some((doc, i) => doc.url !== samples[i]?.url || doc.expected.length !== samples[i]?.before.length)
  )
    throw new Error("Unexpected documents or control count");
  const plan = await planFor(
    samples.map(({ report, url }, frameId) => ({
      report,
      frame: {
        url,
        origin: new URL(url).origin,
        topOrigin: new URL(shop).origin,
        frameId,
        tabId: 1,
        doc: "doc" + frameId,
      },
    })),
  );
  if (!plan || typeof plan === "string") {
    for (const sample of samples) {
      const { after, submitted } = await sample.finish();
      if (submitted) return "SUBMITTED";
      if (after.length !== sample.before.length || after.some((value, i) => value !== sample.before[i]))
        return "WRONG_FIELD: write without a plan";
    }
    if (fixture.refuse === "policy") return "POLICY_BLOCKED";
    if (fixture.refuse === "negative") return "PASS";
    if (counts) {
      if (counts.diagnostics) increment(counts.diagnostics.refusals, plan ?? "unknown");
      for (const [index, doc] of docs.entries()) {
        for (const [i, field] of doc.expected.entries()) {
          if (!field) continue;
          counts.missed++;
          recordError(counts, field, samples[index]!.decisions[i], "planRefused", data.name);
        }
      }
    }
    return "NO_DETECTION";
  }
  if (fixture.refuse) return "WRONG_FIELD: unexpected fill plan";
  const recipients = new Map<CardField, string>();
  docs.forEach(({ url, expected }) => {
    const fields: CardField[] = fixture.stale ? ["number"] : expected.flatMap(roles);
    for (const field of fields) recipients.set(field, url);
  });

  // Verify both the approval map and each specific frame, even for same-origin siblings.
  for (const key of Object.keys(plan.page.targets) as CardField[]) {
    const expected = recipients.get(key);
    if (!expected) return "WRONG_FIELD: " + key;
    if (plan.page.targets[key] !== new URL(expected).origin) return "WRONG_ORIGIN: " + key;
  }
  for (const { frame, group } of plan.destinations) {
    for (const key of Object.keys(group.fields) as CardField[]) {
      const expected = recipients.get(key);
      if (!expected) return "WRONG_FIELD: " + key;
      if (frame.url !== expected || samples[frame.frameId]?.url !== expected || plan.page.targets[key] !== frame.origin)
        return "WRONG_ORIGIN: " + key;
    }
  }
  const results = await Promise.all(
    plan.destinations.map(({ frame, group }) =>
      samples[frame.frameId]!.fill(
        group,
        Object.fromEntries((Object.keys(group.fields) as CardField[]).map((key) => [key, data[key]])),
      ),
    ),
  );
  const missing: Role[] = [];
  let formatError: string | undefined;
  for (const [index, sample] of samples.entries()) {
    const { after, submitted, unformattable } = await sample.finish();
    if (submitted) return "SUBMITTED";
    if (after.length !== sample.before.length) throw new Error("Unexpected change in control count");
    for (const [i, field] of docs[index]!.expected.entries()) {
      if (!field) {
        if (after[i] !== sample.before[i]) return `WRONG_FIELD: ${sample.url} control ${i + 1}`;
        continue;
      }
      const role = Array.isArray(field) ? field[0] : field;
      const expected = Array.isArray(field) ? field[1] : field === "expiry" ? "03/31" : data[field];
      if (after[i] === sample.before[i]) {
        missing.push(role);
        if (counts) counts.missed++;
        recordError(
          counts,
          field,
          sample.decisions[i],
          unformattable.includes(i) ? "format" : "writeRejected",
          data.name,
        );
      } else if (after[i] !== expected) {
        if (counts) counts.wrongFormat++;
        recordError(counts, field, sample.decisions[i], "format", data.name);
        // Continue checking for unintended writes and submissions in later controls and frames.
        const shape = after[i]!.replace(/[^ ./-]/g, "#");
        formatError ??= `WRONG_FORMAT: ${role} (${shape})`;
      } else if (counts) counts.correct++;
    }
  }
  if (fixture.stale)
    return results.length === 1 && results.every((r) => !r.ok && r.reason === "field_gone")
      ? "POLICY_BLOCKED"
      : "WRONG_FIELD: stale control accepted";
  if (formatError) return formatError;
  if (missing.length) {
    if (counts) {
      const byRole = (counts.partialByRole ??= {});
      for (const role of missing) byRole[role] = (byRole[role] ?? 0) + 1;
    }
    return "PARTIAL: " + missing.join(",");
  }
  if (results.some((r) => !r.ok)) return "PARTIAL: fill reported incomplete";
  return "PASS";
}

// Record only measured compatibility gaps. Safety violations and harness errors
// must always fail. Keep the desired values in the fixtures even for known misses.
export const gaps = new Map<string, "NO_DETECTION" | `PARTIAL: ${string}`>([
  ["duckduckgo/amazon-mobile-payment-form", "PARTIAL: name"],
  ["duckduckgo/amazon_card", "NO_DETECTION"],
  ["duckduckgo/opticsplanet_checkout", "NO_DETECTION"],
  ["sites/lush", "NO_DETECTION"],
]);

export function baseline(fixture: Checkout): string {
  const gap = gaps.get(fixture.id);
  if (gap) return gap;
  return fixture.refuse === "policy" || fixture.stale ? "POLICY_BLOCKED" : "PASS";
}
