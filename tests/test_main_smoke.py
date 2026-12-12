import socket
import threading
import time
from unittest.mock import MagicMock, patch


def test_main_import():
    import tiktok_bot.main
    assert hasattr(tiktok_bot.main, "main")
    assert hasattr(tiktok_bot.main, "create_tray_icon")


def test_create_tray_icon_fallback():
    from tiktok_bot.main import create_tray_icon
    app = MagicMock()
    scheduler = MagicMock()

    with patch.dict("sys.modules", {"pystray": None}):
        icon = create_tray_icon(app, scheduler)
        assert icon is None


def test_create_tray_icon_success_and_callbacks():
    from tiktok_bot.main import create_tray_icon
    app = MagicMock()
    scheduler = MagicMock()

    mock_pystray = MagicMock()
    mock_pil = MagicMock()
    mock_image = MagicMock()
    mock_imagedraw = MagicMock()

    menu_items = []

    def fake_menu_item(text, action, **kwargs):
        item = MagicMock()
        item.text = text
        item.action = action
        menu_items.append(item)
        return item

    mock_pystray.MenuItem = fake_menu_item
    mock_pystray.Menu = MagicMock(return_value="mock_menu")

    with patch.dict("sys.modules", {
        "pystray": mock_pystray,
        "PIL": mock_pil,
        "PIL.Image": mock_image,
        "PIL.ImageDraw": mock_imagedraw,
    }):
        icon = create_tray_icon(app, scheduler)
        assert icon is not None
        assert mock_pystray.Icon.called

        # Test show_app callback routes safely via post_to_main (never direct worker-thread app.after)
        show_action = next(item.action for item in menu_items if item.text.startswith("Open"))
        show_action(icon, None)
        assert app.post_to_main.call_count == 1
        app.after.assert_not_called()
        show_fn = app.post_to_main.call_args[0][0]
        show_fn()
        app.deiconify.assert_called_once()
        app.lift.assert_called_once()

        # Test exit_app callback stops scheduler & tray icon and posts quit+destroy to main thread
        exit_action = next(item.action for item in menu_items if item.text == "Exit")
        exit_action(icon, None)
        scheduler.stop.assert_called_once()
        icon.stop.assert_called_once()
        assert app.post_to_main.call_count == 2
        exit_fn = app.post_to_main.call_args[0][0]
        exit_fn()
        app.quit.assert_called_once()
        app.destroy.assert_called_once()


def test_main_execution_without_tray():
    from tiktok_bot.main import main

    with patch("tiktok_bot.main.ensure_single_instance", return_value=None), \
         patch("tiktok_bot.main.cleanup_legacy_startup_shortcut") as mock_cleanup, \
         patch("tiktok_bot.main.ConfigManager"), \
         patch("tiktok_bot.main.TikTokEngine"), \
         patch("tiktok_bot.main.SchedulerEngine") as mock_sched, \
         patch("tiktok_bot.main.MonochromeApp") as mock_app, \
         patch("tiktok_bot.main.create_tray_icon") as mock_tray:

        mock_app_inst = mock_app.return_value
        mock_sched_inst = mock_sched.return_value
        mock_tray.return_value = None

        main()
        mock_cleanup.assert_called_once()

        mock_sched_inst.start.assert_called_once()
        # Verify the callback passed to scheduler.start routes safely via post_to_main with allow_sleep=True
        on_scheduled_run = mock_sched_inst.start.call_args[0][0]
        on_scheduled_run()
        mock_app_inst.post_to_main.assert_called_once()
        posted_cb = mock_app_inst.post_to_main.call_args[0][0]
        posted_cb()
        mock_app_inst.log.assert_called_with("Scheduled streak run triggered by timer.")
        mock_app_inst.trigger_scheduled_run.assert_called_once_with(allow_sleep=True)

        mock_app_inst.mainloop.assert_called_once()
        mock_sched_inst.stop.assert_called_once()


