# TikTok Streak Automator

Keep your TikTok DM streaks alive automatically — **100% locally** on **Windows** and **Android**, with zero cloud servers, no subscriptions, and no third-party accounts.

[![Latest Release](https://img.shields.io/github/v/release/gaykning-crypto/tiktok-streak-bot?style=flat-square&label=Download%20Latest)](https://github.com/gaykning-crypto/tiktok-streak-bot/releases/latest)
![Platforms](https://img.shields.io/badge/Platforms-Windows%20%7C%20Android-16A34A?style=flat-square)
![Privacy](https://img.shields.io/badge/Privacy-100%25%20Local-333333?style=flat-square)

---

## Features

- **Automatic Daily Scheduling & Custom Rollover:** Set your daily send time (default `23:00`) and customizable day-reset catch-up time (default `00:00`).
- **Locked-Screen & Wake Resilience:** Automatically retries up to **5 times** (60 seconds apart) if your PC just woke from sleep or your phone briefly loses signal.
- **Zero Duplicate Sends:** Tracks who already received a streak today so friends are never spammed.
- **Smart Inbox Sync & Friend Search:** Automatically syncs your 1-on-1 friends and group chats right after sign-in, quietly refreshes on open after a configurable cooldown (`Off` / `6h` / `12h` / `24h` — zero background battery), and lets you filter friends instantly.
- **Single & Group Test Delivery:** Test one friend (`TEST`) or batch-test all checked targets (`TEST SELECTED` / `GROUP TEST`), with live per-chat status (`✓ Test sent`, `✗ Failed`, or latest inbox message preview) right under each name.
- **Flexible Message Modes:** Send a fixed message (`🔥`), pick randomly from a custom pool, or rotate sequentially each day.
- **Activity-First Monochrome UI:** Opens straight to your live **Activity Log** with a `TODAY: X / Y SENT` counter and a real-time synced green/red session dot.
- **In-App Auto-Updater:** Checks GitHub Releases automatically on startup and updates in one click — auto-restarts on Windows and updates in-place on Android while keeping your TikTok login and settings intact.
- **Private by Design:** Your TikTok session cookies, friend list, and logs stay strictly on your own device.

---

## Platform Support

| Platform | Status | Download |
| --- | --- | --- |
| **Windows 10 / 11 (64-bit)** | Supported | `TikTokStreakBot-windows.zip` |
| **Android 8.0+ (Single Account)** | Supported (Sideload APK) | `TikTokStreakBot-android.apk` |
| **Android 8.0+ (Multi-Account Master Terminal)** | Supported (Sideload APK — side-by-side) | `TikTokStreakBot-multi-android.apk` |
| **iOS** | Not supported | iOS blocks unattended background WebViews and expires free sideloads every 7 days. |

---

## Download & Install

Grab the latest builds from the **[Releases Page](https://github.com/gaykning-crypto/tiktok-streak-bot/releases/latest)**.

### Windows (PC)
1. Download **`TikTokStreakBot-windows.zip`** from the latest release.
2. Extract the entire folder somewhere permanent (keep `TikTokStreakBot.exe` together with its `_internal` folder).
3. Launch **`TikTokStreakBot.exe`**.
4. Click **`LOGIN`** in the top right and sign into TikTok *(first run automatically downloads the local browser engine once, and your inbox auto-syncs right after sign-in)*.
5. Open **`FRIENDS / TARGETS`** → check the friends/groups you want to keep streaks with → click **`TEST SEND`** on one friend or **`GROUP TEST (SELECTED)`** to verify delivery.
6. *(Optional)* Open **`SCHEDULE & CONFIG`** to customize your daily run time, rollover reset time, auto-refresh cooldown, Windows startup, or auto-sleep after dispatch.

### Android (Mobile APKs — Single & Multi-Account Master Terminal)
1. On your Android phone, download your preferred edition from the latest release (both can be installed side-by-side without conflict):
   - **`TikTokStreakBot-android.apk`** — **Single Edition** (`TikTok Streak Bot`) for 1 TikTok account.
   - **`TikTokStreakBot-multi-android.apk`** — **Multi Edition** (`TikTok Streak Bot Multi` / Master Terminal) for managing multiple TikTok accounts in permanently isolated Chromium profiles (zero repeated re-logins, sequential staggered dispatch with 15–32s anti-bot cooldowns).
2. Open the downloaded `.apk` and allow **Install unknown apps** when prompted *(if Google Play Protect shows an "Unsafe app blocked" popup because the APK is sideloaded from GitHub, tap **More details → Install anyway**)*.
3. Launch **TikTok Streak Bot** and tap the 3 setup buttons at the top so Android does not kill scheduled background runs while your screen is locked:
   - **Unrestricted Battery**
   - **Exact Alarms** (Android 12+)
   - **Notifications** (Android 13+)
4. Tap **`LOGIN`** and sign into your TikTok account *(your inbox refreshes automatically as soon as login completes)*.
5. Open **`FRIENDS`** → check your friends/groups → tap **`TEST`** or **`TEST SELECTED (N)`** to verify sending.
6. Open **`SCHEDULE`** to set your daily run time, rollover time, inbox auto-refresh cooldown (`OFF / 6H / 12H / 24H`), and message templates, then tap **`SAVE SETTINGS`**.

---

## Troubleshooting

- **Status dot turns red (`EXPIRED`):** TikTok periodically expires web sessions. Tap **`RE-LOGIN`** (Android also sends a push notification when this happens) and sign back in.
- **Android didn't send while screen was locked:** Double-check that **Unrestricted Battery** and **Exact Alarms** are granted for TikTok Streak Bot in Android App Settings (some brands like Xiaomi/Samsung/OPPO also have an "Auto-start" toggle in App Info).
- **Friend missing from inbox list:** Make sure you have an existing DM conversation with them on TikTok, then tap **`REFRESH INBOX`** (Android) or **`FETCH FROM TIKTOK INBOX`** (Windows).
- **Updating to a newer version:** Tap the green **`UPDATE`** banner inside the app (or **CHECK UPDATES** in `SCHEDULE`). Signed releases update in-place without losing your TikTok login or settings.

---

## Building From Source

### Windows (Python 3.11+)
```bash
pip install -r requirements.txt pyinstaller
python -m pytest tests/ -v
python build_exe.py
```
Standalone output is generated in `dist/TikTokStreakBot/`.

### Android (Kotlin / Jetpack Compose)
See [android/README.md](android/README.md) for APK build details and optional release keystore secrets for GitHub Actions.

---

## Disclaimer

This is an unofficial personal automation utility built for keeping streaks with friends. All credentials and automation run locally on your own device — never share your profile folder or cookies. Use responsibly and in accordance with TikTok's Terms of Service.
