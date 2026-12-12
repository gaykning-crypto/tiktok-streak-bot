import ctypes
import sys
from unittest.mock import MagicMock, patch
from tiktok_bot.power import is_sleep_supported, sleep_system


def test_is_sleep_supported_windows(monkeypatch):
    monkeypatch.setattr(sys, "platform", "win32")
    assert is_sleep_supported() is True


def test_is_sleep_supported_non_windows(monkeypatch):
    monkeypatch.setattr(sys, "platform", "darwin")
    assert is_sleep_supported() is False


def test_sleep_system_windows_ctypes_success(monkeypatch):
    monkeypatch.setattr(sys, "platform", "win32")
    mock_windll = MagicMock()
    mock_windll.PowrProf.SetSuspendState.return_value = 1

    with patch("ctypes.windll", mock_windll, create=True):
        res = sleep_system()
        assert res is True
        assert mock_windll.PowrProf.SetSuspendState.argtypes == [
            ctypes.c_ubyte, ctypes.c_ubyte, ctypes.c_ubyte
        ]
        assert mock_windll.PowrProf.SetSuspendState.restype == ctypes.c_ubyte
        mock_windll.PowrProf.SetSuspendState.assert_called_once_with(False, False, False)


def test_sleep_system_windows_fallback_subprocess(monkeypatch):
    monkeypatch.setattr(sys, "platform", "win32")
    mock_windll = MagicMock()
    mock_windll.PowrProf.SetSuspendState.side_effect = Exception("ctypes error")

    proc_ok = MagicMock()
    proc_ok.returncode = 0

    with patch("ctypes.windll", mock_windll, create=True), \
         patch("subprocess.run", return_value=proc_ok) as mock_sub:
        res = sleep_system()
        assert res is True
        mock_sub.assert_called_once()
        cmd = mock_sub.call_args[0][0]
        assert isinstance(cmd, list)
        assert cmd[0] == "powershell.exe"
        assert "rundll32" not in " ".join(cmd).lower()
        assert "SetSuspendState" in " ".join(cmd)
        assert mock_sub.call_args[1].get("shell", False) is False

    # Non-zero exit code must report False
    proc_fail = MagicMock()
    proc_fail.returncode = 1
    with patch("ctypes.windll", mock_windll, create=True), \
         patch("subprocess.run", return_value=proc_fail):
        assert sleep_system() is False


def test_sleep_system_non_windows(monkeypatch):
    monkeypatch.setattr(sys, "platform", "linux")
    res = sleep_system()
    assert res is False
