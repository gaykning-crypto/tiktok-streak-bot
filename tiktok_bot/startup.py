"""Windows startup registration helper using HKCU Run registry."""
import os
import sys
from pathlib import Path
from typing import Optional

APP_REG_NAME = "TikTokStreakBot"
RUN_KEY_PATH = r"Software\Microsoft\Windows\CurrentVersion\Run"


def _is_safe_path_str(raw: object) -> bool:
    if not isinstance(raw, str):
        return False
    stripped = raw.strip()
    if not stripped:
        return False
    return not any(ch in stripped for ch in ('"', "\r", "\n", "\x00"))


def _resolve_python_gui_executable() -> Optional[str]:
    """Prefer pythonw.exe next to sys.executable in dev mode to avoid console flash."""
    exe_str = getattr(sys, "executable", "")
    if not _is_safe_path_str(exe_str):
        return None
    exe_path = Path(exe_str)
    if exe_path.name.lower() == "python.exe":
        pythonw = exe_path.with_name("pythonw.exe")
        if pythonw.is_file() and _is_safe_path_str(str(pythonw)):
            return str(pythonw)
    if exe_path.is_file():
        return str(exe_path)
    return None


def get_target_executable_path() -> Optional[str]:
    """Return the validated command line to launch the app minimized at Windows login."""
    if getattr(sys, "frozen", False):
        exe_str = getattr(sys, "executable", "")
        if not _is_safe_path_str(exe_str):
            return None
        exe_path = Path(exe_str)
        if not exe_path.is_absolute():
            return None
        return f'"{exe_str}" --minimized'

    # In dev mode, prefer repo-local built standalone exe if present
    repo_root = Path(__file__).resolve().parent.parent
    dist_exe = repo_root / "dist" / "TikTokStreakBot" / "TikTokStreakBot.exe"
    if dist_exe.is_file() and _is_safe_path_str(str(dist_exe)):
        return f'"{dist_exe}" --minimized'

    # Fallback to pythonw/python launching tiktok_bot/main.py (which bootstraps repo_root on sys.path)
    main_py = Path(__file__).resolve().parent / "main.py"
    py_exe = _resolve_python_gui_executable()
    if py_exe and main_py.is_file() and _is_safe_path_str(str(main_py)):
        return f'"{py_exe}" "{main_py}" --minimized'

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
