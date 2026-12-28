// The side of an embedded page (inline menu, save bar) that talks to the
// background. Once the page loaded, the content script that embedded it posts
// a one-time token to it; the page sends that over its own port, which the
// background then binds to the content script's frame. The page posts nothing
// to its parent: the origin of its messages would give the web page Firefox's
// per-install extension UUID.
import { mount, type Component } from "svelte";
import { browser } from "wxt/browser";
import type { ObservableStorageArea } from "../options/store";
import { BIND_MESSAGE, isToken } from "../page/messages";
import { ClickGate, observeVisibility } from "./clickGate";
import { localizePage } from "./pageLocale";
import { followTheme } from "./storedTheme";
import "./embedded.css";

type EmbeddedEvent<Event> = Event | { kind: "disconnected" };

export interface EmbeddedPort<Request, Event> {
  send(request: Request): void;
  /** Reports background events and a final disconnect. Returns the unsubscribe function. */
  onEvent(listener: (event: EmbeddedEvent<Event>) => void): () => void;
}

/** The parts of `runtime.Port` an embedded page uses. */
export interface RuntimePort {
  postMessage(message: unknown): void;
  onMessage: { addListener(callback: (message: unknown) => void): void };
  onDisconnect: { addListener(callback: () => void): void };
}

/**
 * Connects to the background as [name] and binds with the tokens the parent
 * frame posts. The page can post tokens to this frame too; the background
 * accepts only the one it issued, and only once.
 */
export function connectEmbedded<Request, Event extends { kind: string }>(
  name: string,
  win: Window = window,
  connect: (name: string) => RuntimePort = (name) => browser.runtime.connect({ name }),
): EmbeddedPort<Request | { kind: "bind"; token: string }, Event> {
  const port = connect(name);
  const listeners = new Set<(event: EmbeddedEvent<Event>) => void>();
  let bound = false;
  let disconnected = false;

  const onToken = (message: MessageEvent) => {
    if (bound || message.source !== win.parent) return;
    const data = message.data as { type?: unknown; token?: unknown } | null;
    if (data?.type !== BIND_MESSAGE || !isToken(data.token)) return;
    send({ kind: "bind", token: data.token });
  };
  win.addEventListener("message", onToken);

  port.onMessage.addListener((raw: unknown) => {
    const event = raw as Event;
    if (event.kind === "bound") {
      bound = true;
      win.removeEventListener("message", onToken);
    }
    for (const listener of listeners) listener(event);
  });
  function disconnect() {
    if (disconnected) return;
    disconnected = true;
    win.removeEventListener("message", onToken);
    for (const listener of listeners) listener({ kind: "disconnected" });
    listeners.clear();
  }
  port.onDisconnect.addListener(disconnect);

  function send(request: Request | { kind: "bind"; token: string }) {
    if (disconnected) return;
    try {
      port.postMessage(request);
    } catch {
      // Posting can fail before the browser delivers onDisconnect.
      disconnect();
    }
  }

  return {
    send,
    onEvent: (listener) => {
      if (disconnected) listener({ kind: "disconnected" });
      else listeners.add(listener);
      return () => void listeners.delete(listener);
    },
  };
}

/** The height of [element]'s content in whole pixels: the content script sizes the page's frame to it. */
export function contentHeight(element: HTMLElement): number {
  return Math.ceil(element.scrollHeight);
}

/**
 * Calls [report] with the [contentHeight] of [element] each time its size
 * changes, for `{@attach}`: returns the function that stops it. A hidden frame
 * may get no callbacks: its page reports each change of what it shows too.
 */
export function reportHeight(element: HTMLElement, report: (height: number) => void): () => void {
  const observer = new ResizeObserver(() => report(contentHeight(element)));
  observer.observe(element);
  return () => observer.disconnect();
}

/**
 * Starts an embedded page: mounts [App] with a port connected as [name] and a
 * click gate. [hidden]: the content script shows the frame once the page has
 * its height, and the page's gate waits for the background's word of it.
 */
export function mountEmbedded<Request, Event extends { kind: string }>(
  App: Component<{ port: EmbeddedPort<Request, Event>; gate: ClickGate }>,
  name: string,
  { hidden = false }: { hidden?: boolean } = {},
): void {
  localizePage(document);
  // Firefox: the colors of the browser's theme, from the first paint. This
  // frame has no `theme` API; the background reads it for the page.
  if (import.meta.env.FIREFOX) followTheme(window, browser.storage.local as unknown as ObservableStorageArea);

  const port = connectEmbedded<Request, Event>(name);
  const gate = new ClickGate(undefined, { hidden });
  observeVisibility(gate, document);

  mount(App, { target: document.getElementById("app")!, props: { port, gate } });
}
