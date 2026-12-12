import os
import sys
import subprocess
from pathlib import Path
from typing import List


def get_pyinstaller_args() -> List[str]:
    import customtkinter
    ctk_path = os.path.dirname(customtkinter.__file__)
    repo_root = Path(__file__).resolve().parent
    main_script = str(repo_root / "tiktok_bot" / "main.py")
    assets_dir = repo_root / "tiktok_bot" / "assets"
    icon_ico = assets_dir / "icon.ico"

    args = [
        sys.executable, "-m", "PyInstaller",
        "--name=TikTokStreakBot",
        "--noconfirm",
        "--onedir",
        "--windowed",
        f"--add-data={ctk_path}{os.pathsep}customtkinter",
        f"--add-data={assets_dir}{os.pathsep}tiktok_bot/assets",
        "--collect-all=customtkinter",
        "--collect-all=playwright",
        "--collect-all=pystray",
        "--collect-all=PIL",
        "--collect-data=tzdata",
    ]
    if icon_ico.exists():
        args.append(f"--icon={icon_ico}")
    args.append(main_script)
    return args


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
