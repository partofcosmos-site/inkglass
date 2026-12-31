#!/usr/bin/env python3
"""
InkGlass Self-Hosted InkBeam v3 Relay (Zero Dependencies, Python 3 Stdlib).

Run on any laptop, desktop, Raspberry Pi, or Termux phone on the same Wi-Fi LAN:
    python worker/inkbeam_relay.py

Then paste the printed http://<LAN_IP>:18802 URL into InkGlass -> Config -> InkBeam Relay URL
and tap "Test Beam". No cloud account, no API keys, and zero disk writes (in-memory only).
"""

from __future__ import annotations

import argparse
import json
import socket
import threading
import time
import uuid
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

MAX_IMAGE_BYTES = 12 * 1024 * 1024  # 12 MB safety cap


class BeamStore:
    def __init__(self) -> None:
        self._lock = threading.Lock()
        self._meta: dict | None = None
        self._data: bytes = b""

    def set_image(self, data: bytes, mime: str, device: str) -> dict:
        now_ms = int(time.time() * 1000)
        meta = {
            "ok": True,
            "has_image": True,
            "id": f"{now_ms}-{uuid.uuid4().hex[:8]}",
            "ts": now_ms,
            "device": (device or "Peer Device")[:64],
            "mime": (mime or "image/jpeg")[:64],
            "size": len(data),
        }
        with self._lock:
            self._data = data
            self._meta = meta
        return dict(meta)

    def get_meta(self) -> dict:
        with self._lock:
            if not self._meta or not self._data:
                return {"ok": True, "has_image": False}
            return dict(self._meta)

    def get_latest(self) -> tuple[dict | None, bytes]:
        with self._lock:
            if not self._meta or not self._data:
                return None, b""
            return dict(self._meta), self._data

    def clear(self) -> None:
        with self._lock:
            self._meta = None
            self._data = b""


def detect_lan_ip() -> str:
    s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    try:
        s.connect(("8.8.8.8", 80))
        return s.getsockname()[0]
    except OSError:
        return "127.0.0.1"
    finally:
        s.close()


def make_handler(store: BeamStore, quiet: bool = False):
    class InkBeamHandler(BaseHTTPRequestHandler):
        protocol_version = "HTTP/1.1"

        def log_message(self, fmt: str, *args) -> None:
            if not quiet:
                super().log_message(fmt, *args)

        def _send_json(self, code: int, payload: dict) -> None:
            body = json.dumps(payload).encode("utf-8")
            self.send_response(code)
            self.send_header("Content-Type", "application/json; charset=utf-8")
            self.send_header("Content-Length", str(len(body)))
            self.send_header("Cache-Control", "no-store")
            self.send_header("Connection", "close")
            self.end_headers()
            self.wfile.write(body)

        def do_GET(self) -> None:
            path = self.path.split("?", 1)[0]
            if path in ("/health", "/inkglass/beam/health"):
                self._send_json(200, {"ok": True, "service": "inkbeam-relay", "version": "3.0"})
                return
            if path == "/inkglass/beam/meta":
                self._send_json(200, store.get_meta())
                return
            if path == "/inkglass/beam/latest":
                meta, raw = store.get_latest()
                if not meta or not raw:
                    self.send_response(204)
                    self.send_header("Content-Length", "0")
                    self.send_header("Connection", "close")
                    self.end_headers()
                    return
                self.send_response(200)
                self.send_header("Content-Type", meta["mime"])
                self.send_header("Content-Length", str(len(raw)))
                self.send_header("X-Beam-Id", meta["id"])
                self.send_header("X-Beam-Device", meta["device"])
                self.send_header("X-Beam-Ts", str(meta["ts"]))
                self.send_header("Cache-Control", "no-store")
                self.send_header("Connection", "close")
                self.end_headers()
                self.wfile.write(raw)
                return
            self._send_json(404, {"ok": False, "error": "not_found"})

        def do_POST(self) -> None:
            path = self.path.split("?", 1)[0]
            if path != "/inkglass/beam/push":
                self._send_json(404, {"ok": False, "error": "not_found"})
                return
            try:
                length = int(self.headers.get("Content-Length", "0"))
            except ValueError:
                self._send_json(400, {"ok": False, "error": "invalid_content_length"})
                return
            if length <= 0:
                self._send_json(400, {"ok": False, "error": "empty_body"})
                return
            if length > MAX_IMAGE_BYTES:
                self._send_json(413, {"ok": False, "error": "payload_too_large"})
                return
            raw = self.rfile.read(length)
            mime = self.headers.get("X-Beam-Mime") or self.headers.get("Content-Type") or "image/jpeg"
            device = self.headers.get("X-Beam-Device") or "Peer Device"
            meta = store.set_image(raw, mime=mime, device=device)
            self._send_json(200, meta)

        def do_DELETE(self) -> None:
            path = self.path.split("?", 1)[0]
            if path == "/inkglass/beam/clear":
                store.clear()
                self._send_json(200, {"ok": True, "cleared": True})
                return
            self._send_json(404, {"ok": False, "error": "not_found"})

    return InkBeamHandler


def main() -> None:
    parser = argparse.ArgumentParser(description="InkGlass Zero-Dependency InkBeam v3 Relay")
    parser.add_argument("--host", default="0.0.0.0", help="Bind address (default: 0.0.0.0)")
    parser.add_argument("--port", type=int, default=18802, help="Listen port (default: 18802)")
    parser.add_argument("--quiet", action="store_true", help="Suppress per-request HTTP logs")
    args = parser.parse_args()

    store = BeamStore()
    server = ThreadingHTTPServer((args.host, args.port), make_handler(store, quiet=args.quiet))
    lan_ip = detect_lan_ip()
    print(f"InkBeam v3 Relay listening on http://{args.host}:{args.port}")
    print(f"  Wi-Fi LAN URL (paste in InkGlass Config): http://{lan_ip}:{args.port}")
    print(f"  USB ADB tunnel (optional): adb reverse tcp:{args.port} tcp:{args.port}")
    print("Press Ctrl+C to stop.")
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        print("\nShutting down InkBeam relay.")
    finally:
        server.server_close()


if __name__ == "__main__":
    main()
