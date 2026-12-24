import {
  parseDocumentResult,
  randomToken,
  sameIdentityGroup,
  type DocumentCommand,
  type IdentityGroup,
} from "../page/messages";
import { identityRoles } from "../protocol/identityFields";
import { privateWindow, type IdentityPage } from "../protocol/messages";
import type { IdentityChoices } from "./api";
import { CallFailure } from "./calls";
import { sameDocument, type FrameRef } from "./frames";
import { activeTab } from "./checkout";
import type { PageDeps } from "./pages";

interface Plan {
  top: FrameRef;
  group: IdentityGroup;
  page: IdentityPage;
}
export interface IdentityList {
  plan: Plan;
  current: () => boolean;
  response: IdentityChoices;
}

/** Only the top HTTPS document can offer an identity section. */
export function identityFrame(frame: FrameRef) {
  return frame.frameId === 0 && frame.origin.startsWith("https://");
}

function samePage(a: FrameRef, b: FrameRef) {
  return sameDocument(a, b) && a.url === b.url && a.origin === b.origin && a.privateWindow === b.privateWindow;
}

function samePlan(a: Plan, b: Plan) {
  return samePage(a.top, b.top) && sameIdentityGroup(a.group, b.group);
}

/** Only the top document can offer an identity section. Keep the binding in
 * the background, never in the popup or the embedded menu. */
export class IdentityFills {
  private readonly writing = new Map<string, (frame: FrameRef) => Promise<boolean>>();

  constructor(
    private readonly deps: PageDeps,
    private readonly probe: (
      tabId: number,
      signal?: AbortSignal,
    ) => Promise<{ frame: FrameRef; groups: IdentityGroup[] } | null>,
    private readonly send: (frame: FrameRef, command: DocumentCommand, signal?: AbortSignal) => Promise<unknown>,
  ) {}

  private async enabled(inline: boolean) {
    const options = await this.deps.options.options();
    return (
      options.identities &&
      (!inline || options.inlineMenu) &&
      this.deps.app.snapshot.kind === "unlocked" &&
      this.deps.app.supports("identities")
    );
  }

  private async plan(tabId: number, anchor?: FrameRef, signal?: AbortSignal): Promise<Plan | "focus" | null> {
    if (!(await this.enabled(!!anchor)) || signal?.aborted) return null;
    const found = await this.probe(tabId, signal);
    if (!found || signal?.aborted) return null;
    const { frame, groups } = found;
    if (
      !identityFrame(frame) ||
      !frame.doc ||
      (anchor && !samePage(anchor, frame)) ||
      !(await activeTab(this.deps, frame))
    )
      return null;
    const focused = groups.filter((group) => group.focused);
    const group = focused.length === 1 ? focused[0] : !anchor && groups.length === 1 ? groups[0] : null;
    if (!group) return !anchor && groups.length > 1 ? "focus" : null;
    const fields = identityRoles.filter((role) => group.fields[role] !== undefined);
    return {
      top: frame,
      group,
      page: { origin: frame.origin, fields, mode: group.mode, ...privateWindow(frame.privateWindow) },
    };
  }

  async list(
    tabId: number,
    anchor?: FrameRef,
    previous?: IdentityList,
    signal?: AbortSignal,
  ): Promise<IdentityList | "focus" | null> {
    if (this.deps.app.sessionId === null) return null;
    const current = this.deps.app.vaultGuard();
    const plan = await this.plan(tabId, anchor, signal);
    if (!plan || plan === "focus") return plan;
    if (!current() || (previous && (!previous.current() || !samePlan(previous.plan, plan))))
      throw new CallFailure("origin");
    const items = previous?.response.items ?? [];
    const result = await this.deps.app.request(
      "suggest_identities",
      {
        ...plan.page,
        offset: items.length,
        ...(!anchor && { include_details: true }),
      },
      signal,
    );
    if (!(await this.enabled(!!anchor))) return null;
    if (signal?.aborted || !current()) throw new CallFailure("disconnected");
    const choices = new Map(items.map((item) => [item.handle, item]));
    for (const { handle, title, available, details } of result.items)
      choices.set(handle, { handle, title, available, ...(!anchor && details && { details }) });
    return {
      plan,
      current,
      response: { items: [...choices.values()], truncated: result.truncated, mode: plan.page.mode },
    };
  }

  async inline(frame: FrameRef, signal: AbortSignal, previous?: IdentityList) {
    const list = await this.list(frame.tabId, frame, previous, signal);
    return list === "focus" ? null : list;
  }

  /** A long form can still be filling when the user locks or switches tabs. */
  canContinue(token: string, frame: FrameRef) {
    return this.writing.get(token)?.(frame) ?? false;
  }

  async fill(list: IdentityList, handle: string, signal: AbortSignal, anchor?: FrameRef) {
    const { plan } = list;
    const { top: frame, group, page } = plan;
    const item = list.response.items.find((entry) => entry.handle === handle);
    if (!item) throw new CallFailure("invalid_request");
    const current = () => !signal.aborted && list.current();
    const verify = async () => {
      const now = await this.plan(frame.tabId, anchor, signal);
      if (signal.aborted) throw new CallFailure("cancelled");
      if (!now || now === "focus" || !samePlan(now, plan) || !current()) throw new CallFailure("origin");
    };
    await verify();
    const { values } = await this.deps.app.request("fill_identity", { ...page, handle }, signal);
    await verify();
    const keys = Object.keys(values);
    const approved = new Set<string>(item.available.filter((role) => group.fields[role]));
    if (!keys.length || keys.some((key) => !approved.has(key))) throw new CallFailure("invalid_request");
    const token = randomToken();
    this.writing.set(
      token,
      async (sender) =>
        samePage(sender, frame) && (await activeTab(this.deps, frame)) && (await this.enabled(!!anchor)) && current(),
    );
    try {
      const reply = await this.send(frame, { kind: "fill_identity", group, values, url: frame.url, token }, signal);
      const result = parseDocumentResult(reply, "identity_incomplete");
      if (!result.ok) {
        if (signal.aborted) throw new CallFailure("cancelled");
        if (result.reason !== "identity_incomplete") throw new CallFailure(result.reason);
        await this.send(frame, { kind: "identity_incomplete" }).catch(() => undefined);
        throw new CallFailure("identity_incomplete");
      }
    } finally {
      this.writing.delete(token);
    }
  }
}
