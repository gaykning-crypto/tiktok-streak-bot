import os
import sys
from unittest.mock import MagicMock, PropertyMock, patch
from pathlib import Path
import pytest
from tiktok_bot.engine import TikTokEngine
from tiktok_bot.config import ConfigManager

def test_engine_init_and_paths(tmp_path, monkeypatch):
    monkeypatch.setattr("tiktok_bot.config.get_config_path", lambda: tmp_path / "config.json")
    monkeypatch.setattr("tiktok_bot.engine.get_browser_profile_dir", lambda: tmp_path / "browser_profile")
    monkeypatch.setattr("tiktok_bot.engine.get_browsers_dir", lambda: tmp_path / "browsers")
    
    cfg = ConfigManager()
    engine = TikTokEngine(cfg)
    assert engine.profile_dir == tmp_path / "browser_profile"
    assert engine.browsers_dir == tmp_path / "browsers"
    assert engine.is_authenticated() is False

def test_engine_authenticated_detection(tmp_path, monkeypatch):
    profile_dir = tmp_path / "browser_profile"
    cookies_path = profile_dir / "Default" / "Network" / "Cookies"
    cookies_path.parent.mkdir(parents=True, exist_ok=True)
    cookies_path.write_bytes(b"dummy_cookie_data")
    
    monkeypatch.setattr("tiktok_bot.config.get_config_path", lambda: tmp_path / "config.json")
    monkeypatch.setattr("tiktok_bot.engine.get_browser_profile_dir", lambda: profile_dir)
    
    cfg = ConfigManager()
    engine = TikTokEngine(cfg)
    assert engine.is_authenticated() is True

def test_engine_is_authenticated_false_positives(tmp_path, monkeypatch):
    """Ensure bare Default directory or empty cookies/storage files do not falsely authenticate."""
    profile_dir = tmp_path / "browser_profile"
    default_dir = profile_dir / "Default"
    default_dir.mkdir(parents=True, exist_ok=True)
    
    monkeypatch.setattr("tiktok_bot.config.get_config_path", lambda: tmp_path / "config.json")
    monkeypatch.setattr("tiktok_bot.engine.get_browser_profile_dir", lambda: profile_dir)
    
    cfg = ConfigManager()
    engine = TikTokEngine(cfg)
    # Bare Default directory must NOT be treated as authenticated
    assert engine.is_authenticated() is False

    # Empty Cookies file (0 bytes) must NOT be treated as authenticated
    cookies_path = default_dir / "Network" / "Cookies"
    cookies_path.parent.mkdir(parents=True, exist_ok=True)
    cookies_path.write_bytes(b"")
    assert engine.is_authenticated() is False

    # Empty storage_state.json (0 bytes) must NOT be treated as authenticated
    storage_state_path = profile_dir / "storage_state.json"
    storage_state_path.write_text("")
    assert engine.is_authenticated() is False

    # Populated storage_state.json (>0 bytes) must authenticate
    storage_state_path.write_text('{"cookies": [{"name": "sessionid"}]}')
    assert engine.is_authenticated() is True

def test_ensure_browser_installed_already_present(tmp_path, monkeypatch):
    monkeypatch.setattr("tiktok_bot.config.get_config_path", lambda: tmp_path / "config.json")
    monkeypatch.setattr("tiktok_bot.engine.get_browser_profile_dir", lambda: tmp_path / "browser_profile")
    monkeypatch.setattr("tiktok_bot.engine.get_browsers_dir", lambda: tmp_path / "browsers")
    
    cfg = ConfigManager()
    engine = TikTokEngine(cfg)
    
    # Create a real dummy chromium executable file on disk
    fake_chrome = tmp_path / "chromium.exe"
    fake_chrome.write_text("fake binary")

    mock_playwright = MagicMock()
    mock_playwright.chromium.executable_path = str(fake_chrome)
    
    mock_ctx = MagicMock()
    mock_ctx.__enter__.return_value = mock_playwright
    mock_ctx.__exit__.return_value = None
    
    with patch("tiktok_bot.engine.sync_playwright", return_value=mock_ctx), \
         patch("tiktok_bot.engine.subprocess.run") as mock_run:
        logs = []
        engine.ensure_browser_installed(log_callback=logs.append)
        assert len(logs) == 0
        mock_run.assert_not_called()

