"""Reads the system's autofill log of an evidence run into a short timeline of a fill:
from the keyboard's inline request to the suggestions it was handed and showed."""

from __future__ import annotations

from dataclasses import dataclass
import re


# The steps of a fill with inline suggestions, as the system logs them (API 36).
EVENTS = (
    ("ime_finish_input", re.compile(r"AutofillInlineSuggestionsRequestSession: onInputMethodFinishInput\(\) received")),
    ("ime_start_input", re.compile(r"AutofillInlineSuggestionsRequestSession: onInputMethodStartInput\(\) received")),
    ("ime_start_view", re.compile(r"AutofillInlineSuggestionsRequestSession: onInputMethodStartInputView\(\) received")),
    ("inline_request_asked", re.compile(r"onCreateInlineSuggestionsRequestLocked called")),
    ("inline_session_invalidated", re.compile(r"onInlineSuggestionsSessionInvalidated\(\) called")),
    ("inline_request", re.compile(r"onInlineSuggestionsRequest\(\) received")),
    ("fill_request", re.compile(r"maybeRequestFillLocked\(\): sending fill request")),
    ("fill_response", re.compile(r"processResponseLocked\(\)")),
    ("inline_response", re.compile(r"Send inline response: (\d+)")),
    ("ui_to_ime", re.compile(r"RemoteInlineSuggestionUi: Sending new UI content to IME")),
    ("shown", re.compile(r"AutofillSession: onShown\(\): (\d+)")),
    ("autofill", re.compile(r"AutofillSession: autoFill\(\)")),
)
TIMESTAMP = re.compile(r"^\s*(\d+\.\d+)\s")


@dataclass(frozen=True)
class Event:
    seconds: float
    name: str
    value: str | None


def events(log: str) -> list[Event]:
    found = []
    for line in log.splitlines():
        stamp = TIMESTAMP.match(line)
        if not stamp:
            continue
        for name, pattern in EVENTS:
            match = pattern.search(line)
            if match:
                found.append(Event(float(stamp.group(1)), name, match.group(1) if match.groups() else None))
                break
    return found


def timeline(log: str) -> list[tuple[int, str]]:
    """The events with their time in milliseconds from the first fill request."""
    found = events(log)
    start = next((e.seconds for e in found if e.name == "fill_request"), found[0].seconds if found else 0.0)
    return [
        (round((e.seconds - start) * 1000), e.name + (f"={e.value}" if e.value is not None else ""))
        for e in found
    ]


def summary(log: str) -> str:
    """One line from the fill request to the suggestions being shown, for a report."""
    parts = []
    for ms, name in timeline(log):
        if ms < 0 or name.startswith("autofill"):
            continue
        parts.append(f"{name}@{ms}")
    return " ".join(parts)
