"""Application Entrypoint & System Tray Integration for TikTok Streak Automator."""
import os
import sys
import threading
from tiktok_bot.config import ConfigManager
from tiktok_bot.engine import TikTokEngine
from tiktok_bot.scheduler import SchedulerEngine
from tiktok_bot.ui import MonochromeApp


def create_tray_icon(app, scheduler):
    """Initializes Windows system tray icon if pystray & PIL are present."""
    try:
        import pystray
        from PIL import Image, ImageDraw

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
    config = ConfigManager()
    engine = TikTokEngine(config)
    scheduler = SchedulerEngine(config)

    app = MonochromeApp(config, engine, scheduler)

    def on_scheduled_run():
        app.log("Scheduled streak run triggered by timer.")
        engine.dispatch_streaks_to_targets(log_callback=app.log)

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

    try:
        app.mainloop()
    finally:
        scheduler.stop()
        if tray_icon:
            try:
                tray_icon.stop()
            except Exception:
                pass


if __name__ == "__main__":
    main()
