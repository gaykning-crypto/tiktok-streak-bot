# Android Mobile App & Dual-Platform GitHub Releases Specification

## Overview
Adds a standalone native Android version of **TikTok Streak Automator** inside `android/` in this repository, providing full functional parity with the existing Windows desktop app (scheduled daily sending, customizable rollover, retry/catch-up, friend selection, message rotation, activity logs, and manual `RUN NOW`), built and published automatically via GitHub Actions alongside the Windows `.exe`.

## Platform Scope & Constraints
- **Target OS:** Android 8.0+ (`minSdk = 26`, `compileSdk = 35`, `targetSdk = 35`).
- **Distribution:** Sideloaded `.apk` published via GitHub Releases (no Google Play Store; zero fees; no cloud backend).
- **Build Pipeline:** Automated via GitHub Actions (`ubuntu-latest` for Android APK, `windows-latest` for PC `.exe`), requiring no local Android Studio/JDK installation on the developer machine.
- **Out of Scope:** iOS (background WebView scheduling and free sideloading are not viable without jailbreak or a remote server); config file import/export; cloud sync.

---

## Architecture

### 1. Repository Layout
```text
jolly-volta/
├── tiktok_bot/                              # Existing Windows PC app (unchanged)
├── android/                                 # New native Kotlin Android project
│   ├── gradle/wrapper/gradle-wrapper.properties
│   ├── settings.gradle.kts
│   ├── build.gradle.kts
│   └── app/
│       ├── build.gradle.kts
│       └── src/
│           ├── main/
│           │   ├── AndroidManifest.xml
│           │   └── java/com/tiktokstreakbot/
│           │       ├── data/                # Models, ConfigStore, ActivityLogStore, SessionStore
│           │       ├── engine/              # TikTokDomScripts, DomScriptParser, TikTokWebViewEngine
│           │       ├── scheduler/           # RolloverCalculator, StreakAlarmScheduler, DispatchCoordinator,
│           │       │                        # DispatchForegroundService, AlarmReceiver, BootReceiver
│           │       └── ui/                  # Theme, MainViewModel, MainActivity, tabs, LoginWebViewActivity
│           └── test/java/com/tiktokstreakbot/
│               ├── data/                    # ConfigStoreTest, ActivityLogStoreTest
│               ├── engine/                  # DomScriptParserTest
│               └── scheduler/               # RolloverCalculatorTest, DispatchCoordinatorTest
└── .github/workflows/
    └── release.yml                          # Tests + builds Android APK & Windows EXE; publishes GitHub Releases
```

### 2. Data Layer (`com.tiktokstreakbot.data`)
- **Storage Format:** Local JSON in Android's private app storage (`filesDir/config.json` and `filesDir/activity_log.json`), serialized using `org.json` with atomic write-temp-and-rename under a `synchronized` lock.
- **Config Schema (`config.json`):** Matches PC semantics 1:1:
  - `schedule`: `enabled` (default `true`), `time` (`"23:00"`), `rollover_time` (`"00:00"`), `auto_send_on_boot` (`true`), `last_rollover_done_day` (`null` or `YYYY-MM-DD`).
  - `messages`: `mode` (`"default"` | `"random"` | `"sequential"`), `default_text` (`"🔥"`), `custom_pool` (`["🔥", "Streak! ⏰", "Daily check-in 👋", "🔥🔥🔥"]`), `sequential_index` (`0`).
  - `friends`: `selected` map keyed by conversation ID (`name`, `enabled`, `last_sent`, `streak_count`).
- **Sanitization & Inbox Safety:**
  - Enforces the exact `DISALLOWED_PHRASES` filter from `tiktok_bot/config.py` on load and inbox merge.
  - **Empty-fetch guard:** An empty inbox result never overwrites or clears stored friends.
  - **Partial-merge guard:** Updates names for matched IDs while preserving `enabled`, `last_sent`, and `streak_count`, preserves existing enabled friends omitted from a partial scrape, and inserts newly discovered friends with `enabled = false`.
