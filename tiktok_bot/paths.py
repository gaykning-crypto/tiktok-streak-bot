import os
from pathlib import Path

APP_NAME = "TikTokStreakBot"

def get_app_data_dir() -> Path:
    app_data_base = os.environ.get("APPDATA")
    if not app_data_base:
        app_data_base = str(Path.home() / "AppData" / "Roaming")
    return Path(app_data_base) / APP_NAME

def get_config_path() -> Path:
    return get_app_data_dir() / "config.json"

def get_browser_profile_dir() -> Path:
    return get_app_data_dir() / "browser_profile"

def get_browsers_dir() -> Path:
    return get_app_data_dir() / "browsers"

def get_log_path() -> Path:
    return get_app_data_dir() / "app.log"

def ensure_app_dirs() -> None:
    root = get_app_data_dir()
    root.mkdir(parents=True, exist_ok=True)
    get_browser_profile_dir().mkdir(parents=True, exist_ok=True)
    get_browsers_dir().mkdir(parents=True, exist_ok=True)
