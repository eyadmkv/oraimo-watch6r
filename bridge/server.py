"""Local-only HTTP bridge for the Chrome new-tab dashboard.

Security model:

- Binds exclusively to ``127.0.0.1``; never exposed to the LAN.
- Every request must carry the bridge token (``X-Oraimo-Token`` header or
  ``?token=`` query parameter). The token is generated on first run and
  stored next to the bridge.
- CORS is granted only to the exact configured unpacked Chrome extension
  origin; requests with any other Origin are rejected.
- The API only *reads* from the watch, with one narrow exception: the
  FETCH_HEART_RATE command and live heart-rate mode ask the watch to start and
  stop its own heart-rate sensor (a single allow-listed "trigger measurement"
  command in the SDK). No settings, firmware or vendor writes exist.

POST /api/restart (token required) restarts only this bridge process, with the same arguments.
"""

from __future__ import annotations

import argparse
import asyncio
import hmac
import json
import re
import secrets
import subprocess
import sys
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import parse_qs, urlsplit

from .store import CommandStore, DiagnosticsStore, HistoryStore, SnapshotStore, timestamp
from .discord_rpc import DEFAULT_CLIENT_ID_FILE, DiscordPresenceService, load_client_id
from .public_publisher import (
    DEFAULT_PUBLIC_SECRET_FILE,
    DEFAULT_PUBLIC_URL,
    PresenceFanout,
    PublicPublisher,
    load_public_secret,
)
from .watch_manager import WatchManager
from .live import LiveSettings, MAX_POLL_S, MIN_POLL_S

BRIDGE_VERSION = "1.1.0"
DEFAULT_PORT = 8765
DEFAULT_TOKEN_FILE = Path(__file__).resolve().parent / "token.txt"
DEFAULT_ORIGIN_FILE = Path(__file__).resolve().parent / "extension_origin.txt"
DEFAULT_EXTENSION_ORIGIN = "chrome-extension://dapmggaiphdbbkjegdkodemhgoceekof"
ALLOWED_CORS_METHODS = frozenset({"GET", "POST", "OPTIONS"})
ALLOWED_CORS_HEADERS = frozenset({"x-oraimo-token", "content-type", "authorization"})
MAX_REQUEST_BODY = 4096
DEFAULT_WAIT_S = 30.0   # POST /api/commands?wait=1 blocks up to this long for the result
MAX_WAIT_S = 60.0
BOOT_ID = secrets.token_hex(4)   # new on every start, so the dashboard can tell a restart happened
COMMAND_SUBMITTERS = {
    "FETCH_STEPS": "submit_fetch_steps",
    "FETCH_HEART_RATE": "submit_fetch_heart_rate",
    "QUERY_DISPLAY_FUNCTIONS": "submit_query_display_functions",
    "SEND_MESSAGE": "submit_send_message",
}


def relaunch_bridge() -> None:
    """Start a fresh bridge with the same arguments, in its own console window.

    Only called after the old bridge has released the port and disconnected the watch.
    """
    root = Path(__file__).resolve().parent.parent
    flags = subprocess.CREATE_NEW_CONSOLE if sys.platform == "win32" else 0
    subprocess.Popen([sys.executable, "-m", "bridge", *sys.argv[1:]], cwd=root, creationflags=flags)


def parse_hex_bytes(value: str) -> bytes:
    """Parse '01', '01 00' or '0x01,0x00' into bytes (for --hr-start / --hr-stop)."""
    cleaned = value.replace("0x", "").replace("0X", "").replace(",", " ").split()
    try:
        return bytes(int(part, 16) for part in cleaned)
    except ValueError:
        raise argparse.ArgumentTypeError(f"not a hex byte string: {value!r}") from None


def normalize_extension_origin(origin: str | None) -> str | None:
    if origin is None:
        return None
    parsed = urlsplit(origin.strip())
    if (
        parsed.scheme != "chrome-extension"
        or not re.fullmatch(r"[a-p]{32}", parsed.netloc)
        or parsed.path not in ("", "/")
        or parsed.query
        or parsed.fragment
    ):
        raise ValueError("extension origin must be chrome-extension:// followed by its 32-character ID")
    return f"chrome-extension://{parsed.netloc}"


def load_extension_origin(origin_file: Path, explicit_origin: str | None) -> str | None:
    if explicit_origin:
        return normalize_extension_origin(explicit_origin)
    try:
        configured = origin_file.read_text(encoding="utf-8").strip()
    except FileNotFoundError:
        configured = ""
    return normalize_extension_origin(configured) if configured else DEFAULT_EXTENSION_ORIGIN


