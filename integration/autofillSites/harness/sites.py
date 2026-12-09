"""The site list and the fake logins the vault holds for it."""

from __future__ import annotations

import base64
from dataclasses import dataclass
import hashlib
import hmac
from pathlib import Path
import struct
import tomllib
from urllib.parse import quote, urlsplit


FLOWS = ("single", "username-first", "negative", "code")
STEP_KINDS = ("tap_text", "wait")
# `autofill`: the browser asks the autofill service, the keyboard shows its suggestion.
# `keyboard`: Keyguard's own keyboard fills the form.
MODES = ("autofill", "keyboard")
TOTP_STEP_SECONDS = 30
TOTP_DIGITS = 6


@dataclass(frozen=True)
class Site:
    id: str
    name: str
    url: str
    vault_urls: tuple[str, ...]
    flow: str
    field: str | None = None
    # What a user does before the form shows, such as {"tap_text": "Log in"}.
    steps: tuple[dict, ...] = ()
    modes: tuple[str, ...] = MODES

    @property
    def username(self) -> str:
        return f"kg-{self.id}@example.test"

    @property
    def password(self) -> str:
        # Fixed per site, so runs compare, and unique, so a fill from the
        # wrong entry shows. Not a secret.
        digest = hashlib.sha256(self.id.encode()).hexdigest()[:10]
        return f"Kg-{digest}!"

    def runs_in(self, mode: str) -> bool:
        """Whether a run in the `mode` tests the site. The user picks the keyboard, so
        its suggestion on a field that is not a login is no false positive."""
        return mode in self.modes and not (mode == "keyboard" and self.flow == "negative")

    @property
    def otp_secret(self) -> str:
        """The base32 secret of the login's one-time codes. Fixed per site, not a secret."""
        return base64.b32encode(hashlib.sha256(f"otp:{self.id}".encode()).digest()[:10]).decode()

    @property
    def otp_uri(self) -> str:
        return f"otpauth://totp/{quote(self.username)}?secret={self.otp_secret}"


def totp(secret: str, at: float) -> str:
    """The RFC 6238 code of the base32 `secret` at the Unix time `at`: SHA-1, 30 s, 6 digits."""
    key = base64.b32decode(secret + "=" * (-len(secret) % 8))
    counter = struct.pack(">Q", int(at // TOTP_STEP_SECONDS))
    mac = hmac.new(key, counter, hashlib.sha1).digest()
    offset = mac[-1] & 0x0F
    code = (struct.unpack(">I", mac[offset:offset + 4])[0] & 0x7FFFFFFF) % 10 ** TOTP_DIGITS
    return f"{code:0{TOTP_DIGITS}d}"


def load_sites(path: Path) -> list[Site]:
    raw = tomllib.loads(path.read_text())
    sites = []
    for item in raw.get("site", []):
        origin = "{0.scheme}://{0.netloc}".format(urlsplit(item["url"]))
        site = Site(
            id=item["id"],
            name=item["name"],
            url=item["url"],
            vault_urls=tuple(item.get("vault_urls", [origin])),
            flow=item.get("flow", "single"),
            field=item.get("field"),
            steps=tuple(item.get("steps", [])),
            modes=tuple(item.get("modes", MODES)),
        )
        for step in site.steps:
            if len(step) != 1 or next(iter(step)) not in STEP_KINDS:
                raise ValueError(f"{site.id}: a step is one of {', '.join(STEP_KINDS)}, not {step}")
        if site.flow not in FLOWS:
            raise ValueError(f"{site.id}: unknown flow '{site.flow}'")
        if site.flow in ("negative", "code") and site.field is None:
            raise ValueError(f"{site.id}: a {site.flow} case must name its `field`")
        if not site.modes or set(site.modes) - set(MODES):
            raise ValueError(f"{site.id}: modes are some of {', '.join(MODES)}, not {list(site.modes)}")
        sites.append(site)
    ids = [s.id for s in sites]
    duplicates = {i for i in ids if ids.count(i) > 1}
    if duplicates:
        raise ValueError(f"Duplicate site ids: {', '.join(sorted(duplicates))}")
    return sites


def seed_entries(sites: list[Site]) -> list[dict]:
    """One login per site; negative cases are not logins and get none. A code case's
    login has one-time codes."""
    return [
        {"title": s.name, "username": s.username, "password": s.password, "urls": list(s.vault_urls)}
        | ({"otp": s.otp_uri} if s.flow == "code" else {})
        for s in sites
        if s.flow != "negative"
    ]
