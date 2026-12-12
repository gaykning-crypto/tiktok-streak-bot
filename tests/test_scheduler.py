from datetime import datetime
import threading
import time
from unittest.mock import MagicMock
import pytest
from tiktok_bot.scheduler import calculate_seconds_until_next_run, SchedulerEngine
from tiktok_bot.config import ConfigManager


def test_next_run_calculation_future_today():
    now = datetime(2026, 10, 28, 14, 0, 0)
    target_time_str = "23:00"
    secs = calculate_seconds_until_next_run(target_time_str, now=now)
    # 9 hours later = 9 * 3600 = 32400 seconds
    assert secs == 32400


def test_next_run_calculation_past_time_rolls_to_tomorrow():
    now = datetime(2026, 10, 28, 23, 30, 0)
    target_time_str = "23:00"
    secs = calculate_seconds_until_next_run(target_time_str, now=now)
    # 23 hours 30 mins later = 23.5 * 3600 = 84600 seconds
    assert secs == 84600


def test_next_run_calculation_exact_now_rolls_to_tomorrow():
    now = datetime(2026, 10, 28, 23, 0, 0)
    target_time_str = "23:00"
    secs = calculate_seconds_until_next_run(target_time_str, now=now)
    # Exactly matching time rolls to tomorrow -> 24 * 3600 = 86400 seconds
    assert secs == 86400


def test_next_run_calculation_default_now():
    secs = calculate_seconds_until_next_run("23:59")
    assert 0 <= secs <= 90000


def test_next_run_calculation_rejects_malformed_time():
    with pytest.raises(ValueError):
        calculate_seconds_until_next_run("not-a-time")
    with pytest.raises(ValueError):
        calculate_seconds_until_next_run("25:00")
    with pytest.raises(ValueError):
        calculate_seconds_until_next_run("12:99")


def test_next_run_calculation_dst_spring_forward_and_fall_back():
    import zoneinfo
    try:
        ny = zoneinfo.ZoneInfo("America/New_York")
    except Exception:
        pytest.skip("IANA tzdata not installed in this Python environment")

    # Spring-forward night (2026-03-08 02:00 jumps to 03:00) -> 23 hours elapsed
    now_spring = datetime(2026, 3, 7, 23, 0, 0, tzinfo=ny)
    assert calculate_seconds_until_next_run("23:00", tz_name="America/New_York", now=now_spring) == 23 * 3600

    # Fall-back night (2026-11-01 02:00 repeats 01:00) -> 25 hours elapsed
    now_fall = datetime(2026, 10, 31, 23, 0, 0, tzinfo=ny)
    assert calculate_seconds_until_next_run("23:00", tz_name="America/New_York", now=now_fall) == 25 * 3600


def test_scheduler_engine_timing(tmp_path, monkeypatch):
    test_cfg = tmp_path / "config.json"
    monkeypatch.setattr("tiktok_bot.config.get_config_path", lambda: test_cfg)
    cfg = ConfigManager()
    cfg.set_schedule_time("23:00")
    engine = SchedulerEngine(cfg)
    secs = engine.get_seconds_until_next_run()
    assert 0 <= secs <= 90000


def test_scheduler_engine_start_stop(tmp_path, monkeypatch):
    test_cfg = tmp_path / "config.json"
    monkeypatch.setattr("tiktok_bot.config.get_config_path", lambda: test_cfg)
    cfg = ConfigManager()
    engine = SchedulerEngine(cfg)

    cb = MagicMock()
    engine.start(cb)
    assert engine._running is True
    assert engine._thread is not None
    assert engine._thread.is_alive()

    engine.stop()
    assert engine._running is False
    engine._thread.join(timeout=2.0)
    assert not engine._thread.is_alive()


def test_scheduler_engine_callback_execution(tmp_path, monkeypatch):
    test_cfg = tmp_path / "config.json"
    monkeypatch.setattr("tiktok_bot.config.get_config_path", lambda: test_cfg)
    cfg = ConfigManager()
    engine = SchedulerEngine(cfg)

    called_event = threading.Event()

    def callback():
        called_event.set()
        engine.stop()

    monkeypatch.setattr(engine, "get_seconds_until_next_run", lambda: 0.01)

    engine.start(callback)
    success = called_event.wait(timeout=2.0)
    engine.stop()
    if engine._thread:
        engine._thread.join(timeout=2.0)

    assert success is True