def load_or_create_token(token_file: Path, explicit_token: str | None) -> str:
    if explicit_token:
        return explicit_token
    try:
        existing = token_file.read_text(encoding="utf-8").strip()
        if existing:
            return existing
    except FileNotFoundError:
        pass
    token = secrets.token_urlsafe(24)
    token_file.write_text(token, encoding="utf-8")
    return token


class BridgeServer(ThreadingHTTPServer):
    daemon_threads = True
    allow_reuse_address = True

    def __init__(
        self,
        address,
        token: str,
        manager: WatchManager,
        stores,
        allowed_origin: str | None = None,
        command_store: CommandStore | None = None,
    ) -> None:
        self.token = token
        self.manager = manager
        self.snapshot, self.history, self.diagnostics = stores
        self.allowed_origin = normalize_extension_origin(allowed_origin)
        self.commands = command_store or getattr(manager, "commands", None) or CommandStore()
        self.request_restart = lambda: None   # replaced by run_bridge
        super().__init__(address, BridgeRequestHandler)


class BridgeRequestHandler(BaseHTTPRequestHandler):
    server_version = f"OraimoBridge/{BRIDGE_VERSION}"

    # -- plumbing -------------------------------------------------------------

    def log_message(self, format: str, *args) -> None:  # noqa: A002 - stdlib signature
        pass  # keep the console clean; diagnostics live in /api/diagnostics

    def _origin_allowed(self) -> str | None:
        origin = self.headers.get("Origin")
        if origin is None or self.server.allowed_origin is None:
            return None
        try:
            normalized = normalize_extension_origin(origin)
        except ValueError:
            return None
        return origin if origin == normalized == self.server.allowed_origin else None

    def _host_allowed(self) -> bool:
        expected = f"127.0.0.1:{self.server.server_address[1]}"
        return self.headers.get("Host", "").casefold() == expected.casefold()

    def _send_cors(self) -> None:
        origin = self._origin_allowed()
        if origin is None:
            return
        self.send_header("Access-Control-Allow-Origin", origin)
        self.send_header("Vary", "Origin")
        self.send_header("Access-Control-Allow-Methods", "GET, POST, OPTIONS")
        self.send_header("Access-Control-Allow-Headers", "X-Oraimo-Token, Content-Type, Authorization")
        self.send_header("Access-Control-Max-Age", "600")

    def _preflight_allowed(self) -> bool:
        requested_method = self.headers.get("Access-Control-Request-Method", "").upper()
        if requested_method not in ALLOWED_CORS_METHODS:
            return False
        requested_headers = {
            header.strip().casefold()
            for header in self.headers.get("Access-Control-Request-Headers", "").split(",")
            if header.strip()
        }
        return requested_headers.issubset(ALLOWED_CORS_HEADERS)

    def _authorized(self) -> bool:
        supplied = self.headers.get("X-Oraimo-Token")
        if not supplied:
            supplied = parse_qs(urlsplit(self.path).query).get("token", [None])[0]
        if not supplied:
            return False
        return hmac.compare_digest(supplied, self.server.token)

    def _send_json(self, status: int, payload: dict) -> None:
        body = json.dumps(payload).encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Cache-Control", "no-store")
        self._send_cors()
        self.end_headers()
        self.wfile.write(body)

    def _handle(self, *, body: bytes = b"", authorized_required: bool = True) -> None:
        if not self._host_allowed():
            self._send_json(403, {"ok": False, "error": "Host header must target 127.0.0.1 on the bridge port"})
            return
        if self.headers.get("Origin") is not None and self._origin_allowed() is None:
            self._send_json(403, {"ok": False, "error": "extension origin is not allowed"})
            return
        if authorized_required and not self._authorized():
            self._send_json(401, {"ok": False, "error": "missing or invalid bridge token"})
            return
        path = urlsplit(self.path).path.rstrip("/") or "/"
        method = self.command

        if method == "OPTIONS":
            if self._origin_allowed() is None or not self._preflight_allowed():
                self._send_json(403, {"ok": False, "error": "origin or preflight request is not allowed"})
            else:
                self.send_response(204)
                self.send_header("Cache-Control", "no-store")
                self._send_cors()
                self.end_headers()
            return

        if path == "/api/gatt" and method == "GET":
            try:
                self._send_json(200, self._payload(self.server.manager.inspect_gatt()))
            except TimeoutError:
                self._send_json(504, {"ok": False, "error": "GATT inspection timed out"})
            except Exception as exc:
                self._send_json(503, {"ok": False, "error": str(exc)})
        elif path == "/api/status" and method == "GET":
            self._send_json(200, self._status_payload())
        elif path == "/api/snapshot" and method == "GET":
            self._send_json(200, self._payload(self.server.snapshot.snapshot()))
        elif path == "/api/history" and method == "GET":
            self._send_json(200, self._payload(self.server.history.snapshot()))
        elif path == "/api/diagnostics" and method == "GET":
            self._send_json(200, self._payload(self.server.diagnostics.snapshot()))
        elif path == "/api/telemetry/latest" and method == "GET":
            self._send_json(200, self._payload(self.server.commands.latest_telemetry()))
        elif path == "/api/commands" and method == "POST":
            try:
                request = json.loads(body)
            except (UnicodeDecodeError, json.JSONDecodeError):
                self._send_json(400, {"ok": False, "error": "request body must be valid JSON"})
                return
            command_type = request.get("type") if isinstance(request, dict) else None
            if not isinstance(command_type, str) or command_type not in COMMAND_SUBMITTERS:
                self._send_json(
                    400,
                    {
                        "ok": False,
                        "error": "supported command types are " + ", ".join(COMMAND_SUBMITTERS),
                    },
                )
                return
            if command_type == "SEND_MESSAGE":
                message = request.get("message")
                icon_type = request.get("icon_type", 0x01)

                if not isinstance(message, str):
                    self._send_json(
                        400,
                        {"ok": False, "error": "message must be a string"},
                    )
                    return

                if (
                    not message.strip()
                    or len(message) > 120
                    or any(ord(char) < 0x20 or ord(char) > 0x7E for char in message)
                ):
                    self._send_json(
                        400,
                        {"ok": False, "error": "message must contain 1-120 printable ASCII characters"},
                    )
                    return

                if type(icon_type) is not int or not 0 <= icon_type <= 0x1F:
                    self._send_json(
                        400,
                        {"ok": False, "error": "icon_type must be an integer from 0 to 31"},
                    )
                    return

                command = self.server.manager.submit_send_message(message, icon_type)
            else:
                command = getattr(self.server.manager, COMMAND_SUBMITTERS[command_type])()

            wait_s = self._wait_seconds()
            if wait_s > 0:
                self._send_json(200, self._payload(self._wait_for_command(command, wait_s)))
            else:
                self._send_json(202, {"ok": True, "data": command})
        elif path == "/api/live" and method == "GET":
            self._send_json(200, self._payload(self.server.manager.live_state()))
        elif path == "/api/live" and method == "POST":
            self._handle_live_update(body)
        elif path.startswith("/api/commands/") and method == "GET":
            command_id = path.removeprefix("/api/commands/")
            command = self.server.commands.get(command_id)
            if command is None:
                self._send_json(404, {"ok": False, "error": "command not found"})
            else:
                self._send_json(200, self._payload(command))
        elif path == "/api/restart" and method == "POST":
            self._send_json(202, {"ok": True, "data": {"restart_requested": True}})
            self.server.request_restart()
        elif path == "/api/reconnect" and method == "POST":
            self.server.manager.request_reconnect()
            self._send_json(200, {"ok": True, "data": {"reconnect_requested": True}})
        else:
            self._send_json(404, {"ok": False, "error": f"no route for {method} {path}"})

    def _payload(self, data: dict) -> dict:
        return {"ok": True, "data": data, "generated_at": timestamp()}

    def _wait_seconds(self) -> float:
        """``?wait=1`` (or ``?wait=<seconds>``) makes a command request block for its result."""
        raw = parse_qs(urlsplit(self.path).query).get("wait", [None])[0]
        if raw is None:
            return 0.0
        if raw.casefold() in ("1", "true", "yes"):
            return DEFAULT_WAIT_S
        try:
            return max(0.0, min(float(raw), MAX_WAIT_S))
        except ValueError:
            return 0.0

    def _wait_for_command(self, command: dict, seconds: float) -> dict:
        command_id = command["command_id"]
        deadline = time.monotonic() + seconds
        while time.monotonic() < deadline:
            current = self.server.commands.get(command_id)
            if current is not None and current["state"] in ("succeeded", "failed"):
                return current
            time.sleep(0.05)
        return self.server.commands.get(command_id) or command

    def _handle_live_update(self, body: bytes) -> None:
        try:
            request = json.loads(body)
        except (UnicodeDecodeError, json.JSONDecodeError):
            self._send_json(400, {"ok": False, "error": "request body must be valid JSON"})
            return
        if not isinstance(request, dict) or not request:
            self._send_json(400, {"ok": False, "error": "send {\"heart_rate\": true|false} and/or {\"activity_poll_s\": number}"})
            return
        heart_rate = request.get("heart_rate")
        poll = request.get("activity_poll_s")
        if heart_rate is not None and not isinstance(heart_rate, bool):
            self._send_json(400, {"ok": False, "error": "heart_rate must be true or false"})
            return
        if poll is not None and (
            isinstance(poll, bool) or not isinstance(poll, (int, float)) or not MIN_POLL_S <= poll <= MAX_POLL_S
        ):
            self._send_json(
                400,
                {"ok": False, "error": f"activity_poll_s must be a number from {MIN_POLL_S:g} to {MAX_POLL_S:g}"},
            )
            return
        state = self.server.manager.set_live(heart_rate=heart_rate, activity_poll_s=poll)
        self._send_json(200, self._payload(state))

    def _status_payload(self) -> dict:
        status = self.server.manager.status()
        status["bridge_version"] = BRIDGE_VERSION
        status["boot_id"] = BOOT_ID
        status["generated_at"] = timestamp()
        status["ok"] = True
        return status

    # -- HTTP verbs ------------------------------------------------------------

    def do_GET(self) -> None:  # noqa: N802 - stdlib naming
        self._handle()

    def do_POST(self) -> None:  # noqa: N802 - stdlib naming
        try:
            length = int(self.headers.get("Content-Length") or 0)
        except ValueError:
            self._send_json(400, {"ok": False, "error": "invalid Content-Length"})
            return
        if length < 0:
            self._send_json(400, {"ok": False, "error": "invalid Content-Length"})
            return
        if length > MAX_REQUEST_BODY:
            self._send_json(413, {"ok": False, "error": "request body is too large"})
            return
        body = self.rfile.read(length) if length else b""
        self._handle(body=body)

    def do_OPTIONS(self) -> None:  # noqa: N802 - stdlib naming
        self._handle(authorized_required=False)


