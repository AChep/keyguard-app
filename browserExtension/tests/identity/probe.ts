// Executes the production classifier, layout guards and writer on a synthetic HTTPS page.
import { browserLayout } from "../../src/lib/content/guards";
import { identityReport } from "../../src/lib/content/identities";
import { fillIdentity } from "../../src/lib/content/fillIdentity";
import type { IdentityValues } from "../../src/lib/protocol/messages";

const shadowRootOf = (element: Element) => element.shadowRoot;
const menu = document.createElement("div");
const layout = browserLayout(document, shadowRootOf, menu);

export function cover() {
  menu.style.cssText = "position:fixed;inset:0;background:white;z-index:100";
  document.body.append(menu);
}
const detect = { rendered: layout.rendered, shadowRootOf };

export function groups() {
  return identityReport(document, document.activeElement, detect, layout);
}

export async function fill(index: number, values: IdentityValues, change?: () => void, limit = Infinity) {
  const group = groups()[index];
  if (!group) throw new Error("Missing section " + index);
  const url = location.href;
  change?.();
  return fillIdentity(document, detect, layout, group, values, url, async () => --limit >= 0);
}
