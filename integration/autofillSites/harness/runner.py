"""Runs cases without an agent: one site in one browser, from opening the page to the verdict.

A case that cannot reach a login form ends as NO_FORM; an agent takes those over.
"""

from __future__ import annotations

from dataclasses import asdict, dataclass, field
from datetime import datetime
import json
from pathlib import Path
import re
import time

from . import keyboard
from . import keyguard
from . import page as page_module
from . import ui
from .cdp import CdpError
from .device import AdbError, Device
from .page import PageError, PageFields
from .rdp import RdpError
from .sites import TOTP_STEP_SECONDS, Site, totp


# Verdicts, best first. BLOCKED and the HARNESS_ ones never count against Keyguard.
VERDICTS = {
    "PASS": "the right values landed in the right fields",
    "PARTIAL": "only some of the fields were filled",
    "NOT_FILLED": "a suggestion was offered, but picking it filled nothing",
    "WRONG_FIELD": "values landed in fields they do not belong to",
    "WRONG_ENTRY": "another site's login was filled",
    "FALSE_POSITIVE": "Keyguard offered a suggestion for a field that is not a login",
    "SITE_UNKNOWN": "Keyguard's keyboard could not tell the page's website",
    "NO_MATCH": "Keyguard saw the form but matched no vault entry",
    "NO_DATASET": "Keyguard got the request but offered nothing",
    "NO_REQUEST": "Keyguard never got a fill request",
    "NO_SUGGESTION_UI": "Keyguard answered, but no suggestion appeared on screen",
    "NO_KEYBOARD": "Keyguard's keyboard did not show its panel",
    "NO_FORM": "no login form on screen; an agent must navigate",
    "BLOCKED": "the site refused the visit (captcha, bot wall, down)",
    "HARNESS_ERROR": "the harness itself failed",
}

PAGE_TIMEOUT_SECONDS = 25
STEP_TIMEOUT_SECONDS = 10
STEP_SETTLE_SECONDS = 2.0
OVERLAY_DISMISS_LIMIT = 2
# Seconds after the tap on the field at which evidence runs take screenshots: shows
# whether a missing suggestion comes late or never.
EVIDENCE_SCREENSHOTS_AT = (0.5, 1.0, 2.0, 3.0)
# Shorter prefixes of the username could be typed, not filled.
MIN_CUT_USERNAME = 8
# Seconds to wait for the suggestion after a tap on the field, and for the fill after
# a tap on the suggestion. A busy machine needs more: `run --settle`.
SETTLE_SECONDS = 3.0
# The first inline suggestion in Gboard's strip, relative to the keyboard's frame:
# a fraction of its width, pixels below its top. Measured on the snapshot's Gboard.
INLINE_CHIP_X_FRACTION = 0.40
INLINE_CHIP_Y_OFFSET = 58
IME_FRAME = re.compile(r"InsetsSource id=\d+ type=ime frame=\[(\d+),(\d+)\]\[(\d+),(\d+)\].*visible=true")
FAKE_USERNAME = re.compile(r"kg-([\w-]+)@example\.test")
USERNAME_HINT = re.compile(r"user|email|e-mail|login|account|identifier|ident|phone|mail", re.IGNORECASE)
TEXT_TYPES = {"text", "email", "tel", ""}
# Signs of a page that refuses automated visits, or of a browser error page for a site
# this network cannot reach. Checked only when no form shows up.
BLOCKED_SIGNS = re.compile(
    r"captcha|verify (that )?you are (a )?human|are you a robot|not a robot|unusual traffic"
    r"|access denied|checking your browser|just a moment|press (&|and) hold|human verification"
    r"|request (was |has been )?blocked|security check|verify yourself"
    r"|address not found|server not found|can.t be reached|err_name_not_resolved|err_connection"
    r"|dns_probe|unable to connect",
    re.IGNORECASE,
)
PAGE_TEXT_LIMIT = 400
# Seconds to wait for the keyboard's panel to show a state, and to change it after a tap.
PANEL_SECONDS = 10
# A code typed digit by digit is read again after this many settles while its last box
# is still empty.
CODE_SETTLES = 3
# Codes this many steps back still count: the keyboard generated the code before the
# harness read the boxes.
CODE_STEPS_BACK = 2


