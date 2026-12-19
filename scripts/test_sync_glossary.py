"""Exercise the glossary planner and replay writes against an in-memory Crowdin stand-in."""

import copy
import io
import json
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

from scripts import sync_glossary as sync


def empty_state(codes):
    return {
        "project": {
            "id": sync.PROJECT,
            "defaultGlossaryId": sync.GLOSSARY,
            "assignedGlossaries": [sync.GLOSSARY],
            "sourceLanguageId": "en",
            "targetLanguageIds": list(codes),
            "targetLanguages": [{"id": k, "androidCode": v} for k, v in codes.items()],
        },
        "glossary": {"id": sync.GLOSSARY, "terms": 0, "projectIds": [sync.PROJECT],
                     "languageId": "en", "isShared": False},
        "terms": [],
        "concepts": [],
    }


class GlossarySyncTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.codes, cls.desired = sync.local_catalog()

    def setUp(self):
        self.state = empty_state(self.codes)

    def plan(self):
        return sync.plan(self.state, self.codes, self.desired)

    def fake_write(self, path, method, body):
        concepts = self.state["concepts"]
        if method == "PUT":
            cid = int(path.split("/")[-1])
            self.assertEqual(path, f"{sync.PATH}/concepts/{cid}")
            concepts[cid - 1].update(body)
            return concepts[cid - 1]
        self.assertEqual((method, path), ("POST", f"{sync.PATH}/terms"))
        if "conceptId" not in body:
            self.assertEqual(body["languageId"], "en")
            concepts.append({"id": len(concepts) + 1, "glossaryId": sync.GLOSSARY})
            self.state["glossary"]["terms"] += 1
        term = {"id": len(self.state["terms"]) + 1, "glossaryId": sync.GLOSSARY,
                "conceptId": len(concepts), **body}
        self.state["terms"].append(term)
        return term

    def replay(self):
        plan = self.plan()
        with patch.object(sync, "request", self.fake_write), patch("sys.stderr", new_callable=io.StringIO):
            sync.apply_reviewed(plan, self.plan(), self.state["concepts"])

    def test_pilot(self):
        result = self.plan()
        self.assertEqual(result["summary"]["add_concepts"], 13)
        self.assertEqual(result["summary"]["add_terms"], 385)
        for change in result["additions"]:
            languages = [term["languageId"] for term in change["terms"]]
            expected = ["en"] if change["key"] == "brand.keyguard" else list(self.codes)
            self.assertCountEqual(languages, expected)
            self.assertEqual(languages[0], "en")
            self.assertEqual(change["concept"]["translatable"], change["key"] != "brand.keyguard")
        terms = self.desired["identity.ssn"][1]
        self.assertEqual(terms["en"]["type"], "acronym")
        self.assertEqual(terms["nl"]["text"], "BSN")
        self.assertEqual(terms["da"]["text"], "CPR-nummer")
        self.assertNotIn("type", terms["da"])
        self.assertIn("One-time code", self.desired["access.otp"][1]["en"]["note"])
        self.assertIn("Відправл.", self.desired["sharing.send"][1]["uk"]["description"])
        self.assertEqual(self.desired["feature.watchtower"][1]["uk"]["text"], "Вартова вежа")

    def test_dry_run_does_not_write(self):
        with patch.object(sync, "snapshot", return_value=self.state), \
                patch.object(sync, "request") as request, \
                patch("sys.argv", ["sync_glossary.py"]), patch("sys.stdout", new_callable=io.StringIO):
            self.assertEqual(sync.main(), 0)
            request.assert_not_called()

    def test_offline_requires_no_connection(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "snapshot.json"
            path.write_text(json.dumps(self.state), encoding="utf-8")
            output = Path(tmp) / "plan.json"
            argv = ["sync_glossary.py", "--snapshot", str(path), "--output", str(output)]
            with patch("sys.argv", argv), patch.object(sync, "request") as request, patch("sys.stdout", new_callable=io.StringIO):
                self.assertEqual(sync.main(), 0)
                request.assert_not_called()
            self.assertEqual(json.loads(output.read_text(encoding="utf-8")), self.plan())

    def test_replay_preserves_homonyms_and_needs_no_second_write(self):
        self.replay()
        result = self.plan()
        self.assertEqual(result["additions"], [])
        self.assertEqual(result["conflicts"], [])
        self.assertEqual(result["summary"]["unchanged_terms"], 385)
        self.assertEqual(len(set(result["matched"].values())), 13)
        self.assertEqual(sum(t["text"] == "Account" and t["languageId"] == "en"
                             for t in self.state["terms"]), 3)
        with patch.object(sync, "request") as request:
            sync.apply_reviewed(result, self.plan(), self.state["concepts"])
            request.assert_not_called()

    def test_full_catalog_after_pilot(self):
        self.replay()
        self.codes, self.desired = sync.local_catalog(full=True)
        remaining = self.plan()
        self.assertEqual(remaining["conflicts"], [])
        self.assertEqual(remaining["summary"]["add_concepts"], len(self.desired) - len(sync.PILOT))
        self.assertEqual(remaining["summary"]["unchanged_terms"], 385)
        self.replay()
        result = self.plan()
        self.assertEqual(result["conflicts"], [])
        self.assertEqual(result["additions"], [])
        total = sum(len(terms) for _, terms in self.desired.values())
        self.assertEqual(result["summary"]["unchanged_terms"], total)

    def test_reused_remote_id_stops_before_replacing_metadata(self):
        self.state["concepts"].append({"id": 12, "glossaryId": sync.GLOSSARY})
        self.state["glossary"]["terms"] = 1
        current = self.plan()
        with patch.object(sync, "request", return_value={"conceptId": 12}) as request:
            with self.assertRaisesRegex(ValueError, "Unexpected concept ID"):
                sync.apply_reviewed(current, current, self.state["concepts"])
            request.assert_called_once()
            self.assertEqual(request.call_args.args[1], "POST")

    def test_resume_missing_language_only(self):
        self.replay()
        self.assertEqual(self.state["glossary"]["terms"], 13)
        self.assertEqual(len(self.state["terms"]), 385)
        lost = self.state["terms"].pop()
        change, = self.plan()["additions"]
        self.assertEqual(change["conceptId"], lost["conceptId"])
        self.assertEqual([t["languageId"] for t in change["terms"]], [lost["languageId"]])
        self.replay()
        self.assertEqual(self.plan()["additions"], [])

    def test_drift_is_a_conflict_and_stale_plans_are_rejected(self):
        original = self.plan()
        self.replay()
        with patch.object(sync, "request") as request:
            with self.assertRaises(ValueError):
                sync.apply_reviewed(original, self.plan(), self.state["concepts"])
            request.assert_not_called()
        self.state["terms"][1]["text"] = "Translator edit"
        self.state["concepts"][1]["definition"] = "Revised meaning"
        result = self.plan()
        self.assertEqual(len(result["conflicts"]), 2)
        with patch.object(sync, "request") as request:
            for plan in (original, result):
                with self.assertRaises(ValueError):
                    sync.apply_reviewed(plan, result, self.state["concepts"])
            request.assert_not_called()

    def test_interruption_before_tagging_cannot_duplicate_a_source(self):
        self.fake_write(sync.PATH + "/terms", "POST", {"text": "account", "languageId": "en"})
        self.assertEqual(len(self.plan()["conflicts"]), 3)

    def test_duplicate_bindings_and_ambiguous_preferences(self):
        self.replay()
        self.state["concepts"].append({**self.state["concepts"][0], "id": 999})
        self.state["glossary"]["terms"] += 1
        self.state["terms"].append({**self.state["terms"][-1], "id": 999})
        self.assertEqual(len(self.plan()["conflicts"]), 2)

    def test_wrong_glossary_incomplete_snapshot_and_language_mismatch(self):
        for field, value in [
            ("glossary", {"isShared": True}), ("glossary", {"terms": 1}),
            ("project", {"defaultGlossaryId": 1}), ("project", {"targetLanguages": []}),
        ]:
            with self.subTest(value=value), self.assertRaises(ValueError):
                state = copy.deepcopy(self.state)
                state[field].update(value)
                sync.plan(state, self.codes, self.desired)

    def test_multiple_pages(self):
        rows = [{"data": {"id": i}} for i in range(101)]
        with patch.object(sync, "request", side_effect=[rows[:100], rows[100:]]) as request:
            self.assertEqual(len(sync.list_all("terms")), 101)
            self.assertIn("offset=100", request.call_args.args[0])


if __name__ == "__main__":
    unittest.main()
