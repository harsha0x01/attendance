#!/usr/bin/env python3
"""NRCM Attendance — website server.

Serves the dashboard page and a tiny JSON API. Each browser session gets its own
portal session (PHPSESSID) held in memory on this server. Standard library only.

    GET  /                  → dashboard page
    POST /api/login         → {rollNo, password} → establishes session
    GET  /api/attendance    → attendance JSON (requires session)
    POST /api/logout        → destroys session

Credentials are used transiently to authenticate against the college portal and
are never stored or logged.
"""

import json
import threading
import uuid
from datetime import datetime
from http import cookies as http_cookies
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

from portal import PortalError, PortalSession

PORT = 8080
PUBLIC_DIR = Path(__file__).parent.parent   # repo root (index.html lives there)

_sessions: dict[str, PortalSession] = {}
_sessions_lock = threading.Lock()

CONTENT_TYPES = {
    ".html": "text/html; charset=utf-8",
    ".css": "text/css; charset=utf-8",
    ".js": "application/javascript; charset=utf-8",
    ".svg": "image/svg+xml",
}


def _get_session(token: str | None) -> PortalSession | None:
    if not token:
        return None
    with _sessions_lock:
        return _sessions.get(token)


class Handler(BaseHTTPRequestHandler):
    server_version = "NrcmAttendance/1.0"

    # ---- helpers ---------------------------------------------------------

    def _send_json(self, status: int, payload: dict, clear_session: bool = False) -> None:
        body = json.dumps(payload).encode()
        self.send_response(status)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Cache-Control", "no-store")
        if clear_session:
            self.send_header("Set-Cookie", "nrcm_session=; Path=/; Max-Age=0")
        self.end_headers()
        self.wfile.write(body)

    def _send_file(self, path: Path) -> None:
        if not path.is_file():
            self._send_json(404, {"error": "Not found", "kind": "not_found"})
            return
        body = path.read_bytes()
        self.send_response(200)
        self.send_header("Content-Type",
                         CONTENT_TYPES.get(path.suffix, "application/octet-stream"))
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def _token(self) -> str | None:
        raw = self.headers.get("Cookie", "")
        c = http_cookies.SimpleCookie(raw)
        return c["nrcm_session"].value if "nrcm_session" in c else None

    def _read_json(self) -> dict:
        length = int(self.headers.get("Content-Length", "0"))
        if length <= 0 or length > 4096:
            return {}
        try:
            return json.loads(self.rfile.read(length).decode("utf-8"))
        except (json.JSONDecodeError, UnicodeDecodeError):
            return {}

    def _error(self, err: PortalError, status: int, clear_session: bool = False) -> None:
        self._send_json(status, {"error": err.message, "kind": err.kind},
                        clear_session=clear_session)

    def log_message(self, fmt, *args):  # keep credentials out of logs
        pass

    # ---- routes ----------------------------------------------------------

    def do_GET(self):
        path = self.path.split("?", 1)[0]
        if path == "/api/attendance":
            session = _get_session(self._token())
            if session is None:
                self._send_json(401, {"error": "Not logged in.", "kind": "session_expired"})
                return
            try:
                data = session.fetch_attendance()
                data["rollNo"] = session.roll_no
                data["updatedAt"] = datetime.now().strftime("%d %b %Y, %I:%M %p")
                self._send_json(200, data)
            except PortalError as e:
                status = 401 if e.kind == "session_expired" else 502
                expired = e.kind == "session_expired"
                if expired:
                    self._destroy_session()
                self._error(e, status, clear_session=expired)
            return

        if path == "/":
            self._send_file(PUBLIC_DIR / "index.html")
            return
        self._send_file(PUBLIC_DIR / path.lstrip("/"))

    def do_POST(self):
        path = self.path.split("?", 1)[0]

        if path == "/api/login":
            body = self._read_json()
            roll = str(body.get("rollNo", "")).strip()
            password = str(body.get("password", ""))
            if not roll or not password:
                self._send_json(400, {"error": "Roll number and password are required.",
                                      "kind": "bad_request"})
                return
            session = PortalSession()
            try:
                session.login(roll, password)
            except PortalError as e:
                self._error(e, 401 if e.kind == "invalid_credentials" else 502)
                return
            token = uuid.uuid4().hex
            with _sessions_lock:
                _sessions[token] = session
            self.send_response(200)
            self.send_header("Content-Type", "application/json; charset=utf-8")
            self.send_header("Set-Cookie",
                             f"nrcm_session={token}; Path=/; HttpOnly; SameSite=Lax")
            body = json.dumps({"ok": True, "rollNo": roll}).encode()
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)
            return

        if path == "/api/logout":
            session = _get_session(self._token())
            if session is not None:
                session.logout()
            self._destroy_session()
            self._send_json(200, {"ok": True}, clear_session=True)
            return

        self._send_json(404, {"error": "Not found", "kind": "not_found"})

    def _destroy_session(self):
        token = self._token()
        with _sessions_lock:
            _sessions.pop(token, None)


def main():
    server = ThreadingHTTPServer(("0.0.0.0", PORT), Handler)
    print(f"NRCM Attendance website running on http://0.0.0.0:{PORT}")
    server.serve_forever()


if __name__ == "__main__":
    main()
