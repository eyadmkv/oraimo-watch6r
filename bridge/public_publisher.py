"""Optional, outbound-only: publishes the watch's latest heart rate and step count to the portfolio site.

The bridge still listens on 127.0.0.1 only. This module only makes an HTTPS POST *out*, and only when
``bridge/public_secret.txt`` exists. Each value is sent together with its age, so the site can refuse to
show a heart rate that is no longer live. If the bridge stops, the site's copy expires on its own.
"""

from __future__ import annotations

import json
import threading
import time
import urllib.error
import urllib.request
from pathlib import Path

DEFAULT_PUBLIC_URL = "https://eyadmkv.vercel.app/api/watch"
DEFAULT_PUBLIC_SECRET_FILE = Path(__file__).resolve().parent / "public_secret.txt"
PUSH_INTERVAL_S = 30.0         # a fixed timer, not one push per reading: steps are polled every few seconds
HEART_RATE_MAX_AGE_S = 300.0   # older than this is never sent
STEPS_MAX_AGE_S = 900.0        # a count is current while connected; this is how long it lasts after a drop


def load_public_secret(path: Path, explicit: str | None = None) -> str | None:
    """The shared secret from an explicit value or a git-ignored file; None disables publishing."""
    if explicit is not None:
        return explicit.strip() or None
    try:
        text = path.read_text(encoding="utf-8").strip()
    except FileNotFoundError:
        return None
    return text or None


class PublicPublisher:
    """Receives the same calls as the Discord presence service and posts a snapshot every interval."""

    def __init__(
        self,
        url: str,
        secret: str,
        *,
        interval_s: float = PUSH_INTERVAL_S,
        timeout_s: float = 10.0,
        clock=time.monotonic,
        send=None,
    ) -> None:
        self._url = url
        self._secret = secret
        self._interval = interval_s
        self._timeout = timeout_s
        self._clock = clock
        self._send = send or self._post
        self._lock = threading.Lock()
        self._stop = threading.Event()
        self._thread: threading.Thread | None = None
        self._connected = False
        self._heart_rate: int | None = None
        self._heart_rate_at = 0.0
        self._steps: int | None = None
        self._steps_at = 0.0
        self._last_ok: bool | None = None   # so only a change of outcome is reported

    # -- the presence interface WatchManager already calls ----------------------

    def set_bridge_state(self, state: str) -> None:
        with self._lock:
            self._connected = state == "connected"
            if not self._connected:
                self._heart_rate = None   # a sensor reading is only live while the watch is connected

    def update_heart_rate(self, bpm: int) -> None:
        with self._lock:
            self._heart_rate = bpm
            self._heart_rate_at = self._clock()

    def update_steps(self, steps: int) -> None:
        with self._lock:
            self._steps = steps
            self._steps_at = self._clock()

    # -- publishing --------------------------------------------------------------

    def build_payload(self) -> dict | None:
        """What to send now, or None when there is nothing live to say."""
        now = self._clock()
        with self._lock:
            if self._connected and self._steps is not None:
                self._steps_at = now   # connected means the count is current, even when it has not moved
            heart_rate, heart_age = self._heart_rate, now - self._heart_rate_at
            steps, steps_age = self._steps, now - self._steps_at
        if heart_rate is None or heart_age > HEART_RATE_MAX_AGE_S:
            heart_rate, heart_age = None, None
        if steps is None or steps_age > STEPS_MAX_AGE_S:
            steps, steps_age = None, None
        if heart_rate is None and steps is None:
            return None
        return {
            "heart_rate": heart_rate,
            "heart_rate_age_s": None if heart_age is None else round(heart_age, 1),
            "steps": steps,
            "steps_age_s": None if steps_age is None else round(steps_age, 1),
        }

    def start(self) -> None:
        if self._thread is None:
            self._thread = threading.Thread(target=self._run, name="bridge-public-push", daemon=True)
            self._thread.start()

    def stop(self) -> None:
        self._stop.set()

    def _run(self) -> None:
        while True:
            payload = self.build_payload()
            if payload is not None:
                self._push(payload)
            if self._stop.wait(self._interval):
                return

    def _push(self, payload: dict) -> None:
        try:
            self._send(payload)
        except Exception as exc:  # a failed push must never disturb the watch connection
            detail = f"HTTP {exc.code}" if isinstance(exc, urllib.error.HTTPError) else str(exc)
            self._report(False, detail)
        else:
            self._report(True, "")

    def _report(self, ok: bool, detail: str) -> None:
        if ok == self._last_ok:
            return
        self._last_ok = ok
        if ok:
            print(f"  Public status: publishing to {self._url}")
        else:
            print(f"  Public status: push failed ({detail}); will keep retrying")

    def _post(self, payload: dict) -> None:
        request = urllib.request.Request(
            self._url,
            data=json.dumps(payload).encode("utf-8"),
            method="POST",
            headers={
                "Content-Type": "application/json",
                "X-Secret": self._secret,
                "User-Agent": "watch6r-bridge/1.1",
            },
        )
        with urllib.request.urlopen(request, timeout=self._timeout):
            pass


class PresenceFanout:
    """Hands the presence calls WatchManager already makes to every listener (Discord, the publisher)."""

    def __init__(self, *listeners) -> None:
        self._listeners = [listener for listener in listeners if listener is not None]

    def set_bridge_state(self, state: str) -> None:
        self._each("set_bridge_state", state)

    def update_steps(self, steps: int) -> None:
        self._each("update_steps", steps)

    def update_heart_rate(self, bpm: int) -> None:
        self._each("update_heart_rate", bpm)

    def _each(self, name: str, *args) -> None:
        for listener in self._listeners:
            try:
                getattr(listener, name)(*args)
            except Exception:
                pass  # one listener failing must not stop the watch feed or the other listeners