@dataclass
class CaseResult:
    site: str
    browser: str
    verdict: str
    detail: str
    repeat: int = 0
    # Whether Keyguard's suggestion showed on the first focus: `shown`, `missed`, or
    # None when no suggestion was offered or the keyboard did not open.
    first_focus: str | None = None
    url: str | None = None
    page_text: str | None = None
    target_field: int | None = None
    # Sheets over the page that the case dismissed, by their text.
    overlays: list[str] = field(default_factory=list)
    probe: list[dict] = field(default_factory=list)
    fields_before: list[dict] = field(default_factory=list)
    fields_after: list[dict] = field(default_factory=list)
    seconds: float = 0.0


def run_case(
    device: Device,
    browser,
    site: Site,
    browsers: dict,
    out_dir: Path,
    repeat: int = 0,
    evidence: bool = False,
    settle: float = SETTLE_SECONDS,
    keyboard_app: str | None = None,
) -> CaseResult:
    """Runs one case. With `evidence`, also keeps the system's autofill log, its state
    right after the tap, and screenshots at set times after it. With `keyboard_app`,
    the keyboard of that app fills the form instead of the autofill suggestion."""
    started = time.monotonic()
    out_dir.mkdir(parents=True, exist_ok=True)
    result = CaseResult(site=site.id, browser=browser.id, verdict="HARNESS_ERROR", detail="", repeat=repeat)
    try:
        _run(device, browser, site, browsers, out_dir, result, evidence, settle, keyboard_app)
    except (AdbError, CdpError, RdpError, PageError, keyguard.KeyguardError) as e:
        result.verdict = "HARNESS_ERROR"
        result.detail = str(e)
    finally:
        result.seconds = round(time.monotonic() - started, 1)
        try:
            device.screencap(out_dir / "end.png")
            if evidence:
                (out_dir / "logcat.txt").write_text(keyguard.autofill_log(device))
        except AdbError:
            pass
        (out_dir / "case.json").write_text(json.dumps(asdict(result), indent=1))
    return result


def _wait_after_tap(device: Device, out_dir: Path, evidence: bool, settle: float, prefix: str = "") -> None:
    """Waits for the fill request; with `evidence`, screenshots along the way and the
    system's autofill state at the end."""
    if not evidence:
        time.sleep(settle)
        device.screencap(out_dir / f"{prefix}suggestions.png")
        return
    tapped_at = time.monotonic()
    for at in EVIDENCE_SCREENSHOTS_AT:
        time.sleep(max(0.0, tapped_at + at - time.monotonic()))
        device.screencap(out_dir / f"{prefix}after-tap-{at:.1f}s.png")
    time.sleep(max(0.0, tapped_at + settle - time.monotonic()))
    device.screencap(out_dir / f"{prefix}suggestions.png")
    (out_dir / f"{prefix}autofill.txt").write_text(device.shell("dumpsys autofill"))


