from unittest.mock import patch, MagicMock
from pathlib import Path
import sys
from tiktok_bot.startup import (
    get_target_executable_path,
    is_windows_startup_enabled,
    set_windows_startup,
    APP_REG_NAME,
    RUN_KEY_PATH,
)


def test_get_target_executable_path_frozen(monkeypatch):
    monkeypatch.setattr(sys, "frozen", True, raising=False)
    monkeypatch.setattr(sys, "executable", r"C:\Test\TikTokStreakBot.exe")
    path = get_target_executable_path()
    assert path == r'"C:\Test\TikTokStreakBot.exe" --minimized'


def test_get_target_executable_path_frozen_rejects_unsafe_path(monkeypatch):
    monkeypatch.setattr(sys, "frozen", True, raising=False)
    monkeypatch.setattr(sys, "executable", 'C:\\Bad"Path\\app.exe')
    assert get_target_executable_path() is None

    monkeypatch.setattr(sys, "executable", "")
    assert get_target_executable_path() is None


def test_get_target_executable_path_dev(monkeypatch, tmp_path):
    monkeypatch.setattr(sys, "frozen", False, raising=False)
    path = get_target_executable_path()
    assert path is not None
    assert "python" in path.lower() or "tiktok" in path.lower()
    assert "--minimized" in path


def test_get_target_executable_path_dev_without_dist_uses_python_and_main(monkeypatch):
    monkeypatch.setattr(sys, "frozen", False, raising=False)
    orig_is_file = Path.is_file

    def fake_is_file(self):
        if self.name == "TikTokStreakBot.exe":
            return False
        return orig_is_file(self)

    monkeypatch.setattr(Path, "is_file", fake_is_file)
    cmd = get_target_executable_path()
    assert cmd is not None
    assert "main.py" in cmd
    assert "--minimized" in cmd
    assert "python" in cmd.lower()


def test_is_windows_startup_enabled_non_windows(monkeypatch):
    monkeypatch.setattr(sys, "platform", "darwin")
    assert is_windows_startup_enabled() is False


def test_is_windows_startup_enabled_windows(monkeypatch):
    monkeypatch.setattr(sys, "platform", "win32")
    mock_winreg = MagicMock()
    mock_key = MagicMock()
    mock_winreg.OpenKey.return_value.__enter__.return_value = mock_key
    mock_winreg.QueryValueEx.return_value = (r'"C:\App.exe"', 1)
    mock_winreg.HKEY_CURRENT_USER = 1234
    mock_winreg.KEY_READ = 1

    with patch.dict("sys.modules", {"winreg": mock_winreg}):
        assert is_windows_startup_enabled() is True
        mock_winreg.QueryValueEx.assert_called_with(mock_key, APP_REG_NAME)


def test_set_windows_startup_enable_and_disable(monkeypatch):
    monkeypatch.setattr(sys, "platform", "win32")
    monkeypatch.setattr(sys, "frozen", True, raising=False)
    monkeypatch.setattr(sys, "executable", r"C:\App.exe")

    mock_winreg = MagicMock()
    mock_key = MagicMock()
    mock_winreg.OpenKey.return_value.__enter__.return_value = mock_key
    mock_winreg.HKEY_CURRENT_USER = 1234
    mock_winreg.KEY_SET_VALUE = 2
    mock_winreg.REG_SZ = 1

    with patch.dict("sys.modules", {"winreg": mock_winreg}):
        # Test enabling
        ok = set_windows_startup(True)
        assert ok is True
        mock_winreg.SetValueEx.assert_called_with(
            mock_key, APP_REG_NAME, 0, mock_winreg.REG_SZ, r'"C:\App.exe" --minimized'
        )

        # Test disabling
        ok = set_windows_startup(False)
        assert ok is True
        mock_winreg.DeleteValue.assert_called_with(mock_key, APP_REG_NAME)


def test_cleanup_legacy_startup_shortcut(tmp_path, monkeypatch):
    from tiktok_bot.startup import cleanup_legacy_startup_shortcut
    monkeypatch.setattr(sys, "platform", "win32")
    monkeypatch.setenv("APPDATA", str(tmp_path))

    startup_dir = tmp_path / "Microsoft" / "Windows" / "Start Menu" / "Programs" / "Startup"
    startup_dir.mkdir(parents=True)
    legacy_lnk = startup_dir / f"{APP_REG_NAME}.lnk"
    legacy_lnk.write_bytes(b"shortcut")
    assert legacy_lnk.exists()

    cleanup_legacy_startup_shortcut()
    assert not legacy_lnk.exists()
