# TikTok Streak Automator Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Build a standalone, clean monochrome Windows desktop "cheat menu" application that automates TikTok daily streaks for friends with zero setup defaults, background scheduling, AppData storage, and a 1-click `.exe` packager.

**Architecture:** A Python desktop app with CustomTkinter for a minimalist black-and-white utilitarian interface, a persistent-session Playwright engine for TikTok Web DMs, a background scheduler thread with timezone awareness, and state persisted in `%APPDATA%\TikTokStreakBot\`.

**Tech Stack:** Python 3.14+, CustomTkinter, Playwright, pystray, PyInstaller, pytest.

## Global Constraints

- **Platform**: Windows 10 / 11 64-bit.
- **Storage Root**: Must strictly store all mutable data (configs, browser profiles, logs) in `%APPDATA%\TikTokStreakBot\`.
- **UI Aesthetic**: Clean, minimalist monochrome / black-and-white utilitarian style (sharp borders, crisp high-contrast black/white/dark-gray, no vibrant neon clutter).
- **Execution Speed**: Direct, fast message input and dispatch without artificial typing slowdowns.
- **Packaging**: Must compile to a portable standalone executable `TikTokStreakBot.exe` via PyInstaller.

---

### Task 1: %APPDATA% Storage & Path Resolver

**Files:**
- Create: `tiktok_bot/__init__.py`
- Create: `tiktok_bot/paths.py`
- Test: `tests/test_paths.py`

**Interfaces:**
- Produces:
  - `get_app_data_dir() -> Path`
  - `get_config_path() -> Path`
  - `get_browser_profile_dir() -> Path`
  - `get_browsers_dir() -> Path`
  - `get_log_path() -> Path`
  - `ensure_app_dirs() -> None`

- [ ] **Step 1: Write the failing test for paths**

```python
# tests/test_paths.py
import os
from pathlib import Path
from tiktok_bot.paths import (
    get_app_data_dir,
    get_config_path,
    get_browser_profile_dir,
    get_browsers_dir,
    get_log_path,
    ensure_app_dirs
)

def test_paths_structure():
    app_data = get_app_data_dir()
    assert "TikTokStreakBot" in str(app_data)
    assert get_config_path() == app_data / "config.json"
    assert get_browser_profile_dir() == app_data / "browser_profile"
    assert get_browsers_dir() == app_data / "browsers"
    assert get_log_path() == app_data / "app.log"

def test_ensure_app_dirs(tmp_path, monkeypatch):
    monkeypatch.setenv("APPDATA", str(tmp_path))
    ensure_app_dirs()
    target = tmp_path / "TikTokStreakBot"
    assert target.exists()
    assert (target / "browser_profile").exists()
    assert (target / "browsers").exists()
```

- [ ] **Step 2: Run test to verify failure**

Run: `pytest tests/test_paths.py -v`  
Expected: FAIL with ModuleNotFoundError: No module named 'tiktok_bot'

- [ ] **Step 3: Implement `tiktok_bot/paths.py`**

```python
# tiktok_bot/__init__.py
"""TikTok Streak Automator package."""
__version__ = "1.0.0"

# tiktok_bot/paths.py
import os
from pathlib import Path

APP_NAME = "TikTokStreakBot"

def get_app_data_dir() -> Path:
    app_data_base = os.environ.get("APPDATA")
    if not app_data_base:
        app_data_base = str(Path.home() / "AppData" / "Roaming")
    return Path(app_data_base) / APP_NAME

def get_config_path() -> Path:
    return get_app_data_dir() / "config.json"

def get_browser_profile_dir() -> Path:
    return get_app_data_dir() / "browser_profile"

def get_browsers_dir() -> Path:
    return get_app_data_dir() / "browsers"

def get_log_path() -> Path:
    return get_app_data_dir() / "app.log"

def ensure_app_dirs() -> None:
    root = get_app_data_dir()
    root.mkdir(parents=True, exist_ok=True)
    get_browser_profile_dir().mkdir(parents=True, exist_ok=True)
    get_browsers_dir().mkdir(parents=True, exist_ok=True)
```

- [ ] **Step 4: Run test to verify it passes**

Run: `pytest tests/test_paths.py -v`  
Expected: PASS

- [ ] **Step 5: Commit**

```bash
git add tiktok_bot/__init__.py tiktok_bot/paths.py tests/test_paths.py
git commit -m "feat: add AppData paths and directory resolver"
```

---

### Task 2: Configuration & State Management

**Files:**
- Create: `tiktok_bot/config.py`
- Test: `tests/test_config.py`

**Interfaces:**
- Consumes: `tiktok_bot.paths.get_config_path`
- Produces:
  - `class ConfigManager`:
    - `load() -> dict`
    - `save() -> None`
    - `get_schedule_time() -> str`
    - `set_schedule_time(time_str: str) -> None`
    - `get_timezone() -> str`
    - `set_timezone(tz: str) -> None`
    - `get_message_mode() -> str` ("default", "random", "sequential")
    - `set_message_mode(mode: str) -> None`
    - `get_next_message() -> str`
    - `set_friend_target(user_id: str, name: str, enabled: bool) -> None`
    - `get_friend_targets() -> dict`
    - `record_streak_sent(user_id: str) -> None`

- [ ] **Step 1: Write failing tests for ConfigManager**

```python
# tests/test_config.py
import json
from pathlib import Path
from tiktok_bot.config import ConfigManager