def _run(
    device: Device,
    browser,
    site: Site,
    browsers: dict,
    out_dir: Path,
    result: CaseResult,
    evidence: bool,
    settle: float,
    keyboard_app: str | None,
) -> None:
    for other in browsers.values():
        if other.id != browser.id:
            device.force_stop(other.package)
    reset_browser(device, browser)
    keyguard.clear_log(device)
    device.open_url(browser.package, site.url)
    for step in site.steps:
        _run_step(device, browser, step)

    before = _wait_for_form(device, browser, site)
    if before is None:
        device.screencap(out_dir / "no-form.png")
        text = _page_text(device, browser)
        result.page_text = " ".join(text.split())[:PAGE_TEXT_LIMIT]
        if BLOCKED_SIGNS.search(text):
            result.verdict, result.detail = "BLOCKED", BLOCKED_SIGNS.search(text).group(0)
        else:
            result.verdict, result.detail = "NO_FORM", "no visible field to tap"
            try:
                frames = _read_fields(device, browser).cross_origin_frames
            except (CdpError, RdpError, PageError):
                frames = []
            if frames:
                result.detail += f"; {len(frames)} cross-origin frames, which the harness cannot read"
        return
    result.url = before.url
    result.fields_before = before.fields
    target = pick_target(site, before)
    result.target_field = target

    result.overlays = dismiss_overlays(device, browser)
    if keyboard_app is not None:
        _run_keyboard(device, browser, site, keyboard_app, out_dir, result, target, settle)
        return
    # A page that focuses its field on load opens the keyboard, which scrolls the
    # page under a tap placed a moment earlier: start without it.
    hide_keyboard(device)
    page_module.tap_field(device, browser.package, browser.engine, target, browser.top_bar)
    _wait_after_tap(device, out_dir, evidence, settle)
    tapped = _read_fields(device, browser)
    missed = not tapped.fields[target]["focused"] or tapped.fields[target]["value"]
    if missed and site.steps and not tapped.fields[target]["value"]:
        # A dialog the steps close can show up after they ran: replay them once.
        for step in site.steps:
            _run_step(device, browser, step)
        keyguard.clear_log(device)
        hide_keyboard(device)
        page_module.tap_field(device, browser.package, browser.engine, target, browser.top_bar)
        _wait_after_tap(device, out_dir, evidence, settle)
        tapped = _read_fields(device, browser)
        missed = not tapped.fields[target]["focused"] or tapped.fields[target]["value"]
    if missed:
        value = tapped.fields[target]["value"]
        result.verdict = "HARNESS_ERROR"
        result.detail = f"the tap missed field [{target}]" + (f"; it reads {value!r}" if value else "")
        return
    result.probe = keyguard.probe_lines(device)
    answered = [r for r in result.probe if r.get("outcome") == "response"]
    if site.flow == "negative":
        result.verdict, result.detail = judge_negative(answered)
        return
    if not result.probe:
        result.verdict, result.detail = "NO_REQUEST", ""
        return
    if not answered:
        last = result.probe[-1]
        result.verdict, result.detail = "NO_DATASET", f"{last.get('outcome')}: {last.get('reason', '')}"
        return
    response = answered[-1]
    if response.get("response") == "unlock":
        result.verdict, result.detail = "HARNESS_ERROR", "the vault is locked; run `prepare`"
        return
    if response.get("response") == "select":
        result.verdict = "NO_MATCH"
        result.detail = f"fields {response.get('fields')} on {response.get('domain')}"
        return

    after = _pick_suggestion(device, browser, out_dir / "suggestions.png", settle)
    second_focus = after is not None and not any(f["value"] for f in after.fields)
    if after is not None:
        result.first_focus = "missed" if second_focus else "shown"
    if second_focus:
        # The keyboard sometimes shows no suggestion on the first focus; a user taps
        # the field again.
        hide_keyboard(device)
        page_module.tap_field(device, browser.package, browser.engine, target, browser.top_bar)
        _wait_after_tap(device, out_dir, evidence, settle, prefix="second-")
        result.probe = keyguard.probe_lines(device)
        after = _pick_suggestion(device, browser, out_dir / "second-suggestions.png", settle)
    if after is None:
        result.verdict, result.detail = "NO_SUGGESTION_UI", "the keyboard is not shown"
        return
    result.fields_after = after.fields
    typed = after.fields[target]["value"]
    if typed and not FAKE_USERNAME.fullmatch(typed) and not cut_username(site, typed) and typed != site.password:
        # The first chip was the keyboard's own word suggestion, not Keyguard's.
        result.verdict = "NO_SUGGESTION_UI"
        result.detail = f"the first keyboard suggestion was not Keyguard's; the field reads {typed!r}"
        return
    result.verdict, result.detail = judge(site, after, target, filled=len(response.get("fields", [])))
    if second_focus and result.verdict != "NOT_FILLED":
        result.detail = "; ".join(filter(None, ["the suggestion showed on the second focus only", result.detail]))
    elif second_focus:
        result.detail = "no suggestion to pick on two focuses"


def _run_keyboard(
    device: Device,
    browser,
    site: Site,
    app: str,
    out_dir: Path,
    result: CaseResult,
    target: int,
    settle: float,
) -> None:
    """Fills the form with Keyguard's keyboard: picks the site's item, then taps its
    fill keys, or types its code digit by digit from the Fields view. The autofill
    service stays Keyguard's, as the keyboard learns the page's website from the
    browser's fill requests."""
    hide_keyboard(device)
    # A fill that ends with the password switches back to the previous keyboard.
    keyboard.use(device, app, keyboard.KEYGUARD)
    page_module.tap_field(device, browser.package, browser.engine, target, browser.top_bar)
    panel = keyboard.wait_for_panel(device, PANEL_SECONDS)
    device.screencap(out_dir / "panel.png")
    result.probe = keyguard.probe_lines(device)
    tapped = _read_fields(device, browser)
    if not tapped.fields[target]["focused"]:
        result.verdict, result.detail = "HARNESS_ERROR", f"the tap missed field [{target}]"
        return
    if site.flow == "code":
        result.verdict, result.detail = _type_code(device, browser, site, panel, out_dir, settle)
        return

    key = "password" if tapped.fields[target]["type"] == "password" else "username"
    failure = _fill_key(device, site, panel, key)
    if failure is not None:
        result.verdict, result.detail = failure
        return
    filled = 1
    time.sleep(settle)
    after = _read_fields(device, browser)
    password = next(
        (i for i, f in enumerate(after.fields) if f["type"] == "password" and _shown(f)), None,
    )
    if key == "username" and site.flow == "single" and password is not None:
        # The keyboard moves on to the password field itself when the username
        # field's action is Next. Otherwise the user taps it.
        if not after.fields[password]["focused"]:
            page_module.tap_field(device, browser.package, browser.engine, password, browser.top_bar)
        panel = keyboard.wait_for_panel(
            device, PANEL_SECONDS, until=lambda p: "kb:fill:password" in p.nodes,
        )
        device.screencap(out_dir / "password-panel.png")
        failure = _fill_key(device, site, panel, "password")
        if failure is not None:
            verdict, detail = failure
            result.verdict, result.detail = verdict, f"on the password field: {detail}".rstrip(": ")
            result.fields_after = after.fields
            return
        filled += 1
        time.sleep(settle)
        after = _read_fields(device, browser)
    result.fields_after = after.fields
    result.verdict, result.detail = judge(site, after, target, filled=filled)