def parse_args(argv: list[str] | None = None) -> argparse.Namespace:
    parser = argparse.ArgumentParser(
        prog="python -m bridge",
        description="Local HTTP bridge between the Oraimo Watch 6R SDK and the dashboard extension.",
    )
    parser.add_argument("--port", type=int, default=DEFAULT_PORT, help=f"local port (default {DEFAULT_PORT})")
    parser.add_argument("--token", help="explicit bridge token (default: generated and persisted)")
    parser.add_argument(
        "--token-file",
        type=Path,
        default=DEFAULT_TOKEN_FILE,
        help=f"where the token is stored (default {DEFAULT_TOKEN_FILE})",
    )
    parser.add_argument(
        "--origin",
        help=(
            "pin the exact Chrome extension origin; defaults to "
            f"{DEFAULT_ORIGIN_FILE} or {DEFAULT_EXTENSION_ORIGIN}"
        ),
    )
    parser.add_argument("--scan-timeout", type=float, default=12.0, help="BLE scan window seconds")
    parser.add_argument(
        "--activity-poll",
        type=float,
        default=None,
        metavar="SECONDS",
        help=f"how often to read steps from the watch (default 3, range {MIN_POLL_S:g}-{MAX_POLL_S:g})",
    )
    parser.add_argument(
        "--no-live-hr",
        action="store_true",
        help=(
            "do not keep the watch's heart-rate sensor running; heart rate is then only "
            "measured on request (FETCH_HEART_RATE). Live mode costs some watch battery."
        ),
    )
    parser.add_argument(
        "--hr-start",
        type=parse_hex_bytes,
        default=None,
        metavar="HEX",
        help="payload bytes for the heart-rate start trigger, e.g. 01 (default 01; confirm with fetch_probe.py)",
    )
    parser.add_argument(
        "--hr-stop",
        type=parse_hex_bytes,
        default=None,
        metavar="HEX",
        help="payload bytes for the heart-rate stop trigger, e.g. 00 (default 00)",
    )
    parser.add_argument(
        "--discord-client-id",
        help=(
            "Discord application client ID for Rich Presence; defaults to "
            f"{DEFAULT_CLIENT_ID_FILE} if present"
        ),
    )
    parser.add_argument(
        "--no-discord",
        action="store_true",
        help="disable Discord Rich Presence even when a client ID is configured",
    )
    parser.add_argument(
        "--public-url",
        default=DEFAULT_PUBLIC_URL,
        help=f"where to publish the live heart rate and steps (default {DEFAULT_PUBLIC_URL})",
    )
    parser.add_argument(
        "--no-public",
        action="store_true",
        help=f"never publish to the portfolio site, even when {DEFAULT_PUBLIC_SECRET_FILE.name} exists",
    )
    return parser.parse_args(argv)


