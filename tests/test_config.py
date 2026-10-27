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

    assert cfg.get_timezone() == "local"
    cfg.set_timezone("UTC")
    assert cfg.get_timezone() == "UTC"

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