def test_ensure_browser_installed_downloads_when_path_missing(tmp_path, monkeypatch):
    """When executable_path does not exist on disk, compute_driver_executable should be used."""
    monkeypatch.setattr("tiktok_bot.config.get_config_path", lambda: tmp_path / "config.json")
    monkeypatch.setattr("tiktok_bot.engine.get_browser_profile_dir", lambda: tmp_path / "browser_profile")
    monkeypatch.setattr("tiktok_bot.engine.get_browsers_dir", lambda: tmp_path / "browsers")
    
    cfg = ConfigManager()
    engine = TikTokEngine(cfg)
    
    mock_playwright = MagicMock()
    mock_playwright.chromium.executable_path = str(tmp_path / "nonexistent" / "chrome.exe")
    mock_ctx = MagicMock()
    mock_ctx.__enter__.return_value = mock_playwright
    mock_ctx.__exit__.return_value = None
    
    with patch("tiktok_bot.engine.sync_playwright", return_value=mock_ctx), \
         patch("playwright._impl._driver.compute_driver_executable", return_value=("node.exe", "cli.js")), \
         patch("tiktok_bot.engine.subprocess.run") as mock_run:
        logs = []
        engine.ensure_browser_installed(log_callback=logs.append)
        assert any("Downloading Playwright browser components" in log for log in logs)
        mock_run.assert_called_once_with(
            ["node.exe", "cli.js", "install", "chromium"],
            env=os.environ,
            check=False
        )

def test_ensure_browser_installed_downloads_on_exception(tmp_path, monkeypatch):
    """When compute_driver_executable raises an exception, fallback to sys.executable -m playwright."""
    monkeypatch.setattr("tiktok_bot.config.get_config_path", lambda: tmp_path / "config.json")
    monkeypatch.setattr("tiktok_bot.engine.get_browser_profile_dir", lambda: tmp_path / "browser_profile")
    monkeypatch.setattr("tiktok_bot.engine.get_browsers_dir", lambda: tmp_path / "browsers")
    
    cfg = ConfigManager()
    engine = TikTokEngine(cfg)
    
    mock_playwright = MagicMock()
    type(mock_playwright.chromium).executable_path = PropertyMock(side_effect=Exception("Browser not found"))
    mock_ctx = MagicMock()
    mock_ctx.__enter__.return_value = mock_playwright
    mock_ctx.__exit__.return_value = None
    
    with patch("tiktok_bot.engine.sync_playwright", return_value=mock_ctx), \
         patch("playwright._impl._driver.compute_driver_executable", side_effect=Exception("Driver not found")), \
         patch("tiktok_bot.engine.subprocess.run") as mock_run:
        logs = []
        engine.ensure_browser_installed(log_callback=logs.append)
        assert any("Downloading Playwright browser components" in log for log in logs)
        mock_run.assert_called_once_with(
            [sys.executable, "-m", "playwright", "install", "chromium"],
            env=os.environ,
            check=False
        )

def test_fetch_conversations_mocked(tmp_path, monkeypatch):
    monkeypatch.setattr("tiktok_bot.config.get_config_path", lambda: tmp_path / "config.json")
    monkeypatch.setattr("tiktok_bot.engine.get_browser_profile_dir", lambda: tmp_path / "browser_profile")
    monkeypatch.setattr("tiktok_bot.engine.get_browsers_dir", lambda: tmp_path / "browsers")
    
    cfg = ConfigManager()
    engine = TikTokEngine(cfg)
    
    mock_page = MagicMock()
    item1 = MagicMock()
    item1.inner_text.return_value = "Alice\nLast message preview"
    item1.locator.return_value.first.is_visible.return_value = True
    item1.locator.return_value.first.inner_text.return_value = "Alice"
    item1.get_attribute.return_value = "chat_alice"

    item2 = MagicMock()
    item2.inner_text.return_value = "Bob\nStreak!"
    item2.locator.return_value.first.is_visible.return_value = True
    item2.locator.return_value.first.inner_text.return_value = "Bob"
    item2.get_attribute.return_value = "chat_bob"
    
    mock_locator = MagicMock()
    mock_locator.all.return_value = [item1, item2]
    mock_page.locator.return_value = mock_locator
    
    mock_context = MagicMock()
    mock_context.pages = [mock_page]
    
    mock_playwright = MagicMock()
    mock_playwright.chromium.launch_persistent_context.return_value = mock_context
    mock_ctx = MagicMock()
    mock_ctx.__enter__.return_value = mock_playwright
    mock_ctx.__exit__.return_value = None
    
    with patch("tiktok_bot.engine.sync_playwright", return_value=mock_ctx), \
         patch.object(engine, "ensure_browser_installed"):
        convs = engine.fetch_conversations()
        assert len(convs) == 2
        assert convs[0] == {"id": "chat_alice", "name": "Alice"}
        assert convs[1] == {"id": "chat_bob", "name": "Bob"}
        # Initial tab reuse: new_page should NOT have been called
        mock_context.new_page.assert_not_called()

