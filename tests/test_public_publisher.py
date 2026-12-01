from __future__ import annotations

import urllib.error

from bridge.public_publisher import (
    HEART_RATE_MAX_AGE_S,
    STEPS_MAX_AGE_S,
    PresenceFanout,
    PublicPublisher,
    load_public_secret,
)


class FakeClock:
    def __init__(self) -> None:
        self.now = 1000.0

    def __call__(self) -> float:
        return self.now


def make(clock: FakeClock | None = None, send=None) -> PublicPublisher:
    return PublicPublisher("https://example.test/api/watch", "secret", clock=clock or FakeClock(), send=send)


def test_nothing_live_means_nothing_to_send() -> None:
    assert make().build_payload() is None


def test_readings_go_out_with_their_age() -> None:
    clock = FakeClock()
    publisher = make(clock)
    publisher.set_bridge_state("connected")
    publisher.update_heart_rate(72)
    publisher.update_steps(5120)
    clock.now += 12.34
    payload = publisher.build_payload()
    assert payload == {"heart_rate": 72, "heart_rate_age_s": 12.3, "steps": 5120, "steps_age_s": 0.0}


def test_an_old_heart_rate_is_never_sent_but_steps_still_are() -> None:
    clock = FakeClock()
    publisher = make(clock)
    publisher.set_bridge_state("connected")
    publisher.update_heart_rate(72)
    publisher.update_steps(5120)
    clock.now += HEART_RATE_MAX_AGE_S + 1
    payload = publisher.build_payload()
    assert payload["heart_rate"] is None and payload["heart_rate_age_s"] is None
    assert payload["steps"] == 5120


def test_heart_rate_is_dropped_the_moment_the_watch_disconnects() -> None:
    publisher = make()
    publisher.set_bridge_state("connected")
    publisher.update_heart_rate(72)
    publisher.update_steps(5120)
    publisher.set_bridge_state("reconnecting")
    payload = publisher.build_payload()
    assert payload["heart_rate"] is None
    assert payload["steps"] == 5120


def test_steps_stay_current_while_connected_and_expire_after_a_drop() -> None:
    clock = FakeClock()
    publisher = make(clock)
    publisher.set_bridge_state("connected")
    publisher.update_steps(5120)
    clock.now += 3 * STEPS_MAX_AGE_S          # long still period, count never changed
    assert publisher.build_payload()["steps"] == 5120
    publisher.set_bridge_state("error")
    clock.now += STEPS_MAX_AGE_S - 1
    assert publisher.build_payload()["steps"] == 5120
    clock.now += 2
    assert publisher.build_payload() is None


def test_a_failed_push_is_reported_once_then_recovery_is_reported(capsys) -> None:
    outcomes = [urllib.error.HTTPError("u", 401, "no", {}, None), RuntimeError("down"), None]

    def send(_payload) -> None:
        outcome = outcomes.pop(0)
        if outcome is not None:
            raise outcome

    publisher = make(send=send)
    for _ in range(3):
        publisher._push({"steps": 1})
    lines = [line.strip() for line in capsys.readouterr().out.splitlines() if line.strip()]
    assert lines == [
        "Public status: push failed (HTTP 401); will keep retrying",
        "Public status: publishing to https://example.test/api/watch",
    ]


def test_fanout_forwards_to_every_listener_and_survives_a_broken_one() -> None:
    class Recorder:
        def __init__(self) -> None:
            self.calls: list[tuple] = []

        def set_bridge_state(self, state): self.calls.append(("state", state))
        def update_steps(self, steps): self.calls.append(("steps", steps))
        def update_heart_rate(self, bpm): self.calls.append(("hr", bpm))

    class Broken:
        def set_bridge_state(self, state): raise RuntimeError("boom")
        def update_steps(self, steps): raise RuntimeError("boom")
        def update_heart_rate(self, bpm): raise RuntimeError("boom")

    first, second = Recorder(), Recorder()
    fanout = PresenceFanout(first, None, Broken(), second)
    fanout.set_bridge_state("connected")
    fanout.update_steps(10)
    fanout.update_heart_rate(70)
    expected = [("state", "connected"), ("steps", 10), ("hr", 70)]
    assert first.calls == expected
    assert second.calls == expected


def test_secret_comes_from_a_value_or_a_file_and_blank_disables(tmp_path) -> None:
    path = tmp_path / "public_secret.txt"
    assert load_public_secret(path) is None
    path.write_text("  abc123 \n", encoding="utf-8")
    assert load_public_secret(path) == "abc123"
    path.write_text("   \n", encoding="utf-8")
    assert load_public_secret(path) is None
    assert load_public_secret(path, "explicit") == "explicit"
    assert load_public_secret(path, "  ") is None
