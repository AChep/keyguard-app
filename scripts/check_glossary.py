#!/usr/bin/env python3
"""Check Keyguard's terminology catalog, examples and locale files."""

import csv
import re
import sys
import unicodedata
import xml.etree.ElementTree as ET
from pathlib import Path
from urllib.parse import urlsplit

ROOT = Path(__file__).resolve().parents[1]
GLOSSARY = ROOT / "localization/glossary.csv"
SOURCES = (
    ROOT / "common/src/commonMain/composeResources/values",
    ROOT / "listing/common/base",
    ROOT / "listing/google/base",
)
COLUMNS = ["id", "english", "aliases", "part_of_speech", "policy", "domain", "definition", "examples"]
POLICIES = {"localize", "preserve", "platform", "context"}
PARTS = {"noun", "proper noun", "verb", "adjective", "adverb", "acronym"}
# Public documentation such as docs.github.com can still be cited.
EXCLUDED_EVIDENCE_HOSTS = {
    "bitwarden.com", "github.com", "githubusercontent.com",
    "gitlab.com", "bitbucket.org", "googlesource.com", "codeberg.org",
}


def read_sources():
    sources = {}
    for directory in SOURCES:
        for path in sorted(directory.glob("*.xml")):
            for entry in ET.parse(path).getroot():
                key = entry.attrib["name"]
                if key in sources:
                    raise ValueError(f"Ambiguous example key {key} in {path}")
                forms = list(entry) if entry.tag == "plurals" else [entry]
                sources[key] = [" ".join("".join(form.itertext()).split()) for form in forms]
    return sources


def read_rows(path, columns, optional=()):
    with path.open(encoding="utf-8-sig", newline="") as stream:
        reader = csv.DictReader(stream, strict=True)
        if reader.fieldnames != columns:
            raise ValueError(f"{path}: expected columns {columns}")
        for row in reader:
            location = f"{path}:{reader.line_num}"
            if None in row or any(v is None or v != v.strip() for v in row.values()):
                raise ValueError(f"{location}: malformed row or extra whitespace")
            for column, value in row.items():
                if not value and column not in optional:
                    raise ValueError(f"{location}: missing {column}")
            yield location, row


def check_glossary(path, sources):
    catalog = {}
    for location, row in read_rows(path, COLUMNS, optional={"aliases"}):
        concept = row["id"]
        if not re.fullmatch(r"[a-z][a-z0-9_]*(?:\.[a-z][a-z0-9_]*)+", concept):
            raise ValueError(f"{location}: invalid ID {concept}")
        if concept in catalog:
            raise ValueError(f"{location}: duplicate ID {concept}")
        catalog[concept] = row
        if row["policy"] not in POLICIES or row["part_of_speech"] not in PARTS:
            raise ValueError(f"{location}: unknown policy or part of speech")

        keys = row["examples"].split()
        for key in keys:
            if key not in sources:
                raise ValueError(f"{location}: unknown example {key}")
        terms = [row["english"]]
        if row["aliases"]:
            terms.extend(row["aliases"].split("|"))
        for term in terms:
            if not term.strip() or term != term.strip():
                raise ValueError(f"{location}: invalid alias")
            # Examples can use an inflected form, such as links or merged.
            pattern = re.compile(rf"(?<!\w){re.escape(term)}(?:s|ed|d|ing)?(?!\w)", re.I)
            if not any(pattern.search(text) for key in keys for text in sources[key]):
                raise ValueError(f"{location}: {term!r} missing from the cited examples")
    if not catalog or list(catalog) != sorted(catalog):
        raise ValueError(f"{path}: expected a nonempty glossary sorted by ID")
    return catalog


# These groups have distinct meanings that must survive in labels without context.
# Homonyms like the Login item and the sign-in action are intentional in some locales.
DISTINCTIONS = (
    ("access.app_password", "access.master_password", "access.database_password",
     "access.archive_password", "backup.password"),
    ("access.authenticator_key", "access.code", "access.passkey", "access.password",
     "access.security_key"),
    ("access.passkey", "key.cryptographic", "s3.access_key_id", "s3.secret_access_key"),
    ("access.lock", "access.unlock", "access.sign_in", "access.sign_out"),
    ("access.password", "generator.passphrase"),
    ("action.archive", "action.delete_forever", "action.trash", "action.restore_trash"),
    ("state.archive", "state.trash"),
    ("report.pwned", "report.weak", "report.reused"),
    ("report.breached_accounts", "report.compromised_accounts", "report.vulnerable_accounts"),
    ("key.private", "key.public"),
    ("action.approve", "action.deny"),
    ("action.import", "action.export"),
    ("group.folder", "group.collection", "group.organization", "group.tag"),
)


