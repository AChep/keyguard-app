import type { CardGroup, CardReport, DocumentCommand } from "../page/messages";
import { parseDocumentResult, sameCardGroup } from "../page/messages";
import { CARD_FIELDS, privateWindow, type CardField, type CardPage, type CardValues } from "../protocol/messages";
import type { CardChoices } from "./api";
import { CallFailure } from "./calls";
import { sameDocument, sameSite, webUrl, type FrameRef } from "./frames";
import type { PageDeps } from "./pages";

export interface CardFrame {
  frame: FrameRef;
  report: CardReport;
}

interface Destination {
  frame: FrameRef;
  group: CardGroup;
  container: string;
  hosts: { frame: FrameRef; id: string; group: string }[];
}

interface Plan {
  top: FrameRef;
  page: CardPage;
  destinations: Destination[];
}

/** Resolve every hop from a browser-identified document and its visible iframe.
 * Ancestors can only be the merchant or the provider receiving the fields. */
function resolveHosts(reports: Map<string, CardFrame>, target: CardFrame, top: CardFrame): Destination["hosts"] | null {
  const { path } = target.report;
  const hosts: Destination["hosts"] = [];
  let parent = top;
  for (let i = 0; i < path.length; i++) {
    const child = reports.get(path.slice(0, i + 1).join("/"));
    if (
      !child ||
      child.frame.frameId === 0 ||
      !child.frame.origin.startsWith("https://") ||
      (child.frame.topOrigin ?? child.frame.origin) !== top.frame.origin ||
      (child.frame.origin !== top.frame.origin && child.frame.origin !== target.frame.origin)
    )
      return null;
    const host = parent.report.children.find((entry) => entry.index === path[i] && entry.origin === child.frame.origin);
    if (!host) return null;
    hosts.push({ frame: parent.frame, id: host.id, group: host.group });
    parent = child;
  }
  return parent === target ? hosts : null;
}

function allowedDestination(number: Destination, other: Destination, keys: CardField[], top: FrameRef): boolean {
  if (other.frame.origin === number.frame.origin) return true;
  const merchant = other.frame.frameId === 0;
  const payment = keys.filter((k) => k !== "name" && k !== "brand");
  if (!merchant && payment.length !== keys.length) return false;
  if (!payment.length) return merchant;
  if (!number.group.explicit.includes("number") || !payment.every((key) => other.group.explicit.includes(key)))
    return false;
  if (merchant) return payment.every((key) => key === "month" || key === "year");
  // Pre-filter only. The desktop validates the registrable domain with its public suffix list.
  return (
    other.frame.origin !== top.origin &&
    sameSite(other.frame.origin, number.frame.origin) &&
    new URL(other.frame.origin).port === new URL(number.frame.origin).port
  );
}

export function cardPlan(reports: CardFrame[], anchor?: FrameRef): Plan | null {
  const result = resolveCardPlan(reports, anchor);
  return typeof result === "string" ? null : result;
}

export type CardRefusal =
  "originPolicy" | "focus" | "competingNumbers" | "missingNumber" | "duplicateRole" | "missingCorroboration";

/** Keep refusal reasons local. Only successful plans have destinations. */
export function resolveCardPlan(reports: CardFrame[], anchor?: FrameRef): Plan | CardRefusal {
  const paths = new Map(reports.map((entry) => [entry.report.path.join("/"), entry]));
  const top = paths.get("");
  if (!top || paths.size !== reports.length || top.frame.frameId !== 0 || !top.frame.origin.startsWith("https://"))
    return "originPolicy";
  const candidates: Destination[] = [];
  for (const entry of reports) {
    const hosts = resolveHosts(paths, entry, top);
    if (!hosts) continue;
    for (const group of entry.report.groups)
      candidates.push({ frame: entry.frame, group, hosts, container: hosts.at(-1)?.group ?? group.id });
  }
  // Top-level merchant fields may accompany a nested provider under the same form.
  const together = (a: Destination, b: Destination) =>
    sameDocument(a.frame, b.frame)
      ? a === b
      : a.frame.frameId === 0
        ? a.group.id === b.hosts[0]?.group
        : b.frame.frameId === 0
          ? b.group.id === a.hosts[0]?.group
          : a.container === b.container;
  const focused = candidates.filter((d) => d.group.focused && (!anchor || sameDocument(anchor, d.frame)));
  if (anchor && focused.length !== 1) return "focus";
  const selected = focused.length === 1 ? focused[0] : undefined;
  const numbers = candidates.filter((d) => d.group.fields.number && (!selected || together(selected, d)));
  if (numbers.length !== 1) return numbers.length ? "competingNumbers" : "missingNumber";
  const number = numbers[0]!;
  const destinations = [number];
  const assigned = new Set(CARD_FIELDS.filter((key) => number.group.fields[key]));
  for (const other of candidates) {
    if (other === number || !together(number, other)) continue;
    const keys = CARD_FIELDS.filter((key) => other.group.fields[key]);
    if (!allowedDestination(number, other, keys, top.frame)) return "originPolicy";
    if (keys.some((key) => assigned.has(key))) return "duplicateRole";
    keys.forEach((key) => assigned.add(key));
    destinations.push(other);
  }
  if (selected && !destinations.includes(selected)) return "focus";
  if (
    !number.group.explicit.includes("number") &&
    !assigned.has("code") &&
    !(assigned.has("month") && assigned.has("year"))
  )
    return "missingCorroboration";
  destinations.sort((a, b) => a.frame.frameId - b.frame.frameId);
  const targets: CardPage["targets"] = { number: number.frame.origin };
  for (const { frame, group } of destinations) {
    for (const key of CARD_FIELDS) if (group.fields[key]) targets[key] = frame.origin;
  }
  if (targets.month && targets.year && targets.month !== targets.year) return "originPolicy";
  return {
    top: top.frame,
    destinations,
    page: { origin: top.frame.origin, targets, ...privateWindow(top.frame.privateWindow) },
  };
}