def test_default_config_creation(tmp_path, monkeypatch):
    test_cfg = tmp_path / "config.json"
    monkeypatch.setattr("tiktok_bot.config.get_config_path", lambda: test_cfg)
    
    cfg = ConfigManager()
    data = cfg.load()
    
    assert data["schedule"]["time"] == "23:00"
    assert data["messages"]["mode"] == "default"
    assert data["messages"]["default_text"] == "🔥"
    assert cfg.get_next_message() == "🔥"

def test_sequential_message_rotation(tmp_path, monkeypatch):
    test_cfg = tmp_path / "config.json"
    monkeypatch.setattr("tiktok_bot.config.get_config_path", lambda: test_cfg)
    
    cfg = ConfigManager()
    cfg.set_message_mode("sequential")
    cfg.set_custom_pool(["A", "B", "C"])
    
    assert cfg.get_next_message() == "A"
    assert cfg.get_next_message() == "B"
    assert cfg.get_next_message() == "C"
    assert cfg.get_next_message() == "A"

def test_friend_target_management(tmp_path, monkeypatch):
    test_cfg = tmp_path / "config.json"
    monkeypatch.setattr("tiktok_bot.config.get_config_path", lambda: test_cfg)
    
    cfg = ConfigManager()
    cfg.set_friend_target("u100", "Alice", True)
    cfg.set_friend_target("u200", "Bob", False)
    
    targets = cfg.get_friend_targets()
    assert targets["u100"]["enabled"] is True
    assert targets["u200"]["enabled"] is False
```

- [ ] **Step 2: Run test to verify failure**

Run: `pytest tests/test_config.py -v`  
Expected: FAIL with ModuleNotFoundError or AttributeError

- [ ] **Step 3: Implement `tiktok_bot/config.py`**

```python
# tiktok_bot/config.py
import json
import random
from datetime import datetime
from pathlib import Path
from typing import Dict, Any, List
from tiktok_bot.paths import get_config_path, ensure_app_dirs

DEFAULT_CONFIG: Dict[str, Any] = {
    "version": "1.0.0",
    "schedule": {
        "enabled": True,
        "time": "23:00",
        "timezone": "local",
        "send_before_midnight_default": True
    },
    "messages": {
        "mode": "default",  # "default", "random", "sequential"
        "default_text": "🔥",
        "custom_pool": ["🔥", "Streak! ⏰", "Daily check-in 👋", "🔥🔥🔥"],
        "sequential_index": 0
    },
    "friends": {
        "auto_include_new": True,
        "selected": {}
    },
    "settings": {
        "minimize_to_tray": True,
        "run_on_startup": False
    }
}