def normalized(value):
    return unicodedata.normalize("NFC", value.casefold())


def check_locale(path, catalog, references):
    columns = ["id", "preferred", "variants", "avoid_in_context", "usage", "references"]
    terms = {}
    for location, row in read_rows(path, columns, optional=columns[2:]):
        key = row["id"]
        if key not in catalog or key in terms:
            raise ValueError(f"{location}: unknown or duplicate ID {key}")
        term = row["preferred"]
        source = catalog[key]
        if source["policy"] == "preserve" and key != "feature.watchtower" and term != source["english"]:
            raise ValueError(f"{location}: preserve {source['english']!r} exactly")
        if key == "brand.premium" and "Keyguard" not in term:
            raise ValueError(f"{location}: missing Keyguard brand")
        if key == "report.pwned":
            english = path.stem.split("-")[0] == "en"
            if (english and term != source["english"]) or (not english and "pwned" in term.casefold()):
                raise ValueError(f"{location}: keep the Pwned Passwords title only in English")
        terms[key] = normalized(term)
        forms = {terms[key]}
        for field in ("variants", "avoid_in_context"):
            if row[field]:
                for value in row[field].split("|"):
                    if not value or value.strip() != value or normalized(value) in forms:
                        raise ValueError(f"{location}: empty or conflicting form {value!r}")
                    forms.add(normalized(value))
        for ref in row["references"].split():
            if references.get(ref) != path.stem:
                raise ValueError(f"{location}: unknown reference for {path.stem}: {ref}")

    missing = catalog.keys() - terms.keys()
    if missing:
        raise ValueError(f"{path}: missing concepts {sorted(missing)}")
    if list(terms) != list(catalog):
        raise ValueError(f"{path}: expected catalog order")
    for group in DISTINCTIONS:
        seen = {}
        for key in group:
            if key not in terms:
                raise ValueError(f"{path}: unknown distinction ID {key}")
            if terms[key] in seen:
                raise ValueError(f"{path}: {key} collides with {seen[terms[key]]}")
            seen[terms[key]] = key


def check_source_url(location, value):
    url = urlsplit(value)
    if url.scheme != "https" or not url.hostname:
        raise ValueError(f"{location}: expected an HTTPS source")
    host = url.hostname.rstrip(".")
    if host in {"docs.github.com", "docs.gitlab.com"}:
        return
    if any(host == name or host.endswith("." + name) for name in EXCLUDED_EVIDENCE_HOSTS):
        raise ValueError(f"{location}: use public documentation outside Bitwarden and source repositories")


def check_locales(directory, catalog, resources):
    locales = {}
    for location, row in read_rows(directory / "locales.csv", ["locale", "language", "android_code"]):
        locale, code = row["locale"], row["android_code"]
        if locale in locales or code in locales.values():
            raise ValueError(f"{location}: duplicate locale or Android code")
        locales[locale] = code
    codes = {p.parent.name[len("values-"):] for p in resources.glob("values-*/strings.xml")}
    if not locales or codes != set(locales.values()):
        raise ValueError(f"Check Android locale mapping: {sorted(codes ^ set(locales.values()))}")
    paths = {p.stem: p for p in (directory / "locales").glob("*.csv")}
    if paths.keys() != locales.keys():
        raise ValueError(f"Check glossary locale files: {sorted(paths.keys() ^ locales.keys())}")

    references = {}
    for location, row in read_rows(directory / "sources.csv", ["ref", "locale", "url"]):
        if row["ref"] in references or row["locale"] not in locales:
            raise ValueError(f"{location}: duplicate reference or unknown locale")
        check_source_url(location, row["url"])
        references[row["ref"]] = row["locale"]
    for path in paths.values():
        check_locale(path, catalog, references)
    return len(locales)


if __name__ == "__main__":
    try:
        catalog = check_glossary(GLOSSARY, read_sources())
        count = check_locales(GLOSSARY.parent, catalog, SOURCES[0].parent)
    except (OSError, ValueError, csv.Error, ET.ParseError) as error:
        sys.exit(str(error))
    print(f"Checked {len(catalog)} concepts across {count} locales ({len(catalog) * count:,} entries).")