- **Message Selection Rules:**
  - `default`: returns `default_text`.
  - `random`: returns a random non-empty item from `custom_pool` (fallback `default_text`).
  - `sequential`: advances `sequential_index` **once per batch dispatch** (using the same selected text for all enabled targets in that batch, matching `tiktok_bot/engine.py`), and persists the incremented index.
- **Activity Log (`ActivityLogStore`):** Thread-safe ring buffer capped at 500 entries, persisted to `activity_log.json`, exposed as a `StateFlow<List<LogEntry>>` so background service logs appear live in the UI.
- **Session State (`SessionStore`):** Checks `CookieManager` for TikTok session cookies on `https://www.tiktok.com` combined with a persisted `sessionExpired` flag (`SharedPreferences`) to produce `AuthState` (`CONNECTED`, `DISCONNECTED`, `SESSION_EXPIRED`).

### 3. WebView Automation Engine (`com.tiktokstreakbot.engine`)
- **Desktop Emulation:** Uses Android's System `WebView` on the main looper with:
  - User-Agent: `Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36`
  - `javaScriptEnabled = true`, `domStorageEnabled = true`, `useWideViewPort = true`, third-party cookies enabled via `CookieManager`.
  - Offscreen desktop viewport layout (`measure(EXACTLY 1280, EXACTLY 900)` + `layout(0, 0, 1280, 900)`) so TikTok serves the full desktop DM sidebar and composer instead of collapsing to mobile web.
  - Calls `webView.onResume()` and `webView.resumeTimers()` before execution so Chromium JS timers run reliably even when the screen is off.
- **Interactive Login (`LoginWebViewActivity`):**
  - Full-screen visible `WebView` navigating to `https://www.tiktok.com/messages` with OAuth popup support (`setSupportMultipleWindows(true)` + popup dialog).
  - Polls every 1 second for non-login URL + positive desktop DOM signals (`header a[href*='@']`, `[data-e2e='profile-icon']`, `div[data-e2e='chat-item']`, `[data-e2e='dm-new-conversation-item']`, `div[class*='DivItemContainer']`, `[data-e2e='inbox-icon']`).
  - On detection, calls `CookieManager.getInstance().flush()`, clears `sessionExpired`, and closes with `RESULT_OK`.
  - `LOGOUT` clears `CookieManager` cookies, `WebStorage`, and resets `sessionExpired = false`.
- **JS Injection & Parsing (`TikTokDomScripts` + `DomScriptParser`):**
  - Reuses PC selectors (`[data-e2e='dm-new-conversation-item']`, `[data-e2e='chat-item']`, explicit nickname sub-elements, preview-text deduplication guard, and up to 5 auto-scroll steps per target).
  - Returns structured JSON strings from JS and parses/filters them in pure Kotlin (`DomScriptParser`) for full JVM testability.
  - **Reliable Composer Input:** Focuses `div[data-e2e='dm-new-input-editor'] div[contenteditable='true'], div[contenteditable='true'], div[data-e2e='chat-input']`, inserts text via `document.execCommand('insertText', false, msg)` (falling back to synthetic `InputEvent('beforeinput')` + `InputEvent('input')` if innerText remains empty), dispatches `Enter` keydown AND clicks `[data-e2e='dm-new-send-button'], [data-e2e='message-send-button']` if visible, then waits 1 second and verifies the input cleared before marking `last_sent`.
- **Session Expiry Detection:** Any redirect to a URL containing `login` immediately sets `sessionExpired = true`, logs `"Session expired — tap RE-LOGIN"`, aborts without recording false sends, and posts an Android alert notification.
- **Resource Cleanup:** Every run enforces hard timeouts (30s page load, 15s chat list wait, 180s total run guard) and tears down the offscreen `WebView` (`stopLoading()`, `loadUrl("about:blank")`, `destroy()`, `CookieManager.flush()`) in a `finally` block.

