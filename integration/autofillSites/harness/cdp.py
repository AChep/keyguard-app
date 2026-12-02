"""Reads a Chromium page over the DevTools socket that Android browsers expose to adb.

Only what the harness needs: list the tabs and evaluate a script in one. The WebSocket
client is minimal (text frames, no extensions) so the harness has no dependencies.
"""

from __future__ import annotations

import base64
from dataclasses import dataclass
import json
import os
import re
import socket
import struct
import urllib.request

from .device import Device


DEVTOOLS_SOCKET = re.compile(r"@([\w.]*devtools_remote[\w.]*)")
TIMEOUT_SECONDS = 15
PROBE_TIMEOUT_SECONDS = 3


class CdpError(RuntimeError):
    pass


def devtools_sockets(device: Device) -> list[str]:
    return sorted(set(DEVTOOLS_SOCKET.findall(device.shell("cat /proc/net/unix"))))


def forward(device: Device, socket_name: str) -> int:
    out = device.adb("forward", "tcp:0", f"localabstract:{socket_name}").decode().strip()
    return int(out)


def remove_forward(device: Device, port: int) -> None:
    device.adb("forward", "--remove", f"tcp:{port}")


def open_port(device: Device, package: str) -> int:
    """Forwards a local port to the DevTools socket of `package` and returns it.

    Chromium browsers all try `chrome_devtools_remote` and the later ones add their
    pid to the name, so the name does not tell whose it is. `/json/version` does.
    """
    sockets = devtools_sockets(device)
    for name in sockets:
        if name.startswith("stetho_"):
            continue
        port = forward(device, name)
        try:
            version = _get_json(port, "/json/version", timeout=PROBE_TIMEOUT_SECONDS)
        except CdpError:
            version = None  # a frozen background browser does not answer
        if isinstance(version, dict) and version.get("Android-Package") == package:
            return port
        remove_forward(device, port)
    raise CdpError(f"No DevTools socket answers for {package}; sockets: {', '.join(sockets) or 'none'}")


def _get_json(port: int, path: str, timeout: float = TIMEOUT_SECONDS) -> object:
    try:
        with urllib.request.urlopen(f"http://127.0.0.1:{port}{path}", timeout=timeout) as response:
            return json.load(response)
    except (OSError, ValueError) as e:
        raise CdpError(f"DevTools {path}: {e}") from e


@dataclass(frozen=True)
class Target:
    id: str
    type: str
    url: str
    title: str
    ws_url: str


def close_target(port: int, target_id: str) -> None:
    """Closes a tab. DevTools answers in plain text, not JSON."""
    try:
        with urllib.request.urlopen(
            f"http://127.0.0.1:{port}/json/close/{target_id}", timeout=TIMEOUT_SECONDS,
        ) as response:
            response.read()
    except OSError as e:
        raise CdpError(f"DevTools /json/close: {e}") from e


def targets(port: int) -> list[Target]:
    raw = _get_json(port, "/json/list")
    if not isinstance(raw, list):
        raise CdpError("DevTools /json/list: not a list")
    return [
        Target(
            id=t["id"],
            type=t.get("type", ""),
            url=t.get("url", ""),
            title=t.get("title", ""),
            ws_url=t.get("webSocketDebuggerUrl", ""),
        )
        for t in raw
    ]


class Session:
    def __init__(self, ws_url: str) -> None:
        try:
            self._connect(ws_url)
        except OSError as e:
            raise CdpError(f"DevTools WebSocket: {e}") from e

    def set_timeout(self, seconds: float) -> None:
        """A frozen background tab never answers; probe those with a short timeout."""
        self._sock.settimeout(seconds)

    def _connect(self, ws_url: str) -> None:
        match = re.fullmatch(r"ws://([^:/]+):(\d+)(/.*)", ws_url)
        if not match:
            raise CdpError(f"Unexpected DevTools URL: {ws_url}")
        host, port, path = match.group(1), int(match.group(2)), match.group(3)
        self._sock = socket.create_connection((host, port), timeout=TIMEOUT_SECONDS)
        key = base64.b64encode(os.urandom(16)).decode()
        self._sock.sendall(
            (
                f"GET {path} HTTP/1.1\r\nHost: {host}:{port}\r\nUpgrade: websocket\r\n"
                f"Connection: Upgrade\r\nSec-WebSocket-Key: {key}\r\nSec-WebSocket-Version: 13\r\n\r\n"
            ).encode(),
        )
        head = b""
        while b"\r\n\r\n" not in head:
            chunk = self._sock.recv(4096)
            if not chunk:
                raise CdpError("DevTools closed the connection during the handshake")
            head += chunk
        status = head.split(b"\r\n", 1)[0]
        if b" 101 " not in status:
            raise CdpError(f"DevTools refused the WebSocket: {status.decode(errors='replace')}")
        self._buffer = head.split(b"\r\n\r\n", 1)[1]
        self._next_id = 0

    def close(self) -> None:
        self._sock.close()

    def __enter__(self) -> Session:
        return self

    def __exit__(self, *exc: object) -> None:
        self.close()

    def call(self, method: str, params: dict | None = None) -> dict:
        try:
            return self._call(method, params)
        except OSError as e:
            raise CdpError(f"{method}: {e}") from e

    def _call(self, method: str, params: dict | None) -> dict:
        self._next_id += 1
        message_id = self._next_id
        self._send(json.dumps({"id": message_id, "method": method, "params": params or {}}))
        while True:
            message = json.loads(self._receive())
            if message.get("id") != message_id:
                continue  # an event
            if "error" in message:
                raise CdpError(f"{method}: {message['error'].get('message')}")
            return message.get("result", {})

    def evaluate(self, expression: str, context_id: int | None = None) -> object:
        params: dict = {"expression": expression, "returnByValue": True, "awaitPromise": True}
        if context_id is not None:
            params["contextId"] = context_id
        result = self.call("Runtime.evaluate", params)
        if "exceptionDetails" in result:
            details = result["exceptionDetails"]
            text = details.get("exception", {}).get("description") or details.get("text")
            raise CdpError(f"Script failed: {text}")
        return result.get("result", {}).get("value")

    def _send(self, text: str) -> None:
        payload = text.encode()
        header = bytes([0x81])
        length = len(payload)
        if length < 126:
            header += bytes([0x80 | length])
        elif length < 1 << 16:
            header += bytes([0x80 | 126]) + struct.pack(">H", length)
        else:
            header += bytes([0x80 | 127]) + struct.pack(">Q", length)
        mask = os.urandom(4)
        masked = bytes(b ^ mask[i % 4] for i, b in enumerate(payload))
        self._sock.sendall(header + mask + masked)

    def _read(self, n: int) -> bytes:
        while len(self._buffer) < n:
            chunk = self._sock.recv(65536)
            if not chunk:
                raise CdpError("DevTools closed the connection")
            self._buffer += chunk
        data, self._buffer = self._buffer[:n], self._buffer[n:]
        return data

    def _receive(self) -> str:
        message = b""
        while True:
            first, second = self._read(2)
            opcode = first & 0x0F
            length = second & 0x7F
            if length == 126:
                length = struct.unpack(">H", self._read(2))[0]
            elif length == 127:
                length = struct.unpack(">Q", self._read(8))[0]
            mask = self._read(4) if second & 0x80 else None
            payload = self._read(length)
            if mask:
                payload = bytes(b ^ mask[i % 4] for i, b in enumerate(payload))
            if opcode == 0x8:
                raise CdpError("DevTools closed the WebSocket")
            if opcode == 0x9:  # ping
                continue
            message += payload
            if first & 0x80:
                return message.decode()
