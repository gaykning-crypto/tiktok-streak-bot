import os
import sys
import subprocess
from pathlib import Path
from typing import List

def get_pyinstaller_args() -> List[str]:
    import customtkinter
    ctk_path = os.path.dirname(customtkinter.__file__)
    main_script = str(Path(__file__).parent / "tiktok_bot" / "main.py")

    return [
        sys.executable, "-m", "PyInstaller",
        "--name=TikTokStreakBot",
        "--noconfirm",
        "--onedir",
        "--windowed",
        f"--add-data={ctk_path};customtkinter",
        "--collect-all=customtkinter",
        "--collect-all=playwright",
        "--collect-all=pystray",
        "--collect-all=PIL",
        main_script
    ]

def build():
    cmd = get_pyinstaller_args()
    print("=" * 60)
    print(" BUILDING TIKTOK STREAK AUTOMATOR STANDALONE EXECUTABLE")
    print("=" * 60)
    print("Command:", " ".join(cmd))
    subprocess.check_call(cmd)
    print("\n" + "=" * 60)
    print("[OK] BUILD SUCCESSFUL!")
    print("Executable directory: dist/TikTokStreakBot/")
    print("Launcher: dist/TikTokStreakBot/TikTokStreakBot.exe")
    print("=" * 60)

if __name__ == "__main__":
    build()
