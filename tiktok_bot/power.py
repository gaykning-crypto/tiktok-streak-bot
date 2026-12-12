"""Power management helper for putting Windows PC to sleep after dispatch."""
import ctypes
import subprocess
import sys


def is_sleep_supported() -> bool:
    """Return True if system is running on Windows where sleep/suspend is supported."""
    return sys.platform == "win32"


def sleep_system() -> bool:
    """Suspend/Sleep the computer (never Hibernate). Returns True if command succeeded."""
    if not is_sleep_supported():
        return False

    try:
        set_suspend = ctypes.windll.PowrProf.SetSuspendState
        set_suspend.argtypes = [ctypes.c_ubyte, ctypes.c_ubyte, ctypes.c_ubyte]
        set_suspend.restype = ctypes.c_ubyte
        # bHibernate=False (Sleep), bForce=False, bWakeupEventsDisabled=False
        res = set_suspend(False, False, False)
        return bool(res)
    except Exception:
        pass

    try:
        ps_cmd = (
            "Add-Type -AssemblyName System.Windows.Forms; "
            "$ok = [System.Windows.Forms.Application]::SetSuspendState("
            "[System.Windows.Forms.PowerState]::Suspend, $false, $false); "
            "if (-not $ok) { exit 1 }"
        )
        creationflags = getattr(subprocess, "CREATE_NO_WINDOW", 0)
        proc = subprocess.run(
            ["powershell.exe", "-NoProfile", "-NonInteractive", "-Command", ps_cmd],
            check=False,
            capture_output=True,
            creationflags=creationflags,
        )
        return proc.returncode == 0
    except Exception as e:
        print(f"[Power] Failed to put system to sleep: {e}")
        return False
