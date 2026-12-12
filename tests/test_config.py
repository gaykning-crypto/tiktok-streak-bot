import json
from pathlib import Path
from tiktok_bot.config import ConfigManager, DISALLOWED_PHRASES


def test_default_config_creation(tmp_path, monkeypatch):
    test_cfg = tmp_path / "config.json"
    monkeypatch.setattr("tiktok_bot.config.get_config_path", lambda: test_cfg)

    cfg = ConfigManager()
    data = cfg.load()

    assert data["schedule"]["time"] == "23:00"
    assert data["schedule"]["enabled"] is True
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
    assert cfg.get_schedule_enabled() is True
    cfg.set_schedule_enabled(False)
    assert cfg.get_schedule_enabled() is False
    cfg.set_schedule_enabled(True)
    assert cfg.get_schedule_enabled() is True

    assert cfg.get_schedule_time() == "23:00"
    cfg.set_schedule_time("21:30")
    assert cfg.get_schedule_time() == "21:30"

    assert cfg.get_rollover_time() == "00:00"
    cfg.set_rollover_time("00:15")
    assert cfg.get_rollover_time() == "00:15"

    assert cfg.get_last_rollover_done_day() is None
    cfg.set_last_rollover_done_day("2026-12-12")
    assert cfg.get_last_rollover_done_day() == "2026-12-12"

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


def test_getters_return_deep_copies(tmp_path, monkeypatch):
    test_cfg = tmp_path / "config.json"
    monkeypatch.setattr("tiktok_bot.config.get_config_path", lambda: test_cfg)

    cfg = ConfigManager()
    cfg.set_friend_target("u1", "Alice", True)
    cfg.set_custom_pool(["🔥", "Yo"])

    targets = cfg.get_friend_targets()
    targets["u1"]["enabled"] = False
    targets["injected"] = {"name": "Evil", "enabled": True, "last_sent": None}
    assert cfg.get_friend_targets()["u1"]["enabled"] is True
    assert "injected" not in cfg.get_friend_targets()

    pool = cfg.get_custom_pool()
    pool.append("Mutated")
    assert cfg.get_custom_pool() == ["🔥", "Yo"]


def test_atomic_save_and_bak_recovery(tmp_path, monkeypatch):
    test_cfg = tmp_path / "config.json"
    monkeypatch.setattr("tiktok_bot.config.get_config_path", lambda: test_cfg)

    cfg = ConfigManager()
    cfg.set_friend_target("u1", "Alice", True)
    cfg.set_schedule_time("21:45")
    assert cfg.backup_path.exists()

    # Corrupt primary config.json; reloading must recover from .bak rather than wiping data
    test_cfg.write_text("{corrupt json", encoding="utf-8")
    recovered = ConfigManager()
    assert "u1" in recovered.get_friend_targets()
    assert recovered.get_friend_targets()["u1"]["enabled"] is True
    # Primary file should be repaired on disk
    assert json.loads(test_cfg.read_text(encoding="utf-8"))["friends"]["selected"]["u1"]["name"] == "Alice"


def test_disallowed_phrases_removed_leftover_debug_string(tmp_path, monkeypatch):
    assert "damn it worked" not in DISALLOWED_PHRASES
    test_cfg = tmp_path / "config.json"
    monkeypatch.setattr("tiktok_bot.config.get_config_path", lambda: test_cfg)

    cfg = ConfigManager()
    cfg.set_friend_target("u1", "Damn it worked", True)
    reloaded = ConfigManager()
    assert "u1" in reloaded.get_friend_targets()


def test_merge_fetched_conversations_and_bulk_toggle(tmp_path, monkeypatch):
    from datetime import datetime

    test_cfg = tmp_path / "config.json"
    monkeypatch.setattr("tiktok_bot.config.get_config_path", lambda: test_cfg)

    cfg = ConfigManager()
    cfg.set_friend_target("chat_alice", "Alice", True)
    cfg._data["friends"]["selected"]["chat_alice"]["last_sent"] = "2026-12-11T08:00:00"
    cfg.set_friend_target("u_offscreen", "Offscreen Friend", True)
    cfg.set_friend_target("u_disabled", "Disabled Friend", False)
    cfg.save()

    # Only system rows -> must NOT wipe existing targets or stamp last_inbox_sync
    cfg.merge_fetched_conversations([
        {"id": "sys1", "name": "New followers"},
        {"id": "sys2", "name": "Activity"},
        {"id": "sys3", "name": "Message requests"},
    ])
    assert cfg.get_last_inbox_sync() is None
    assert "u_disabled" in cfg.get_friend_targets()

    # Valid merge migrates legacy chat_alice -> real_alice, keeps offscreen enabled friend, adds Bob
    t_sync = datetime(2026, 12, 12, 9, 0, 0)
    merged = cfg.merge_fetched_conversations(
        [
            {"id": "real_alice", "name": "Alice"},
            {"id": "real_bob", "name": "Bob"},
            {"id": "sys_row", "name": "System notifications"},
        ],
        record_sync=True,
        now=t_sync,
    )
    assert "chat_alice" not in merged
    assert merged["real_alice"]["enabled"] is True
    assert merged["real_alice"]["last_sent"] == "2026-12-11T08:00:00"
    assert "u_offscreen" in merged and merged["u_offscreen"]["enabled"] is True
    assert "real_bob" in merged and merged["real_bob"]["enabled"] is False
    assert "sys_row" not in merged
    assert cfg.get_last_inbox_sync() == "2026-12-12T09:00:00"

    # Atomic bulk enable/disable
    count = cfg.set_all_friends_enabled(True)
    assert count == 3
    assert all(info["enabled"] is True for info in cfg.get_friend_targets().values())
    cfg.set_all_friends_enabled(False)
    assert all(info["enabled"] is False for info in cfg.get_friend_targets().values())
