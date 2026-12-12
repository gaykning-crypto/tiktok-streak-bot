"""Configuration and state management for TikTok Streak Automator."""
import copy
import json
import os
import random
import shutil
import threading
from datetime import datetime, timedelta
from typing import Any, Dict, List, Optional
from tiktok_bot.paths import ensure_app_dirs, get_config_path

ALLOWED_AUTO_REFRESH_HOURS = (0, 6, 12, 24)

DEFAULT_CONFIG: Dict[str, Any] = {
    "version": "1.0.0",
    "schedule": {
        "enabled": True,
        "time": "23:00",
        "rollover_time": "00:00",
        "last_rollover_done_day": None,
        "timezone": "local",
        "send_before_midnight_default": True,
        "auto_send_on_startup": True,
    },
    "messages": {
        "mode": "default",  # "default", "random", "sequential"
        "default_text": "🔥",
        "custom_pool": ["🔥", "Streak! ⏰", "Daily check-in 👋", "🔥🔥🔥"],
        "sequential_index": 0,
    },
    "friends": {
        "auto_include_new": False,
        "inbox_auto_refresh_hours": 12,
        "last_inbox_sync": None,
        "selected": {},
    },
    "settings": {
        "minimize_to_tray": True,
        "run_on_startup": False,
        "sleep_after_dispatch": False,
    },
}

DISALLOWED_PHRASES = (
    "started following you",
    "liked your video",
    "mentioned you",
    "commented on",
    "system notifications",
    "you shared a video",
    "shared a video",
    "deleted a message",
    "sent a sticker",
    "you sent a sticker",
    "sent a photo",
    "sent an audio",
    "this message type isn’t supported",
    "this message type isn't supported",
    "download tiktok app to view this message",
    "left the group",
)

SYSTEM_ROW_NAMES = frozenset({
    "new followers",
    "activity",
    "system notifications",
    "message requests",
    "requests",
    "notifications",
})


def _is_disallowed_friend_name(name: str) -> bool:
    cleaned = (name or "").strip()
    if not cleaned:
        return True
    lower = cleaned.lower()
    if lower in SYSTEM_ROW_NAMES:
        return True
    return any(p in lower for p in DISALLOWED_PHRASES)