def test_scheduler_engine_callback_error_handling(tmp_path, monkeypatch, capsys):
    test_cfg = tmp_path / "config.json"
    monkeypatch.setattr("tiktok_bot.config.get_config_path", lambda: test_cfg)
    cfg = ConfigManager()
    engine = SchedulerEngine(cfg)

    error_event = threading.Event()

    def failing_callback():
        error_event.set()
        engine.stop()
        raise RuntimeError("Test error in callback")

    monkeypatch.setattr(engine, "get_seconds_until_next_run", lambda: 0.01)

    engine.start(failing_callback)
    success = error_event.wait(timeout=2.0)
    engine.stop()
    if engine._thread:
        engine._thread.join(timeout=2.0)

    assert success is True
    captured = capsys.readouterr()
    assert "[Scheduler] Error during callback execution: Test error in callback" in captured.out


def test_scheduler_engine_survives_malformed_config_time(tmp_path, monkeypatch):
    test_cfg = tmp_path / "config.json"
    monkeypatch.setattr("tiktok_bot.config.get_config_path", lambda: test_cfg)
    monkeypatch.setattr("tiktok_bot.scheduler.ERROR_BACKOFF_SECS", 0.05)
    cfg = ConfigManager()
    cfg.set_schedule_time("invalid-time")
    engine = SchedulerEngine(cfg)

    cb = MagicMock()
    engine.start(cb)
    time.sleep(0.15)
    assert engine._thread is not None and engine._thread.is_alive()
    cb.assert_not_called()

    engine.stop()
    engine._thread.join(timeout=2.0)


def test_scheduler_engine_respects_schedule_enabled_flag(tmp_path, monkeypatch):
    test_cfg = tmp_path / "config.json"
    monkeypatch.setattr("tiktok_bot.config.get_config_path", lambda: test_cfg)
    cfg = ConfigManager()
    cfg.set_schedule_enabled(False)
    engine = SchedulerEngine(cfg)
    monkeypatch.setattr(engine, "get_seconds_until_next_run", lambda: 0.01)

    called_event = threading.Event()
    engine.start(lambda: (called_event.set(), engine.stop()))
    assert called_event.wait(timeout=0.2) is False

    # Re-enabling schedule allows the loop to fire
    cfg.set_schedule_enabled(True)
    assert called_event.wait(timeout=2.0) is True
    engine.stop()
    if engine._thread:
        engine._thread.join(timeout=2.0)


def test_calculate_seconds_until_next_run_timezone_utc():
    # 15:00 UTC, target 23:00 UTC -> exactly 8 hours = 28800s
    now_utc = datetime(2026, 10, 28, 15, 0, 0)
    secs = calculate_seconds_until_next_run("23:00", tz_name="UTC", now=now_utc)
    assert secs == 28800.0


def test_calculate_seconds_until_next_run_timezone_rollover():
    # 23:30 UTC, target 23:00 UTC -> rolls to next day = 23.5 hours = 84600s
    now_utc = datetime(2026, 10, 28, 23, 30, 0)
    secs = calculate_seconds_until_next_run("23:00", tz_name="UTC", now=now_utc)
    assert secs == 84600.0


def test_scheduler_engine_uses_config_timezone(tmp_path, monkeypatch):
    test_cfg = tmp_path / "config.json"
    monkeypatch.setattr("tiktok_bot.config.get_config_path", lambda: test_cfg)
    cfg = ConfigManager()
    cfg.set_schedule_time("23:00")
    cfg.set_timezone("UTC")

    engine = SchedulerEngine(cfg)
    with monkeypatch.context() as m:
        m.setattr(
            "tiktok_bot.scheduler.calculate_seconds_until_next_run",
            lambda t, tz_name="local", now=None: 12345.0 if tz_name == "UTC" else 0.0,
        )
        assert engine.get_seconds_until_next_run() == 12345.0
