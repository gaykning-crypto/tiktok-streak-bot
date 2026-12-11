import json
from pathlib import Path
from tiktok_bot.config import ConfigManager

def test_default_config_creation(tmp_path, monkeypatch):
    test_cfg = tmp_path / "config.json"
    monkeypatch.setattr("tiktok_bot.config.get_config_path", lambda: test_cfg)
    
    cfg = ConfigManager()
    data = cfg.load()
    
    assert data["schedule"]["time"] == "23:00"
    assert data["messages"]["mode"] == "default"
    assert data["messages"]["default_text"] == "🔥"
    assert cfg.get_next_message() == "🔥"

def test_sequential_message_rotation(tmp_path, monkeypatch):
    test_cfg = tmp_path / "config.json"
    monkeypatch.setattr("tiktok_bot.config.get_config_path", lambda: test_cfg)
    
    cfg = ConfigManager()
    cfg.set_message_mode("sequential")
    cfg.set_custom_pool(["A", "B", "C"])
    
    assert cfg.get_next_message() == "A"
    assert cfg.get_next_message() == "B"
    assert cfg.get_next_message() == "C"
    assert cfg.get_next_message() == "A"

def test_friend_target_management(tmp_path, monkeypatch):
    test_cfg = tmp_path / "config.json"
    monkeypatch.setattr("tiktok_bot.config.get_config_path", lambda: test_cfg)
    
    cfg = ConfigManager()
    cfg.set_friend_target("u100", "Alice", True)
    cfg.set_friend_target("u200", "Bob", False)
    
    targets = cfg.get_friend_targets()
    assert targets["u100"]["enabled"] is True
    assert targets["u200"]["enabled"] is False

def test_schedule_and_timezone_settings(tmp_path, monkeypatch):
    test_cfg = tmp_path / "config.json"
    monkeypatch.setattr("tiktok_bot.config.get_config_path", lambda: test_cfg)

    cfg = ConfigManager()
    assert cfg.get_schedule_time() == "23:00"
    cfg.set_schedule_time("21:30")
    assert cfg.get_schedule_time() == "21:30"

    assert cfg.get_rollover_time() == "00:00"
    cfg.set_rollover_time("00:15")
    assert cfg.get_rollover_time() == "00:15"

    assert cfg.get_timezone() == "local"
    cfg.set_timezone("UTC")
    assert cfg.get_timezone() == "UTC"

    assert cfg.get_auto_send_on_startup() is True
    cfg.set_auto_send_on_startup(False)
    assert cfg.get_auto_send_on_startup() is False

    assert cfg.get_run_on_startup() is False
    cfg.set_run_on_startup(True)
    assert cfg.get_run_on_startup() is True

def test_record_streak_sent(tmp_path, monkeypatch):
    test_cfg = tmp_path / "config.json"
    monkeypatch.setattr("tiktok_bot.config.get_config_path", lambda: test_cfg)

    cfg = ConfigManager()
    cfg.set_friend_target("u100", "Alice", True)
    assert cfg.get_friend_targets()["u100"]["last_sent"] is None

    cfg.record_streak_sent("u100")
    assert cfg.get_friend_targets()["u100"]["last_sent"] is not None

def test_random_message_mode(tmp_path, monkeypatch):
    test_cfg = tmp_path / "config.json"
    monkeypatch.setattr("tiktok_bot.config.get_config_path", lambda: test_cfg)

    cfg = ConfigManager()
    cfg.set_message_mode("random")
    cfg.set_custom_pool(["Msg1", "Msg2"])
    msg = cfg.get_next_message()
    assert msg in ["Msg1", "Msg2"]


def test_config_manager_lock_and_thread_safety(tmp_path, monkeypatch):
    import threading
    test_cfg = tmp_path / "config.json"
    monkeypatch.setattr("tiktok_bot.config.get_config_path", lambda: test_cfg)

    cfg = ConfigManager()
    assert hasattr(cfg, "_lock")

    errors = []
    def worker(worker_id):
        try:
            for i in range(25):
                cfg.set_friend_target(f"user_{worker_id}_{i}", f"Friend_{worker_id}_{i}", True)
                cfg.get_next_message()
                cfg.record_streak_sent(f"user_{worker_id}_{i}")
        except Exception as e:
            errors.append(e)

    threads = [threading.Thread(target=worker, args=(t,)) for t in range(5)]
    for t in threads:
        t.start()
    for t in threads:
        t.join()

    assert len(errors) == 0
    targets = cfg.get_friend_targets()
    assert len(targets) == 125


def test_sleep_after_dispatch_setting(tmp_path, monkeypatch):
    test_cfg = tmp_path / "config.json"
    monkeypatch.setattr("tiktok_bot.config.get_config_path", lambda: test_cfg)

    cfg = ConfigManager()
    assert cfg.get_sleep_after_dispatch() is False
    cfg.set_sleep_after_dispatch(True)
    assert cfg.get_sleep_after_dispatch() is True


def test_inbox_auto_refresh_cooldown_and_sync_timestamp(tmp_path, monkeypatch):
    from datetime import datetime, timedelta

    test_cfg = tmp_path / "config.json"
    monkeypatch.setattr("tiktok_bot.config.get_config_path", lambda: test_cfg)

    cfg = ConfigManager()
    t0 = datetime(2026, 12, 11, 10, 0, 0)
    assert cfg.get_inbox_auto_refresh_hours() == 12
    assert cfg.get_last_inbox_sync() is None
    assert cfg.is_inbox_sync_due(now=t0) is True

    cfg.record_inbox_synced(now=t0)
    assert cfg.get_last_inbox_sync() == "2026-12-11T10:00:00"
    assert cfg.is_inbox_sync_due(now=t0 + timedelta(hours=11, minutes=59)) is False
    assert cfg.is_inbox_sync_due(now=t0 + timedelta(hours=12)) is True

    cfg.set_inbox_auto_refresh_hours(0)
    assert cfg.get_inbox_auto_refresh_hours() == 0
    assert cfg.is_inbox_sync_due(now=t0 + timedelta(days=3)) is False

    cfg.set_inbox_auto_refresh_hours(6)
    reloaded = ConfigManager()
    assert reloaded.get_inbox_auto_refresh_hours() == 6
    assert reloaded.is_inbox_sync_due(now=t0 + timedelta(hours=6)) is True

    cfg.set_inbox_auto_refresh_hours(999)
    assert cfg.get_inbox_auto_refresh_hours() == 12
