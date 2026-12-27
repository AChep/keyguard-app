"""Tests for the parts of the autofill-sites harness that need no device.

Run from integration/autofillSites: python3 -m unittest discover -s tests
"""

from __future__ import annotations

from pathlib import Path
import tempfile
import unittest
from urllib.parse import urlsplit
import xml.etree.ElementTree as ET

from harness import evidence, fixtures, keyboard, keyguard, runner, ui
from harness.page import PageFields, ScreenMapping, field_on_screen, in_top_document, page_origin
from harness.sites import Site, load_sites, seed_entries, totp


VIEWPORT = {"dpr": 2.0, "scale": 1.0, "offsetLeft": 0.0, "offsetTop": 0.0, "width": 400.0, "height": 700.0}


def field(type="text", id=None, name=None, autocomplete=None, value="", visible=True, frame="top", rect=(0, 0, 100, 20)):
    return {
        "frame": frame, "type": type, "id": id, "name": name, "autocomplete": autocomplete,
        "value": value, "visible": visible, "focused": False, "rect": list(rect),
    }


def page(*fields: dict) -> PageFields:
    return PageFields(url="https://example.test/login", fields=list(fields), cross_origin_frames=[], viewport=VIEWPORT)


SITE = Site(id="example", name="Example", url="https://example.test/login", vault_urls=("https://example.test",), flow="single")


class UiTest(unittest.TestCase):
    XML = """<?xml version='1.0' encoding='UTF-8' standalone='yes' ?>
<hierarchy rotation="0">
  <node class="android.widget.FrameLayout" package="app" content-desc="Web View" bounds="[0,136][1080,2400]" clickable="false" focusable="true">
    <node class="android.widget.EditText" package="app" resource-id="wpName1" text="" bounds="[42,724][1036,805]" clickable="true" focusable="true" focused="true" />
    <node class="android.view.View" package="app" resource-id="nav:main" bounds="[0,0][10,10]" />
    <node class="android.view.View" package="app" text="gone" bounds="[0,0][0,0]" />
  </node>
</hierarchy>"""

    def test_parse_keeps_actionable_nodes_and_drops_empty_bounds(self):
        nodes = ui.parse(ET.fromstring(self.XML))
        self.assertEqual([n.cls for n in nodes], ["FrameLayout", "EditText"])
        self.assertEqual(nodes[1].center, (539, 764))
        self.assertIn("focused", nodes[1].flags)

    def test_parse_everything_keeps_screen_tags(self):
        nodes = ui.parse(ET.fromstring(self.XML), everything=True)
        self.assertIn("nav:main", [n.res_id for n in nodes])

    def test_render_numbers_nodes(self):
        text = ui.render(ui.parse(ET.fromstring(self.XML)))
        self.assertIn("[1] EditText #wpName1 (click, focus, focused) @539,764", text)

    def test_content_bounds_is_the_web_view(self):
        self.assertEqual(ui.content_bounds(ui.parse(ET.fromstring(self.XML))), (0, 136, 1080, 2400))

    def test_save_and_load_round_trip(self):
        nodes = ui.parse(ET.fromstring(self.XML))
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "nodes.json"
            ui.save(nodes, path)
            self.assertEqual(ui.load(path), nodes)


class PickFieldTest(unittest.TestCase):
    def test_prefers_autocomplete_username(self):
        fields = page(field(name="q"), field(autocomplete="username"), field(type="password"))
        self.assertEqual(runner.pick_username_field(fields), 1)

    def test_falls_back_to_name_hints(self):
        fields = page(field(name="q"), field(id="login_field"), field(type="password"))
        self.assertEqual(runner.pick_username_field(fields), 1)

    def test_falls_back_to_the_text_field_before_the_password(self):
        fields = page(field(name="a"), field(name="b"), field(type="password"), field(name="c"))
        self.assertEqual(runner.pick_username_field(fields), 1)

    def test_password_only_form(self):
        self.assertEqual(runner.pick_username_field(page(field(type="password"))), 0)

    def test_ignores_hidden_fields_and_other_frames(self):
        fields = page(
            field(autocomplete="username", visible=False),
            field(autocomplete="username", frame="frame0"),
        )
        self.assertIsNone(runner.pick_username_field(fields))

    def test_shadow_root_fields_count_as_top_document(self):
        self.assertTrue(in_top_document(field(frame="top>shadow")))
        self.assertFalse(in_top_document(field(frame="frame0>shadow")))
        self.assertEqual(runner.pick_username_field(page(field(autocomplete="username", frame="top>shadow"))), 0)


