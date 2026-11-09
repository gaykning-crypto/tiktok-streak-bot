# Midnight Rollover & Wake Auto-Send Design Specification

## Overview
Currently, the TikTok Streak Automator checks for unsent "first-of-the-day" streaks exclusively upon application boot/initial launch via `_check_startup_catchup()`. When the bot remains running overnight across midnight (or when the host computer wakes up from sleep on a new calendar day), the application continues waiting for the scheduled dispatch time instead of sending the new day's first streak immediately.

This specification designs an integrated date-rollover watcher within the UI loop that detects calendar date changes (both across midnight and after system wake) and dispatches the first streak of the day without duplicating or requiring an app restart.

## Requirements & Scope

### Functional Requirements
1. **Midnight Rollover Detection**:
   - Detect when `datetime.now().strftime("%Y-%m-%d")` differs from the previously checked date (`_last_checked_day`).
   - Trigger the first-of-the-day dispatch automatically when time rolls past midnight (00:00:00).
2. **Sleep / Wake Resiliency**:
   - If the system is asleep across midnight and wakes up later (e.g. 07:00), the next UI countdown tick must identify the date transition and initiate the streak dispatch.
3. **Execution Guards**:
   - Dispatch only when:
     - `self.config.get_auto_send_on_startup()` (first-of-the-day setting) is enabled.
     - `self.engine.is_authenticated()` is `True` and session is valid.
     - `self._needs_streak_today()` is `True` (at least one enabled target has not received today's streak).
     - `self._is_busy` is `False`. If busy, defer check with a 5-second retry.
4. **Zero-Duplicate Policy**:
   - Once a friend's streak is recorded for today (`YYYY-MM-DD`), subsequent checks within the same calendar day must not re-send.
5. **Clear UI Activity Logging**:
   - Log unambiguous notices to the Activity Log:
     - `[Midnight Rollover] New calendar day detected (YYYY-MM-DD). Auto-dispatching first streak of the day...`
     - `[Midnight Rollover] All streaks already sent for today. Zero duplicates needed.`

## Architecture & Data Flow

### 1. State Tracking in `MonochromeApp` (`tiktok_bot/ui.py`)
- Initialize `self._last_checked_day = datetime.now().strftime("%Y-%m-%d")` in `MonochromeApp.__init__`.
- In `_refresh_countdown(self)`:
  - Check current calendar date: `today_str = datetime.now().strftime("%Y-%m-%d")`.
  - If `today_str != self._last_checked_day`:
    - Update `self._last_checked_day = today_str`.
    - Call `self._check_day_rollover()`.

### 2. Method `_check_day_rollover(self)`
```python
def _check_day_rollover(self):
    try:
        if not self.config.get_auto_send_on_startup():
            return
        if not self.engine.is_authenticated():
            return
        if self._is_busy:
            # Busy with another task; retry after 5 seconds
            self.after(5000, self._check_day_rollover)
            return
        if self._needs_streak_today():
            today_str = datetime.now().strftime("%Y-%m-%d")
            self.log(f"[Midnight Rollover] New calendar day detected ({today_str}). Auto-dispatching first streak of the day...")
            self.trigger_scheduled_run()
        else:
            self.log("[Midnight Rollover] All streaks already sent for today. Zero duplicates needed.")
    except Exception as e:
        self.log(f"[Midnight Rollover] Notice: {e}")
```

### 3. Concurrency & Safety
- **UI Thread Safety**: `_check_day_rollover()` is evaluated on Tkinter's event loop (`self.after`).
- **Background Execution**: `self.trigger_scheduled_run()` spawns a daemon worker thread to perform Playwright automation, keeping the GUI responsive.
- **Mutual Exclusion**: Guarded by `self._is_busy`. If dispatch is already underway, it retries cleanly.

## Testing Strategy

Automated test cases in `tests/test_ui_smoke.py`:
1. `test_day_rollover_triggers_when_needed`:
   - Simulate `_last_checked_day` as yesterday.
   - Advance date to today with `_needs_streak_today() == True`.
   - Verify `trigger_scheduled_run()` is invoked and log output is recorded.
2. `test_day_rollover_skips_when_streaks_already_sent`:
   - Simulate `_needs_streak_today() == False`.
   - Verify `trigger_scheduled_run()` is not called.
3. `test_day_rollover_skips_when_toggle_disabled`:
   - Set `config.get_auto_send_on_startup() == False`.
   - Verify rollover does not dispatch.
4. `test_day_rollover_defers_when_busy`:
   - Set `_is_busy = True`.
   - Verify dispatch is not triggered immediately and retry callback is queued.
