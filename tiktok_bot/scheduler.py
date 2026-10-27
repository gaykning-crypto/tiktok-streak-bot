import threading
import time
from datetime import datetime, timedelta
from typing import Callable, Optional
from tiktok_bot.config import ConfigManager

def calculate_seconds_until_next_run(target_time_str: str, now: Optional[datetime] = None) -> float:
    if now is None:
        now = datetime.now()
    
    parts = target_time_str.strip().split(":")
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
                remaining = start_target - time.time()
                time.sleep(min(0.5, max(0.001, remaining)))
            
            if self._running and self._callback:
                try:
                    self._callback()
                except Exception as e:
                    print(f"[Scheduler] Error during callback execution: {e}")
                # Wait 65 seconds to prevent re-triggering during the same target minute
                cool_target = time.time() + 65.0
                while self._running and time.time() < cool_target:
                    remaining = cool_target - time.time()
                    time.sleep(min(0.5, max(0.001, remaining)))