class ConfigManager:
    def __init__(self):
        ensure_app_dirs()
        self.config_path = get_config_path()
        self._data: Dict[str, Any] = {}
        self.load()

    def load(self) -> Dict[str, Any]:
        if not self.config_path.exists():
            self._data = dict(DEFAULT_CONFIG)
            self.save()
        else:
            try:
                with open(self.config_path, "r", encoding="utf-8") as f:
                    self._data = json.load(f)
            except Exception:
                self._data = dict(DEFAULT_CONFIG)
                self.save()
        return self._data

    def save(self) -> None:
        with open(self.config_path, "w", encoding="utf-8") as f:
            json.dump(self._data, f, indent=2, ensure_ascii=False)

    def get_schedule_time(self) -> str:
        return self._data.get("schedule", {}).get("time", "23:00")

    def set_schedule_time(self, time_str: str) -> None:
        self._data.setdefault("schedule", {})["time"] = time_str
        self.save()

    def get_timezone(self) -> str:
        return self._data.get("schedule", {}).get("timezone", "local")

    def set_timezone(self, tz: str) -> None:
        self._data.setdefault("schedule", {})["timezone"] = tz
        self.save()

    def get_message_mode(self) -> str:
        return self._data.get("messages", {}).get("mode", "default")

    def set_message_mode(self, mode: str) -> None:
        if mode in ("default", "random", "sequential"):
            self._data.setdefault("messages", {})["mode"] = mode
            self.save()

    def set_custom_pool(self, pool: List[str]) -> None:
        self._data.setdefault("messages", {})["custom_pool"] = pool
        self.save()

    def get_custom_pool(self) -> List[str]:
        return self._data.get("messages", {}).get("custom_pool", ["🔥"])

    def get_next_message(self) -> str:
        mode = self.get_message_mode()
        messages_cfg = self._data.setdefault("messages", {})
        
        if mode == "default":
            return messages_cfg.get("default_text", "🔥")
        
        pool = messages_cfg.get("custom_pool", ["🔥"])
        if not pool:
            return "🔥"
            
        if mode == "random":
            return random.choice(pool)
            
        if mode == "sequential":
            idx = messages_cfg.get("sequential_index", 0)
            if idx >= len(pool):
                idx = 0
            msg = pool[idx]
            messages_cfg["sequential_index"] = (idx + 1) % len(pool)
            self.save()
            return msg
            
        return "🔥"

    def set_friend_target(self, user_id: str, name: str, enabled: bool) -> None:
        selected = self._data.setdefault("friends", {}).setdefault("selected", {})
        if user_id not in selected:
            selected[user_id] = {"name": name, "enabled": enabled, "last_sent": None}
        else:
            selected[user_id]["name"] = name
            selected[user_id]["enabled"] = enabled
        self.save()

    def get_friend_targets(self) -> Dict[str, Any]:
        return self._data.get("friends", {}).get("selected", {})

    def record_streak_sent(self, user_id: str) -> None:
        selected = self._data.setdefault("friends", {}).setdefault("selected", {})
        if user_id in selected:
            selected[user_id]["last_sent"] = datetime.now().isoformat()
            self.save()
```

- [ ] **Step 4: Run test to verify it passes**

Run: `pytest tests/test_config.py -v`  
Expected: PASS

- [ ] **Step 5: Commit**

```bash
git add tiktok_bot/config.py tests/test_config.py
git commit -m "feat: implement config manager with message modes and target persistence"
```

---

### Task 3: Scheduling & Timezone Engine

**Files:**
- Create: `tiktok_bot/scheduler.py`
- Test: `tests/test_scheduler.py`

**Interfaces:**
- Consumes: `tiktok_bot.config.ConfigManager`
- Produces:
  - `class SchedulerEngine`:
    - `get_next_run_seconds() -> float`
    - `is_due() -> bool`
    - `start(callback: Callable[[], None]) -> None`
    - `stop() -> None`

- [ ] **Step 1: Write failing tests for scheduler logic**

```python
# tests/test_scheduler.py
from datetime import datetime, timedelta
from tiktok_bot.scheduler import calculate_seconds_until_next_run

def test_next_run_calculation_future_today():
    now = datetime(2026, 10, 28, 14, 0, 0)
    target_time_str = "23:00"
    secs = calculate_seconds_until_next_run(target_time_str, now=now)
    # 9 hours later = 9 * 3600 = 32400 seconds
    assert secs == 32400

def test_next_run_calculation_past_time_rolls_to_tomorrow():
    now = datetime(2026, 10, 28, 23, 30, 0)
    target_time_str = "23:00"
    secs = calculate_seconds_until_next_run(target_time_str, now=now)
    # 23 hours 30 mins later = 23.5 * 3600 = 84600 seconds
    assert secs == 84600
```

- [ ] **Step 2: Run test to verify failure**

Run: `pytest tests/test_scheduler.py -v`  
Expected: FAIL with ModuleNotFoundError: No module named 'tiktok_bot.scheduler'

- [ ] **Step 3: Implement `tiktok_bot/scheduler.py`**

```python
# tiktok_bot/scheduler.py
import threading
import time
from datetime import datetime, timedelta
from typing import Callable, Optional
from tiktok_bot.config import ConfigManager

def calculate_seconds_until_next_run(target_time_str: str, now: Optional[datetime] = None) -> float:
    if now is None:
        now = datetime.now()
    
    parts = target_time_str.split(":")
    hour = int(parts[0])
    minute = int(parts[1]) if len(parts) > 1 else 0
    
    target = now.replace(hour=hour, minute=minute, second=0, microsecond=0)
    if target <= now:
        target += timedelta(days=1)
        
    return (target - now).total_seconds()

class SchedulerEngine:
    def __init__(self, config_manager: ConfigManager):
        self.config = config_manager
        self._running = False
        self._thread: Optional[threading.Thread] = None
        self._callback: Optional[Callable[[], None]] = None

    def get_seconds_until_next_run(self) -> float:
        schedule_time = self.config.get_schedule_time()
        return calculate_seconds_until_next_run(schedule_time)

    def start(self, callback: Callable[[], None]) -> None:
        self._callback = callback
        self._running = True
        self._thread = threading.Thread(target=self._loop, daemon=True)
        self._thread.start()

    def stop(self) -> None:
        self._running = False

    def _loop(self) -> None:
        while self._running:
            delay = self.get_seconds_until_next_run()
            # Sleep in small slices to respond quickly to stops or config changes
            start_target = time.time() + delay
            while self._running and time.time() < start_target:
                time.sleep(1.0)
            
            if self._running and self._callback:
                try:
                    self._callback()
                except Exception as e:
                    print(f"[Scheduler] Error during callback execution: {e}")
                # Wait 65 seconds to prevent re-triggering during the same target minute
                time.sleep(65.0)