class JudgeTest(unittest.TestCase):
    def test_pass(self):
        fields = page(field(value=SITE.username), field(type="password", value=SITE.password))
        self.assertEqual(runner.judge(SITE, fields, 0), ("PASS", ""))

    def test_partial(self):
        fields = page(field(value=SITE.username), field(type="password"))
        self.assertEqual(runner.judge(SITE, fields, 0)[0], "PARTIAL")

    def test_username_first_needs_no_password(self):
        site = Site(**{**SITE.__dict__, "flow": "username-first"})
        self.assertEqual(runner.judge(site, page(field(value=site.username)), 0)[0], "PASS")

    def test_password_in_hidden_field(self):
        fields = page(field(value=SITE.username), field(type="password", id="hint", value=SITE.password, visible=False))
        verdict, detail = runner.judge(SITE, fields, 0)
        self.assertEqual(verdict, "WRONG_FIELD")
        self.assertIn("password in hidden field [1] hint", detail)

    def test_hidden_twins_the_page_filled_are_not_keyguards(self):
        fields = page(
            field(value=SITE.username), field(type="password", value=SITE.password),
            field(value=SITE.username, visible=False), field(type="password", value=SITE.password, visible=False),
        )
        verdict, detail = runner.judge(SITE, fields, 0, filled=2)
        self.assertEqual(verdict, "PASS")
        self.assertIn("the page copied the values", detail)

    def test_username_cut_by_the_field_still_passes(self):
        fields = page(field(value=SITE.username[:12]), field(type="password", value=SITE.password))
        verdict, detail = runner.judge(SITE, fields, 0, filled=2)
        self.assertEqual(verdict, "PASS")
        self.assertIn("cut the username to 12 characters", detail)

    def test_covered_password_field_is_not_required(self):
        fields = page(field(value=SITE.username), {**field(type="password"), "covered": True})
        self.assertEqual(runner.judge(SITE, fields, 0, filled=1), ("PASS", ""))

    def test_hidden_field_keyguard_filled(self):
        fields = page(field(value=SITE.username), field(type="password", value=SITE.password, visible=False))
        self.assertEqual(runner.judge(SITE, fields, 0, filled=2)[0], "WRONG_FIELD")

    def test_wrong_entry(self):
        fields = page(field(value="kg-other@example.test"), field(type="password"))
        self.assertEqual(runner.judge(SITE, fields, 0), ("WRONG_ENTRY", "filled the login of other"))

    def test_not_filled(self):
        self.assertEqual(runner.judge(SITE, page(field(), field(type="password")), 0)[0], "NOT_FILLED")


class NegativeTest(unittest.TestCase):
    def test_no_suggestion_passes(self):
        self.assertEqual(runner.judge_negative([]), ("PASS", "no suggestion"))

    def test_any_suggestion_is_a_false_positive(self):
        verdict, detail = runner.judge_negative([{"response": "select", "fields": ["USERNAME"]}])
        self.assertEqual(verdict, "FALSE_POSITIVE")
        self.assertIn("select", detail)

    def test_pick_target_uses_the_named_field(self):
        site = Site(**{**SITE.__dict__, "flow": "negative", "field": "q"})
        fields = page(field(autocomplete="username"), field(type="search", name="q"))
        self.assertEqual(runner.pick_target(site, fields), 1)

    def test_negative_sites_get_no_vault_entry(self):
        site = Site(**{**SITE.__dict__, "flow": "negative", "field": "q"})
        self.assertEqual(seed_entries([SITE, site]), seed_entries([SITE]))


