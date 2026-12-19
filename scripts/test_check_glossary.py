"""Regression tests for the local terminology catalog."""

import csv
import tempfile
import unittest
from pathlib import Path

from scripts.check_glossary import (
    GLOSSARY,
    SOURCES,
    check_glossary,
    check_locale,
    check_locales,
    check_source_url,
    read_sources,
)


class GlossaryTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.root = GLOSSARY.parent
        cls.catalog = check_glossary(GLOSSARY, read_sources())
        with (cls.root / "sources.csv").open(encoding="utf-8") as stream:
            cls.refs = {r["ref"]: r["locale"] for r in csv.DictReader(stream)}

    def test_all_locales(self):
        check_locales(self.root, self.catalog, SOURCES[0].parent)

    def test_evidence_sources(self):
        for host in ("github.com", "RAW.githubusercontent.com", "android.googlesource.com",
                     "gitlab.com", "bitwarden.com", "help.bitwarden.com"):
            with self.subTest(host=host), self.assertRaisesRegex(ValueError, "public documentation"):
                check_source_url("test", f"https://{host}/example")
        for host in ("docs.github.com", "support.apple.com", "support.google.com"):
            check_source_url("test", f"https://{host}/example")

    def test_invalid_locale_edits(self):
        with (self.root / "locales/nl.csv").open(encoding="utf-8", newline="") as stream:
            rows = {r["id"]: r for r in csv.DictReader(stream)}
        cases = [
            ("item.login", None, "missing concepts"),
            ("item.login", {"id": "item.unknown"}, "unknown or duplicate"),
            ("access.passkey", {"preferred": ""}, "missing preferred"),
            ("access.passkey", {"references": "missing"}, "unknown reference"),
            ("access.passkey", {"references": next(k for k, v in self.refs.items() if v == "fr")},
             "unknown reference"),
            ("access.passkey", {"variants": "Een|een"}, "conflicting form"),
            ("access.passkey", {"variants": "Een", "avoid_in_context": "een"}, "conflicting form"),
            ("access.lock", {"preferred": rows["access.sign_out"]["preferred"]}, "collides"),
            ("brand.keyguard", {"preferred": "KEYGUARD"}, "preserve"),
            ("report.pwned", {"preferred": "Pwned wachtwoorden"}, "only in English"),
        ]
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "nl.csv"
            for key, edit, error in cases:
                with self.subTest(key=key, edit=edit):
                    modified = rows.copy()
                    if edit is None:
                        del modified[key]
                    else:
                        modified[key] = {**rows[key], **edit}
                    with path.open("w", encoding="utf-8", newline="") as stream:
                        writer = csv.DictWriter(stream, fieldnames=list(rows[key]))
                        writer.writeheader()
                        writer.writerows(modified.values())
                    with self.assertRaisesRegex(ValueError, error):
                        check_locale(path, self.catalog, self.refs)


if __name__ == "__main__":
    unittest.main()