async def run_bridge(args: argparse.Namespace) -> None:
    snapshot, history, diagnostics = SnapshotStore(), HistoryStore(), DiagnosticsStore()
    commands = CommandStore()
    discord_client_id = (
        None if args.no_discord else load_client_id(DEFAULT_CLIENT_ID_FILE, args.discord_client_id)
    )
    presence = DiscordPresenceService(discord_client_id) if discord_client_id else None
    public_secret = None if args.no_public else load_public_secret(DEFAULT_PUBLIC_SECRET_FILE)
    publisher = PublicPublisher(args.public_url, public_secret) if public_secret else None
    listeners = PresenceFanout(presence, publisher)   # WatchManager calls one presence object
    live_settings = LiveSettings(heart_rate=not args.no_live_hr)
    if args.activity_poll is not None:
        live_settings.set_poll_interval(args.activity_poll)
    heart_rate_trigger = {}
    if args.hr_start is not None:
        heart_rate_trigger["start"] = args.hr_start
    if args.hr_stop is not None:
        heart_rate_trigger["stop"] = args.hr_stop
    manager = WatchManager(
        snapshot,
        history,
        diagnostics,
        scan_timeout=args.scan_timeout,
        command_store=commands,
        presence=listeners,
        live_settings=live_settings,
        heart_rate_trigger=heart_rate_trigger,
    )
    token = load_or_create_token(args.token_file, args.token)
    allowed_origin = load_extension_origin(DEFAULT_ORIGIN_FILE, args.origin)

    server = BridgeServer(
        ("127.0.0.1", args.port),
        token,
        manager,
        (snapshot, history, diagnostics),
        allowed_origin=allowed_origin,
        command_store=commands,
    )

    print(f"Oraimo Watch 6R bridge v{BRIDGE_VERSION}")
    print(f"  HTTP:  http://127.0.0.1:{args.port}  (loopback only)")
    print(f"  Token: {token}")
    if args.token_file == DEFAULT_TOKEN_FILE and not args.token:
        print(f"         (stored in {args.token_file})")
    if allowed_origin:
        print(f"  CORS:  {allowed_origin}")
    else:
        print(f"  CORS:  {allowed_origin}")
    print(
        "  Live: steps polled every "
        f"{live_settings.activity_poll_s:g}s; heart rate "
        + ("kept running (use --no-live-hr to turn off)" if live_settings.heart_rate else "on request only")
    )
    print("  Writes: only the heart-rate start/stop trigger. No settings, vendor or firmware commands.")
    if presence is not None:
        print(f"  Discord RPC: enabled (client ID {discord_client_id})")
    else:
        print("  Discord RPC: disabled (no client ID configured)")
    if publisher is not None:
        print(f"  Public status: enabled, publishing to {args.public_url} (outbound only)")
    else:
        print(f"  Public status: disabled ({DEFAULT_PUBLIC_SECRET_FILE.name} not found)" if not args.no_public else "  Public status: disabled (--no-public)")
    print("Press Ctrl+C to stop.")

    manager.start()
    if presence is not None:
        presence.start()
    if publisher is not None:
        publisher.start()
    thread = threading.Thread(target=server.serve_forever, name="bridge-http", daemon=True)
    thread.start()

    loop = asyncio.get_running_loop()
    stop = asyncio.Event()
    restart = {"requested": False}

    def request_restart() -> None:   # called from the HTTP thread
        restart["requested"] = True
        loop.call_soon_threadsafe(stop.set)

    server.request_restart = request_restart
    try:
        await stop.wait()  # run until interrupted or a restart is requested
    finally:
        if presence is not None:
            presence.stop()
        if publisher is not None:
            publisher.stop()
        await manager.stop()
        server.shutdown()
        server.server_close()

    if restart["requested"]:   # Ctrl+C raises instead, so it never relaunches
        print("Restarting the bridge...")
        relaunch_bridge()


def main(argv: list[str] | None = None) -> None:
    args = parse_args(argv)
    if not (0 < args.port < 65536):
        print(f"invalid port: {args.port}", file=sys.stderr)
        raise SystemExit(2)
    try:
        asyncio.run(run_bridge(args))
    except KeyboardInterrupt:
        print("\nBridge stopped.")


if __name__ == "__main__":
    main()
