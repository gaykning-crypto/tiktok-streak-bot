"""Application Entrypoint & System Tray Integration for TikTok Streak Automator."""
from pathlib import Path
import socket
import sys
import threading
from typing import Optional

# Ensure repo root is on sys.path when invoked directly as `pythonw path/to/tiktok_bot/main.py`
if __package__ in (None, ""):
    _repo_root = str(Path(__file__).resolve().parent.parent)
    if _repo_root not in sys.path:
        sys.path.insert(0, _repo_root)

if sys.platform == "win32" and hasattr(sys.stdout, "reconfigure"):
    try:
        sys.stdout.reconfigure(encoding="utf-8", errors="replace")
        sys.stderr.reconfigure(encoding="utf-8", errors="replace")
    except Exception:
        pass

from tiktok_bot.config import ConfigManager
from tiktok_bot.engine import TikTokEngine
from tiktok_bot.scheduler import SchedulerEngine
from tiktok_bot.startup import cleanup_legacy_startup_shortcut
from tiktok_bot.ui import MonochromeApp

SINGLE_INSTANCE_PORT = 49228


def _dispatch_to_main(app, fn) -> None:
    """Safely route a callback onto the Tk main thread via post_to_main when available."""
    post = getattr(app, "post_to_main", None)
    if callable(post):
        post(fn)
    else:
        app.after(0, fn)


def ensure_single_instance(port: int = SINGLE_INSTANCE_PORT) -> Optional[socket.socket]:
    """Ensures only a single instance of the application runs.
    If another instance is active, sends a wakeup signal to restore its window and exits.
    """
    server_sock = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
    try:
        server_sock.bind(("127.0.0.1", port))
        server_sock.listen(5)
        return server_sock
    except OSError:
        try:
            client = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
            client.settimeout(2.0)
            client.connect(("127.0.0.1", port))
            client.sendall(b"SHOW\n")
            client.close()
        except Exception:
            pass
        sys.exit(0)


def start_instance_listener(server_sock: socket.socket, app):
    """Listens for wakeup requests from duplicate launches to restore the window."""
    def _listen():
        while True:
            try:
                conn, _ = server_sock.accept()
            except OSError:
                # Server socket closed on shutdown
                break
            except Exception:
                continue

            data = b""
            try:
                conn.settimeout(2.0)
                data = conn.recv(1024)
            except Exception:
                continue
            finally:
                try:
                    conn.close()
                except Exception:
                    pass

            if b"SHOW" in data:
                def _show():
                    app.deiconify()
                    app.lift()
                    if hasattr(app, "focus_force"):
                        app.focus_force()
                try:
                    _dispatch_to_main(app, _show)
                except Exception:
                    continue

    t = threading.Thread(target=_listen, daemon=True)
    t.start()
    return t


def create_tray_icon(app, scheduler):
    """Initializes Windows system tray icon if pystray & PIL are present."""
    try:
        import pystray
        from PIL import Image, ImageDraw
        from tiktok_bot.paths import get_asset_path

        icon_png = get_asset_path("icon.png")
        img = None
        if icon_png.exists():
            try:
                img = Image.open(icon_png)
                if hasattr(img, "resize"):
                    img = img.resize((64, 64))
            except Exception:
                img = None
        if img is None:
            img = Image.new("RGB", (32, 32), color="#121212")
            draw = ImageDraw.Draw(img)
            draw.rectangle([6, 6, 26, 26], fill="#FFFFFF")
            draw.rectangle([10, 10, 22, 22], fill="#121212")

        def show_app(icon, item):
            def _do_show():
                app.deiconify()
                app.lift()
                if hasattr(app, "focus_force"):
                    app.focus_force()
            _dispatch_to_main(app, _do_show)

        def exit_app(icon, item):
            try:
                scheduler.stop()
            except Exception:
                pass
            try:
                icon.stop()
            except Exception:
                pass

            def _do_exit():
                try:
                    app.quit()
                except Exception:
                    pass
                try:
                    app.destroy()
                except Exception:
                    pass

            _dispatch_to_main(app, _do_exit)

        menu = pystray.Menu(
            pystray.MenuItem("Open TikTok Streak Automator", show_app, default=True),
            pystray.MenuItem("Exit", exit_app),
        )
        icon = pystray.Icon("TikTokStreakBot", img, "TikTok Streak Automator", menu)
        return icon
    except Exception as e:
        print(f"[Tray] Tray icon initialization skipped: {e}")
        return None


def main():
    cleanup_legacy_startup_shortcut()
    server_sock = ensure_single_instance()

    config = ConfigManager()
    engine = TikTokEngine(config)
    scheduler = SchedulerEngine(config)

    app = MonochromeApp(config, engine, scheduler)
    if server_sock:
        start_instance_listener(server_sock, app)

    def on_scheduled_run():
        def _run_on_main():
            app.log("Scheduled streak run triggered by timer.")
            app.trigger_scheduled_run(allow_sleep=True)
        _dispatch_to_main(app, _run_on_main)

    scheduler.start(on_scheduled_run)

    # Optional tray thread
    tray_icon = create_tray_icon(app, scheduler)
    if tray_icon is not None:
        def on_close():
            min_getter = getattr(config, "get_minimize_to_tray", None)
            should_minimize = bool(min_getter()) if callable(min_getter) else True
            if should_minimize:
                app.withdraw()
                app.log("App running minimized in system tray. Right-click tray icon to Exit.")
            else:
                try:
                    scheduler.stop()
                except Exception:
                    pass
                try:
                    tray_icon.stop()
                except Exception:
                    pass
                try:
                    app.quit()
                except Exception:
                    pass
                try:
                    app.destroy()
                except Exception:
                    pass

        app.protocol("WM_DELETE_WINDOW", on_close)

        tray_thread = threading.Thread(target=tray_icon.run, daemon=True)
        tray_thread.start()

    if "--minimized" in sys.argv:
        if tray_icon is not None:
            app.withdraw()
            if hasattr(app, "log"):
                app.log("App launched minimized in background system tray.")
        else:
            if hasattr(app, "log"):
                app.log("System tray unavailable; keeping main window visible.")

    try:
        app.mainloop()
    finally:
        if server_sock:
            try:
                server_sock.close()
            except Exception:
                pass
        try:
            scheduler.stop()
        except Exception:
            pass
        if tray_icon is not None:
            try:
                tray_icon.stop()
            except Exception:
                pass


if __name__ == "__main__":
    main()
