"""Playwright Automation Engine for TikTok Direct Messaging and Streaks."""
import os
import re
import subprocess
import sys
import time
from datetime import datetime
from pathlib import Path
from typing import List, Dict, Any, Callable, Optional
from playwright.sync_api import sync_playwright
from tiktok_bot.paths import get_browser_profile_dir, get_browsers_dir
from tiktok_bot.config import ConfigManager

TIKTOK_MESSAGES_URL = "https://www.tiktok.com/messages"
TIKTOK_LOGIN_URL = "https://www.tiktok.com/login"

class TikTokEngine:
    def __init__(self, config_manager: ConfigManager, storage_state_path: Optional[str] = None):
        self.config = config_manager
        self.profile_dir = get_browser_profile_dir()
        self.browsers_dir = get_browsers_dir()
        self.storage_state_path = Path(storage_state_path) if storage_state_path else None
        self.is_session_expired = False
        os.environ["PLAYWRIGHT_BROWSERS_PATH"] = str(self.browsers_dir)

    def is_authenticated(self) -> bool:
        """Check if browser profile contains stored storage state or non-empty cookies."""
        if self.is_session_expired:
            return False

        if self.storage_state_path and self.storage_state_path.exists():
            return True

        cookies_file = self.profile_dir / "Default" / "Network" / "Cookies"
        storage_state = self.profile_dir / "storage_state.json"
        
        has_cookies = False
        try:
            has_cookies = cookies_file.exists() and cookies_file.stat().st_size > 0
        except (OSError, Exception):
            has_cookies = False

        has_storage = False
        try:
            has_storage = storage_state.exists() and storage_state.stat().st_size > 0
        except (OSError, Exception):
            has_storage = False

        return has_cookies or has_storage

    def ensure_browser_installed(self, log_callback: Optional[Callable[[str], None]] = None) -> None:
        """Verify Playwright chromium browser is installed or download it."""
        browser_installed = False
        try:
            with sync_playwright() as p:
                exec_path = p.chromium.executable_path
                if exec_path and Path(exec_path).exists():
                    browser_installed = True
        except Exception:
            browser_installed = False

        if not browser_installed:
            if log_callback:
                log_callback("Downloading Playwright browser components (one-time setup)...")
            try:
                from playwright._impl._driver import compute_driver_executable
                node, cli = compute_driver_executable()
                subprocess.run([node, cli, "install", "chromium"], env=os.environ, check=False)
            except Exception:
                subprocess.run(
                    [sys.executable, "-m", "playwright", "install", "chromium"],
                    env=os.environ,
                    check=False
                )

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
            page = context.pages[0] if context.pages else context.new_page()
            
            # Unpause and handle OAuth popups (Facebook/Google/Apple login)
            def handle_new_page(new_p):
                try:
                    new_p.bring_to_front()
                except Exception:
                    pass
            context.on("page", handle_new_page)

            page.goto(TIKTOK_MESSAGES_URL)
            
            if log_callback:
                log_callback("Please log in using QR code, Phone, or Password in the browser window.")
            
            start_time = time.time()
            while time.time() - start_time < 300:
                try:
                    if callable(getattr(page, "is_closed", None)) and page.is_closed() is True:
                        break
                    
                    url = str(page.url).lower() if getattr(page, "url", None) else ""
                    if "login" not in url:
                        positive_signal = False
                        try:
                            locator = page.locator("header a[href*='@'], [data-e2e='profile-icon'], div[data-e2e='chat-item'], [data-e2e='dm-new-conversation-item'], div[class*='DivItemContainer'], [data-e2e='inbox-icon']")
                            positive_signal = bool(locator.first.is_visible())
                        except Exception:
                            positive_signal = False
                        
                        if positive_signal:
                            authenticated = True
                            break
                except Exception:
                    try:
                        if callable(getattr(page, "is_closed", None)) and page.is_closed() is True:
                            break
                    except Exception:
                        break
                
                # Use page.wait_for_timeout so Playwright services CDP events and unpauses popups
                try:
                    page.wait_for_timeout(1000)
                except Exception:
                    time.sleep(1.0)
            
            if authenticated:
                self.is_session_expired = False
                try:
                    context.storage_state(path=str(self.profile_dir / "storage_state.json"))
                except Exception as e:
                    if log_callback:
                        log_callback(f"Warning: Failed to save storage state: {e}")

            try:
                context.close()
            except Exception:
                pass
        
        if authenticated and log_callback:
            log_callback("Authentication successful! Profile saved.")
        return authenticated

    def disconnect(self) -> None:
        """Clear authenticated session profile to allow unpairing/re-login."""
        self.is_session_expired = False
        storage_state = self.profile_dir / "storage_state.json"
        if storage_state.exists():
            try:
                storage_state.unlink()
            except Exception:
                pass
        cookies_dir = self.profile_dir / "Default"
        if cookies_dir.exists():
            import shutil
            try:
                shutil.rmtree(cookies_dir, ignore_errors=True)
            except Exception:
                pass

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
            page = context.pages[0] if context.pages else context.new_page()
            try:
                page.goto(TIKTOK_MESSAGES_URL, timeout=30000)
                if "login" in page.url.lower():
                    self.is_session_expired = True
                    print("[Engine] Session expired or redirected to login.")
                    return []
                else:
                    self.is_session_expired = False
                try:
                    page.wait_for_selector("[data-e2e='dm-new-conversation-item'], [data-e2e='chat-item']", timeout=15000)
                except Exception:
                    pass
                
                items = page.locator("[data-e2e='dm-new-conversation-item'], [data-e2e='chat-item']").all()
                ignore_phrases = [
                    "started following you", "liked your video", "mentioned you",
                    "commented on", "system notifications", "you shared a video",
                    "shared a video", "deleted a message", "sent a sticker",
                    "you sent a sticker", "sent a photo", "sent an audio",
                    "this message type isn’t supported", "this message type isn't supported",
                    "download tiktok app to view this message", "left the group",
                    "damn it worked"
                ]

                for idx, item in enumerate(items):
                    try:
                        lower_raw = item.inner_text().lower()
                        # Strictly ignore notification items like follows, likes, and mentions
                        if any(act in lower_raw for act in ["started following you", "liked your video", "mentioned you", "commented on", "system notifications"]):
                            continue

                        # Extract nickname ONLY from explicit nickname elements
                        text = ""
                        nickname_elem = item.locator(
                            "[data-e2e='dm-new-conversation-nickname'] [class*='SpanNicknameText'], "
                            "[data-e2e='dm-new-conversation-nickname'], "
                            "[class*='SpanNicknameText'], "
                            "[class*='PInfoNickname'], "
                            "[data-e2e='chat-item-name']"
                        ).first

                        try:
                            raw = None
                            if hasattr(nickname_elem, "text_content"):
                                raw = nickname_elem.text_content()
                            if (not isinstance(raw, str) or not raw.strip()) and hasattr(nickname_elem, "inner_text"):
                                raw = nickname_elem.inner_text()
                            if isinstance(raw, str):
                                text = raw.strip()
                        except Exception:
                            pass

                        # Strict validation: must have non-empty nickname and cannot match ignore phrases
                        if not text:
                            continue
                        if any(p in text.lower() for p in ignore_phrases):
                            continue

                        # Extract preview text to verify candidate is not a message snippet
                        try:
                            extract_elem = item.locator("[class*='SpanInfoExtract'], [class*='InfoExtract'], [data-e2e='conversation-extract']").first
                            if extract_elem and extract_elem != nickname_elem:
                                raw_preview = extract_elem.text_content() if hasattr(extract_elem, "text_content") else None
                                if (not isinstance(raw_preview, str) or not raw_preview.strip()) and hasattr(extract_elem, "inner_text"):
                                    raw_preview = extract_elem.inner_text()
                                if isinstance(raw_preview, str) and raw_preview.strip() and text == raw_preview.strip():
                                    continue
                        except Exception:
                            pass
                        
                        conv_id = item.get_attribute("data-conv-id")
                        if not conv_id:
                            clean_id = re.sub(r'\W+', '_', text.strip().lower()).strip('_')
                            conv_id = f"chat_{clean_id}" if clean_id else f"contact_{idx}"
                        
                        # Avoid duplicates in list
                        if not any(r["id"] == conv_id for r in results):
                            results.append({"id": conv_id, "name": text})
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

    def _find_conversation_item(self, page, user_id: str, name: str = "", max_scrolls: int = 5):
        """Find a conversation item by user_id or nickname, auto-scrolling if virtualized offscreen."""
        def _get_candidate():
            try:
                elem = page.locator(f"[data-conv-id='{user_id}']").first
                if hasattr(elem, "is_visible") and elem.is_visible():
                    return elem
            except Exception:
                pass
            if name:
                # 1. Target nickname sub-element specifically to avoid matching message snippets
                try:
                    nickname_sub = "[data-e2e='dm-new-conversation-nickname'], [class*='SpanNicknameText'], [class*='PInfoNickname'], [data-e2e='chat-item-name']"
                    elem = page.locator(
                        "[data-e2e='dm-new-conversation-item'], [data-e2e='chat-item'], div[class*='DivItemContainer']"
                    ).filter(has=page.locator(nickname_sub, has_text=name)).first
                    if hasattr(elem, "is_visible") and elem.is_visible():
                        return elem
                except Exception:
                    pass
                # 2. Fallback to broad container match if specific nickname selector not present
                try:
                    elem = page.locator(
                        "[data-e2e='dm-new-conversation-item'], [data-e2e='chat-item'], div[class*='DivItemContainer']"
                    ).filter(has_text=name).first
                    if hasattr(elem, "is_visible") and elem.is_visible():
                        return elem
                except Exception:
                    pass
            return None

        found = _get_candidate()
        if found:
            return found

        # Auto-scroll conversation list to hydrate offscreen items
        for _ in range(max_scrolls):
            try:
                if hasattr(page, "evaluate"):
                    page.evaluate("""() => {
                        const list = document.querySelector("[data-e2e='dm-new-conversation-list']") || 
                                     document.querySelector("[data-e2e='chat-list']") ||
                                     document.querySelector("div[class*='DivItemContainer']")?.parentElement;
                        if (list) {
                            list.scrollTop += 350;
                        } else {
                            window.scrollBy(0, 350);
                        }
                    }""")
                if hasattr(page, "wait_for_timeout"):
                    page.wait_for_timeout(350)
                else:
                    time.sleep(0.35)
                found = _get_candidate()
                if found:
                    return found
            except Exception:
                break

        # Reset scroll position
        try:
            if hasattr(page, "evaluate"):
                page.evaluate("""() => {
                    const list = document.querySelector("[data-e2e='dm-new-conversation-list']") || 
                                 document.querySelector("[data-e2e='chat-list']") ||
                                 document.querySelector("div[class*='DivItemContainer']")?.parentElement;
                    if (list) list.scrollTop = 0;
                }""")
        except Exception:
            pass

        return None

    def dispatch_streaks_to_targets(self, force: bool = False, log_callback: Optional[Callable[[str], None]] = None) -> Dict[str, bool]:
        """Dispatch streak messages to all enabled targets."""
        targets = self.config.get_friend_targets()
        enabled_targets = {k: v for k, v in targets.items() if v.get("enabled", False)}
        
        if not enabled_targets:
            if log_callback:
                log_callback("No friends selected. Please check friends in FRIENDS / TARGETS tab.")
            return {}

        results = {}
        today = datetime.now().strftime("%Y-%m-%d")
        if not force:
            pending = {k: v for k, v in enabled_targets.items() if not (v.get("last_sent") or "").startswith(today)}
            if not pending:
                if log_callback:
                    log_callback(f"All {len(enabled_targets)} selected friend(s) already received streaks today. Zero duplicates sent.")
                return {}

        is_sequential = (self.config.get_message_mode() == "sequential")
        sequential_msg = self.config.get_next_message() if is_sequential else None

        self.ensure_browser_installed(log_callback)
        with sync_playwright() as p:
            browser = None
            if self.storage_state_path and self.storage_state_path.exists():
                browser = p.chromium.launch(
                    headless=True,
                    args=["--disable-blink-features=AutomationControlled"]
                )
                context = browser.new_context(storage_state=str(self.storage_state_path))
            else:
                context = p.chromium.launch_persistent_context(
                    user_data_dir=str(self.profile_dir),
                    headless=True,
                    args=["--disable-blink-features=AutomationControlled"]
                )
            page = context.pages[0] if context.pages else context.new_page()
            try:
                page.goto(TIKTOK_MESSAGES_URL, timeout=30000)
                page.wait_for_load_state("domcontentloaded")
                if "login" in page.url.lower():
                    self.is_session_expired = True
                    if log_callback:
                        log_callback("✗ TikTok session expired. Redirected to login page.")
                        log_callback("Please click 'CONNECT TIKTOK' in the top right to re-login.")
                    return {}
                else:
                    self.is_session_expired = False
                try:
                    page.wait_for_selector("[data-e2e='dm-new-conversation-item'], [data-e2e='chat-item'], div[class*='DivItemContainer']", timeout=15000)
                except Exception as e:
                    if log_callback:
                        log_callback(f"Warning: Waiting for chat list selector timed out: {e}")
                
                for user_id, info in enabled_targets.items():
                    name = info.get("name", user_id)
                    last_sent = info.get("last_sent") or ""
                    if not force and last_sent.startswith(today):
                        if log_callback:
                            log_callback(f"Already sent streak to {name} today. Skipping.")
                        continue

                    msg = sequential_msg if is_sequential else self.config.get_next_message()
                    if log_callback:
                        log_callback(f"Sending '{msg}' to {name}...")
                    
                    try:
                        # Find chat element with auto-scrolling support
                        chat_elem = self._find_conversation_item(page, user_id, name)
                        
                        if chat_elem and chat_elem.is_visible():
                            chat_elem.click()
                            time.sleep(0.5)
                            
                            input_box = page.locator("div[data-e2e='dm-new-input-editor'] div[contenteditable='true'], div[contenteditable='true'], div[data-e2e='chat-input']").first
                            input_box.focus()
                            time.sleep(0.1)
                            input_box.fill(msg)
                            input_box.press("Enter")
                            time.sleep(1.0)
                            
                            self.config.record_streak_sent(user_id)
                            self.is_session_expired = False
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
                    if self.storage_state_path:
                        context.storage_state(path=str(self.storage_state_path))
                except Exception:
                    pass
                try:
                    context.close()
                except Exception:
                    pass
                if browser:
                    try:
                        browser.close()
                    except Exception:
                        pass
        return results

    def send_single_test_message(self, user_id: str, message: str, name: str = "", log_callback: Optional[Callable[[str], None]] = None) -> bool:
        """Send a single test message to a specific conversation to verify delivery."""
        target_name = name or user_id
        if log_callback:
            log_callback(f"[TEST] Preparing test message '{message}' to {target_name}...")
        
        self.ensure_browser_installed(log_callback)
        success = False
        with sync_playwright() as p:
            context = p.chromium.launch_persistent_context(
                user_data_dir=str(self.profile_dir),
                headless=True,
                args=["--disable-blink-features=AutomationControlled"]
            )
            page = context.pages[0] if context.pages else context.new_page()
            try:
                page.goto(TIKTOK_MESSAGES_URL, timeout=30000)
                page.wait_for_load_state("domcontentloaded")
                if "login" in page.url.lower():
                    self.is_session_expired = True
                    if log_callback:
                        log_callback("[TEST] ✗ Session expired. TikTok redirected to login. Please click 'CONNECT TIKTOK' to re-authenticate.")
                    return False
                else:
                    self.is_session_expired = False
                try:
                    page.wait_for_selector("[data-e2e='dm-new-conversation-item'], [data-e2e='chat-item'], div[class*='DivItemContainer']", timeout=15000)
                except Exception:
                    pass
                
                chat_elem = self._find_conversation_item(page, user_id, target_name)
                
                if chat_elem and chat_elem.is_visible():
                    chat_elem.click()
                    time.sleep(0.5)
                    
                    input_box = page.locator("div[data-e2e='dm-new-input-editor'] div[contenteditable='true'], div[contenteditable='true'], div[data-e2e='chat-input']").first
                    input_box.focus()
                    time.sleep(0.1)
                    input_box.fill(message)
                    input_box.press("Enter")
                    time.sleep(1.0)
                    
                    self.config.record_streak_sent(user_id)
                    self.is_session_expired = False
                    success = True
                    if log_callback:
                        log_callback(f"[TEST] ✓ Test message '{message}' sent successfully to {target_name}!")
                else:
                    if log_callback:
                        log_callback(f"[TEST] ✗ Could not find chat conversation for {target_name}")
            except Exception as e:
                if log_callback:
                    log_callback(f"[TEST] ✗ Error sending test message: {e}")
            finally:
                try:
                    context.close()
                except Exception:
                    pass
        return success