def test_dispatch_streaks_to_targets_mocked(tmp_path, monkeypatch):
    monkeypatch.setattr("tiktok_bot.config.get_config_path", lambda: tmp_path / "config.json")
    monkeypatch.setattr("tiktok_bot.engine.get_browser_profile_dir", lambda: tmp_path / "browser_profile")
    monkeypatch.setattr("tiktok_bot.engine.get_browsers_dir", lambda: tmp_path / "browsers")
    
    cfg = ConfigManager()
    # Test name with single quote (e.g. O'Connor) to ensure proper locator escaping
    cfg.set_friend_target("user_1", "Alice O'Connor", True)
    cfg.set_friend_target("user_2", "Bob", False)
    
    engine = TikTokEngine(cfg)
    
    mock_page = MagicMock()
    chat_elem = MagicMock()
    chat_elem.is_visible.return_value = True
    input_box = MagicMock()
    
    filter_mock = MagicMock()
    filter_mock.first = chat_elem

    chat_locator_mock = MagicMock()
    chat_locator_mock.filter.return_value = filter_mock
    chat_locator_mock.first = chat_elem

    input_loc = MagicMock()
    input_loc.first = input_box

    def locator_side_effect(selector):
        if "data-conv-id" in selector:
            not_vis = MagicMock()
            not_vis.first.is_visible.return_value = False
            return not_vis
        if "chat-item" in selector or "dm-new-conversation-item" in selector:
            return chat_locator_mock
        return input_loc

    mock_page.locator.side_effect = locator_side_effect
    
    mock_context = MagicMock()
    mock_context.pages = [mock_page]
    
    mock_playwright = MagicMock()
    mock_playwright.chromium.launch_persistent_context.return_value = mock_context
    mock_ctx = MagicMock()
    mock_ctx.__enter__.return_value = mock_playwright
    mock_ctx.__exit__.return_value = None
    
    logs = []
    with patch("tiktok_bot.engine.sync_playwright", return_value=mock_ctx), \
         patch.object(engine, "ensure_browser_installed"):
        results = engine.dispatch_streaks_to_targets(log_callback=logs.append)
        
        assert results.get("user_1") is True
        assert "user_2" not in results
        # Verifies wait_for_selector was invoked for SPA hydration
        mock_page.wait_for_selector.assert_called_once_with(
            "[data-e2e='dm-new-conversation-item'], [data-e2e='chat-item'], div[class*='DivItemContainer']",
            timeout=15000
        )
        chat_locator_mock.filter.assert_called_with(has_text="Alice O'Connor")
        chat_elem.click.assert_called_once()
        input_box.fill.assert_called_once_with("🔥")
        input_box.press.assert_called_once_with("Enter")
        assert cfg.get_friend_targets()["user_1"]["last_sent"] is not None
        mock_context.new_page.assert_not_called()

