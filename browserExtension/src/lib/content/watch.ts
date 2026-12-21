// Finds the shadow roots of a changing page: walks the document once, then
// only what's added to it, and observes each root it finds. Busy pages add
// nodes all the time; walking every element of them after each change costs
// too much.
//
// `attachShadow` makes no mutation record, so a root attached after its host
// was added is found when a field in it gets focus, see [PageWatcher.adopt].
//
// It also remembers the password fields it sees: show/hide toggles make them
// text fields.
import { canHostShadow } from "./detect";

/** How long the content script batches changes before walking new fields. */
export const PAGE_SCAN_MS = 300;

export interface PageWatcherOptions {
  /** The shadow root of a host: open or, where the browser lets extensions, closed. */
  shadowRootOf(element: Element): ShadowRoot | null;
  /** A shadow root seen for the first time; it's observed already. */
  found(root: ShadowRoot): void;
  /**
   * Called after elements are added or removed or fields change type, hints
   * or availability. [inputs] is true for added fields or labels and changed
   * fields. [seen] lists the inputs added or changed. Removals alone let the
   * caller forget disconnected fields. [settledMs] measures time since the
   * last addition or field change in the batch, or zero if there was none.
   */
  changed(inputs: boolean, seen: readonly HTMLInputElement[], settledMs: number): void;
  /** How long changes gather before a scan. */
  debounceMs: number;
  /**
   * Where the inputs seen as `type="password"` go: walked, or before a change
   * of their type. See [DetectOptions.wasPassword].
   */
  passwords?: WeakSet<HTMLInputElement>;
}

export class PageWatcher {
  private readonly known = new WeakSet<ShadowRoot>();
  private readonly observer: MutationObserver;
  /** Elements added since the last scan; dropped at the scan. */
  private added = new Set<Element>();
  /** Whether a field changed since the last scan. */
  private inputChanged = false;
  /** The inputs walked or changed since the last scan; dropped at the scan. */
  private seen = new Set<HTMLInputElement>();
  private lastChange = 0;
  private timer: ReturnType<typeof setTimeout> | null = null;

  constructor(private readonly options: PageWatcherOptions) {
    this.observer = new MutationObserver((records) => this.onMutations(records));
  }

  /** Walks the whole document, then watches it. */
  start(doc: Document): void {
    this.observe(doc);
    this.visit(doc);
    this.options.changed(true, this.takeSeen(), 0);
  }

  stop(): void {
    this.observer.disconnect();
    if (this.timer !== null) clearTimeout(this.timer);
    this.timer = null;
    this.added.clear();
    this.inputChanged = false;
    this.seen.clear();
  }

  /** Takes in the shadow roots around an element, as a field that got focus. */
  adopt(element: Element): void {
    let outer: ShadowRoot | null = null;
    let root = element.getRootNode();
    while (isShadowRoot(root) && !this.known.has(root)) {
      this.register(root);
      outer = root;
      root = root.host.getRootNode();
    }
    if (outer !== null) this.visit(outer);
  }

  private onMutations(records: MutationRecord[]) {
    const scanPending = this.inputChanged || this.added.size > 0;
    let addedOrChanged = false;
    for (const record of records) {
      if (record.type === "attributes") {
        const name = (record.target as Element).localName;
        // An input, or a key's textarea that turns writable.
        if (name !== "input" && name !== "textarea") continue;
        addedOrChanged = true;
        this.inputChanged = true;
        if (name === "input") {
          const input = record.target as HTMLInputElement;
          this.seen.add(input);
          // A show/hide toggle may make a password text before the scan.
          if (input.type === "password" || typeWasPassword(record)) this.options.passwords?.add(input);
        }
        continue;
      }
      for (const node of Array.from(record.addedNodes)) {
        if (node.nodeType !== Node.ELEMENT_NODE) continue;
        this.added.add(node as Element);
        addedOrChanged = true;
      }
    }
    if (addedOrChanged) {
      this.lastChange = performance.now();
      if (scanPending) return;
      // A timer started by removals alone would cut short the first addition's wait.
      if (this.timer !== null) clearTimeout(this.timer);
    } else {
      // A removed ancestor or shadow host can take a field with it. Prune once per batch.
      if (this.timer !== null || !records.some(hasElementRemoval)) return;
    }
    this.timer = setTimeout(() => {
      this.timer = null;
      if (addedOrChanged) this.scan();
      else this.prune();
    }, this.options.debounceMs);
  }

  private prune() {
    // adopt() can find inputs between scans. Leave connected ones for the next scan.
    for (const input of this.seen) if (!input.isConnected) this.seen.delete(input);
    this.options.changed(false, [], 0);
  }

  private scan() {
    const added = this.added;
    this.added = new Set();
    let inputs = this.inputChanged;
    this.inputChanged = false;
    for (const element of added) {
      // Removed since: walked again if it comes back. In another added one: walked with it.
      if (!element.isConnected || hasAncestorIn(element, added)) continue;
      if (this.visitElement(element)) inputs = true;
      if (this.visit(element)) inputs = true;
    }
    this.options.changed(inputs, this.takeSeen(), performance.now() - this.lastChange);
  }

  private takeSeen(): HTMLInputElement[] {
    const seen = [...this.seen];
    this.seen.clear();
    return seen;
  }

  private observe(root: Document | ShadowRoot) {
    // A field turns writable on a click or a timer too, not only on focus.
    const attributeFilter = ["type", "autocomplete", "readonly", "disabled"];
    this.observer.observe(root, {
      childList: true,
      subtree: true,
      attributes: true,
      attributeFilter,
      attributeOldValue: true,
    });
  }

  private register(root: ShadowRoot) {
    if (this.known.has(root)) return;
    this.known.add(root);
    this.observe(root);
    this.options.found(root);
  }

  /** Takes in the shadow roots under a node, and theirs; whether it saw a field or a label. */
  private visit(node: Document | ShadowRoot | Element): boolean {
    let inputs = false;
    for (const element of node.querySelectorAll("*")) if (this.visitElement(element)) inputs = true;
    return inputs;
  }

  /** Takes in an element's shadow root, and what's in it; whether it saw a field or a label. */
  private visitElement(element: Element): boolean {
    const name = element.localName;
    if (name === "input") {
      const input = element as HTMLInputElement;
      this.seen.add(input);
      if (input.type === "password") this.options.passwords?.add(input);
    }
    if (name === "input" || name === "textarea" || name === "label") return true;
    if (!canHostShadow(element)) return false;
    const shadow = this.options.shadowRootOf(element);
    if (shadow === null) return false;
    this.register(shadow);
    return this.visit(shadow);
  }
}

function hasElementRemoval(record: MutationRecord): boolean {
  for (const node of record.removedNodes) if (node.nodeType === Node.ELEMENT_NODE) return true;
  return false;
}

/** Whether a record is of an input whose type was `password`. */
function typeWasPassword(record: MutationRecord): boolean {
  return record.attributeName === "type" && record.oldValue?.toLowerCase() === "password";
}

function isShadowRoot(node: Node): node is ShadowRoot {
  return node.nodeType === Node.DOCUMENT_FRAGMENT_NODE && "host" in node;
}

/** Whether an ancestor of [element] is one of [elements]. */
function hasAncestorIn(element: Element, elements: ReadonlySet<Element>): boolean {
  for (let node = element.parentElement; node !== null; node = node.parentElement) {
    if (elements.has(node)) return true;
  }
  return false;
}