```

- [ ] **Step 4: Run test to verify it passes**

Run: `pytest tests/test_scheduler.py -v`  
Expected: PASS

- [ ] **Step 5: Commit**

```bash
git add tiktok_bot/scheduler.py tests/test_scheduler.py
git commit -m "feat: implement scheduler calculation and background timer thread"
```

---

### Task 4: Playwright Automation Engine

**Files:**
- Create: `tiktok_bot/engine.py`
- Test: `tests/test_engine_mock.py`

**Interfaces:**
- Consumes: `tiktok_bot.paths`, `tiktok_bot.config.ConfigManager`
- Produces:
  - `class TikTokEngine`:
    - `is_authenticated() -> bool`
    - `open_interactive_login(on_success: Callable[[], None]) -> None`
    - `fetch_conversations() -> List[Dict[str, str]]`
    - `send_streak_message(conversation_id: str, message: str) -> bool`
    - `dispatch_streaks_to_targets(log_callback: Callable[[str], None]) -> Dict[str, bool]`

- [ ] **Step 1: Write test for engine logic with mock Playwright**

```python
# tests/test_engine_mock.py
from unittest.mock import MagicMock
from tiktok_bot.engine import TikTokEngine
from tiktok_bot.config import ConfigManager

def test_engine_initialization(tmp_path, monkeypatch):
    monkeypatch.setattr("tiktok_bot.config.get_config_path", lambda: tmp_path / "config.json")
    cfg = ConfigManager()
    engine = TikTokEngine(cfg)
    assert engine is not None
```

- [ ] **Step 2: Run test to verify failure**

Run: `pytest tests/test_engine_mock.py -v`  
Expected: FAIL with ModuleNotFoundError: No module named 'tiktok_bot.engine'

- [ ] **Step 3: Implement `tiktok_bot/engine.py`**

```python
# tiktok_bot/engine.py
import os
import sys
import time
from typing import List, Dict, Any, Callable, Optional
from playwright.sync_api import sync_playwright, BrowserContext, Page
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
        # Check if browser profile contains stored storage state / cookies
        cookies_file = self.profile_dir / "Default" / "Network" / "Cookies"
        return cookies_file.exists() or (self.profile_dir / "Default").exists()

    def open_interactive_login(self, log_callback: Optional[Callable[[str], None]] = None) -> bool:
        if log_callback:
            log_callback("Launching interactive login browser...")
        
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
            
            # Wait until navigation reaches messages or avatar is visible (up to 300 seconds)
            authenticated = False
            start_time = time.time()
            while time.time() - start_time < 300:
                try:
                    if "messages" in page.url or page.locator("header a[href*='@']").is_visible():
                        authenticated = True
                        break
                except Exception:
                    pass
                time.sleep(1.5)
            
            context.close()
            if authenticated and log_callback:
                log_callback("Authentication successful! Profile saved.")
            return authenticated

    def fetch_conversations(self) -> List[Dict[str, str]]:
        results = []
        with sync_playwright() as p:
            context = p.chromium.launch_persistent_context(
                user_data_dir=str(self.profile_dir),
                headless=True,
                args=["--disable-blink-features=AutomationControlled"]
            )
            page = context.new_page()
            page.goto(TIKTOK_MESSAGES_URL)
            try:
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
                context.close()
        return results

    def dispatch_streaks_to_targets(self, log_callback: Optional[Callable[[str], None]] = None) -> Dict[str, bool]:
        targets = self.config.get_friend_targets()
        enabled_targets = {k: v for k, v in targets.items() if v.get("enabled", True)}
        
        if not enabled_targets:
            if log_callback:
                log_callback("No friends selected for streaks. Fetching all active chats...")
            convs = self.fetch_conversations()
            for c in convs:
                self.config.set_friend_target(c["id"], c["name"], True)
            enabled_targets = self.config.get_friend_targets()

        results = {}
        with sync_playwright() as p:
            context = p.chromium.launch_persistent_context(
                user_data_dir=str(self.profile_dir),
                headless=True,
                args=["--disable-blink-features=AutomationControlled"]
            )
            page = context.new_page()
            page.goto(TIKTOK_MESSAGES_URL)
            page.wait_for_load_state("domcontentloaded")
            
            for user_id, info in enabled_targets.items():
                name = info.get("name", user_id)
                msg = self.config.get_next_message()
                if log_callback:
                    log_callback(f"Sending '{msg}' to {name}...")
                
                try:
                    # Select chat
                    chat_elem = page.locator(f"text='{name}'").first
                    if chat_elem.is_visible():
                        chat_elem.click()
                        time.sleep(0.5)
                        
                        # Direct fill into message input box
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
            
            context.close()
        return results
