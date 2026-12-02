"""Reads a Firefox page over the Remote Debugging Protocol socket of Firefox for Android.

Firefox opens the socket when "Remote debugging via USB" is on. Unlike geckodriver,
this attaches to the running browser: no restart, no fresh profile, and the page does
not see `navigator.webdriver`, which bot checks on live sites look for.
"""

from __future__ import annotations

import json
import socket

from .device import Device


TIMEOUT_SECONDS = 15


class RdpError(RuntimeError):
    pass


def forward(device: Device, package: str) -> int:
    name = f"{package}/firefox-debugger-socket"
    return int(device.adb("forward", "tcp:0", f"localabstract:{name}").decode().strip())


class Connection:
    def __init__(self, port: int) -> None:
        try:
            self._sock = socket.create_connection(("127.0.0.1", port), timeout=TIMEOUT_SECONDS)
        except OSError as e:
            raise RdpError(f"Firefox debugging socket: {e}") from e
        self._buffer = b""
        greeting = self._receive()
        if greeting.get("from") != "root":
            raise RdpError(f"Unexpected greeting: {greeting}")

    def close(self) -> None:
        self._sock.close()

    def request(self, to: str, type: str, **params: object) -> dict:
        self._send({"to": to, "type": type, **params})
        while True:
            packet = self._receive()
            if packet.get("from") != to:
                continue
            if "error" in packet:
                raise RdpError(f"{type}: {packet['error']}: {packet.get('message')}")
            if "type" in packet:
                continue  # replies have no type, events do
            return packet

    def tab_consoles(self) -> list[str]:
        """The console actor of every open tab, in the order Firefox lists them."""
        consoles = []
        for tab in self.request("root", "listTabs").get("tabs", []):
            target = self.request(tab["actor"], "getTarget").get("frame", {})
            console = target.get("consoleActor")
            if not console:
                raise RdpError("A tab has no console actor")
            consoles.append(console)
        return consoles

    def evaluate(self, console_actor: str, script: str) -> object:
        """Evaluates `script` in the page and returns its JSON-decoded value."""
        reply = self.request(console_actor, "evaluateJSAsync", text=f"JSON.stringify({script})")
        result_id = reply.get("resultID")
        while True:
            packet = self._receive()
            if packet.get("type") != "evaluationResult" or packet.get("resultID") != result_id:
                continue
            if packet.get("exception") is not None:
                raise RdpError(f"Script failed: {packet.get('exceptionMessage')}")
            result = packet.get("result")
            if isinstance(result, dict) and result.get("type") == "longString":
                full = self.request(result["actor"], "substring", start=0, end=result["length"])
                result = full.get("substring")
            if isinstance(result, dict) and result.get("type") == "undefined":
                return None
            if not isinstance(result, str):
                raise RdpError(f"Script returned no JSON: {result!r}")
            return json.loads(result)

    def _send(self, packet: dict) -> None:
        payload = json.dumps(packet).encode()
        self._sock.sendall(str(len(payload)).encode() + b":" + payload)

    def _receive(self) -> dict:
        while b":" not in self._buffer:
            self._fill()
        length, rest = self._buffer.split(b":", 1)
        size = int(length)
        self._buffer = rest
        while len(self._buffer) < size:
            self._fill()
        payload, self._buffer = self._buffer[:size], self._buffer[size:]
        return json.loads(payload)

    def _fill(self) -> None:
        try:
            chunk = self._sock.recv(65536)
        except OSError as e:
            raise RdpError(f"Firefox debugging socket: {e}") from e
        if not chunk:
            raise RdpError("Firefox closed the debugging connection")
        self._buffer += chunk
