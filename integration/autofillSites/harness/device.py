"""adb access to one device."""

from __future__ import annotations

from dataclasses import dataclass
from pathlib import Path
import shlex
import subprocess
import xml.etree.ElementTree as ET


ADB_TIMEOUT_SECONDS = 60
UI_DUMP_PATH = "/data/local/tmp/autofill-sites-ui.xml"
OPEN_URL_APP_ID = "autofill-sites"

KEYS = {
    "back": "KEYCODE_BACK",
    "enter": "KEYCODE_ENTER",
    "tab": "KEYCODE_TAB",
    "home": "KEYCODE_HOME",
    "escape": "KEYCODE_ESCAPE",
    "del": "KEYCODE_DEL",
}


class AdbError(RuntimeError):
    pass


@dataclass(frozen=True)
class Device:
    serial: str

    def adb(
        self,
        *args: str,
        timeout: float = ADB_TIMEOUT_SECONDS,
        stdin: bytes | None = None,
    ) -> bytes:
        try:
            proc = subprocess.run(
                ["adb", "-s", self.serial, *args],
                input=stdin,
                capture_output=True,
                timeout=timeout,
            )
        except subprocess.TimeoutExpired as e:
            raise AdbError(f"adb {' '.join(args)}: timed out after {timeout:.0f} s") from e
        if proc.returncode != 0:
            message = proc.stderr.decode(errors="replace").strip() or proc.stdout.decode(errors="replace").strip()
            raise AdbError(f"adb {' '.join(args)}: {message}")
        return proc.stdout

    def shell(self, command: str, timeout: float = ADB_TIMEOUT_SECONDS) -> str:
        return self.adb("shell", command, timeout=timeout).decode(errors="replace")

    def screencap(self, path: Path) -> Path:
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_bytes(self.adb("exec-out", "screencap", "-p"))
        return path

    def ui_dump(self, all_windows: bool = False) -> ET.Element:
        """The active window's accessibility tree; with `all_windows`, every window's,
        the keyboard's too."""
        flag = "--windows " if all_windows else ""
        out = self.shell(f"uiautomator dump {flag}{UI_DUMP_PATH} >/dev/null && cat {UI_DUMP_PATH}")
        start = out.find("<?xml")
        if start < 0:
            raise AdbError(f"uiautomator dump failed: {out.strip()[:200]}")
        return ET.fromstring(out[start:])

    def tap(self, x: int, y: int) -> None:
        self.shell(f"input tap {x} {y}")

    def swipe(self, x1: int, y1: int, x2: int, y2: int, duration_ms: int = 300) -> None:
        self.shell(f"input swipe {x1} {y1} {x2} {y2} {duration_ms}")

    def type_text(self, value: str) -> None:
        if not value.isascii():
            raise ValueError("adb can only type ASCII text")
        # `input text` reads %s as a space.
        self.shell("input text " + shlex.quote(value.replace(" ", "%s")))

    def key(self, name: str) -> None:
        self.shell("input keyevent " + KEYS.get(name, name))

    def open_url(self, package: str, url: str) -> None:
        # Chromium browsers reuse the tab of an earlier intent with the same
        # application id, so cases do not pile up tabs.
        self.shell(
            "am start -a android.intent.action.VIEW"
            f" -d {shlex.quote(url)} -p {shlex.quote(package)}"
            f" --es com.android.browser.application_id {OPEN_URL_APP_ID}",
        )

    def force_stop(self, package: str) -> None:
        self.shell(f"am force-stop {shlex.quote(package)}")

    def package_version(self, package: str) -> tuple[str, int] | None:
        out = self.shell(f"dumpsys package {shlex.quote(package)}")
        name = code = None
        for line in out.splitlines():
            line = line.strip()
            if name is None and line.startswith("versionName="):
                name = line.split("=", 1)[1]
            if code is None and line.startswith("versionCode="):
                code = int(line.split("=", 1)[1].split()[0])
        if name is None or code is None:
            return None
        return name, code