def _fill_key(device: Device, site: Site, panel: keyboard.Panel | None, key: str) -> tuple[str, str] | None:
    """Picks the site's item on the panel and taps its fill `key`. Returns the verdict
    of a panel that offers no such fill, or None after the tap."""
    panel, failure = _select_item(device, site, panel)
    if failure is not None:
        return failure
    if not keyboard.tap(device, panel, f"kb:fill:{key}"):
        return "NOT_FILLED", f"the item has no {key} key"
    return None


def _type_code(
    device: Device,
    browser,
    site: Site,
    panel: keyboard.Panel | None,
    out_dir: Path,
    settle: float,
) -> tuple[str, str]:
    """Types the site's one-time code digit by digit from the Fields view of its item."""
    panel, failure = _select_item(device, site, panel)
    if failure is not None:
        return failure
    keyboard.tap(device, panel, keyboard.FIELDS_KEY)
    panel = keyboard.wait_for_panel(device, PANEL_SECONDS, until=lambda p: p.state == "fields")
    if panel is not None:
        panel = keyboard.scroll_to_field(device, panel, keyboard.CODE_DIGITS_FIELD)
    device.screencap(out_dir / "fields-panel.png")
    if panel is None or not keyboard.tap(device, panel, keyboard.CODE_DIGITS_FIELD):
        return "NOT_FILLED", "the Fields view offers no code digit by digit"
    for _ in range(CODE_SETTLES):
        time.sleep(settle)
        after = _read_fields(device, browser)
        boxes = _code_boxes(after)
        if boxes and boxes[-1]["value"]:
            break
    return judge_code(site, after, time.time())


def _select_item(
    device: Device,
    site: Site,
    panel: keyboard.Panel | None,
) -> tuple[keyboard.Panel | None, tuple[str, str] | None]:
    """Selects the site's item on the panel. Returns the panel after it, and the
    verdict of a panel that lists no such item."""
    failure = panel_verdict(panel)
    if failure is not None:
        return panel, failure
    item = panel.item_for(site.username)
    if item is None:
        return panel, ("NO_MATCH", f"none of the panel's {len(panel.items)} items is the site's")
    if not item.selected:
        device.tap(*item.center)
        panel = keyboard.wait_for_panel(
            device, PANEL_SECONDS,
            until=lambda p: (i := p.item_for(site.username)) is not None and i.selected,
        )
    return panel, None


def panel_verdict(panel: keyboard.Panel | None) -> tuple[str, str] | None:
    """The verdict of a panel that offers no items to fill, or None if it does."""
    if panel is None:
        return "NO_KEYBOARD", "the panel did not show"
    return {
        "items": None,
        "site-unknown": ("SITE_UNKNOWN", ""),
        "empty": ("NO_MATCH", "the panel lists no items"),
        "loading": ("NO_DATASET", "the panel kept loading"),
        "switch-away": ("NO_DATASET", "the panel only offers to switch keyboards"),
        "locked": ("HARNESS_ERROR", "the vault is locked; run `prepare`"),
        "blocked": ("HARNESS_ERROR", "the vault blocks this website"),
    }.get(panel.state, ("HARNESS_ERROR", f"the panel shows '{panel.state}'"))


def _code_boxes(fields: PageFields) -> list[dict]:
    return [f for f in fields.fields if f["visible"] and page_module.in_top_document(f)]