### 4. Background Scheduler & Resilience (`com.tiktokstreakbot.scheduler`)
- **Rollover & Alarm Math (`RolloverCalculator`):** Pure JVM logic using `java.time` (`ZonedDateTime`, `LocalTime`, `ZoneId`):
  - Computes next exact trigger timestamp for both `schedule.time` (daily run) and `schedule.rollover_time` (daily reset catch-up).
  - Pre-reset boot guard: only marks/triggers rollover on boot if `now.toLocalTime() >= rolloverTime` and `lastRolloverDoneDay != todayStr` (matching PC audit fix).
- **Alarm Registration (`StreakAlarmScheduler`):**
  - Registers distinct alarms (`REQ_DAILY_SCHEDULE = 1001`, `REQ_ROLLOVER = 1002`, `REQ_RETRY = 1003`) using `AlarmManager.setExactAndAllowWhileIdle()`, gracefully falling back to `setAndAllowWhileIdle()` if exact alarm permission is revoked on Android 12+.
  - Cancels daily and rollover alarms when `schedule.enabled == false`.
- **Concurrency & Retry State Machine (`DispatchCoordinator`):**
  - `AtomicBoolean` single-run guard prevents overlapping execution between manual `RUN NOW`, scheduled alarms, and retries; exposes `isRunning: StateFlow<Boolean>` to the UI.
  - Checks connectivity via `ConnectivityManager` before launching `WebView`.
  - If offline, network load fails, or dispatch finishes with pending enabled friends remaining (`hasPendingStreaksToday == true`) while `sessionExpired == false`, schedules automatic retry in **60 seconds** up to **5 retries** (`MAX_RETRIES = 5`), then notifies the user on final failure.