def test_open_interactive_login_false_positive_prevention(tmp_path, monkeypatch):
    """Ensure redirect to /login with messages in query param is not treated as authenticated."""
    monkeypatch.setattr("tiktok_bot.config.get_config_path", lambda: tmp_path / "config.json")
    monkeypatch.setattr("tiktok_bot.engine.get_browser_profile_dir", lambda: tmp_path / "browser_profile")
    monkeypatch.setattr("tiktok_bot.engine.get_browsers_dir", lambda: tmp_path / "browsers")
    
    cfg = ConfigManager()
    engine = TikTokEngine(cfg)
    
    mock_page = MagicMock()
    # Sequence of URLs simulating redirect to login page first, then successful login to messages
    url_sequence = [
        "https://www.tiktok.com/login?redirect_url=https%3A%2F%2Fwww.tiktok.com%2Fmessages",
        "https://www.tiktok.com/messages"
    ]
    type(mock_page).url = PropertyMock(side_effect=url_sequence)
    mock_page.is_closed.return_value = False
    
    mock_context = MagicMock()
    mock_context.pages = [mock_page]
    
    mock_playwright = MagicMock()
    mock_playwright.chromium.launch_persistent_context.return_value = mock_context
    mock_ctx = MagicMock()
    mock_ctx.__enter__.return_value = mock_playwright
    mock_ctx.__exit__.return_value = None
    
    logs = []
    with patch("tiktok_bot.engine.sync_playwright", return_value=mock_ctx), \
         patch.object(engine, "ensure_browser_installed"), \
         patch("time.sleep"):
        authenticated = engine.open_interactive_login(log_callback=logs.append)
        assert authenticated is True
        assert any("Authentication successful" in log for log in logs)
        mock_context.new_page.assert_not_called()

def test_open_interactive_login_avatar_visible(tmp_path, monkeypatch):
    """Ensure login success is detected when avatar is visible even if URL is root domain."""
    monkeypatch.setattr("tiktok_bot.config.get_config_path", lambda: tmp_path / "config.json")
    monkeypatch.setattr("tiktok_bot.engine.get_browser_profile_dir", lambda: tmp_path / "browser_profile")
    monkeypatch.setattr("tiktok_bot.engine.get_browsers_dir", lambda: tmp_path / "browsers")
    
    cfg = ConfigManager()
    engine = TikTokEngine(cfg)
    
    mock_page = MagicMock()
    mock_page.url = "https://www.tiktok.com/@myhandle"
    mock_page.is_closed.return_value = False
    
    avatar_locator = MagicMock()
    avatar_locator.is_visible.return_value = True
    mock_page.locator.return_value = avatar_locator
    
    mock_context = MagicMock()
    mock_context.pages = [mock_page]
    
    mock_playwright = MagicMock()
    mock_playwright.chromium.launch_persistent_context.return_value = mock_context
    mock_ctx = MagicMock()
    mock_ctx.__enter__.return_value = mock_playwright
    mock_ctx.__exit__.return_value = None
    
    logs = []
    with patch("tiktok_bot.engine.sync_playwright", return_value=mock_ctx), \
         patch.object(engine, "ensure_browser_installed"), \
         patch("time.sleep"):
        authenticated = engine.open_interactive_login(log_callback=logs.append)
        assert authenticated is True
        assert any("Authentication successful" in log for log in logs)

def test_dispatch_streaks_no_targets_returns_empty(tmp_path, monkeypatch):
    """Ensure dispatch returns empty without sending when no friends are enabled."""
    monkeypatch.setattr("tiktok_bot.config.get_config_path", lambda: tmp_path / "config.json")
    monkeypatch.setattr("tiktok_bot.engine.get_browser_profile_dir", lambda: tmp_path / "browser_profile")
    monkeypatch.setattr("tiktok_bot.engine.get_browsers_dir", lambda: tmp_path / "browsers")
    
    cfg = ConfigManager()
    engine = TikTokEngine(cfg)
    
    assert len(cfg.get_friend_targets()) == 0
    
    logs = []
    results = engine.dispatch_streaks_to_targets(log_callback=logs.append)
    assert results == {}
    assert any("No friends selected" in log for log in logs)