def judge_code(site: Site, after: PageFields, at: float) -> tuple[str, str]:
    """The verdict of a code typed digit by digit, one digit per box, at the Unix time
    `at`."""
    values = [f["value"] or "" for f in _code_boxes(after)]
    if not any(values):
        return "NOT_FILLED", ""
    codes = [totp(site.otp_secret, at - TOTP_STEP_SECONDS * back) for back in range(CODE_STEPS_BACK + 1)]
    for code in codes:
        if values == list(code):
            return "PASS", ""
    # The boxes up to the last one that holds anything.
    typed = max(i + 1 for i, value in enumerate(values) if value)
    for code in codes:
        if values[:typed] == list(code[:typed]):
            return "PARTIAL", f"{typed} of {len(code)} digits"
    return "WRONG_FIELD", f"the boxes read {values}"


def _pick_suggestion(device: Device, browser, screenshot: Path, settle: float) -> PageFields | None:
    """Taps the first suggestion on the keyboard and reads the page; None without a keyboard."""
    chip = inline_chip_point(device)
    if chip is None:
        return None
    device.screencap(screenshot)
    device.tap(*chip)
    time.sleep(settle)
    return _read_fields(device, browser)


def _read_fields(device: Device, browser) -> PageFields:
    with page_module.visible_page(device, browser.package, browser.engine) as handle:
        return page_module.read_fields(handle)


def hide_keyboard(device: Device) -> None:
    """Closes the keyboard if it is open. Back does that and nothing else while it is."""
    if IME_FRAME.search(device.shell("dumpsys window")):
        device.key("back")
        time.sleep(1)


def _run_step(device: Device, browser, step: dict) -> None:
    """Replays a saved step. A missing element is not an error: the form may show
    without it, and the case then says what it found."""
    kind, value = next(iter(step.items()))
    if kind == "wait":
        time.sleep(float(value))
        return
    deadline = time.monotonic() + STEP_TIMEOUT_SECONDS
    while time.monotonic() < deadline:
        time.sleep(2)
        try:
            if page_module.tap_text(device, browser.package, browser.engine, value, browser.top_bar):
                time.sleep(STEP_SETTLE_SECONDS)
                return
        except (CdpError, RdpError, PageError):
            continue  # still loading


def dismiss_overlays(device: Device, browser) -> list[str]:
    """Presses back while a sheet covers the page, such as a passkey prompt the site
    asked for or a browser's offer to translate. Returns the sheets' texts."""
    dismissed = []
    for _ in range(OVERLAY_DISMISS_LIMIT):
        nodes = ui.parse(device.ui_dump(), everything=True)
        if page_module.page_origin(nodes, browser.top_bar) is not None:
            break
        texts = [n.text for n in nodes if n.text]
        dismissed.append(" / ".join(texts[:3])[:120] or "(no text)")
        device.key("back")
        time.sleep(1)
    return dismissed


def reset_browser(device: Device, browser) -> None:
    """Stops the browser, and drops the tabs it would restore where it keeps them in a
    file of its own (Firefox opens a new tab per link)."""
    device.force_stop(browser.package)
    if browser.session_state:
        try:
            device.shell(f"rm -f /data/data/{browser.package}/{browser.session_state}")
        except AdbError:
            pass  # needs root; the tabs then pile up


def _page_text(device: Device, browser) -> str:
    try:
        with page_module.visible_page(device, browser.package, browser.engine) as handle:
            return page_module.read_text(handle)
    except (CdpError, RdpError, PageError):
        return ""


def _wait_for_form(device: Device, browser, site: Site) -> PageFields | None:
    deadline = time.monotonic() + PAGE_TIMEOUT_SECONDS
    last: PageFields | None = None
    while time.monotonic() < deadline:
        time.sleep(2)
        try:
            with page_module.visible_page(device, browser.package, browser.engine, close_frozen=True) as handle:
                fields = page_module.read_fields(handle)
        except (CdpError, RdpError, PageError):
            continue  # the page or the browser is still starting
        if pick_target(site, fields) is not None:
            if last is not None and _shape(last) == _shape(fields):
                return fields  # stable for one poll
            last = fields
    return None


def _shape(fields: PageFields) -> list[tuple]:
    return [(f["type"], f["id"], f["name"], f["visible"]) for f in fields.fields]


