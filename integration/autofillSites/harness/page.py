"""The page a browser shows: reading its text fields and tapping them.

Field values are the oracle for "did the values land". Taps stay real screen taps,
as a user's would be; the page only says where its fields are.
"""

from __future__ import annotations

from collections.abc import Callable, Iterator
from contextlib import contextmanager
from dataclasses import dataclass
import json
import time

from . import cdp
from . import rdp
from . import ui
from .device import Device


# Lists text-like inputs of the top document, its open shadow roots and its
# same-origin frames. Cross-origin frames are reported as such, not read.
FIELDS_SCRIPT = r"""
(() => {
  const skip = new Set(['hidden', 'submit', 'button', 'image', 'reset', 'file', 'checkbox', 'radio', 'range', 'color']);
  const fields = [];
  // Cut away by an ancestor that hides its overflow, such as a zero-height box
  // around a password field meant for password managers only.
  const clipped = (el, rect) => {
    for (let a = el.parentElement; a && a !== document.body; a = a.parentElement) {
      const s = getComputedStyle(a);
      if (![s.overflowX, s.overflowY].some((o) => o === 'hidden' || o === 'clip')) continue;
      const r = a.getBoundingClientRect();
      const w = Math.min(rect.right, r.right) - Math.max(rect.left, r.left);
      const h = Math.min(rect.bottom, r.bottom) - Math.max(rect.top, r.top);
      if (w <= 1 || h <= 1) return true;
    }
    return false;
  };
  const visit = (root, frame) => {
    for (const el of root.querySelectorAll('input, textarea')) {
      const type = (el.getAttribute('type') || (el.tagName === 'TEXTAREA' ? 'textarea' : 'text')).toLowerCase();
      if (skip.has(type)) continue;
      const rect = el.getBoundingClientRect();
      const style = getComputedStyle(el);
      const shown = el.checkVisibility
        ? el.checkVisibility({checkOpacity: true, checkVisibilityCSS: true, opacityProperty: true, visibilityProperty: true})
        : style.visibility !== 'hidden' && style.display !== 'none';
      const visible = rect.width > 1 && rect.height > 1 && shown && !clipped(el, rect);
      // Another form control over its centre, such as a hint field stacked under the
      // username one. Floating labels and wrappers on top are common and do not count.
      let covered = false;
      const cx = rect.left + rect.width / 2, cy = rect.top + rect.height / 2;
      if (visible && cx >= 0 && cy >= 0 && cx < window.innerWidth && cy < window.innerHeight && root.elementFromPoint) {
        const hit = root.elementFromPoint(cx, cy);
        covered = !!hit && hit !== el && hit.matches('input, textarea, select');
      }
      fields.push({
        frame,
        type,
        id: el.id || null,
        name: el.getAttribute('name'),
        autocomplete: el.getAttribute('autocomplete'),
        value: el.value,
        visible,
        covered,
        focused: el === root.activeElement,
        // CSS pixels of the layout viewport; only meaningful in the top document.
        rect: [rect.left, rect.top, rect.width, rect.height],
      });
    }
    for (const host of root.querySelectorAll('*')) {
      if (host.shadowRoot) visit(host.shadowRoot, frame + '>shadow');
    }
  };
  visit(document, 'top');
  const crossOrigin = [];
  for (let i = 0; i < window.frames.length; i++) {
    try {
      visit(window.frames[i].document, 'frame' + i);
    } catch (e) {
      crossOrigin.push(i);
    }
  }
  return {url: location.href, fields, crossOrigin, viewport: __viewport()};
})()
"""

VIEWPORT_FUNCTION = r"""
const __viewport = () => {
  const vv = window.visualViewport;
  return {
    dpr: window.devicePixelRatio,
    scale: vv ? vv.scale : 1,
    offsetLeft: vv ? vv.offsetLeft : 0,
    offsetTop: vv ? vv.offsetTop : 0,
    width: vv ? vv.width : window.innerWidth,
    height: vv ? vv.height : window.innerHeight,
  };
};
"""

