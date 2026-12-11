import pytest
from build_exe import get_pyinstaller_args

def test_pyinstaller_arguments():
    args = get_pyinstaller_args()
    assert "--name=TikTokStreakBot" in args
    assert any("--collect-all=customtkinter" in a for a in args)
    assert any("--collect-all=playwright" in a for a in args)
    assert any("--icon=" in a and a.endswith("icon.ico") for a in args)
    assert any("tiktok_bot/assets" in a for a in args)
    assert any("main.py" in a for a in args)
