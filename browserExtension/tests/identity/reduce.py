"""Reduce the pinned Chromium heuristics input/ and output/ into inert test data."""
import json
import sys
from difflib import SequenceMatcher
from html.parser import HTMLParser
from pathlib import Path

ROOT = Path(sys.argv[1])


class Controls(HTMLParser):
    def __init__(self):
        super().__init__()
        self.fields = []
        self.form = self.group = ""
        self.sequence = 0

    def handle_starttag(self, tag, attributes):
        attrs = dict(reversed(attributes))  # HTML keeps the first duplicate attribute.
        self.sequence += 1
        if tag == "form":
            self.form = attrs.get("id") or str(self.sequence)
        if tag == "fieldset":
            self.group = str(self.sequence)
        if tag not in ("input", "select", "textarea"):
            return
        kind = (attrs.get("type") or "text").lower() if tag == "input" else tag
        if kind in ("hidden", "submit", "reset", "file", "button", "image"):
            return
        self.fields.append([
            attrs.get("form") or self.form, self.group, kind,
            attrs.get("name") or "", attrs.get("id") or "",
            attrs.get("autocomplete") or "",
        ])

    def handle_endtag(self, tag):
        if tag == "form":
            self.form = ""
        if tag == "fieldset":
            self.group = ""


def reduce_case(path):
    parser = Controls()
    parser.feed(path.read_text())
    parser.close()
    source = (ROOT / "output" / (path.stem + ".out")).read_text()
    rows = []
    for line in source.splitlines():
        if "|" not in line:
            continue
        # A label itself can include a pipe. Never retain the value column.
        expected, name, rest = line.split("|", 2)
        label, _, section = rest.rsplit("|", 2)
        rows.append((name.strip(), [expected.strip(), section.strip(), label.strip()[:200]]))

    # Chromium lists forms in a different order on some pages. Match runs
    # first so a search box named "zip" doesn't displace a checkout field.
    keys = [f[3] or f[4] for f in parser.fields]
    matcher = SequenceMatcher(None, keys, [name for name, _ in rows], autojunk=False)
    matched = {}
    for a, b, size in matcher.get_matching_blocks():
        for i in range(size):
            matched[b+i] = a+i
    free = set(range(len(keys))) - set(matched.values())
    for i, (name, _) in enumerate(rows):
        if i in matched:
            continue
        for j in sorted(free):
            if keys[j] == name:
                matched[i] = j
                free.remove(j)
                break
    results = []
    for i in sorted(range(len(rows)), key=lambda n: matched.get(n, len(keys))):
        control = parser.fields[matched[i]] if i in matched else None
        results.append([*rows[i][1], control])
    return [path.stem, results]


for fixture in sorted((ROOT / "input").glob("*.html")):
    print(json.dumps(reduce_case(fixture), ensure_ascii=False, separators=(",", ":")))