# A transparent layer over the whole page that records where the next touch lands
# and keeps it from the page.
CALIBRATION_INSTALL = r"""
(() => {
  document.getElementById('__autofill_sites_calibration')?.remove();
  const layer = document.createElement('div');
  layer.id = '__autofill_sites_calibration';
  layer.style.cssText = 'position:fixed;left:0;top:0;width:100vw;height:100vh;z-index:2147483647;background:transparent;touch-action:none';
  window.__autofillSitesTouch = null;
  const swallow = (e) => { e.preventDefault(); e.stopPropagation(); };
  layer.addEventListener('pointerdown', (e) => { window.__autofillSitesTouch = [e.clientX, e.clientY]; swallow(e); }, true);
  for (const type of ['pointerup', 'touchstart', 'touchend', 'mousedown', 'mouseup', 'click']) {
    layer.addEventListener(type, swallow, true);
  }
  document.documentElement.appendChild(layer);
  return true;
})()
"""

CALIBRATION_READ = r"""
(() => ({touch: window.__autofillSitesTouch, viewport: __viewport()}))()
"""

CALIBRATION_REMOVE = r"""
(() => { document.getElementById('__autofill_sites_calibration')?.remove(); delete window.__autofillSitesTouch; return true; })()
"""

VISIBILITY_SCRIPT = "document.visibilityState"
VISIBILITY_TIMEOUT_SECONDS = 2
CALIBRATION_SETTLE_SECONDS = 0.5


class PageError(RuntimeError):
    pass


@dataclass(frozen=True)
class Page:
    """One open page that scripts run in."""

    # The engine's handle of the tab: a DevTools target id or a console actor.
    handle: str
    run: Callable[[str], object]

    def evaluate(self, script: str) -> object:
        # One expression, so both engines can wrap it, and nothing global is declared.
        return self.run(f"(() => {{ {VIEWPORT_FUNCTION}\nreturn ({script}); }})()")


@dataclass(frozen=True)
class PageFields:
    url: str
    fields: list[dict]
    cross_origin_frames: list[int]
    viewport: dict


@dataclass(frozen=True)
class ScreenMapping:
    """Screen pixel = origin + (CSS pixel - visual viewport offset) * factor."""

    origin_x: float
    origin_y: float
    factor: float

    def point(self, css_x: float, css_y: float, viewport: dict) -> tuple[int, int]:
        x = self.origin_x + (css_x - viewport["offsetLeft"]) * self.factor
        y = self.origin_y + (css_y - viewport["offsetTop"]) * self.factor
        return round(x), round(y)


@contextmanager
def visible_page(device: Device, package: str, engine: str, close_frozen: bool = False) -> Iterator[Page]:
    """The page on screen; the only page when the browser itself is in the background.

    With `close_frozen`, Chromium tabs that do not answer are closed: Chromium freezes
    background tabs, and each one costs a timeout on every lookup. A tab that is only
    hidden stays, as the case's own tab may be still opening.
    """
    if engine == "chromium":
        with _visible_chromium_page(device, package, close_frozen) as page:
            yield page
    elif engine == "gecko":
        with _visible_gecko_page(device, package) as page:
            yield page
    else:
        raise PageError(f"Unknown engine '{engine}'")


@contextmanager
def _visible_chromium_page(device: Device, package: str, close_frozen: bool) -> Iterator[Page]:
    port = cdp.open_port(device, package)
    sessions: list[cdp.Session] = []
    try:
        candidates = []
        for target in cdp.targets(port):
            if target.type != "page" or not target.ws_url:
                continue
            session = cdp.Session(target.ws_url)
            sessions.append(session)
            session.set_timeout(VISIBILITY_TIMEOUT_SECONDS)
            try:
                visibility = session.evaluate(VISIBILITY_SCRIPT)
            except cdp.CdpError:
                visibility = "frozen"  # Chromium freezes background tabs
            session.set_timeout(cdp.TIMEOUT_SECONDS)
            if visibility == "frozen" and close_frozen:
                cdp.close_target(port, target.id)
                continue
            candidates.append((target.id, session.evaluate, visibility))
        yield _choose(candidates)
    finally:
        for session in sessions:
            session.close()
        cdp.remove_forward(device, port)


