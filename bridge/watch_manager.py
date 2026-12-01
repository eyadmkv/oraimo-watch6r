"""Asyncio connection manager: keeps a WatchClient connected and feeds the stores.

Read-only by construction — it only ever calls the SDK's scan, read and
notification APIs. The scan function and client class are injectable so the
manager can be exercised without BLE hardware.
"""

from __future__ import annotations

import asyncio
import time
from typing import Any

from oraimo_watch6r.client import FEE3, WatchClient
from oraimo_watch6r.models import LiveActivity, StepCount
from .windows_media import (decode_media_event, send_media_key, play_find_phone_alert, stop_find_phone_alert, open_youtube)

from .store import (
    FEA1,
    FEE1,
    CommandStore,
    DiagnosticsStore,
    HistoryStore,
    SnapshotStore,
    bytes_hex,
    timestamp,
)
from oraimo_watch6r.exceptions import WatchNotConnectedError

from .live import (
    HR_FETCH_TIMEOUT_S,
    HeartRateUnavailable,
    LiveMonitor,
    LiveSettings,
    plausible_bpm,
)

BACKOFF_SCHEDULE_S = (2.0, 5.0, 10.0, 15.0, 30.0, 60.0)
SCAN_RETRY_S = 15.0
MAINTENANCE_INTERVAL_S = 60.0
HISTORY_REFRESH_CYCLES = 5
FETCH_STEPS_TIMEOUT_S = 15.0  # includes time queued behind a slow protocol query
SEND_MESSAGE_TIMEOUT_S = 10.0


