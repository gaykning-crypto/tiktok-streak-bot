from unittest.mock import patch, MagicMock
import sys
from tiktok_bot.power import sleep_system, is_sleep_supported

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
        mock_windll.PowrProf.SetSuspendState.assert_called_once_with(0, 1, 0)

def test_sleep_system_windows_fallback_subprocess(monkeypatch):
    monkeypatch.setattr(sys, "platform", "win32")
    mock_windll = MagicMock()
    mock_windll.PowrProf.SetSuspendState.side_effect = Exception("ctypes error")
    
    with patch("ctypes.windll", mock_windll, create=True), \
         patch("subprocess.run") as mock_sub:
        res = sleep_system()
        assert res is True
        mock_sub.assert_called_once()
        assert "SetSuspendState" in mock_sub.call_args[0][0]

def test_sleep_system_non_windows(monkeypatch):
    monkeypatch.setattr(sys, "platform", "linux")
    res = sleep_system()
    assert res is False
