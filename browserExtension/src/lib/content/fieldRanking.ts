export interface FieldEvidence<Role, Source> {
  role: Role;
  source: Source;
  weight: number;
}

export interface FieldDecision<Role, Source> {
  role: Role | null;
  reason?: "excluded" | "noMatch" | "weak" | "ambiguous";
  candidates: { role: Role; score: number; evidence: FieldEvidence<Role, Source>[] }[];
}

/** Repeated hints such as a label and its matching ID count once.
 * Only independently verified context can add to a candidate's score. */
export function rankFields<Role, Source>(
  evidence: FieldEvidence<Role, Source>[],
  independent: FieldEvidence<Role, Source>[],
  { minimum, lead, excluded, weakRole }: { minimum: number; lead: number; excluded?: boolean; weakRole?: Role },
): FieldDecision<Role, Source> {
  const candidates: FieldDecision<Role, Source>["candidates"] = [];
  for (const item of evidence) {
    let found = candidates.find((c) => c.role === item.role);
    if (!found) {
      found = { role: item.role, score: 0, evidence: [] };
      candidates.push(found);
    }
    found.score = Math.max(found.score, item.weight);
    found.evidence.push(item);
  }
  for (const item of independent) {
    const found = candidates.find((c) => c.role === item.role);
    if (!found) candidates.push({ role: item.role, score: item.weight, evidence: [item] });
    else {
      found.score += item.weight;
      found.evidence.push(item);
    }
  }
  candidates.sort((a, b) => b.score - a.score);
  const [best, next] = candidates;
  if (!best) return { role: null, candidates, reason: excluded ? "excluded" : "noMatch" };
  if (best.score < minimum || best.role === weakRole) return { role: null, candidates, reason: "weak" };
  if (next && best.score - next.score < lead) return { role: null, candidates, reason: "ambiguous" };
  return { role: best.role, candidates };
}