def test_dispatch_streaks_duplicate_prevention_skips_today(tmp_path, monkeypatch):
    """Ensure targets already sent today are skipped unless force=True."""
    from datetime import datetime
    monkeypatch.setattr("tiktok_bot.config.get_config_path", lambda: tmp_path / "config.json")
    monkeypatch.setattr("tiktok_bot.engine.get_browser_profile_dir", lambda: tmp_path / "browser_profile")
    monkeypatch.setattr("tiktok_bot.engine.get_browsers_dir", lambda: tmp_path / "browsers")
    
    cfg = ConfigManager()
    today = datetime.now().strftime("%Y-%m-%d")
    cfg.set_friend_target("user_today", "Already Sent", True)
    # Simulate already sent today
    cfg._data["friends"]["selected"]["user_today"]["last_sent"] = f"{today}T10:00:00"
    cfg.set_friend_target("user_pending", "Pending Friend", True)
    
    engine = TikTokEngine(cfg)
    
    mock_page = MagicMock()
    chat_elem = MagicMock()
    chat_elem.is_visible.return_value = True
    input_box = MagicMock()
    
    filter_mock = MagicMock()
    filter_mock.first = chat_elem
    chat_locator_mock = MagicMock()
    chat_locator_mock.filter.return_value = filter_mock
    input_loc = MagicMock()
    input_loc.first = input_box

    def locator_side_effect(selector):
        if "chat-item" in selector:
            return chat_locator_mock
        return input_loc

    mock_page.locator.side_effect = locator_side_effect
    
    mock_context = MagicMock()
    mock_context.pages = [mock_page]
    mock_playwright = MagicMock()
    mock_playwright.chromium.launch_persistent_context.return_value = mock_context
    mock_ctx = MagicMock()
    mock_ctx.__enter__.return_value = mock_playwright
    mock_ctx.__exit__.return_value = None
    
    logs = []
    with patch("tiktok_bot.engine.sync_playwright", return_value=mock_ctx), \
         patch.object(engine, "ensure_browser_installed"):
        # Run with force=False
        results = engine.dispatch_streaks_to_targets(force=False, log_callback=logs.append)
        
        # user_today should be skipped
        assert "user_today" not in results
        assert any("Already sent streak to Already Sent today. Skipping." in log for log in logs)
        # user_pending should be processed
        assert results.get("user_pending") is True

    # Now run with force=True
    logs_force = []
    with patch("tiktok_bot.engine.sync_playwright", return_value=mock_ctx), \
         patch.object(engine, "ensure_browser_installed"):
        results_force = engine.dispatch_streaks_to_targets(force=True, log_callback=logs_force.append)
        assert results_force.get("user_today") is True
        assert results_force.get("user_pending") is True


def test_dispatch_streaks_sequential_run_cohesion(tmp_path, monkeypatch):
    """Ensure in sequential mode, all targets receive the same message for the run."""
    monkeypatch.setattr("tiktok_bot.config.get_config_path", lambda: tmp_path / "config.json")
    monkeypatch.setattr("tiktok_bot.engine.get_browser_profile_dir", lambda: tmp_path / "browser_profile")
    monkeypatch.setattr("tiktok_bot.engine.get_browsers_dir", lambda: tmp_path / "browsers")
    
    cfg = ConfigManager()
    cfg.set_message_mode("sequential")
    cfg.set_custom_pool(["SeqStep1", "SeqStep2", "SeqStep3"])
    cfg.set_friend_target("u1", "Friend One", True)
    cfg.set_friend_target("u2", "Friend Two", True)
    
    engine = TikTokEngine(cfg)
    
    mock_page = MagicMock()
    chat_elem = MagicMock()
    chat_elem.is_visible.return_value = True
    input_box = MagicMock()
    
    filter_mock = MagicMock()
    filter_mock.first = chat_elem
    chat_locator_mock = MagicMock()
    chat_locator_mock.filter.return_value = filter_mock
    input_loc = MagicMock()
    input_loc.first = input_box

    def locator_side_effect(selector):
        if "chat-item" in selector:
            return chat_locator_mock
        return input_loc

    mock_page.locator.side_effect = locator_side_effect
    
    mock_context = MagicMock()
    mock_context.pages = [mock_page]
    mock_playwright = MagicMock()
    mock_playwright.chromium.launch_persistent_context.return_value = mock_context
    mock_ctx = MagicMock()
    mock_ctx.__enter__.return_value = mock_playwright
    mock_ctx.__exit__.return_value = None
    
    with patch("tiktok_bot.engine.sync_playwright", return_value=mock_ctx), \
         patch.object(engine, "ensure_browser_installed"):
        # First daily run -> both should receive SeqStep1
        engine.dispatch_streaks_to_targets(force=True)
        filled_calls = [c[0][0] for c in input_box.fill.call_args_list]
        assert filled_calls == ["SeqStep1", "SeqStep1"]

        input_box.fill.reset_mock()
        # Second run -> both should receive SeqStep2
        engine.dispatch_streaks_to_targets(force=True)
        filled_calls2 = [c[0][0] for c in input_box.fill.call_args_list]
        assert filled_calls2 == ["SeqStep2", "SeqStep2"]