@contextmanager
def _visible_gecko_page(device: Device, package: str) -> Iterator[Page]:
    port = rdp.forward(device, package)
    try:
        conn = rdp.Connection(port)
        try:
            candidates = []
            for console in conn.tab_consoles():
                run = (lambda c: lambda script: conn.evaluate(c, script))(console)
                candidates.append((console, run, run(VISIBILITY_SCRIPT)))
            yield _choose(candidates)
        finally:
            conn.close()
    finally:
        device.adb("forward", "--remove", f"tcp:{port}")


def _choose(candidates: list[tuple[str, Callable[[str], object], object]]) -> Page:
    if not candidates:
        raise PageError("The browser has no open page")
    visible = [c for c in candidates if c[2] == "visible"]
    if len(visible) == 1:
        chosen = visible[0]
    elif not visible and len(candidates) == 1:
        chosen = candidates[0]
    else:
        raise PageError(f"Expected one visible page, found {len(visible)} of {len(candidates)}")
    return Page(handle=chosen[0], run=chosen[1])


def read_fields(page: Page) -> PageFields:
    value = page.evaluate(FIELDS_SCRIPT)
    if not isinstance(value, dict):
        raise PageError(f"Unexpected page script result: {value!r}")
    return PageFields(
        url=value["url"],
        fields=value["fields"],
        cross_origin_frames=value["crossOrigin"],
        viewport=value["viewport"],
    )


TEXT_SCRIPT = r"""
(() => document.title + '\n' + ((document.body && document.body.innerText) || '').slice(0, 3000))()
"""


def read_text(page: Page) -> str:
    """The page's title and the start of its text."""
    value = page.evaluate(TEXT_SCRIPT)
    return value if isinstance(value, str) else ""


def calibrate(device: Device, page: Page, at: tuple[int, int]) -> ScreenMapping:
    """Taps `at` on a transparent layer and derives the page-to-screen mapping from
    where the page saw the touch. A setup check for `page_origin`, not part of a case:
    the page's own window listeners see the tap before the layer does, and some close
    their login dialog on it."""
    page.evaluate(CALIBRATION_INSTALL)
    try:
        device.tap(*at)
        time.sleep(CALIBRATION_SETTLE_SECONDS)
        value = page.evaluate(CALIBRATION_READ)
    finally:
        page.evaluate(CALIBRATION_REMOVE)
    if not isinstance(value, dict) or not value.get("touch"):
        raise PageError("The calibration tap did not reach the page")
    client_x, client_y = value["touch"]
    viewport = value["viewport"]
    factor = viewport["dpr"] * viewport["scale"]
    return ScreenMapping(
        origin_x=at[0] - (client_x - viewport["offsetLeft"]) * factor,
        origin_y=at[1] - (client_y - viewport["offsetTop"]) * factor,
        factor=factor,
    )


def page_origin(nodes: list[ui.UiNode], top_bar: str | None) -> tuple[int, int] | None:
    """Screen pixel of the page viewport's top-left corner, from the screen's elements.

    Where the browser exposes the page, its accessibility root (class WebView) covers
    exactly the viewport (Chrome, Firefox). Otherwise the page starts below the
    browser's top bar, `top_bar` being the end of its resource id, inside the content
    view that the bar overlays (Brave).
    """
    roots = [n for n in nodes if n.cls == "WebView"]
    if roots:
        left, top, _, _ = max(roots, key=_area).bounds
        return left, top
    content = ui.content_bounds(nodes)
    if content is None or top_bar is None:
        return None
    bars = [n for n in nodes if n.res_id.endswith(top_bar) and n.bounds[3] > content[1]]
    top = max([content[1]] + [n.bounds[3] for n in bars])
    return content[0], top


