import os
from pathlib import Path
from tiktok_bot.paths import (
    get_app_data_dir,
    get_config_path,
    get_browser_profile_dir,
    get_browsers_dir,
    get_log_path,
    ensure_app_dirs
)

def test_paths_structure():
    app_data = get_app_data_dir()
    assert "TikTokStreakBot" in str(app_data)
    assert get_config_path() == app_data / "config.json"
    assert get_browser_profile_dir() == app_data / "browser_profile"
    assert get_browsers_dir() == app_data / "browsers"
    assert get_log_path() == app_data / "app.log"

def test_ensure_app_dirs(tmp_path, monkeypatch):
    monkeypatch.setenv("APPDATA", str(tmp_path))
    ensure_app_dirs()
    target = tmp_path / "TikTokStreakBot"
    assert target.exists()
    assert (target / "browser_profile").exists()
    assert (target / "browsers").exists()