def test_open_interactive_login_requires_positive_signal_and_saves_state(tmp_path, monkeypatch):
    """Ensure bare 'messages' URL is not sufficient; positive signal is required and saves storage state."""
    monkeypatch.setattr("tiktok_bot.config.get_config_path", lambda: tmp_path / "config.json")
    monkeypatch.setattr("tiktok_bot.engine.get_browser_profile_dir", lambda: tmp_path / "browser_profile")
    monkeypatch.setattr("tiktok_bot.engine.get_browsers_dir", lambda: tmp_path / "browsers")
    
    cfg = ConfigManager()
    engine = TikTokEngine(cfg)
    
    mock_page = MagicMock()
    mock_page.url = "https://www.tiktok.com/messages"
    mock_page.is_closed.side_effect = [False, False, True]  # loop twice then close
    
    # 1. When positive signal locator is NOT visible
    mock_locator = MagicMock()
    mock_locator.first.is_visible.return_value = False
    mock_page.locator.return_value = mock_locator
    
    mock_context = MagicMock()
    mock_context.pages = [mock_page]
    mock_playwright = MagicMock()
    mock_playwright.chromium.launch_persistent_context.return_value = mock_context
    mock_ctx = MagicMock()
    mock_ctx.__enter__.return_value = mock_playwright
    mock_ctx.__exit__.return_value = None
    
    with patch("tiktok_bot.engine.sync_playwright", return_value=mock_ctx), \
         patch.object(engine, "ensure_browser_installed"), \
         patch("time.sleep"):
        auth1 = engine.open_interactive_login()
        # Should NOT authenticate because positive signal locator was not visible
        assert auth1 is False
        mock_context.storage_state.assert_not_called()

    # 2. When positive signal locator IS visible
    mock_page2 = MagicMock()
    mock_page2.url = "https://www.tiktok.com/messages"
    mock_page2.is_closed.return_value = False
    
    mock_locator2 = MagicMock()
    mock_locator2.first.is_visible.return_value = True
    mock_page2.locator.return_value = mock_locator2
    
    mock_context2 = MagicMock()
    mock_context2.pages = [mock_page2]
    mock_playwright2 = MagicMock()
    mock_playwright2.chromium.launch_persistent_context.return_value = mock_context2
    mock_ctx2 = MagicMock()
    mock_ctx2.__enter__.return_value = mock_playwright2
    mock_ctx2.__exit__.return_value = None
    
    with patch("tiktok_bot.engine.sync_playwright", return_value=mock_ctx2), \
         patch.object(engine, "ensure_browser_installed"), \
         patch("time.sleep"):
        auth2 = engine.open_interactive_login()
        assert auth2 is True
        mock_context2.storage_state.assert_called_once_with(
            path=str(engine.profile_dir / "storage_state.json")
        )


def test_engine_is_session_expired_flag(tmp_path, monkeypatch):
    monkeypatch.setattr("tiktok_bot.config.get_config_path", lambda: tmp_path / "config.json")
    monkeypatch.setattr("tiktok_bot.engine.get_browser_profile_dir", lambda: tmp_path / "browser_profile")
    monkeypatch.setattr("tiktok_bot.engine.get_browsers_dir", lambda: tmp_path / "browsers")

    cookies_dir = tmp_path / "browser_profile" / "Default" / "Network"
    cookies_dir.mkdir(parents=True)
    cookies_file = cookies_dir / "Cookies"
    cookies_file.write_bytes(b"dummy_cookie_data")

    cfg = ConfigManager()
    engine = TikTokEngine(cfg)
    assert engine.is_authenticated() is True

    # When marked expired, is_authenticated must return False
    engine.is_session_expired = True
    assert engine.is_authenticated() is False


