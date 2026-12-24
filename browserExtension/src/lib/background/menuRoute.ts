// One inline menu across documents. The box at each level belongs to the
// document reporting it. Only the top document embeds the two extension
// pages. The original document still owns the field and its URL.
import { mapBox, mapPoint } from "../page/geometry";
import { isMenuBox, parseDocumentResult, type DocumentCommand, type MenuAnchor, type MenuBox } from "../page/messages";
import { CallFailure } from "./calls";
import { sameDocument, type FrameRef } from "./frames";

export class MenuRoute {
  private readonly boxes: MenuBox[] = [];
  private stopped = false;

  constructor(
    readonly id: string,
    /** Top document first, field document last. */
    private readonly frames: FrameRef[],
    private readonly send: (frame: FrameRef, command: DocumentCommand) => Promise<unknown>,
  ) {}

  get source(): FrameRef {
    return this.frames.at(-1)!;
  }

  get renderer(): FrameRef {
    return this.frames[0]!;
  }

  depth(frame: FrameRef): number {
    return this.frames.findIndex((it) => sameDocument(it, frame));
  }

  /** Promotion from icon to menu rechecks the same documents and starts the popup watches. */
  private async watch(path: number[], iconOnly: boolean) {
    const before = this.boxes.slice();
    const results = await Promise.all(
      this.frames.map(async (frame, depth) => {
        const box = await this.send(frame, {
          kind: "menu_watch",
          id: this.id,
          path: path.slice(0, depth),
          child: path[depth],
          iconOnly,
        }).catch(() => null);
        if (!isMenuBox(box)) return false;
        if (this.boxes[depth] === before[depth]) this.boxes[depth] = box;
        return true;
      }),
    );
    if (this.stopped || !results.at(-1)) return "cancelled";
    if (!results.every(Boolean)) return "local";
    return "ready";
  }

  async showIcon(path: number[]): Promise<boolean> {
    if ((await this.watch(path, true)) !== "ready") return false;
    const shown = await this.send(this.renderer, { kind: "menu_show_icon", id: this.id, box: this.fieldBox(1) }).catch(
      () => false,
    );
    return !this.stopped && shown === true;
  }

  async mount(anchor: MenuAnchor, token: string, details: string): Promise<"mounted" | "local" | "cancelled"> {
    const result = await this.watch(anchor.path, false);
    if (result !== "ready") return result;
    const opened = await this.send(this.renderer, {
      kind: "menu_render",
      id: this.id,
      box: this.fieldBox(1),
      keyboard: anchor.keyboard,
      token,
      details,
    }).catch(() => null);
    // A missing reply leaves us unsure whether the renderer took the tokens.
    if (this.stopped) return "cancelled";
    if (opened === true) return "mounted";
    return opened === false ? "local" : "cancelled";
  }

  /** The source will stop its own watch as it switches to a local menu. */
  releaseParents() {
    this.stopped = true;
    for (const frame of this.frames.slice(0, -1)) {
      void this.send(frame, { kind: "menu_stop", id: this.id, restore: false }).catch(() => undefined);
    }
  }

  /** The field's box in the viewport of the document at [depth]. */
  private fieldBox(depth: number): MenuBox {
    let box = this.boxes.at(-1)!;
    for (let i = this.frames.length - 2; i >= depth; i--) box = mapBox(box, this.boxes[i]!);
    return box;
  }

  move(depth: number, box: MenuBox) {
    this.boxes[depth] = box;
    // The renderer applies its own frame offset in the same animation frame.
    if (depth > 0 && this.frames.every((_, i) => this.boxes[i])) {
      void this.send(this.renderer, { kind: "menu_position", id: this.id, box: this.fieldBox(1) }).catch(() =>
        this.stop(),
      );
    }
  }

  /** Check the field and each frame at the field's center using the same layout as the menu. */
  async check(): Promise<string> {
    const snapshot = this.boxes.slice();
    const checks = await Promise.all(
      this.frames.map(async (frame, i) => {
        const box = snapshot[i]!;
        const child = i + 1 < this.frames.length ? this.fieldBox(i + 1) : null;
        const point = child ? mapPoint(child, child.width / 2, child.height / 2) : undefined;
        const answer = await this.send(frame, { kind: "menu_check", id: this.id, box, point }).catch(() => null);
        const result = parseDocumentResult(answer, "frame_unchecked");
        if (!result.ok) throw new CallFailure(result.reason);
        return result.url;
      }),
    );
    if (this.stopped || snapshot.some((box, i) => box !== this.boxes[i])) throw new CallFailure("frame_unchecked");
    const url = checks.at(-1);
    if (!url) throw new CallFailure("origin");
    return url;
  }

  /** Close the renderer first. Return focus only if it was in the menu or the card. */
  async stop(restore?: boolean) {
    if (this.stopped) return;
    this.stopped = true;
    const command = { kind: "menu_stop", id: this.id } as const;
    const focused = await this.send(this.renderer, command).catch(() => false);
    for (const frame of this.frames.slice(1)) {
      void this.send(frame, { ...command, restore: restore ?? focused === true }).catch(() => undefined);
    }
  }
}
