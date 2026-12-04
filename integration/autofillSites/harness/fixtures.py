"""Serves the harness's own pages (`fixtures/`) to the device.

The device always reaches them at FIXTURE_ORIGIN, through `adb reverse`, so vault
entries stay the same. Each run serves them on a free port of its own on the host,
so runs on several emulators do not share a server.
"""

from __future__ import annotations

from collections.abc import Iterator
from contextlib import contextmanager
from functools import partial
from http.server import SimpleHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
import threading

from .device import Device


FIXTURE_PORT = 8732
FIXTURE_ORIGIN = f"http://127.0.0.1:{FIXTURE_PORT}"
FIXTURES_DIR = Path(__file__).resolve().parents[1] / "fixtures"


class _QuietHandler(SimpleHTTPRequestHandler):
    def log_message(self, format: str, *args: object) -> None:
        pass


def needs_fixtures(urls: list[str]) -> bool:
    return any(url.startswith(FIXTURE_ORIGIN + "/") for url in urls)


@contextmanager
def serve(device: Device) -> Iterator[None]:
    handler = partial(_QuietHandler, directory=str(FIXTURES_DIR))
    server = ThreadingHTTPServer(("127.0.0.1", 0), handler)
    thread = threading.Thread(target=server.serve_forever, daemon=True)
    thread.start()
    host_port = server.server_address[1]
    device.adb("reverse", f"tcp:{FIXTURE_PORT}", f"tcp:{host_port}")
    try:
        yield
    finally:
        try:
            device.adb("reverse", "--remove", f"tcp:{FIXTURE_PORT}")
        finally:
            server.shutdown()
            server.server_close()