def test_main_execution_with_tray():
    from tiktok_bot.main import main

    with patch("tiktok_bot.main.ensure_single_instance", return_value=None), \
         patch("tiktok_bot.main.ConfigManager"), \
         patch("tiktok_bot.main.TikTokEngine"), \
         patch("tiktok_bot.main.SchedulerEngine") as mock_sched, \
         patch("tiktok_bot.main.MonochromeApp") as mock_app, \
         patch("tiktok_bot.main.create_tray_icon") as mock_tray, \
         patch("threading.Thread") as mock_thread:

        mock_app_inst = mock_app.return_value
        mock_sched_inst = mock_sched.return_value
        mock_tray_icon = MagicMock()
        mock_tray.return_value = mock_tray_icon

        main()

        mock_thread.assert_called_once_with(target=mock_tray_icon.run, daemon=True)
        mock_thread.return_value.start.assert_called_once()
        mock_app_inst.mainloop.assert_called_once()
        mock_sched_inst.stop.assert_called_once()
        mock_tray_icon.stop.assert_called_once()


def test_ensure_single_instance_prevents_duplicate():
    from tiktok_bot.main import ensure_single_instance

    test_port = 49299
    s1 = ensure_single_instance(port=test_port)
    assert s1 is not None

    with patch("sys.exit") as mock_exit:
        ensure_single_instance(port=test_port)
        mock_exit.assert_called_once_with(0)

    s1.close()


def test_main_execution_minimized_flag():
    import sys
    from tiktok_bot.main import main

    # 1. When tray_icon is unavailable, --minimized must NOT withdraw() into an unreachable invisible window
    with patch("tiktok_bot.main.ensure_single_instance", return_value=None), \
         patch("tiktok_bot.main.ConfigManager"), \
         patch("tiktok_bot.main.TikTokEngine"), \
         patch("tiktok_bot.main.SchedulerEngine"), \
         patch("tiktok_bot.main.MonochromeApp") as mock_app, \
         patch("tiktok_bot.main.create_tray_icon", return_value=None), \
         patch.object(sys, "argv", ["TikTokStreakBot.exe", "--minimized"]):

        mock_app_inst = mock_app.return_value
        main()
        mock_app_inst.withdraw.assert_not_called()

    # 2. When tray_icon IS available, --minimized withdraws cleanly to tray
    with patch("tiktok_bot.main.ensure_single_instance", return_value=None), \
         patch("tiktok_bot.main.ConfigManager"), \
         patch("tiktok_bot.main.TikTokEngine"), \
         patch("tiktok_bot.main.SchedulerEngine"), \
         patch("tiktok_bot.main.MonochromeApp") as mock_app, \
         patch("tiktok_bot.main.create_tray_icon", return_value=MagicMock()), \
         patch("threading.Thread"), \
         patch.object(sys, "argv", ["TikTokStreakBot.exe", "--minimized"]):

        mock_app_inst = mock_app.return_value
        main()
        mock_app_inst.withdraw.assert_called_once()


def test_start_instance_listener_survives_bad_connection():
    from tiktok_bot.main import start_instance_listener

    woke = threading.Event()
    app = MagicMock()

    def fake_post(fn):
        fn()
        woke.set()

    app.post_to_main.side_effect = fake_post

    # Mock server socket yielding: (1) bad connection raising on recv, (2) valid SHOW connection, (3) shutdown OSError
    bad_conn = MagicMock()
    bad_conn.recv.side_effect = socket.timeout("stalled peer")

    good_conn = MagicMock()
    good_conn.recv.return_value = b"SHOW\n"

    server_sock = MagicMock()
    server_sock.accept.side_effect = [
        (bad_conn, ("127.0.0.1", 1111)),
        (good_conn, ("127.0.0.1", 2222)),
        OSError("socket closed"),
    ]

    t = start_instance_listener(server_sock, app)
    assert woke.wait(timeout=2.0) is True
    t.join(timeout=2.0)

    bad_conn.settimeout.assert_called_with(2.0)
    bad_conn.close.assert_called_once()
    good_conn.settimeout.assert_called_with(2.0)
    good_conn.close.assert_called_once()
    app.deiconify.assert_called_once()
    app.lift.assert_called_once()
