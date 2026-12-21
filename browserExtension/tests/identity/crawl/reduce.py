# /// script
# dependencies = ["lxml==6.2.1"]
# ///
"""Reduce a local Firefox-AI/form-autofill data/common_crawl or data/generated directory to inert JSONL."""
import json
import re
import sys
from pathlib import Path

from lxml import html

CONTROL = {"input", "select", "textarea"}
CAPTION = {"label", "legend", "h1", "h2", "h3", "h4", "h5", "h6"}
CONTAINER = {"form", "fieldset", "article", "section"}
ATTRIBUTES = ("id", "name", "type", "autocomplete", "placeholder", "for", "role", "aria-label", "aria-labelledby")
ANNOTATION = "data-moz-autofill-type"


def clean(value):
    text = " ".join(value.split())
    if len(text) > 80 or text.isdigit() or re.search(r"[@<>]|://|\d{6}|[a-f0-9]{16}", text, re.I):
        return ""
    return text


def reduce_page(source):
    page = html.fromstring(source)
    for node in page.xpath("//script|//style|//template|//noscript|//option|//button"):
        node.drop_tree()
    fields = [el for el in page.iter(*sorted(CONTROL))
              if el.get("type", "").lower() not in {"hidden", "image", "reset", "submit", "button", "file"}]
    roles = {el.get(ANNOTATION) for el in fields}
    address = "postal-code" in roles and roles & {"address-level2", "address-line1", "street-address"}
    contact = {"tel", "email"} <= roles and roles & {"given-name", "name"}
    if not (address or contact):
        return None

    # The archive wraps each capture in its own fieldset and adds a hostname heading.
    # Only keep the captured forms, including their semantic containers and labels.
    refs = {ref for el in fields for ref in el.get("aria-labelledby", "").split()}
    rows = []
    parents = {}
    for el in page.xpath("//form/descendant-or-self::*"):
        tag = el.tag
        caption = tag in CAPTION or el.get("role") == "heading" or el.get("id") in refs
        if tag in CONTROL:
            if el not in fields:
                continue
        elif tag not in CONTAINER | CAPTION:
            if not (caption or el.get("role") in {"group", "region", "form", "search"} or
                    (tag == "div" and el.get("id") and el.xpath(".//input|.//select|.//textarea"))):
                continue
            tag = "div"
        parent = next((parents[p] for p in el.iterancestors() if p in parents), -1)
        attrs = {key: value for key in ATTRIBUTES if (value := clean(el.get(key, "")))}
        row = [parent, tag, attrs]
        if "placeholder" in attrs and any(ch.isdigit() for ch in attrs["placeholder"]):
            del attrs["placeholder"]
        if tag in CONTROL:
            row.append(el.get(ANNOTATION, ""))
        elif caption:
            # Never include textarea contents or other controls' default values.
            row.append(clean(" ".join(el.xpath(".//text()[not(ancestor::textarea)]"))))
        parents[el] = len(rows)
        rows.append(row)
    return rows


root = Path(sys.argv[1])
metadata = map(json.loads, (root / "manifest.jsonl").read_text(encoding="utf8").splitlines())
languages = {row["filename"]: row.get("lang") or row["locale"] for row in metadata if "filename" in row}
seen = set()
for file in sorted(root.glob("*.html")):
    rows = reduce_page(file.read_text(encoding="utf8"))
    if not rows:
        continue
    # Repeated captures with the same controls shouldn't add weight to the scores.
    key = tuple((tag, tuple(attrs.items())) for _, tag, attrs, *_ in rows if tag in CONTROL)
    if key in seen:
        continue
    seen.add(key)
    print(json.dumps([file.stem, languages[file.name], rows], ensure_ascii=False, separators=(",", ":")))
