"""Monochrome Utilitarian UI Console for TikTok Streak Automator."""
import queue
import threading
import time
from datetime import datetime
from typing import Optional
import customtkinter as ctk
from tiktok_bot.theme import (
    BG_DARK, PANEL_BG, BORDER_COLOR, TEXT_WHITE, TEXT_MUTED, ACTIVE_BG,
    BUTTON_WHITE, BUTTON_WHITE_HOVER, FONT_MONO, FONT_HEADING, FONT_TITLE
)
from tiktok_bot.paths import get_log_path, get_asset_path
from tiktok_bot.config import ConfigManager
from tiktok_bot.engine import TikTokEngine
from tiktok_bot.scheduler import SchedulerEngine
from tiktok_bot.startup import is_windows_startup_enabled, set_windows_startup
from tiktok_bot.version import APP_VERSION
from tiktok_bot.updater import UpdateInfo, check_for_update, download_and_apply_windows_update

ctk.set_appearance_mode("dark")

DOT_GREEN_REST = "#16A34A"
DOT_GREEN_MID = "#4ADE80"
DOT_GREEN_PULSE = "#86EFAC"

DOT_RED_REST = "#DC2626"
DOT_RED_MID = "#F87171"
DOT_RED_PULSE = "#FCA5A5"

MAX_ROLLOVER_RETRIES = 5
ROLLOVER_RETRY_DELAY_MS = 60000
SCHEDULED_BUSY_RETRY_MS = 30000
WAKE_JUMP_THRESHOLD_SECS = 15.0
WAKE_NETWORK_SETTLE_MS = 5000
AUTO_REFRESH_ATTEMPT_COOLDOWN_SECS = 300.0
AUTO_REFRESH_OPTION_MAP = {"Off": 0, "6h": 6, "12h": 12, "24h": 24}
AUTO_REFRESH_HOURS_TO_LABEL = {v: k for k, v in AUTO_REFRESH_OPTION_MAP.items()}


