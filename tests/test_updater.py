"""Unit tests for GitHub Releases in-app auto-updater (Windows PC)."""
import io
import json
import zipfile
from pathlib import Path
from unittest.mock import MagicMock, patch
import pytest

from tiktok_bot.version import APP_VERSION, GITHUB_REPO
from tiktok_bot.updater import (
    UpdateInfo,
    parse_version,
    is_newer_version,
    is_trusted_download_url,
    parse_release_payload,
    check_for_update,
    safe_extract_zip,
    find_extracted_bundle_dir,
    download_and_apply_windows_update,
)


def test_version_constants():
    assert parse_version(APP_VERSION) is not None
    assert GITHUB_REPO == "gaykning-crypto/tiktok-streak-bot"


def test_parse_and_compare_versions():
    assert parse_version("v1.2.0") == (1, 2, 0)
    assert parse_version("1.10.3") == (1, 10, 3)
    assert parse_version("V2.0") == (2, 0)
    assert parse_version("1.²") is None
    assert parse_version("invalid") is None
    assert parse_version("") is None

    assert is_newer_version("1.1.0", "v1.2.0") is True
    assert is_newer_version("1.2.0", "1.10.0") is True
    assert is_newer_version("1.2.0", "v1.2.0") is False
    assert is_newer_version("1.3.0", "v1.2.9") is False
    assert is_newer_version("1.2.0", "not-a-ver") is False


def test_trusted_download_url_allowlist():
    assert is_trusted_download_url(
        "https://github.com/gaykning-crypto/tiktok-streak-bot/releases/download/v1.2.0/TikTokStreakBot-windows.zip"
    ) is True
    assert is_trusted_download_url(
        "https://objects.githubusercontent.com/github-production-release-asset/12345"
    ) is True
    assert is_trusted_download_url(
        "https://release-assets.githubusercontent.com/github-production-release-asset/12345"
    ) is True
    # Reject non-HTTPS, wrong repo on github.com, path traversal, or attacker domain
    assert is_trusted_download_url(
        "http://github.com/gaykning-crypto/tiktok-streak-bot/releases/download/v1.2.0/a.zip"
    ) is False
    assert is_trusted_download_url(
        "https://github.com/evil-user/evil-repo/releases/download/v1.2.0/a.zip"
    ) is False
    assert is_trusted_download_url(
        "https://github.com/gaykning-crypto/tiktok-streak-bot/../other-user/other-repo/releases/download/v1.2.0/a.zip"
    ) is False
    assert is_trusted_download_url(
        "https://evil.example.com/TikTokStreakBot-windows.zip"
    ) is False


def test_trusted_redirect_handler_blocks_untrusted_redirect():
    from tiktok_bot.updater import _TrustedRedirectHandler
    handler = _TrustedRedirectHandler()
    dummy_req = MagicMock()
    with pytest.raises(ValueError, match="Blocked redirect"):
        handler.redirect_request(
            dummy_req, None, 302, "Found", {}, "https://evil.example.com/payload.zip"
        )


def test_parse_release_payload_filters_draft_prerelease_and_older():
    payload = {
        "tag_name": "v1.3.0",
        "draft": False,
        "prerelease": False,
        "html_url": "https://github.com/gaykning-crypto/tiktok-streak-bot/releases/tag/v1.3.0",
        "body": "Bug fixes",
        "assets": [
            {
                "name": "TikTokStreakBot-android.apk",
                "browser_download_url": "https://github.com/gaykning-crypto/tiktok-streak-bot/releases/download/v1.3.0/TikTokStreakBot-android.apk",
            },
            {
                "name": "TikTokStreakBot-windows.zip",
                "browser_download_url": "https://github.com/gaykning-crypto/tiktok-streak-bot/releases/download/v1.3.0/TikTokStreakBot-windows.zip",
            },
        ],
    }

    info = parse_release_payload(payload, current_version="1.2.0")
    assert info is not None
    assert info.version == "1.3.0"
    assert info.download_url.endswith("TikTokStreakBot-windows.zip")

    # Already on latest
    assert parse_release_payload(payload, current_version="1.3.0") is None

    # Draft / prerelease ignored
    assert parse_release_payload({**payload, "draft": True}, current_version="1.0.0") is None
    assert parse_release_payload({**payload, "prerelease": True}, current_version="1.0.0") is None


def test_check_for_update_returns_none_on_network_error():
    with patch("urllib.request.urlopen", side_effect=OSError("offline")):
        assert check_for_update(current_version="1.0.0") is None


