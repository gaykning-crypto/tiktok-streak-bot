# UI Activity-First & Customizable Rollover Implementation Plan

> **For agentic workers:** Follow strict TDD: failing test -> confirm failure -> minimal clean implementation -> verify green suite -> build & deploy.

**Goal:** Overhaul UI workflow to Activity Log first with Today Summary, clean header buttons (`LOGOUT`/`RUN NOW`), a real-sync pulsing green/red status dot, and customizable `00:00` midnight rollover with wake-delay and auto-retry resilience.

**Architecture:** `ConfigManager` adds `schedule.rollover_time` (`"00:00"` default). `MonochromeApp` swaps tab order so `ACTIVITY LOG` opens first (removing the bottom console box), renders separated `status_dot` + `status_badge` with pulse callback, and wraps `_refresh_countdown` in a `finally:` heartbeat driving a wake/network-resilient rollover state machine.

**Tech Stack:** Python 3.14, CustomTkinter, Pytest, PyInstaller.

---

### Task 1: Add Customizable `rollover_time` to `ConfigManager`
**Files:**
- Modify: `tiktok_bot/config.py`
- Test: `tests/test_config.py`

- [ ] **Step 1: Add failing test in `tests/test_config.py`** verifying `get_rollover_time()` defaults to `"00:00"` and `set_rollover_time("00:15")` persists cleanly.
- [ ] **Step 2: Run pytest on `tests/test_config.py`** to confirm failure.
- [ ] **Step 3: Implement `"rollover_time": "00:00"` in `DEFAULT_CONFIG`, `get_rollover_time()`, and `set_rollover_time()`** in `tiktok_bot/config.py`.
- [ ] **Step 4: Run pytest on `tests/test_config.py`** to verify pass.

### Task 2: UI Log-First Layout, Clean Header Buttons, Sync Dot & Bulletproof Rollover State Machine
**Files:**
- Modify: `tiktok_bot/ui.py`
- Test: `tests/test_ui_smoke.py`

- [ ] **Step 1: Add tests in `tests/test_ui_smoke.py`** covering:
  - Default active tab is `"ACTIVITY LOG"` and `today_summary_label` renders accurate counts.
  - Header buttons display `"RUN NOW"`, `"LOGOUT"`, `"LOGIN"`, `"RE-LOGIN"`.
  - `status_dot` turns green (`#16A34A`) when connected and red (`#DC2626`) when expired/disconnected, and `_update_status_indicator(pulse=True)` triggers pulse transition.
  - `rollover_entry` renders default `"00:00"` and `_save_schedule()` persists both `schedule_time` and `rollover_time`.
  - Rollover waits until `now_hhmm >= rollover_time`, reschedules safely via `finally:` even after an exception in tick body, waits 5s on sleep-wake jump, and queues a 60s retry when streaks stay pending.
- [ ] **Step 2: Run pytest on `tests/test_ui_smoke.py`** to confirm failure.
- [ ] **Step 3: Refactor & implement cleanly in `tiktok_bot/ui.py`** (shared `_parse_hhmm`, `_format_today_summary`, `_build_log_tab`, clean header status frame + pulse helper, `_refresh_countdown` `finally:` safety, `_evaluate_day_rollover`, retry handler, consistent `enabled` defaults).
- [ ] **Step 4: Run full pytest suite (`python -m pytest tests/ -v`)** to verify 100% pass.

### Task 3: Commit, Compile, Deploy & Final Verify
- [ ] Commit spec, plan, and implementation cleanly.
- [ ] Build executable via `python build_exe.py`.
- [ ] Stop any running instance, deploy to `C:\Users\gaykn\Downloads\TikTokStreakBot\`, verify file timestamp & `STATUS: STOPPED`, and push to `origin/main`.