class MonochromeApp(ctk.CTk):
    """Main utilitarian desktop console for configuring and monitoring TikTok streaks."""

    def __init__(self, config_manager: ConfigManager, engine: TikTokEngine, scheduler: SchedulerEngine):
        super().__init__()
        self.config = config_manager
        self.engine = engine
        self.scheduler = scheduler

        self.title("TIKTOK STREAK AUTOMATOR // UTILITY CONSOLE")
        self.geometry("860x680")
        self.minsize(820, 580)
        self.configure(fg_color=BG_DARK)
        self._apply_window_icon()

        self._filter_text = ""
        self._op_lock = threading.Lock()
        self._is_busy = False
        self._is_updating = False
        self._available_update: Optional[UpdateInfo] = None
        self._pending_sleep_id = None
        self._pending_rollover_retry_id = None
        self._pending_scheduled_retry_id = None
        self._pending_dot_pulse_id = None
        self._pending_update_check_id = None
        self._pending_countdown_id = None
        self._pending_startup_catchup_id = None
        self._pending_auto_refresh_id = None
        self._pending_queue_poll_id = None
        self._pending_copy_reset_id = None
        self._pending_wake_rollover_id = None
        self._pending_first_of_day_retry_id = None
        self._last_auto_refresh_attempt_ts = 0.0
        now = datetime.now()
        today_str = now.strftime("%Y-%m-%d")
        rollover_time = self._get_rollover_time_safe()
        persisted_done = None
        done_getter = getattr(self.config, "get_last_rollover_done_day", None)
        if callable(done_getter):
            raw_done = done_getter()
            if isinstance(raw_done, str) and raw_done.strip():
                persisted_done = raw_done.strip()
        if persisted_done == today_str:
            self._rollover_done_day = today_str
        else:
            self._rollover_done_day = self._compute_initial_rollover_done_day(now, rollover_time)
        self._rollover_retry_count = 0
        self._last_tick_ts = time.time()
        self._action_queue = queue.Queue()

        self._poll_ui_queue()
        self._build_header()
        self._build_update_banner()
        self._build_tabs()

        self._update_status_indicator()
        self._update_today_summary()
        self._refresh_countdown()
        self._pending_startup_catchup_id = self.after(3000, self._check_startup_catchup)
        self._pending_update_check_id = self.after(2500, self._trigger_update_check_silent)
        self._pending_auto_refresh_id = self.after(4500, self._maybe_auto_refresh_inbox)

    def _try_acquire_busy(self) -> bool:
        with self._op_lock:
            if self._is_busy or self._is_updating:
                return False
            self._is_busy = True
            return True

    def _release_busy(self) -> None:
        with self._op_lock:
            self._is_busy = False

    def _try_acquire_updating(self) -> bool:
        with self._op_lock:
            if self._is_updating or self._is_busy:
                return False
            self._is_updating = True
            return True

    def _release_updating(self) -> None:
        with self._op_lock:
            self._is_updating = False

    def _is_busy_or_updating(self) -> bool:
        with self._op_lock:
            return bool(self._is_busy or self._is_updating)

    @staticmethod
    def _compute_initial_rollover_done_day(now: datetime, rollover_time: str) -> Optional[str]:
        """Leave rollover pending if app launches before today's custom reset time."""
        return now.strftime("%Y-%m-%d") if now.strftime("%H:%M") >= rollover_time else None

    def _apply_window_icon(self) -> None:
        """Apply bundled TikTok Glitch Flame icon to window titlebar and Windows taskbar."""
        try:
            ico_path = get_asset_path("icon.ico")
            if ico_path.exists():
                self.iconbitmap(str(ico_path))
        except Exception:
            pass

    def _cancel_timer(self, attr_name: str) -> None:
        """Safely cancel a tracked Tkinter `after` timer attribute if active."""
        timer_id = getattr(self, attr_name, None)
        if timer_id is not None:
            try:
                self.after_cancel(timer_id)
            except Exception:
                pass
            setattr(self, attr_name, None)

    def destroy(self):
        """Cancel pending UI timers cleanly before tearing down window."""
        for attr in (
            "_pending_sleep_id",
            "_pending_rollover_retry_id",
            "_pending_scheduled_retry_id",
            "_pending_dot_pulse_id",
            "_pending_update_check_id",
            "_pending_countdown_id",
            "_pending_startup_catchup_id",
            "_pending_auto_refresh_id",
            "_pending_queue_poll_id",
            "_pending_copy_reset_id",
            "_pending_wake_rollover_id",
            "_pending_first_of_day_retry_id",
        ):
            self._cancel_timer(attr)
        super().destroy()

    @staticmethod
    def _parse_hhmm(raw: str) -> Optional[str]:
        """Validate 24-hour HH:MM input string and return zero-padded HH:MM or None."""
        parts = raw.strip().split(":")
        if len(parts) != 2 or not (parts[0].isdigit() and parts[1].isdigit()):
            return None
        hour, minute = int(parts[0]), int(parts[1])
        if not (0 <= hour <= 23 and 0 <= minute <= 59):
            return None
        return f"{hour:02d}:{minute:02d}"

    def _get_time_setting_safe(self, getter_name: str, default: str) -> str:
        getter = getattr(self.config, getter_name, None)
        raw = getter() if callable(getter) else default
        parsed = self._parse_hhmm(raw) if isinstance(raw, str) else None
        return parsed or default

    def _get_schedule_time_safe(self) -> str:
        return self._get_time_setting_safe("get_schedule_time", "23:00")

    def _get_rollover_time_safe(self) -> str:
        return self._get_time_setting_safe("get_rollover_time", "00:00")

    def _build_header(self):
        header_frame = ctk.CTkFrame(self, fg_color=PANEL_BG, corner_radius=0, border_width=1, border_color=BORDER_COLOR)
        header_frame.pack(fill="x", padx=10, pady=(10, 5))

        title = ctk.CTkLabel(header_frame, text="TIKTOK STREAK AUTOMATOR", font=FONT_TITLE, text_color=TEXT_WHITE)
        title.pack(side="left", padx=12, pady=10)

        status_pill = ctk.CTkFrame(header_frame, fg_color=BG_DARK, corner_radius=3, border_width=1, border_color=BORDER_COLOR)
        status_pill.pack(side="left", padx=6, pady=8)

        self.status_dot = ctk.CTkLabel(status_pill, text="●", font=("Segoe UI", 14, "bold"), text_color=TEXT_MUTED)
        self.status_dot.pack(side="left", padx=(8, 4), pady=2)

        self.status_badge = ctk.CTkLabel(status_pill, text="[CHECKING...]", font=FONT_MONO, text_color=TEXT_MUTED)
        self.status_badge.pack(side="left", padx=(0, 8), pady=2)

        self.countdown_label = ctk.CTkLabel(header_frame, text="Next: --:--:--", font=FONT_MONO, text_color=TEXT_WHITE)
        self.countdown_label.pack(side="right", padx=12)

        self.run_btn = ctk.CTkButton(
            header_frame, text="RUN NOW", font=FONT_HEADING, fg_color=BUTTON_WHITE, text_color=BG_DARK,
            hover_color=BUTTON_WHITE_HOVER, corner_radius=2, height=30, width=90, command=self._trigger_run_now
        )
        self.run_btn.pack(side="right", padx=6)

        self.login_btn = ctk.CTkButton(
            header_frame, text="LOGIN", font=FONT_HEADING, fg_color=ACTIVE_BG, text_color=TEXT_WHITE,
            hover_color="#383838", border_width=1, border_color=BORDER_COLOR, corner_radius=2, height=30, width=84,
            command=self._trigger_login
        )
        self.login_btn.pack(side="right", padx=4)

    def _build_update_banner(self):
        """Compact monochrome update banner shown below header only when a newer release exists."""
        self.update_banner = ctk.CTkFrame(
            self, fg_color="#132318", corner_radius=0, border_width=1, border_color=DOT_GREEN_REST
        )
        self.update_banner_label = ctk.CTkLabel(
            self.update_banner, text="", font=FONT_MONO, text_color=TEXT_WHITE
        )
        self.update_banner_label.pack(side="left", padx=12, pady=6)

        self.update_dismiss_btn = ctk.CTkButton(
            self.update_banner, text="✕", font=FONT_MONO, width=28, height=24,
            fg_color="transparent", text_color=TEXT_MUTED, hover_color=ACTIVE_BG,
            command=self._dismiss_update_banner
        )
        self.update_dismiss_btn.pack(side="right", padx=(4, 8), pady=5)

        self.update_apply_btn = ctk.CTkButton(
            self.update_banner, text="UPDATE NOW", font=FONT_MONO, width=110, height=24,
            fg_color=BUTTON_WHITE, text_color=BG_DARK, hover_color=BUTTON_WHITE_HOVER,
            corner_radius=2, command=self._trigger_apply_update
        )
        self.update_apply_btn.pack(side="right", padx=4, pady=5)
        self._update_banner_visible = False

    def _build_tabs(self):
        self.tabview = ctk.CTkTabview(
            self, fg_color=PANEL_BG, border_width=1, border_color=BORDER_COLOR,
            command=self._on_tab_changed
        )
        self.tabview.pack(fill="both", expand=True, padx=10, pady=(5, 10))

        self.tab_log = self.tabview.add("ACTIVITY LOG")
        self.tab_friends = self.tabview.add("FRIENDS / TARGETS")
        self.tab_schedule = self.tabview.add("SCHEDULE & CONFIG")
        self.tab_messages = self.tabview.add("MESSAGE TEMPLATES")

        self._build_log_tab()
        self._build_friends_tab()
        self._build_schedule_tab()
        self._build_messages_tab()

    def _build_log_tab(self):
        """Primary screen opened by default: Today's streak delivery summary + full-height Activity Log."""
        frame = self.tab_log

        summary_frame = ctk.CTkFrame(frame, fg_color=BG_DARK, border_width=1, border_color=BORDER_COLOR, corner_radius=0)
        summary_frame.pack(fill="x", padx=10, pady=(8, 6))

        self.today_summary_label = ctk.CTkLabel(
            summary_frame, text="TODAY: CHECKING...", font=FONT_HEADING, text_color=TEXT_WHITE
        )
        self.today_summary_label.pack(side="left", padx=12, pady=10)

        self.today_times_label = ctk.CTkLabel(
            summary_frame, text="Reset: 00:00  |  Daily: 23:00", font=FONT_MONO, text_color=TEXT_MUTED
        )
        self.today_times_label.pack(side="right", padx=12, pady=10)

        console_frame = ctk.CTkFrame(frame, fg_color=BG_DARK, corner_radius=0, border_width=1, border_color=BORDER_COLOR)
        console_frame.pack(fill="both", expand=True, padx=10, pady=(0, 10))

        top = ctk.CTkFrame(console_frame, fg_color="transparent")
        top.pack(fill="x", padx=10, pady=(8, 2))

        ctk.CTkLabel(top, text="LIVE ACTIVITY LOG", font=FONT_MONO, text_color=TEXT_MUTED).pack(side="left")
        clear_btn = ctk.CTkButton(
            top, text="CLEAR", font=FONT_MONO, width=60, height=22, fg_color=PANEL_BG,
            text_color=TEXT_MUTED, border_width=1, border_color=BORDER_COLOR, command=self._clear_log
        )
        clear_btn.pack(side="right")

        self.copy_log_btn = ctk.CTkButton(
            top, text="COPY", font=FONT_MONO, width=64, height=22, fg_color=PANEL_BG,
            text_color=TEXT_WHITE, border_width=1, border_color=BORDER_COLOR, command=self._copy_log
        )
        self.copy_log_btn.pack(side="right", padx=(0, 6))

        self.log_box = ctk.CTkTextbox(
            console_frame, font=FONT_MONO, fg_color=BG_DARK, border_width=0, text_color=TEXT_WHITE
        )
        self.log_box.pack(fill="both", expand=True, padx=8, pady=(0, 8))

    def _update_today_summary(self):
        """Refresh Today's streak delivery summary and configured schedule times in the Activity Log tab."""
        try:
            if not self.winfo_exists():
                return
            if hasattr(self, "today_times_label") and self.today_times_label.winfo_exists():
                self.today_times_label.configure(
                    text=f"Reset: {self._get_rollover_time_safe()}  |  Daily: {self._get_schedule_time_safe()}"
                )

            if not (hasattr(self, "today_summary_label") and self.today_summary_label.winfo_exists()):
                return

            targets = self.config.get_friend_targets()
            enabled = [info for info in targets.values() if info.get("enabled", False)]
            total = len(enabled)
            if total == 0:
                self.today_summary_label.configure(
                    text="TODAY: NO FRIENDS SELECTED (GO TO FRIENDS / TARGETS)",
                    text_color=TEXT_MUTED,
                )
                return

            today_str = datetime.now().strftime("%Y-%m-%d")
            sent = sum(1 for info in enabled if (info.get("last_sent") or "").startswith(today_str))
            pending = total - sent
            if pending == 0:
                self.today_summary_label.configure(
                    text=f"✓ TODAY: {sent}/{total} SENT  (0 PENDING)",
                    text_color=DOT_GREEN_MID,
                )
            else:
                self.today_summary_label.configure(
                    text=f"• TODAY: {sent}/{total} SENT  ({pending} PENDING)",
                    text_color=TEXT_WHITE,
                )
        except Exception:
            pass

    def _build_schedule_tab(self):
        frame = self.tab_schedule

        times_row = ctk.CTkFrame(frame, fg_color="transparent")
        times_row.pack(fill="x", padx=15, pady=(12, 5))

        col_rollover = ctk.CTkFrame(times_row, fg_color="transparent")
        col_rollover.pack(side="left", padx=(0, 25))
        ctk.CTkLabel(col_rollover, text="FIRST-OF-DAY RESET TIME (24h, default 00:00)", font=FONT_HEADING, text_color=TEXT_WHITE).pack(anchor="w", pady=(0, 3))
        self.rollover_entry = ctk.CTkEntry(col_rollover, font=FONT_MONO, width=140, fg_color=BG_DARK, border_color=BORDER_COLOR)
        self.rollover_entry.insert(0, self._get_rollover_time_safe())
        self.rollover_entry.pack(anchor="w")

        col_daily = ctk.CTkFrame(times_row, fg_color="transparent")
        col_daily.pack(side="left")
        ctk.CTkLabel(col_daily, text="DAILY BACKUP RUN TIME (24h, default 23:00)", font=FONT_HEADING, text_color=TEXT_WHITE).pack(anchor="w", pady=(0, 3))
        self.time_entry = ctk.CTkEntry(col_daily, font=FONT_MONO, width=140, fg_color=BG_DARK, border_color=BORDER_COLOR)
        self.time_entry.insert(0, self._get_schedule_time_safe() or "23:00")
        self.time_entry.pack(anchor="w")

        save_btn = ctk.CTkButton(frame, text="SAVE SCHEDULE", font=FONT_MONO, fg_color=ACTIVE_BG, text_color=TEXT_WHITE, border_width=1, border_color=BORDER_COLOR, command=self._save_schedule)
        save_btn.pack(anchor="w", padx=15, pady=(8, 5))

        switches_frame = ctk.CTkFrame(frame, fg_color=BG_DARK, border_width=1, border_color=BORDER_COLOR)
        switches_frame.pack(fill="x", padx=15, pady=(8, 5))

        ctk.CTkLabel(switches_frame, text="[LAUNCH & BOOT TOGGLES]", font=FONT_HEADING, text_color=TEXT_WHITE).pack(anchor="w", padx=12, pady=(10, 4))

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

        auto_send_val = bool(self.config.get_auto_send_on_startup())
        self.startup_send_var = ctk.BooleanVar(value=auto_send_val)
        self.send_switch = ctk.CTkSwitch(
            switches_frame,
            text="AUTO-SEND FIRST OF THE DAY (ON LAUNCH & RESET TIME)",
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

        refresh_row = ctk.CTkFrame(switches_frame, fg_color="transparent")
        refresh_row.pack(fill="x", padx=12, pady=(4, 6))
        ctk.CTkLabel(
            refresh_row, text="AUTO-REFRESH FRIENDS ON OPEN:", font=FONT_MONO, text_color=TEXT_WHITE
        ).pack(side="left", padx=(0, 10))
        init_hours = self._get_auto_refresh_hours_safe()
        self.auto_refresh_var = ctk.StringVar(value=AUTO_REFRESH_HOURS_TO_LABEL.get(init_hours, "12h"))
        self.auto_refresh_menu = ctk.CTkSegmentedButton(
            refresh_row,
            values=list(AUTO_REFRESH_OPTION_MAP.keys()),
            variable=self.auto_refresh_var,
            font=FONT_MONO,
            fg_color=PANEL_BG,
            selected_color="#4A4A4A",
            selected_hover_color="#5A5A5A",
            unselected_color=BG_DARK,
            text_color=TEXT_WHITE,
            command=self._on_auto_refresh_changed
        )
        self.auto_refresh_menu.pack(side="left")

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
        info_box.pack(fill="x", padx=15, pady=10)

        ctk.CTkLabel(info_box, text="[AUTO-CONFIG DEFAULTS]", font=FONT_HEADING, text_color=TEXT_WHITE).pack(anchor="w", padx=10, pady=(8, 4))
        ctk.CTkLabel(info_box, text="• First-of-Day Reset defaults to 00:00 (midnight) and retries automatically on wake/network delays.", font=FONT_MONO, text_color=TEXT_MUTED).pack(anchor="w", padx=10, pady=2)
        ctk.CTkLabel(info_box, text="• Daily Backup Run defaults to 23:00 (11:00 PM) if any pending streaks remain.", font=FONT_MONO, text_color=TEXT_MUTED).pack(anchor="w", padx=10, pady=2)
        ctk.CTkLabel(info_box, text="• Strict date check prevents duplicate messages across restarts, rollovers, or re-logins.", font=FONT_MONO, text_color=TEXT_MUTED).pack(anchor="w", padx=10, pady=(2, 8))

        version_row = ctk.CTkFrame(frame, fg_color=BG_DARK, border_width=1, border_color=BORDER_COLOR)
        version_row.pack(fill="x", padx=15, pady=(0, 10))
        ctk.CTkLabel(
            version_row, text=f"VERSION: v{APP_VERSION}", font=FONT_MONO, text_color=TEXT_MUTED
        ).pack(side="left", padx=12, pady=8)
        self.check_update_btn = ctk.CTkButton(
            version_row, text="CHECK UPDATES", font=FONT_MONO, width=130, height=26,
            fg_color=ACTIVE_BG, text_color=TEXT_WHITE, border_width=1, border_color=BORDER_COLOR,
            command=self._trigger_update_check_manual
        )
        self.check_update_btn.pack(side="right", padx=10, pady=6)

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
            top_bar, text="⚡ TEST FIRST-OF-DAY", font=FONT_MONO, width=150,
            fg_color=ACTIVE_BG, text_color=TEXT_WHITE, border_width=1, border_color=BORDER_COLOR,
            command=self._trigger_send_selected
        )
        send_selected_btn.pack(side="left", padx=4)

        self.group_test_btn = ctk.CTkButton(
            top_bar, text="GROUP TEST (SELECTED)", font=FONT_MONO, width=165,
            fg_color=BUTTON_WHITE, text_color=BG_DARK, hover_color=BUTTON_WHITE_HOVER,
            command=self._trigger_group_test_selected
        )
        self.group_test_btn.pack(side="left", padx=4)

        self.search_entry = ctk.CTkEntry(top_bar, placeholder_text="Filter friends...", font=FONT_MONO, width=140, fg_color=BG_DARK, border_color=BORDER_COLOR)
        self.search_entry.pack(side="right")
        self.search_entry.bind("<KeyRelease>", self._on_filter_changed)

        self.sync_status_label = ctk.CTkLabel(
            frame, text=self._format_last_sync_label(), font=FONT_MONO, text_color=TEXT_MUTED
        )
        self.sync_status_label.pack(anchor="w", padx=12, pady=(0, 2))

        self.friends_scroll = ctk.CTkScrollableFrame(frame, fg_color=BG_DARK, border_width=1, border_color=BORDER_COLOR)
        self.friends_scroll.pack(fill="both", expand=True, padx=10, pady=5)
        self._populate_friends_list()

    def _on_filter_changed(self, event=None):
        self._filter_text = self.search_entry.get().strip().lower()
        self._populate_friends_list()

    def _on_friend_toggled(self, uid: str, name: str, enabled: bool):
        self.config.set_friend_target(uid, name, enabled)
        self._update_today_summary()

    def _bulk_toggle_friends(self, enabled: bool):
        bulk_fn = getattr(self.config, "set_all_friends_enabled", None)
        if callable(bulk_fn):
            bulk_fn(enabled)
        else:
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
            self._update_today_summary()
            return

        for uid, info in targets.items():
            name = info.get("name", uid)
            if self._filter_text and self._filter_text not in name.lower():
                continue

            row = ctk.CTkFrame(self.friends_scroll, fg_color=PANEL_BG, border_width=1, border_color=BORDER_COLOR)
            row.pack(fill="x", pady=2, padx=5)

            var = ctk.BooleanVar(value=info.get("enabled", False))
            cb = ctk.CTkCheckBox(row, text=name, variable=var, font=FONT_MONO, text_color=TEXT_WHITE,
                                command=lambda u=uid, n=name, v=var: self._on_friend_toggled(u, n, v.get()))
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

        self._update_today_summary()
        self._update_sync_status_label()

    def _get_auto_refresh_hours_safe(self) -> int:
        getter = getattr(self.config, "get_inbox_auto_refresh_hours", None)
        val = getter() if callable(getter) else 12
        return val if isinstance(val, int) and val in AUTO_REFRESH_HOURS_TO_LABEL else 12

    def _format_last_sync_label(self) -> str:
        hours = self._get_auto_refresh_hours_safe()
        auto_str = "Auto off" if hours == 0 else f"Auto {hours}h"
        getter = getattr(self.config, "get_last_inbox_sync", None)
        raw = getter() if callable(getter) else None
        if not isinstance(raw, str) or not raw.strip():
            return f"Inbox: Never synced  |  {auto_str}"
        try:
            dt = datetime.fromisoformat(raw.strip())
            now = datetime.now()
            mins = int((now - dt).total_seconds() // 60)
            if 0 <= mins <= 1:
                when = "Synced just now"
            elif 2 <= mins <= 59:
                when = f"Synced {mins}m ago"
            elif dt.date() == now.date():
                when = f"Synced {dt.strftime('%H:%M')}"
            else:
                when = f"Synced {dt.strftime('%m-%d %H:%M')}"
        except Exception:
            when = "Never synced"
        return f"Inbox: {when}  |  {auto_str}"

    def _update_sync_status_label(self):
        try:
            if hasattr(self, "sync_status_label") and self.sync_status_label.winfo_exists():
                self.sync_status_label.configure(text=self._format_last_sync_label())
        except Exception:
            pass

    def _on_auto_refresh_changed(self, value: str):
        hours = AUTO_REFRESH_OPTION_MAP.get(value, 12)
        setter = getattr(self.config, "set_inbox_auto_refresh_hours", None)
        if callable(setter):
            setter(hours)
        self._update_sync_status_label()
        desc = "disabled" if hours == 0 else f"every {hours}h on open"
        self.log(f"[Inbox] Auto-refresh {desc}.")

    def _on_tab_changed(self):
        try:
            if self.tabview.get() == "FRIENDS / TARGETS":
                self._update_sync_status_label()
                self._maybe_auto_refresh_inbox()
        except Exception:
            pass

    def _maybe_auto_refresh_inbox(self):
        self._pending_auto_refresh_id = None
        if self._is_busy_or_updating() or not self.engine.is_authenticated():
            return
        due_fn = getattr(self.config, "is_inbox_sync_due", None)
        due = due_fn() if callable(due_fn) else False
        if not isinstance(due, bool) or not due:
            return
        now_ts = time.time()
        if now_ts - getattr(self, "_last_auto_refresh_attempt_ts", 0.0) < AUTO_REFRESH_ATTEMPT_COOLDOWN_SECS:
            return
        self._last_auto_refresh_attempt_ts = now_ts
        hours = self._get_auto_refresh_hours_safe()
        self.log(f"[Inbox] Auto-refreshing friends list (cooldown {hours}h reached)...")
        self._refresh_friends()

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

    def post_to_main(self, action):
        """Thread-safe dispatch of UI actions to the main thread."""
        self._action_queue.put(action)

    def _poll_ui_queue(self):
        self._pending_queue_poll_id = None
        try:
            while not self._action_queue.empty():
                action = self._action_queue.get_nowait()
                try:
                    action()
                except Exception:
                    pass
        except Exception:
            pass
        finally:
            try:
                if self.winfo_exists():
                    self._pending_queue_poll_id = self.after(50, self._poll_ui_queue)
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

    def _copy_log(self):
        try:
            if not self.winfo_exists():
                return
            text = self.log_box.get("1.0", "end").strip()
            if not text:
                return
            self.clipboard_clear()
            self.clipboard_append(text)
            if hasattr(self, "copy_log_btn") and self.copy_log_btn.winfo_exists():
                self.copy_log_btn.configure(text="COPIED!")
                self._cancel_timer("_pending_copy_reset_id")

                def _reset_copy_label():
                    self._pending_copy_reset_id = None
                    try:
                        if hasattr(self, "copy_log_btn") and self.copy_log_btn.winfo_exists():
                            self.copy_log_btn.configure(text="COPY")
                    except Exception:
                        pass

                self._pending_copy_reset_id = self.after(1500, _reset_copy_label)
        except Exception:
            pass

    def _pulse_status_dot(self, pulse_color: str, mid_color: str, rest_color: str):
        """Subtle 2-step brightness lift synced to periodic check without distracting blink."""
        if not hasattr(self, "status_dot") or not self.status_dot.winfo_exists():
            return
        self._cancel_timer("_pending_dot_pulse_id")

        self.status_dot.configure(text_color=pulse_color)

        def _to_rest():
            self._pending_dot_pulse_id = None
            try:
                if hasattr(self, "status_dot") and self.status_dot.winfo_exists():
                    self.status_dot.configure(text_color=rest_color)
            except Exception:
                pass

        def _to_mid():
            try:
                if hasattr(self, "status_dot") and self.status_dot.winfo_exists():
                    self.status_dot.configure(text_color=mid_color)
                    self._pending_dot_pulse_id = self.after(180, _to_rest)
            except Exception:
                pass

        self._pending_dot_pulse_id = self.after(180, _to_mid)

    def _update_status_indicator(self, pulse: bool = False):
        """Sync header dot color, badge text, and login/logout button label with auth state."""
        try:
            if not self.winfo_exists():
                return

            self._cancel_timer("_pending_dot_pulse_id")

            if getattr(self.engine, "is_session_expired", False):
                badge_text, badge_color = "[SESSION EXPIRED]", "#FF5555"
                btn_text, btn_cmd = "RE-LOGIN", self._trigger_login
                rest_c, mid_c, pulse_c = DOT_RED_REST, DOT_RED_MID, DOT_RED_PULSE
            elif self.engine.is_authenticated():
                badge_text, badge_color = "[CONNECTED]", TEXT_WHITE
                btn_text, btn_cmd = "LOGOUT", self._trigger_disconnect
                rest_c, mid_c, pulse_c = DOT_GREEN_REST, DOT_GREEN_MID, DOT_GREEN_PULSE
            else:
                badge_text, badge_color = "[DISCONNECTED]", TEXT_MUTED
                btn_text, btn_cmd = "LOGIN", self._trigger_login
                rest_c, mid_c, pulse_c = DOT_RED_REST, DOT_RED_MID, DOT_RED_PULSE

            self.status_badge.configure(text=badge_text, text_color=badge_color)
            if hasattr(self, "login_btn") and self.login_btn.winfo_exists():
                self.login_btn.configure(text=btn_text, command=btn_cmd)

            if pulse:
                self._pulse_status_dot(pulse_c, mid_c, rest_c)
            elif hasattr(self, "status_dot") and self.status_dot.winfo_exists():
                self.status_dot.configure(text_color=rest_c)
        except Exception:
            pass

    def _trigger_disconnect(self):
        if self._is_busy_or_updating():
            self.log("An operation is already in progress. Please wait.")
            return
        self._cancel_timer("_pending_rollover_retry_id")
        self._cancel_timer("_pending_scheduled_retry_id")
        self._cancel_timer("_pending_first_of_day_retry_id")
        self._cancel_timer("_pending_sleep_id")
        self._rollover_retry_count = 0
        self.engine.disconnect()
        self._update_status_indicator()
        self.log("Account logged out and disconnected. You can log in again anytime.")

    def _evaluate_day_rollover(self, wake_jumped: bool = False):
        """Evaluate whether configured rollover_time has passed on a new calendar day."""
        now = datetime.now()
        today_str = now.strftime("%Y-%m-%d")
        now_hhmm = now.strftime("%H:%M")
        rollover_time = self._get_rollover_time_safe()

        if getattr(self, "_rollover_done_day", None) != today_str and now_hhmm >= rollover_time:
            self._rollover_done_day = today_str
            done_setter = getattr(self.config, "set_last_rollover_done_day", None)
            if callable(done_setter):
                try:
                    done_setter(today_str)
                except Exception:
                    pass
            self._rollover_retry_count = 0
            if wake_jumped:
                self.log("[Wake Detected] Resumed past reset time. Waiting 5s for network before catchup...")
                self._cancel_timer("_pending_wake_rollover_id")
                self._pending_wake_rollover_id = self.after(WAKE_NETWORK_SETTLE_MS, self._check_day_rollover)
            else:
                self._check_day_rollover()

    def _refresh_countdown(self):
        try:
            if not self.winfo_exists():
                return

            now_ts = time.time()
            elapsed = now_ts - getattr(self, "_last_tick_ts", now_ts)
            self._last_tick_ts = now_ts

            secs = int(self.scheduler.get_seconds_until_next_run())
            hours = secs // 3600
            mins = (secs % 3600) // 60
            s = secs % 60
            self.countdown_label.configure(text=f"Next: {hours:02d}:{mins:02d}:{s:02d}")

            # Periodically sync auth status badge (every 3 seconds) with subtle dot pulse
            self._sync_ticker = getattr(self, "_sync_ticker", 0) + 1
            if self._sync_ticker >= 3:
                self._sync_ticker = 0
                self._update_status_indicator(pulse=True)

            self._evaluate_day_rollover(wake_jumped=(elapsed > WAKE_JUMP_THRESHOLD_SECS))
        except Exception:
            pass
        finally:
            try:
                if self.winfo_exists():
                    self._pending_countdown_id = self.after(1000, self._refresh_countdown)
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

    def _run_first_of_day_check(self, source_label: str, retry_fn):
        """Shared guard logic for startup catchup and midnight rollover dispatch."""
        try:
            if not self.config.get_auto_send_on_startup():
                return
            if not self.engine.is_authenticated():
                return
            if self._is_busy_or_updating():
                self._cancel_timer("_pending_first_of_day_retry_id")
                self._pending_first_of_day_retry_id = self.after(5000, retry_fn)
                return
            if self._needs_streak_today():
                today_str = datetime.now().strftime("%Y-%m-%d")
                prefix = f"New calendar day detected ({today_str}). Auto-dispatching first streak of the day..." if source_label == "Midnight Rollover" else "Streaks have not been sent yet today. Auto-dispatching now..."
                self.log(f"[{source_label}] {prefix}")
                self.trigger_scheduled_run(allow_sleep=False)
            else:
                self.log(f"[{source_label}] All streaks already sent for today. Zero duplicates needed.")
        except Exception as e:
            self.log(f"[{source_label}] Notice: {e}")

    def _check_day_rollover(self):
        self._pending_wake_rollover_id = None
        self._pending_first_of_day_retry_id = None
        self._run_first_of_day_check("Midnight Rollover", self._check_day_rollover)

    def _check_startup_catchup(self):
        self._pending_startup_catchup_id = None
        self._pending_first_of_day_retry_id = None
        if datetime.now().strftime("%H:%M") < self._get_rollover_time_safe():
            return
        self._run_first_of_day_check("Startup", self._check_startup_catchup)

    def _schedule_pending_retry(self):
        self._cancel_timer("_pending_rollover_retry_id")
        self._pending_rollover_retry_id = self.after(ROLLOVER_RETRY_DELAY_MS, self._retry_pending_dispatch)

    def _retry_pending_dispatch(self):
        self._pending_rollover_retry_id = None
        if not self.config.get_auto_send_on_startup() or not self.engine.is_authenticated():
            return
        if self._is_busy_or_updating():
            self._pending_rollover_retry_id = self.after(5000, self._retry_pending_dispatch)
            return
        if self._needs_streak_today():
            self.log("[Auto-Retry] Re-attempting pending streak dispatch...")
            self.trigger_scheduled_run(allow_sleep=False)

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
            self.log("[Startup] Auto-send first of the day enabled (runs on launch & reset time).")
            self._check_startup_catchup()
        else:
            self._cancel_timer("_pending_rollover_retry_id")
            self._rollover_retry_count = 0
            self.log("[Startup] Auto-send first of the day disabled (only scheduled or manual run will send).")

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
        self._cancel_timer("_pending_sleep_id")

        def _do_sleep():
            if self.config.get_sleep_after_dispatch():
                self.log("[Power] Suspending PC to Sleep now...")
                sleep_system()

        self._pending_sleep_id = self.after(30000, _do_sleep)

    def _save_schedule(self):
        daily_fmt = self._parse_hhmm(self.time_entry.get())
        rollover_fmt = self._parse_hhmm(self.rollover_entry.get()) if hasattr(self, "rollover_entry") else self._get_rollover_time_safe()

        if daily_fmt is None or rollover_fmt is None:
            self.log("Invalid time format. Please use 24h format (e.g. 00:00, 08:30, or 23:00).")
            return

        old_rollover = self._get_rollover_time_safe()
        self.config.set_schedule_time(daily_fmt)
        if hasattr(self.config, "set_rollover_time"):
            self.config.set_rollover_time(rollover_fmt)

        if rollover_fmt != old_rollover and datetime.now().strftime("%H:%M") < rollover_fmt:
            self._rollover_done_day = None
            done_setter = getattr(self.config, "set_last_rollover_done_day", None)
            if callable(done_setter):
                try:
                    done_setter(None)
                except Exception:
                    pass
            self._rollover_retry_count = 0

        self._update_today_summary()
        self.log(f"Schedule saved — First-of-day reset: {rollover_fmt}, Backup daily run: {daily_fmt}")

    def _save_pool(self):
        text = self.pool_box.get("1.0", "end").strip()
        lines = [line.strip() for line in text.splitlines() if line.strip()]
        self.config.set_custom_pool(lines)
        self.log(f"Saved {len(lines)} custom message templates.")

    def _trigger_login(self):
        if not self._try_acquire_busy():
            self.log("An operation is already in progress. Please wait.")
            return
        threading.Thread(target=self._run_login, daemon=True).start()

    def _run_login(self):
        ok = False
        try:
            self.log("Opening login window...")
            ok = self.engine.open_interactive_login(log_callback=self.log)
            self.post_to_main(self._update_status_indicator)
        except Exception as e:
            self.log(f"Login error: {e}")
        finally:
            self._release_busy()
        if ok:
            self.post_to_main(self._refresh_friends)
            self.post_to_main(self._check_startup_catchup)

    def _refresh_friends(self):
        if not self._try_acquire_busy():
            self.log("An operation is already in progress. Please wait.")
            return
        self._last_auto_refresh_attempt_ts = time.time()
        threading.Thread(target=self._run_refresh_friends, daemon=True).start()

    def _run_refresh_friends(self):
        try:
            self.log("Fetching chat conversations from TikTok...")
            convs = self.engine.fetch_conversations()
            if not convs:
                if getattr(self.engine, "is_session_expired", False):
                    self.log("✗ Fetch aborted: TikTok session expired. Click 'RE-LOGIN' to restore access.")
                else:
                    self.log("No conversations returned from inbox; existing friend selections preserved.")
                return

            merger = getattr(self.config, "merge_fetched_conversations", None)
            if callable(merger):
                merger(convs, record_sync=True)
            else:
                existing = self.config.get_friend_targets()
                new_targets = {}
                for c in convs:
                    prev_enabled = existing.get(c["id"], {}).get("enabled", False)
                    last_sent = existing.get(c["id"], {}).get("last_sent")
                    new_targets[c["id"]] = {"name": c["name"], "enabled": prev_enabled, "last_sent": last_sent}

                for uid, info in existing.items():
                    if uid not in new_targets and info.get("enabled", False):
                        new_targets[uid] = info

                self.config.set_all_friend_targets(new_targets)
                rec = getattr(self.config, "record_inbox_synced", None)
                if callable(rec):
                    rec()
            self.post_to_main(self._populate_friends_list)
            self.log(f"Loaded {len(convs)} direct message friends.")
        except Exception as e:
            self.log(f"Fetch error: {e}")
        finally:
            self._release_busy()
            self.post_to_main(self._update_status_indicator)

    def _retry_deferred_scheduled_run(self, allow_sleep: bool = False):
        self._pending_scheduled_retry_id = None
        self.trigger_scheduled_run(allow_sleep=allow_sleep)

    def trigger_scheduled_run(self, allow_sleep: bool = False):
        """Coordinate scheduled run avoiding collision with ongoing operations."""
        if not self._try_acquire_busy():
            self.log("Scheduled run deferred - engine currently busy. Retrying in 30s...")

            def _schedule_retry():
                self._cancel_timer("_pending_scheduled_retry_id")
                self._pending_scheduled_retry_id = self.after(
                    SCHEDULED_BUSY_RETRY_MS,
                    lambda: self._retry_deferred_scheduled_run(allow_sleep=allow_sleep),
                )

            if threading.current_thread() is threading.main_thread():
                _schedule_retry()
            else:
                self.post_to_main(_schedule_retry)
            return

        self._cancel_timer("_pending_scheduled_retry_id")
        threading.Thread(
            target=self._run_scheduled_streaks,
            kwargs={"allow_sleep": allow_sleep},
            daemon=True,
        ).start()

    def _run_scheduled_streaks(self, allow_sleep: bool = False):
        retry_scheduled = False
        dispatch_succeeded = False
        try:
            self.log("Starting scheduled streak dispatch...")
            results = self.engine.dispatch_streaks_to_targets(force=False, log_callback=self.log)
            self.post_to_main(self._populate_friends_list)
            self.log("Scheduled streak dispatch complete.")
            all_sent_ok = (not isinstance(results, dict)) or all(bool(v) for v in results.values())
            dispatch_succeeded = (
                not getattr(self.engine, "is_session_expired", False)
                and all_sent_ok
                and not self._needs_streak_today()
            )
        except Exception as e:
            self.log(f"Scheduled dispatch error: {e}")
        finally:
            self._release_busy()
            self.post_to_main(self._update_status_indicator)
            self.post_to_main(self._update_today_summary)

            should_retry = (
                self.config.get_auto_send_on_startup()
                and not getattr(self.engine, "is_session_expired", False)
                and self._needs_streak_today()
                and getattr(self, "_rollover_retry_count", 0) < MAX_ROLLOVER_RETRIES
            )
            if should_retry:
                self._rollover_retry_count = getattr(self, "_rollover_retry_count", 0) + 1
                self.log(
                    f"[Auto-Retry] Pending streaks remain (likely network/wake delay). "
                    f"Retrying in 60s ({self._rollover_retry_count}/{MAX_ROLLOVER_RETRIES})..."
                )
                self.post_to_main(self._schedule_pending_retry)
                retry_scheduled = True
            else:
                self._rollover_retry_count = 0

            if allow_sleep and dispatch_succeeded and not retry_scheduled:
                self.post_to_main(self._trigger_delayed_sleep)

    def _trigger_send_selected(self):
        targets = self.config.get_friend_targets()
        enabled = [info for info in targets.values() if info.get("enabled", False)]
        if not enabled:
            self.log("No friends selected. Please check at least one friend in the list.")
            return
        if not self._try_acquire_busy():
            self.log("An operation is already in progress. Please wait.")
            return
        self.log(f"Testing first-of-day send to {len(enabled)} selected friend(s)...")
        threading.Thread(target=self._run_streaks, args=(False,), daemon=True).start()

    def _trigger_test_startup_send(self):
        if self._is_busy_or_updating():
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
            self.trigger_scheduled_run(allow_sleep=False)
        else:
            self.log("[First-of-Day Test] [OK] All selected friends already received their streak today (zero duplicate policy active).")
            self.log("[First-of-Day Test] To force re-send to selected friends right now, click 'RUN NOW' in the header.")

    def _trigger_run_now(self):
        if not self._try_acquire_busy():
            self.log("An operation is already in progress. Please wait.")
            return
        threading.Thread(target=self._run_streaks, args=(True,), daemon=True).start()

    def _trigger_group_test_selected(self):
        targets = self.config.get_friend_targets()
        selected_count = sum(1 for info in targets.values() if info.get("enabled", False))
        if selected_count == 0:
            self.log("[GROUP TEST] Select at least one friend in FRIENDS / TARGETS first.")
            return
        if not self._try_acquire_busy():
            self.log("An operation is already in progress. Please wait.")
            return
        self.log(f"[GROUP TEST] Sending test streak to {selected_count} selected friend(s)...")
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
            self._release_busy()
            self.post_to_main(self._update_status_indicator)
            self.post_to_main(self._update_today_summary)

    def _trigger_test_first_friend(self):
        if self._is_busy_or_updating():
            self.log("An operation is already in progress. Please wait.")
            return
        targets = self.config.get_friend_targets()
        enabled = [(uid, info.get("name", uid)) for uid, info in targets.items() if info.get("enabled", False)]
        if not enabled:
            enabled = [(uid, info.get("name", uid)) for uid, info in targets.items()]
        if not enabled:
            self.log("No friends found. Please click 'FETCH FROM TIKTOK INBOX' in Friends tab first.")
            return
        uid, name = enabled[0]
        self._trigger_test_friend(uid, name)

    def _trigger_test_friend(self, user_id: str, name: str):
        if not self._try_acquire_busy():
            self.log("An operation is already in progress. Please wait.")
            return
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
            self._release_busy()
            self.post_to_main(self._update_status_indicator)
            self.post_to_main(self._update_today_summary)

    def _trigger_update_check_silent(self):
        self._pending_update_check_id = None
        if self._is_updating:
            return
        threading.Thread(target=self._run_update_check, args=(False,), daemon=True).start()

    def _trigger_update_check_manual(self):
        if self._is_updating:
            self.log("Update download is already in progress.")
            return
        self.log(f"Checking GitHub Releases for updates (current v{APP_VERSION})...")
        threading.Thread(target=self._run_update_check, args=(True,), daemon=True).start()

    def _run_update_check(self, manual: bool = False):
        info = check_for_update(current_version=APP_VERSION)
        if info is not None:
            self.post_to_main(lambda i=info: self._show_update_banner(i))
            self.log(f"Update available: v{info.version} (current v{APP_VERSION}). Click 'UPDATE NOW' in the top banner.")
        elif manual:
            self.log(f"You are on the latest version (v{APP_VERSION}) or GitHub Releases is unreachable.")

    def _show_update_banner(self, info: UpdateInfo):
        try:
            if not self.winfo_exists() or self._is_updating:
                return
            self._available_update = info
            self.update_banner_label.configure(
                text=f"UPDATE AVAILABLE: v{info.version}  (current v{APP_VERSION})"
            )
            self.update_apply_btn.configure(text="UPDATE NOW", state="normal")
            if not self._update_banner_visible:
                self.update_banner.pack(fill="x", padx=10, pady=(0, 5), before=self.tabview)
                self._update_banner_visible = True
        except Exception:
            pass

    def _dismiss_update_banner(self):
        if self._is_updating:
            return
        try:
            if self._update_banner_visible:
                self.update_banner.pack_forget()
                self._update_banner_visible = False
        except Exception:
            pass

    def _trigger_apply_update(self):
        if self._available_update is None:
            return
        with self._op_lock:
            if self._is_updating:
                return
            if self._is_busy:
                busy = True
            else:
                self._is_updating = True
                busy = False
        if busy:
            self.log("An operation is currently running. Please wait for it to finish before updating.")
            return
        info = self._available_update
        try:
            self.update_apply_btn.configure(text="DOWNLOADING...", state="disabled")
        except Exception:
            pass
        threading.Thread(target=self._run_apply_update, args=(info,), daemon=True).start()

    def _run_apply_update(self, info: UpdateInfo):
        try:
            self.log(f"Downloading update v{info.version}...")

            def on_progress(pct: int):
                self.post_to_main(
                    lambda p=pct: self.update_apply_btn.configure(text=f"DOWNLOADING {p}%")
                    if self.winfo_exists() else None
                )

            status = download_and_apply_windows_update(info, progress_cb=on_progress)
            if status == "opened_browser":
                self.log(f"Opened release v{info.version} in browser (source install).")
                self.post_to_main(lambda: self.update_apply_btn.configure(text="UPDATE NOW", state="normal"))
            elif status == "restarting":
                self.log(f"Update v{info.version} ready — restarting app to apply...")
                self.post_to_main(self._finish_restart_for_update)
        except Exception as e:
            self.log(f"Update failed: {e}")
            self.post_to_main(lambda: self.update_apply_btn.configure(text="RETRY UPDATE", state="normal"))
        finally:
            self._release_updating()

    def _finish_restart_for_update(self):
        """Exit Tk mainloop cleanly so main.py's finally block tears down tray & lock socket."""
        try:
            self.scheduler.stop()
        except Exception:
            pass
        try:
            self.quit()
        except Exception:
            pass
        try:
            self.destroy()
        except Exception:
            pass
