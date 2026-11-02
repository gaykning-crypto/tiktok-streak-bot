# Optional PC Auto-Sleep After Daily Streak Dispatch Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Add an optional, opt-in toggle to put the computer to sleep after automated daily streak dispatch (for notebook automation) with zero mouse hijacking and zero impact on the primary desktop PC.

**Architecture:** A standalone `power.py` module exposes safe OS suspend wrappers. `ConfigManager` persists the `sleep_after_dispatch` boolean (defaulting to `False`). `MonochromeApp` in `ui.py` renders the toggle switch in `SCHEDULE & CONFIG` and triggers a 30-second countdown before calling `sleep_system()` when scheduled dispatch finishes.

**Tech Stack:** Python 3.14, CustomTkinter, ctypes / Windows PowrProf API, pytest.

## Global Constraints
- Must default to `False` (disabled) so the current PC never sleeps unexpectedly.
- Must only trigger on automated runs (scheduled or boot catchup), never on manual `TEST SEND` actions.
- Must remain 100% headless (Playwright Chromium) with zero mouse movement.
- Do NOT launch the executable binary after building.

---

### Task 1: Power Management Helper Module

**Files:**
- Create: `tiktok_bot/power.py`
- Test: `tests/test_power.py`

**Interfaces:**
- Produces: `sleep_system() -> bool`, `is_sleep_supported() -> bool`

- [ ] **Step 1: Write unit tests in `tests/test_power.py`**
- [ ] **Step 2: Run pytest to verify tests fail (module missing)**
- [ ] **Step 3: Implement `tiktok_bot/power.py`**
- [ ] **Step 4: Run pytest to verify all tests pass**
- [ ] **Step 5: Commit `tiktok_bot/power.py` and `tests/test_power.py`**

---

### Task 2: ConfigManager Preference Serialization

**Files:**
- Modify: `tiktok_bot/config.py`
- Modify: `tests/test_config.py`

**Interfaces:**
- Produces: `get_sleep_after_dispatch() -> bool`, `set_sleep_after_dispatch(enabled: bool) -> None`

- [ ] **Step 1: Add unit tests in `tests/test_config.py`**
- [ ] **Step 2: Run pytest to verify failure**
- [ ] **Step 3: Implement getters/setters in `tiktok_bot/config.py` (default: `False`)**
- [ ] **Step 4: Run pytest to verify pass**
- [ ] **Step 5: Commit changes**

---

### Task 3: UI Toggle Switch and Post-Dispatch Delay Trigger

**Files:**
- Modify: `tiktok_bot/ui.py`
- Modify: `tests/test_ui_smoke.py`

**Interfaces:**
- Consumes: `config.get_sleep_after_dispatch()`, `config.set_sleep_after_dispatch()`, `power.sleep_system()`

- [ ] **Step 1: Update `tests/test_ui_smoke.py` to test toggle switch and delayed sleep dispatch**
- [ ] **Step 2: Run pytest to verify failure**
- [ ] **Step 3: Add `sleep_switch` to `SCHEDULE & CONFIG` tab in `tiktok_bot/ui.py`**
- [ ] **Step 4: Hook post-dispatch handler in `_run_scheduled_streaks` with 30s countdown**
- [ ] **Step 5: Run full pytest suite to verify all 54+ tests pass**
- [ ] **Step 6: Commit UI changes**

---

### Task 4: Recompile Standalone Executable and Deploy

**Files:**
- Output: `dist/TikTokStreakBot/*`
- Deploy: `C:\Users\gaykn\Downloads\TikTokStreakBot\*`

- [ ] **Step 1: Run `python build_exe.py`**
- [ ] **Step 2: Copy `dist\TikTokStreakBot\*` to `C:\Users\gaykn\Downloads\TikTokStreakBot\`**
- [ ] **Step 3: Verify binary timestamp and ensure executable is NOT running**
- [ ] **Step 4: Git commit and push to remote**
