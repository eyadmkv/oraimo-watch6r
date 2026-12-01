"""Hardware-independent tests for the live-update engine (bridge/live.py)."""

import asyncio
import unittest

from bridge.live import (
    HR_RETRIGGER_MAX_S,
    HeartRateUnavailable,
    LiveMonitor,
    LiveSettings,
    plausible_bpm,
)


class FakeClient:
    def __init__(self):
        self.is_connected = True
        self.starts = 0
        self.stops = 0
        self.start_error = None

    async def start_heart_rate_measurement(self):
        if self.start_error is not None:
            raise self.start_error
        self.starts += 1

    async def stop_heart_rate_measurement(self):
        self.stops += 1


class ReadOnlyClient:
    """A client with no trigger support (e.g. an older SDK object)."""

    is_connected = True


class Clock:
    def __init__(self):
        self.now = 0.0

    def __call__(self):
        return self.now


def make_monitor(client=None, *, settings=None, clock=None, read_activity=None, applied=None):
    events = []
    applied = applied if applied is not None else []

    async def default_read():
        return "activity"

    monitor = LiveMonitor(
        client or FakeClient(),
        settings or LiveSettings(heart_rate=False),
        read_activity=read_activity or default_read,
        apply_activity=applied.append,
        record_event=lambda event, detail: events.append((event, detail)),
        **({"clock": clock} if clock else {}),
    )
    return monitor, events, applied


class PlausibleBpmTests(unittest.TestCase):
    def test_only_real_readings_pass(self):
        self.assertTrue(plausible_bpm(72))
        for value in (0, 1, 29, 241, 255, None, True, 72.5):
            self.assertFalse(plausible_bpm(value), value)


class HeartRateFetchTests(unittest.IsolatedAsyncioTestCase):
    async def test_note_ignores_zero_readings(self):
        monitor, _, _ = make_monitor()
        self.assertFalse(monitor.note_heart_rate(0))
        self.assertTrue(monitor.note_heart_rate(64))

    async def test_fetch_triggers_sensor_and_returns_first_real_reading(self):
        client = FakeClient()
        monitor, _, _ = make_monitor(client)
        loop = asyncio.get_running_loop()
        loop.call_later(0.02, monitor.note_heart_rate, 0)    # "measuring" placeholder
        loop.call_later(0.05, monitor.note_heart_rate, 72)
        result = await monitor.fetch_heart_rate(timeout=2)
        self.assertEqual(result["heart_rate_bpm"], 72)
        self.assertFalse(result["reused_recent_reading"])
        self.assertEqual(client.starts, 1)
        self.assertEqual(client.stops, 1, "on-demand mode stops the sensor afterwards to save battery")

    async def test_fetch_reuses_a_just_received_reading(self):
        client = FakeClient()
        monitor, _, _ = make_monitor(client)
        monitor.note_heart_rate(70)
        result = await monitor.fetch_heart_rate(timeout=1)
        self.assertEqual(result["heart_rate_bpm"], 70)
        self.assertTrue(result["reused_recent_reading"])
        self.assertEqual(client.starts, 0)

    async def test_fetch_times_out_with_actionable_error(self):
        client = FakeClient()
        monitor, _, _ = make_monitor(client)
        with self.assertRaises(HeartRateUnavailable) as caught:
            await monitor.fetch_heart_rate(timeout=0.05)
        self.assertIn("No heart-rate reading", str(caught.exception))
        self.assertEqual(client.starts, 1)
        self.assertEqual(client.stops, 1)

    async def test_live_mode_leaves_sensor_running_after_fetch(self):
        client = FakeClient()
        monitor, _, _ = make_monitor(client, settings=LiveSettings(heart_rate=True))
        asyncio.get_running_loop().call_later(0.02, monitor.note_heart_rate, 80)
        await monitor.fetch_heart_rate(timeout=2)
        self.assertEqual(client.stops, 0)

    async def test_shutdown_stops_a_running_measurement(self):
        client = FakeClient()
        monitor, _, _ = make_monitor(client, settings=LiveSettings(heart_rate=True))
        asyncio.get_running_loop().call_later(0.02, monitor.note_heart_rate, 80)
        await monitor.fetch_heart_rate(timeout=2)
        await monitor.shutdown()
        self.assertEqual(client.stops, 1)

    async def test_client_without_trigger_support_is_reported_not_crashed(self):
        monitor, _, _ = make_monitor(ReadOnlyClient())
        with self.assertRaises(HeartRateUnavailable):
            await monitor.fetch_heart_rate(timeout=0.05)
        self.assertEqual(monitor.state()["heart_rate_state"], "unsupported")
        await asyncio.wait_for(monitor.heart_rate_loop(), timeout=1)  # returns immediately


