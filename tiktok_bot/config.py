"""Configuration and state management for TikTok Streak Automator."""
import copy
import json
import random
import threading
from datetime import datetime, timedelta
from pathlib import Path
from typing import Dict, Any, List, Optional
from tiktok_bot.paths import get_config_path, ensure_app_dirs

ALLOWED_AUTO_REFRESH_HOURS = (0, 6, 12, 24)

DEFAULT_CONFIG: Dict[str, Any] = {
    "version": "1.0.0",
    "schedule": {
        "enabled": True,
        "time": "23:00",
        "rollover_time": "00:00",
        "timezone": "local",
        "send_before_midnight_default": True,
        "auto_send_on_startup": True
    },
    "messages": {
        "mode": "default",  # "default", "random", "sequential"
        "default_text": "🔥",
        "custom_pool": ["🔥", "Streak! ⏰", "Daily check-in 👋", "🔥🔥🔥"],
        "sequential_index": 0
    },
    "friends": {
        "auto_include_new": False,
        "inbox_auto_refresh_hours": 12,
        "last_inbox_sync": None,
        "selected": {}
    },
    "settings": {
        "minimize_to_tray": True,
        "run_on_startup": False,
        "sleep_after_dispatch": False
    }
}

DISALLOWED_PHRASES = (
    "started following you", "liked your video", "mentioned you",
    "commented on", "system notifications", "you shared a video",
    "shared a video", "deleted a message", "sent a sticker",
    "you sent a sticker", "sent a photo", "sent an audio",
    "this message type isn’t supported", "this message type isn't supported",
    "download tiktok app to view this message", "left the group",
    "damn it worked"
)

class ConfigManager:
    def __init__(self):
        self._lock = threading.Lock()
        ensure_app_dirs()
        self.config_path = get_config_path()
        self._data: Dict[str, Any] = {}
        self.load()

    def _save_unlocked(self) -> None:
        with open(self.config_path, "w", encoding="utf-8") as f:
            json.dump(self._data, f, indent=2, ensure_ascii=False)

    def _sanitize_friends_unlocked(self) -> None:
        selected = self._data.get("friends", {}).get("selected", {})
        cleaned = {}
        changed = False
        for uid, info in selected.items():
            name = (info.get("name") or "").strip()
            lower = name.lower()
            if not name or any(p in lower for p in DISALLOWED_PHRASES):
                changed = True
                continue
            cleaned[uid] = info
        if changed:
            self._data.setdefault("friends", {})["selected"] = cleaned
            self._save_unlocked()

    def load(self) -> Dict[str, Any]:
        with self._lock:
            if not self.config_path.exists():
                self._data = copy.deepcopy(DEFAULT_CONFIG)
                self._save_unlocked()
            else:
                try:
                    with open(self.config_path, "r", encoding="utf-8") as f:
                        self._data = json.load(f)
                    self._sanitize_friends_unlocked()
                except Exception:
                    self._data = copy.deepcopy(DEFAULT_CONFIG)
                    self._save_unlocked()
            return self._data

    def save(self) -> None:
        with self._lock:
            self._save_unlocked()

    def get_schedule_time(self) -> str:
        return self._data.get("schedule", {}).get("time", "23:00")

    def set_schedule_time(self, time_str: str) -> None:
        self._data.setdefault("schedule", {})["time"] = time_str
        self.save()

    def get_rollover_time(self) -> str:
        """Return the customizable first-of-day reset time in HH:MM (default 00:00)."""
        return self._data.get("schedule", {}).get("rollover_time", "00:00")

    def set_rollover_time(self, time_str: str) -> None:
        """Persist the customizable first-of-day reset time in HH:MM."""
        self._data.setdefault("schedule", {})["rollover_time"] = time_str
        self.save()

    def get_timezone(self) -> str:
        return self._data.get("schedule", {}).get("timezone", "local")

    def set_timezone(self, tz: str) -> None:
        self._data.setdefault("schedule", {})["timezone"] = tz
        self.save()

    def get_auto_send_on_startup(self) -> bool:
        return self._data.get("schedule", {}).get("auto_send_on_startup", True)

    def set_auto_send_on_startup(self, enabled: bool) -> None:
        self._data.setdefault("schedule", {})["auto_send_on_startup"] = enabled
        self.save()

    def get_run_on_startup(self) -> bool:
        return bool(self._data.get("settings", {}).get("run_on_startup", False))

    def set_run_on_startup(self, enabled: bool) -> None:
        self._data.setdefault("settings", {})["run_on_startup"] = bool(enabled)
        self.save()

    def get_sleep_after_dispatch(self) -> bool:
        return bool(self._data.get("settings", {}).get("sleep_after_dispatch", False))

    def set_sleep_after_dispatch(self, enabled: bool) -> None:
        self._data.setdefault("settings", {})["sleep_after_dispatch"] = bool(enabled)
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
        with self._lock:
            mode = self._data.get("messages", {}).get("mode", "default")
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
                self._save_unlocked()
                return msg
                
            return "🔥"

    def set_friend_target(self, user_id: str, name: str, enabled: bool = False) -> None:
        with self._lock:
            selected = self._data.setdefault("friends", {}).setdefault("selected", {})
            if user_id not in selected:
                selected[user_id] = {"name": name, "enabled": enabled, "last_sent": None}
            else:
                selected[user_id]["name"] = name
                selected[user_id]["enabled"] = enabled
            self._save_unlocked()

    def set_all_friend_targets(self, targets: Dict[str, Any]) -> None:
        with self._lock:
            self._data.setdefault("friends", {})["selected"] = targets
            self._save_unlocked()

    def get_friend_targets(self) -> Dict[str, Any]:
        return self._data.get("friends", {}).get("selected", {})

    def record_streak_sent(self, user_id: str) -> None:
        with self._lock:
            selected = self._data.setdefault("friends", {}).setdefault("selected", {})
            if user_id in selected:
                selected[user_id]["last_sent"] = datetime.now().isoformat()
                self._save_unlocked()

    def get_inbox_auto_refresh_hours(self) -> int:
        raw = self._data.get("friends", {}).get("inbox_auto_refresh_hours", 12)
        return raw if isinstance(raw, int) and raw in ALLOWED_AUTO_REFRESH_HOURS else 12

    def set_inbox_auto_refresh_hours(self, hours: int) -> None:
        val = hours if isinstance(hours, int) and hours in ALLOWED_AUTO_REFRESH_HOURS else 12
        self._data.setdefault("friends", {})["inbox_auto_refresh_hours"] = val
        self.save()

    def get_last_inbox_sync(self) -> Optional[str]:
        val = self._data.get("friends", {}).get("last_inbox_sync")
        return val if isinstance(val, str) and val.strip() else None

    def record_inbox_synced(self, now: Optional[datetime] = None) -> None:
        ts = (now or datetime.now()).isoformat(timespec="seconds")
        with self._lock:
            self._data.setdefault("friends", {})["last_inbox_sync"] = ts
            self._save_unlocked()

    def is_inbox_sync_due(self, now: Optional[datetime] = None) -> bool:
        hours = self.get_inbox_auto_refresh_hours()
        if hours <= 0:
            return False
        last_raw = self.get_last_inbox_sync()
        if not last_raw:
            return True
        try:
            last_dt = datetime.fromisoformat(last_raw)
        except Exception:
            return True
        current = now or datetime.now()
        return current >= last_dt + timedelta(hours=hours)
