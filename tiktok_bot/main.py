"""Application Entrypoint & System Tray Integration for TikTok Streak Automator."""
import os
import socket
import sys
import threading
from typing import Optional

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


def ensure_single_instance(port: int = SINGLE_INSTANCE_PORT) -> Optional[socket.socket]:
    """Ensures only a single instance of the application runs.
    If another instance is active, sends a wakeup signal to restore its window and exits.
    """
    server_sock = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
    try:
        server_sock.bind(("127.0.0.1", port))
        server_sock.listen(1)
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
                data = conn.recv(1024)
                conn.close()
                if b"SHOW" in data:
                    def _show():
                        app.deiconify()
                        app.lift()
                        app.focus_force()
                    if hasattr(app, "post_to_main"):
                        app.post_to_main(_show)
                    else:
                        app.after(0, _show)
            except Exception:
                break

    t = threading.Thread(target=_listen, daemon=True)
    t.start()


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
            app.after(0, app.deiconify)
            app.after(0, app.lift)

        def exit_app(icon, item):
            scheduler.stop()
            icon.stop()
            app.after(0, app.destroy)

        menu = pystray.Menu(
            pystray.MenuItem("Open TikTok Streak Automator", show_app, default=True),
            pystray.MenuItem("Exit", exit_app)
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
        app.log("Scheduled streak run triggered by timer.")
        app.trigger_scheduled_run()

    scheduler.start(on_scheduled_run)

    # Optional tray thread
    tray_icon = create_tray_icon(app, scheduler)
    if tray_icon:
        def on_close():
            app.withdraw()
            app.log("App running minimized in system tray. Right-click tray icon to Exit.")
        app.protocol("WM_DELETE_WINDOW", on_close)

        tray_thread = threading.Thread(target=tray_icon.run, daemon=True)
        tray_thread.start()

    if "--minimized" in sys.argv:
        app.withdraw()
        if hasattr(app, "log"):
            app.log("App launched minimized in background system tray.")

    try:
        app.mainloop()
    finally:
        if server_sock:
            try:
                server_sock.close()
            except Exception:
                pass
        scheduler.stop()
        if tray_icon:
            try:
                tray_icon.stop()
            except Exception:
                pass


if __name__ == "__main__":
    main()