class LiveHeartRateKeepAliveTests(unittest.IsolatedAsyncioTestCase):
    async def test_no_retrigger_while_readings_flow(self):
        clock = Clock()
        client = FakeClient()
        monitor, _, _ = make_monitor(client, settings=LiveSettings(heart_rate=True), clock=clock)
        monitor.note_heart_rate(75)
        clock.now = 10
        await monitor._maybe_trigger()
        self.assertEqual(client.starts, 0)

    async def test_retriggers_after_readings_go_quiet(self):
        clock = Clock()
        client = FakeClient()
        monitor, _, _ = make_monitor(client, settings=LiveSettings(heart_rate=True), clock=clock)
        monitor.note_heart_rate(75)
        clock.now = 25
        await monitor._maybe_trigger()
        self.assertEqual(client.starts, 1)

    async def test_backs_off_when_the_watch_never_answers(self):
        clock = Clock()
        client = FakeClient()
        monitor, _, _ = make_monitor(client, settings=LiveSettings(heart_rate=True), clock=clock)

        await monitor._maybe_trigger()                  # t=0: first trigger
        self.assertEqual(client.starts, 1)
        clock.now = 14.9
        await monitor._maybe_trigger()                  # still inside the 15s window
        self.assertEqual(client.starts, 1)
        clock.now = 15
        await monitor._maybe_trigger()                  # second trigger
        self.assertEqual(client.starts, 2)
        clock.now = 44.9
        await monitor._maybe_trigger()                  # window is now 30s
        self.assertEqual(client.starts, 2)
        clock.now = 45
        await monitor._maybe_trigger()
        self.assertEqual(client.starts, 3)
        self.assertEqual(monitor.state()["heart_rate_state"], "no-response")
        self.assertIsNotNone(monitor.state()["heart_rate_hint"])

        for _ in range(10):                             # window grows but is capped
            clock.now += HR_RETRIGGER_MAX_S
            await monitor._maybe_trigger()
        self.assertEqual(client.starts, 13)

    async def test_a_real_reading_resets_the_backoff(self):
        clock = Clock()
        client = FakeClient()
        monitor, _, _ = make_monitor(client, settings=LiveSettings(heart_rate=True), clock=clock)
        await monitor._maybe_trigger()
        clock.now = 15
        await monitor._maybe_trigger()
        self.assertEqual(monitor.state()["heart_rate_state"], "no-response")
        monitor.note_heart_rate(77)
        self.assertEqual(monitor.state()["heart_rate_state"], "streaming")
        self.assertEqual(monitor.state()["heart_rate_triggers_without_sample"], 0)

    async def test_trigger_failure_is_recorded_and_never_raised(self):
        clock = Clock()
        client = FakeClient()
        client.start_error = RuntimeError("GATT write failed")
        monitor, events, _ = make_monitor(client, settings=LiveSettings(heart_rate=True), clock=clock)
        await monitor._maybe_trigger()
        self.assertEqual([event for event, _ in events], ["heart-rate-trigger-failed"])
        self.assertIn("GATT write failed", events[0][1])

    async def test_loop_triggers_then_stops_the_sensor_when_live_is_turned_off(self):
        client = FakeClient()
        settings = LiveSettings(heart_rate=True, first_trigger_delay_s=0)
        monitor, _, _ = make_monitor(client, settings=settings)
        task = asyncio.create_task(monitor.heart_rate_loop())
        try:
            for _ in range(100):
                if client.starts:
                    break
                await asyncio.sleep(0.02)
            self.assertEqual(client.starts, 1)
            settings.heart_rate = False
            for _ in range(150):
                if client.stops:
                    break
                await asyncio.sleep(0.02)
            self.assertEqual(client.stops, 1)
        finally:
            task.cancel()
            await asyncio.gather(task, return_exceptions=True)


class ActivityPollingTests(unittest.IsolatedAsyncioTestCase):
    async def test_poll_once_reads_and_applies(self):
        monitor, _, applied = make_monitor()
        await monitor.poll_activity_once()
        self.assertEqual(applied, ["activity"])
        self.assertIsNotNone(monitor.state()["activity_last_poll_age_s"])

    async def test_loop_keeps_polling_after_a_failed_read(self):
        reads = []

        async def flaky_read():
            reads.append(1)
            if len(reads) == 1:
                raise RuntimeError("GATT read failed")
            return "activity"

        settings = LiveSettings(heart_rate=False, activity_poll_s=0.01, first_poll_delay_s=0)
        monitor, events, applied = make_monitor(settings=settings, read_activity=flaky_read)
        task = asyncio.create_task(monitor.activity_loop())
        try:
            for _ in range(100):
                if len(applied) >= 2:
                    break
                await asyncio.sleep(0.01)
        finally:
            task.cancel()
            await asyncio.gather(task, return_exceptions=True)
        self.assertGreaterEqual(len(applied), 2)
        self.assertEqual([event for event, _ in events], ["activity-poll-failed"])
        self.assertEqual(monitor.state()["activity_poll_failures"], 0, "a good read clears the failure count")

    async def test_loop_ends_when_the_watch_disconnects(self):
        client = FakeClient()
        settings = LiveSettings(heart_rate=False, activity_poll_s=0.01, first_poll_delay_s=0)
        monitor, _, _ = make_monitor(client, settings=settings)
        client.is_connected = False
        await asyncio.wait_for(monitor.activity_loop(), timeout=1)

    def test_poll_interval_is_clamped(self):
        settings = LiveSettings()
        settings.set_poll_interval(0.01)
        self.assertEqual(settings.activity_poll_s, 1.0)
        settings.set_poll_interval(9999)
        self.assertEqual(settings.activity_poll_s, 60.0)


if __name__ == "__main__":
    unittest.main()