```

- [ ] **Step 4: Run test to verify it passes**

Run: `pytest tests/test_engine_mock.py -v`  
Expected: PASS

- [ ] **Step 5: Commit**

```bash
git add tiktok_bot/engine.py tests/test_engine_mock.py
git commit -m "feat: implement Playwright automation engine for login, inbox reading, and DM dispatch"
```

---

### Task 5: Monochrome Utilitarian UI

**Files:**
- Create: `tiktok_bot/theme.py`
- Create: `tiktok_bot/ui.py`
- Test: Manual UI launch / automated widget tree smoke test

**Interfaces:**
- Consumes: `tiktok_bot.config.ConfigManager`, `tiktok_bot.engine.TikTokEngine`, `tiktok_bot.scheduler.SchedulerEngine`
- Produces:
  - `class MonochromeApp(customtkinter.CTk)`:
    - Root window with 4 clear sections:
      - Header: Status badge (`[CONNECTED]`, `[DISCONNECTED]`), countdown, "⚡ RUN STREAKS NOW"
      - Tab 1: "OVERVIEW & SCHEDULER" (time picker, timezone, auto-before-midnight default)
      - Tab 2: "FRIENDS / TARGETS" (table/list with checkboxes, Select All, Refresh)
      - Tab 3: "MESSAGE TEMPLATES" (Default 🔥, Random, Sequential radio selector, template editor)
      - Bottom: Utilitarian live console log output

- [ ] **Step 1: Write `tiktok_bot/theme.py`**

```python
# tiktok_bot/theme.py
# Clean monochrome / black-and-white utilitarian styling
BG_DARK = "#121212"
PANEL_BG = "#1C1C1C"
BORDER_COLOR = "#333333"
TEXT_WHITE = "#FFFFFF"
TEXT_MUTED = "#888888"
ACCENT_WHITE = "#E0E0E0"
ACTIVE_BG = "#2B2B2B"

FONT_MONO = ("Consolas", 11)
FONT_HEADING = ("Segoe UI", 13, "bold")
FONT_TITLE = ("Segoe UI", 16, "bold")
```

- [ ] **Step 2: Implement `tiktok_bot/ui.py`**

```python
# tiktok_bot/ui.py
import threading
import customtkinter as ctk
from typing import Optional
from tiktok_bot.theme import (
    BG_DARK, PANEL_BG, BORDER_COLOR, TEXT_WHITE, TEXT_MUTED, ACTIVE_BG,
    FONT_MONO, FONT_HEADING, FONT_TITLE
)
from tiktok_bot.config import ConfigManager
from tiktok_bot.engine import TikTokEngine
from tiktok_bot.scheduler import SchedulerEngine

ctk.set_appearance_mode("dark")