def test_check_for_update_parses_mocked_response():
    body = json.dumps({
        "tag_name": "v2.0.0",
        "draft": False,
        "prerelease": False,
        "html_url": "https://github.com/gaykning-crypto/tiktok-streak-bot/releases/tag/v2.0.0",
        "assets": [
            {
                "name": "TikTokStreakBot-windows.zip",
                "browser_download_url": "https://github.com/gaykning-crypto/tiktok-streak-bot/releases/download/v2.0.0/TikTokStreakBot-windows.zip",
            }
        ],
    }).encode("utf-8")

    mock_resp = MagicMock()
    mock_resp.__enter__.return_value = io.BytesIO(body)
    mock_resp.__exit__.return_value = False

    with patch("urllib.request.urlopen", return_value=mock_resp):
        info = check_for_update(current_version="1.2.0")
        assert info is not None
        assert info.version == "2.0.0"


def test_safe_extract_zip_blocks_zip_slip(tmp_path):
    evil_zip = tmp_path / "evil.zip"
    with zipfile.ZipFile(evil_zip, "w") as zf:
        zf.writestr("../../outside.txt", "pwned")

    with pytest.raises(ValueError, match="Unsafe zip entry"):
        safe_extract_zip(evil_zip, tmp_path / "extract")


def test_safe_extract_zip_and_bundle_detection(tmp_path):
    good_zip = tmp_path / "good.zip"
    with zipfile.ZipFile(good_zip, "w") as zf:
        zf.writestr("TikTokStreakBot/TikTokStreakBot.exe", "MZ")
        zf.writestr("TikTokStreakBot/_internal/lib.dll", "DLL")

    out_dir = tmp_path / "out"
    safe_extract_zip(good_zip, out_dir)
    bundle = find_extracted_bundle_dir(out_dir)
    assert bundle == out_dir / "TikTokStreakBot"


def test_download_and_apply_opens_browser_in_dev_mode(monkeypatch):
    monkeypatch.setattr("sys.frozen", False, raising=False)
    opened = []
    monkeypatch.setattr("webbrowser.open", lambda url: opened.append(url) or True)

    info = UpdateInfo(
        version="2.0.0",
        tag_name="v2.0.0",
        download_url="https://github.com/gaykning-crypto/tiktok-streak-bot/releases/download/v2.0.0/TikTokStreakBot-windows.zip",
        html_url="https://github.com/gaykning-crypto/tiktok-streak-bot/releases/tag/v2.0.0",
    )
    status = download_and_apply_windows_update(info)
    assert status == "opened_browser"
    assert opened == [info.html_url]


def test_download_and_apply_frozen_stages_and_spawns_helper(tmp_path, monkeypatch):
    app_dir = tmp_path / "install"
    app_dir.mkdir()
    fake_exe = app_dir / "TikTokStreakBot.exe"
    fake_exe.write_bytes(b"OLD")

    zip_buf = io.BytesIO()
    with zipfile.ZipFile(zip_buf, "w") as zf:
        zf.writestr("TikTokStreakBot/TikTokStreakBot.exe", "NEW")
        zf.writestr("TikTokStreakBot/_internal/mod.pyd", "DATA")
    zip_bytes = zip_buf.getvalue()

    monkeypatch.setattr("sys.frozen", True, raising=False)
    monkeypatch.setattr("sys.executable", str(fake_exe))

    spawned = []
    def fake_popen(cmd, **kwargs):
        spawned.append((cmd, kwargs))
        return MagicMock()

    monkeypatch.setattr("subprocess.Popen", fake_popen)

    def fake_download(url, dest_path, progress_cb=None, timeout=60.0):
        Path(dest_path).write_bytes(zip_bytes)
        if progress_cb:
            progress_cb(100)

    monkeypatch.setattr("tiktok_bot.updater.download_file", fake_download)

    info = UpdateInfo(
        version="2.0.0",
        tag_name="v2.0.0",
        download_url="https://github.com/gaykning-crypto/tiktok-streak-bot/releases/download/v2.0.0/TikTokStreakBot-windows.zip",
        html_url="https://github.com/gaykning-crypto/tiktok-streak-bot/releases/tag/v2.0.0",
    )
    progress_vals = []
    result = download_and_apply_windows_update(info, progress_cb=progress_vals.append)
    assert result == "restarting"
    assert 100 in progress_vals
    assert len(spawned) == 1
    cmd, kwargs = spawned[0]
    bat_path = Path(cmd[-1])
    assert bat_path.exists()
    bat_content = bat_path.read_text(encoding="ascii")
    assert "robocopy" in bat_content
    assert "if errorlevel 8" in bat_content
    assert "TikTokStreakBot.exe" not in bat_content  # passed via UTF-16 env, not hardcoded in .bat
    assert kwargs["env"]["DST_DIR"] == str(app_dir)
    assert kwargs["env"]["EXE_NAME"] == "TikTokStreakBot.exe"
