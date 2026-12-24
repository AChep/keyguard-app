"""Annotate translation proposals with resource-specific glossary context, offline."""

import argparse
import csv
import json
from collections import defaultdict
from pathlib import Path

if __package__:
    from . import check_glossary as check
else:
    import check_glossary as check


def index(catalog):
    examples = defaultdict(set)
    labels = defaultdict(set)
    for concept, row in catalog.items():
        for key in row["examples"].split():
            examples[key].add(concept)
        for label in [row["english"], *row["aliases"].split("|")]:
            if label:
                labels[check.normalized(label)].add(concept)
    return examples, labels


def review(row, examples, labels, terms):
    key = row["key"]
    mapped = examples.get(key, set())
    label = labels.get(check.normalized(row["english"]), set())
    hints = label - mapped
    checks = []
    # A sentence can illustrate multiple concepts. Only a unique key mapping
    # can supply a default sense, and only a full label can be compared directly.
    concept = next(iter(mapped)) if len(mapped) == 1 else None
    if len(mapped) > 1:
        checks.append("Check each use of this resource before choosing a meaning.")
    if row.get("concept") and row["concept"] not in mapped:
        checks.append("The proposed concept has no example for this key.")
    if key == "duplicate":
        checks.append("This menu command creates a copy.")
    if key == "vault_view_text_phone_action":
        checks.append("This action sends an SMS to the selected number.")
    if "item.login" in mapped:
        checks.append("Check the saved record in the create screen and autofill picker.")
    if concept and concept in label:
        term = terms[concept]
        avoid = {check.normalized(t) for t in term["avoid_in_context"].split("|") if t}
        for field in ("current", "proposal"):
            if check.normalized(row.get(field) or "") in avoid:
                checks.append(f"Check the {field} wording against the usage note for {concept}.")
    return {
        "key": key, "locale": row["locale"], "form": row.get("form", ""),
        "concept": concept, "examples": sorted(mapped), "label_only": sorted(hints),
        "guidance": {k: terms[k] for k in sorted(mapped)}, "checks": checks,
    }


def audit(rows):
    catalog = check.check_glossary(check.GLOSSARY, check.read_sources())
    examples, labels = index(catalog)
    locales = check.GLOSSARY.parent / "locales"
    paths = {p.stem: p for p in locales.glob("*.csv")}
    cache = {}
    for row in rows:
        locale = row["locale"]
        if locale not in paths:
            raise ValueError(f"Unknown locale {locale}")
        if locale not in cache:
            with paths[locale].open(encoding="utf-8-sig", newline="") as stream:
                cache[locale] = {r["id"]: r for r in csv.DictReader(stream)}
        yield review(row, examples, labels, cache[locale])


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("proposals", type=Path)
    args = parser.parse_args()
    rows = json.loads(args.proposals.read_text(encoding="utf-8"))
    print(json.dumps(list(audit(rows)), ensure_ascii=False, indent=2))
