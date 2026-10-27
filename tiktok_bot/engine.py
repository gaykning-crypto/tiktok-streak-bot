"""Playwright Automation Engine for TikTok Direct Messaging and Streaks."""
import os
import sys
import time
from typing import List, Dict, Any, Callable, Optional
from playwright.sync_api import sync_playwright
from tiktok_bot.paths import get_browser_profile_dir, get_browsers_dir
from tiktok_bot.config import ConfigManager

TIKTOK_MESSAGES_URL = "https://www.tiktok.com/messages"
TIKTOK_LOGIN_URL = "https://www.tiktok.com/login"

class TikTokEngine:
    def __init__(self, config_manager: ConfigManager):
        self.config = config_manager
        self.profile_dir = get_browser_profile_dir()
        self.browsers_dir = get_browsers_dir()
        os.environ["PLAYWRIGHT_BROWSERS_PATH"] = str(self.browsers_dir)

    def is_authenticated(self) -> bool:
        """Check if browser profile contains stored storage state or cookies."""
        cookies_file = self.profile_dir / "Default" / "Network" / "Cookies"
        storage_state = self.profile_dir / "storage_state.json"
        return cookies_file.exists() or storage_state.exists() or (self.profile_dir / "Default").exists()

    def ensure_browser_installed(self, log_callback: Optional[Callable[[str], None]] = None) -> None:
        """Verify Playwright chromium browser is installed or download it."""
        try:
            with sync_playwright() as p:
                _ = p.chromium.executable_path
        except Exception:
            if log_callback:
                log_callback("Downloading Playwright browser components (one-time setup)...")
            from playwright.__main__ import main as pw_main
            old_argv = sys.argv
            try:
                sys.argv = ["playwright", "install", "chromium"]
                pw_main()
            finally:
                sys.argv = old_argv

    def open_interactive_login(self, log_callback: Optional[Callable[[str], None]] = None) -> bool:
        """Open a visible browser session for the user to log in manually."""
        if log_callback:
            log_callback("Launching interactive login browser...")
        
        self.ensure_browser_installed(log_callback)
        authenticated = False
        with sync_playwright() as p:
            context = p.chromium.launch_persistent_context(
                user_data_dir=str(self.profile_dir),
                headless=False,
                args=["--disable-blink-features=AutomationControlled"]
            )
            page = context.new_page()
            page.goto(TIKTOK_MESSAGES_URL)
            
            if log_callback:
                log_callback("Please log in using QR code, Phone, or Password in the browser window.")
            
            start_time = time.time()
            while time.time() - start_time < 300:
                try:
                    if callable(getattr(page, "is_closed", None)) and page.is_closed() is True:
                        break
                    # If messages URL loaded or avatar/profile header present
                    if "messages" in str(page.url) or page.locator("header a[href*='@']").is_visible():
                        authenticated = True
                        break
                except Exception:
                    try:
                        if callable(getattr(page, "is_closed", None)) and page.is_closed() is True:
                            break
                    except Exception:
                        break
                time.sleep(1.5)
            
            try:
                context.close()
            except Exception:
                pass
        
        if authenticated and log_callback:
            log_callback("Authentication successful! Profile saved.")
        return authenticated

    def fetch_conversations(self) -> List[Dict[str, str]]:
        """Scrape active direct message conversation names and IDs."""
        results = []
        self.ensure_browser_installed()
        with sync_playwright() as p:
            context = p.chromium.launch_persistent_context(
                user_data_dir=str(self.profile_dir),
                headless=True,
                args=["--disable-blink-features=AutomationControlled"]
            )
            page = context.new_page()
            try:
                page.goto(TIKTOK_MESSAGES_URL, timeout=30000)
                page.wait_for_selector("[data-e2e='chat-item'], div[class*='DivItemContainer']", timeout=15000)
                items = page.locator("[data-e2e='chat-item'], div[class*='DivItemContainer']").all()
                for idx, item in enumerate(items):
                    try:
                        text = item.inner_text().split("\n")[0].strip()
                        if text:
                            results.append({"id": f"chat_{idx}", "name": text})
                    except Exception:
                        continue
            except Exception as e:
                print(f"[Engine] Could not load conversation list: {e}")
            finally:
                try:
                    context.close()
                except Exception:
                    pass
        return results

    def dispatch_streaks_to_targets(self, log_callback: Optional[Callable[[str], None]] = None) -> Dict[str, bool]:
        """Dispatch streak messages to all enabled targets."""
        targets = self.config.get_friend_targets()
        enabled_targets = {k: v for k, v in targets.items() if v.get("enabled", True)}
        
        if not enabled_targets:
            if log_callback:
                log_callback("No friends selected. Fetching active chats...")
            convs = self.fetch_conversations()
            for c in convs:
                self.config.set_friend_target(c["id"], c["name"], True)
            enabled_targets = self.config.get_friend_targets()

        results = {}
        self.ensure_browser_installed(log_callback)
        with sync_playwright() as p:
            context = p.chromium.launch_persistent_context(
                user_data_dir=str(self.profile_dir),
                headless=True,
                args=["--disable-blink-features=AutomationControlled"]
            )
            page = context.new_page()
            try:
                page.goto(TIKTOK_MESSAGES_URL, timeout=30000)
                page.wait_for_load_state("domcontentloaded")
                
                for user_id, info in enabled_targets.items():
                    name = info.get("name", user_id)
                    msg = self.config.get_next_message()
                    if log_callback:
                        log_callback(f"Sending '{msg}' to {name}...")
                    
                    try:
                        chat_elem = page.locator(f"text='{name}'").first
                        if chat_elem.is_visible():
                            chat_elem.click()
                            time.sleep(0.3)
                            
                            input_box = page.locator("div[contenteditable='true'], div[data-e2e='chat-input']").first
                            input_box.fill(msg)
                            input_box.press("Enter")
                            
                            self.config.record_streak_sent(user_id)
                            results[user_id] = True
                            if log_callback:
                                log_callback(f"✓ Sent streak to {name}")
                        else:
                            results[user_id] = False
                            if log_callback:
                                log_callback(f"✗ Could not find chat item for {name}")
                    except Exception as e:
                        results[user_id] = False
                        if log_callback:
                            log_callback(f"✗ Failed sending to {name}: {e}")
            finally:
                try:
                    context.close()
                except Exception:
                    pass
        return results
