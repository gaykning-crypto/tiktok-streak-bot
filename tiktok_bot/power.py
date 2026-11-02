"""Power management helper for putting Windows PC to sleep after dispatch."""
import os
import subprocess
import sys

def is_sleep_supported() -> bool:
    """Return True if system is running on Windows where sleep/suspend is supported."""
    return sys.platform == "win32"

def sleep_system() -> bool:
    """Suspend/Sleep the computer. Returns True if command succeeded, False otherwise."""
    if not is_sleep_supported():
        return False

    try:
        import ctypes
        res = ctypes.windll.PowrProf.SetSuspendState(0, 1, 0)
        return bool(res)
    except Exception:
        pass

    try:
        subprocess.run("rundll32.exe powrprof.dll,SetSuspendState 0,1,0", shell=True, check=False)
        return True
    except Exception as e:
        print(f"[Power] Failed to put system to sleep: {e}")
        return False
