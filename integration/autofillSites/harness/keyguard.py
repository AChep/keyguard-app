"""The Keyguard app under test: seeding its vault and reading what it decided."""

from __future__ import annotations

import base64
import json
import re
import shlex
import time

from . import ui
from .device import Device


DEFAULT_PACKAGE = "com.artemchep.keyguard.debug"
SERVICE_CLASS = "com.artemchep.keyguard.android.autofill.KeyguardAutofillService"
SEED_ACTIVITY = "com.artemchep.keyguard.autofillsites.AutofillSitesSeedActivity"
SEED_TAG = "AutofillSitesSeed"
SEED_COMPLETE = "autofill-sites:seed-complete:"
SEED_FAILED = "autofill-sites:seed-failed:"
SEED_TIMEOUT_SECONDS = 150
PROBE_TAG = "KeyguardAutofillProbe"


class KeyguardError(RuntimeError):
    pass


APP_PASSWORD = "autofill-sites"
MAIN_ACTIVITY = "com.artemchep.keyguard.android.MainActivity"
SCREEN_TIMEOUT_SECONDS = 30
# Test tags the app exposes as resource ids, see androidTest/.../screen.kt.
SCREEN_SETUP = "nav:setup"
SCREEN_UNLOCK = "nav:unlock"
SCREEN_MAIN = "nav:main"
PASSWORD_FIELD = "field:password"
GO_BUTTON = "btn:go"


def ensure_unlocked(device: Device, package: str) -> str:
    """Opens the app and creates or unlocks its vault. Returns what it did."""
    device.shell(f"am start -n {package}/{MAIN_ACTIVITY}")
    screen = _wait_for_any(device, {SCREEN_SETUP, SCREEN_UNLOCK, SCREEN_MAIN})
    if screen == SCREEN_MAIN:
        return "already unlocked"
    field = _wait_for_any(device, {PASSWORD_FIELD})
    device.tap(*_center(device, field))
    device.type_text(APP_PASSWORD)
    device.key("back")  # the keyboard moves the button
    device.tap(*_center(device, GO_BUTTON))
    _wait_for_any(device, {SCREEN_MAIN})
    return "created the vault" if screen == SCREEN_SETUP else "unlocked"


def _wait_for_any(device: Device, res_ids: set[str]) -> str:
    deadline = time.monotonic() + SCREEN_TIMEOUT_SECONDS
    while time.monotonic() < deadline:
        for node in ui.parse(device.ui_dump(), everything=True):
            if node.res_id in res_ids:
                return node.res_id
        time.sleep(1)
    raise KeyguardError(f"None of {', '.join(sorted(res_ids))} appeared in {SCREEN_TIMEOUT_SECONDS} s")


def _center(device: Device, res_id: str) -> tuple[int, int]:
    for node in ui.parse(device.ui_dump(), everything=True):
        if node.res_id == res_id:
            return node.center
    raise KeyguardError(f"'{res_id}' is not on screen")


def keep_screen_on(device: Device) -> None:
    device.shell("svc power stayon true")


# The control service of integration/autofillControlService: one instant, fixed answer.
CONTROL_SERVICE = "com.artemchep.keyguard.autofillcontrol/com.artemchep.keyguard.autofillcontrol.ControlAutofillService"


def use_control_service(device: Device) -> None:
    device.shell(f"settings put secure autofill_service {CONTROL_SERVICE}")


def current_autofill_service(device: Device) -> str:
    return device.shell("settings get secure autofill_service").strip()


def set_autofill_service(device: Device, package: str) -> None:
    device.shell(f"settings put secure autofill_service {package}/{SERVICE_CLASS}")


def seed(device: Device, package: str, entries: list[dict]) -> str:
    """Adds the entries to the unlocked vault through the debug-only seed activity."""
    encoded = base64.b64encode(json.dumps(entries).encode()).decode()
    device.shell(f"logcat -c")
    device.shell(
        f"am start -W -n {package}/{SEED_ACTIVITY} --es entries {shlex.quote(encoded)}",
    )
    deadline = time.monotonic() + SEED_TIMEOUT_SECONDS
    while time.monotonic() < deadline:
        for line in device.shell(f"logcat -d -s {SEED_TAG}:I").splitlines():
            if SEED_COMPLETE in line:
                return line[line.index(SEED_COMPLETE):]
            if SEED_FAILED in line:
                raise KeyguardError(line[line.index(SEED_FAILED):])
        time.sleep(1)
    raise KeyguardError(f"The seed did not finish in {SEED_TIMEOUT_SECONDS} s")


def probe_lines(device: Device) -> list[dict]:
    """The fill decisions logged since the log was last cleared."""
    records = []
    for line in device.shell(f"logcat -d -v raw -s {PROBE_TAG}:D").splitlines():
        line = line.strip()
        if line.startswith("{"):
            try:
                records.append(json.loads(line))
            except json.JSONDecodeError:
                continue
    return records


def clear_log(device: Device) -> None:
    device.shell("logcat -c")


DEBUG_RECEIVER = "com.artemchep.keyguard.autofillsites.AutofillSitesDebugReceiver"
# The system's autofill and keyboard lines, and Keyguard's own.
AUTOFILL_LOG_LINE = re.compile(r"autofill|inline|inputmethod|\bime\b|imms|latinime|keyguard", re.IGNORECASE)


def set_fill_delay(device: Device, package: str, delay_ms: int) -> None:
    """Holds every fill answer back by `delay_ms` (debug builds only)."""
    out = device.shell(
        f"am broadcast -n {package}/{DEBUG_RECEIVER} --el fillDelayMs {int(delay_ms)}",
    )
    if f"fillDelayMs={int(delay_ms)}" not in out:
        raise KeyguardError(f"The app did not take the fill delay: {out.strip()[-200:]}")


def verbose_autofill_log(device: Device, on: bool) -> None:
    """The system logs each step of a fill, inline suggestions included, when verbose."""
    device.shell(f"cmd autofill set log_level {'verbose' if on else 'off'}")


def autofill_log(device: Device) -> str:
    """The autofill and keyboard lines logged since the log was last cleared, with
    wall-clock times that line up with the probe's `receivedAt`."""
    lines = device.shell("logcat -d -v epoch").splitlines()
    return "\n".join(line for line in lines if AUTOFILL_LOG_LINE.search(line)) + "\n"