def test_login_redirect_sets_session_expired_in_dispatch(tmp_path, monkeypatch):
    monkeypatch.setattr("tiktok_bot.config.get_config_path", lambda: tmp_path / "config.json")
    monkeypatch.setattr("tiktok_bot.engine.get_browser_profile_dir", lambda: tmp_path / "browser_profile")
    monkeypatch.setattr("tiktok_bot.engine.get_browsers_dir", lambda: tmp_path / "browsers")

    cfg = ConfigManager()
    cfg.set_friend_target("u1", "Target Friend", True)
    engine = TikTokEngine(cfg)

    mock_page = MagicMock()
    mock_page.url = "https://www.tiktok.com/login"
    mock_context = MagicMock()
    mock_context.pages = [mock_page]
    mock_playwright = MagicMock()
    mock_playwright.chromium.launch_persistent_context.return_value = mock_context
    mock_ctx = MagicMock()
    mock_ctx.__enter__.return_value = mock_playwright

    logs = []
    with patch("tiktok_bot.engine.sync_playwright", return_value=mock_ctx), \
         patch.object(engine, "ensure_browser_installed"):
        res = engine.dispatch_streaks_to_targets(force=True, log_callback=logs.append)
        assert res == {}
        assert engine.is_session_expired is True
        assert any("session expired" in log.lower() for log in logs)
        assert any("RE-LOGIN" in log for log in logs)


def test_login_redirect_sets_session_expired_in_send_test(tmp_path, monkeypatch):
    monkeypatch.setattr("tiktok_bot.config.get_config_path", lambda: tmp_path / "config.json")
    monkeypatch.setattr("tiktok_bot.engine.get_browser_profile_dir", lambda: tmp_path / "browser_profile")
    monkeypatch.setattr("tiktok_bot.engine.get_browsers_dir", lambda: tmp_path / "browsers")

    cfg = ConfigManager()
    engine = TikTokEngine(cfg)

    mock_page = MagicMock()
    mock_page.url = "https://www.tiktok.com/login?redirect_url=..."
    mock_context = MagicMock()
    mock_context.pages = [mock_page]
    mock_playwright = MagicMock()
    mock_playwright.chromium.launch_persistent_context.return_value = mock_context
    mock_ctx = MagicMock()
    mock_ctx.__enter__.return_value = mock_playwright

    logs = []
    with patch("tiktok_bot.engine.sync_playwright", return_value=mock_ctx), \
         patch.object(engine, "ensure_browser_installed"):
        ok = engine.send_single_test_message(user_id="u1", message="🔥", name="Friend", log_callback=logs.append)
        assert ok is False
        assert engine.is_session_expired is True
        assert any("session expired" in log.lower() for log in logs)
        assert any("RE-LOGIN" in log for log in logs)


def test_find_conversation_item_auto_scrolls(tmp_path, monkeypatch):
    monkeypatch.setattr("tiktok_bot.config.get_config_path", lambda: tmp_path / "config.json")
    monkeypatch.setattr("tiktok_bot.engine.get_browser_profile_dir", lambda: tmp_path / "browser_profile")
    monkeypatch.setattr("tiktok_bot.engine.get_browsers_dir", lambda: tmp_path / "browsers")

    cfg = ConfigManager()
    engine = TikTokEngine(cfg)

    mock_page = MagicMock()
    # 4 False results (initial conv-id & nickname check, 1st scroll conv-id & nickname check), then True on 2nd scroll
    vis_seq = [False, False, False, False, True]
    chat_elem = MagicMock()
    chat_elem.is_visible.side_effect = lambda: vis_seq.pop(0) if vis_seq else True

    filter_mock = MagicMock()
    filter_mock.first = chat_elem

    mock_loc = MagicMock()
    mock_loc.first = chat_elem
    mock_loc.filter.return_value = filter_mock
    mock_page.locator.return_value = mock_loc

    elem = engine._find_conversation_item(mock_page, "user_99", "Friend 99", max_scrolls=3)
    assert elem is not None
    assert mock_page.evaluate.called


