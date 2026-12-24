#!/usr/bin/env python3
"""Plan Keyguard glossary additions. Only --apply-reviewed can write to Crowdin."""

import argparse
import csv
import http.client
import json
import os
import sys
from collections import defaultdict
from pathlib import Path

if __package__:
    from . import check_glossary as check
else:
    import check_glossary as check


PROJECT = 610073
GLOSSARY = 398731
PATH = f"/glossaries/{GLOSSARY}"
MARKER = "Keyguard ID: "
PILOT = (
    "account.source", "account.service", "transfer.source_account",
    "action.send", "sharing.send", "access.passkey", "access.security_key",
    "access.authenticator_key", "access.otp", "brand.keyguard",
    "feature.watchtower", "identity.ssn", "report.pwned",
)


def read_csv(path):
    with path.open(encoding="utf-8-sig", newline="") as stream:
        return list(csv.DictReader(stream))


def term_for(concept, locale, row):
    text = row["preferred"]
    notes = []
    if locale == "en":
        text = concept["english"]
        if text != row["preferred"]:
            notes.append("US label: " + row["preferred"])
        if concept["aliases"]:
            notes.append("Source aliases: " + concept["aliases"].replace("|", " · "))
    for key, label in (("variants", "Contextual forms"), ("avoid_in_context", "Avoid in this sense")):
        if row[key]:
            notes.append(f"{label}: " + row[key].replace("|", " · "))

    term = {"languageId": locale, "text": text, "status": "preferred"}
    if row["usage"]:
        term["description"] = row["usage"]
    if notes:
        term["note"] = "\n".join(notes)
    if concept["part_of_speech"] == "acronym":
        # A localized field label can expand a source acronym, e.g. SSN.
        if text == concept["english"]:
            term["type"] = "acronym"
    else:
        term["partOfSpeech"] = concept["part_of_speech"]
    return term


def local_catalog(full=False):
    root = check.GLOSSARY.parent
    catalog = check.check_glossary(check.GLOSSARY, check.read_sources())
    check.check_locales(root, catalog, check.SOURCES[0].parent)
    codes = {r["locale"]: r["android_code"] for r in read_csv(root / "locales.csv")}
    locales = {
        lang: {r["id"]: r for r in read_csv(root / "locales" / f"{lang}.csv")}
        for lang in codes
    }
    desired = {}
    for key in catalog if full else PILOT:
        row = catalog[key]
        translate = row["policy"] != "preserve" or key == "feature.watchtower"
        fields = {
            "subject": row["domain"], "definition": row["definition"],
            "note": MARKER + key, "translatable": translate,
        }
        terms = {"en": term_for(row, "en", locales["en"][key])}
        if translate:
            for lang in sorted(codes.keys() - {"en"}):
                terms[lang] = term_for(row, lang, locales[lang][key])
        desired[key] = (fields, terms)
    return codes, desired


def request(path, method="GET", body=None):
    token = os.environ.get("CROWDIN_PERSONAL_TOKEN")
    if not token:
        raise ValueError("Use --snapshot for offline planning or configure CROWDIN_PERSONAL_TOKEN")
    conn = http.client.HTTPSConnection("api.crowdin.com", timeout=45)
    try:
        headers = {"Authorization": f"Bearer {token}", "Content-Type": "application/json"}
        conn.request(method, "/api/v2" + path, json.dumps(body) if body else None, headers)
        response = conn.getresponse()
        if not 200 <= response.status < 300:
            raise ValueError(f"{method} {path} failed with HTTP {response.status}")
        return json.load(response)["data"]
    finally:
        conn.close()


def list_all(resource):
    items = []
    while True:
        page = request(f"{PATH}/{resource}?limit=100&offset={len(items)}&orderBy=id")
        items.extend(item["data"] for item in page)
        if len(page) < 100:
            return items


def snapshot():
    return {
        "project": request(f"/projects/{PROJECT}"),
        "glossary": request(PATH),
        "concepts": list_all("concepts"),
        "terms": list_all("terms"),
    }


def validate_snapshot(state, codes):
    project, glossary = state["project"], state["glossary"]
    if (project["id"] != PROJECT or glossary["id"] != GLOSSARY
            or project["defaultGlossaryId"] != GLOSSARY or GLOSSARY not in project["assignedGlossaries"]
            or glossary["isShared"] or glossary["projectIds"] != [PROJECT]):
        raise ValueError("Expected Keyguard's dedicated default glossary")
    actual = {lang["id"]: lang["androidCode"] for lang in project["targetLanguages"]}
    if (actual != codes or set(project["targetLanguageIds"]) != codes.keys()
            or project["sourceLanguageId"] != "en" or glossary["languageId"] != "en"):
        raise ValueError("Crowdin languages or Android mappings differ from the local glossary")
    # Crowdin counts glossary entries once, even when list_terms returns
    # a separate preferred term for each of the project's languages.
    if len(state["concepts"]) != glossary["terms"]:
        raise ValueError("Incomplete glossary snapshot or concurrent changes")
    for resource in ("terms", "concepts"):
        items = state[resource]
        if any(item["glossaryId"] != GLOSSARY for item in items):
            raise ValueError(f"Wrong glossary in {resource}")
        if len({item["id"] for item in items}) != len(items):
            raise ValueError(f"Duplicate remote IDs in {resource}")


def differences(actual, expected):
    return {k: {"remote": actual.get(k), "local": v}
            for k, v in expected.items() if actual.get(k) != v}