class BlockedTest(unittest.TestCase):
    def test_signs(self):
        for text in ("Just a moment...", "Please verify you are a human", "Access Denied", "Press & Hold", "Address Not Found", "This site can’t be reached"):
            self.assertIsNotNone(runner.BLOCKED_SIGNS.search(text), text)
        self.assertIsNone(runner.BLOCKED_SIGNS.search("Sign in to your account"))


class ScreenMappingTest(unittest.TestCase):
    def test_field_point_uses_the_calibrated_origin(self):
        mapping = ScreenMapping(origin_x=0, origin_y=291, factor=2.625)
        fields = PageFields(
            url="", cross_origin_frames=[],
            viewport={"dpr": 2.625, "scale": 1.0, "offsetLeft": 0.0, "offsetTop": 0.0},
            fields=[field(rect=(32, 375, 347, 40))],
        )
        left, top, width, height = fields.fields[0]["rect"]
        self.assertEqual(mapping.point(left + width / 2, top + height / 2, fields.viewport), (539, 1328))


class PageOriginTest(unittest.TestCase):
    def node(self, cls="View", desc="", res_id="", bounds=(0, 0, 10, 10)):
        return ui.UiNode(index=0, cls=cls, text="", desc=desc, res_id=res_id, package="b", bounds=bounds, flags=())

    def test_page_root_wins(self):
        nodes = [
            self.node(cls="FrameLayout", desc="Web View", bounds=(0, 136, 1080, 2400)),
            self.node(cls="WebView", bounds=(0, 291, 1080, 2331)),
        ]
        self.assertEqual(page_origin(nodes, ":id/control_container"), (0, 291))

    def test_below_the_top_bar_without_a_page_root(self):
        nodes = [
            self.node(cls="FrameLayout", desc="Web View", bounds=(0, 136, 1080, 2400)),
            self.node(res_id="com.brave.browser:id/control_container", bounds=(0, 136, 1080, 291)),
        ]
        self.assertEqual(page_origin(nodes, ":id/control_container"), (0, 291))

    def test_unknown_without_a_top_bar(self):
        nodes = [self.node(cls="FrameLayout", desc="Web View", bounds=(0, 136, 1080, 2400))]
        self.assertIsNone(page_origin(nodes, None))

    def test_field_on_screen(self):
        fields = page(field(rect=(10, 680, 100, 20)), field(rect=(10, 690, 100, 40)))
        self.assertTrue(field_on_screen(fields, 0))
        self.assertFalse(field_on_screen(fields, 1))


class KeyboardTest(unittest.TestCase):
    def test_ime_frame(self):
        dump = "        InsetsSource id=3 type=ime frame=[0,1517][1080,2400] visibleFrame=[0,1517][1080,2400] visible=true flags="
        match = runner.IME_FRAME.search(dump)
        self.assertEqual(match.groups(), ("0", "1517", "1080", "2400"))

    def test_hidden_keyboard_does_not_match(self):
        dump = "InsetsSource id=3 type=ime frame=[0,1517][1080,2400] visibleFrame=[0,0][0,0] visible=false"
        self.assertIsNone(runner.IME_FRAME.search(dump))


