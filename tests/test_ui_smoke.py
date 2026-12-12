# tests/test_ui_smoke.py
import pytest
from unittest.mock import MagicMock
from tiktok_bot.config import ConfigManager
from tiktok_bot.engine import TikTokEngine
from tiktok_bot.scheduler import SchedulerEngine

def test_theme_constants():
    from tiktok_bot import theme
    assert theme.BG_DARK == "#121212"
    assert theme.TEXT_WHITE == "#FFFFFF"
    assert theme.BORDER_COLOR == "#333333"
    assert theme.PANEL_BG == "#1A1A1A"
    assert theme.BUTTON_WHITE == "#EDEDED"

def test_ui_import_and_helpers():
    import tiktok_bot.ui
    assert hasattr(tiktok_bot.ui, "MonochromeApp")

def test_monochrome_app_instantiation_and_features(tmp_path, monkeypatch):
    log_file = tmp_path / "app.log"
    monkeypatch.setattr("tiktok_bot.ui.get_log_path", lambda: log_file)

    mock_config = MagicMock(spec=ConfigManager)
    mock_config.get_schedule_time.return_value = "23:00"
    mock_config.get_rollover_time.return_value = "00:00"
    mock_config.get_auto_send_on_startup.return_value = True
    mock_config.get_message_mode.return_value = "default"
    mock_config.get_custom_pool.return_value = ["🔥", "Streak test"]
    mock_config.get_friend_targets.return_value = {
        "user_1": {"name": "Bob", "enabled": True, "last_sent": "2026-10-27T21:00:00"},
        "user_2": {"name": "Alice", "enabled": False, "last_sent": None}
    }

    mock_engine = MagicMock(spec=TikTokEngine)
    mock_engine.is_authenticated.return_value = True

    mock_scheduler = MagicMock(spec=SchedulerEngine)
    mock_scheduler.get_seconds_until_next_run.return_value = 7200

    from tiktok_bot.ui import MonochromeApp
    app = MonochromeApp(mock_config, mock_engine, mock_scheduler)
    try:
        assert "TIKTOK STREAK AUTOMATOR" in app.title()
        assert hasattr(app, "tabview")
        assert hasattr(app, "log_box")

        # Default first tab must be ACTIVITY LOG with Today's summary bar
        assert app.tabview.get() == "ACTIVITY LOG"
        assert hasattr(app, "today_summary_label")
        assert "TODAY:" in app.today_summary_label.cget("text")

        # Clean header buttons
        assert hasattr(app, "run_btn")
        assert app.run_btn.cget("text") == "RUN NOW"
        assert app.login_btn.cget("text") == "LOGOUT"

        # Test status indicator + green/red status dot
        assert hasattr(app, "status_dot")
        assert "CONNECTED" in app.status_badge.cget("text")
        assert app.status_dot.cget("text_color") == "#16A34A"

        # Test log appending & persistent file logging
        app.log("Test log entry")
        app.update()
        log_content = app.log_box.get("1.0", "end")
        assert "Test log entry" in log_content
        assert log_file.exists()
        assert "Test log entry" in log_file.read_text(encoding="utf-8")

        # Test clearing log
        app._clear_log()
        assert app.log_box.get("1.0", "end").strip() == ""

        # Test friend filtering
        app._filter_text = "alice"
        app._populate_friends_list()

        # Test bulk toggle (uses atomic set_all_friends_enabled)
        app._bulk_toggle_friends(True)
        mock_config.set_all_friends_enabled.assert_called_with(True)

        # Test save schedule (saves both backup schedule_time and rollover_time)
        app.time_entry.delete(0, "end")
        app.time_entry.insert(0, "22:30")
        app.rollover_entry.delete(0, "end")
        app.rollover_entry.insert(0, "00:05")
        app._save_schedule()
        mock_config.set_schedule_time.assert_called_with("22:30")
        mock_config.set_rollover_time.assert_called_with("00:05")

        # Test save pool
        app.pool_box.delete("1.0", "end")
        app.pool_box.insert("1.0", "Line 1\nLine 2")
        app._save_pool()
        mock_config.set_custom_pool.assert_called_with(["Line 1", "Line 2"])

        # Test disconnected status
        mock_engine.is_authenticated.return_value = False
        app._update_status_indicator()
        assert "[DISCONNECTED]" in app.status_badge.cget("text")
        assert app.login_btn.cget("text") == "LOGIN"
        assert app.status_dot.cget("text_color") == "#DC2626"

        # Test session expired status
        mock_engine.is_session_expired = True
        app._update_status_indicator()
        assert "SESSION EXPIRED" in app.status_badge.cget("text")
        assert app.login_btn.cget("text") == "RE-LOGIN"
        assert app.status_dot.cget("text_color") == "#DC2626"

        # Test pulse on sync check for red dot
        app._update_status_indicator(pulse=True)
        assert app.status_dot.cget("text_color") == "#FCA5A5"
        
        # Test recovery from expired to active + green pulse
        mock_engine.is_session_expired = False
        mock_engine.is_authenticated.return_value = True
        app._update_status_indicator(pulse=True)
        assert "CONNECTED" in app.status_badge.cget("text")
        assert app.login_btn.cget("text") == "LOGOUT"
        assert app.status_dot.cget("text_color") == "#86EFAC"

        # Test periodic sync ticker in countdown
        app._sync_ticker = 2
        app._refresh_countdown()
        assert app._sync_ticker == 0

        # Test trigger_scheduled_run concurrency & busy deferral
        app._is_busy = True
        app.trigger_scheduled_run()
        app.update()
        assert "Scheduled run deferred - engine currently busy." in app.log_box.get("1.0", "end")

        app._is_busy = False
        app.trigger_scheduled_run()
        # Wait briefly for thread to finish while pumping Tkinter events
        import time
        for _ in range(30):
            app.update()
            if not app._is_busy:
                break
            time.sleep(0.05)
        mock_engine.dispatch_streaks_to_targets.assert_called_with(force=False, log_callback=app.log)

        # Test single test message trigger
        mock_engine.send_single_test_message.return_value = True
        mock_config.get_next_message.return_value = "🔥"
        app._trigger_test_first_friend()
        for _ in range(30):
            app.update()
            if not app._is_busy:
                break
            time.sleep(0.05)
        mock_engine.send_single_test_message.assert_called_with(user_id="user_1", message="🔥", name="Bob", log_callback=app.log)

        # Test boot and send switches
        assert hasattr(app, "boot_switch")
        assert hasattr(app, "send_switch")
        assert hasattr(app, "sleep_switch")

        app.boot_launch_var.set(True)
        app._toggle_boot_launch()
        mock_config.set_run_on_startup.assert_called_with(True)

        app.startup_send_var.set(False)
        app._toggle_auto_send_startup()
        mock_config.set_auto_send_on_startup.assert_called_with(False)

        app.sleep_dispatch_var.set(True)
        app._toggle_sleep_after_dispatch()
        mock_config.set_sleep_after_dispatch.assert_called_with(True)

        mock_config.get_sleep_after_dispatch.return_value = True
        app._trigger_delayed_sleep()
        app.update()
        assert "Entering PC sleep in 30 seconds" in app.log_box.get("1.0", "end")
        # Cancel pending sleep timer to clean up
        if app._pending_sleep_id is not None:
            app.after_cancel(app._pending_sleep_id)
            app._pending_sleep_id = None

        # Test startup catchup check when streaks not sent today
        from datetime import datetime
        mock_config.get_auto_send_on_startup.return_value = True
        mock_config.get_friend_targets.return_value = {
            "u1": {"name": "Alice", "enabled": True, "last_sent": "2026-01-01T00:00:00"}
        }
        assert app._needs_streak_today() is True

        # Test _needs_streak_today returns False when enabled is missing or False
        mock_config.get_friend_targets.return_value = {
            "u1": {"name": "Alice", "last_sent": "2026-01-01T00:00:00"}
        }
        assert app._needs_streak_today() is False

        # Test startup catchup check when already sent today
        mock_engine.is_authenticated.return_value = True
        today_str = datetime.now().strftime("%Y-%m-%d")
        mock_config.get_friend_targets.return_value = {
            "u1": {"name": "Alice", "enabled": True, "last_sent": f"{today_str}T10:00:00"}
        }
        assert app._needs_streak_today() is False
        app._check_startup_catchup()
        app.update()
        assert "Zero duplicates needed" in app.log_box.get("1.0", "end")

        # Test startup catchup defers when busy
        orig_after = app.after
        app._is_busy = True
        app.after = MagicMock()
        app._check_startup_catchup()
        app.after.assert_called_with(5000, app._check_startup_catchup)
        app.after = orig_after
        app._is_busy = False

        # Test login completion triggers auto-refresh and catchup
        mock_engine.open_interactive_login.return_value = True
        orig_refresh = app._refresh_friends
        orig_catchup = app._check_startup_catchup
        app._refresh_friends = MagicMock()
        app._check_startup_catchup = MagicMock()
        app._run_login()
        app._poll_ui_queue()
        app.update()
        app._refresh_friends.assert_called_once()
        app._check_startup_catchup.assert_called_once()
        app._refresh_friends = orig_refresh

        # Test toggle auto_send_startup triggers catchup when enabled
        app.startup_send_var.set(True)
        app._check_startup_catchup.reset_mock()
        app._toggle_auto_send_startup()
        app._check_startup_catchup.assert_called_once()
        app._check_startup_catchup = orig_catchup

        # Test trigger test startup send button
        app._trigger_test_startup_send()
        app.update()
        assert "zero duplicate policy active" in app.log_box.get("1.0", "end")

        # Test trigger send selected button
        mock_config.get_friend_targets.return_value = {
            "u1": {"name": "Alice", "enabled": True, "last_sent": None}
        }
        app._trigger_send_selected()
        for _ in range(30):
            app.update()
            if not app._is_busy:
                break
            time.sleep(0.05)
        mock_engine.dispatch_streaks_to_targets.assert_called_with(force=False, log_callback=app.log)

        # --- Test Midnight & Wake Day Rollover ---
        # 1. Rollover triggers scheduled run when streaks are needed
        mock_config.get_auto_send_on_startup.return_value = True
        mock_config.get_rollover_time.return_value = "00:00"
        mock_engine.is_authenticated.return_value = True
        app._is_busy = False
        orig_trigger = app.trigger_scheduled_run
        app.trigger_scheduled_run = MagicMock()
        mock_config.get_friend_targets.return_value = {
            "u1": {"name": "Alice", "enabled": True, "last_sent": "2026-01-01T00:00:00"}
        }
        app._check_day_rollover()
        app.trigger_scheduled_run.assert_called_once()
        assert "[Midnight Rollover] New calendar day detected" in app.log_box.get("1.0", "end")

        # 2. Rollover skips when all streaks already sent
        app.trigger_scheduled_run.reset_mock()
        mock_config.get_friend_targets.return_value = {
            "u1": {"name": "Alice", "enabled": True, "last_sent": f"{today_str}T01:00:00"}
        }
        app._check_day_rollover()
        app.trigger_scheduled_run.assert_not_called()
        assert "[Midnight Rollover] All streaks already sent for today" in app.log_box.get("1.0", "end")

        # 3. Rollover skips when auto_send_on_startup is disabled
        app.trigger_scheduled_run.reset_mock()
        mock_config.get_auto_send_on_startup.return_value = False
        mock_config.get_friend_targets.return_value = {
            "u1": {"name": "Alice", "enabled": True, "last_sent": "2026-01-01T00:00:00"}
        }
        app._check_day_rollover()
        app.trigger_scheduled_run.assert_not_called()

        # 4. Rollover defers when busy
        mock_config.get_auto_send_on_startup.return_value = True
        app._is_busy = True
        app.trigger_scheduled_run.reset_mock()
        app.after = MagicMock()
        app._check_day_rollover()
        app.trigger_scheduled_run.assert_not_called()
        app.after.assert_called_with(5000, app._check_day_rollover)
        app.after = orig_after
        app._is_busy = False
        app.trigger_scheduled_run = orig_trigger

        # 5. _refresh_countdown gates by rollover_time & detects date change
        orig_rollover = app._check_day_rollover
        app._check_day_rollover = MagicMock()
        app._rollover_done_day = "2000-01-01"
        app._last_tick_ts = time.time()
        mock_config.get_rollover_time.return_value = "23:59"
        if datetime.now().strftime("%H:%M") < "23:59":
            app._refresh_countdown()
            app._check_day_rollover.assert_not_called()

        mock_config.get_rollover_time.return_value = "00:00"
        app._rollover_done_day = "2000-01-01"
        app._last_tick_ts = time.time()
        app._refresh_countdown()
        assert app._rollover_done_day == today_str
        app._check_day_rollover.assert_called_once()

        # 6. Sleep/wake jump (>15s gap) schedules delayed 5s rollover check
        app._check_day_rollover.reset_mock()
        app._rollover_done_day = "2000-01-01"
        app._last_tick_ts = time.time() - 60.0
        app.after = MagicMock()
        app._refresh_countdown()
        app.after.assert_any_call(5000, app._check_day_rollover)
        app.after = orig_after

        # 7. _refresh_countdown schedules next 1s tick via finally even if scheduler throws
        mock_scheduler.get_seconds_until_next_run.side_effect = RuntimeError("clock glitch")
        app.after = MagicMock()
        app._refresh_countdown()
        app.after.assert_any_call(1000, app._refresh_countdown)
        mock_scheduler.get_seconds_until_next_run.side_effect = None
        mock_scheduler.get_seconds_until_next_run.return_value = 7200
        app.after = orig_after
        app._check_day_rollover = orig_rollover

        # 8. Pending streaks after scheduled run trigger 60s retry (and skip sleep until retried)
        mock_config.get_auto_send_on_startup.return_value = True
        mock_engine.is_session_expired = False
        mock_config.get_friend_targets.return_value = {
            "u1": {"name": "Alice", "enabled": True, "last_sent": "2026-01-01T00:00:00"}
        }
        mock_engine.dispatch_streaks_to_targets.return_value = {}
        app._rollover_retry_count = 0
        app.after = MagicMock()
        app._run_scheduled_streaks()
        app._poll_ui_queue()
        assert app._rollover_retry_count == 1
        app.after.assert_any_call(60000, app._retry_pending_dispatch)
        app.after = orig_after

        # 9. Empty inbox fetch preserves existing targets (no data wipe)
        mock_config.merge_fetched_conversations.reset_mock()
        mock_config.set_all_friend_targets.reset_mock()
        mock_engine.fetch_conversations.return_value = []
        app._run_refresh_friends()
        app._poll_ui_queue()
        mock_config.merge_fetched_conversations.assert_not_called()
        mock_config.set_all_friend_targets.assert_not_called()

        # 10. Non-empty partial fetch uses atomic merge_fetched_conversations
        mock_engine.fetch_conversations.return_value = [{"id": "u2", "name": "Bob"}]
        app._run_refresh_friends()
        app._poll_ui_queue()
        mock_config.merge_fetched_conversations.assert_called_once_with(
            [{"id": "u2", "name": "Bob"}], record_sync=True
        )

        # 11. Steady status update cancels any in-flight dot pulse timer
        app._update_status_indicator(pulse=True)
        assert app._pending_dot_pulse_id is not None
        app._update_status_indicator(pulse=False)
        assert app._pending_dot_pulse_id is None

        # 12. Header minsize accommodates compact header controls safely
        assert app._min_width >= 820

        # 13. Busy retry stores timer ID and disconnect cancels active retry timer
        mock_engine.is_authenticated.return_value = True
        app._is_busy = True
        app._pending_rollover_retry_id = None
        app._retry_pending_dispatch()
        assert app._pending_rollover_retry_id is not None
        app._is_busy = False
        app._trigger_disconnect()
        assert app._pending_rollover_retry_id is None

        # 14. In-app update banner lifecycle, busy guard, and dismiss guard
        from tiktok_bot.updater import UpdateInfo
        fake_update = UpdateInfo(
            version="9.9.9",
            tag_name="v9.9.9",
            download_url="https://github.com/gaykning-crypto/tiktok-streak-bot/releases/download/v9.9.9/TikTokStreakBot-windows.zip",
            html_url="https://github.com/gaykning-crypto/tiktok-streak-bot/releases/tag/v9.9.9",
        )
        monkeypatch.setattr("tiktok_bot.ui.check_for_update", lambda current_version="": fake_update)
        assert hasattr(app, "check_update_btn")
        assert app._update_banner_visible is False
        app._run_update_check(manual=True)
        app._poll_ui_queue()
        assert app._update_banner_visible is True
        assert "v9.9.9" in app.update_banner_label.cget("text")

        # Cannot dismiss while updating
        app._is_updating = True
        app._dismiss_update_banner()
        assert app._update_banner_visible is True
        app._is_updating = False

        # Refuses to apply update while engine is busy
        app._is_busy = True
        app._trigger_apply_update()
        assert app._is_updating is False
        app._is_busy = False

        app._dismiss_update_banner()
        assert app._update_banner_visible is False

        # 15. Group Test (Selected) triggers force dispatch for checked friends
        assert hasattr(app, "group_test_btn")
        mock_config.get_friend_targets.return_value = {
            "u1": {"name": "Alice", "enabled": True, "last_sent": None},
            "u2": {"name": "Bob", "enabled": True, "last_sent": None},
        }
        mock_engine.dispatch_streaks_to_targets.reset_mock()
        app._is_busy = False
        app._trigger_group_test_selected()
        for _ in range(30):
            app.update()
            if not app._is_busy:
                break
            time.sleep(0.05)
        mock_engine.dispatch_streaks_to_targets.assert_called_with(force=True, log_callback=app.log)

        # 16. Auto-refresh inbox cooldown selector and guarded trigger
        assert hasattr(app, "auto_refresh_menu")
        assert hasattr(app, "sync_status_label")
        app._on_auto_refresh_changed("6h")
        mock_config.set_inbox_auto_refresh_hours.assert_called_with(6)

        orig_refresh = app._refresh_friends
        app._refresh_friends = MagicMock()
        app._is_busy = False
        app._last_auto_refresh_attempt_ts = 0.0
        mock_engine.is_authenticated.return_value = True
        mock_config.is_inbox_sync_due.return_value = True
        app._maybe_auto_refresh_inbox()
        app._refresh_friends.assert_called_once()

        # Immediate second call is suppressed by attempt cooldown
        app._maybe_auto_refresh_inbox()
        app._refresh_friends.assert_called_once()
        app._refresh_friends = orig_refresh

        # 17. Copy Activity Log button copies log contents safely
        assert hasattr(app, "copy_log_btn")
        app._copy_log()

        # 18. Lock-protected mutual exclusion between _is_busy and _is_updating + 30s busy deferral retry
        assert hasattr(app, "_op_lock")
        app._is_busy = False
        app._is_updating = True
        app.after = MagicMock(return_value="retry_timer_30s")
        app.trigger_scheduled_run(allow_sleep=True)
        assert app._is_busy is False
        assert app._pending_scheduled_retry_id == "retry_timer_30s"
        assert any(call.args[0] == 30000 for call in app.after.call_args_list)
        app._pending_scheduled_retry_id = None
        app.after = orig_after
        app._is_updating = False

        # 19. W-H1 sleep gating: only legitimate nightly scheduled run (allow_sleep=True) that succeeds may sleep
        orig_delayed_sleep = app._trigger_delayed_sleep
        app._trigger_delayed_sleep = MagicMock()
        mock_config.get_sleep_after_dispatch.return_value = True
        mock_config.get_auto_send_on_startup.return_value = False
        mock_config.get_friend_targets.return_value = {
            "u1": {"name": "Alice", "enabled": True, "last_sent": f"{today_str}T23:00:00"}
        }
        mock_engine.is_session_expired = False
        mock_engine.dispatch_streaks_to_targets.return_value = {"u1": True}

        # 19a. Startup/manual/test scheduled run (allow_sleep=False) must NEVER sleep
        app._run_scheduled_streaks(allow_sleep=False)
        app._poll_ui_queue()
        app._trigger_delayed_sleep.assert_not_called()

        # 19b. Expired session on nightly run (allow_sleep=True) must NEVER sleep
        mock_engine.is_session_expired = True
        app._run_scheduled_streaks(allow_sleep=True)
        app._poll_ui_queue()
        app._trigger_delayed_sleep.assert_not_called()

        # 19c. Failed target on nightly run (allow_sleep=True) must NEVER sleep
        mock_engine.is_session_expired = False
        mock_engine.dispatch_streaks_to_targets.return_value = {"u1": False}
        app._run_scheduled_streaks(allow_sleep=True)
        app._poll_ui_queue()
        app._trigger_delayed_sleep.assert_not_called()

        # 19d. Legitimate nightly run (allow_sleep=True) with all targets sent DOES trigger delayed sleep
        mock_engine.dispatch_streaks_to_targets.return_value = {"u1": True}
        app._run_scheduled_streaks(allow_sleep=True)
        app._poll_ui_queue()
        app._trigger_delayed_sleep.assert_called_once()
        app._trigger_delayed_sleep = orig_delayed_sleep

        # 20. W-H2 _check_startup_catchup respects custom rollover_time (skips if before reset time)
        mock_config.get_auto_send_on_startup.return_value = True
        mock_config.get_rollover_time.return_value = "23:59"
        mock_config.get_friend_targets.return_value = {
            "u1": {"name": "Alice", "enabled": True, "last_sent": "2026-01-01T00:00:00"}
        }
        mock_engine.is_authenticated.return_value = True
        orig_trigger_sched = app.trigger_scheduled_run
        app.trigger_scheduled_run = MagicMock()
        if datetime.now().strftime("%H:%M") < "23:59":
            app._check_startup_catchup()
            app.trigger_scheduled_run.assert_not_called()
        app.trigger_scheduled_run = orig_trigger_sched

    finally:
        app.withdraw()
        app.destroy()


def test_boot_before_rollover_time_leaves_done_day_unset():
    from datetime import datetime
    from tiktok_bot.ui import MonochromeApp

    before_reset = datetime(2026, 12, 11, 3, 59, 0)
    at_reset = datetime(2026, 12, 11, 4, 0, 0)
    after_reset = datetime(2026, 12, 11, 23, 30, 0)

    assert MonochromeApp._compute_initial_rollover_done_day(before_reset, "04:00") is None
    assert MonochromeApp._compute_initial_rollover_done_day(at_reset, "04:00") == "2026-12-11"
    assert MonochromeApp._compute_initial_rollover_done_day(after_reset, "04:00") == "2026-12-11"