def test_find_conversation_item_prefers_nickname_sub_element(tmp_path, monkeypatch):
    monkeypatch.setattr("tiktok_bot.config.get_config_path", lambda: tmp_path / "config.json")
    monkeypatch.setattr("tiktok_bot.engine.get_browser_profile_dir", lambda: tmp_path / "browser_profile")
    monkeypatch.setattr("tiktok_bot.engine.get_browsers_dir", lambda: tmp_path / "browsers")

    cfg = ConfigManager()
    engine = TikTokEngine(cfg)

    mock_page = MagicMock()
    chat_elem = MagicMock()
    chat_elem.is_visible.return_value = True

    filter_mock = MagicMock()
    filter_mock.first = chat_elem

    conv_id_loc = MagicMock()
    conv_id_elem = MagicMock()
    conv_id_elem.is_visible.return_value = False
    conv_id_loc.first = conv_id_elem

    nickname_loc = MagicMock()
    nickname_loc.filter.return_value = filter_mock

    def fake_locator(selector, **kwargs):
        if "data-conv-id" in selector:
            return conv_id_loc
        return nickname_loc

    mock_page.locator.side_effect = fake_locator

    elem = engine._find_conversation_item(mock_page, "user_1", "Alice")
    assert elem == chat_elem
    assert nickname_loc.filter.called


def test_dispatch_streaks_clears_session_expired_when_valid_and_sent(tmp_path, monkeypatch):
    monkeypatch.setattr("tiktok_bot.config.get_config_path", lambda: tmp_path / "config.json")
    monkeypatch.setattr("tiktok_bot.engine.get_browser_profile_dir", lambda: tmp_path / "browser_profile")
    monkeypatch.setattr("tiktok_bot.engine.get_browsers_dir", lambda: tmp_path / "browsers")

    cfg = ConfigManager()
    cfg.set_friend_target("u1", "Friend", True)
    engine = TikTokEngine(cfg)
    engine.is_session_expired = True

    mock_page = MagicMock()
    mock_page.url = "https://www.tiktok.com/messages"
    chat_elem = MagicMock()
    chat_elem.is_visible.return_value = True
    input_box = MagicMock()

    mock_loc = MagicMock()
    mock_loc.first = chat_elem
    mock_page.locator.return_value = mock_loc

    mock_context = MagicMock()
    mock_context.pages = [mock_page]
    mock_playwright = MagicMock()
    mock_playwright.chromium.launch_persistent_context.return_value = mock_context
    mock_ctx = MagicMock()
    mock_ctx.__enter__.return_value = mock_playwright

    with patch("tiktok_bot.engine.sync_playwright", return_value=mock_ctx), \
         patch.object(engine, "ensure_browser_installed"):
        res = engine.dispatch_streaks_to_targets(force=True)
        assert res.get("u1") is True
        assert engine.is_session_expired is False


def test_send_single_test_message_clears_session_expired(tmp_path, monkeypatch):
    monkeypatch.setattr("tiktok_bot.config.get_config_path", lambda: tmp_path / "config.json")
    monkeypatch.setattr("tiktok_bot.engine.get_browser_profile_dir", lambda: tmp_path / "browser_profile")
    monkeypatch.setattr("tiktok_bot.engine.get_browsers_dir", lambda: tmp_path / "browsers")

    cfg = ConfigManager()
    engine = TikTokEngine(cfg)
    engine.is_session_expired = True

    mock_page = MagicMock()
    mock_page.url = "https://www.tiktok.com/messages"
    chat_elem = MagicMock()
    chat_elem.is_visible.return_value = True

    mock_loc = MagicMock()
    mock_loc.first = chat_elem
    mock_page.locator.return_value = mock_loc

    mock_context = MagicMock()
    mock_context.pages = [mock_page]
    mock_playwright = MagicMock()
    mock_playwright.chromium.launch_persistent_context.return_value = mock_context
    mock_ctx = MagicMock()
    mock_ctx.__enter__.return_value = mock_playwright

    with patch("tiktok_bot.engine.sync_playwright", return_value=mock_ctx), \
         patch.object(engine, "ensure_browser_installed"):
        ok = engine.send_single_test_message(user_id="u1", message="🔥", name="Friend")
        assert ok is True
        assert engine.is_session_expired is False
