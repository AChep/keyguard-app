import unittest

from scripts.audit_glossary import audit


class GlossaryAuditTest(unittest.TestCase):
    def test_item_session_and_username(self):
        rows = [
            dict(key="cipher_type_login", english="Login", current="Логін", proposal="Вхід"),
            dict(key="credential_login_create_header", english="Create a login"),
            dict(key="autofill_no_matching_logins", english="No matching logins"),
            dict(key="addaccount_sign_in_button", english="Sign in"),
            dict(key="pref_item_launch_at_login_title", english="Launch Keyguard at login"),
            dict(key="username", english="Username"),
        ]
        results = list(audit(dict(r, locale="uk") for r in rows))
        self.assertEqual([r["concept"] for r in results], [
            "item.login", "item.login", "item.login", "access.sign_in",
            "system.os_login", "generator.username",
        ])
        item = results[0]
        self.assertEqual(item["label_only"], ["system.os_login"])
        self.assertEqual(item["guidance"]["item.login"]["preferred"], "Логін")
        self.assertIn("proposal wording", " ".join(item["checks"]))
        self.assertNotIn("current wording", " ".join(item["checks"]))

    def test_resource_decides_the_sense(self):
        cases = [
            ("archive", "Archive", "state.archive"),
            ("ciphers_action_archive_title", "Archive", "action.archive"),
            ("trash", "Trash", "state.trash"),
            ("ciphers_action_trash_title", "Trash", "action.trash"),
            ("identity_title", "Title", "identity.title"),
            ("sortby_title_title", "Title", "item.title"),
            ("home_send_label", "Send", "sharing.send"),
            ("send", "Send", None),
            ("duplicate", "Duplicate", None),
            ("vault_view_text_phone_action", "Text", None),
        ]
        rows = [dict(key=k, english=e, locale="hu") for k, e, _ in cases]
        rows[-2]["concept"] = "state.duplicate"
        results = list(audit(rows))
        for result, (key, _, expected) in zip(results, cases):
            self.assertEqual(result["concept"], expected, key)
        self.assertEqual(results[-3]["examples"], ["action.send", "sharing.send"])
        self.assertEqual(results[-2]["label_only"], ["state.duplicate"])
        self.assertFalse(results[-2]["guidance"])
        self.assertIn("creates a copy", " ".join(results[-2]["checks"]))
        self.assertIn("SMS", " ".join(results[-1]["checks"]))

    def test_unknown_locale(self):
        with self.assertRaisesRegex(ValueError, "Unknown locale"):
            list(audit([dict(locale="unknown", key="archive", english="Archive")]))
