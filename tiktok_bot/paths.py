import os
import sys
from pathlib import Path

APP_NAME = "TikTokStreakBot"


def get_asset_path(filename: str) -> Path:
    """Resolve a bundled asset file in both dev source and PyInstaller frozen builds."""
    if getattr(sys, "frozen", False):
        meipass = getattr(sys, "_MEIPASS", None)
        if meipass:
            cand = Path(meipass) / "tiktok_bot" / "assets" / filename
            if cand.exists():
                return cand
        exe_cand = Path(sys.executable).resolve().parent / "_internal" / "tiktok_bot" / "assets" / filename
        if exe_cand.exists():
            return exe_cand
    return Path(__file__).resolve().parent / "assets" / filename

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
