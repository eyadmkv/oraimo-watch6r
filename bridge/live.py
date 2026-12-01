"""Live-update engine: keeps steps and heart rate fresh without waiting for the watch.

The watch only *pushes* heart rate while a measurement is running, and it can be
slow (or silent) about pushing steps. A bridge that merely listens therefore
ends up "waiting until the watch updates". This module makes the bridge pull:

- ``activity_loop``   polls the FEE1 activity characteristic every few seconds.
- ``heart_rate_loop`` while live heart rate is on, (re)starts the watch's own
  sensor whenever readings stop arriving, backing off if it never answers.
- ``fetch_heart_rate`` the on-demand "measure now and tell me" command.

One ``LiveMonitor`` exists per BLE connection. Everything it needs from the rest
of the bridge is injected, so it is exercised in tests without any hardware.
"""

from __future__ import annotations

import asyncio
import time
from dataclasses import dataclass
from typing import Any, Awaitable, Callable

ACTIVITY_POLL_S = 3.0
ACTIVITY_FIRST_POLL_DELAY_S = 1.0
MIN_POLL_S = 1.0
MAX_POLL_S = 60.0

HR_FETCH_TIMEOUT_S = 25.0
HR_FRESH_ENOUGH_S = 5.0        # a fetch reuses a sample this young instead of re-measuring
HR_STALE_AFTER_S = 20.0        # live mode re-triggers once readings have been quiet this long
HR_RETRIGGER_MIN_S = 15.0      # first retry delay when the watch does not answer a trigger
HR_RETRIGGER_MAX_S = 120.0     # back-off cap (protects the battery if the sensor never answers)
HR_FIRST_TRIGGER_DELAY_S = 2.0
HR_STOP_TIMEOUT_S = 5.0
HR_MIN_BPM = 30
HR_MAX_BPM = 240


class HeartRateUnavailable(Exception):
    """The watch did not produce a heart-rate reading in time."""


def plausible_bpm(bpm: Any) -> bool:
    """Real readings only: 0 means "no measurement yet" and must never be shown."""
    return isinstance(bpm, int) and not isinstance(bpm, bool) and HR_MIN_BPM <= bpm <= HR_MAX_BPM


@dataclass
class LiveSettings:
    """Mutable settings shared with the HTTP API; they survive reconnects."""

    heart_rate: bool = True
    activity_poll_s: float = ACTIVITY_POLL_S
    first_poll_delay_s: float = ACTIVITY_FIRST_POLL_DELAY_S
    first_trigger_delay_s: float = HR_FIRST_TRIGGER_DELAY_S

    def set_poll_interval(self, seconds: float) -> None:
        self.activity_poll_s = max(MIN_POLL_S, min(MAX_POLL_S, float(seconds)))

    def as_dict(self) -> dict:
        return {"heart_rate": self.heart_rate, "activity_poll_s": self.activity_poll_s}