def _area(node: ui.UiNode) -> int:
    left, top, right, bottom = node.bounds
    return (right - left) * (bottom - top)


def tap_field(device: Device, package: str, engine: str, index: int, top_bar: str | None = None) -> tuple[int, int]:
    """Taps field `index` of `read_fields` like a user would; returns where.

    Only reads the screen and the page to place the tap: no extra tap the page could
    react to.
    """
    origin = _page_origin_on_screen(device, top_bar)
    with visible_page(device, package, engine) as handle:
        fields = read_fields(handle)
    if not 0 <= index < len(fields.fields):
        raise PageError(f"No field [{index}]; the page has {len(fields.fields)}")
    if not in_top_document(fields.fields[index]):
        raise PageError("Only fields of the top document have a screen position")
    return _tap_rect(device, origin, fields.viewport, fields.fields[index]["rect"])


# The first visible element whose own label is the text, ignoring case and spacing.
FIND_TEXT_SCRIPT = r"""
((want) => {
  const norm = (s) => (s || '').replace(/\s+/g, ' ').trim().toLowerCase();
  const target = norm(want);
  const selector = 'a, button, label, [role=button], [role=link], [role=tab], input[type=submit], input[type=button], [onclick], [tabindex]';
  for (const el of document.querySelectorAll(selector)) {
    const label = norm(el.innerText || el.value || el.getAttribute('aria-label'));
    if (label !== target) continue;
    const rect = el.getBoundingClientRect();
    if (rect.width <= 0 || rect.height <= 0) continue;
    return {rect: [rect.left, rect.top, rect.width, rect.height], viewport: __viewport()};
  }
  return null;
})(__TEXT__)
"""


def tap_text(device: Device, package: str, engine: str, text: str, top_bar: str | None = None) -> tuple[int, int] | None:
    """Taps the element labelled `text`, such as a "Log in" button that opens the form.
    Returns where, or None when the page has no such element."""
    origin = _page_origin_on_screen(device, top_bar)
    with visible_page(device, package, engine) as handle:
        found = handle.evaluate(FIND_TEXT_SCRIPT.replace("__TEXT__", json.dumps(text)))
    if not isinstance(found, dict):
        return None
    return _tap_rect(device, origin, found["viewport"], found["rect"])


def _page_origin_on_screen(device: Device, top_bar: str | None) -> tuple[int, int]:
    origin = page_origin(ui.parse(device.ui_dump(), everything=True), top_bar)
    if origin is None:
        raise PageError("Could not place the page on screen: no web content view, or no `top_bar` for it")
    return origin


def _tap_rect(device: Device, origin: tuple[int, int], viewport: dict, rect: list[float]) -> tuple[int, int]:
    if not rect_on_screen(rect, viewport):
        raise PageError("The element is outside the visible page; scroll first")
    mapping = ScreenMapping(origin_x=origin[0], origin_y=origin[1], factor=viewport["dpr"] * viewport["scale"])
    left, top, width, height = rect
    x, y = mapping.point(left + width / 2, top + height / 2, viewport)
    device.tap(x, y)
    return x, y


def field_on_screen(fields: PageFields, index: int) -> bool:
    return rect_on_screen(fields.fields[index]["rect"], fields.viewport)


def rect_on_screen(rect: list[float], viewport: dict) -> bool:
    """Whether the centre of a CSS pixel rectangle is inside the visual viewport."""
    left, top, width, height = rect
    x = left + width / 2 - viewport["offsetLeft"]
    y = top + height / 2 - viewport["offsetTop"]
    return 0 <= x < viewport["width"] and 0 <= y < viewport["height"]


def in_top_document(field: dict) -> bool:
    """Fields of the top document and of its shadow roots share its coordinates."""
    return field["frame"].split(">", 1)[0] == "top"
