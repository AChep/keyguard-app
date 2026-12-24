"""Keyguard's fill keyboard: picking the keyboard, and reading and tapping its panel.

The panel exposes test tags as resource ids (`kb:state:<state>`, `kb:item:<n>`,
`kb:fill:<key>`, `kb:fields`, `kb:field:<field>`, `kb:search`, `kb:switch`). The
keyboard is a window of its own, so the panel is read from a dump of every window.
"""

from __future__ import annotations

from dataclasses import dataclass
import re
import time
import xml.etree.ElementTree as ET

from .device import Device


KEYGUARD = "keyguard"
GBOARD = "gboard"
KEYBOARD_SERVICE = "com.artemchep.keyguard.android.autofillkeyboard.AutofillKeyboardService"
GBOARD_IME = "com.google.android.inputmethod.latin/com.android.inputmethod.latin.LatinIME"

TAG_PREFIX = "kb:"
STATE_PREFIX = "kb:state:"
ITEM_PREFIX = "kb:item:"
FIELDS_KEY = "kb:fields"
FIELD_PREFIX = "kb:field:"
CODE_DIGITS_FIELD = "kb:field:builtin/OneTimeCodeDigits"
POLL_SECONDS = 0.3
# Swipes through the Fields view before giving up on a field.
FIELD_SCROLL_LIMIT = 5
BOUNDS = re.compile(r"\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]")


def ime_id(app: str, which: str) -> str:
    return f"{app}/{KEYBOARD_SERVICE}" if which == KEYGUARD else GBOARD_IME


def use(device: Device, app: str, which: str) -> None:
    """Makes Keyguard's keyboard or Gboard the current keyboard."""
    ime = ime_id(app, which)
    device.shell(f"ime enable {ime}")
    device.shell(f"ime set {ime}")


def current(device: Device) -> str:
    return device.shell("settings get secure default_input_method").strip()


@dataclass(frozen=True)
class PanelNode:
    tag: str
    # The node's own text and that of its descendants: a merged item card keeps its
    # title and username in child nodes.
    text: str
    bounds: tuple[int, int, int, int]
    # An item card is a radio button: its selection shows as checked.
    selected: bool

    @property
    def center(self) -> tuple[int, int]:
        left, top, right, bottom = self.bounds
        return (left + right) // 2, (top + bottom) // 2


@dataclass(frozen=True)
class Panel:
    state: str
    nodes: dict[str, PanelNode]

    @property
    def items(self) -> list[PanelNode]:
        return sorted(
            (n for tag, n in self.nodes.items() if tag.startswith(ITEM_PREFIX)),
            key=lambda n: int(n.tag[len(ITEM_PREFIX):]),
        )

    def item_for(self, username: str) -> PanelNode | None:
        """The item card that shows the `username`."""
        return next((n for n in self.items if username in n.text), None)


def parse_panel(root: ET.Element) -> Panel | None:
    """The panel in a dump, or None if the keyboard does not show it."""
    nodes: dict[str, PanelNode] = {}
    for el in root.iter("node"):
        tag = el.get("resource-id", "")
        match = BOUNDS.fullmatch(el.get("bounds", ""))
        if not tag.startswith(TAG_PREFIX) or not match:
            continue
        bounds = tuple(int(v) for v in match.groups())
        if bounds[2] <= bounds[0] or bounds[3] <= bounds[1]:
            continue
        texts = [
            value
            for child in el.iter("node")
            for value in (child.get("text", ""), child.get("content-desc", ""))
            if value
        ]
        nodes[tag] = PanelNode(
            tag=tag,
            text=" | ".join(texts),
            bounds=bounds,
            selected=el.get("selected") == "true" or el.get("checked") == "true",
        )
    state = next((tag[len(STATE_PREFIX):] for tag in nodes if tag.startswith(STATE_PREFIX)), None)
    if state is None:
        return None
    return Panel(state=state, nodes=nodes)


def read_panel(device: Device) -> Panel | None:
    return parse_panel(device.ui_dump(all_windows=True))


def wait_for_panel(
    device: Device,
    timeout: float,
    until=lambda panel: panel.state != "loading",
) -> Panel | None:
    """Waits for the panel to show a state that `until` accepts. Returns the last panel
    seen, which may not satisfy `until`, or None if the panel never showed."""
    deadline = time.monotonic() + timeout
    panel = None
    while True:
        panel = read_panel(device) or panel
        if (panel is not None and until(panel)) or time.monotonic() >= deadline:
            return panel
        time.sleep(POLL_SECONDS)


def scroll_to_field(device: Device, panel: Panel, tag: str) -> Panel:
    """Scrolls the Fields view until it shows the field of the `tag`. Returns the panel
    after it, which lacks the field if the view has none."""
    for _ in range(FIELD_SCROLL_LIMIT):
        rows = [n for t, n in panel.nodes.items() if t.startswith(FIELD_PREFIX)]
        if tag in panel.nodes or len(rows) < 2:
            break
        first = min(rows, key=lambda n: n.bounds[1])
        last = max(rows, key=lambda n: n.bounds[1])
        device.swipe(*last.center, *first.center)
        shown = {t for t in panel.nodes if t.startswith(FIELD_PREFIX)}
        panel = read_panel(device) or panel
        if {t for t in panel.nodes if t.startswith(FIELD_PREFIX)} == shown:
            break  # the end of the list
    return panel


def tap(device: Device, panel: Panel, tag: str) -> bool:
    """Taps the panel's node of the `tag`. Returns False if the panel does not show it."""
    node = panel.nodes.get(tag)
    if node is None:
        return False
    device.tap(*node.center)
    return True