class SitesTest(unittest.TestCase):
    def test_bundled_list_loads(self):
        sites = load_sites(Path(__file__).resolve().parents[1] / "sites.toml")
        self.assertTrue(sites)
        self.assertEqual(len({s.password for s in sites}), len(sites))

    def test_vault_urls_default_to_the_origin(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "sites.toml"
            path.write_text('[[site]]\nid = "a"\nname = "A"\nurl = "https://login.a.test/x?y"\n')
            (site,) = load_sites(path)
        self.assertEqual(site.vault_urls, ("https://login.a.test",))
        self.assertEqual(seed_entries([site])[0]["urls"], ["https://login.a.test"])

    def test_rejects_duplicates_and_unknown_flows(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "sites.toml"
            path.write_text('[[site]]\nid = "a"\nname = "A"\nurl = "https://a.test"\n' * 2)
            with self.assertRaises(ValueError):
                load_sites(path)
            path.write_text('[[site]]\nid = "a"\nname = "A"\nurl = "https://a.test"\nflow = "other"\n')
            with self.assertRaises(ValueError):
                load_sites(path)


class ModesTest(unittest.TestCase):
    def load(self, extra: str) -> list[Site]:
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "sites.toml"
            path.write_text(f'[[site]]\nid = "a"\nname = "A"\nurl = "https://a.test"\n{extra}\n')
            return load_sites(path)

    def test_sites_run_in_both_modes_by_default(self):
        (site,) = self.load("")
        self.assertTrue(site.runs_in("autofill"))
        self.assertTrue(site.runs_in("keyboard"))

    def test_keyboard_runs_skip_negative_cases(self):
        (site,) = self.load('flow = "negative"\nfield = "q"')
        self.assertTrue(site.runs_in("autofill"))
        self.assertFalse(site.runs_in("keyboard"))

    def test_a_site_can_be_keyboard_only(self):
        (site,) = self.load('modes = ["keyboard"]')
        self.assertFalse(site.runs_in("autofill"))
        self.assertTrue(site.runs_in("keyboard"))

    def test_rejects_unknown_modes(self):
        with self.assertRaises(ValueError):
            self.load('modes = ["other"]')
        with self.assertRaises(ValueError):
            self.load("modes = []")

    def test_a_code_case_names_its_field_and_gets_codes(self):
        with self.assertRaises(ValueError):
            self.load('flow = "code"')
        (site,) = self.load('flow = "code"\nfield = "digit-1"')
        (entry,) = seed_entries([site])
        self.assertEqual(entry["otp"], f"otpauth://totp/kg-a%40example.test?secret={site.otp_secret}")
        (login,) = seed_entries(self.load(""))
        self.assertNotIn("otp", login)


class TotpTest(unittest.TestCase):
    # RFC 6238, appendix B: the SHA-1 secret "12345678901234567890", last six digits.
    SECRET = "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ"

    def test_rfc_6238_codes(self):
        self.assertEqual(totp(self.SECRET, 59), "287082")
        self.assertEqual(totp(self.SECRET, 1111111109), "081804")
        self.assertEqual(totp(self.SECRET, 1234567890), "005924")

    def test_site_secrets_are_fixed_base32(self):
        site = Site(id="a", name="A", url="https://a.test", vault_urls=(), flow="code", field="d")
        self.assertEqual(site.otp_secret, Site(id="a", name="B", url="x", vault_urls=(), flow="code").otp_secret)
        self.assertRegex(site.otp_secret, r"^[A-Z2-7]{16}$")


class KeyboardPanelTest(unittest.TestCase):
    # A trimmed `uiautomator dump --windows`: the page's window, then the keyboard's.
    DUMP = """<?xml version='1.0' encoding='UTF-8' standalone='yes' ?><displays><display id="0">
    <window index="0" type="TYPE_APPLICATION"><hierarchy>
      <node resource-id="kb:look-alike" text="" bounds="[0,0][0,0]" selected="false" />
      <node resource-id="username" text="" bounds="[0,100][1080,200]" selected="false" />
    </hierarchy></window>
    <window index="1" type="TYPE_INPUT_METHOD"><hierarchy>
      <node resource-id="kb:state:items" text="" bounds="[0,1500][1080,2400]" selected="false">
        <node resource-id="kb:search" text="" content-desc="Search" bounds="[900,1510][1000,1600]" selected="false" />
        <node resource-id="kb:item:0" text="" bounds="[20,1620][500,1700]" selected="false" checked="true">
          <node text="Local login" bounds="[100,1630][400,1660]" selected="false" />
          <node text="kg-local-login@example.test" bounds="[100,1660][400,1690]" selected="false" />
        </node>
        <node resource-id="kb:item:1" text="" bounds="[520,1620][1000,1700]" selected="false">
          <node text="Local one-time code" bounds="[600,1630][900,1660]" selected="false" />
          <node text="kg-local-otp@example.test" bounds="[600,1660][900,1690]" selected="false" />
        </node>
        <node resource-id="kb:fill:username" text="Username" bounds="[20,1720][540,1800]" selected="false" />
      </node>
    </hierarchy></window>
    </display></displays>"""

    def panel(self) -> keyboard.Panel:
        return keyboard.parse_panel(ET.fromstring(self.DUMP.strip()))

    def test_reads_the_state_and_the_keys(self):
        panel = self.panel()
        self.assertEqual(panel.state, "items")
        self.assertIn("kb:fill:username", panel.nodes)
        self.assertNotIn("kb:look-alike", panel.nodes)
        self.assertEqual(panel.nodes["kb:fill:username"].center, (280, 1760))

    def test_finds_the_item_by_its_username(self):
        panel = self.panel()
        self.assertEqual([n.tag for n in panel.items], ["kb:item:0", "kb:item:1"])
        item = panel.item_for("kg-local-otp@example.test")
        self.assertEqual(item.tag, "kb:item:1")
        self.assertFalse(item.selected)
        self.assertTrue(panel.item_for("kg-local-login@example.test").selected)
        self.assertIsNone(panel.item_for("kg-other@example.test"))

    def test_no_panel_without_a_state(self):
        dump = '<displays><display id="0"><window><hierarchy><node resource-id="kb:search" bounds="[0,0][10,10]" /></hierarchy></window></display></displays>'
        self.assertIsNone(keyboard.parse_panel(ET.fromstring(dump)))

    def test_panel_verdicts(self):
        def verdict(state):
            return runner.panel_verdict(keyboard.Panel(state=state, nodes={}))

        self.assertEqual(runner.panel_verdict(None)[0], "NO_KEYBOARD")
        self.assertIsNone(verdict("items"))
        self.assertEqual(verdict("site-unknown")[0], "SITE_UNKNOWN")
        self.assertEqual(verdict("empty")[0], "NO_MATCH")
        self.assertEqual(verdict("locked")[0], "HARNESS_ERROR")
        self.assertEqual(verdict("blocked")[0], "HARNESS_ERROR")
        self.assertEqual(verdict("something-new")[0], "HARNESS_ERROR")
        for state in ("site-unknown", "empty", "loading", "switch-away", "locked"):
            self.assertIn(verdict(state)[0], runner.VERDICTS)


class CodeJudgeTest(unittest.TestCase):
    SITE = Site(id="local-otp", name="OTP", url="http://x", vault_urls=(), flow="code", field="digit-1")
    AT = 1_800_000_015.0

    def boxes(self, values) -> PageFields:
        return page(*(field(id=f"digit-{i + 1}", value=v) for i, v in enumerate(values)))

    def test_pass_on_the_current_or_an_earlier_code(self):
        code = totp(self.SITE.otp_secret, self.AT)
        self.assertEqual(runner.judge_code(self.SITE, self.boxes(code), self.AT), ("PASS", ""))
        self.assertEqual(runner.judge_code(self.SITE, self.boxes(code), self.AT + 30)[0], "PASS")
        self.assertEqual(runner.judge_code(self.SITE, self.boxes(code), self.AT + 120)[0], "WRONG_FIELD")

    def test_partial_when_the_digits_stop_early(self):
        code = totp(self.SITE.otp_secret, self.AT)
        values = list(code[:4]) + ["", ""]
        self.assertEqual(runner.judge_code(self.SITE, self.boxes(values), self.AT), ("PARTIAL", "4 of 6 digits"))

    def test_a_digit_typed_twice_is_a_wrong_field(self):
        code = totp(self.SITE.otp_secret, self.AT)
        values = [code[0], code[0]] + list(code[1:5])
        self.assertEqual(runner.judge_code(self.SITE, self.boxes(values), self.AT)[0], "WRONG_FIELD")
        values = [code[:2]] + list(code[2:]) + [""]
        self.assertEqual(runner.judge_code(self.SITE, self.boxes(values), self.AT)[0], "WRONG_FIELD")

    def test_not_filled(self):
        self.assertEqual(runner.judge_code(self.SITE, self.boxes([""] * 6), self.AT), ("NOT_FILLED", ""))


class StepsTest(unittest.TestCase):
    def load(self, steps: str) -> list[Site]:
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "sites.toml"
            path.write_text(f'[[site]]\nid = "a"\nname = "A"\nurl = "https://a.test"\nsteps = {steps}\n')
            return load_sites(path)

    def test_steps_load_in_order(self):
        (site,) = self.load('[{ tap_text = "Log in" }, { wait = 2 }]')
        self.assertEqual(site.steps, ({"tap_text": "Log in"}, {"wait": 2}))

    def test_unknown_step_is_rejected(self):
        with self.assertRaises(ValueError):
            self.load('[{ click = "x" }]')


class EvidenceTest(unittest.TestCase):
    LOG = (
        "  1795940770.499   678   678 D AutofillInlineSuggestionsRequestSession: onCreateInlineSuggestionsRequestLocked called: x\n"
        "  1795940770.522   678  1974 V AutofillSession: maybeRequestFillLocked(): sending fill request\n"
        "  1795940770.655   678   678 V AutofillSession: processResponseLocked(): mCurrentViewId=x\n"
        "  1795940770.659   678   678 D AutofillInlineSuggestionsRequestSession: Send inline response: 2\n"
        "  1795940770.928   678   703 D AutofillSession: onShown(): 2, 1\n"
        "  1795940770.930   678   703 V Unrelated: line\n"
    )

    def test_timeline_counts_from_the_fill_request(self):
        self.assertEqual(
            evidence.timeline(self.LOG),
            [(-23, "inline_request_asked"), (0, "fill_request"), (133, "fill_response"),
             (137, "inline_response=2"), (406, "shown=2")],
        )

    def test_summary_drops_what_came_before(self):
        self.assertEqual(
            evidence.summary(self.LOG),
            "fill_request@0 fill_response@133 inline_response=2@137 shown=2@406",
        )


class FixturesTest(unittest.TestCase):
    def test_needs_fixtures_only_for_local_pages(self):
        self.assertTrue(fixtures.needs_fixtures(["https://a.test/", f"{fixtures.FIXTURE_ORIGIN}/login.html"]))
        self.assertFalse(fixtures.needs_fixtures(["https://a.test/", "http://127.0.0.1:9999/login.html"]))

    def test_the_local_pages_exist(self):
        sites = load_sites(Path(__file__).resolve().parents[1] / "sites.toml")
        names = [urlsplit(s.url).path.lstrip("/") for s in sites if fixtures.needs_fixtures([s.url])]
        self.assertTrue(names)
        for name in names:
            with self.subTest(name=name):
                self.assertTrue((fixtures.FIXTURES_DIR / name).is_file())


class ProbeTest(unittest.TestCase):
    def test_reads_json_lines_only(self):
        class FakeDevice:
            def shell(self, command: str) -> str:
                return '--------- beginning of main\n{"v": 1, "outcome": "response"}\nnot json {\n'

        self.assertEqual(keyguard.probe_lines(FakeDevice()), [{"v": 1, "outcome": "response"}])


if __name__ == "__main__":
    unittest.main()