def pick_target(site: Site, fields: PageFields) -> int | None:
    """The field the case taps: the site's `field` when it names one, else the username field."""
    if site.field is None:
        return pick_username_field(fields)
    for i, f in enumerate(fields.fields):
        if f["visible"] and page_module.in_top_document(f) and site.field in (f["id"], f["name"]):
            return i
    return None


def pick_username_field(fields: PageFields) -> int | None:
    """The field a user would tap first: the username field, else the password one."""
    visible = [
        (i, f) for i, f in enumerate(fields.fields) if f["visible"] and page_module.in_top_document(f)
    ]
    texts = [(i, f) for i, f in visible if f["type"] in TEXT_TYPES]
    for i, f in texts:
        autocomplete = (f["autocomplete"] or "").lower()
        if "username" in autocomplete or "email" in autocomplete:
            return i
    for i, f in texts:
        if USERNAME_HINT.search(" ".join(filter(None, (f["id"], f["name"])))):
            return i
    passwords = [i for i, f in visible if f["type"] == "password"]
    if passwords:
        earlier = [i for i, _ in texts if i < passwords[0]]
        return earlier[-1] if earlier else passwords[0]
    return None


def inline_chip_point(device: Device) -> tuple[int, int] | None:
    match = IME_FRAME.search(device.shell("dumpsys window"))
    if not match:
        return None
    left, top, right, _ = (int(v) for v in match.groups())
    return round(left + (right - left) * INLINE_CHIP_X_FRACTION), top + INLINE_CHIP_Y_OFFSET


def judge(site: Site, after: PageFields, target: int, filled: int | None = None) -> tuple[str, str]:
    """The verdict from the fields after the fill. `filled` is the number of fields
    Keyguard's response covered, from the probe: pages copy values into hidden twins
    of their form, and such copies beyond what Keyguard filled are not its doing."""
    values = [f["value"] for f in after.fields]
    foreign = sorted({
        m.group(1) for v in values if (m := FAKE_USERNAME.fullmatch(v or "")) and m.group(1) != site.id
    })
    if foreign:
        return "WRONG_ENTRY", f"filled the login of {', '.join(foreign)}"
    passwords = [i for i, f in enumerate(after.fields) if f["type"] == "password" and _shown(f)]
    username_ok = values[target] == site.username or cut_username(site, values[target])
    password_ok = any(values[i] == site.password for i in passwords)
    misplaced = []
    for i, f in enumerate(after.fields):
        what = None
        if values[i] == site.username and i != target:
            what = "username"
        elif values[i] == site.password and i not in passwords:
            what = "password"
        if what:
            hidden = "" if _shown(f) else (" covered" if f["visible"] else " hidden")
            misplaced.append(f"{what} in{hidden} field [{i}] {f['id'] or f['name'] or f['type']}")
    placed = int(username_ok) + int(password_ok)
    copied = misplaced and filled is not None and placed >= filled
    if misplaced and not copied:
        return "WRONG_FIELD", "; ".join(misplaced)
    notes = [f"the page copied the values: {'; '.join(misplaced)}"] if copied else []
    if values[target] != site.username and username_ok:
        notes.append(f"the field cut the username to {len(values[target])} characters")
    note = "; ".join(notes)
    # A visible password field must be filled, whatever the flow says.
    if username_ok and (password_ok or not passwords):
        return "PASS", note
    if username_ok or password_ok:
        missing = "password" if username_ok else "username"
        return "PARTIAL", f"{missing} not filled"
    return "NOT_FILLED", ""


def cut_username(site: Site, value: str | None) -> bool:
    """The site's username cut short by the field's own length limit."""
    return bool(value) and len(value) >= MIN_CUT_USERNAME and site.username.startswith(value)


def _shown(field: dict) -> bool:
    """Visible to a user: shown, and not under another element."""
    return field["visible"] and not field.get("covered", False)


def judge_negative(answered: list[dict]) -> tuple[str, str]:
    """A field that is not a login must get no suggestion at all."""
    if not answered:
        return "PASS", "no suggestion"
    response = answered[-1]
    return "FALSE_POSITIVE", f"{response.get('response')} for {response.get('fields')}"


def new_run_dir(base: Path, serial: str) -> Path:
    """A folder per run; the serial keeps parallel runs on several emulators apart.
    `runs/current` points at the latest."""
    path = base / "runs" / f"{datetime.now():%Y%m%d-%H%M%S}-{serial}"
    path.mkdir(parents=True, exist_ok=True)
    current = base / "runs" / "current"
    if current.is_symlink() or current.exists():
        current.unlink()
    current.symlink_to(path.name)
    return path