function samePlan(a: Plan, b: Plan): boolean {
  return (
    sameDocument(a.top, b.top) &&
    a.top.url === b.top.url &&
    a.top.privateWindow === b.top.privateWindow &&
    a.destinations.length === b.destinations.length &&
    a.destinations.every(({ frame, group, container, hosts }, i) => {
      const next = b.destinations[i]!;
      return (
        sameDocument(frame, next.frame) &&
        frame.url === next.frame.url &&
        container === next.container &&
        hosts.length === next.hosts.length &&
        hosts.every((host, j) => {
          const n = next.hosts[j]!;
          return (
            host.id === n.id &&
            host.group === n.group &&
            sameDocument(host.frame, n.frame) &&
            host.frame.url === n.frame.url
          );
        }) &&
        sameCardGroup(group, next.group)
      );
    })
  );
}

export interface CardList {
  plan: Plan;
  sessionId: number | null;
  response: CardChoices;
}

/** Suggestion state contains only masked metadata and element IDs. Release values live for one action. */
export class CardFills {
  constructor(
    private readonly deps: PageDeps,
    private readonly collect: (tabId: number, signal?: AbortSignal) => Promise<CardFrame[]>,
    private readonly send: (frame: FrameRef, command: DocumentCommand) => Promise<unknown>,
  ) {}

  private async plan(tabId: number, anchor?: FrameRef, signal?: AbortSignal): Promise<Plan | null> {
    if (
      this.deps.app.snapshot.kind !== "unlocked" ||
      !this.deps.app.supports("cards") ||
      !(await this.deps.options.options()).cards
    )
      return null;
    const frames = await this.collect(tabId, signal);
    if (signal?.aborted) return null;
    const plan = cardPlan(frames, anchor);
    if (!plan) return null;
    const tab = await this.deps.tab(tabId);
    if (!tab.active || webUrl(tab.url)?.origin !== plan.top.origin) return null;
    if (tab.incognito && !plan.top.privateWindow) return null;
    return plan;
  }

  async list(tabId: number, anchor?: FrameRef, previous?: CardList, signal?: AbortSignal): Promise<CardList | null> {
    const sessionId = this.deps.app.sessionId;
    const plan = await this.plan(tabId, anchor, signal);
    if (!plan || signal?.aborted) return null;
    if (previous && (!samePlan(previous.plan, plan) || previous.sessionId !== sessionId))
      throw new CallFailure("origin");
    // Only the toolbar popup has no anchor frame. The embedded menu gets
    // the icon, brand and last four digits even if a peer sends extra fields.
    const popup = anchor === undefined;
    const items = previous?.response.items ?? [];
    const result = await this.deps.app.request(
      "suggest_cards",
      {
        ...plan.page,
        offset: items.length,
        include_icons: true,
        ...(popup ? { include_details: true } : {}),
      },
      signal,
    );
    if (this.deps.app.snapshot.kind !== "unlocked" || sessionId !== this.deps.app.sessionId)
      throw new CallFailure("disconnected");
    const choices = new Map(items.map((item) => [item.handle, item]));
    for (const { handle, brand, last4, details, icon } of result.items) {
      choices.set(handle, {
        handle,
        ...(icon && { icon }),
        ...(brand ? { brand } : {}),
        last4,
        ...(popup && details
          ? {
              details: {
                title: details.title,
                account: details.account,
                ...(details.folder ? { folder: details.folder } : {}),
                revision_date: details.revision_date,
              },
            }
          : {}),
      });
    }
    return {
      plan,
      sessionId,
      response: { items: [...choices.values()], truncated: result.truncated },
    };
  }

  async fill(list: CardList, handle: string, signal: AbortSignal, anchor?: FrameRef): Promise<void> {
    const { plan, sessionId } = list;
    if (!list.response.items.some((item) => item.handle === handle)) throw new CallFailure("invalid_request");
    const verify = async () => {
      const current = await this.plan(plan.top.tabId, anchor, signal);
      if (
        signal.aborted ||
        this.deps.app.snapshot.kind !== "unlocked" ||
        this.deps.app.sessionId !== sessionId ||
        !current ||
        !samePlan(current, plan)
      )
        throw new CallFailure("origin");
    };
    await verify();
    const card = await this.deps.app.request("fill_card", { ...plan.page, handle }, signal);
    await verify();
    const results = await Promise.all(
      plan.destinations.map(async ({ frame, group }) => {
        const values: CardValues = {};
        for (const key of CARD_FIELDS) {
          if (group.fields[key] && card[key] !== undefined) values[key] = card[key];
        }
        const reply = await this.send(frame, { kind: "fill_card", group, values }).catch(() => null);
        return parseDocumentResult(reply, "card_incomplete");
      }),
    );
    if (results.some((r) => !r.ok)) {
      // Switching to the desktop prompt can close the toolbar popup.
      await this.send(plan.top, { kind: "card_incomplete" }).catch(() => undefined);
      throw new CallFailure("card_incomplete");
    }
  }
}
