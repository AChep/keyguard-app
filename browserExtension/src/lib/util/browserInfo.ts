// What the extension knows about its browser.
import type { TransportKind } from "../transport/transport";

const CHROMIUM_ID = /^[a-p]{32}$/;

/** The part of `runtime` that tells the browser apart. */
interface RuntimeLike {
  id: string;
  getURL(path: string): string;
}

/**
 * The origin of an extension page's URL, as `<scheme>://<host>`. WebKit's
 * `URL.origin` is "null" for the `safari-web-extension:` scheme, which isn't
 * one the URL standard knows.
 */
export function extensionPageOrigin(url: string): string | null {
  return /^[a-z][a-z\d+.-]*:\/\/[^/?#]+/i.exec(url)?.[0] ?? null;
}

/** Chromium can load a popup at either its dynamic URL or the extension's own URL. */
export function extensionPageOrigins(runtime: RuntimeLike): string[] {
  const origin = extensionPageOrigin(runtime.getURL("/"));
  if (!origin) return [];
  const stable = `chrome-extension://${runtime.id}`;
  return origin.startsWith("chrome-extension://") && origin !== stable ? [origin, stable] : [origin];
}

/**
 * The extension origin of the protocol's prologue: `chrome-extension://<id>/`
 * on Chromium browsers, the add-on ID on Firefox (protocol/README.md §2). It's
 * what the browser passes to the host, whatever scheme its pages show.
 */
export function extensionOrigin(runtime: RuntimeLike): string {
  const firefox = runtime.getURL("").startsWith("moz-extension:");
  return !firefox && CHROMIUM_ID.test(runtime.id) ? `chrome-extension://${runtime.id}/` : runtime.id;
}

/**
 * The prologue's origin over WebSocket on Safari. Safari gives the extension a
 * new `safari-web-extension://<UUID>` origin on every launch, so the agent
 * passes the app this constant instead of the upgrade's `Origin`, and the
 * pairing survives a relaunch (protocol/README.md §2).
 */
export const SAFARI_WEBSOCKET_ORIGIN = "safari-web-extension://";

/**
 * The extension origin of the prologue over [transport], protocol §2. Native
 * messaging: what the browser passes to the host, see [extensionOrigin].
 * WebSocket: the upgrade's `Origin` as the browser sends it, [locationOrigin],
 * or [SAFARI_WEBSOCKET_ORIGIN] on [safari].
 */
export function prologueOrigin(
  transport: TransportKind,
  runtime: RuntimeLike,
  locationOrigin: string,
  safari: boolean,
): string {
  if (transport === "native") return extensionOrigin(runtime);
  return safari ? SAFARI_WEBSOCKET_ORIGIN : locationOrigin;
}

interface UserAgentData {
  brands?: { brand: string }[];
}

/** The browser's product name, a hint for the app. Not localized: it's a name. */
export function browserName(nav: { userAgent: string; userAgentData?: UserAgentData } = navigator): string {
  const ua = nav.userAgent;
  if (/Firefox\//.test(ua)) return "Firefox";
  if (/Edg\//.test(ua)) return "Microsoft Edge";
  if (/OPR\//.test(ua)) return "Opera";
  if (/Vivaldi\//.test(ua)) return "Vivaldi";
  // Chromium's user agents name Safari too, after Chrome.
  if (/Version\/[\d.]+ .*Safari\//.test(ua) && !/Chrom(e|ium)\//.test(ua)) return "Safari";
  const brands = nav.userAgentData?.brands?.map((it) => it.brand) ?? [];
  if (brands.includes("Brave")) return "Brave";
  if (brands.includes("Google Chrome")) return "Google Chrome";
  if (/Chrome\//.test(ua)) return "Chromium";
  return "Browser";
}
