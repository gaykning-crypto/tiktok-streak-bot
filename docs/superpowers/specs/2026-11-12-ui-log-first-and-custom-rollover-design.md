# UI Activity-First Overhaul & Resilient Customizable Rollover Specification

## Overview
Overhauls the monochrome console UI workflow so users immediately see live delivery status upon launch, simplifies header actions, introduces a real-sync green/red pulsing status dot, and resolves silent midnight/sleep-wake rollover failures with a customizable first-of-day reset time (`00:00` default) and network-resilient retries.

## Requirements

### 1. Activity Log First Screen & Today Delivery Summary
- **Tab Order**: Keep the existing monochrome dark palette (`theme.py`), making **`ACTIVITY LOG`** the first/default tab (`ACTIVITY LOG` | `FRIENDS / TARGETS` | `SCHEDULE & CONFIG` | `MESSAGE TEMPLATES`).
- **Remove Cramped Bottom Console**: Eliminate the duplicate bottom console box so `ACTIVITY LOG` spans full tab height.
- **Today's Summary Bar**: Top banner in `ACTIVITY LOG` displays real-time delivery counts (`TODAY: X / Y SENT (Z PENDING)` or `NO FRIENDS SELECTED`) alongside configured `Reset` and `Daily` times, refreshing automatically on load, toggle, fetch, and dispatch.

### 2. Clean Header Controls & Live-Synced Status Dot
- **Header Buttons**:
  - Run button text: `RUN NOW` (triggers force dispatch).
  - Auth button text: `LOGOUT` (connected), `LOGIN` (disconnected), `RE-LOGIN` (session expired).
- **Synced Status Dot (`●`)**:
  - Dedicated `status_dot` adjacent to `status_badge`.
  - Green (`#16A34A`) when working/authenticated; Red (`#DC2626`) when disconnected or expired.
  - On each real 3-second auth check tick (`pulse=True`), softly lifts brightness (`#86EFAC` / `#FCA5A5`) and smoothly returns to resting shade over ~360ms to visibly confirm live syncing without distracting flashing.

### 3. Customizable Rollover Time & Midnight Reliability Fixes
- **Config Schema (`schedule.rollover_time`)**:
  - Defaults to `"00:00"`. Editable in `SCHEDULE & CONFIG` alongside `"DAILY BACKUP RUN TIME"` (`"23:00"` default).
  - Shared `HH:MM` 24-hour validator handles both fields uniformly.
- **Loop Resilience**:
  - Move `self.after(1000, self._refresh_countdown)` into a `finally:` block so transient errors can never permanently stop the countdown, status sync, or rollover watcher.
- **Sleep/Wake & Network Retry State Machine**:
  - Detect wake jumps (`elapsed > 15s` between 1s ticks) and wait 5 seconds before dispatching so Windows Wi-Fi finishes reconnecting.
  - Trigger rollover once `now >= rollover_time` for the current date (`_rollover_done_day`).
  - If dispatch completes with streaks still pending (`_needs_streak_today() == True`) and `not engine.is_session_expired`, schedule automatic retry in 60s (up to 5 retries) and defer `auto_sleep` until complete or retries finish.

## Testing Plan
- `tests/test_config.py`: Test `get_rollover_time()` / `set_rollover_time()` defaults and persistence.
- `tests/test_ui_smoke.py`: Verify tab ordering (`ACTIVITY LOG` default), `Today's Summary` updates, clean button texts (`RUN NOW`, `LOGOUT`, `LOGIN`, `RE-LOGIN`), green/red `status_dot` + pulse behavior, saving both schedule times, `finally:` loop safety, customizable `rollover_time` gating, wake delay, and 60s retry scheduling on pending failures.
