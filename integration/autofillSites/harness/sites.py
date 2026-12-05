"""The site list and the fake logins the vault holds for it."""

from __future__ import annotations

from dataclasses import dataclass
import hashlib
from pathlib import Path
import tomllib
from urllib.parse import urlsplit


FLOWS = ("single", "username-first", "negative")
STEP_KINDS = ("tap_text", "wait")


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

    @property
    def username(self) -> str:
        return f"kg-{self.id}@example.test"

    @property
    def password(self) -> str:
        # Fixed per site, so runs compare, and unique, so a fill from the
        # wrong entry shows. Not a secret.
        digest = hashlib.sha256(self.id.encode()).hexdigest()[:10]
        return f"Kg-{digest}!"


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
        )
        for step in site.steps:
            if len(step) != 1 or next(iter(step)) not in STEP_KINDS:
                raise ValueError(f"{site.id}: a step is one of {', '.join(STEP_KINDS)}, not {step}")
        if site.flow not in FLOWS:
            raise ValueError(f"{site.id}: unknown flow '{site.flow}'")
        if site.flow == "negative" and site.field is None:
            raise ValueError(f"{site.id}: a negative case must name its `field`")
        sites.append(site)
    ids = [s.id for s in sites]
    duplicates = {i for i in ids if ids.count(i) > 1}
    if duplicates:
        raise ValueError(f"Duplicate site ids: {', '.join(sorted(duplicates))}")
    return sites


def seed_entries(sites: list[Site]) -> list[dict]:
    """One login per site; negative cases are not logins and get none."""
    return [
        {"title": s.name, "username": s.username, "password": s.password, "urls": list(s.vault_urls)}
        for s in sites
        if s.flow != "negative"
    ]