class MonochromeApp(ctk.CTk):
    def __init__(self, config_manager: ConfigManager, engine: TikTokEngine, scheduler: SchedulerEngine):
        super().__init__()
        self.config = config_manager
        self.engine = engine
        self.scheduler = scheduler

        self.title("TIKTOK STREAK AUTOMATOR // UTILITY CONSOLE")
        self.geometry("820x640")
        self.minsize(740, 560)
        self.configure(fg_color=BG_DARK)

        self._build_header()
        self._build_tabs()
        self._build_console()

        self._update_status_indicator()
        self._refresh_countdown()

    def _build_header(self):
        header_frame = ctk.CTkFrame(self, fg_color=PANEL_BG, corner_radius=0, border_width=1, border_color=BORDER_COLOR)
        header_frame.pack(fill="x", padx=10, pady=(10, 5))

        title = ctk.CTkLabel(header_frame, text="TIKTOK STREAK AUTOMATOR", font=FONT_TITLE, text_color=TEXT_WHITE)
        title.pack(side="left", padx=15, pady=10)

        self.status_badge = ctk.CTkLabel(header_frame, text="[CHECKING...]", font=FONT_MONO, text_color=TEXT_MUTED)
        self.status_badge.pack(side="left", padx=10)

        self.countdown_label = ctk.CTkLabel(header_frame, text="Next: --:--:--", font=FONT_MONO, text_color=TEXT_WHITE)
        self.countdown_label.pack(side="right", padx=15)

        run_btn = ctk.CTkButton(
            header_frame, text="⚡ RUN NOW", font=FONT_HEADING, fg_color=TEXT_WHITE, text_color=BG_DARK,
            hover_color="#CCCCCC", corner_radius=2, height=30, width=100, command=self._trigger_run_now
        )
        run_btn.pack(side="right", padx=10)

        login_btn = ctk.CTkButton(
            header_frame, text="CONNECT ACCOUNT", font=FONT_HEADING, fg_color=ACTIVE_BG, text_color=TEXT_WHITE,
            border_width=1, border_color=BORDER_COLOR, corner_radius=2, height=30, command=self._trigger_login
        )
        login_btn.pack(side="right", padx=5)

    def _build_tabs(self):
        self.tabview = ctk.CTkTabview(self, fg_color=PANEL_BG, border_width=1, border_color=BORDER_COLOR)
        self.tabview.pack(fill="both", expand=True, padx=10, pady=5)

        self.tab_schedule = self.tabview.add("SCHEDULE & CONFIG")
        self.tab_friends = self.tabview.add("FRIENDS / TARGETS")
        self.tab_messages = self.tabview.add("MESSAGE TEMPLATES")

        self._build_schedule_tab()
        self._build_friends_tab()
        self._build_messages_tab()

    def _build_schedule_tab(self):
        frame = self.tab_schedule
        ctk.CTkLabel(frame, text="DAILY RUN TIME (24h format)", font=FONT_HEADING, text_color=TEXT_WHITE).pack(anchor="w", padx=15, pady=(15, 2))
        
        self.time_entry = ctk.CTkEntry(frame, font=FONT_MONO, width=120, fg_color=BG_DARK, border_color=BORDER_COLOR)
        self.time_entry.insert(0, self.config.get_schedule_time())
        self.time_entry.pack(anchor="w", padx=15, pady=(0, 10))

        save_btn = ctk.CTkButton(frame, text="SAVE SCHEDULE", font=FONT_MONO, fg_color=ACTIVE_BG, text_color=TEXT_WHITE, border_width=1, border_color=BORDER_COLOR, command=self._save_schedule)
        save_btn.pack(anchor="w", padx=15, pady=5)

        ctk.CTkLabel(frame, text="Default behavior: If time is not changed, automatically sends at 23:00 (11:00 PM) before midnight.", font=FONT_MONO, text_color=TEXT_MUTED).pack(anchor="w", padx=15, pady=(15, 5))

    def _build_friends_tab(self):
        frame = self.tab_friends
        top_bar = ctk.CTkFrame(frame, fg_color="transparent")
        top_bar.pack(fill="x", padx=10, pady=5)

        refresh_btn = ctk.CTkButton(top_bar, text="FETCH FROM TIKTOK INBOX", font=FONT_MONO, fg_color=ACTIVE_BG, text_color=TEXT_WHITE, border_width=1, border_color=BORDER_COLOR, command=self._refresh_friends)
        refresh_btn.pack(side="left")

        self.friends_scroll = ctk.CTkScrollableFrame(frame, fg_color=BG_DARK, border_width=1, border_color=BORDER_COLOR)
        self.friends_scroll.pack(fill="both", expand=True, padx=10, pady=5)
        self._populate_friends_list()

    def _populate_friends_list(self):
        for widget in self.friends_scroll.winfo_children():
            widget.destroy()

        targets = self.config.get_friend_targets()
        if not targets:
            ctk.CTkLabel(self.friends_scroll, text="No friends loaded yet. Click 'FETCH FROM TIKTOK INBOX' or run streak.", font=FONT_MONO, text_color=TEXT_MUTED).pack(pady=20)
            return

        for uid, info in targets.items():
            row = ctk.CTkFrame(self.friends_scroll, fg_color=PANEL_BG, border_width=1, border_color=BORDER_COLOR)
            row.pack(fill="x", pady=2, padx=5)

            var = ctk.BooleanVar(value=info.get("enabled", True))
            cb = ctk.CTkCheckBox(row, text=info.get("name", uid), variable=var, font=FONT_MONO, text_color=TEXT_WHITE,
                                command=lambda u=uid, n=info.get("name", uid), v=var: self.config.set_friend_target(u, n, v.get()))
            cb.pack(side="left", padx=10, pady=5)

            last = info.get("last_sent")
            status = f"Last sent: {last[:16]}" if last else "Not sent today"
            ctk.CTkLabel(row, text=status, font=FONT_MONO, text_color=TEXT_MUTED).pack(side="right", padx=10)

    def _build_messages_tab(self):
        frame = self.tab_messages
        ctk.CTkLabel(frame, text="MESSAGE DISPATCH MODE", font=FONT_HEADING, text_color=TEXT_WHITE).pack(anchor="w", padx=15, pady=(15, 5))

        self.mode_var = ctk.StringVar(value=self.config.get_message_mode())
        
        for mode, desc in [("default", "Default Classic (Always sends '🔥')"),
                           ("random", "Random Pool (Picks randomly from custom list)"),
                           ("sequential", "Sequential Order (Cycles in order each day)")]:
            rb = ctk.CTkRadioButton(frame, text=desc, variable=self.mode_var, value=mode, font=FONT_MONO, text_color=TEXT_WHITE,
                                    command=lambda: self.config.set_message_mode(self.mode_var.get()))
            rb.pack(anchor="w", padx=20, pady=4)

        ctk.CTkLabel(frame, text="CUSTOM MESSAGE POOL (one per line)", font=FONT_HEADING, text_color=TEXT_WHITE).pack(anchor="w", padx=15, pady=(15, 5))
        self.pool_box = ctk.CTkTextbox(frame, font=FONT_MONO, height=100, fg_color=BG_DARK, border_width=1, border_color=BORDER_COLOR)
        self.pool_box.pack(fill="x", padx=15, pady=5)
        self.pool_box.insert("1.0", "\n".join(self.config.get_custom_pool()))

        save_pool_btn = ctk.CTkButton(frame, text="SAVE CUSTOM POOL", font=FONT_MONO, fg_color=ACTIVE_BG, text_color=TEXT_WHITE, border_width=1, border_color=BORDER_COLOR, command=self._save_pool)
        save_pool_btn.pack(anchor="w", padx=15, pady=5)

    def _build_console(self):
        console_frame = ctk.CTkFrame(self, fg_color=PANEL_BG, corner_radius=0, border_width=1, border_color=BORDER_COLOR)
        console_frame.pack(fill="x", padx=10, pady=(5, 10))

        ctk.CTkLabel(console_frame, text="ACTIVITY LOG", font=FONT_MONO, text_color=TEXT_MUTED).pack(anchor="w", padx=10, pady=(5, 0))

        self.log_box = ctk.CTkTextbox(console_frame, font=FONT_MONO, height=120, fg_color=BG_DARK, border_width=1, border_color=BORDER_COLOR, text_color=TEXT_WHITE)
        self.log_box.pack(fill="x", padx=10, pady=5)

    def log(self, message: str):
        self.after(0, lambda: self._append_log(message))

    def _append_log(self, message: str):
        self.log_box.insert("end", f"> {message}\n")
        self.log_box.see("end")

    def _update_status_indicator(self):
        auth = self.engine.is_authenticated()
        if auth:
            self.status_badge.configure(text="[CONNECTED]", text_color="#A3E635")
        else:
            self.status_badge.configure(text="[DISCONNECTED]", text_color="#F87171")

    def _refresh_countdown(self):
        secs = int(self.scheduler.get_seconds_until_next_run())
        hours = secs // 3600
        mins = (secs % 3600) // 60
        s = secs % 60
        self.countdown_label.configure(text=f"Next: {hours:02d}:{mins:02d}:{s:02d}")
        self.after(1000, self._refresh_countdown)

    def _save_schedule(self):
        t = self.time_entry.get().strip()
        self.config.set_schedule_time(t)
        self.log(f"Schedule updated to {t}")

    def _save_pool(self):
        text = self.pool_box.get("1.0", "end").strip()
        lines = [line.strip() for line in text.splitlines() if line.strip()]
        self.config.set_custom_pool(lines)
        self.log(f"Saved {len(lines)} custom message templates.")

    def _trigger_login(self):
        threading.Thread(target=self._run_login, daemon=True).start()

    def _run_login(self):
        self.log("Opening login window...")
        ok = self.engine.open_interactive_login(log_callback=self.log)
        self._update_status_indicator()

    def _refresh_friends(self):
        threading.Thread(target=self._run_refresh_friends, daemon=True).start()

    def _run_refresh_friends(self):
        self.log("Fetching chat conversations from TikTok...")
        convs = self.engine.fetch_conversations()
        for c in convs:
            self.config.set_friend_target(c["id"], c["name"], True)
        self.after(0, self._populate_friends_list)
        self.log(f"Loaded {len(convs)} contacts.")

    def _trigger_run_now(self):
        threading.Thread(target=self._run_streaks, daemon=True).start()

    def _run_streaks(self):
        self.log("Starting streak dispatch...")
        self.engine.dispatch_streaks_to_targets(log_callback=self.log)
        self.after(0, self._populate_friends_list)
        self.log("Streak dispatch complete.")
