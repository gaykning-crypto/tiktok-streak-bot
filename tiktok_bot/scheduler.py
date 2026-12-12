"""Background daily schedule engine with DST-safe timezone handling."""
import threading
import time
from datetime import datetime, timedelta
from typing import Callable, Optional

try:
    import zoneinfo
except ImportError:
    zoneinfo = None

from tiktok_bot.config import ConfigManager

STALE_SCHEDULE_GRACE_SECS = 300.0
ERROR_BACKOFF_SECS = 5.0


def get_scheduler_now(tz_name: str = "local") -> datetime:
    """Return a timezone-aware current datetime in the configured timezone or local OS timezone."""
    if zoneinfo and tz_name and tz_name.lower() != "local":
        try:
            return datetime.now(zoneinfo.ZoneInfo(tz_name))
        except Exception:
            pass
    return datetime.now().astimezone()


def calculate_seconds_until_next_run(
    target_time_str: str,
    tz_name: str = "local",
    now: Optional[datetime] = None,
) -> float:
    """Compute real elapsed seconds until next occurrence of HH:MM, accurately handling DST."""
    if not isinstance(target_time_str, str) or not target_time_str.strip():
        raise ValueError(f"Invalid schedule time: {target_time_str!r}")

    parts = target_time_str.strip().split(":")
    if len(parts) not in (1, 2):
        raise ValueError(f"Invalid schedule time format: {target_time_str!r}")

    hour = int(parts[0])
    minute = int(parts[1]) if len(parts) > 1 else 0
    if not (0 <= hour <= 23 and 0 <= minute <= 59):
        raise ValueError(f"Schedule time out of range: {target_time_str!r}")

    tz = None
    if zoneinfo and tz_name and tz_name.lower() != "local":
        try:
            tz = zoneinfo.ZoneInfo(tz_name)
        except Exception:
            tz = None

    if tz is not None:
        if now is None:
            now_dt = datetime.now(tz)
        elif now.tzinfo is None:
            now_dt = now.replace(tzinfo=tz)
        else:
            now_dt = now.astimezone(tz)

        target = datetime(now_dt.year, now_dt.month, now_dt.day, hour, minute, 0, 0, tzinfo=tz)
        if target.timestamp() <= now_dt.timestamp():
            next_date = now_dt.date() + timedelta(days=1)
            target = datetime(
                next_date.year, next_date.month, next_date.day, hour, minute, 0, 0, tzinfo=tz
            )
        return max(0.0, target.timestamp() - now_dt.timestamp())

    if now is None:
        now_dt = datetime.now().astimezone()
        target = datetime(now_dt.year, now_dt.month, now_dt.day, hour, minute, 0, 0).astimezone()
        if target.timestamp() <= now_dt.timestamp():
            next_date = now_dt.date() + timedelta(days=1)
            target = datetime(
                next_date.year, next_date.month, next_date.day, hour, minute, 0, 0
            ).astimezone()
        return max(0.0, target.timestamp() - now_dt.timestamp())

    if now.tzinfo is not None:
        now_dt = now
        target = datetime(
            now_dt.year, now_dt.month, now_dt.day, hour, minute, 0, 0, tzinfo=now_dt.tzinfo
        )
        if target.timestamp() <= now_dt.timestamp():
            next_date = now_dt.date() + timedelta(days=1)
            target = datetime(
                next_date.year, next_date.month, next_date.day, hour, minute, 0, 0, tzinfo=now_dt.tzinfo
            )
        return max(0.0, target.timestamp() - now_dt.timestamp())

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

    def _is_schedule_enabled(self) -> bool:
        getter = getattr(self.config, "get_schedule_enabled", None)
        if callable(getter):
            try:
                return bool(getter())
            except Exception:
                return True
        return True

    def get_seconds_until_next_run(self) -> float:
        schedule_time = self.config.get_schedule_time()
        tz_name = self.config.get_timezone()
        return calculate_seconds_until_next_run(schedule_time, tz_name=tz_name)

    def start(self, callback: Callable[[], None]) -> None:
        if self._running:
            return
        self._callback = callback
        self._running = True
        self._thread = threading.Thread(target=self._loop, daemon=True)
        self._thread.start()

    def stop(self) -> None:
        self._running = False

    def _sleep_interruptible(self, seconds: float) -> None:
        deadline = time.time() + max(0.0, seconds)
        while self._running and time.time() < deadline:
            remaining = deadline - time.time()
            time.sleep(min(0.5, max(0.001, remaining)))

    def _loop(self) -> None:
        while self._running:
            if not self._is_schedule_enabled():
                self._sleep_interruptible(0.5)
                continue

            current_target_time = self.config.get_schedule_time()
            current_tz = self.config.get_timezone()
            try:
                delay = max(0.0, float(self.get_seconds_until_next_run()))
            except Exception as e:
                print(f"[Scheduler] Invalid schedule configuration ({current_target_time!r}): {e}")
                self._sleep_interruptible(ERROR_BACKOFF_SECS)
                continue

            start_target = time.time() + delay

            while self._running and time.time() < start_target:
                if (
                    not self._is_schedule_enabled()
                    or self.config.get_schedule_time() != current_target_time
                    or self.config.get_timezone() != current_tz
                ):
                    break
                remaining = start_target - time.time()
                time.sleep(min(0.5, max(0.001, remaining)))

            if not self._running:
                break

            if (
                not self._is_schedule_enabled()
                or self.config.get_schedule_time() != current_target_time
                or self.config.get_timezone() != current_tz
            ):
                continue

            # Guard against firing a stale missed schedule after hours of PC sleep/hibernation
            if time.time() - start_target > STALE_SCHEDULE_GRACE_SECS:
                print("[Scheduler] Skipped stale schedule window after system sleep/clock jump.")
                continue

            if self._running and self._callback:
                try:
                    self._callback()
                except Exception as e:
                    print(f"[Scheduler] Error during callback execution: {e}")
                # Wait 65 seconds to prevent re-triggering during the same target minute
                self._sleep_interruptible(65.0)
