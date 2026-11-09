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

        # Test status indicator
        assert "CONNECTED" in app.status_badge.cget("text")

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

        # Test bulk toggle
        app._bulk_toggle_friends(True)
        assert mock_config.set_friend_target.called

        # Test save schedule
        app.time_entry.delete(0, "end")
        app.time_entry.insert(0, "22:30")
        app._save_schedule()
        mock_config.set_schedule_time.assert_called_with("22:30")

        # Test save pool
        app.pool_box.delete("1.0", "end")
        app.pool_box.insert("1.0", "Line 1\nLine 2")
        app._save_pool()
        mock_config.set_custom_pool.assert_called_with(["Line 1", "Line 2"])

        # Test disconnected status
        mock_engine.is_authenticated.return_value = False
        app._update_status_indicator()
        assert "[DISCONNECTED]" in app.status_badge.cget("text")

        # Test session expired status
        mock_engine.is_session_expired = True
        app._update_status_indicator()
        assert "SESSION EXPIRED" in app.status_badge.cget("text")
        
        # Test recovery from expired to active
        mock_engine.is_session_expired = False
        mock_engine.is_authenticated.return_value = True
        app._update_status_indicator()
        assert "CONNECTED" in app.status_badge.cget("text")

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
        app._is_busy = True
        app.after = MagicMock()
        app._check_startup_catchup()
        app.after.assert_called_with(5000, app._check_startup_catchup)
        app._is_busy = False

        # Test login completion triggers catchup
        mock_engine.open_interactive_login.return_value = True
        app._check_startup_catchup = MagicMock()
        app._run_login()
        app._poll_ui_queue()
        app.update()
        app._check_startup_catchup.assert_called_once()

        # Test toggle auto_send_startup triggers catchup when enabled
        app.startup_send_var.set(True)
        app._check_startup_catchup.reset_mock()
        app._toggle_auto_send_startup()
        app._check_startup_catchup.assert_called_once()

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
        mock_engine.is_authenticated.return_value = True
        app._is_busy = False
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
        app._is_busy = False

        # 5. _refresh_countdown detects date change and invokes _check_day_rollover
        app._check_day_rollover = MagicMock()
        app._last_checked_day = "2000-01-01"
        app._refresh_countdown()
        assert app._last_checked_day == today_str
        app._check_day_rollover.assert_called_once()

    finally:
        app.withdraw()
        app.destroy()