```

- [ ] **Step 3: Run quick import / smoke test**

Run: `python -c "import tiktok_bot.ui; print('UI imported successfully')"`  
Expected: `UI imported successfully`

- [ ] **Step 4: Commit**

```bash
git add tiktok_bot/theme.py tiktok_bot/ui.py
git commit -m "feat: implement clean monochrome utilitarian UI console"
```

---

### Task 6: Application Entrypoint & System Tray Integration

**Files:**
- Create: `tiktok_bot/main.py`
- Create: `run_app.bat`

**Interfaces:**
- Wires together `ConfigManager`, `TikTokEngine`, `SchedulerEngine`, and `MonochromeApp`
- Adds system tray minimize/restore logic via `pystray`
- Starts background scheduler loop

- [ ] **Step 1: Implement `tiktok_bot/main.py`**

```python
# tiktok_bot/main.py
import sys
import threading
from tiktok_bot.config import ConfigManager
from tiktok_bot.engine import TikTokEngine
from tiktok_bot.scheduler import SchedulerEngine
from tiktok_bot.ui import MonochromeApp

def main():
    config = ConfigManager()
    engine = TikTokEngine(config)
    scheduler = SchedulerEngine(config)

    app = MonochromeApp(config, engine, scheduler)

    def on_scheduled_run():
        app.log("Scheduled run triggered.")
        engine.dispatch_streaks_to_targets(log_callback=app.log)

    scheduler.start(on_scheduled_run)

    # Optional system tray minimization hook
    try:
        import pystray
        from PIL import Image, ImageDraw

        def create_tray_icon():
            img = Image.new("RGB", (32, 32), color="#121212")
            draw = ImageDraw.Draw(img)
            draw.rectangle([8, 8, 24, 24], fill="#FFFFFF")
            
            def show_app(icon, item):
                app.after(0, app.deiconify)

            def exit_app(icon, item):
                icon.stop()
                app.after(0, app.destroy)

            menu = pystray.Menu(
                pystray.MenuItem("Show Streak Automator", show_app),
                pystray.MenuItem("Exit", exit_app)
            )
            icon = pystray.Icon("TikTokStreakBot", img, "TikTok Streak Automator", menu)
            icon.run()

        tray_thread = threading.Thread(target=create_tray_icon, daemon=True)
        tray_thread.start()
    except Exception as e:
        print(f"[Tray] Tray icon skipped: {e}")

    app.mainloop()