class LiveMonitor:
    def __init__(
        self,
        client: Any,
        settings: LiveSettings,
        *,
        read_activity: Callable[[], Awaitable[Any]],
        apply_activity: Callable[[Any], None],
        record_event: Callable[[str, str | None], None],
        clock: Callable[[], float] = time.monotonic,
    ) -> None:
        self._client = client
        self._settings = settings
        self._read_activity = read_activity
        self._apply_activity = apply_activity
        self._record = record_event
        self._clock = clock

        self._waiters: list[asyncio.Future] = []
        self._last_bpm: int | None = None
        self._last_sample_at: float | None = None
        self._last_trigger_at: float | None = None
        self._triggers_without_sample = 0
        self._trigger_failures = 0
        self._measuring = False

        self._poll_failures = 0
        self._last_poll_ok_at: float | None = None

        self._hr_supported = hasattr(client, "start_heart_rate_measurement") and hasattr(
            client, "stop_heart_rate_measurement"
        )

    # -- heart rate ----------------------------------------------------------

    def note_heart_rate(self, bpm: Any) -> bool:
        """Called for every heart-rate notification. Returns False for non-readings."""
        if not plausible_bpm(bpm):
            return False
        self._last_bpm = bpm
        self._last_sample_at = self._clock()
        self._triggers_without_sample = 0
        for waiter in self._waiters:
            if not waiter.done():
                waiter.set_result(bpm)
        return True

    async def _trigger(self) -> None:
        self._last_trigger_at = self._clock()
        self._triggers_without_sample += 1
        await self._client.start_heart_rate_measurement()
        self._measuring = True

    async def _stop_quietly(self) -> None:
        if not self._measuring:
            return
        self._measuring = False
        try:
            await asyncio.wait_for(self._client.stop_heart_rate_measurement(), HR_STOP_TIMEOUT_S)
        except asyncio.CancelledError:
            raise
        except Exception as exc:
            self._record("heart-rate-stop-failed", f"{type(exc).__name__}: {exc}")

    async def fetch_heart_rate(self, timeout: float = HR_FETCH_TIMEOUT_S) -> dict:
        """Measure now: start the sensor, wait for the first real reading, return it."""
        if not self._hr_supported:
            raise HeartRateUnavailable("this watch client cannot trigger heart-rate measurements")

        started = self._clock()
        if (
            self._last_bpm is not None
            and self._last_sample_at is not None
            and started - self._last_sample_at <= HR_FRESH_ENOUGH_S
        ):
            return self._hr_result(self._last_bpm, started, reused=True)

        waiter: asyncio.Future = asyncio.get_running_loop().create_future()
        self._waiters.append(waiter)
        try:
            await self._trigger()
            try:
                bpm = await asyncio.wait_for(waiter, timeout)
            except asyncio.TimeoutError:
                raise HeartRateUnavailable(
                    f"No heart-rate reading within {timeout:g} seconds. Wear the watch snugly "
                    "and keep still; if this keeps happening, run fetch_probe.py to confirm the "
                    "trigger payload for this watch."
                ) from None
            return self._hr_result(bpm, started, reused=False)
        finally:
            if waiter in self._waiters:
                self._waiters.remove(waiter)
            if not self._settings.heart_rate:
                await self._stop_quietly()

    def _hr_result(self, bpm: int, started: float, *, reused: bool) -> dict:
        from .store import timestamp

        return {
            "heart_rate_bpm": bpm,
            "heart_rate_measured_at": timestamp()["iso"],
            "measurement_seconds": round(self._clock() - started, 1),
            "reused_recent_reading": reused,
            "source_characteristic": "00002a37-0000-1000-8000-00805f9b34fb",
        }

    async def _maybe_trigger(self) -> None:
        now = self._clock()
        quiet = float("inf") if self._last_sample_at is None else now - self._last_sample_at
        if quiet < HR_STALE_AFTER_S:
            return  # readings are flowing; leave the sensor alone
        if self._last_trigger_at is not None:
            backoff = min(
                HR_RETRIGGER_MIN_S * (2 ** max(0, self._triggers_without_sample - 1)),
                HR_RETRIGGER_MAX_S,
            )
            if now - self._last_trigger_at < backoff:
                return
        try:
            await self._trigger()
        except asyncio.CancelledError:
            raise
        except Exception as exc:
            self._trigger_failures += 1
            if self._trigger_failures in (1, 10) or self._trigger_failures % 100 == 0:
                self._record(
                    "heart-rate-trigger-failed",
                    f"{type(exc).__name__}: {exc} (x{self._trigger_failures})",
                )

    async def heart_rate_loop(self) -> None:
        """Keep the watch's sensor running while live heart rate is enabled."""
        if not self._hr_supported:
            return
        await asyncio.sleep(self._settings.first_trigger_delay_s)
        while self._client.is_connected:
            if self._settings.heart_rate:
                await self._maybe_trigger()
            elif self._measuring:
                await self._stop_quietly()
            await asyncio.sleep(1.0)

    # -- steps / activity ----------------------------------------------------

    async def poll_activity_once(self) -> Any:
        activity = await self._read_activity()
        self._apply_activity(activity)
        self._poll_failures = 0
        self._last_poll_ok_at = self._clock()
        return activity

    async def activity_loop(self) -> None:
        """Read FEE1 on a timer so steps stay fresh even when the watch pushes nothing."""
        await asyncio.sleep(self._settings.first_poll_delay_s)
        while self._client.is_connected:
            try:
                await self.poll_activity_once()
            except asyncio.CancelledError:
                raise
            except Exception as exc:
                self._poll_failures += 1
                if self._poll_failures in (1, 10) or self._poll_failures % 100 == 0:
                    self._record(
                        "activity-poll-failed",
                        f"{type(exc).__name__}: {exc} (x{self._poll_failures})",
                    )
            await asyncio.sleep(self._settings.activity_poll_s)

    # -- lifecycle / reporting -----------------------------------------------

    async def shutdown(self) -> None:
        for waiter in self._waiters:
            if not waiter.done():
                waiter.cancel()
        if self._measuring and getattr(self._client, "is_connected", False):
            await self._stop_quietly()

    def state(self) -> dict:
        now = self._clock()
        sample_age = None if self._last_sample_at is None else round(now - self._last_sample_at, 1)
        poll_age = None if self._last_poll_ok_at is None else round(now - self._last_poll_ok_at, 1)
        if not self._hr_supported:
            hr_state = "unsupported"
        elif not self._settings.heart_rate:
            hr_state = "on-demand"
        elif sample_age is not None and sample_age < HR_STALE_AFTER_S:
            hr_state = "streaming"
        elif self._triggers_without_sample >= 2:
            hr_state = "no-response"
        else:
            hr_state = "starting"
        return {
            "heart_rate_state": hr_state,
            "heart_rate_sample_age_s": sample_age,
            "heart_rate_triggers_without_sample": self._triggers_without_sample,
            "heart_rate_hint": (
                "The watch is not answering the heart-rate trigger. Make sure it is worn "
                "snugly, then run fetch_probe.py to confirm the trigger payload."
                if hr_state == "no-response"
                else None
            ),
            "activity_poll_failures": self._poll_failures,
            "activity_last_poll_age_s": poll_age,
        }
