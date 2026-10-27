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
    """When executable_path does not exist on disk, subprocess.run should be called."""
    monkeypatch.setattr("tiktok_bot.config.get_config_path", lambda: tmp_path / "config.json")
    monkeypatch.setattr("tiktok_bot.engine.get_browser_profile_dir", lambda: tmp_path / "browser_profile")
    monkeypatch.setattr("tiktok_bot.engine.get_browsers_dir", lambda: tmp_path / "browsers")
    
    cfg = ConfigManager()
    engine = TikTokEngine(cfg)
    
    mock_playwright = MagicMock()
    # Path that does not exist
    mock_playwright.chromium.executable_path = str(tmp_path / "nonexistent" / "chrome.exe")
    mock_ctx = MagicMock()
    mock_ctx.__enter__.return_value = mock_playwright
    mock_ctx.__exit__.return_value = None
    
    with patch("tiktok_bot.engine.sync_playwright", return_value=mock_ctx), \
         patch("tiktok_bot.engine.subprocess.run") as mock_run:
        logs = []
        engine.ensure_browser_installed(log_callback=logs.append)
        assert any("Downloading Playwright browser components" in log for log in logs)
        mock_run.assert_called_once_with(
            [sys.executable, "-m", "playwright", "install", "chromium"],
            env=os.environ,
            check=False
        )

def test_ensure_browser_installed_downloads_on_exception(tmp_path, monkeypatch):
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
    item2 = MagicMock()
    item2.inner_text.return_value = "Bob\nStreak!"
    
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
        assert convs[0] == {"id": "chat_0", "name": "Alice"}
        assert convs[1] == {"id": "chat_1", "name": "Bob"}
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
    
    # get_by_text is used instead of brittle f"text='{name}'" locator
    chat_loc = MagicMock()
    chat_loc.first = chat_elem
    mock_page.get_by_text.return_value = chat_loc

    input_loc = MagicMock()
    input_loc.first = input_box
    mock_page.locator.return_value = input_loc
    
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
            "[data-e2e='chat-item'], div[class*='DivItemContainer']",
            timeout=15000
        )
        mock_page.get_by_text.assert_called_with("Alice O'Connor", exact=False)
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

def test_dispatch_streaks_auto_fetches_when_no_targets(tmp_path, monkeypatch):
    monkeypatch.setattr("tiktok_bot.config.get_config_path", lambda: tmp_path / "config.json")
    monkeypatch.setattr("tiktok_bot.engine.get_browser_profile_dir", lambda: tmp_path / "browser_profile")
    monkeypatch.setattr("tiktok_bot.engine.get_browsers_dir", lambda: tmp_path / "browsers")
    
    cfg = ConfigManager()
    engine = TikTokEngine(cfg)
    
    assert len(cfg.get_friend_targets()) == 0
    
    # Mock fetch_conversations
    with patch.object(engine, "fetch_conversations", return_value=[{"id": "chat_0", "name": "Charlie"}]), \
         patch.object(engine, "ensure_browser_installed"):
        
        mock_page = MagicMock()
        chat_elem = MagicMock()
        chat_elem.is_visible.return_value = True
        input_box = MagicMock()
        
        chat_loc = MagicMock()
        chat_loc.first = chat_elem
        mock_page.get_by_text.return_value = chat_loc

        input_loc = MagicMock()
        input_loc.first = input_box
        mock_page.locator.return_value = input_loc
        
        mock_context = MagicMock()
        mock_context.pages = [mock_page]
        mock_playwright = MagicMock()
        mock_playwright.chromium.launch_persistent_context.return_value = mock_context
        mock_ctx = MagicMock()
        mock_ctx.__enter__.return_value = mock_playwright
        mock_ctx.__exit__.return_value = None
        
        with patch("tiktok_bot.engine.sync_playwright", return_value=mock_ctx):
            results = engine.dispatch_streaks_to_targets()
            assert results.get("chat_0") is True
            assert "chat_0" in cfg.get_friend_targets()