if __name__ == "__main__":
    main()
```

- [ ] **Step 2: Create Windows 1-click launcher `run_app.bat`**

```bat
@echo off
title TikTok Streak Automator
cd /d "%~dp0"
python -m tiktok_bot.main
pause
```

- [ ] **Step 3: Test launching main module headlessly or smoke test**

Run: `python -c "import tiktok_bot.main; print('Main entrypoint loaded')"`  
Expected: `Main entrypoint loaded`

- [ ] **Step 4: Commit**

```bash
git add tiktok_bot/main.py run_app.bat
git commit -m "feat: add application entrypoint and system tray launcher"
```

---

### Task 7: Executable Packaging Script (`build_exe.py` & `build_exe.bat`)

**Files:**
- Create: `build_exe.py`
- Create: `build_exe.bat`

**Interfaces:**
- Invokes PyInstaller with `--noconsole` (or dual console option for debugging)
- Collects CustomTkinter asset directory
- Bundles Playwright driver and sets runtime hooks for `%APPDATA%\TikTokStreakBot\browsers`
- Outputs standalone `dist/TikTokStreakBot.exe`

- [ ] **Step 1: Write `build_exe.py`**

```python
# build_exe.py
import os
import sys
import subprocess
import customtkinter

def build():
    ctk_path = os.path.dirname(customtkinter.__file__)
    
    cmd = [
        sys.executable, "-m", "PyInstaller",
        "--name=TikTokStreakBot",
        "--noconfirm",
        "--onedir",
        "--windowed",
        f"--add-data={ctk_path};customtkinter",
        "--collect-all=customtkinter",
        "--collect-all=playwright",
        "tiktok_bot/main.py"
    ]
    
    print("Building TikTokStreakBot executable...")
    print("Command:", " ".join(cmd))
    subprocess.check_call(cmd)
    print("\n✓ Build finished successfully! Output located at dist/TikTokStreakBot/")

if __name__ == "__main__":
    build()
```

- [ ] **Step 2: Write `build_exe.bat`**

```bat
@echo off
title Build TikTok Streak Automator EXE
cd /d "%~dp0"
python build_exe.py
pause
```

- [ ] **Step 3: Commit build scripts**

```bash
git add build_exe.py build_exe.bat
git commit -m "feat: add PyInstaller build script for distributable executable"
```

---

### Task 8: Verification & End-to-End Test

- [ ] **Step 1: Run complete test suite**

Run: `pytest tests/ -v`  
Expected: All tests PASS

- [ ] **Step 2: Verify AppData directory initialization**

Run: `python -c "from tiktok_bot.paths import get_app_data_dir, ensure_app_dirs; ensure_app_dirs(); print(get_app_data_dir().exists())"`  
Expected: `True`

- [ ] **Step 3: Commit any final cleanups**

```bash
git add .
git commit -m "chore: complete test suite and verification"
```