def plan(state, codes, desired):
    validate_snapshot(state, codes)
    concepts = {c["id"]: c for c in state["concepts"]}
    managed = defaultdict(list)
    terms = defaultdict(lambda: defaultdict(list))
    unowned = defaultdict(list)
    known_ids = {row["id"] for row in read_csv(check.GLOSSARY)}
    owned = set()
    for cid, concept in concepts.items():
        note = concept.get("note") or ""
        if note.startswith(MARKER) and note[len(MARKER):] in known_ids:
            managed[note[len(MARKER):]].append(cid)
            owned.add(cid)
    for term in state["terms"]:
        cid = term["conceptId"]
        if cid not in concepts:
            raise ValueError(f"Missing concept for term {term['id']}")
        terms[cid][term["languageId"]].append(term)
        if term["languageId"] == "en" and cid not in owned:
            unowned[check.normalized(term["text"])].append(cid)

    additions, conflicts, matched = [], [], {}
    unchanged = 0
    for key, (fields, wanted) in desired.items():
        ids = managed[key]
        unknown = unowned[check.normalized(wanted["en"]["text"])]
        if unknown or len(ids) > 1:
            conflicts.append({"key": key, "reason": "unmanaged or duplicate concept",
                              "ids": sorted(set(ids + unknown))})
            continue
        if not ids:
            additions.append({"key": key, "concept": fields, "terms": list(wanted.values())})
            continue
        cid = matched[key] = ids[0]
        delta = differences(concepts[cid], fields)
        if delta:
            conflicts.append({"key": key, "conceptId": cid, "changes": delta})
            continue
        missing = []
        for lang, term in wanted.items():
            current = terms[cid].get(lang, [])
            if not current and lang != "en":
                missing.append(term)
                continue
            preferred = [t for t in current if t.get("status") == "preferred"]
            if len(preferred) != 1:
                conflicts.append({"key": key, "language": lang, "conceptId": cid,
                                  "reason": "missing or ambiguous preferred term"})
                continue
            delta = differences(preferred[0], term)
            if delta:
                conflicts.append({"key": key, "language": lang, "termId": preferred[0]["id"],
                                  "changes": delta})
            else:
                unchanged += 1
        if missing:
            additions.append({"key": key, "conceptId": cid, "terms": missing})

    summary = {
        "concepts": len(desired), "add_concepts": sum("concept" in a for a in additions),
        "add_terms": sum(len(a["terms"]) for a in additions), "unchanged_terms": unchanged,
        "updates": 0, "deletions": 0, "conflicts": len(conflicts),
    }
    return {"projectId": PROJECT, "glossaryId": GLOSSARY, "summary": summary,
            "matched": matched, "conflicts": conflicts, "additions": additions}


def apply_reviewed(reviewed, current, existing_concepts):
    if current != reviewed or current["conflicts"]:
        raise ValueError("Plan changed or contains conflicts. Review a fresh dry run.")
    bound = {concept["id"] for concept in existing_concepts}
    for change in current["additions"]:
        pending = iter(change["terms"])
        if "concept" in change:
            # The first term creates a new concept. Never merge homonyms by spelling.
            source = request(f"{PATH}/terms", "POST", next(pending))
            cid = source["conceptId"]
            if type(cid) is not int or cid <= 0 or cid in bound:
                raise ValueError("Unexpected concept ID returned by Crowdin")
            bound.add(cid)
            print(f"{change['key']} -> {cid}", file=sys.stderr, flush=True)
            request(f"{PATH}/concepts/{cid}", "PUT", change["concept"])
        else:
            cid = change["conceptId"]
        for term in pending:
            created = request(f"{PATH}/terms", "POST", {**term, "conceptId": cid})
            if created["conceptId"] != cid:
                raise ValueError("Unexpected term assignment returned by Crowdin")


def main():
    parser = argparse.ArgumentParser(description=__doc__, allow_abbrev=False)
    parser.add_argument("--all", action="store_true", help="Include the entire catalog instead of the pilot")
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--snapshot", type=Path, help="Read an offline JSON snapshot instead of calling Crowdin")
    mode.add_argument("--apply-reviewed", type=Path, help="Apply only additions in an exact, conflict-free plan")
    parser.add_argument("--output", type=Path, help="Write a new JSON report instead of printing it")
    args = parser.parse_args()
    if args.output and args.output.exists():
        parser.error("Choose a new output file")
    codes, desired = local_catalog(args.all)
    state = json.loads(args.snapshot.read_text(encoding="utf-8")) if args.snapshot else snapshot()
    report = plan(state, codes, desired)
    if args.apply_reviewed:
        reviewed = json.loads(args.apply_reviewed.read_text(encoding="utf-8"))
        apply_reviewed(reviewed, report, state["concepts"])
        report = plan(snapshot(), codes, desired)
    content = json.dumps(report, ensure_ascii=False, indent=2)
    if args.output:
        with args.output.open("x", encoding="utf-8") as stream:
            print(content, file=stream)
        print(json.dumps(report["summary"]))
    else:
        print(content)
    return 1 if report["conflicts"] or (args.apply_reviewed and report["additions"]) else 0


if __name__ == "__main__":
    try:
        sys.exit(main())
    except (ValueError, KeyError, OSError, http.client.HTTPException, csv.Error) as error:
        sys.exit(f"Glossary sync stopped: {error}")
