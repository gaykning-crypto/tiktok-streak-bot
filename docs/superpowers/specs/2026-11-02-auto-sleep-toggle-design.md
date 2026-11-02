# Design Spec: Optional PC Auto-Sleep After Daily Streak Dispatch

**Date:** 2026-11-02  
**Feature:** Auto-Sleep after automated daily dispatch  
**Target File(s):** `tiktok_bot/power.py`, `tiktok_bot/config.py`, `tiktok_bot/ui.py`, `tests/test_power.py`, `tests/test_ui_smoke.py`

---

## 1. Goal & Context
The user plans to deploy the TikTok Streak Bot to a dedicated spare notebook that acts as an autonomous home streak server. To minimize power consumption without needing manual intervention:
- The notebook can wake up via Windows Wake Timers, dispatch daily streaks in headless Playwright, and then automatically enter Sleep state.
- Crucially, this setting must be **strictly opt-in (default: OFF)** so the user's primary desktop workstation is never unexpectedly put to sleep.
- All automation remains 100% headless (zero mouse cursor movement, zero screen hijacking).

---

## 2. Architecture & Components

### 2.1 Power Helper (`tiktok_bot/power.py`)
A dedicated, isolated power management module:
- `sleep_system() -> bool`:
  - Executes Windows suspend state via `ctypes.windll.PowrProf.SetSuspendState(0, 1, 0)` or subprocess fallback `rundll32.exe powrprof.dll,SetSuspendState 0,1,0`.
  - Non-blocking, handles permissions/exceptions gracefully and logs status.
- `is_sleep_supported() -> bool`:
  - Checks if running on Windows (`sys.platform == 'win32'`).

### 2.2 Configuration (`tiktok_bot/config.py`)
Adds preference persistence in `config.json`:
- `get_sleep_after_dispatch() -> bool`: Defaults to `False`.
- `set_sleep_after_dispatch(enabled: bool) -> None`: Updates and persists preference.

### 2.3 User Interface (`tiktok_bot/ui.py`)
In the `SCHEDULE & CONFIG` tab under `[LAUNCH & BOOT TOGGLES]`:
- Add switch:
  - Label: `PUT PC TO SLEEP AFTER DAILY DISPATCH`
  - Variable bound to `config.get_sleep_after_dispatch()` (defaults to `False`).
  - Toggle handler updating config and logging state.
- Post-Dispatch Trigger:
  - In `_run_scheduled_streaks` and `_check_startup_catchup`:
    - Only if `config.get_sleep_after_dispatch()` is `True`:
      - Log: `"[Power] Daily streaks dispatched. PC will enter sleep in 30 seconds..."`
      - Schedule `sleep_system()` with a 30-second delay using `self.after(30000, ...)`.
      - Store pending sleep timer ID to allow cancellation if the user interacts with the app.
  - Manual `TEST SEND` (1 friend) and `⚡ RUN NOW (FORCE)` will **never** automatically trigger PC sleep.

---

## 3. Safety & Isolation
- **Default State:** Off (`False`).
- **Workstation Safety:** User's main PC will not go to sleep unless explicitly toggled on.
- **Headless Guarantee:** No physical mouse movement, no desktop window focus stealing.

---

## 4. Verification Plan
- Unit tests in `tests/test_power.py` mocking `ctypes` and `rundll32`.
- Unit tests in `tests/test_config.py` verifying config serialization of `sleep_after_dispatch`.
- UI tests in `tests/test_ui_smoke.py` verifying toggle interaction and conditional sleep invocation.
- Recompile binary via `build_exe.py` and deploy to `Downloads\TikTokStreakBot\` without launching.
