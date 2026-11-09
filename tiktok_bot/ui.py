"""Monochrome Utilitarian UI Console for TikTok Streak Automator."""
import queue
import threading
from datetime import datetime
from typing import Optional
import customtkinter as ctk
from tiktok_bot.theme import (
    BG_DARK, PANEL_BG, BORDER_COLOR, TEXT_WHITE, TEXT_MUTED, ACTIVE_BG,
    BUTTON_WHITE, BUTTON_WHITE_HOVER, FONT_MONO, FONT_HEADING, FONT_TITLE
)
from tiktok_bot.paths import get_log_path
from tiktok_bot.config import ConfigManager
from tiktok_bot.engine import TikTokEngine
from tiktok_bot.scheduler import SchedulerEngine
from tiktok_bot.startup import is_windows_startup_enabled, set_windows_startup

ctk.set_appearance_mode("dark")

class MonochromeApp(ctk.CTk):
    def __init__(self, config_manager: ConfigManager, engine: TikTokEngine, scheduler: SchedulerEngine):
        super().__init__()
        self.config = config_manager
        self.engine = engine
        self.scheduler = scheduler

        self.title("TIKTOK STREAK AUTOMATOR // UTILITY CONSOLE")
        self.geometry("860x680")
        self.minsize(760, 580)
        self.configure(fg_color=BG_DARK)

        self._filter_text = ""
        self._is_busy = False
        self._pending_sleep_id = None
        self._last_checked_day = datetime.now().strftime("%Y-%m-%d")
        self._action_queue = queue.Queue()
        self._poll_ui_queue()
        self._build_header()
        self._build_tabs()
        self._build_console()

        self._update_status_indicator()
        self._refresh_countdown()
        self.after(3000, self._check_startup_catchup)

    def _build_header(self):
        header_frame = ctk.CTkFrame(self, fg_color=PANEL_BG, corner_radius=0, border_width=1, border_color=BORDER_COLOR)
        header_frame.pack(fill="x", padx=10, pady=(10, 5))

        title = ctk.CTkLabel(header_frame, text="TIKTOK STREAK AUTOMATOR", font=FONT_TITLE, text_color=TEXT_WHITE)
        title.pack(side="left", padx=15, pady=10)

        self.status_badge = ctk.CTkLabel(header_frame, text="[CHECKING...]", font=FONT_MONO, text_color=TEXT_MUTED)
        self.status_badge.pack(side="left", padx=10)

        self.countdown_label = ctk.CTkLabel(header_frame, text="Next: --:--:--", font=FONT_MONO, text_color=TEXT_WHITE)
        self.countdown_label.pack(side="right", padx=15)

        run_btn = ctk.CTkButton(
            header_frame, text="⚡ RUN NOW (FORCE)", font=FONT_HEADING, fg_color=BUTTON_WHITE, text_color=BG_DARK,
            hover_color=BUTTON_WHITE_HOVER, corner_radius=2, height=30, width=130, command=self._trigger_run_now
        )
        run_btn.pack(side="right", padx=10)

        self.login_btn = ctk.CTkButton(
            header_frame, text="CONNECT TIKTOK", font=FONT_HEADING, fg_color=ACTIVE_BG, text_color=TEXT_WHITE,
            hover_color="#383838", border_width=1, border_color=BORDER_COLOR, corner_radius=2, height=30, command=self._trigger_login
        )
        self.login_btn.pack(side="right", padx=5)

    def _build_tabs(self):
        self.tabview = ctk.CTkTabview(self, fg_color=PANEL_BG, border_width=1, border_color=BORDER_COLOR)
        self.tabview.pack(fill="both", expand=True, padx=10, pady=5)

        self.tab_schedule = self.tabview.add("SCHEDULE & CONFIG")
        self.tab_friends = self.tabview.add("FRIENDS / TARGETS")
        self.tab_messages = self.tabview.add("MESSAGE TEMPLATES")

        self._build_schedule_tab()
        self._build_friends_tab()
        self._build_messages_tab()

    def _build_schedule_tab(self):
        frame = self.tab_schedule
        ctk.CTkLabel(frame, text="DAILY RUN TIME (24h format)", font=FONT_HEADING, text_color=TEXT_WHITE).pack(anchor="w", padx=15, pady=(15, 2))
        
        self.time_entry = ctk.CTkEntry(frame, font=FONT_MONO, width=140, fg_color=BG_DARK, border_color=BORDER_COLOR)
        self.time_entry.insert(0, self.config.get_schedule_time())
        self.time_entry.pack(anchor="w", padx=15, pady=(0, 10))

        save_btn = ctk.CTkButton(frame, text="SAVE SCHEDULE", font=FONT_MONO, fg_color=ACTIVE_BG, text_color=TEXT_WHITE, border_width=1, border_color=BORDER_COLOR, command=self._save_schedule)
        save_btn.pack(anchor="w", padx=15, pady=5)

        # Launch & Boot Controls Frame
        switches_frame = ctk.CTkFrame(frame, fg_color=BG_DARK, border_width=1, border_color=BORDER_COLOR)
        switches_frame.pack(fill="x", padx=15, pady=(10, 5))

        ctk.CTkLabel(switches_frame, text="[LAUNCH & BOOT TOGGLES]", font=FONT_HEADING, text_color=TEXT_WHITE).pack(anchor="w", padx=12, pady=(10, 4))

        # Switch 1: Windows Boot Auto-Launch
        is_boot_enabled = is_windows_startup_enabled() or self.config.get_run_on_startup()
        self.boot_launch_var = ctk.BooleanVar(value=bool(is_boot_enabled))
        self.boot_switch = ctk.CTkSwitch(
            switches_frame,
            text="START WITH WINDOWS (PC BOOT AUTO-LAUNCH)",
            variable=self.boot_launch_var,
            font=FONT_MONO,
            text_color=TEXT_WHITE,
            fg_color=ACTIVE_BG,
            progress_color=BUTTON_WHITE,
            button_color=TEXT_WHITE,
            button_hover_color=BUTTON_WHITE_HOVER,
            command=self._toggle_boot_launch
        )
        self.boot_switch.pack(anchor="w", padx=12, pady=6)

        # Switch 2: Auto-Send on Launch (First of the Day)
        auto_send_val = bool(self.config.get_auto_send_on_startup())
        self.startup_send_var = ctk.BooleanVar(value=auto_send_val)
        self.send_switch = ctk.CTkSwitch(
            switches_frame,
            text="AUTO-SEND FIRST OF THE DAY ON LAUNCH",
            variable=self.startup_send_var,
            font=FONT_MONO,
            text_color=TEXT_WHITE,
            fg_color=ACTIVE_BG,
            progress_color=BUTTON_WHITE,
            button_color=TEXT_WHITE,
            button_hover_color=BUTTON_WHITE_HOVER,
            command=self._toggle_auto_send_startup
        )
        self.send_switch.pack(anchor="w", padx=12, pady=6)

        # Switch 3: Put PC to Sleep After Daily Dispatch
        auto_sleep_val = bool(self.config.get_sleep_after_dispatch())
        self.sleep_dispatch_var = ctk.BooleanVar(value=auto_sleep_val)
        self.sleep_switch = ctk.CTkSwitch(
            switches_frame,
            text="PUT PC TO SLEEP AFTER DAILY DISPATCH (FOR LAPTOPS)",
            variable=self.sleep_dispatch_var,
            font=FONT_MONO,
            text_color=TEXT_WHITE,
            fg_color=ACTIVE_BG,
            progress_color=BUTTON_WHITE,
            button_color=TEXT_WHITE,
            button_hover_color=BUTTON_WHITE_HOVER,
            command=self._toggle_sleep_after_dispatch
        )
        self.sleep_switch.pack(anchor="w", padx=12, pady=6)

        test_boot_btn = ctk.CTkButton(
            switches_frame,
            text="⚡ TEST FIRST-OF-DAY AUTO-SEND (SELECTED FRIENDS)",
            font=FONT_MONO,
            fg_color=ACTIVE_BG,
            text_color=TEXT_WHITE,
            border_width=1,
            border_color=BORDER_COLOR,
            command=self._trigger_test_startup_send
        )
        test_boot_btn.pack(anchor="w", padx=12, pady=(6, 12))

        info_box = ctk.CTkFrame(frame, fg_color=BG_DARK, border_width=1, border_color=BORDER_COLOR)
        info_box.pack(fill="x", padx=15, pady=15)
        
        ctk.CTkLabel(info_box, text="[AUTO-CONFIG DEFAULTS]", font=FONT_HEADING, text_color=TEXT_WHITE).pack(anchor="w", padx=10, pady=(10, 4))
        ctk.CTkLabel(info_box, text="• If unconfigured, the app automatically dispatches streaks at 23:00 (11:00 PM) before midnight.", font=FONT_MONO, text_color=TEXT_MUTED).pack(anchor="w", padx=10, pady=2)
        ctk.CTkLabel(info_box, text="• If PC is off at midnight, Boot Auto-Send dispatches streaks once on first boot of the day.", font=FONT_MONO, text_color=TEXT_MUTED).pack(anchor="w", padx=10, pady=2)
        ctk.CTkLabel(info_box, text="• Auto-Sleep: If enabled, puts notebook to sleep 30 seconds after daily streaks complete.", font=FONT_MONO, text_color=TEXT_MUTED).pack(anchor="w", padx=10, pady=2)
        ctk.CTkLabel(info_box, text="• Strict date check prevents duplicate messages on PC reboot or app restart.", font=FONT_MONO, text_color=TEXT_MUTED).pack(anchor="w", padx=10, pady=2)
        ctk.CTkLabel(info_box, text="• Scheduling runs strictly on local system clock with zero drift.", font=FONT_MONO, text_color=TEXT_MUTED).pack(anchor="w", padx=10, pady=2)
        ctk.CTkLabel(info_box, text="• Fast direct message sending is enabled (zero artificial delay).", font=FONT_MONO, text_color=TEXT_MUTED).pack(anchor="w", padx=10, pady=(2, 10))

    def _build_friends_tab(self):
        frame = self.tab_friends
        top_bar = ctk.CTkFrame(frame, fg_color="transparent")
        top_bar.pack(fill="x", padx=10, pady=5)

        fetch_btn = ctk.CTkButton(top_bar, text="FETCH FROM TIKTOK INBOX", font=FONT_MONO, fg_color=ACTIVE_BG, text_color=TEXT_WHITE, border_width=1, border_color=BORDER_COLOR, command=self._refresh_friends)
        fetch_btn.pack(side="left", padx=(0, 10))

        select_all_btn = ctk.CTkButton(top_bar, text="SELECT ALL", font=FONT_MONO, width=90, fg_color=ACTIVE_BG, text_color=TEXT_WHITE, border_width=1, border_color=BORDER_COLOR, command=lambda: self._bulk_toggle_friends(True))
        select_all_btn.pack(side="left", padx=5)

        deselect_btn = ctk.CTkButton(top_bar, text="DESELECT ALL", font=FONT_MONO, width=100, fg_color=ACTIVE_BG, text_color=TEXT_WHITE, border_width=1, border_color=BORDER_COLOR, command=lambda: self._bulk_toggle_friends(False))
        deselect_btn.pack(side="left", padx=5)

        send_selected_btn = ctk.CTkButton(
            top_bar, text="⚡ TEST FIRST-OF-DAY (SELECTED)", font=FONT_MONO, width=220,
            fg_color=ACTIVE_BG, text_color=TEXT_WHITE, border_width=1, border_color=BORDER_COLOR,
            command=self._trigger_send_selected
        )
        send_selected_btn.pack(side="left", padx=5)

        self.search_entry = ctk.CTkEntry(top_bar, placeholder_text="Filter friends...", font=FONT_MONO, width=160, fg_color=BG_DARK, border_color=BORDER_COLOR)
        self.search_entry.pack(side="right")
        self.search_entry.bind("<KeyRelease>", self._on_filter_changed)

        self.friends_scroll = ctk.CTkScrollableFrame(frame, fg_color=BG_DARK, border_width=1, border_color=BORDER_COLOR)
        self.friends_scroll.pack(fill="both", expand=True, padx=10, pady=5)
        self._populate_friends_list()

    def _on_filter_changed(self, event=None):
        self._filter_text = self.search_entry.get().strip().lower()
        self._populate_friends_list()

    def _bulk_toggle_friends(self, enabled: bool):
        targets = self.config.get_friend_targets()
        for uid, info in targets.items():
            self.config.set_friend_target(uid, info.get("name", uid), enabled)
        self._populate_friends_list()
        status_text = "Selected all" if enabled else "Deselected all"
        self.log(f"{status_text} friends.")

    def _populate_friends_list(self):
        try:
            if not self.winfo_exists():
                return
        except Exception:
            return

        for widget in self.friends_scroll.winfo_children():
            widget.destroy()

        targets = self.config.get_friend_targets()
        if not targets:
            ctk.CTkLabel(self.friends_scroll, text="No friends loaded yet. Click 'FETCH FROM TIKTOK INBOX' or run streak.", font=FONT_MONO, text_color=TEXT_MUTED).pack(pady=20)
            return

        for uid, info in targets.items():
            name = info.get("name", uid)
            if self._filter_text and self._filter_text not in name.lower():
                continue

            row = ctk.CTkFrame(self.friends_scroll, fg_color=PANEL_BG, border_width=1, border_color=BORDER_COLOR)
            row.pack(fill="x", pady=2, padx=5)

            var = ctk.BooleanVar(value=info.get("enabled", False))
            cb = ctk.CTkCheckBox(row, text=name, variable=var, font=FONT_MONO, text_color=TEXT_WHITE,
                                command=lambda u=uid, n=name, v=var: self.config.set_friend_target(u, n, v.get()))
            cb.pack(side="left", padx=10, pady=5)

            last = info.get("last_sent")
            status = f"Last: {last[:16]}" if last else "Not sent today"
            ctk.CTkLabel(row, text=status, font=FONT_MONO, text_color=TEXT_MUTED).pack(side="right", padx=10)

            test_btn = ctk.CTkButton(
                row, text="TEST SEND", font=FONT_MONO, width=80, height=22,
                fg_color=ACTIVE_BG, text_color=TEXT_WHITE, border_width=1, border_color=BORDER_COLOR,
                command=lambda u=uid, n=name: self._trigger_test_friend(u, n)
            )
            test_btn.pack(side="right", padx=6)

    def _build_messages_tab(self):
        frame = self.tab_messages
        ctk.CTkLabel(frame, text="MESSAGE DISPATCH MODE", font=FONT_HEADING, text_color=TEXT_WHITE).pack(anchor="w", padx=15, pady=(15, 5))

        self.mode_var = ctk.StringVar(value=self.config.get_message_mode())
        
        for mode, desc in [("default", "Default Classic (Always sends '🔥')"),
                           ("random", "Random Pool (Picks randomly from custom list)"),
                           ("sequential", "Sequential Order (Cycles in order each day)")]:
            rb = ctk.CTkRadioButton(frame, text=desc, variable=self.mode_var, value=mode, font=FONT_MONO, text_color=TEXT_WHITE,
                                    command=lambda: self.config.set_message_mode(self.mode_var.get()))
            rb.pack(anchor="w", padx=20, pady=4)

        ctk.CTkLabel(frame, text="CUSTOM MESSAGE POOL (one template per line)", font=FONT_HEADING, text_color=TEXT_WHITE).pack(anchor="w", padx=15, pady=(15, 5))
        self.pool_box = ctk.CTkTextbox(frame, font=FONT_MONO, height=120, fg_color=BG_DARK, border_width=1, border_color=BORDER_COLOR)
        self.pool_box.pack(fill="x", padx=15, pady=5)
        self.pool_box.insert("1.0", "\n".join(self.config.get_custom_pool()))

        btn_row = ctk.CTkFrame(frame, fg_color="transparent")
        btn_row.pack(anchor="w", padx=15, pady=5)

        save_pool_btn = ctk.CTkButton(btn_row, text="SAVE CUSTOM POOL", font=FONT_MONO, fg_color=ACTIVE_BG, text_color=TEXT_WHITE, border_width=1, border_color=BORDER_COLOR, command=self._save_pool)
        save_pool_btn.pack(side="left", padx=(0, 10))

        test_msg_btn = ctk.CTkButton(btn_row, text="TEST SEND (1 FRIEND)", font=FONT_MONO, fg_color=ACTIVE_BG, text_color=TEXT_WHITE, border_width=1, border_color=BORDER_COLOR, command=self._trigger_test_first_friend)
        test_msg_btn.pack(side="left")

    def _build_console(self):
        console_frame = ctk.CTkFrame(self, fg_color=PANEL_BG, corner_radius=0, border_width=1, border_color=BORDER_COLOR)
        console_frame.pack(fill="x", padx=10, pady=(5, 10))

        top = ctk.CTkFrame(console_frame, fg_color="transparent")
        top.pack(fill="x", padx=10, pady=(5, 0))

        ctk.CTkLabel(top, text="ACTIVITY LOG", font=FONT_MONO, text_color=TEXT_MUTED).pack(side="left")
        clear_btn = ctk.CTkButton(top, text="CLEAR", font=FONT_MONO, width=60, height=20, fg_color=BG_DARK, text_color=TEXT_MUTED, border_width=1, border_color=BORDER_COLOR, command=self._clear_log)
        clear_btn.pack(side="right")

        self.log_box = ctk.CTkTextbox(console_frame, font=FONT_MONO, height=120, fg_color=BG_DARK, border_width=1, border_color=BORDER_COLOR, text_color=TEXT_WHITE)
        self.log_box.pack(fill="x", padx=10, pady=5)

    def post_to_main(self, action):
        """Thread-safe dispatch of UI actions to the main thread."""
        self._action_queue.put(action)

    def _poll_ui_queue(self):
        try:
            while not self._action_queue.empty():
                action = self._action_queue.get_nowait()
                try:
                    action()
                except Exception:
                    pass
        except Exception:
            pass
        try:
            if self.winfo_exists():
                self.after(50, self._poll_ui_queue)
        except Exception:
            pass

    def log(self, message: str):
        if threading.current_thread() is threading.main_thread():
            self._append_log(message)
        else:
            self._action_queue.put(lambda: self._append_log(message))

    def _append_log(self, message: str):
        try:
            if self.winfo_exists():
                self.log_box.insert("end", f"> {message}\n")
                self.log_box.see("end")
        except Exception:
            pass

        try:
            log_path = get_log_path()
            timestamp = datetime.now().strftime("%Y-%m-%d %H:%M:%S")
            with open(log_path, "a", encoding="utf-8") as f:
                f.write(f"[{timestamp}] {message}\n")
        except Exception:
            pass

    def _clear_log(self):
        try:
            if not self.winfo_exists():
                return
            self.log_box.delete("1.0", "end")
        except Exception:
            pass

    def _update_status_indicator(self):
        try:
            if not self.winfo_exists():
                return
            if getattr(self.engine, "is_session_expired", False):
                self.status_badge.configure(text="[SESSION EXPIRED • RE-LOGIN]", text_color="#FF5555")
                if hasattr(self, "login_btn") and self.login_btn.winfo_exists():
                    self.login_btn.configure(text="RE-CONNECT TIKTOK", command=self._trigger_login)
                return

            auth = self.engine.is_authenticated()
            if auth:
                self.status_badge.configure(text="[CONNECTED ● ACTIVE]", text_color="#FFFFFF")
                if hasattr(self, "login_btn") and self.login_btn.winfo_exists():
                    self.login_btn.configure(text="UNPAIR / LOGOUT", command=self._trigger_disconnect)
            else:
                self.status_badge.configure(text="[DISCONNECTED]", text_color="#888888")
                if hasattr(self, "login_btn") and self.login_btn.winfo_exists():
                    self.login_btn.configure(text="CONNECT TIKTOK", command=self._trigger_login)
        except Exception:
            pass

    def _trigger_disconnect(self):
        if self._is_busy:
            self.log("An operation is already in progress. Please wait.")
            return
        self.engine.disconnect()
        self._update_status_indicator()
        self.log("Account unpaired and disconnected. You can now connect a new account.")

    def _refresh_countdown(self):
        try:
            if not self.winfo_exists():
                return
            secs = int(self.scheduler.get_seconds_until_next_run())
            hours = secs // 3600
            mins = (secs % 3600) // 60
            s = secs % 60
            self.countdown_label.configure(text=f"Next: {hours:02d}:{mins:02d}:{s:02d}")

            # Periodically sync auth status badge (every 3 seconds)
            self._sync_ticker = getattr(self, "_sync_ticker", 0) + 1
            if self._sync_ticker >= 3:
                self._sync_ticker = 0
                self._update_status_indicator()

            # Detect midnight / sleep-wake day rollover
            today_str = datetime.now().strftime("%Y-%m-%d")
            if getattr(self, "_last_checked_day", None) != today_str:
                self._last_checked_day = today_str
                self._check_day_rollover()

            self.after(1000, self._refresh_countdown)
        except Exception:
            pass

    def _needs_streak_today(self) -> bool:
        targets = self.config.get_friend_targets()
        enabled = [info for info in targets.values() if info.get("enabled", False)]
        if not enabled:
            return False
        today = datetime.now().strftime("%Y-%m-%d")
        for info in enabled:
            last = info.get("last_sent") or ""
            if not last.startswith(today):
                return True
        return False

    def _check_day_rollover(self):
        try:
            if not self.config.get_auto_send_on_startup():
                return
            if not self.engine.is_authenticated():
                return
            if self._is_busy:
                self.after(5000, self._check_day_rollover)
                return
            if self._needs_streak_today():
                today_str = datetime.now().strftime("%Y-%m-%d")
                self.log(f"[Midnight Rollover] New calendar day detected ({today_str}). Auto-dispatching first streak of the day...")
                self.trigger_scheduled_run()
            else:
                self.log("[Midnight Rollover] All streaks already sent for today. Zero duplicates needed.")
        except Exception as e:
            self.log(f"[Midnight Rollover] Notice: {e}")

    def _check_startup_catchup(self):
        try:
            if not self.config.get_auto_send_on_startup():
                return
            if not self.engine.is_authenticated():
                return
            if self._is_busy:
                self.after(5000, self._check_startup_catchup)
                return
            if self._needs_streak_today():
                self.log("[Startup] Streaks have not been sent yet today. Auto-dispatching now...")
                self.trigger_scheduled_run()
            else:
                self.log("[Startup] All streaks already sent today. Zero duplicates needed.")
        except Exception as e:
            self.log(f"[Startup] Catchup notice: {e}")

    def _toggle_boot_launch(self):
        enabled = self.boot_launch_var.get()
        self.config.set_run_on_startup(enabled)
        ok = set_windows_startup(enabled)
        if enabled:
            if ok:
                self.log("[Startup] Windows boot auto-launch enabled (app will start with Windows).")
            else:
                self.log("[Startup] Saved preference, but could not update Windows Run registry.")
        else:
            self.log("[Startup] Windows boot auto-launch disabled.")

    def _toggle_auto_send_startup(self):
        enabled = self.startup_send_var.get()
        self.config.set_auto_send_on_startup(enabled)
        if enabled:
            self.log("[Startup] Auto-send on launch enabled (sends once daily if pending).")
            self._check_startup_catchup()
        else:
            self.log("[Startup] Auto-send on launch disabled (only scheduled or manual run will send).")

    def _toggle_sleep_after_dispatch(self):
        enabled = self.sleep_dispatch_var.get()
        self.config.set_sleep_after_dispatch(enabled)
        if enabled:
            self.log("[Power] Auto-sleep enabled (PC will enter sleep 30s after daily dispatch finishes).")
        else:
            self.log("[Power] Auto-sleep disabled.")

    def _trigger_delayed_sleep(self):
        if not self.config.get_sleep_after_dispatch():
            return
        from tiktok_bot.power import sleep_system
        self.log("[Power] Daily streak dispatch finished. Entering PC sleep in 30 seconds...")
        if self._pending_sleep_id is not None:
            try:
                self.after_cancel(self._pending_sleep_id)
            except Exception:
                pass

        def _do_sleep():
            if self.config.get_sleep_after_dispatch():
                self.log("[Power] Suspending PC to Sleep now...")
                sleep_system()

        self._pending_sleep_id = self.after(30000, _do_sleep)

    def _save_schedule(self):
        t = self.time_entry.get().strip()
        parts = t.split(":")
        if len(parts) != 2 or not (parts[0].isdigit() and parts[1].isdigit()) or not (0 <= int(parts[0]) <= 23 and 0 <= int(parts[1]) <= 59):
            self.log("Invalid time format. Please use 24h format (e.g. 23:00 or 08:30).")
            return
        formatted = f"{int(parts[0]):02d}:{int(parts[1]):02d}"
        self.config.set_schedule_time(formatted)
        self.log(f"Schedule updated to {formatted}")

    def _save_pool(self):
        text = self.pool_box.get("1.0", "end").strip()
        lines = [line.strip() for line in text.splitlines() if line.strip()]
        self.config.set_custom_pool(lines)
        self.log(f"Saved {len(lines)} custom message templates.")

    def _trigger_login(self):
        if self._is_busy:
            self.log("An operation is already in progress. Please wait.")
            return
        self._is_busy = True
        threading.Thread(target=self._run_login, daemon=True).start()

    def _run_login(self):
        try:
            self.log("Opening login window...")
            ok = self.engine.open_interactive_login(log_callback=self.log)
            self.post_to_main(self._update_status_indicator)
            if ok:
                self.post_to_main(self._check_startup_catchup)
        except Exception as e:
            self.log(f"Login error: {e}")
        finally:
            self._is_busy = False

    def _refresh_friends(self):
        if self._is_busy:
            self.log("An operation is already in progress. Please wait.")
            return
        self._is_busy = True
        threading.Thread(target=self._run_refresh_friends, daemon=True).start()

    def _run_refresh_friends(self):
        try:
            self.log("Fetching chat conversations from TikTok...")
            convs = self.engine.fetch_conversations()
            existing = self.config.get_friend_targets()
            new_targets = {}
            for c in convs:
                prev_enabled = existing.get(c["id"], {}).get("enabled", False)
                last_sent = existing.get(c["id"], {}).get("last_sent")
                new_targets[c["id"]] = {"name": c["name"], "enabled": prev_enabled, "last_sent": last_sent}
            self.config.set_all_friend_targets(new_targets)
            self.post_to_main(self._populate_friends_list)
            self.log(f"Loaded {len(convs)} direct message friends.")
        except Exception as e:
            self.log(f"Fetch error: {e}")
        finally:
            self._is_busy = False
            self.post_to_main(self._update_status_indicator)

    def trigger_scheduled_run(self):
        """Coordinate scheduled run avoiding collision with ongoing operations."""
        if self._is_busy:
            self.log("Scheduled run deferred - engine currently busy.")
            return
        self._is_busy = True
        threading.Thread(target=self._run_scheduled_streaks, daemon=True).start()

    def _run_scheduled_streaks(self):
        try:
            self.log("Starting scheduled streak dispatch...")
            self.engine.dispatch_streaks_to_targets(force=False, log_callback=self.log)
            self.post_to_main(self._populate_friends_list)
            self.log("Scheduled streak dispatch complete.")
        except Exception as e:
            self.log(f"Scheduled dispatch error: {e}")
        finally:
            self._is_busy = False
            self.post_to_main(self._update_status_indicator)
            self.post_to_main(self._trigger_delayed_sleep)

    def _trigger_send_selected(self):
        if self._is_busy:
            self.log("An operation is already in progress. Please wait.")
            return
        targets = self.config.get_friend_targets()
        enabled = [info for info in targets.values() if info.get("enabled", False)]
        if not enabled:
            self.log("No friends selected. Please check at least one friend in the list.")
            return
        self.log(f"Testing first-of-day send to {len(enabled)} selected friend(s)...")
        self._is_busy = True
        threading.Thread(target=self._run_streaks, args=(False,), daemon=True).start()

    def _trigger_test_startup_send(self):
        if self._is_busy:
            self.log("An operation is already in progress. Please wait.")
            return
        targets = self.config.get_friend_targets()
        enabled = [info for info in targets.values() if info.get("enabled", False)]
        if not enabled:
            self.log("No friends selected. Please select friends in the FRIENDS / TARGETS tab first.")
            return
        self.log("[First-of-Day Test] Evaluating auto-send for selected friends...")
        if self._needs_streak_today():
            self.log("[First-of-Day Test] Unsent streaks detected for today. Auto-dispatching now...")
            self.trigger_scheduled_run()
        else:
            self.log("[First-of-Day Test] [OK] All selected friends already received their streak today (zero duplicate policy active).")
            self.log("[First-of-Day Test] To force re-send to selected friends right now, click '⚡ RUN NOW (FORCE)' in the header.")

    def _trigger_run_now(self):
        if self._is_busy:
            self.log("An operation is already in progress. Please wait.")
            return
        self._is_busy = True
        threading.Thread(target=self._run_streaks, args=(True,), daemon=True).start()

    def _run_streaks(self, force: bool = False):
        try:
            mode_desc = "force re-send" if force else "daily check (skip if already sent today)"
            self.log(f"Starting streak dispatch ({mode_desc})...")
            self.engine.dispatch_streaks_to_targets(force=force, log_callback=self.log)
            self.post_to_main(self._populate_friends_list)
            self.log("Streak dispatch complete.")
        except Exception as e:
            self.log(f"Dispatch error: {e}")
        finally:
            self._is_busy = False
            self.post_to_main(self._update_status_indicator)

    def _trigger_test_first_friend(self):
        if self._is_busy:
            self.log("An operation is already in progress. Please wait.")
            return
        targets = self.config.get_friend_targets()
        enabled = [(uid, info.get("name", uid)) for uid, info in targets.items() if info.get("enabled", True)]
        if not enabled:
            enabled = [(uid, info.get("name", uid)) for uid, info in targets.items()]
        if not enabled:
            self.log("No friends found. Please click 'FETCH FROM TIKTOK INBOX' in Friends tab first.")
            return
        uid, name = enabled[0]
        self._trigger_test_friend(uid, name)

    def _trigger_test_friend(self, user_id: str, name: str):
        if self._is_busy:
            self.log("An operation is already in progress. Please wait.")
            return
        self._is_busy = True
        msg = self.config.get_next_message()
        threading.Thread(target=self._run_test_friend, args=(user_id, name, msg), daemon=True).start()

    def _run_test_friend(self, user_id: str, name: str, msg: str):
        try:
            self.log(f"Testing message send to {name}...")
            ok = self.engine.send_single_test_message(user_id=user_id, message=msg, name=name, log_callback=self.log)
            if ok:
                self.log(f"Test message sent successfully to {name}.")
                self.post_to_main(self._populate_friends_list)
            else:
                self.log(f"Failed to send test message to {name}.")
        except Exception as e:
            self.log(f"Test send error: {e}")
        finally:
            self._is_busy = False
            self.post_to_main(self._update_status_indicator)
