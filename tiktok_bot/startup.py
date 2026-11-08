"""Windows startup registration helper using HKCU Run registry."""
import os
import sys
from pathlib import Path
from typing import Optional

APP_REG_NAME = "TikTokStreakBot"
RUN_KEY_PATH = r"Software\Microsoft\Windows\CurrentVersion\Run"


def get_target_executable_path() -> Optional[str]:
    """Return the absolute path of the executable or script to launch at startup."""
    if getattr(sys, "frozen", False):
        return f'"{sys.executable}" --minimized'
    
    # In dev mode, prefer downloaded or dist standalone exe if present
    downloads_exe = Path.home() / "Downloads" / "TikTokStreakBot" / "TikTokStreakBot.exe"
    if downloads_exe.exists():
        return f'"{downloads_exe}" --minimized'
    
    dist_exe = Path(__file__).resolve().parent.parent / "dist" / "TikTokStreakBot" / "TikTokStreakBot.exe"
    if dist_exe.exists():
        return f'"{dist_exe}" --minimized'
    
    # Fallback to python + main.py
    main_py = Path(__file__).resolve().parent / "main.py"
    if main_py.exists():
        return f'"{sys.executable}" "{main_py}" --minimized'
    
    return None


def is_windows_startup_enabled() -> bool:
    """Check if the app is registered in HKCU Run registry."""
    if sys.platform != "win32":
        return False
    try:
        import winreg
        with winreg.OpenKey(winreg.HKEY_CURRENT_USER, RUN_KEY_PATH, 0, winreg.KEY_READ) as key:
            try:
                val, _ = winreg.QueryValueEx(key, APP_REG_NAME)
                return bool(val)
            except FileNotFoundError:
                return False
    except Exception:
        return False


def cleanup_legacy_startup_shortcut() -> None:
    """Remove legacy .lnk shortcut from Windows Startup folder to prevent duplicate entries."""
    if sys.platform != "win32":
        return
    try:
        appdata = os.environ.get("APPDATA")
        if appdata:
            lnk = Path(appdata) / "Microsoft" / "Windows" / "Start Menu" / "Programs" / "Startup" / f"{APP_REG_NAME}.lnk"
            if lnk.exists():
                lnk.unlink()
    except Exception:
        pass


def set_windows_startup(enabled: bool) -> bool:
    """Add or remove the app from HKCU Run registry key."""
    cleanup_legacy_startup_shortcut()
    if sys.platform != "win32":
        return False
    try:
        import winreg
        with winreg.OpenKey(winreg.HKEY_CURRENT_USER, RUN_KEY_PATH, 0, winreg.KEY_SET_VALUE) as key:
            if enabled:
                target = get_target_executable_path()
                if not target:
                    return False
                winreg.SetValueEx(key, APP_REG_NAME, 0, winreg.REG_SZ, target)
                return True
            else:
                try:
                    winreg.DeleteValue(key, APP_REG_NAME)
                except FileNotFoundError:
                    pass
                return True
    except Exception as e:
        print(f"[Startup] Error configuring Windows startup: {e}")
        return False
