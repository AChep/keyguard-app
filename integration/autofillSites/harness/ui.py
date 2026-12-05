"""A short, numbered view of the screen's accessibility tree.

Agents read it instead of the raw uiautomator XML, which is large and mostly layout.
"""

from __future__ import annotations

from dataclasses import asdict, dataclass
import json
from pathlib import Path
import re
import xml.etree.ElementTree as ET


BOUNDS = re.compile(r"\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]")
TEXT_LIMIT = 80


@dataclass(frozen=True)
class UiNode:
    index: int
    cls: str
    text: str
    desc: str
    res_id: str
    package: str
    bounds: tuple[int, int, int, int]
    flags: tuple[str, ...]

    @property
    def center(self) -> tuple[int, int]:
        left, top, right, bottom = self.bounds
        return (left + right) // 2, (top + bottom) // 2

    def line(self) -> str:
        parts = [f"[{self.index}]", self.cls]
        if self.text:
            parts.append(json.dumps(_clip(self.text), ensure_ascii=False))
        if self.desc and self.desc != self.text:
            parts.append("desc=" + json.dumps(_clip(self.desc), ensure_ascii=False))
        if self.res_id:
            parts.append("#" + self.res_id)
        if self.flags:
            parts.append("(" + ", ".join(self.flags) + ")")
        x, y = self.center
        parts.append(f"@{x},{y}")
        return " ".join(parts)


def _clip(value: str) -> str:
    value = " ".join(value.split())
    return value if len(value) <= TEXT_LIMIT else value[: TEXT_LIMIT - 1] + "…"


def parse(root: ET.Element, everything: bool = False) -> list[UiNode]:
    """The nodes an agent can act on or read; with `everything`, all nodes on screen."""
    nodes: list[UiNode] = []
    for el in root.iter("node"):
        match = BOUNDS.fullmatch(el.get("bounds", ""))
        if not match:
            continue
        bounds = tuple(int(v) for v in match.groups())
        if bounds[2] <= bounds[0] or bounds[3] <= bounds[1]:
            continue
        cls = el.get("class", "").rsplit(".", 1)[-1]
        text = el.get("text", "")
        desc = el.get("content-desc", "")
        flags = tuple(
            name
            for name, attr in (
                ("click", "clickable"),
                ("focus", "focusable"),
                ("focused", "focused"),
                ("password", "password"),
                ("scroll", "scrollable"),
                ("checked", "checked"),
                ("selected", "selected"),
            )
            if el.get(attr) == "true"
        )
        if el.get("enabled") == "false":
            flags += ("disabled",)
        interesting = text or desc or "click" in flags or "focus" in flags or cls == "EditText"
        if not interesting and not everything:
            continue
        nodes.append(
            UiNode(
                index=len(nodes),
                cls=cls,
                text=text,
                desc=desc,
                res_id=el.get("resource-id", ""),
                package=el.get("package", ""),
                bounds=bounds,
                flags=flags,
            ),
        )
    return nodes


def content_bounds(nodes: list[UiNode]) -> tuple[int, int, int, int] | None:
    """Screen bounds of the browser's web content: the largest web view node."""
    candidates = [n for n in nodes if n.cls == "WebView" or n.desc == "Web View"]
    if not candidates:
        return None

    def area(node: UiNode) -> int:
        left, top, right, bottom = node.bounds
        return (right - left) * (bottom - top)

    return max(candidates, key=area).bounds


def render(nodes: list[UiNode]) -> str:
    lines: list[str] = []
    package = None
    for node in nodes:
        if node.package != package:
            package = node.package
            lines.append(f"-- {package}")
        lines.append(node.line())
    return "\n".join(lines)


def save(nodes: list[UiNode], path: Path) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps([asdict(n) for n in nodes]))


def load(path: Path) -> list[UiNode]:
    if not path.is_file():
        return []
    return [
        UiNode(**{**raw, "bounds": tuple(raw["bounds"]), "flags": tuple(raw["flags"])})
        for raw in json.loads(path.read_text())
    ]
