/** Only literal web addresses are destinations. All other saved values remain copyable. */
export interface LinkedItem {
  uris?: string[];
  regex_uris?: number[];
}

export function webLink(item: LinkedItem, index: number): URL | null {
  const value = item.uris?.[index]?.trim();
  if (!value || item.regex_uris?.includes(index) || !/^https?:\/\/[^/\\\s]/i.test(value)) return null;
  try {
    const url = new URL(value);
    return url.username || url.password || !url.hostname.replaceAll(".", "") ? null : url;
  } catch {
    return null;
  }
}

export function destinations(item: LinkedItem): URL[] {
  const urls = new Map<string, URL>();
  item.uris?.forEach((_, index) => {
    const url = webLink(item, index);
    if (url) urls.set(url.href, url);
  });
  return [...urls.values()];
}

/** The first of [destinations], without parsing the rest. */
export function firstDestination(item: LinkedItem): URL | undefined {
  for (let index = 0; index < (item.uris?.length ?? 0); index++) {
    const url = webLink(item, index);
    if (url) return url;
  }
  return undefined;
}

/** Middle click and Ctrl/Cmd-click keep the popup and current tab open. */
export function backgroundClick(event: MouseEvent): boolean {
  return event.button === 1 || event.ctrlKey || event.metaKey;
}

export type OpenLink = (url: URL, background?: boolean) => void;

/** The click handlers of a control that opens [url]: a middle click opens it in the background. */
export function openHandlers(url: URL, onopen: OpenLink) {
  return {
    onclick: (event: MouseEvent) => onopen(url, backgroundClick(event)),
    onauxclick: (event: MouseEvent) => {
      if (event.button === 1) onopen(url, true);
    },
  };
}
