# Midnight Rollover & Wake Auto-Send Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Automatically dispatch the first streak of the day when the clock passes midnight or when the computer wakes from sleep on a new calendar day while the bot remains running.

**Architecture:** Integrated date-rollover watcher in `MonochromeApp` (`tiktok_bot/ui.py`) running within the periodic countdown ticker (`_refresh_countdown`), guarded by `auto_send_on_startup`, `_needs_streak_today()`, and `_is_busy`. Verified with unit tests in `tests/test_ui_smoke.py`.

**Tech Stack:** Python 3.14, CustomTkinter, Playwright, Pytest, PyInstaller.

## Global Constraints
- Target platform: Windows 10/11 x64 (local desktop only, zero cloud dependencies).
- Single instance: Localhost mutex socket port 49228.
- Never launch or leave `TikTokStreakBot.exe` running.
- Zero-duplicate policy: Do not dispatch if all enabled friends already have today's timestamp.

---

### Task 1: Midnight Rollover Logic & Automated Unit Tests

**Files:**
- Modify: `tiktok_bot/ui.py:40-70, 370-420`
- Test: `tests/test_ui_smoke.py`

**Interfaces:**
- Consumes:
  - `self.config.get_auto_send_on_startup() -> bool`
  - `self.engine.is_authenticated() -> bool`
  - `self._needs_streak_today() -> bool`
  - `self._is_busy: bool`
- Produces:
  - `self._last_checked_day: str`
  - `self._check_day_rollover() -> None`

- [ ] **Step 1: Write failing unit tests for midnight rollover**
Add unit tests in `tests/test_ui_smoke.py`:
- `test_day_rollover_triggers_when_needed`
- `test_day_rollover_skips_when_streaks_already_sent`
- `test_day_rollover_skips_when_toggle_disabled`
- `test_day_rollover_defers_when_busy`

- [ ] **Step 2: Run tests to verify they fail**
Run: `python -m pytest tests/test_ui_smoke.py -k "test_day_rollover" -v`
Expected: FAIL because `_check_day_rollover` and `_last_checked_day` are not yet implemented.

- [ ] **Step 3: Implement `_last_checked_day` and `_check_day_rollover` in `tiktok_bot/ui.py`**
In `tiktok_bot/ui.py`:
1. In `MonochromeApp.__init__`: initialize `self._last_checked_day = datetime.now().strftime("%Y-%m-%d")`.
2. Add `_check_day_rollover()`:
   - Check `self.config.get_auto_send_on_startup()`.
   - Check `self.engine.is_authenticated()`.
   - If `self._is_busy`, schedule retry with `self.after(5000, self._check_day_rollover)` and return.
   - If `self._needs_streak_today()`:
     - Log `f"[Midnight Rollover] New calendar day detected ({today_str}). Auto-dispatching first streak of the day..."`
     - Call `self.trigger_scheduled_run()`.
   - Else:
     - Log `"[Midnight Rollover] All streaks already sent for today. Zero duplicates needed."`
3. In `_refresh_countdown()`:
   - Check `today_str = datetime.now().strftime("%Y-%m-%d")`.
   - If `today_str != self._last_checked_day`:
     - Update `self._last_checked_day = today_str`.
     - Call `self._check_day_rollover()`.

- [ ] **Step 4: Run tests to verify they pass**
Run: `python -m pytest tests/test_ui_smoke.py -v`
Expected: PASS with all tests passing.

- [ ] **Step 5: Run full test suite**
Run: `python -m pytest tests/ -v`
Expected: 100% pass across all test modules.

- [ ] **Step 6: Commit code changes**
Commit: `git commit -m "feat(ui): add midnight rollover and wake auto-send catchup"`

---

### Task 2: Build Executable and Deploy

**Files:**
- Output: `dist/TikTokStreakBot/TikTokStreakBot.exe`
- Destination: `C:\Users\gaykn\Downloads\TikTokStreakBot\`

- [ ] **Step 1: Compile executable via PyInstaller**
Run: `python build_exe.py`
Verify exit code 0 and new timestamp on `dist/TikTokStreakBot/TikTokStreakBot.exe`.

- [ ] **Step 2: Ensure existing process is stopped and deploy**
Run:
```powershell
Stop-Process -Name 'TikTokStreakBot' -Force -ErrorAction SilentlyContinue
Copy-Item -Path 'dist\TikTokStreakBot\*' -Destination 'C:\Users\gaykn\Downloads\TikTokStreakBot\' -Recurse -Force
```

- [ ] **Step 3: Verify deployment and ensure app remains closed**
Check file timestamp in `C:\Users\gaykn\Downloads\TikTokStreakBot\TikTokStreakBot.exe` and confirm process is not running.

- [ ] **Step 4: Commit and push**
Push changes to `origin/main`.
