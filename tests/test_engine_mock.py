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

def test_ensure_browser_installed_already_present(tmp_path, monkeypatch):
    monkeypatch.setattr("tiktok_bot.config.get_config_path", lambda: tmp_path / "config.json")
    monkeypatch.setattr("tiktok_bot.engine.get_browser_profile_dir", lambda: tmp_path / "browser_profile")
    monkeypatch.setattr("tiktok_bot.engine.get_browsers_dir", lambda: tmp_path / "browsers")
    
    cfg = ConfigManager()
    engine = TikTokEngine(cfg)
    
    mock_playwright = MagicMock()
    mock_playwright.chromium.executable_path = "C:/fake/chromium.exe"
    
    mock_ctx = MagicMock()
    mock_ctx.__enter__.return_value = mock_playwright
    mock_ctx.__exit__.return_value = None
    
    with patch("tiktok_bot.engine.sync_playwright", return_value=mock_ctx):
        logs = []
        engine.ensure_browser_installed(log_callback=logs.append)
        assert len(logs) == 0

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
    mock_context.new_page.return_value = mock_page
    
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

def test_dispatch_streaks_to_targets_mocked(tmp_path, monkeypatch):
    monkeypatch.setattr("tiktok_bot.config.get_config_path", lambda: tmp_path / "config.json")
    monkeypatch.setattr("tiktok_bot.engine.get_browser_profile_dir", lambda: tmp_path / "browser_profile")
    monkeypatch.setattr("tiktok_bot.engine.get_browsers_dir", lambda: tmp_path / "browsers")
    
    cfg = ConfigManager()
    cfg.set_friend_target("user_1", "Alice", True)
    cfg.set_friend_target("user_2", "Bob", False)
    
    engine = TikTokEngine(cfg)
    
    mock_page = MagicMock()
    chat_elem = MagicMock()
    chat_elem.is_visible.return_value = True
    input_box = MagicMock()
    
    def mock_page_locator(selector):
        loc = MagicMock()
        if "Alice" in selector:
            loc.first = chat_elem
            return loc
        elif "contenteditable" in selector:
            loc.first = input_box
            return loc
        return loc
    
    mock_page.locator.side_effect = mock_page_locator
    mock_context = MagicMock()
    mock_context.new_page.return_value = mock_page
    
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
        chat_elem.click.assert_called_once()
        input_box.fill.assert_called_once_with("🔥")
        input_box.press.assert_called_once_with("Enter")
        assert cfg.get_friend_targets()["user_1"]["last_sent"] is not None

def test_open_interactive_login_mocked(tmp_path, monkeypatch):
    monkeypatch.setattr("tiktok_bot.config.get_config_path", lambda: tmp_path / "config.json")
    monkeypatch.setattr("tiktok_bot.engine.get_browser_profile_dir", lambda: tmp_path / "browser_profile")
    monkeypatch.setattr("tiktok_bot.engine.get_browsers_dir", lambda: tmp_path / "browsers")
    
    cfg = ConfigManager()
    engine = TikTokEngine(cfg)
    
    mock_page = MagicMock()
    mock_page.url = "https://www.tiktok.com/messages"
    mock_context = MagicMock()
    mock_context.new_page.return_value = mock_page
    
    mock_playwright = MagicMock()
    mock_playwright.chromium.launch_persistent_context.return_value = mock_context
    mock_ctx = MagicMock()
    mock_ctx.__enter__.return_value = mock_playwright
    mock_ctx.__exit__.return_value = None
    
    logs = []
    with patch("tiktok_bot.engine.sync_playwright", return_value=mock_ctx), \
         patch.object(engine, "ensure_browser_installed"):
        authenticated = engine.open_interactive_login(log_callback=logs.append)
        assert authenticated is True
        assert any("Authentication successful" in log for log in logs)

def test_ensure_browser_installed_downloads_on_failure(tmp_path, monkeypatch):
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
    
    mock_pw_main = MagicMock()
    with patch("tiktok_bot.engine.sync_playwright", return_value=mock_ctx), \
         patch("playwright.__main__.main", mock_pw_main):
        logs = []
        engine.ensure_browser_installed(log_callback=logs.append)
        assert any("Downloading Playwright browser components" in log for log in logs)
        mock_pw_main.assert_called_once()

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
        
        def mock_locator(sel):
            loc = MagicMock()
            if "Charlie" in sel:
                loc.first = chat_elem
            elif "contenteditable" in sel:
                loc.first = input_box
            return loc
            
        mock_page.locator.side_effect = mock_locator
        mock_context = MagicMock()
        mock_context.new_page.return_value = mock_page
        mock_playwright = MagicMock()
        mock_playwright.chromium.launch_persistent_context.return_value = mock_context
        mock_ctx = MagicMock()
        mock_ctx.__enter__.return_value = mock_playwright
        mock_ctx.__exit__.return_value = None
        
        with patch("tiktok_bot.engine.sync_playwright", return_value=mock_ctx):
            results = engine.dispatch_streaks_to_targets()
            assert results.get("chat_0") is True
            assert "chat_0" in cfg.get_friend_targets()

