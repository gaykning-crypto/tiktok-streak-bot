# TikTok Streak Automator ("StreakCheat") - Design Specification

**Date:** 2026-10-28  
**Target Platform:** Windows 10 / 11 (Standalone `.exe`)  
**Architecture:** Python + CustomTkinter GUI + Playwright Automation Engine  
**Configuration & State Root:** `%APPDATA%\TikTokStreakBot\`

---

## 1. Overview & Objectives

The **TikTok Streak Automator** (styled as a dark-mode "cheat menu" desktop utility) automates daily direct-message streaks with friends on TikTok. The app is engineered for **minimal user effort**:

1. **Zero-Friction Default Experience**:
   - Out of the box, an unconfigured app defaults to sending the `"🔥"` fire emoji to all selected/active streak contacts before midnight (default: 11:00 PM / 23:00) in the user's detected local timezone.
   - One-click account connection: users log in once through an embedded/automated browser window (supporting QR code scan, 2FA, or password). Session state is stored permanently in `%APPDATA%`.
2. **Flexible Customization**:
   - User can pick specific send times, interval schedules, or click "⚡ Run Streaks Now" for instant dispatch.
   - Message modes: Fixed Default (`"🔥"`), Random Selection from custom pool, or Sequential in-order rotation.
   - Full friend management: automatically loads chat contacts with checkboxes to toggle who receives daily streaks.
3. **Professional Distributable Architecture**:
   - Builds into a standalone, portable Windows `.exe` that can be shared with friends.
   - No Python installation required by end users.
   - User settings, logs, and browser sessions live cleanly in `%APPDATA%\TikTokStreakBot\`.
   - On first run, the app self-bootstraps its headless browser dependencies into `%APPDATA%\TikTokStreakBot\browsers` without polluting system folders.

---

## 2. System Architecture

```mermaid
flowchart TD
    subgraph UI ["Desktop Cheat-Menu UI (CustomTkinter)"]
        A[Overview Tab: Status & Run Now]
        B[Friends Tab: Contact Whitelist]
        C[Messages Tab: Custom Pool & Modes]
        D[Schedule Tab: Time & Timezone]
        E[Console Logs Tab]
    end

    subgraph CoreEngine ["Core Engine"]
        F[Config Manager]
        G[Background Scheduler Thread]
        H[Playwright Automation Engine]
    end

    subgraph Storage ["%APPDATA%\\TikTokStreakBot\\"]
        S1[(config.json)]
        S2[(browser_profile/)]
        S3[browsers/ Chromium]
        S4[(app.log)]
    end

    UI --> CoreEngine
    CoreEngine --> Storage
    H -->|Automated Web DM dispatch| TT[TikTok Web]
```

### 2.1 Component Breakdown

1. **GUI Layer (`CustomTkinter`)**:
   - Clean, minimalist monochrome / black-and-white utilitarian aesthetic (crisp high-contrast black, white, and subtle dark grays; clean structured layouts reminiscent of classic, no-nonsense utility dashboards). No distracting neon glows or vibrant color clutter.
   - Utilitarian layout with clear panels, borders, status pills (`[CONNECTED]`, `[IDLE]`, `[SENDING...]`, `[SCHEDULED]`), and system tray integration (`pystray`) allowing the app to minimize quietly into the Windows taskbar tray.

2. **Automation Layer (`Playwright`)**:
   - Operates against `https://www.tiktok.com/messages`.
   - **Interactive Login**: Opens visible Chromium browser window directed to TikTok login. Waits until the user successfully authenticates (detects authenticated cookie / avatar element). Once logged in, closes the window and flags status as `Authenticated`.
   - **Contact Extraction**: Loads inbox conversations, parses conversation usernames and avatars, and returns list to UI.
   - **DM Dispatcher**: Navigates to conversation, enters message into the message input container, and dispatches. Operates fast and directly without artificial typing slowdowns.

3. **Scheduler Layer (`Background Thread`)**:
   - Evaluates current time against `target_time` and user's selected/auto-detected `timezone` (`zoneinfo`).
   - Prevents duplicate sends on the same calendar day.
   - Supports manual execution triggered anytime via "⚡ Run Streaks Now".

4. **Storage & Data Management (`AppData\Roaming\TikTokStreakBot`)**:
   - `config.json`: User preferences, friend whitelist, message templates, schedule time.
   - `browser_profile/`: Persistent browser context storage (cookies, indexedDB, localStorage).
   - `browsers/`: Isolated Chromium binary path managed by Playwright.
   - `app.log`: Persistent rolling log for debugging.

---

## 3. Configuration & Data Model (`config.json`)

```json
{
  "version": "1.0.0",
  "schedule": {
    "enabled": true,
    "time": "23:00",
    "timezone": "Asia/Bangkok",
    "send_before_midnight_default": true
  },
  "messages": {
    "mode": "default",
    "default_text": "🔥",
    "custom_pool": [
      "🔥",
      "Streak! ⏰",
      "Daily streak 👋",
      "🔥🔥🔥"
    ],
    "sequential_index": 0
  },
  "friends": {
    "auto_include_new": true,
    "selected": {
      "user_12345": { "name": "BestFriend", "enabled": true, "last_sent": "2026-10-28T22:59:12" }
    }
  },
  "settings": {
    "minimize_to_tray": true,
    "run_on_startup": false
  }
}
```

---

## 4. Packaging & Distribution Plan

To deliver a **clean `.exe` for end users and friends**:
1. **PyInstaller Spec**:
   - Single-folder or single-executable package: `TikTokStreakBot.exe`.
   - Bundles CustomTkinter assets, fonts, icons, and theme json.
2. **Playwright First-Run Bootstrapper**:
   - In code: Checks if Chromium binaries exist in `%APPDATA%\TikTokStreakBot\browsers`.
   - If not present on first run, displays a smooth setup modal: *"Initializing TikTok Engine (one-time setup)..."* and automatically invokes `playwright install chromium` pointing to the `%APPDATA%` directory.
   - Once downloaded, subsequent launches open instantly with zero setup.
3. **1-Click Build Script**:
   - `build_exe.bat` to compile everything with a single click.

---

## 5. Verification & Testing

- [ ] **Config Initialization**: Verify `%APPDATA%\TikTokStreakBot\` directory and `config.json` creation.
- [ ] **Login Flow**: Verify interactive browser launch, QR/password login detection, and session persistence across app restarts.
- [ ] **Contact Listing**: Verify retrieval and display of friend chats with selection toggles.
- [ ] **Dispatch Verification**:
  - Test Default Mode (`"🔥"`).
  - Test Random Mode from custom list.
  - Test Sequential Mode index advancement.
- [ ] **Scheduler Verification**: Verify countdown and automated dispatch at scheduled time / before midnight.
- [ ] **Packaging Verification**: Run `build_exe.bat`, verify `.exe` runs standalone on clean machine.