class ConfigManager:
    def __init__(self):
        self._lock = threading.RLock()
        ensure_app_dirs()
        self.config_path = get_config_path()
        self._data: Dict[str, Any] = {}
        self.load()

    @property
    def backup_path(self):
        return self.config_path.with_name(self.config_path.name + ".bak")

    def _save_unlocked(self, update_backup: bool = True) -> None:
        self.config_path.parent.mkdir(parents=True, exist_ok=True)
        tmp_path = self.config_path.with_name(self.config_path.name + ".tmp")
        bak_path = self.backup_path
        payload = json.dumps(self._data, indent=2, ensure_ascii=False)

        try:
            with open(tmp_path, "w", encoding="utf-8") as f:
                f.write(payload)
                f.flush()
                os.fsync(f.fileno())

            if update_backup and self.config_path.exists():
                try:
                    if self.config_path.stat().st_size > 0:
                        bak_tmp = self.config_path.with_name(self.config_path.name + ".bak.tmp")
                        shutil.copyfile(self.config_path, bak_tmp)
                        os.replace(bak_tmp, bak_path)
                except OSError:
                    pass

            os.replace(tmp_path, self.config_path)

            if update_backup and not bak_path.exists():
                try:
                    bak_tmp = self.config_path.with_name(self.config_path.name + ".bak.tmp")
                    with open(bak_tmp, "w", encoding="utf-8") as bf:
                        bf.write(payload)
                        bf.flush()
                        os.fsync(bf.fileno())
                    os.replace(bak_tmp, bak_path)
                except OSError:
                    pass
        except Exception:
            try:
                if tmp_path.exists():
                    tmp_path.unlink()
            except OSError:
                pass
            raise

    @staticmethod
    def _read_json_dict(path) -> Optional[Dict[str, Any]]:
        try:
            if not path.exists() or path.stat().st_size == 0:
                return None
            with open(path, "r", encoding="utf-8") as f:
                parsed = json.load(f)
            return parsed if isinstance(parsed, dict) else None
        except Exception:
            return None

    def _sanitize_friends_unlocked(self, update_backup: bool = True) -> None:
        selected = self._data.get("friends", {}).get("selected", {})
        if not isinstance(selected, dict):
            self._data.setdefault("friends", {})["selected"] = {}
            self._save_unlocked(update_backup=update_backup)
            return
        cleaned = {}
        changed = False
        for uid, info in selected.items():
            if not isinstance(info, dict):
                changed = True
                continue
            name = (info.get("name") or "").strip()
            if _is_disallowed_friend_name(name):
                changed = True
                continue
            cleaned[uid] = info
        if changed:
            self._data.setdefault("friends", {})["selected"] = cleaned
            self._save_unlocked(update_backup=update_backup)

    def load(self) -> Dict[str, Any]:
        with self._lock:
            if not self.config_path.exists():
                recovered = self._read_json_dict(self.backup_path)
                if recovered is not None:
                    self._data = recovered
                    self._sanitize_friends_unlocked(update_backup=False)
                    self._save_unlocked(update_backup=False)
                else:
                    self._data = copy.deepcopy(DEFAULT_CONFIG)
                    self._save_unlocked(update_backup=True)
            else:
                parsed = self._read_json_dict(self.config_path)
                if parsed is not None:
                    self._data = parsed
                    self._sanitize_friends_unlocked(update_backup=True)
                else:
                    # Recover from .bak before falling back to DEFAULT_CONFIG
                    recovered = self._read_json_dict(self.backup_path)
                    if recovered is not None:
                        self._data = recovered
                        self._sanitize_friends_unlocked(update_backup=False)
                        self._save_unlocked(update_backup=False)
                    else:
                        self._data = copy.deepcopy(DEFAULT_CONFIG)
                        self._save_unlocked(update_backup=False)
            return copy.deepcopy(self._data)

    def save(self) -> None:
        with self._lock:
            self._save_unlocked()

    def get_schedule_enabled(self) -> bool:
        with self._lock:
            return bool(self._data.get("schedule", {}).get("enabled", True))

    def set_schedule_enabled(self, enabled: bool) -> None:
        with self._lock:
            self._data.setdefault("schedule", {})["enabled"] = bool(enabled)
            self._save_unlocked()

    def get_schedule_time(self) -> str:
        with self._lock:
            return self._data.get("schedule", {}).get("time", "23:00")

    def set_schedule_time(self, time_str: str) -> None:
        with self._lock:
            self._data.setdefault("schedule", {})["time"] = time_str
            self._save_unlocked()

    def get_rollover_time(self) -> str:
        """Return the customizable first-of-day reset time in HH:MM (default 00:00)."""
        with self._lock:
            return self._data.get("schedule", {}).get("rollover_time", "00:00")

    def set_rollover_time(self, time_str: str) -> None:
        """Persist the customizable first-of-day reset time in HH:MM."""
        with self._lock:
            self._data.setdefault("schedule", {})["rollover_time"] = time_str
            self._save_unlocked()

    def get_last_rollover_done_day(self) -> Optional[str]:
        with self._lock:
            val = self._data.get("schedule", {}).get("last_rollover_done_day")
            return val if isinstance(val, str) and val.strip() else None

    def set_last_rollover_done_day(self, day_str: Optional[str]) -> None:
        with self._lock:
            self._data.setdefault("schedule", {})["last_rollover_done_day"] = day_str
            self._save_unlocked()

    def get_timezone(self) -> str:
        with self._lock:
            return self._data.get("schedule", {}).get("timezone", "local")

    def set_timezone(self, tz: str) -> None:
        with self._lock:
            self._data.setdefault("schedule", {})["timezone"] = tz
            self._save_unlocked()

    def get_auto_send_on_startup(self) -> bool:
        with self._lock:
            return bool(self._data.get("schedule", {}).get("auto_send_on_startup", True))

    def set_auto_send_on_startup(self, enabled: bool) -> None:
        with self._lock:
            self._data.setdefault("schedule", {})["auto_send_on_startup"] = bool(enabled)
            self._save_unlocked()

    def get_minimize_to_tray(self) -> bool:
        with self._lock:
            return bool(self._data.get("settings", {}).get("minimize_to_tray", True))

    def set_minimize_to_tray(self, enabled: bool) -> None:
        with self._lock:
            self._data.setdefault("settings", {})["minimize_to_tray"] = bool(enabled)
            self._save_unlocked()

    def get_run_on_startup(self) -> bool:
        with self._lock:
            return bool(self._data.get("settings", {}).get("run_on_startup", False))

    def set_run_on_startup(self, enabled: bool) -> None:
        with self._lock:
            self._data.setdefault("settings", {})["run_on_startup"] = bool(enabled)
            self._save_unlocked()

    def get_sleep_after_dispatch(self) -> bool:
        with self._lock:
            return bool(self._data.get("settings", {}).get("sleep_after_dispatch", False))

    def set_sleep_after_dispatch(self, enabled: bool) -> None:
        with self._lock:
            self._data.setdefault("settings", {})["sleep_after_dispatch"] = bool(enabled)
            self._save_unlocked()

    def get_message_mode(self) -> str:
        with self._lock:
            return self._data.get("messages", {}).get("mode", "default")

    def set_message_mode(self, mode: str) -> None:
        with self._lock:
            if mode in ("default", "random", "sequential"):
                self._data.setdefault("messages", {})["mode"] = mode
                self._save_unlocked()

    def set_custom_pool(self, pool: List[str]) -> None:
        with self._lock:
            self._data.setdefault("messages", {})["custom_pool"] = list(pool)
            self._save_unlocked()

    def get_custom_pool(self) -> List[str]:
        with self._lock:
            pool = self._data.get("messages", {}).get("custom_pool", ["🔥"])
            return copy.deepcopy(pool) if isinstance(pool, list) else ["🔥"]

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
                selected[user_id] = {"name": name, "enabled": bool(enabled), "last_sent": None}
            else:
                selected[user_id]["name"] = name
                selected[user_id]["enabled"] = bool(enabled)
            self._save_unlocked()

    def set_all_friends_enabled(self, enabled: bool) -> int:
        """Atomically enable or disable every stored friend target in one disk write."""
        with self._lock:
            selected = self._data.setdefault("friends", {}).setdefault("selected", {})
            val = bool(enabled)
            for info in selected.values():
                if isinstance(info, dict):
                    info["enabled"] = val
            self._save_unlocked()
            return len(selected)

    def set_all_friend_targets(self, targets: Dict[str, Any]) -> None:
        with self._lock:
            self._data.setdefault("friends", {})["selected"] = copy.deepcopy(targets)
            self._save_unlocked()

    def merge_fetched_conversations(
        self,
        conversations: List[Dict[str, str]],
        record_sync: bool = True,
        now: Optional[datetime] = None,
    ) -> Dict[str, Any]:
        """Atomically merge scraped inbox conversations while preserving user toggles & history."""
        with self._lock:
            existing = self._data.setdefault("friends", {}).setdefault("selected", {})
            auto_include = bool(self._data.get("friends", {}).get("auto_include_new", False))

            valid_convs: List[Dict[str, str]] = []
            seen_ids = set()
            for item in conversations or []:
                if not isinstance(item, dict):
                    continue
                cid = str(item.get("id") or "").strip()
                cname = str(item.get("name") or "").strip()
                if not cid or _is_disallowed_friend_name(cname) or cid in seen_ids:
                    continue
                seen_ids.add(cid)
                valid_convs.append({"id": cid, "name": cname})

            if not valid_convs:
                return copy.deepcopy(existing)

            incoming_ids = {c["id"] for c in valid_convs}
            # Index pre-existing legacy fallback IDs (chat_* / contact_*) by lowercase name
            legacy_by_name: Dict[str, List[str]] = {}
            for uid, info in existing.items():
                if not isinstance(info, dict):
                    continue
                if uid in incoming_ids:
                    continue
                if uid.startswith("chat_") or uid.startswith("contact_"):
                    uname = str(info.get("name") or "").strip().lower()
                    if uname:
                        legacy_by_name.setdefault(uname, []).append(uid)

            migrated_legacy_ids = set()
            new_targets: Dict[str, Any] = {}
            for conv in valid_convs:
                cid = conv["id"]
                cname = conv["name"]
                if cid in existing and isinstance(existing[cid], dict):
                    prev = existing[cid]
                    new_targets[cid] = {
                        "name": cname,
                        "enabled": bool(prev.get("enabled", False)),
                        "last_sent": prev.get("last_sent"),
                    }
                    # Also clean up unambiguous stale legacy duplicate with same name
                    dup_legacy = [
                        luid for luid in legacy_by_name.get(cname.lower(), [])
                        if luid not in migrated_legacy_ids
                    ]
                    if len(dup_legacy) == 1:
                        luid = dup_legacy[0]
                        linfo = existing[luid]
                        if not new_targets[cid]["enabled"] and linfo.get("enabled"):
                            new_targets[cid]["enabled"] = True
                        if not new_targets[cid]["last_sent"] and linfo.get("last_sent"):
                            new_targets[cid]["last_sent"] = linfo.get("last_sent")
                        migrated_legacy_ids.add(luid)
                else:
                    candidates = [
                        luid for luid in legacy_by_name.get(cname.lower(), [])
                        if luid not in migrated_legacy_ids
                    ]
                    if len(candidates) == 1:
                        luid = candidates[0]
                        linfo = existing[luid]
                        migrated_legacy_ids.add(luid)
                        new_targets[cid] = {
                            "name": cname,
                            "enabled": bool(linfo.get("enabled", False)),
                            "last_sent": linfo.get("last_sent"),
                        }
                    else:
                        new_targets[cid] = {
                            "name": cname,
                            "enabled": auto_include,
                            "last_sent": None,
                        }

            # Preserve previously enabled friends not visible in the current inbox slice
            for uid, info in existing.items():
                if (
                    uid not in new_targets
                    and uid not in migrated_legacy_ids
                    and isinstance(info, dict)
                    and info.get("enabled", False)
                ):
                    new_targets[uid] = copy.deepcopy(info)

            self._data.setdefault("friends", {})["selected"] = new_targets
            if record_sync:
                ts = (now or datetime.now()).isoformat(timespec="seconds")
                self._data["friends"]["last_inbox_sync"] = ts
            self._save_unlocked()
            return copy.deepcopy(new_targets)

    def get_friend_targets(self) -> Dict[str, Any]:
        with self._lock:
            selected = self._data.get("friends", {}).get("selected", {})
            return copy.deepcopy(selected) if isinstance(selected, dict) else {}

    def record_streak_sent(self, user_id: str) -> None:
        with self._lock:
            selected = self._data.setdefault("friends", {}).setdefault("selected", {})
            if user_id in selected:
                selected[user_id]["last_sent"] = datetime.now().isoformat()
                self._save_unlocked()

    def get_inbox_auto_refresh_hours(self) -> int:
        with self._lock:
            raw = self._data.get("friends", {}).get("inbox_auto_refresh_hours", 12)
            return raw if isinstance(raw, int) and raw in ALLOWED_AUTO_REFRESH_HOURS else 12

    def set_inbox_auto_refresh_hours(self, hours: int) -> None:
        with self._lock:
            val = hours if isinstance(hours, int) and hours in ALLOWED_AUTO_REFRESH_HOURS else 12
            self._data.setdefault("friends", {})["inbox_auto_refresh_hours"] = val
            self._save_unlocked()

    def get_last_inbox_sync(self) -> Optional[str]:
        with self._lock:
            val = self._data.get("friends", {}).get("last_inbox_sync")
            return val if isinstance(val, str) and val.strip() else None

    def record_inbox_synced(self, now: Optional[datetime] = None) -> None:
        ts = (now or datetime.now()).isoformat(timespec="seconds")
        with self._lock:
            self._data.setdefault("friends", {})["last_inbox_sync"] = ts
            self._save_unlocked()

    def is_inbox_sync_due(self, now: Optional[datetime] = None) -> bool:
        with self._lock:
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