class WatchManager:
    def __init__(
        self,
        snapshot: SnapshotStore,
        history: HistoryStore,
        diagnostics: DiagnosticsStore,
        *,
        scan_fn=None,
        client_class=WatchClient,
        scan_timeout: float = 12.0,
        command_store: CommandStore | None = None,
        fetch_steps_timeout: float = FETCH_STEPS_TIMEOUT_S,
        presence=None,
        live_settings: LiveSettings | None = None,
        fetch_heart_rate_timeout: float = HR_FETCH_TIMEOUT_S,
        heart_rate_trigger: dict | None = None,
    ) -> None:
        self.snapshot = snapshot
        self.history = history
        self.diagnostics = diagnostics
        self._scan_fn = scan_fn or WatchClient.scan
        self._client_class = client_class
        self._scan_timeout = scan_timeout
        self.commands = command_store or CommandStore()
        self._fetch_steps_timeout = fetch_steps_timeout
        self._presence = presence  # optional DiscordPresenceService-like object
        self._fetch_heart_rate_timeout = fetch_heart_rate_timeout
        self.live_settings = live_settings or LiveSettings()
        self._heart_rate_trigger = heart_rate_trigger or {}  # {"start": bytes, "stop": bytes}
        self._live: LiveMonitor | None = None
        # Serializes FEE1 reads from the poller and from fetch commands.
        self._activity_lock = asyncio.Lock()
        self._inflight_commands: set[asyncio.Task] = set()

        self.state = "stopped"
        self.detail: str | None = None
        self.watch_name: str | None = None
        self.watch_address: str | None = None
        self.last_error: str | None = None
        self.connected_since: dict | None = None
        self.protocol_channel_error: str | None = None

        self._task: asyncio.Task | None = None
        self._command_task: asyncio.Task | None = None
        self._loop: asyncio.AbstractEventLoop | None = None
        self._command_queue: asyncio.Queue[str] | None = None
        self._command_idle = asyncio.Event()
        self._command_idle.set()
        self._active_client: WatchClient | None = None
        self._last_media_event: tuple[str, float] | None = None
        self._stop = asyncio.Event()
        self._reconnect = asyncio.Event()
        self._last_device: Any | None = None

    def _on_packet(self, uuid: str, payload: bytes, direction: str) -> None:
        self.diagnostics.record_packet(
            uuid,
            bytes_hex(payload) or "",
            direction=direction,
        )

        action = decode_media_event(uuid, payload, direction)
        if action is None:
            return

        now = time.monotonic()
        previous = self._last_media_event

        if previous is not None:
            previous_action, previous_time = previous
            if previous_action == action and now - previous_time < 0.4:
                return

        self._last_media_event = (action, now)

        try:
            if action == "remote_camera":
                succeeded = open_youtube()
            elif action == "find_phone":
                succeeded = play_find_phone_alert()
            elif action == "stop_find_phone":
                succeeded = stop_find_phone_alert()
            else:
                succeeded = send_media_key(action)

            if succeeded:
                self.diagnostics.record_connection_event(
                    "media-control",
                    f"Watch action: {action}",
                )
            else:
                self.diagnostics.record_connection_event(
                    "media-control-unavailable",
                    f"Could not perform Windows media action: {action}",
                )
        except Exception as exc:
            self.diagnostics.record_connection_event(
                "media-control-failed",
                f"{action}: {exc}",
            )

    # -- lifecycle -----------------------------------------------------------

    def start(self) -> None:
        if self._task is None or self._task.done():
            self._loop = asyncio.get_running_loop()
            self._command_queue = asyncio.Queue()
            self._stop.clear()
            self._reconnect.clear()
            self._set_state("scanning", "starting")
            self._command_task = self._loop.create_task(self._run_command_queue())
            self._task = asyncio.get_running_loop().create_task(self._run())

    async def stop(self) -> None:
        self._stop.set()
        self._reconnect.set()
        for task in list(self._inflight_commands):
            task.cancel()  # a heart-rate fetch can wait ~25 s; do not hold shutdown for it
        if self._task is not None:
            await asyncio.gather(self._task, return_exceptions=True)
            self._task = None
        if self._command_task is not None:
            self._command_task.cancel()
            await asyncio.gather(self._command_task, return_exceptions=True)
            self._command_task = None
        self._loop = None
        self._command_queue = None
        self._set_state("stopped")

    async def _inspect_gatt_on_loop(self) -> dict:
        client = self._active_client
        if client is None or not client.is_connected:
            raise WatchNotConnectedError("the watch is not connected")
        return await client.inspect_gatt()

    def inspect_gatt(self, timeout: float = 8.0) -> dict:
        loop = self._loop
        if loop is None or loop.is_closed():
            raise WatchNotConnectedError("the bridge connection worker is not running")

        future = asyncio.run_coroutine_threadsafe(self._inspect_gatt_on_loop(), loop)
        try:
            return future.result(timeout=timeout)
        except TimeoutError:
            future.cancel()
            raise

    def submit_fetch_steps(self) -> dict:
        return self._submit("FETCH_STEPS")

    def submit_fetch_heart_rate(self) -> dict:
        return self._submit("FETCH_HEART_RATE")

    def submit_query_display_functions(self) -> dict:
        return self._submit("QUERY_DISPLAY_FUNCTIONS")

    def submit_send_message(self, message: str, icon_type: int = 0x01) -> dict:
        if not isinstance(message, str):
            raise TypeError("message must be a string")
        return self._submit(
            "SEND_MESSAGE",
            params={"message": message, "icon_type": icon_type},
        )

    def set_live(
        self,
        *,
        heart_rate: bool | None = None,
        activity_poll_s: float | None = None,
    ) -> dict:
        """Change live-update behaviour; takes effect within a second, no reconnect."""
        if heart_rate is not None:
            self.live_settings.heart_rate = bool(heart_rate)
        if activity_poll_s is not None:
            self.live_settings.set_poll_interval(activity_poll_s)
        return self.live_state()

    def live_state(self) -> dict:
        state = self.live_settings.as_dict()
        live = self._live
        if live is not None:
            state.update(live.state())
        else:
            state.update({"heart_rate_state": "disconnected", "heart_rate_hint": None})
        return state

    def _submit(self, command_type: str, *, params: dict | None = None) -> dict:
        command = self.commands.create(command_type, params=params)
        loop = self._loop
        queue = self._command_queue
        if loop is None or loop.is_closed() or queue is None:
            return self.commands.update(
                command["command_id"],
                "failed",
                error="The bridge command worker is not running.",
            )
        loop.call_soon_threadsafe(queue.put_nowait, command["command_id"])
        return command

    def request_reconnect(self) -> None:
        """Force the current connection attempt (or live connection) to restart."""
        self._reconnect.set()

    def status(self) -> dict:
        return {
            "state": self.state,
            "detail": self.detail,
            "watch_name": self.watch_name,
            "watch_address": self.watch_address,
            "last_error": self.last_error,
            "connected_since": self.connected_since,
            "protocol_channel_error": self.protocol_channel_error,
            "live": self.live_state(),
        }

    # -- internals -----------------------------------------------------------

    def _set_state(self, state: str, detail: str | None = None) -> None:
        self.state = state
        self.detail = detail
        if self._presence is not None:
            self._presence.set_bridge_state(state)
        if state == "connected":
            from .store import timestamp

            self.connected_since = timestamp()
            self.last_error = None
            self.diagnostics.record_connection_event("connected", detail)
        elif state in ("error", "reconnecting", "no-watch-found") and detail:
            self.last_error = detail

    async def _sleep_or_interrupt(self, seconds: float) -> None:
        """Sleep, returning early when stop or reconnect is requested."""
        deadline = asyncio.get_running_loop().time() + seconds
        while asyncio.get_running_loop().time() < deadline:
            if self._stop.is_set() or self._reconnect.is_set():
                return
            await asyncio.sleep(min(0.25, max(0.0, deadline - asyncio.get_running_loop().time())))

    async def _run(self) -> None:
        backoff_index = 0
        while not self._stop.is_set():
            reconnect_requested = self._reconnect.is_set()
            if reconnect_requested:
                self._reconnect.clear()
                backoff_index = 0

            try:
                if reconnect_requested and self._last_device is not None:
                    device = self._last_device
                else:
                    self._set_state("scanning")
                    devices = await self._scan_fn(timeout=self._scan_timeout)
                    if not devices:
                        self._set_state("no-watch-found", "scan found no matching watch")
                        await self._sleep_or_interrupt(SCAN_RETRY_S)
                        continue
                    device = devices[0]
                self._last_device = device

                self._set_state("connecting", device.name)
                client = self._client_class(device)
                set_packet_hook = getattr(client, "set_packet_hook", None)
                if callable(set_packet_hook):
                    set_packet_hook(self._on_packet)
                await client.connect()
                configure = getattr(client, "configure_heart_rate_trigger", None)
                if configure is not None and self._heart_rate_trigger:
                    configure(**self._heart_rate_trigger)
                self._live = LiveMonitor(
                    client,
                    self.live_settings,
                    read_activity=lambda: self._locked_activity_read(client),
                    apply_activity=self._apply_polled_activity,
                    record_event=self.diagnostics.record_connection_event,
                )
                self._active_client = client
                self.protocol_channel_error = None
                backoff_index = 0
                self.watch_name = device.name
                self.watch_address = device.address
                self._set_state("connected", device.name)

                try:
                    # Streams and live polling start immediately; the slow history
                    # download runs alongside them instead of in front of them.
                    await self._run_streams(client)
                finally:
                    live, self._live = self._live, None
                    self._active_client = None
                    for task in list(self._inflight_commands):
                        task.cancel()
                    await asyncio.gather(*self._inflight_commands, return_exceptions=True)
                    await self._command_idle.wait()
                    if live is not None:
                        await live.shutdown()  # stop the heart-rate sensor if we started it
                    try:
                        await client.disconnect()
                    except Exception:
                        pass

                if self._stop.is_set():
                    break
                self._set_state("reconnecting", "connection ended")
                await self._sleep_or_interrupt(BACKOFF_SCHEDULE_S[0])
            except asyncio.CancelledError:
                raise
            except Exception as exc:
                self._set_state("error", str(exc))
                self.diagnostics.record_connection_event("connection-failed", str(exc))
                delay = BACKOFF_SCHEDULE_S[min(backoff_index, len(BACKOFF_SCHEDULE_S) - 1)]
                backoff_index += 1
                await self._sleep_or_interrupt(delay)

        self._set_state("stopped")

    async def _run_command_queue(self) -> None:
        """Dispatch queued commands, each as its own task.

        Steps reads are serialized by ``_activity_lock``. A heart-rate fetch spends
        most of its time waiting for the sensor, so it must not hold up the queue.
        """
        queue = self._command_queue
        if queue is None:
            return
        while not self._stop.is_set():
            command_id = await queue.get()
            try:
                self._command_idle.clear()
                task = asyncio.get_running_loop().create_task(self._execute_command(command_id))
                self._inflight_commands.add(task)
                task.add_done_callback(self._command_finished)
            finally:
                queue.task_done()

    def _command_finished(self, task: asyncio.Task) -> None:
        self._inflight_commands.discard(task)
        if not self._inflight_commands:
            self._command_idle.set()

    async def _execute_command(self, command_id: str) -> None:
        command = self.commands.get(command_id)
        command_type = command["type"] if command else None
        try:
            client = self._active_client
            if client is None or not client.is_connected:
                self.commands.update(
                    command_id,
                    "failed",
                    error=f"Watch is not connected (bridge state: {self.state}).",
                )
                return
            self.commands.update(command_id, "running")
            if command_type == "FETCH_HEART_RATE":
                await self._fetch_heart_rate(command_id)
            elif command_type == "QUERY_DISPLAY_FUNCTIONS":
                await self._query_display_functions(command_id, client)
            elif command_type == "SEND_MESSAGE":
                await self._send_message(
                    command_id,
                    client,
                    command.get("params") or {},
                )
            else:
                await self._fetch_steps(command_id, client)
        except asyncio.CancelledError:
            try:
                self.commands.update(
                    command_id,
                    "failed",
                    error="The watch disconnected or the bridge stopped before the command finished.",
                )
            except (KeyError, ValueError):
                pass
            raise

    async def _query_display_functions(self, command_id: str, client: WatchClient) -> None:
        try:
            response = await asyncio.wait_for(
                client.query(37, b"\\xFF", timeout=8.0),
                timeout=10.0,
            )
        except asyncio.TimeoutError:
            self.commands.update(
                command_id,
                "failed",
                error="The watch did not respond to the display-functions query within 10 seconds.",
            )
            return
        except Exception as exc:
            self.commands.update(
                command_id,
                "failed",
                error=f"Display-functions query failed: {exc}",
            )
            return

        if response is None:
            result = {
                "command": "0x25",
                "request_payload_hex": "FF",
                "responded": False,
                "response_hex": None,
                "function_ids": None,
                "note": "No response. This query may be unsupported by this firmware.",
            }
        else:
            data = list(bytes(response))
            lists_supported = bool(data) and data[0] == 0xFF
            if lists_supported:
                data = data[1:]

            result = {
                "command": "0x25",
                "request_payload_hex": "FF",
                "responded": True,
                "response_hex": bytes(response).hex(" ").upper(),
                "lists_supported_marker": lists_supported,
                "function_ids": [value for value in data if value != 0],
            }

        self.commands.update(command_id, "succeeded", result=result)

    async def _send_message(
        self,
        command_id: str,
        client: WatchClient,
        params: dict,
    ) -> None:
        try:
            result = await asyncio.wait_for(
                client.send_message(
                    params["message"],
                    icon_type=params["icon_type"],
                ),
                timeout=SEND_MESSAGE_TIMEOUT_S,
            )
        except asyncio.TimeoutError:
            self.commands.update(
                command_id,
                "failed",
                error=f"BLE message write timed out after {SEND_MESSAGE_TIMEOUT_S:g} seconds.",
            )
            return
        except Exception as exc:
            self.commands.update(
                command_id,
                "failed",
                error=f"BLE message write failed: {exc}",
            )
            return

        self.commands.update(
            command_id,
            "succeeded",
            result=result,
        )

    async def _locked_activity_read(self, client: WatchClient):
        """One FEE1 read, serialized with every other FEE1 read and time-limited."""

        async def read():
            async with self._activity_lock:
                return await client.read_live_activity()

        return await asyncio.wait_for(read(), timeout=self._fetch_steps_timeout)

    async def _fetch_steps(self, command_id: str, client: WatchClient) -> None:
        try:
            activity = await self._locked_activity_read(client)
        except asyncio.TimeoutError:
            self.commands.update(
                command_id,
                "failed",
                error=f"BLE activity read timed out after {self._fetch_steps_timeout:g} seconds.",
            )
            return
        except WatchNotConnectedError as exc:
            self.commands.update(command_id, "failed", error=str(exc))
            return
        except Exception as exc:
            self.commands.update(command_id, "failed", error=f"BLE activity read failed: {exc}")
            return

        previous = self.snapshot.snapshot()
        self._apply_polled_activity(activity)
        changed_at = previous.get("steps_changed_at")
        self.commands.update(
            command_id,
            "succeeded",
            result={
                "steps": activity.steps,
                "distance_meters": activity.distance_m,
                "calories_kcal": activity.calories_kcal,
                "measured_at": timestamp()["iso"],
                "source_characteristic": FEE1,
                "previous_steps": previous.get("steps"),
                # When the watch's own count last changed, as seen by this bridge.
                # Separates "the watch has not updated" from "the bridge is stuck".
                "count_last_changed_at": changed_at["iso"] if changed_at else None,
            },
        )

    async def _fetch_heart_rate(self, command_id: str) -> None:
        live = self._live
        if live is None:
            self.commands.update(
                command_id,
                "failed",
                error=f"Watch is not connected (bridge state: {self.state}).",
            )
            return
        try:
            result = await live.fetch_heart_rate(self._fetch_heart_rate_timeout)
        except HeartRateUnavailable as exc:
            self.commands.update(command_id, "failed", error=str(exc))
            return
        except WatchNotConnectedError as exc:
            self.commands.update(command_id, "failed", error=str(exc))
            return
        except Exception as exc:
            self.commands.update(command_id, "failed", error=f"Heart-rate measurement failed: {exc}")
            return
        self.commands.update(command_id, "succeeded", result=result)

    # -- data collection -----------------------------------------------------

    async def _collect_initial(self, client: WatchClient) -> None:
        guarded = [
            ("device_info", lambda: client.device_info(), self._apply_device_info),
            ("battery", lambda: client.read_battery(), self._apply_battery),
            ("step_goal", lambda: client.get_step_goal(), self._apply_step_goal),
            ("past_activity_1", lambda: client.get_past_activity(1), lambda value: self.history.set_past_activity(1, value)),
            ("past_activity_2", lambda: client.get_past_activity(2), lambda value: self.history.set_past_activity(2, value)),
            ("hourly_activity", lambda: client.get_hourly_activity(0), self.history.set_hourly_activity),
            ("sleep_today", lambda: client.get_today_sleep(), self.history.set_sleep_today),
            (
                "heart_rate_history",
                lambda: self._fetch_heart_rate_history(client),
                self.history.set_heart_rate_history,
            ),
        ]
        for _, query, apply in guarded:
            await self._safe(query, apply)
        self.history.mark_fetched()

    async def _fetch_heart_rate_history(self, client: WatchClient):
        blocks = []
        for index in range(8):
            if self.protocol_channel_error is not None:
                break
            blocks.append(await self._safe_value(client.get_heart_rate_history(index)))
        return [block for block in blocks if block is not None]

    async def _safe(self, query, apply) -> None:
        """Run one query; failures are logged and never break the connection.

        ``query`` is either an awaitable or a zero-arg callable returning one.
        """
        if self.protocol_channel_error is not None:
            return
        try:
            value = await (query() if callable(query) else query)
        except Exception as exc:
            detail = str(exc)
            if FEE3.casefold() in detail.casefold():
                self.protocol_channel_error = detail
                self.diagnostics.record_connection_event(
                    "protocol-channel-unavailable",
                    detail,
                )
            else:
                self.diagnostics.record_connection_event("query-failed", detail)
            return
        try:
            if value is not None:
                apply(value)
        except Exception as exc:
            self.diagnostics.record_connection_event("query-failed", f"apply: {exc}")

    async def _safe_value(self, query):
        try:
            return await query
        except Exception as exc:
            detail = str(exc)
            if FEE3.casefold() in detail.casefold():
                self.protocol_channel_error = detail
                self.diagnostics.record_connection_event(
                    "protocol-channel-unavailable",
                    detail,
                )
            else:
                self.diagnostics.record_connection_event("query-failed", detail)
            return None

    def _apply_device_info(self, info) -> None:
        self.history.set_device_info(info)
        if info.battery_percent is not None:
            self.snapshot.apply_battery(info.battery_percent)

    def _apply_battery(self, battery) -> None:
        self.snapshot.apply_battery(battery.percent)

    def _apply_step_goal(self, goal) -> None:
        self.snapshot.apply_step_goal(goal)
        self.history.set_step_goal(goal)

    def _apply_live_activity(self, activity: LiveActivity) -> None:
        self.snapshot.apply_live_activity(activity)
        if self._presence is not None and activity.steps is not None:
            self._presence.update_steps(activity.steps)
        self.diagnostics.record_decoded()

    def _apply_polled_activity(self, activity: LiveActivity) -> None:
        """Apply a FEE1 value the bridge read itself (poll or fetch command)."""
        previous = self.snapshot.snapshot()["steps"]
        self.snapshot.apply_live_activity(activity, polled=True)
        # Only tell Discord when the count moved: presence updates are rate-limited.
        if self._presence is not None and activity.steps is not None and activity.steps != previous:
            self._presence.update_steps(activity.steps)

    def _apply_step_count(self, value: StepCount) -> None:
        self.snapshot.apply_step_count(value.steps)
        if self._presence is not None:
            self._presence.update_steps(value.steps)
        self.diagnostics.record_decoded()

    def _apply_heart_rate(self, measurement) -> None:
        bpm = measurement.bpm
        live = self._live
        accepted = live.note_heart_rate(bpm) if live is not None else plausible_bpm(bpm)
        if not accepted:
            # 0 bpm means the sensor is warming up or has no skin contact. It is
            # not a reading, and the dashboard must never show it as one.
            return
        self.snapshot.apply_heart_rate(bpm)
        if self._presence is not None:
            self._presence.update_heart_rate(bpm)
        self.diagnostics.record_decoded()

    # -- notification streams -------------------------------------------------

    async def _run_streams(self, client: WatchClient) -> None:
        consumers = []
        subscriptions = (
            (
                "activity",
                lambda: client.start_activity_notifications(
                    on_raw=lambda payload: self.diagnostics.record_notification(
                        FEE1, bytes_hex(payload) or "", status="raw"
                    ),
                    on_decode_error=lambda payload, exc: self.diagnostics.record_notification(
                        FEE1, bytes_hex(payload) or "", status="decode-error", error=str(exc)
                    ),
                ),
                lambda: self._pump(client.activity_stream(), self._apply_live_activity),
            ),
            (
                "step count",
                lambda: client.start_step_notifications(
                    on_raw=lambda payload: self.diagnostics.record_notification(
                        FEA1, bytes_hex(payload) or "", status="raw"
                    ),
                    on_decode_error=lambda payload, exc: self.diagnostics.record_notification(
                        FEA1, bytes_hex(payload) or "", status="decode-error", error=str(exc)
                    ),
                ),
                lambda: self._pump(client.step_count_stream(), self._apply_step_count),
            ),
            (
                "heart rate",
                client.start_heart_rate_notifications,
                lambda: self._pump(client.heart_rate_stream(), self._apply_heart_rate),
            ),
        )
        for label, subscribe, make_consumer in subscriptions:
            try:
                await subscribe()
            except Exception as exc:
                self.diagnostics.record_connection_event(
                    "notification-subscribe-failed",
                    f"{label}: {exc}",
                )
                continue
            consumers.append(asyncio.create_task(make_consumer()))

        consumers.append(asyncio.create_task(self._maintenance(client)))

        # Background work that must never end the connection by finishing, and is
        # cancelled (and awaited) before the client disconnects.
        background: list[asyncio.Task] = []
        live = self._live
        if live is not None:
            background.append(asyncio.create_task(live.activity_loop()))
            background.append(asyncio.create_task(live.heart_rate_loop()))
        background.append(asyncio.create_task(self._collect_initial(client)))

        interrupts = [
            asyncio.create_task(self._stop.wait()),
            asyncio.create_task(self._reconnect.wait()),
        ]
        try:
            done, pending = await asyncio.wait(
                consumers + interrupts, return_when=asyncio.FIRST_COMPLETED
            )
            for task in pending:
                task.cancel()
            await asyncio.gather(*pending, return_exceptions=True)
            for task in done:
                if not task.cancelled() and task.exception() is not None:
                    raise task.exception()
        finally:
            for task in consumers + interrupts + background:
                if not task.done():
                    task.cancel()
            await asyncio.gather(*background, return_exceptions=True)

    async def _pump(self, stream, apply) -> None:
        async for value in stream:
            apply(value)

    async def _maintenance(self, client: WatchClient) -> None:
        """Refresh battery frequently; hourly activity and sleep occasionally."""
        cycle = 0
        while client.is_connected:
            await self._sleep_or_interrupt(MAINTENANCE_INTERVAL_S)
            if self._stop.is_set() or self._reconnect.is_set() or not client.is_connected:
                return
            cycle += 1
            battery = await self._safe_value(client.read_battery())
            if battery is not None:
                self.snapshot.apply_battery(battery.percent)
            if cycle % HISTORY_REFRESH_CYCLES == 0 and self.protocol_channel_error is None:
                hourly = await self._safe_value(client.get_hourly_activity(0))
                if hourly is not None:
                    self.history.set_hourly_activity(hourly)
                if self.protocol_channel_error is None:
                    sleep = await self._safe_value(client.get_today_sleep())
                    self.history.set_sleep_today(sleep)