- **Foreground Execution (`DispatchForegroundService`):**
  - Declared with `android:foregroundServiceType="dataSync"` (Android 14/15 compliant; runs ~15–45 seconds per dispatch and exits immediately).
  - Acquires a partial `PowerManager.WakeLock` with a hard 3-minute safety timeout, shows an ongoing progress notification, runs the requested action (`DISPATCH_FORCE`, `DISPATCH_SCHEDULED`, `DISPATCH_ROLLOVER`, `DISPATCH_RETRY`, `REFRESH_INBOX`, `SEND_TEST`), posts a completion/alert notification, reschedules the next alarms, releases the `WakeLock` in `finally`, and calls `stopSelf()`.
  - **FGS Start Safety:** `AlarmReceiver` wraps `startForegroundService` in a `try/catch` for `ForegroundServiceStartNotAllowedException` (if user hasn't granted battery/exact-alarm exemptions yet), logging the issue and posting a tappable notification to open the app and run dispatch.
- **Reboot & Time Change Recovery (`BootReceiver`):**
  - Handles `BOOT_COMPLETED`, `MY_PACKAGE_REPLACED`, `TIME_SET`, and `TIMEZONE_CHANGED`.
  - Immediately re-registers daily and rollover alarms; if `auto_send_on_boot` is enabled and pre-reset guard + pending streaks pass, schedules a **+15-second catch-up alarm** via `StreakAlarmScheduler` (avoids Android 15's restriction on starting `dataSync` FGS directly from `BOOT_COMPLETED` and gives device networking time to connect after boot).

### 5. Mobile UI (`com.tiktokstreakbot.ui`)
- **Visual Style:** Monochrome dark Jetpack Compose UI matching `tiktok_bot/theme.py` (`#121212` background, `#1A1A1A` cards, `#333333` borders, `#FFFFFF` / `#888888` typography, `#16A34A` / `#DC2626` status dot).
- **Header Bar:**
  - Live green/red status dot (`●`) with 360ms subtle brightness lift on each 3-second auth sync tick + status label (`CONNECTED`, `DISCONNECTED`, `EXPIRED`).
  - `RUN NOW` button (triggers force dispatch; disabled while `isRunning == true`).
  - Single auth button (`LOGIN` when disconnected, `RE-LOGIN` when expired, `LOGOUT` when connected).
- **One-Time Setup Strip (auto-hidden once all granted):**
  - Compact 1-tap action rows shown only for missing permissions:
    1. **Unrestricted Battery** (`ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`)
    2. **Exact Alarms** (Android 12+, `ACTION_REQUEST_SCHEDULE_EXACT_ALARM`)
    3. **Notifications** (Android 13+, `POST_NOTIFICATIONS`)
- **3 Tabs (opens on `ACTIVITY LOG` by default):**
  1. **`ACTIVITY LOG`:** `TODAY: X / Y SENT (Z PENDING)` summary bar (or `NO FRIENDS SELECTED`), configured `Reset` and `Daily` times, live 1-second next-run countdown, and scrollable persisted log entries.
  2. **`FRIENDS`:** `REFRESH INBOX` button + friend rows with enable checkbox, nickname, `SENT TODAY` / `PENDING` badge, and per-friend `TEST` button.
  3. **`SCHEDULE`:** Schedule enabled switch, `DAILY RUN TIME (HH:MM)`, `ROLLOVER TIME (HH:MM)`, `AUTO-SEND ON REBOOT` switch, message mode selector (`DEFAULT` / `RANDOM` / `SEQUENTIAL`), default message field, custom message pool multiline field, and `SAVE` button with strict `HH:MM` validation.

### 6. GitHub Actions CI & Dual-Platform Releases (`.github/workflows/release.yml`)
- **Gradle Provisioning:** Uses `gradle/actions/setup-gradle@v4` with `gradle-version: 8.9` so CI builds cleanly without requiring a locally generated `gradle-wrapper.jar` binary.
- **Continuous Build (every push/PR modifying `android/**` or workflow, plus manual `workflow_dispatch`):**
  - Runs `gradle testDebugUnitTest assembleDebug` on `ubuntu-latest` (JDK 17) and uploads `TikTokStreakBot-android-debug.apk` as a downloadable workflow artifact.
- **Versioned Releases (on git tag `v*`):**
  - `build-android` (`ubuntu-latest`): runs unit tests; signs `assembleRelease` APK when GitHub Secrets (`ANDROID_KEYSTORE_BASE64`, `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS`, `ANDROID_KEY_PASSWORD`) are present, otherwise falls back to `assembleDebug`; outputs `TikTokStreakBot-android.apk`.
  - `build-windows` (`windows-latest`): installs `requirements.txt` + `pyinstaller`, runs `python -m pytest tests/ -v`, builds `dist/TikTokStreakBot/` via `build_exe.py`, and zips the `--onedir` bundle into `TikTokStreakBot-windows.zip`.
  - `publish-release`: creates a GitHub Release for the tag with both `TikTokStreakBot-android.apk` and `TikTokStreakBot-windows.zip` attached side by side.

---

## Testing & Verification Plan
- **Automated JVM Unit Tests (`gradle testDebugUnitTest`):**
  - `ConfigStoreTest`: default config creation, `DISALLOWED_PHRASES` sanitization, empty-fetch preservation, partial inbox merge, message rotation (`default`/`random`/`sequential` single-step batch behavior), duplicate-send prevention, `HH:MM` validation.
  - `ActivityLogStoreTest`: persistence across reloads and 500-entry ring-buffer cap.
  - `DomScriptParserTest`: conversation JSON parsing, notification/preview exclusion, fallback ID generation, deduplication, send-verification parsing.
  - `RolloverCalculatorTest`: next daily/rollover trigger computation across midnight and timezones, pre-reset boot guard before vs after custom rollover time, countdown formatting.
  - `DispatchCoordinatorTest`: single-run concurrency lock, offline retry scheduling up to 5 attempts, stopping retries on session expiry or completion.
- **Real-Device Smoke Test Checklist (post-first APK artifact):**
  1. Download APK from GitHub Actions and install on Android phone.
  2. Grant the 3 permission prompts in the setup strip and confirm the strip disappears.
  3. Tap `LOGIN`, sign into TikTok, force-close and reopen the app, and confirm status remains green (`CONNECTED`).
  4. Tap `REFRESH INBOX`, enable 1 test friend, tap `TEST`, and verify message delivery in TikTok.
  5. Set `DAILY RUN TIME` 2 minutes ahead, lock the phone screen, and verify the foreground notification fires and the streak sends while locked.
