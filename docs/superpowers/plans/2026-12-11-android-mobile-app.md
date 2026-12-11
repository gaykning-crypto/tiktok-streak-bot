# Android Mobile App & Dual-Platform Releases Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Build a native Kotlin Android version of TikTok Streak Automator inside `android/` with full PC parity (scheduled background sending, customizable rollover, retry/catch-up, friend targeting, message rotation, activity log, interactive TikTok login) and automated GitHub Actions builds publishing both Android `.apk` and Windows `.zip` on GitHub Releases.

**Architecture:** Single-module Kotlin Android app (`com.tiktokstreakbot`) using Jetpack Compose for monochrome dark UI and an offscreen desktop-mode Chromium `WebView` (`1280×900`, Desktop Chrome UA) driven by injected JS + pure-Kotlin JSON parsers. Background scheduling uses `AlarmManager.setExactAndAllowWhileIdle()` triggering a short-lived `dataSync` `DispatchForegroundService` protected by a partial WakeLock, atomic concurrency lock, and 5× 60s network retry loop.

**Tech Stack:** Kotlin 2.0.21, Android Gradle Plugin 8.7.3, Gradle 8.9 (provisioned in CI via `gradle/actions/setup-gradle@v4`), Jetpack Compose BOM `2024.10.01` + Material 3, AndroidX Core/Activity/Lifecycle, Kotlin Coroutines 1.9.0, `org.json` (with `testImplementation("org.json:json:20240303")` for JVM unit tests), JUnit 4, GitHub Actions.

## Global Constraints

- Android SDK floors: `minSdk = 26`, `compileSdk = 35`, `targetSdk = 35`, `applicationId = "com.tiktokstreakbot"`.
- Zero cloud dependencies or external telemetry; all config/logs stay local in Android private `filesDir`.
- Existing Windows PC app under `tiktok_bot/` and `tests/` must remain untouched and passing (`python -m pytest tests/ -v`).
- Config semantics must match PC 1:1: `schedule.time` (`"23:00"`), `schedule.rollover_time` (`"00:00"`), `messages.mode` (`default` | `random` | `sequential` with single-step batch advancement), exact `DISALLOWED_PHRASES` filter, empty-fetch preservation, and partial inbox merge.
- Android 14/15 safety: `foregroundServiceType="dataSync"`, `PendingIntent.FLAG_IMMUTABLE`, `BootReceiver` schedules a +15s alarm instead of starting FGS directly from `BOOT_COMPLETED`, and `AlarmReceiver` catches `ForegroundServiceStartNotAllowedException`.
- CI builds via `gradle/actions/setup-gradle@v4` (`gradle-version: 8.9`); no local JDK/Android SDK required on Windows dev machine.
- Monochrome dark UI palette matching `tiktok_bot/theme.py`: `#121212`, `#1A1A1A`, `#333333`, `#FFFFFF`, `#888888`, `#2B2B2B`, `#EDEDED`, status green `#16A34A` / `#86EFAC`, status red `#DC2626` / `#FCA5A5`.
- Every unit test suite runs cleanly on pure JVM (`gradle testDebugUnitTest`) without an emulator.

---

## File Map

| Path | Responsibility |
| --- | --- |
| `.gitignore` | Ignore Android Gradle caches, build outputs, local SDK paths, and keystores |
| `.github/workflows/release.yml` | CI unit tests + debug APK artifact on push/PR; dual Android APK + Windows ZIP release on tag `v*` |
| `android/gradle.properties` | AndroidX, non-transitive R class, JVM memory settings |
| `android/settings.gradle.kts` | Plugin/dependency repositories and `:app` module declaration |
| `android/build.gradle.kts` | Root AGP, Kotlin, and Compose Compiler plugin versions |
| `android/gradle/wrapper/gradle-wrapper.properties` | Pinned Gradle 8.9 distribution metadata |
| `android/app/build.gradle.kts` | Android SDK 26..35 config, release signing via env vars, Compose & test dependencies |
| `android/app/src/main/AndroidManifest.xml` | Permissions, `TikTokStreakApp`, activities, `DispatchForegroundService`, `AlarmReceiver`, `BootReceiver` |
| `android/app/src/main/res/values/strings.xml` | App name string |
| `android/app/src/main/res/values/themes.xml` | Dark no-action-bar Android theme |
| `android/app/src/main/res/drawable/ic_launcher.xml` | Vector launcher icon |
| `android/app/src/main/res/drawable/ic_notification.xml` | Monochrome status-bar notification icon |
| `android/app/src/main/java/com/tiktokstreakbot/data/Models.kt` | Data classes and enums shared across all layers |
| `android/app/src/main/java/com/tiktokstreakbot/data/ConfigStore.kt` | Atomic JSON persistence, sanitization, inbox merge, message rotation |
| `android/app/src/main/java/com/tiktokstreakbot/data/ActivityLogStore.kt` | 500-entry persisted ring-buffer activity log with `StateFlow` |
| `android/app/src/main/java/com/tiktokstreakbot/data/SessionStore.kt` | `CookieManager` + `SharedPreferences` TikTok auth state tracker |
| `android/app/src/main/java/com/tiktokstreakbot/engine/TikTokDomScripts.kt` | Desktop UA + JS scripts for login check, inbox scrape, scroll, click, composer typing |
| `android/app/src/main/java/com/tiktokstreakbot/engine/DomScriptParser.kt` | Pure JVM JSON parser and nickname/preview/disallowed filter |
| `android/app/src/main/java/com/tiktokstreakbot/engine/TikTokWebViewEngine.kt` | Offscreen desktop-mode `WebView` runner implementing `StreakEngine` |
| `android/app/src/main/java/com/tiktokstreakbot/scheduler/RolloverCalculator.kt` | Pure JVM alarm math, pre-reset boot guard, countdown string |
| `android/app/src/main/java/com/tiktokstreakbot/scheduler/DispatchCoordinator.kt` | Atomic single-run lock, offline check, 5× 60s retry state machine |
| `android/app/src/main/java/com/tiktokstreakbot/scheduler/StreakAlarmScheduler.kt` | Exact `AlarmManager` scheduler for daily, rollover, retry, and boot catch-up |
| `android/app/src/main/java/com/tiktokstreakbot/scheduler/NotificationHelper.kt` | Notification channels, foreground progress notification, and alert notifications |
| `android/app/src/main/java/com/tiktokstreakbot/scheduler/DispatchForegroundService.kt` | Short-lived `dataSync` foreground service with 3-min WakeLock |
| `android/app/src/main/java/com/tiktokstreakbot/scheduler/AlarmReceiver.kt` | Alarm broadcast receiver launching `DispatchForegroundService` safely |
| `android/app/src/main/java/com/tiktokstreakbot/scheduler/BootReceiver.kt` | Reboot/update/time-change receiver restoring alarms + +15s catch-up |
| `android/app/src/main/java/com/tiktokstreakbot/TikTokStreakApp.kt` | Shared singleton container for Activity and Service |
| `android/app/src/main/java/com/tiktokstreakbot/ui/Theme.kt` | Monochrome Compose colors and typography |
| `android/app/src/main/java/com/tiktokstreakbot/ui/PermissionHelper.kt` | Checks and opens settings for Battery, Exact Alarms, and Notifications |
| `android/app/src/main/java/com/tiktokstreakbot/ui/MainViewModel.kt` | Reactive UI state, countdown ticker, 3s status pulse, intent dispatchers |
| `android/app/src/main/java/com/tiktokstreakbot/ui/ActivityLogTab.kt` | Today summary banner, countdown, scrollable live log |
| `android/app/src/main/java/com/tiktokstreakbot/ui/FriendsTab.kt` | Refresh inbox button, friend switches, sent/pending badge, per-friend TEST |
| `android/app/src/main/java/com/tiktokstreakbot/ui/ScheduleTab.kt` | Schedule/rollover times, reboot catch-up, message mode & pool editor |
| `android/app/src/main/java/com/tiktokstreakbot/ui/MainActivity.kt` | Top header, setup permission strip, 3-tab Compose scaffold |
| `android/app/src/main/java/com/tiktokstreakbot/ui/LoginWebViewActivity.kt` | Full-screen desktop TikTok login `WebView` with OAuth popup dialog |
| `android/README.md` | Sideloading guide and 3-command release keystore setup for GitHub Secrets |

---

### Task 1: Android Project Scaffold, Resources, `.gitignore` & GitHub Actions Workflow

**Files:**
- Modify: `.gitignore`
- Create: `android/gradle.properties`
- Create: `android/settings.gradle.kts`
- Create: `android/build.gradle.kts`
- Create: `android/gradle/wrapper/gradle-wrapper.properties`
- Create: `android/app/build.gradle.kts`
- Create: `android/app/src/main/AndroidManifest.xml`
- Create: `android/app/src/main/res/values/strings.xml`
- Create: `android/app/src/main/res/values/themes.xml`
- Create: `android/app/src/main/res/drawable/ic_launcher.xml`
- Create: `android/app/src/main/res/drawable/ic_notification.xml`
- Create: `.github/workflows/release.yml`

**Interfaces:**
- Consumes: Existing `build_exe.py` and `requirements.txt` for the Windows release job.
- Produces: Gradle `:app` module targeting `com.tiktokstreakbot` (`minSdk = 26`, `compileSdk = 35`, `targetSdk = 35`), Android resources (`@string/app_name`, `@style/Theme.TikTokStreakBot`, `@drawable/ic_launcher`, `@drawable/ic_notification`), manifest registrations for `TikTokStreakApp`, `MainActivity`, `LoginWebViewActivity`, `DispatchForegroundService`, `AlarmReceiver`, `BootReceiver`, and CI workflow `.github/workflows/release.yml`.

- [ ] **Step 1: Update `.gitignore` for Android build artifacts and signing keys**

Append to `.gitignore`:

```gitignore
# Android
android/.gradle/
android/build/
android/app/build/
android/local.properties
android/.idea/
*.keystore
*.jks
```

- [ ] **Step 2: Create Gradle root configuration files**

Create `android/gradle.properties`:

```properties
org.gradle.jvmargs=-Xmx2048m -Dfile.encoding=UTF-8
android.useAndroidX=true
android.nonTransitiveRClass=true
kotlin.code.style=official
```

Create `android/gradle/wrapper/gradle-wrapper.properties`:

```properties
distributionBase=GRADLE_USER_HOME
distributionPath=wrapper/dists
distributionUrl=https\://services.gradle.org/distributions/gradle-8.9-bin.zip
networkTimeout=10000
validateDistributionUrl=true
zipStoreBase=GRADLE_USER_HOME
zipStorePath=wrapper/dists
```

Create `android/settings.gradle.kts`:

```kotlin
pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "TikTokStreakBot"
include(":app")
```

Create `android/build.gradle.kts`:

```kotlin
plugins {
    id("com.android.application") version "8.7.3" apply false
    id("org.jetbrains.kotlin.android") version "2.0.21" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.0.21" apply false
}
```

- [ ] **Step 3: Create `android/app/build.gradle.kts` with Compose, JVM test JSON support, and optional CI release signing**

Create `android/app/build.gradle.kts`:

```kotlin
plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.tiktokstreakbot"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.tiktokstreakbot"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "1.1.0"
    }

    val keystorePath = System.getenv("ANDROID_KEYSTORE_PATH")
    val keystorePassword = System.getenv("ANDROID_KEYSTORE_PASSWORD")
    val keyAliasName = System.getenv("ANDROID_KEY_ALIAS")
    val keyPasswordVal = System.getenv("ANDROID_KEY_PASSWORD")
    val hasReleaseSigning = !keystorePath.isNullOrBlank() &&
        !keystorePassword.isNullOrBlank() &&
        !keyAliasName.isNullOrBlank() &&
        !keyPasswordVal.isNullOrBlank()

    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                storeFile = file(keystorePath!!)
                storePassword = keystorePassword
                keyAlias = keyAliasName
                keyPassword = keyPasswordVal
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = if (hasReleaseSigning) {
                signingConfigs.getByName("release")
            } else {
                signingConfigs.getByName("debug")
            }
        }
        debug {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        compose = true
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.10.01")
    implementation(composeBom)
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.material3:material3")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.9.0")
    testImplementation("org.json:json:20240303")
}
```

- [ ] **Step 4: Create Android resources and `AndroidManifest.xml`**

Create `android/app/src/main/res/values/strings.xml`:

```xml
<resources>
    <string name="app_name">TikTok Streak Bot</string>
</resources>
```

Create `android/app/src/main/res/values/themes.xml`:

```xml
<resources>
    <style name="Theme.TikTokStreakBot" parent="android:Theme.Material.NoActionBar">
        <item name="android:windowBackground">#121212</item>
        <item name="android:statusBarColor">#121212</item>
        <item name="android:navigationBarColor">#121212</item>
    </style>
</resources>
```

Create `android/app/src/main/res/drawable/ic_launcher.xml`:

```xml
<vector xmlns:android="http://schemas.android.com/apk/res/android"
    android:width="108dp"
    android:height="108dp"
    android:viewportWidth="108"
    android:viewportHeight="108">
    <path
        android:fillColor="#121212"
        android:pathData="M0,0h108v108h-108z" />
    <path
        android:fillColor="#FFFFFF"
        android:pathData="M54,22C46,35 34,44 34,60c0,11 9,20 20,20s20,-9 20,-20c0,-10 -5,-19 -12,-26 -1,7 -4,11 -8,13 1,-9 2,-18 0,-25z" />
    <path
        android:fillColor="#16A34A"
        android:pathData="M54,50c-4,5 -7,8 -7,14 0,4 3,7 7,7s7,-3 7,-7c0,-6 -3,-9 -7,-14z" />
</vector>
```

Create `android/app/src/main/res/drawable/ic_notification.xml`:

```xml
<vector xmlns:android="http://schemas.android.com/apk/res/android"
    android:width="24dp"
    android:height="24dp"
    android:viewportWidth="24"
    android:viewportHeight="24">
    <path
        android:fillColor="#FFFFFF"
        android:pathData="M12,2C9.5,6.2 6,9 6,14c0,3.3 2.7,6 6,6s6,-2.7 6,-6c0,-3.2 -1.6,-6 -4,-8.2 -0.3,2.2 -1.2,3.4 -2.5,4.1 0.4,-2.8 0.9,-5.6 0.5,-7.9z" />
</vector>
```

Create `android/app/src/main/AndroidManifest.xml`:

```xml
<?xml version="1.0" encoding="utf-8"?>
<manifest xmlns:android="http://schemas.android.com/apk/res/android">

    <uses-permission android:name="android.permission.INTERNET" />
    <uses-permission android:name="android.permission.ACCESS_NETWORK_STATE" />
    <uses-permission android:name="android.permission.WAKE_LOCK" />
    <uses-permission android:name="android.permission.FOREGROUND_SERVICE" />
    <uses-permission android:name="android.permission.FOREGROUND_SERVICE_DATA_SYNC" />
    <uses-permission android:name="android.permission.POST_NOTIFICATIONS" />
    <uses-permission android:name="android.permission.SCHEDULE_EXACT_ALARM" />
    <uses-permission android:name="android.permission.RECEIVE_BOOT_COMPLETED" />
    <uses-permission android:name="android.permission.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS" />

    <application
        android:name=".TikTokStreakApp"
        android:allowBackup="false"
        android:icon="@drawable/ic_launcher"
        android:label="@string/app_name"
        android:supportsRtl="true"
        android:theme="@style/Theme.TikTokStreakBot"
        android:usesCleartextTraffic="false">

        <activity
            android:name=".ui.MainActivity"
            android:exported="true"
            android:launchMode="singleTop">
            <intent-filter>
                <action android:name="android.intent.action.MAIN" />
                <category android:name="android.intent.category.LAUNCHER" />
            </intent-filter>
        </activity>

        <activity
            android:name=".ui.LoginWebViewActivity"
            android:exported="false"
            android:configChanges="orientation|screenSize|keyboardHidden" />

        <service
            android:name=".scheduler.DispatchForegroundService"
            android:exported="false"
            android:foregroundServiceType="dataSync" />

        <receiver
            android:name=".scheduler.AlarmReceiver"
            android:exported="false" />

        <receiver
            android:name=".scheduler.BootReceiver"
            android:exported="true">
            <intent-filter>
                <action android:name="android.intent.action.BOOT_COMPLETED" />
                <action android:name="android.intent.action.MY_PACKAGE_REPLACED" />
                <action android:name="android.intent.action.TIME_SET" />
                <action android:name="android.intent.action.TIMEZONE_CHANGED" />
            </intent-filter>
        </receiver>
    </application>
</manifest>
```

- [ ] **Step 5: Create `.github/workflows/release.yml`**

Create `.github/workflows/release.yml`:

```yaml
name: Build & Release (Android + Windows)

on:
  push:
    branches: ["main", "master", "feat/tiktok-streak-bot"]
    paths:
      - "android/**"
      - ".github/workflows/release.yml"
    tags:
      - "v*"
  pull_request:
    paths:
      - "android/**"
      - ".github/workflows/release.yml"
  workflow_dispatch:

permissions:
  contents: write

jobs:
  build-android:
    runs-on: ubuntu-latest
    defaults:
      run:
        working-directory: android
    steps:
      - name: Checkout repository
        uses: actions/checkout@v4

      - name: Set up JDK 17
        uses: actions/setup-java@v4
        with:
          distribution: temurin
          java-version: "17"

      - name: Set up Gradle 8.9
        uses: gradle/actions/setup-gradle@v4
        with:
          gradle-version: "8.9"

      - name: Run Android JVM unit tests
        run: gradle testDebugUnitTest --stacktrace

      - name: Decode optional release keystore
        id: keystore
        env:
          ANDROID_KEYSTORE_BASE64: ${{ secrets.ANDROID_KEYSTORE_BASE64 }}
        run: |
          if [ -n "$ANDROID_KEYSTORE_BASE64" ]; then
            echo "$ANDROID_KEYSTORE_BASE64" | base64 --decode > "${{ runner.temp }}/release.jks"
            echo "has_keystore=true" >> "$GITHUB_OUTPUT"
            echo "keystore_path=${{ runner.temp }}/release.jks" >> "$GITHUB_OUTPUT"
          else
            echo "has_keystore=false" >> "$GITHUB_OUTPUT"
          fi

      - name: Build Android APK
        env:
          ANDROID_KEYSTORE_PATH: ${{ steps.keystore.outputs.keystore_path }}
          ANDROID_KEYSTORE_PASSWORD: ${{ secrets.ANDROID_KEYSTORE_PASSWORD }}
          ANDROID_KEY_ALIAS: ${{ secrets.ANDROID_KEY_ALIAS }}
          ANDROID_KEY_PASSWORD: ${{ secrets.ANDROID_KEY_PASSWORD }}
        run: |
          if [ "${{ steps.keystore.outputs.has_keystore }}" = "true" ]; then
            gradle assembleRelease --stacktrace
            cp app/build/outputs/apk/release/app-release.apk "${{ runner.temp }}/TikTokStreakBot-android.apk"
          else
            gradle assembleDebug --stacktrace
            cp app/build/outputs/apk/debug/app-debug.apk "${{ runner.temp }}/TikTokStreakBot-android.apk"
          fi

      - name: Upload Android APK artifact
        uses: actions/upload-artifact@v4
        with:
          name: TikTokStreakBot-android
          path: ${{ runner.temp }}/TikTokStreakBot-android.apk
          if-no-files-found: error

  build-windows:
    if: startsWith(github.ref, 'refs/tags/v') || github.event_name == 'workflow_dispatch'
    runs-on: windows-latest
    steps:
      - name: Checkout repository
        uses: actions/checkout@v4

      - name: Set up Python 3.11
        uses: actions/setup-python@v5
        with:
          python-version: "3.11"

      - name: Install Python dependencies
        run: |
          python -m pip install --upgrade pip
          pip install -r requirements.txt pyinstaller

      - name: Run Python test suite
        run: python -m pytest tests/ -v

      - name: Build Windows bundle
        run: |
          python build_exe.py
          Compress-Archive -Path "dist\TikTokStreakBot" -DestinationPath "${{ runner.temp }}\TikTokStreakBot-windows.zip" -Force

      - name: Upload Windows ZIP artifact
        uses: actions/upload-artifact@v4
        with:
          name: TikTokStreakBot-windows
          path: ${{ runner.temp }}/TikTokStreakBot-windows.zip
          if-no-files-found: error

  publish-release:
    if: startsWith(github.ref, 'refs/tags/v')
    needs: [build-android, build-windows]
    runs-on: ubuntu-latest
    steps:
      - name: Download Android artifact
        uses: actions/download-artifact@v4
        with:
          name: TikTokStreakBot-android
          path: release-assets

      - name: Download Windows artifact
        uses: actions/download-artifact@v4
        with:
          name: TikTokStreakBot-windows
          path: release-assets

      - name: Create GitHub Release
        uses: softprops/action-gh-release@v2
        with:
          generate_release_notes: true
          files: |
            release-assets/TikTokStreakBot-android.apk
            release-assets/TikTokStreakBot-windows.zip
```

- [ ] **Step 6: Verify Python tests remain unaffected and YAML/XML are well-formed**

Run:
```powershell
python -m pytest tests/ -v
python -c "import xml.etree.ElementTree as ET; [ET.parse(p) for p in ['android/app/src/main/AndroidManifest.xml','android/app/src/main/res/values/strings.xml','android/app/src/main/res/values/themes.xml','android/app/src/main/res/drawable/ic_launcher.xml','android/app/src/main/res/drawable/ic_notification.xml']]; print('XML OK')"
```
Expected: All 65 Python tests PASS and `XML OK`.

- [ ] **Step 7: Commit scaffold and CI workflow**

```bash
git add .gitignore android/ .github/workflows/release.yml
git commit -m "build(android): scaffold Kotlin Compose project and GitHub Releases workflow"
```

---

### Task 2: Data Models, ConfigStore, ActivityLogStore & SessionStore (with Unit Tests)

**Files:**
- Create: `android/app/src/main/java/com/tiktokstreakbot/data/Models.kt`
- Create: `android/app/src/main/java/com/tiktokstreakbot/data/ConfigStore.kt`
- Create: `android/app/src/main/java/com/tiktokstreakbot/data/ActivityLogStore.kt`
- Create: `android/app/src/main/java/com/tiktokstreakbot/data/SessionStore.kt`
- Create: `android/app/src/test/java/com/tiktokstreakbot/data/ConfigStoreTest.kt`
- Create: `android/app/src/test/java/com/tiktokstreakbot/data/ActivityLogStoreTest.kt`

**Interfaces:**
- Consumes: Gradle dependencies from Task 1 (`kotlinx-coroutines-android`, `org.json`, JUnit 4).
- Produces:
  - `com.tiktokstreakbot.data.MessageMode`, `AuthState`, `ScheduleConfig`, `MessagesConfig`, `FriendTarget`, `ConversationSummary`, `AppConfig`, `LogEntry`, `DispatchResult`, `FetchResult`
  - `ConfigStore(configFile: File)` with `configFlow: StateFlow<AppConfig>`, `getConfig()`, `updateSchedule(...)`, `setLastRolloverDoneDay(...)`, `updateMessages(...)`, `getNextMessage(...)`, `mergeFetchedConversations(...)`, `setFriendEnabled(...)`, `recordStreakSent(...)`, `hasPendingStreaksToday(...)`, `getTodaySummary(...)`, `DISALLOWED_PHRASES`, `isValidTimeHHMM(...)`
  - `ActivityLogStore(logFile: File, maxEntries: Int = 500)` with `entries: StateFlow<List<LogEntry>>`, `append(...)`, `clear()`
  - `SessionStateProvider` interface + `SessionStore(context: Context)` implementation

- [ ] **Step 1: Write unit tests for `ConfigStore` and `ActivityLogStore`**

Create `android/app/src/test/java/com/tiktokstreakbot/data/ConfigStoreTest.kt`:

```kotlin
package com.tiktokstreakbot.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.LocalDateTime
import kotlin.random.Random

class ConfigStoreTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun createsDefaultConfigWhenMissing() {
        val file = File(tempFolder.root, "config.json")
        val store = ConfigStore(file)

        val cfg = store.getConfig()
        assertTrue(file.exists())
        assertTrue(cfg.schedule.enabled)
        assertEquals("23:00", cfg.schedule.time)
        assertEquals("00:00", cfg.schedule.rolloverTime)
        assertTrue(cfg.schedule.autoSendOnBoot)
        assertEquals(MessageMode.DEFAULT, cfg.messages.mode)
        assertEquals("🔥", cfg.messages.defaultText)
        assertTrue(cfg.friends.isEmpty())
    }

    @Test
    fun sanitizesDisallowedPhrasesOnLoadAndMerge() {
        val file = File(tempFolder.root, "config.json")
        val store = ConfigStore(file)

        store.mergeFetchedConversations(
            listOf(
                ConversationSummary("u1", "Alice"),
                ConversationSummary("u2", "Bob started following you"),
                ConversationSummary("u3", "You sent a sticker"),
                ConversationSummary("u4", "   ")
            )
        )

        val friends = store.getConfig().friends
        assertEquals(setOf("u1"), friends.keys)
        assertEquals("Alice", friends["u1"]?.name)
    }

    @Test
    fun emptyFetchDoesNotWipeExistingFriends() {
        val file = File(tempFolder.root, "config.json")
        val store = ConfigStore(file)

        store.mergeFetchedConversations(listOf(ConversationSummary("u1", "Alice")))
        store.setFriendEnabled("u1", true)
        store.mergeFetchedConversations(emptyList())

        val friends = store.getConfig().friends
        assertEquals(1, friends.size)
        assertTrue(friends["u1"]?.enabled == true)
    }

    @Test
    fun partialFetchPreservesEnabledFriendsAndMetadata() {
        val file = File(tempFolder.root, "config.json")
        val store = ConfigStore(file)

        store.mergeFetchedConversations(
            listOf(
                ConversationSummary("u1", "Alice"),
                ConversationSummary("u2", "Bob")
            )
        )
        store.setFriendEnabled("u1", true)
        store.recordStreakSent("u1", LocalDateTime.of(2026, 12, 11, 23, 0, 5))

        // Partial fetch only sees u2 (renamed) and new u3; u1 is offscreen
        store.mergeFetchedConversations(
            listOf(
                ConversationSummary("u2", "Bobby"),
                ConversationSummary("u3", "Charlie")
            )
        )

        val reloaded = ConfigStore(file).getConfig().friends
        assertEquals(setOf("u1", "u2", "u3"), reloaded.keys)
        assertTrue(reloaded["u1"]?.enabled == true)
        assertEquals(1, reloaded["u1"]?.streakCount)
        assertEquals("2026-12-11T23:00:05", reloaded["u1"]?.lastSent)
        assertEquals("Bobby", reloaded["u2"]?.name)
        assertFalse(reloaded["u3"]?.enabled == true)
    }

    @Test
    fun messageModesRotateAndPersistSequentialIndex() {
        val file = File(tempFolder.root, "config.json")
        val store = ConfigStore(file)

        assertEquals("🔥", store.getNextMessage())

        store.updateMessages(
            mode = MessageMode.SEQUENTIAL,
            defaultText = "🔥",
            customPool = listOf("Msg 1", "Msg 2")
        )
        assertEquals("Msg 1", store.getNextMessage())
        assertEquals("Msg 2", ConfigStore(file).getNextMessage())
        assertEquals("Msg 1", ConfigStore(file).getNextMessage())

        store.updateMessages(
            mode = MessageMode.RANDOM,
            defaultText = "Fallback",
            customPool = listOf("A", "B")
        )
        val picked = store.getNextMessage(Random(42))
        assertTrue(picked == "A" || picked == "B")
    }

    @Test
    fun tracksPendingStreaksAndTodaySummary() {
        val file = File(tempFolder.root, "config.json")
        val store = ConfigStore(file)

        store.mergeFetchedConversations(
            listOf(
                ConversationSummary("u1", "Alice"),
                ConversationSummary("u2", "Bob"),
                ConversationSummary("u3", "Charlie")
            )
        )
        store.setFriendEnabled("u1", true)
        store.setFriendEnabled("u2", true)

        assertTrue(store.hasPendingStreaksToday("2026-12-11"))
        assertEquals(Triple(0, 2, 2), store.getTodaySummary("2026-12-11"))

        store.recordStreakSent("u1", LocalDateTime.of(2026, 12, 11, 0, 1, 0))
        assertTrue(store.hasPendingStreaksToday("2026-12-11"))
        assertEquals(Triple(1, 2, 1), store.getTodaySummary("2026-12-11"))

        store.recordStreakSent("u2", LocalDateTime.of(2026, 12, 11, 0, 1, 10))
        assertFalse(store.hasPendingStreaksToday("2026-12-11"))
        assertEquals(Triple(2, 2, 0), store.getTodaySummary("2026-12-11"))
    }

    @Test
    fun validates24HourTimeStrings() {
        assertTrue(ConfigStore.isValidTimeHHMM("00:00"))
        assertTrue(ConfigStore.isValidTimeHHMM("23:59"))
        assertFalse(ConfigStore.isValidTimeHHMM("24:00"))
        assertFalse(ConfigStore.isValidTimeHHMM("9:00"))
        assertFalse(ConfigStore.isValidTimeHHMM("12:60"))
        assertFalse(ConfigStore.isValidTimeHHMM("abc"))
    }
}
```

Create `android/app/src/test/java/com/tiktokstreakbot/data/ActivityLogStoreTest.kt`:

```kotlin
package com.tiktokstreakbot.data

import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.LocalDateTime

class ActivityLogStoreTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun persistsAndCapsEntriesAtMaxEntries() {
        val file = File(tempFolder.root, "activity_log.json")
        val store = ActivityLogStore(file, maxEntries = 3)
        val base = LocalDateTime.of(2026, 12, 11, 10, 0, 0)

        store.append("one", base)
        store.append("two", base.plusSeconds(1))
        store.append("three", base.plusSeconds(2))
        store.append("four", base.plusSeconds(3))

        val reloaded = ActivityLogStore(file, maxEntries = 3).entries.value
        assertEquals(3, reloaded.size)
        assertEquals(listOf("two", "three", "four"), reloaded.map { it.message })
    }
}
```

- [ ] **Step 2: Implement `Models.kt`, `ConfigStore.kt`, `ActivityLogStore.kt`, and `SessionStore.kt`**

Create `android/app/src/main/java/com/tiktokstreakbot/data/Models.kt`:

```kotlin
package com.tiktokstreakbot.data

enum class MessageMode(val key: String) {
    DEFAULT("default"),
    RANDOM("random"),
    SEQUENTIAL("sequential");

    companion object {
        fun fromKey(key: String?): MessageMode =
            entries.firstOrNull { it.key.equals(key, ignoreCase = true) } ?: DEFAULT
    }
}

enum class AuthState {
    CONNECTED,
    DISCONNECTED,
    SESSION_EXPIRED
}

data class ScheduleConfig(
    val enabled: Boolean = true,
    val time: String = "23:00",
    val rolloverTime: String = "00:00",
    val autoSendOnBoot: Boolean = true,
    val lastRolloverDoneDay: String? = null
)

data class MessagesConfig(
    val mode: MessageMode = MessageMode.DEFAULT,
    val defaultText: String = "🔥",
    val customPool: List<String> = DEFAULT_POOL,
    val sequentialIndex: Int = 0
) {
    companion object {
        val DEFAULT_POOL = listOf("🔥", "Streak! ⏰", "Daily check-in 👋", "🔥🔥🔥")
    }
}

data class FriendTarget(
    val id: String,
    val name: String,
    val enabled: Boolean = false,
    val lastSent: String? = null,
    val streakCount: Int = 0
)

data class ConversationSummary(
    val id: String,
    val name: String
)

data class AppConfig(
    val version: String = "1.0.0",
    val schedule: ScheduleConfig = ScheduleConfig(),
    val messages: MessagesConfig = MessagesConfig(),
    val friends: Map<String, FriendTarget> = emptyMap()
)

data class LogEntry(
    val timestamp: String,
    val message: String
)

data class DispatchResult(
    val sentCount: Int = 0,
    val failedCount: Int = 0,
    val skippedCount: Int = 0,
    val sessionExpired: Boolean = false,
    val networkError: Boolean = false
)

sealed class FetchResult {
    data class Success(val conversations: List<ConversationSummary>) : FetchResult()
    data object SessionExpired : FetchResult()
    data class Error(val message: String) : FetchResult()
}
```

Create `android/app/src/main/java/com/tiktokstreakbot/data/ConfigStore.kt`:

```kotlin
package com.tiktokstreakbot.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import kotlin.random.Random

class ConfigStore(private val configFile: File) {

    private val lock = Any()
    private val _configFlow = MutableStateFlow(AppConfig())
    val configFlow: StateFlow<AppConfig> = _configFlow.asStateFlow()

    init {
        load()
    }

    fun getConfig(): AppConfig = synchronized(lock) { _configFlow.value }

    fun load(): AppConfig = synchronized(lock) {
        if (!configFile.exists()) {
            val fresh = AppConfig()
            _configFlow.value = fresh
            saveUnlocked(fresh)
            return fresh
        }
        val parsed = try {
            parseJson(JSONObject(configFile.readText(Charsets.UTF_8)))
        } catch (_: Exception) {
            val fresh = AppConfig()
            saveUnlocked(fresh)
            fresh
        }
        val sanitizedFriends = parsed.friends.filterValues { !isDisallowedName(it.name) }
        val result = if (sanitizedFriends.size != parsed.friends.size) {
            parsed.copy(friends = sanitizedFriends).also { saveUnlocked(it) }
        } else {
            parsed
        }
        _configFlow.value = result
        result
    }

    fun updateSchedule(
        enabled: Boolean,
        time: String,
        rolloverTime: String,
        autoSendOnBoot: Boolean
    ) = synchronized(lock) {
        val current = _configFlow.value
        val validTime = if (isValidTimeHHMM(time)) time else current.schedule.time
        val validRollover = if (isValidTimeHHMM(rolloverTime)) rolloverTime else current.schedule.rolloverTime
        val updated = current.copy(
            schedule = current.schedule.copy(
                enabled = enabled,
                time = validTime,
                rolloverTime = validRollover,
                autoSendOnBoot = autoSendOnBoot
            )
        )
        commitUnlocked(updated)
    }

    fun setLastRolloverDoneDay(day: String?) = synchronized(lock) {
        val current = _configFlow.value
        commitUnlocked(
            current.copy(schedule = current.schedule.copy(lastRolloverDoneDay = day))
        )
    }

    fun updateMessages(
        mode: MessageMode,
        defaultText: String,
        customPool: List<String>
    ) = synchronized(lock) {
        val current = _configFlow.value
        val cleanDefault = defaultText.trim().ifEmpty { "🔥" }
        val cleanPool = customPool.map { it.trim() }.filter { it.isNotEmpty() }
            .ifEmpty { listOf(cleanDefault) }
        val updated = current.copy(
            messages = current.messages.copy(
                mode = mode,
                defaultText = cleanDefault,
                customPool = cleanPool,
                sequentialIndex = current.messages.sequentialIndex % cleanPool.size
            )
        )
        commitUnlocked(updated)
    }

    fun getNextMessage(random: Random = Random.Default): String = synchronized(lock) {
        val current = _configFlow.value
        val msgCfg = current.messages
        return when (msgCfg.mode) {
            MessageMode.DEFAULT -> msgCfg.defaultText.ifBlank { "🔥" }
            MessageMode.RANDOM -> {
                val pool = msgCfg.customPool.filter { it.isNotBlank() }
                if (pool.isEmpty()) msgCfg.defaultText.ifBlank { "🔥" }
                else pool[random.nextInt(pool.size)]
            }
            MessageMode.SEQUENTIAL -> {
                val pool = msgCfg.customPool.filter { it.isNotBlank() }
                if (pool.isEmpty()) return msgCfg.defaultText.ifBlank { "🔥" }
                val idx = msgCfg.sequentialIndex.coerceAtLeast(0) % pool.size
                val selected = pool[idx]
                val nextIdx = (idx + 1) % pool.size
                commitUnlocked(
                    current.copy(messages = msgCfg.copy(sequentialIndex = nextIdx))
                )
                selected
            }
        }
    }

    fun mergeFetchedConversations(conversations: List<ConversationSummary>) = synchronized(lock) {
        if (conversations.isEmpty()) return
        val current = _configFlow.value
        val existing = current.friends
        val merged = LinkedHashMap<String, FriendTarget>()

        // Preserve existing enabled friends even if omitted from a partial scrape
        for ((uid, info) in existing) {
            if (info.enabled && !isDisallowedName(info.name)) {
                merged[uid] = info
            }
        }

        for (conv in conversations) {
            val cleanName = conv.name.trim()
            if (conv.id.isBlank() || isDisallowedName(cleanName)) continue
            val prev = existing[conv.id]
            merged[conv.id] = if (prev != null) {
                prev.copy(name = cleanName)
            } else {
                FriendTarget(id = conv.id, name = cleanName, enabled = false)
            }
        }

        if (merged.isNotEmpty()) {
            commitUnlocked(current.copy(friends = merged))
        }
    }

    fun setFriendEnabled(userId: String, enabled: Boolean) = synchronized(lock) {
        val current = _configFlow.value
        val existing = current.friends[userId] ?: return
        val updatedFriends = LinkedHashMap(current.friends)
        updatedFriends[userId] = existing.copy(enabled = enabled)
        commitUnlocked(current.copy(friends = updatedFriends))
    }

    fun recordStreakSent(userId: String, now: LocalDateTime = LocalDateTime.now()) = synchronized(lock) {
        val current = _configFlow.value
        val existing = current.friends[userId] ?: return
        val updatedFriends = LinkedHashMap(current.friends)
        updatedFriends[userId] = existing.copy(
            lastSent = now.format(DateTimeFormatter.ISO_LOCAL_DATE_TIME),
            streakCount = existing.streakCount + 1
        )
        commitUnlocked(current.copy(friends = updatedFriends))
    }

    fun hasPendingStreaksToday(todayDateStr: String): Boolean = synchronized(lock) {
        _configFlow.value.friends.values.any { target ->
            target.enabled && !(target.lastSent ?: "").startsWith(todayDateStr)
        }
    }

    fun getTodaySummary(todayDateStr: String): Triple<Int, Int, Int> = synchronized(lock) {
        val enabled = _configFlow.value.friends.values.filter { it.enabled }
        val sent = enabled.count { (it.lastSent ?: "").startsWith(todayDateStr) }
        val pending = enabled.size - sent
        Triple(sent, enabled.size, pending)
    }

    private fun commitUnlocked(updated: AppConfig) {
        _configFlow.value = updated
        saveUnlocked(updated)
    }

    private fun saveUnlocked(config: AppConfig) {
        configFile.parentFile?.mkdirs()
        val tmpFile = File(configFile.parentFile, "${configFile.name}.tmp")
        tmpFile.writeText(toJson(config).toString(2), Charsets.UTF_8)
        if (!tmpFile.renameTo(configFile)) {
            configFile.writeText(toJson(config).toString(2), Charsets.UTF_8)
            tmpFile.delete()
        }
    }

    private fun parseJson(root: JSONObject): AppConfig {
        val scheduleObj = root.optJSONObject("schedule") ?: JSONObject()
        val schedule = ScheduleConfig(
            enabled = scheduleObj.optBoolean("enabled", true),
            time = scheduleObj.optString("time", "23:00").takeIf(::isValidTimeHHMM) ?: "23:00",
            rolloverTime = scheduleObj.optString("rollover_time", "00:00").takeIf(::isValidTimeHHMM) ?: "00:00",
            autoSendOnBoot = scheduleObj.optBoolean("auto_send_on_boot", true),
            lastRolloverDoneDay = scheduleObj.optString("last_rollover_done_day", "").ifBlank { null }
        )

        val msgObj = root.optJSONObject("messages") ?: JSONObject()
        val poolArr = msgObj.optJSONArray("custom_pool")
        val pool = if (poolArr != null && poolArr.length() > 0) {
            (0 until poolArr.length()).mapNotNull { idx ->
                poolArr.optString(idx, "").trim().ifEmpty { null }
            }.ifEmpty { MessagesConfig.DEFAULT_POOL }
        } else {
            MessagesConfig.DEFAULT_POOL
        }
        val messages = MessagesConfig(
            mode = MessageMode.fromKey(msgObj.optString("mode", "default")),
            defaultText = msgObj.optString("default_text", "🔥").ifBlank { "🔥" },
            customPool = pool,
            sequentialIndex = msgObj.optInt("sequential_index", 0).coerceAtLeast(0)
        )

        val friendsRoot = root.optJSONObject("friends") ?: JSONObject()
        val selectedObj = friendsRoot.optJSONObject("selected") ?: JSONObject()
        val friends = LinkedHashMap<String, FriendTarget>()
        val keys = selectedObj.keys()
        while (keys.hasNext()) {
            val uid = keys.next()
            val item = selectedObj.optJSONObject(uid) ?: continue
            friends[uid] = FriendTarget(
                id = uid,
                name = item.optString("name", uid).trim(),
                enabled = item.optBoolean("enabled", false),
                lastSent = item.optString("last_sent", "").ifBlank { null },
                streakCount = item.optInt("streak_count", 0)
            )
        }

        return AppConfig(
            version = root.optString("version", "1.0.0"),
            schedule = schedule,
            messages = messages,
            friends = friends
        )
    }

    private fun toJson(config: AppConfig): JSONObject {
        val scheduleObj = JSONObject().apply {
            put("enabled", config.schedule.enabled)
            put("time", config.schedule.time)
            put("rollover_time", config.schedule.rolloverTime)
            put("auto_send_on_boot", config.schedule.autoSendOnBoot)
            put("last_rollover_done_day", config.schedule.lastRolloverDoneDay ?: JSONObject.NULL)
        }

        val poolArr = JSONArray().apply {
            config.messages.customPool.forEach { put(it) }
        }
        val messagesObj = JSONObject().apply {
            put("mode", config.messages.mode.key)
            put("default_text", config.messages.defaultText)
            put("custom_pool", poolArr)
            put("sequential_index", config.messages.sequentialIndex)
        }

        val selectedObj = JSONObject()
        for ((uid, friend) in config.friends) {
            selectedObj.put(
                uid,
                JSONObject().apply {
                    put("name", friend.name)
                    put("enabled", friend.enabled)
                    put("last_sent", friend.lastSent ?: JSONObject.NULL)
                    put("streak_count", friend.streakCount)
                }
            )
        }
        val friendsObj = JSONObject().apply {
            put("selected", selectedObj)
        }

        return JSONObject().apply {
            put("version", config.version)
            put("schedule", scheduleObj)
            put("messages", messagesObj)
            put("friends", friendsObj)
        }
    }

    companion object {
        private val TIME_REGEX = Regex("^([01]\\d|2[0-3]):[0-5]\\d$")

        val DISALLOWED_PHRASES = listOf(
            "started following you",
            "liked your video",
            "mentioned you",
            "commented on",
            "system notifications",
            "you shared a video",
            "shared a video",
            "deleted a message",
            "sent a sticker",
            "you sent a sticker",
            "sent a photo",
            "sent an audio",
            "this message type isn’t supported",
            "this message type isn't supported",
            "download tiktok app to view this message",
            "left the group",
            "damn it worked"
        )

        fun isDisallowedName(name: String): Boolean {
            val trimmed = name.trim()
            if (trimmed.isEmpty()) return true
            val lower = trimmed.lowercase()
            return DISALLOWED_PHRASES.any { lower.contains(it) }
        }

        fun isValidTimeHHMM(value: String): Boolean = TIME_REGEX.matches(value.trim())
    }
}
```

Create `android/app/src/main/java/com/tiktokstreakbot/data/ActivityLogStore.kt`:

```kotlin
package com.tiktokstreakbot.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

class ActivityLogStore(
    private val logFile: File,
    private val maxEntries: Int = 500
) {
    private val lock = Any()
    private val timeFormatter = DateTimeFormatter.ofPattern("MM-dd HH:mm:ss")
    private val _entries = MutableStateFlow<List<LogEntry>>(emptyList())
    val entries: StateFlow<List<LogEntry>> = _entries.asStateFlow()

    init {
        load()
    }

    private fun load() = synchronized(lock) {
        if (!logFile.exists()) {
            _entries.value = emptyList()
            return
        }
        val list = try {
            val arr = JSONArray(logFile.readText(Charsets.UTF_8))
            (0 until arr.length()).mapNotNull { i ->
                val obj = arr.optJSONObject(i) ?: return@mapNotNull null
                LogEntry(
                    timestamp = obj.optString("timestamp", ""),
                    message = obj.optString("message", "")
                )
            }.takeLast(maxEntries)
        } catch (_: Exception) {
            emptyList()
        }
        _entries.value = list
    }

    fun append(message: String, now: LocalDateTime = LocalDateTime.now()) = synchronized(lock) {
        val entry = LogEntry(
            timestamp = now.format(timeFormatter),
            message = message
        )
        val updated = (_entries.value + entry).takeLast(maxEntries)
        _entries.value = updated
        persistUnlocked(updated)
    }

    fun clear() = synchronized(lock) {
        _entries.value = emptyList()
        persistUnlocked(emptyList())
    }

    private fun persistUnlocked(list: List<LogEntry>) {
        logFile.parentFile?.mkdirs()
        val arr = JSONArray()
        for (item in list) {
            arr.put(
                JSONObject().apply {
                    put("timestamp", item.timestamp)
                    put("message", item.message)
                }
            )
        }
        val tmp = File(logFile.parentFile, "${logFile.name}.tmp")
        tmp.writeText(arr.toString(), Charsets.UTF_8)
        if (!tmp.renameTo(logFile)) {
            logFile.writeText(arr.toString(), Charsets.UTF_8)
            tmp.delete()
        }
    }
}
```

Create `android/app/src/main/java/com/tiktokstreakbot/data/SessionStore.kt`:

```kotlin
package com.tiktokstreakbot.data

import android.content.Context
import android.webkit.CookieManager
import android.webkit.WebStorage
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

interface SessionStateProvider {
    val authState: StateFlow<AuthState>
    fun refreshAuthState(): AuthState
    fun markSessionExpired()
    fun markAuthenticated()
    fun clearSession()
}

class SessionStore(context: Context) : SessionStateProvider {

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val _authState = MutableStateFlow(computeAuthState())
    override val authState: StateFlow<AuthState> = _authState.asStateFlow()

    override fun refreshAuthState(): AuthState {
        val state = computeAuthState()
        _authState.value = state
        return state
    }

    override fun markSessionExpired() {
        prefs.edit().putBoolean(KEY_SESSION_EXPIRED, true).apply()
        _authState.value = AuthState.SESSION_EXPIRED
    }

    override fun markAuthenticated() {
        prefs.edit().putBoolean(KEY_SESSION_EXPIRED, false).apply()
        runCatching { CookieManager.getInstance().flush() }
        _authState.value = AuthState.CONNECTED
    }

    override fun clearSession() {
        prefs.edit().putBoolean(KEY_SESSION_EXPIRED, false).apply()
        runCatching {
            val cm = CookieManager.getInstance()
            cm.removeAllCookies(null)
            cm.flush()
        }
        runCatching { WebStorage.getInstance().deleteAllData() }
        _authState.value = AuthState.DISCONNECTED
    }

    private fun computeAuthState(): AuthState {
        if (prefs.getBoolean(KEY_SESSION_EXPIRED, false)) {
            return AuthState.SESSION_EXPIRED
        }
        val cookies = runCatching {
            CookieManager.getInstance().getCookie("https://www.tiktok.com")
        }.getOrNull().orEmpty()

        val hasSessionToken = cookies.contains("sessionid=") ||
            cookies.contains("sessionid_ss=") ||
            cookies.contains("sid_tt=") ||
            cookies.contains("uid_tt=")

        return if (hasSessionToken) AuthState.CONNECTED else AuthState.DISCONNECTED
    }

    companion object {
        private const val PREFS_NAME = "tiktok_streak_session"
        private const val KEY_SESSION_EXPIRED = "session_expired"
    }
}
```

- [ ] **Step 3: Commit data layer and unit tests**

```bash
git add android/app/src/main/java/com/tiktokstreakbot/data/ android/app/src/test/java/com/tiktokstreakbot/data/
git commit -m "feat(android): add ConfigStore, ActivityLogStore, SessionStore and JVM unit tests"
```

---

### Task 3: TikTok DOM Scripts, JSON Parsers & Offscreen WebView Engine (with Unit Tests)

**Files:**
- Create: `android/app/src/main/java/com/tiktokstreakbot/engine/TikTokDomScripts.kt`
- Create: `android/app/src/main/java/com/tiktokstreakbot/engine/DomScriptParser.kt`
- Create: `android/app/src/main/java/com/tiktokstreakbot/engine/TikTokWebViewEngine.kt`
- Create: `android/app/src/test/java/com/tiktokstreakbot/engine/DomScriptParserTest.kt`

**Interfaces:**
- Consumes: `ConfigStore`, `SessionStateProvider`, `ConversationSummary`, `DispatchResult`, `FetchResult`, `MessageMode` from Task 2.
- Produces:
  - `TikTokDomScripts` (`TIKTOK_MESSAGES_URL`, `DESKTOP_USER_AGENT`, `SCRIPT_CHECK_LOGIN_STATE`, `SCRIPT_SCRAPE_CONVERSATIONS`, `scriptScrollConversationList`, `scriptResetConversationScroll`, `scriptSelectConversation`, `scriptTypeAndSend`, `SCRIPT_VERIFY_INPUT_CLEARED`)
  - `DomScriptParser` (`unquoteJsEvalResult`, `parseLoginCheck`, `parseConversationsJson`, `parseSelectResult`, `parseTypeAndSendResult`, `parseInputClearedResult`)
  - `interface StreakEngine` (`fetchConversations`, `dispatchStreaks`, `sendTestMessage`)
  - `class TikTokWebViewEngine(appContext: Context, configStore: ConfigStore, sessionStore: SessionStateProvider) : StreakEngine`

- [ ] **Step 1: Write JVM unit tests for `DomScriptParser`**

Create `android/app/src/test/java/com/tiktokstreakbot/engine/DomScriptParserTest.kt`:

```kotlin
package com.tiktokstreakbot.engine

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DomScriptParserTest {

    @Test
    fun unquotesChromiumEvaluateJavascriptStringResult() {
        val inner = """{"onLoginPage":false,"hasPositiveSignal":true}"""
        val chromiumQuoted = JSONObject.quote(inner)
        val parsed = DomScriptParser.parseLoginCheck(chromiumQuoted)

        assertFalse(parsed.onLoginPage)
        assertTrue(parsed.hasPositiveSignal)
    }

    @Test
    fun parsesAndFiltersScrapedConversations() {
        val rawJson = """
            [
              {"id":"conv_1","name":"Alice","preview":"🔥","rawText":"Alice 🔥"},
              {"id":"conv_2","name":"Bob","preview":"Bob","rawText":"Bob"},
              {"id":"conv_3","name":"Carol","preview":"Hey","rawText":"Carol liked your video"},
              {"id":"","name":"Dave 🔥","preview":"hi","rawText":"Dave 🔥 hi"},
              {"id":"conv_1","name":"Alice Duplicate","preview":"yo","rawText":"Alice Duplicate yo"},
              {"id":"conv_4","name":"You sent a sticker","preview":"x","rawText":"You sent a sticker"}
            ]
        """.trimIndent()

        val result = DomScriptParser.parseConversationsJson(JSONObject.quote(rawJson))

        assertEquals(2, result.size)
        assertEquals("conv_1", result[0].id)
        assertEquals("Alice", result[0].name)
        assertEquals("chat_dave", result[1].id)
        assertEquals("Dave 🔥", result[1].name)
    }

    @Test
    fun parsesSelectTypeAndClearResultsSafely() {
        assertTrue(DomScriptParser.parseSelectResult(JSONObject.quote("""{"found":true}""")))
        assertFalse(DomScriptParser.parseSelectResult("null"))

        val typed = DomScriptParser.parseTypeAndSendResult(
            JSONObject.quote("""{"ok":true,"detail":"enter+button"}""")
        )
        assertTrue(typed.ok)
        assertEquals("enter+button", typed.detail)

        assertTrue(DomScriptParser.parseInputClearedResult(JSONObject.quote("""{"cleared":true}""")))
        assertFalse(DomScriptParser.parseInputClearedResult(JSONObject.quote("""{"cleared":false}""")))
    }
}
```

- [ ] **Step 2: Implement `TikTokDomScripts.kt`, `DomScriptParser.kt`, and `TikTokWebViewEngine.kt`**

Create `android/app/src/main/java/com/tiktokstreakbot/engine/TikTokDomScripts.kt`:

```kotlin
package com.tiktokstreakbot.engine

import org.json.JSONObject

object TikTokDomScripts {
    const val TIKTOK_MESSAGES_URL = "https://www.tiktok.com/messages"
    const val DESKTOP_USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

    val SCRIPT_CHECK_LOGIN_STATE = """
        (function() {
            var href = (window.location && window.location.href ? window.location.href : '').toLowerCase();
            var onLogin = href.indexOf('login') !== -1;
            var sel = "header a[href*='@'], [data-e2e='profile-icon'], div[data-e2e='chat-item'], [data-e2e='dm-new-conversation-item'], div[class*='DivItemContainer'], [data-e2e='inbox-icon']";
            var el = document.querySelector(sel);
            var visible = false;
            if (el) {
                var r = el.getBoundingClientRect();
                visible = (r.width > 0 && r.height > 0);
            }
            return JSON.stringify({ onLoginPage: onLogin, hasPositiveSignal: !onLogin && visible });
        })();
    """.trimIndent()

    val SCRIPT_HAS_CONVERSATION_LIST = """
        (function() {
            var el = document.querySelector("[data-e2e='dm-new-conversation-item'], [data-e2e='chat-item'], div[class*='DivItemContainer']");
            return JSON.stringify({ ready: !!el });
        })();
    """.trimIndent()

    val SCRIPT_SCRAPE_CONVERSATIONS = """
        (function() {
            var items = document.querySelectorAll("[data-e2e='dm-new-conversation-item'], [data-e2e='chat-item']");
            var nickSel = "[data-e2e='dm-new-conversation-nickname'] [class*='SpanNicknameText'], [data-e2e='dm-new-conversation-nickname'], [class*='SpanNicknameText'], [class*='PInfoNickname'], [data-e2e='chat-item-name']";
            var previewSel = "[class*='SpanInfoExtract'], [class*='InfoExtract'], [data-e2e='conversation-extract']";
            var out = [];
            for (var i = 0; i < items.length; i++) {
                var item = items[i];
                var nickEl = item.querySelector(nickSel);
                var name = nickEl ? (nickEl.textContent || nickEl.innerText || '').trim() : '';
                var prevEl = item.querySelector(previewSel);
                var preview = (prevEl && prevEl !== nickEl) ? (prevEl.textContent || prevEl.innerText || '').trim() : '';
                var rawText = (item.innerText || item.textContent || '').trim();
                var convId = item.getAttribute('data-conv-id') || '';
                out.push({ id: convId, name: name, preview: preview, rawText: rawText });
            }
            return JSON.stringify(out);
        })();
    """.trimIndent()

    fun scriptScrollConversationList(stepPx: Int = 350): String = """
        (function() {
            var firstItem = document.querySelector("div[class*='DivItemContainer']");
            var list = document.querySelector("[data-e2e='dm-new-conversation-list']") ||
                       document.querySelector("[data-e2e='chat-list']") ||
                       (firstItem ? firstItem.parentElement : null);
            if (list) {
                list.scrollTop += $stepPx;
            } else {
                window.scrollBy(0, $stepPx);
            }
            return JSON.stringify({ scrolled: true });
        })();
    """.trimIndent()

    fun scriptResetConversationScroll(): String = """
        (function() {
            var firstItem = document.querySelector("div[class*='DivItemContainer']");
            var list = document.querySelector("[data-e2e='dm-new-conversation-list']") ||
                       document.querySelector("[data-e2e='chat-list']") ||
                       (firstItem ? firstItem.parentElement : null);
            if (list) list.scrollTop = 0;
            return JSON.stringify({ reset: true });
        })();
    """.trimIndent()

    fun scriptSelectConversation(userId: String, name: String): String {
        val quotedId = JSONObject.quote(userId)
        val quotedName = JSONObject.quote(name)
        return """
            (function() {
                var uid = $quotedId;
                var targetName = $quotedName;
                var itemSel = "[data-e2e='dm-new-conversation-item'], [data-e2e='chat-item'], div[class*='DivItemContainer']";
                var nickSel = "[data-e2e='dm-new-conversation-nickname'], [class*='SpanNicknameText'], [class*='PInfoNickname'], [data-e2e='chat-item-name']";

                function clickIfVisible(el) {
                    if (!el) return false;
                    var r = el.getBoundingClientRect();
                    if (r.width <= 0 || r.height <= 0) return false;
                    el.scrollIntoView({ block: 'center' });
                    el.click();
                    return true;
                }

                if (uid) {
                    var allByAttr = document.querySelectorAll('[data-conv-id]');
                    for (var k = 0; k < allByAttr.length; k++) {
                        if (allByAttr[k].getAttribute('data-conv-id') === uid && clickIfVisible(allByAttr[k])) {
                            return JSON.stringify({ found: true });
                        }
                    }
                }

                if (targetName) {
                    var items = document.querySelectorAll(itemSel);
                    for (var i = 0; i < items.length; i++) {
                        var nick = items[i].querySelector(nickSel);
                        var txt = nick ? (nick.textContent || nick.innerText || '').trim() : '';
                        if (txt && txt.indexOf(targetName) !== -1 && clickIfVisible(items[i])) {
                            return JSON.stringify({ found: true });
                        }
                    }
                    for (var j = 0; j < items.length; j++) {
                        var raw = (items[j].innerText || items[j].textContent || '').trim();
                        if (raw.indexOf(targetName) !== -1 && clickIfVisible(items[j])) {
                            return JSON.stringify({ found: true });
                        }
                    }
                }
                return JSON.stringify({ found: false });
            })();
        """.trimIndent()
    }

    fun scriptTypeAndSend(message: String): String {
        val quotedMsg = JSONObject.quote(message)
        return """
            (function() {
                var msg = $quotedMsg;
                var box = document.querySelector("div[data-e2e='dm-new-input-editor'] div[contenteditable='true']") ||
                          document.querySelector("div[data-e2e='chat-input'] div[contenteditable='true']") ||
                          document.querySelector("div[data-e2e='chat-input']") ||
                          document.querySelector("div[contenteditable='true']");
                if (!box) {
                    return JSON.stringify({ ok: false, detail: "input-not-found" });
                }
                box.focus();
                try {
                    var range = document.createRange();
                    range.selectNodeContents(box);
                    var sel = window.getSelection();
                    sel.removeAllRanges();
                    sel.addRange(range);
                    document.execCommand('delete', false, null);
                } catch (e) {}

                var inserted = false;
                try {
                    inserted = document.execCommand('insertText', false, msg);
                } catch (e) {}

                var currentText = (box.innerText || box.textContent || '').trim();
                if (!inserted || currentText.length === 0) {
                    try {
                        var bi = new InputEvent('beforeinput', {
                            inputType: 'insertText',
                            data: msg,
                            bubbles: true,
                            cancelable: true
                        });
                        box.dispatchEvent(bi);
                    } catch (e) {}
                    if ((box.innerText || box.textContent || '').trim().length === 0) {
                        box.textContent = msg;
                    }
                    try {
                        var inp = new InputEvent('input', {
                            inputType: 'insertText',
                            data: msg,
                            bubbles: true
                        });
                        box.dispatchEvent(inp);
                    } catch (e) {}
                }

                var enterDown = new KeyboardEvent('keydown', {
                    key: 'Enter',
                    code: 'Enter',
                    keyCode: 13,
                    which: 13,
                    bubbles: true,
                    cancelable: true
                });
                box.dispatchEvent(enterDown);
                var enterUp = new KeyboardEvent('keyup', {
                    key: 'Enter',
                    code: 'Enter',
                    keyCode: 13,
                    which: 13,
                    bubbles: true
                });
                box.dispatchEvent(enterUp);

                var sendBtn = document.querySelector("[data-e2e='dm-new-send-button'], [data-e2e='message-send-button'], button[aria-label*='Send']");
                var clickedBtn = false;
                if (sendBtn && (box.innerText || box.textContent || '').trim().length > 0) {
                    sendBtn.click();
                    clickedBtn = true;
                }
                return JSON.stringify({ ok: true, detail: clickedBtn ? "enter+button" : "enter" });
            })();
        """.trimIndent()
    }

    val SCRIPT_VERIFY_INPUT_CLEARED = """
        (function() {
            var box = document.querySelector("div[data-e2e='dm-new-input-editor'] div[contenteditable='true']") ||
                      document.querySelector("div[data-e2e='chat-input'] div[contenteditable='true']") ||
                      document.querySelector("div[data-e2e='chat-input']") ||
                      document.querySelector("div[contenteditable='true']");
            if (!box) return JSON.stringify({ cleared: false });
            var txt = (box.innerText || box.textContent || '').replace(/\u200B/g, '').trim();
            return JSON.stringify({ cleared: txt.length === 0 });
        })();
    """.trimIndent()
}
```

Create `android/app/src/main/java/com/tiktokstreakbot/engine/DomScriptParser.kt`:

```kotlin
package com.tiktokstreakbot.engine

import com.tiktokstreakbot.data.ConfigStore
import com.tiktokstreakbot.data.ConversationSummary
import org.json.JSONArray
import org.json.JSONObject

object DomScriptParser {

    data class LoginCheckResult(
        val onLoginPage: Boolean,
        val hasPositiveSignal: Boolean
    )

    data class ActionBoolResult(
        val ok: Boolean,
        val detail: String = ""
    )

    private val NOTIFICATION_ACTIVITY_PHRASES = listOf(
        "started following you",
        "liked your video",
        "mentioned you",
        "commented on",
        "system notifications"
    )

    fun unquoteJsEvalResult(raw: String?): String {
        if (raw.isNullOrBlank() || raw == "null") return ""
        val trimmed = raw.trim()
        if (trimmed.startsWith("\"") && trimmed.endsWith("\"")) {
            return try {
                JSONArray("[$trimmed]").getString(0)
            } catch (_: Exception) {
                trimmed.removeSurrounding("\"")
            }
        }
        return trimmed
    }

    fun parseLoginCheck(rawEvalResult: String?): LoginCheckResult {
        val text = unquoteJsEvalResult(rawEvalResult)
        if (text.isBlank()) return LoginCheckResult(onLoginPage = false, hasPositiveSignal = false)
        return try {
            val obj = JSONObject(text)
            LoginCheckResult(
                onLoginPage = obj.optBoolean("onLoginPage", false),
                hasPositiveSignal = obj.optBoolean("hasPositiveSignal", false)
            )
        } catch (_: Exception) {
            LoginCheckResult(onLoginPage = false, hasPositiveSignal = false)
        }
    }

    fun parseReadyCheck(rawEvalResult: String?): Boolean {
        val text = unquoteJsEvalResult(rawEvalResult)
        if (text.isBlank()) return false
        return runCatching { JSONObject(text).optBoolean("ready", false) }.getOrDefault(false)
    }

    fun parseConversationsJson(rawEvalResult: String?): List<ConversationSummary> {
        val text = unquoteJsEvalResult(rawEvalResult)
        if (text.isBlank()) return emptyList()
        val arr = try {
            JSONArray(text)
        } catch (_: Exception) {
            return emptyList()
        }

        val seenIds = HashSet<String>()
        val results = ArrayList<ConversationSummary>()

        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val rawLower = obj.optString("rawText", "").lowercase()
            if (NOTIFICATION_ACTIVITY_PHRASES.any { rawLower.contains(it) }) {
                continue
            }

            val name = obj.optString("name", "").trim()
            if (name.isEmpty() || ConfigStore.isDisallowedName(name)) {
                continue
            }

            val preview = obj.optString("preview", "").trim()
            if (preview.isNotEmpty() && name == preview) {
                continue
            }

            val attrId = obj.optString("id", "").trim()
            val convId = if (attrId.isNotEmpty()) {
                attrId
            } else {
                val slug = name.lowercase().replace(Regex("[^a-z0-9]+"), "_").trim('_')
                if (slug.isNotEmpty()) "chat_$slug" else "contact_$i"
            }

            if (seenIds.add(convId)) {
                results.add(ConversationSummary(id = convId, name = name))
            }
        }
        return results
    }

    fun parseSelectResult(rawEvalResult: String?): Boolean {
        val text = unquoteJsEvalResult(rawEvalResult)
        if (text.isBlank()) return false
        return runCatching { JSONObject(text).optBoolean("found", false) }.getOrDefault(false)
    }

    fun parseTypeAndSendResult(rawEvalResult: String?): ActionBoolResult {
        val text = unquoteJsEvalResult(rawEvalResult)
        if (text.isBlank()) return ActionBoolResult(false, "empty-eval")
        return try {
            val obj = JSONObject(text)
            ActionBoolResult(
                ok = obj.optBoolean("ok", false),
                detail = obj.optString("detail", "")
            )
        } catch (_: Exception) {
            ActionBoolResult(false, "parse-error")
        }
    }

    fun parseInputClearedResult(rawEvalResult: String?): Boolean {
        val text = unquoteJsEvalResult(rawEvalResult)
        if (text.isBlank()) return false
        return runCatching { JSONObject(text).optBoolean("cleared", false) }.getOrDefault(false)
    }
}
```

Create `android/app/src/main/java/com/tiktokstreakbot/engine/TikTokWebViewEngine.kt`:

```kotlin
package com.tiktokstreakbot.engine

import android.annotation.SuppressLint
import android.content.Context
import android.view.View
import android.webkit.CookieManager
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import com.tiktokstreakbot.data.ConfigStore
import com.tiktokstreakbot.data.DispatchResult
import com.tiktokstreakbot.data.FetchResult
import com.tiktokstreakbot.data.MessageMode
import com.tiktokstreakbot.data.SessionStateProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import kotlin.coroutines.resume

interface StreakEngine {
    suspend fun fetchConversations(onLog: (String) -> Unit): FetchResult
    suspend fun dispatchStreaks(force: Boolean, onLog: (String) -> Unit): DispatchResult
    suspend fun sendTestMessage(userId: String, name: String, message: String, onLog: (String) -> Unit): Boolean
}

class TikTokWebViewEngine(
    private val appContext: Context,
    private val configStore: ConfigStore,
    private val sessionStore: SessionStateProvider
) : StreakEngine {

    override suspend fun fetchConversations(onLog: (String) -> Unit): FetchResult =
        withOffscreenWebView { webView ->
            onLog("Loading TikTok inbox...")
            val loaded = loadMessagesPage(webView)
            if (!loaded) {
                onLog("✗ Failed to load TikTok messages page (timeout or network error).")
                return@withOffscreenWebView FetchResult.Error("Page load failed")
            }

            if (isRedirectedToLogin(webView)) {
                sessionStore.markSessionExpired()
                onLog("✗ TikTok session expired. Tap RE-LOGIN to sign in again.")
                return@withOffscreenWebView FetchResult.SessionExpired
            }

            sessionStore.markAuthenticated()
            waitForConversationList(webView)
            val raw = evalJs(webView, TikTokDomScripts.SCRIPT_SCRAPE_CONVERSATIONS)
            val list = DomScriptParser.parseConversationsJson(raw)
            if (list.isEmpty()) {
                onLog("Inbox returned 0 chats — keeping existing friend list intact.")
            } else {
                configStore.mergeFetchedConversations(list)
                onLog("✓ Synced ${list.size} conversation(s) from TikTok inbox.")
            }
            FetchResult.Success(list)
        }

    override suspend fun dispatchStreaks(
        force: Boolean,
        onLog: (String) -> Unit
    ): DispatchResult {
        val cfg = configStore.getConfig()
        val enabled = cfg.friends.values.filter { it.enabled }
        if (enabled.isEmpty()) {
            onLog("No friends selected. Enable friends in the FRIENDS tab.")
            return DispatchResult()
        }

        val today = LocalDate.now().format(DateTimeFormatter.ISO_LOCAL_DATE)
        val pending = if (force) {
            enabled
        } else {
            enabled.filter { !(it.lastSent ?: "").startsWith(today) }
        }
        if (pending.isEmpty()) {
            onLog("All ${enabled.size} selected friend(s) already received streaks today.")
            return DispatchResult(skippedCount = enabled.size)
        }

        val isSequential = cfg.messages.mode == MessageMode.SEQUENTIAL
        val batchSequentialMsg = if (isSequential) configStore.getNextMessage() else null

        return withOffscreenWebView { webView ->
            val loaded = loadMessagesPage(webView)
            if (!loaded) {
                onLog("✗ Network/timeout loading TikTok messages page.")
                return@withOffscreenWebView DispatchResult(networkError = true)
            }

            if (isRedirectedToLogin(webView)) {
                sessionStore.markSessionExpired()
                onLog("✗ TikTok session expired. Redirected to login — tap RE-LOGIN.")
                return@withOffscreenWebView DispatchResult(sessionExpired = true)
            }

            sessionStore.markAuthenticated()
            waitForConversationList(webView)

            var sent = 0
            var failed = 0
            val skipped = enabled.size - pending.size

            for (target in pending) {
                val msg = batchSequentialMsg ?: configStore.getNextMessage()
                onLog("Sending '$msg' to ${target.name}...")

                val selected = findAndClickConversation(webView, target.id, target.name)
                if (!selected) {
                    failed++
                    onLog("✗ Could not find chat item for ${target.name}")
                    continue
                }

                delay(600)
                val sendRes = DomScriptParser.parseTypeAndSendResult(
                    evalJs(webView, TikTokDomScripts.scriptTypeAndSend(msg))
                )
                if (!sendRes.ok) {
                    failed++
                    onLog("✗ Composer failed for ${target.name} (${sendRes.detail})")
                    continue
                }

                delay(1200)
                val cleared = DomScriptParser.parseInputClearedResult(
                    evalJs(webView, TikTokDomScripts.SCRIPT_VERIFY_INPUT_CLEARED)
                )
                if (cleared) {
                    configStore.recordStreakSent(target.id)
                    sent++
                    onLog("✓ Sent streak to ${target.name}")
                } else {
                    failed++
                    onLog("✗ Message did not clear composer for ${target.name}; will retry.")
                }
            }

            DispatchResult(
                sentCount = sent,
                failedCount = failed,
                skippedCount = skipped,
                sessionExpired = false,
                networkError = false
            )
        }
    }

    override suspend fun sendTestMessage(
        userId: String,
        name: String,
        message: String,
        onLog: (String) -> Unit
    ): Boolean = withOffscreenWebView { webView ->
        val label = name.ifBlank { userId }
        onLog("[TEST] Preparing test message '$message' to $label...")

        val loaded = loadMessagesPage(webView)
        if (!loaded) {
            onLog("[TEST] ✗ Failed loading TikTok messages page.")
            return@withOffscreenWebView false
        }

        if (isRedirectedToLogin(webView)) {
            sessionStore.markSessionExpired()
            onLog("[TEST] ✗ Session expired. Tap RE-LOGIN to authenticate.")
            return@withOffscreenWebView false
        }

        sessionStore.markAuthenticated()
        waitForConversationList(webView)

        val selected = findAndClickConversation(webView, userId, label)
        if (!selected) {
            onLog("[TEST] ✗ Could not find conversation for $label")
            return@withOffscreenWebView false
        }

        delay(600)
        val typed = DomScriptParser.parseTypeAndSendResult(
            evalJs(webView, TikTokDomScripts.scriptTypeAndSend(message))
        )
        if (!typed.ok) {
            onLog("[TEST] ✗ Could not type/send message (${typed.detail})")
            return@withOffscreenWebView false
        }

        delay(1200)
        val cleared = DomScriptParser.parseInputClearedResult(
            evalJs(webView, TikTokDomScripts.SCRIPT_VERIFY_INPUT_CLEARED)
        )
        if (cleared) {
            configStore.recordStreakSent(userId)
            onLog("[TEST] ✓ Test message sent to $label!")
            true
        } else {
            onLog("[TEST] ✗ Message remained in input box for $label.")
            false
        }
    }

    private suspend fun findAndClickConversation(
        webView: WebView,
        userId: String,
        name: String,
        maxScrolls: Int = 5
    ): Boolean {
        if (DomScriptParser.parseSelectResult(
                evalJs(webView, TikTokDomScripts.scriptSelectConversation(userId, name))
            )
        ) {
            return true
        }

        for (step in 1..maxScrolls) {
            evalJs(webView, TikTokDomScripts.scriptScrollConversationList(350))
            delay(400)
            if (DomScriptParser.parseSelectResult(
                    evalJs(webView, TikTokDomScripts.scriptSelectConversation(userId, name))
                )
            ) {
                return true
            }
        }
        evalJs(webView, TikTokDomScripts.scriptResetConversationScroll())
        return false
    }

    private suspend fun isRedirectedToLogin(webView: WebView): Boolean {
        val currentUrl = withContext(Dispatchers.Main) { webView.url.orEmpty().lowercase() }
        if (currentUrl.contains("login")) return true
        val check = DomScriptParser.parseLoginCheck(evalJs(webView, TikTokDomScripts.SCRIPT_CHECK_LOGIN_STATE))
        return check.onLoginPage
    }

    private suspend fun waitForConversationList(webView: WebView, timeoutMs: Long = 15_000L): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val ready = DomScriptParser.parseReadyCheck(
                evalJs(webView, TikTokDomScripts.SCRIPT_HAS_CONVERSATION_LIST)
            )
            if (ready) return true
            delay(500)
        }
        return false
    }

    private suspend fun loadMessagesPage(webView: WebView, timeoutMs: Long = 30_000L): Boolean {
        val ok = withTimeoutOrNull(timeoutMs) {
            withContext(Dispatchers.Main) {
                suspendCancellableCoroutine<Boolean> { cont ->
                    var settled = false
                    fun finish(result: Boolean) {
                        if (!settled && cont.isActive) {
                            settled = true
                            cont.resume(result)
                        }
                    }

                    webView.webViewClient = object : WebViewClient() {
                        override fun onPageFinished(view: WebView?, url: String?) {
                            if (!url.isNullOrBlank() && url != "about:blank") {
                                finish(true)
                            }
                        }

                        override fun onReceivedError(
                            view: WebView?,
                            request: WebResourceRequest?,
                            error: WebResourceError?
                        ) {
                            if (request?.isForMainFrame == true) {
                                finish(false)
                            }
                        }
                    }
                    webView.loadUrl(TikTokDomScripts.TIKTOK_MESSAGES_URL)
                }
            }
        } ?: false
        if (ok) delay(1500) // Allow SPA hydration after initial page finish
        return ok
    }

    private suspend fun evalJs(webView: WebView, script: String): String? =
        withTimeoutOrNull(10_000L) {
            withContext(Dispatchers.Main) {
                suspendCancellableCoroutine { cont ->
                    webView.evaluateJavascript(script) { value ->
                        if (cont.isActive) cont.resume(value)
                    }
                }
            }
        }

    @SuppressLint("SetJavaScriptEnabled")
    private suspend fun <T> withOffscreenWebView(block: suspend (WebView) -> T): T {
        val webView = withContext(Dispatchers.Main) {
            WebView(appContext).apply {
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.databaseEnabled = true
                settings.useWideViewPort = true
                settings.loadWithOverviewMode = false
                settings.userAgentString = TikTokDomScripts.DESKTOP_USER_AGENT
                settings.cacheMode = WebSettings.LOAD_DEFAULT
                val cm = CookieManager.getInstance()
                cm.setAcceptCookie(true)
                cm.setAcceptThirdPartyCookies(this, true)
                val widthSpec = View.MeasureSpec.makeMeasureSpec(1280, View.MeasureSpec.EXACTLY)
                val heightSpec = View.MeasureSpec.makeMeasureSpec(900, View.MeasureSpec.EXACTLY)
                measure(widthSpec, heightSpec)
                layout(0, 0, 1280, 900)
                onResume()
                resumeTimers()
            }
        }
        return try {
            block(webView)
        } finally {
            withContext(Dispatchers.Main) {
                runCatching { CookieManager.getInstance().flush() }
                runCatching { webView.stopLoading() }
                runCatching { webView.loadUrl("about:blank") }
                runCatching { webView.destroy() }
            }
        }
    }
}
```

- [ ] **Step 3: Commit engine layer and parser unit tests**

```bash
git add android/app/src/main/java/com/tiktokstreakbot/engine/ android/app/src/test/java/com/tiktokstreakbot/engine/
git commit -m "feat(android): add desktop-mode WebView engine, DOM scripts, and parser tests"
```

---

### Task 4: Rollover Calculator, Dispatch Coordinator & Background Scheduling (with Unit Tests)

**Files:**
- Create: `android/app/src/main/java/com/tiktokstreakbot/scheduler/RolloverCalculator.kt`
- Create: `android/app/src/main/java/com/tiktokstreakbot/scheduler/DispatchCoordinator.kt`
- Create: `android/app/src/main/java/com/tiktokstreakbot/scheduler/StreakAlarmScheduler.kt`
- Create: `android/app/src/main/java/com/tiktokstreakbot/scheduler/NotificationHelper.kt`
- Create: `android/app/src/main/java/com/tiktokstreakbot/scheduler/DispatchForegroundService.kt`
- Create: `android/app/src/main/java/com/tiktokstreakbot/scheduler/AlarmReceiver.kt`
- Create: `android/app/src/main/java/com/tiktokstreakbot/scheduler/BootReceiver.kt`
- Create: `android/app/src/test/java/com/tiktokstreakbot/scheduler/RolloverCalculatorTest.kt`
- Create: `android/app/src/test/java/com/tiktokstreakbot/scheduler/DispatchCoordinatorTest.kt`

**Interfaces:**
- Consumes: `ConfigStore`, `ActivityLogStore`, `StreakEngine`, `AppConfig`, `DispatchResult`, `FetchResult` from Tasks 2–3; `TikTokStreakApp` singleton accessors (wired in Task 5).
- Produces:
  - `RolloverCalculator` (`parseTimeOrDefault`, `nextTriggerMillis`, `shouldRunBootRolloverCatchup`, `nextCountdownLabel`)
  - `AlarmSchedulerPort`, `ConnectivityPort`, `AlertNotifierPort`
  - `DispatchCoordinator` (`isRunning`, `runDispatch`, `runRefreshInbox`, `runSendTest`)
  - `StreakAlarmScheduler`, `NotificationHelper`, `DispatchForegroundService` (with companion intent factory methods `startForceDispatch`, `startRefreshInbox`, `startSendTest`), `AlarmReceiver`, `BootReceiver`

- [ ] **Step 1: Write unit tests for `RolloverCalculator` and `DispatchCoordinator`**

Create `android/app/src/test/java/com/tiktokstreakbot/scheduler/RolloverCalculatorTest.kt`:

```kotlin
package com.tiktokstreakbot.scheduler

import com.tiktokstreakbot.data.AppConfig
import com.tiktokstreakbot.data.ScheduleConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

class RolloverCalculatorTest {

    private val zone = ZoneId.of("Asia/Bangkok")

    @Test
    fun schedulesSameDayWhenTargetTimeIsInFuture() {
        val now = ZonedDateTime.of(2026, 12, 11, 21, 30, 0, 0, zone)
        val trigger = RolloverCalculator.nextTriggerMillis("23:00", now)
        val expected = ZonedDateTime.of(2026, 12, 11, 23, 0, 0, 0, zone).toInstant().toEpochMilli()
        assertEquals(expected, trigger)
    }

    @Test
    fun schedulesNextDayWhenTargetTimeHasPassedOrEqualsNow() {
        val now = ZonedDateTime.of(2026, 12, 11, 23, 0, 0, 0, zone)
        val trigger = RolloverCalculator.nextTriggerMillis("23:00", now)
        val expected = ZonedDateTime.of(2026, 12, 12, 23, 0, 0, 0, zone).toInstant().toEpochMilli()
        assertEquals(expected, trigger)
    }

    @Test
    fun preResetBootGuardBlocksBeforeCustomRolloverTime() {
        val beforeReset = ZonedDateTime.of(2026, 12, 11, 3, 59, 0, 0, zone)
        assertFalse(
            RolloverCalculator.shouldRunBootRolloverCatchup(
                now = beforeReset,
                rolloverTimeHHMM = "04:00",
                lastRolloverDoneDay = null
            )
        )

        val afterReset = ZonedDateTime.of(2026, 12, 11, 4, 1, 0, 0, zone)
        assertTrue(
            RolloverCalculator.shouldRunBootRolloverCatchup(
                now = afterReset,
                rolloverTimeHHMM = "04:00",
                lastRolloverDoneDay = "2026-12-10"
            )
        )
        assertFalse(
            RolloverCalculator.shouldRunBootRolloverCatchup(
                now = afterReset,
                rolloverTimeHHMM = "04:00",
                lastRolloverDoneDay = "2026-12-11"
            )
        )
    }

    @Test
    fun countdownLabelChoosesNearestUpcomingRun() {
        val cfg = AppConfig(
            schedule = ScheduleConfig(enabled = true, time = "23:00", rolloverTime = "00:00")
        )
        val now = ZonedDateTime.of(2026, 12, 11, 22, 30, 0, 0, zone)
        assertEquals("NEXT: 00:30:00 (Daily 23:00)", RolloverCalculator.nextCountdownLabel(cfg, now))

        val disabledCfg = cfg.copy(schedule = cfg.schedule.copy(enabled = false))
        assertEquals("SCHEDULE PAUSED", RolloverCalculator.nextCountdownLabel(disabledCfg, now))
    }
}
```

Create `android/app/src/test/java/com/tiktokstreakbot/scheduler/DispatchCoordinatorTest.kt`:

```kotlin
package com.tiktokstreakbot.scheduler

import com.tiktokstreakbot.data.ActivityLogStore
import com.tiktokstreakbot.data.AppConfig
import com.tiktokstreakbot.data.ConfigStore
import com.tiktokstreakbot.data.ConversationSummary
import com.tiktokstreakbot.data.DispatchResult
import com.tiktokstreakbot.data.FetchResult
import com.tiktokstreakbot.engine.StreakEngine
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.ZoneId
import java.time.ZonedDateTime

class DispatchCoordinatorTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private class FakeAlarmScheduler : AlarmSchedulerPort {
        val scheduledRetries = mutableListOf<Int>()
        var cancelledRetry = false
        override fun rescheduleAll(config: AppConfig) {}
        override fun scheduleRetry(attempt: Int, delayMillis: Long) {
            scheduledRetries.add(attempt)
        }
        override fun scheduleBootCatchup(delayMillis: Long) {}
        override fun cancelRetry() {
            cancelledRetry = true
        }
    }

    private class FakeNotifier : AlertNotifierPort {
        var sessionExpiredCount = 0
        var completeCount = 0
        var exhaustedCount = 0
        override fun notifySessionExpired() { sessionExpiredCount++ }
        override fun notifyDispatchComplete(sentCount: Int, failedCount: Int) { completeCount++ }
        override fun notifyRetriesExhausted() { exhaustedCount++ }
    }

    private class FakeEngine(
        var dispatchOutcome: DispatchResult = DispatchResult()
    ) : StreakEngine {
        var dispatchCalls = 0
        override suspend fun fetchConversations(onLog: (String) -> Unit): FetchResult =
            FetchResult.Success(emptyList())
        override suspend fun dispatchStreaks(force: Boolean, onLog: (String) -> Unit): DispatchResult {
            dispatchCalls++
            return dispatchOutcome
        }
        override suspend fun sendTestMessage(
            userId: String,
            name: String,
            message: String,
            onLog: (String) -> Unit
        ): Boolean = true
    }

    @Test
    fun offlineTriggersRetryUpToMaxAndNotifiesWhenExhausted() = runTest {
        val config = ConfigStore(File(tempFolder.root, "config.json")).apply {
            mergeFetchedConversations(listOf(ConversationSummary("u1", "Alice")))
            setFriendEnabled("u1", true)
        }
        val logs = ActivityLogStore(File(tempFolder.root, "log.json"))
        val alarms = FakeAlarmScheduler()
        val notifier = FakeNotifier()
        val engine = FakeEngine()
        val fixedNow = ZonedDateTime.of(2026, 12, 11, 23, 0, 0, 0, ZoneId.of("UTC"))

        val coordinator = DispatchCoordinator(
            configStore = config,
            logStore = logs,
            engine = engine,
            alarmScheduler = alarms,
            connectivity = object : ConnectivityPort { override fun isOnline() = false },
            notifier = notifier,
            clock = { fixedNow }
        )

        coordinator.runDispatch(force = false, triggerSource = "scheduled", retryAttempt = 0)
        assertEquals(0, engine.dispatchCalls)
        assertEquals(listOf(1), alarms.scheduledRetries)
        assertEquals(0, notifier.exhaustedCount)

        coordinator.runDispatch(force = false, triggerSource = "retry", retryAttempt = 5)
        assertEquals(1, notifier.exhaustedCount)
        assertEquals(listOf(1), alarms.scheduledRetries)
    }

    @Test
    fun sessionExpiredAbortsRetriesAndNotifiesUser() = runTest {
        val config = ConfigStore(File(tempFolder.root, "config.json")).apply {
            mergeFetchedConversations(listOf(ConversationSummary("u1", "Alice")))
            setFriendEnabled("u1", true)
        }
        val logs = ActivityLogStore(File(tempFolder.root, "log.json"))
        val alarms = FakeAlarmScheduler()
        val notifier = FakeNotifier()
        val engine = FakeEngine(DispatchResult(sessionExpired = true))

        val coordinator = DispatchCoordinator(
            configStore = config,
            logStore = logs,
            engine = engine,
            alarmScheduler = alarms,
            connectivity = object : ConnectivityPort { override fun isOnline() = true },
            notifier = notifier
        )

        val result = coordinator.runDispatch(force = false, triggerSource = "rollover", retryAttempt = 0)
        assertTrue(result.sessionExpired)
        assertTrue(alarms.scheduledRetries.isEmpty())
        assertTrue(alarms.cancelledRetry)
        assertEquals(1, notifier.sessionExpiredCount)
    }
}
```

- [ ] **Step 2: Implement `RolloverCalculator.kt` and `DispatchCoordinator.kt`**

Create `android/app/src/main/java/com/tiktokstreakbot/scheduler/RolloverCalculator.kt`:

```kotlin
package com.tiktokstreakbot.scheduler

import com.tiktokstreakbot.data.AppConfig
import java.time.Duration
import java.time.LocalTime
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

object RolloverCalculator {

    private val TIME_FMT = DateTimeFormatter.ofPattern("HH:mm")

    fun parseTimeOrDefault(value: String, fallback: LocalTime): LocalTime {
        return try {
            LocalTime.parse(value.trim(), TIME_FMT)
        } catch (_: Exception) {
            fallback
        }
    }

    fun nextTriggerMillis(timeHHMM: String, now: ZonedDateTime): Long {
        val targetTime = parseTimeOrDefault(timeHHMM, LocalTime.of(23, 0))
        var candidate = now.with(targetTime).withSecond(0).withNano(0)
        if (!candidate.isAfter(now)) {
            candidate = candidate.plusDays(1)
        }
        return candidate.toInstant().toEpochMilli()
    }

    fun shouldRunBootRolloverCatchup(
        now: ZonedDateTime,
        rolloverTimeHHMM: String,
        lastRolloverDoneDay: String?
    ): Boolean {
        val resetTime = parseTimeOrDefault(rolloverTimeHHMM, LocalTime.MIDNIGHT)
        val todayStr = now.toLocalDate().format(DateTimeFormatter.ISO_LOCAL_DATE)
        if (lastRolloverDoneDay == todayStr) return false
        return !now.toLocalTime().isBefore(resetTime)
    }

    fun nextCountdownLabel(config: AppConfig, now: ZonedDateTime): String {
        if (!config.schedule.enabled) return "SCHEDULE PAUSED"

        val dailyMs = nextTriggerMillis(config.schedule.time, now)
        val rolloverMs = nextTriggerMillis(config.schedule.rolloverTime, now)

        val (targetMs, tag) = if (dailyMs <= rolloverMs) {
            dailyMs to "Daily ${config.schedule.time}"
        } else {
            rolloverMs to "Reset ${config.schedule.rolloverTime}"
        }

        val deltaSec = ((targetMs - now.toInstant().toEpochMilli()).coerceAtLeast(0L)) / 1000L
        val dur = Duration.ofSeconds(deltaSec)
        val hours = dur.toHours()
        val minutes = (dur.toMinutes() % 60)
        val seconds = (dur.seconds % 60)
        return String.format("NEXT: %02d:%02d:%02d (%s)", hours, minutes, seconds, tag)
    }
}
```

Create `android/app/src/main/java/com/tiktokstreakbot/scheduler/DispatchCoordinator.kt`:

```kotlin
package com.tiktokstreakbot.scheduler

import com.tiktokstreakbot.data.ActivityLogStore
import com.tiktokstreakbot.data.AppConfig
import com.tiktokstreakbot.data.ConfigStore
import com.tiktokstreakbot.data.DispatchResult
import com.tiktokstreakbot.data.FetchResult
import com.tiktokstreakbot.engine.StreakEngine
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.atomic.AtomicBoolean

interface AlarmSchedulerPort {
    fun rescheduleAll(config: AppConfig)
    fun scheduleRetry(attempt: Int, delayMillis: Long = 60_000L)
    fun scheduleBootCatchup(delayMillis: Long = 15_000L)
    fun cancelRetry()
}

interface ConnectivityPort {
    fun isOnline(): Boolean
}

interface AlertNotifierPort {
    fun notifySessionExpired()
    fun notifyDispatchComplete(sentCount: Int, failedCount: Int)
    fun notifyRetriesExhausted()
}

class DispatchCoordinator(
    private val configStore: ConfigStore,
    private val logStore: ActivityLogStore,
    private val engine: StreakEngine,
    private val alarmScheduler: AlarmSchedulerPort,
    private val connectivity: ConnectivityPort,
    private val notifier: AlertNotifierPort,
    private val clock: () -> ZonedDateTime = { ZonedDateTime.now() }
) {
    private val runningGuard = AtomicBoolean(false)
    private val _isRunning = MutableStateFlow(false)
    val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

    suspend fun runDispatch(
        force: Boolean,
        triggerSource: String,
        retryAttempt: Int = 0
    ): DispatchResult {
        if (!runningGuard.compareAndSet(false, true)) {
            logStore.append("Dispatch already in progress — skipping overlapping $triggerSource trigger.")
            return DispatchResult()
        }
        _isRunning.value = true
        try {
            val today = clock().toLocalDate().format(DateTimeFormatter.ISO_LOCAL_DATE)
            logStore.append("Starting streak dispatch ($triggerSource${if (retryAttempt > 0) " retry #$retryAttempt" else ""})...")

            if (force) {
                alarmScheduler.cancelRetry()
            }

            if (!connectivity.isOnline()) {
                logStore.append("✗ Device appears offline.")
                handleRetry(retryAttempt, force)
                return DispatchResult(networkError = true)
            }

            val result = engine.dispatchStreaks(force = force) { msg ->
                logStore.append(msg)
            }

            if (result.sessionExpired) {
                alarmScheduler.cancelRetry()
                notifier.notifySessionExpired()
                return result
            }

            if (triggerSource == "rollover" || triggerSource == "boot_catchup") {
                if (!configStore.hasPendingStreaksToday(today)) {
                    configStore.setLastRolloverDoneDay(today)
                }
            }

            val stillPending = configStore.hasPendingStreaksToday(today)
            if ((result.networkError || stillPending) && !force) {
                handleRetry(retryAttempt, force = false)
            } else {
                alarmScheduler.cancelRetry()
                if (result.sentCount > 0 || result.failedCount > 0) {
                    notifier.notifyDispatchComplete(result.sentCount, result.failedCount)
                }
            }

            return result
        } finally {
            alarmScheduler.rescheduleAll(configStore.getConfig())
            runningGuard.set(false)
            _isRunning.value = false
        }
    }

    suspend fun runRefreshInbox(): FetchResult {
        if (!runningGuard.compareAndSet(false, true)) {
            logStore.append("Task already running — wait for it to finish before refreshing inbox.")
            return FetchResult.Error("Busy")
        }
        _isRunning.value = true
        try {
            if (!connectivity.isOnline()) {
                logStore.append("✗ Cannot refresh inbox while offline.")
                return FetchResult.Error("Offline")
            }
            val result = engine.fetchConversations { msg -> logStore.append(msg) }
            if (result is FetchResult.SessionExpired) {
                notifier.notifySessionExpired()
            }
            return result
        } finally {
            runningGuard.set(false)
            _isRunning.value = false
        }
    }

    suspend fun runSendTest(userId: String, name: String, message: String): Boolean {
        if (!runningGuard.compareAndSet(false, true)) {
            logStore.append("Task already running — cannot run test message right now.")
            return false
        }
        _isRunning.value = true
        try {
            if (!connectivity.isOnline()) {
                logStore.append("[TEST] ✗ Cannot send test while offline.")
                return false
            }
            return engine.sendTestMessage(userId, name, message) { msg -> logStore.append(msg) }
        } finally {
            runningGuard.set(false)
            _isRunning.value = false
        }
    }

    private fun handleRetry(currentAttempt: Int, force: Boolean) {
        if (force) return
        val nextAttempt = currentAttempt + 1
        if (nextAttempt <= MAX_RETRIES) {
            logStore.append("Scheduling automatic retry $nextAttempt/$MAX_RETRIES in 60s...")
            alarmScheduler.scheduleRetry(nextAttempt, RETRY_DELAY_MS)
        } else {
            alarmScheduler.cancelRetry()
            logStore.append("✗ All $MAX_RETRIES retries exhausted. Will try again at next schedule.")
            notifier.notifyRetriesExhausted()
        }
    }

    companion object {
        const val MAX_RETRIES = 5
        const val RETRY_DELAY_MS = 60_000L
    }
}
```

- [ ] **Step 3: Implement `StreakAlarmScheduler.kt`, `NotificationHelper.kt`, `DispatchForegroundService.kt`, `AlarmReceiver.kt`, and `BootReceiver.kt`**

Create `android/app/src/main/java/com/tiktokstreakbot/scheduler/StreakAlarmScheduler.kt`:

```kotlin
package com.tiktokstreakbot.scheduler

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import com.tiktokstreakbot.data.AppConfig
import java.time.ZonedDateTime

class StreakAlarmScheduler(private val context: Context) : AlarmSchedulerPort {

    private val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager

    override fun rescheduleAll(config: AppConfig) {
        cancelPending(REQ_DAILY_SCHEDULE)
        cancelPending(REQ_ROLLOVER)
        if (!config.schedule.enabled) return

        val now = ZonedDateTime.now()
        val dailyAt = RolloverCalculator.nextTriggerMillis(config.schedule.time, now)
        val rolloverAt = RolloverCalculator.nextTriggerMillis(config.schedule.rolloverTime, now)

        scheduleExactOrFallback(
            triggerAtMillis = dailyAt,
            pendingIntent = buildAlarmIntent(REQ_DAILY_SCHEDULE, AlarmReceiver.TRIGGER_DAILY, 0)
        )
        scheduleExactOrFallback(
            triggerAtMillis = rolloverAt,
            pendingIntent = buildAlarmIntent(REQ_ROLLOVER, AlarmReceiver.TRIGGER_ROLLOVER, 0)
        )
    }

    override fun scheduleRetry(attempt: Int, delayMillis: Long) {
        val triggerAt = System.currentTimeMillis() + delayMillis
        scheduleExactOrFallback(
            triggerAtMillis = triggerAt,
            pendingIntent = buildAlarmIntent(REQ_RETRY, AlarmReceiver.TRIGGER_RETRY, attempt)
        )
    }

    override fun scheduleBootCatchup(delayMillis: Long) {
        val triggerAt = System.currentTimeMillis() + delayMillis
        scheduleExactOrFallback(
            triggerAtMillis = triggerAt,
            pendingIntent = buildAlarmIntent(REQ_BOOT_CATCHUP, AlarmReceiver.TRIGGER_BOOT_CATCHUP, 0)
        )
    }

    override fun cancelRetry() {
        cancelPending(REQ_RETRY)
    }

    private fun scheduleExactOrFallback(triggerAtMillis: Long, pendingIntent: PendingIntent) {
        val canExact = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            alarmManager.canScheduleExactAlarms()
        } else {
            true
        }
        try {
            if (canExact) {
                alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMillis, pendingIntent)
            } else {
                alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMillis, pendingIntent)
            }
        } catch (_: SecurityException) {
            alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMillis, pendingIntent)
        }
    }

    private fun cancelPending(requestCode: Int) {
        val intent = Intent(context, AlarmReceiver::class.java).apply {
            action = AlarmReceiver.ACTION_ALARM_FIRED
        }
        val pi = PendingIntent.getBroadcast(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
        )
        if (pi != null) {
            alarmManager.cancel(pi)
            pi.cancel()
        }
    }

    private fun buildAlarmIntent(requestCode: Int, trigger: String, attempt: Int): PendingIntent {
        val intent = Intent(context, AlarmReceiver::class.java).apply {
            action = AlarmReceiver.ACTION_ALARM_FIRED
            putExtra(AlarmReceiver.EXTRA_TRIGGER, trigger)
            putExtra(AlarmReceiver.EXTRA_RETRY_ATTEMPT, attempt)
        }
        return PendingIntent.getBroadcast(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    companion object {
        const val REQ_DAILY_SCHEDULE = 1001
        const val REQ_ROLLOVER = 1002
        const val REQ_RETRY = 1003
        const val REQ_BOOT_CATCHUP = 1004
    }
}
```

Create `android/app/src/main/java/com/tiktokstreakbot/scheduler/NotificationHelper.kt`:

```kotlin
package com.tiktokstreakbot.scheduler

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.tiktokstreakbot.R
import com.tiktokstreakbot.ui.MainActivity

class NotificationHelper(private val context: Context) : AlertNotifierPort {

    fun ensureChannels() {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val progress = NotificationChannel(
            CHANNEL_RUNNING,
            "Active Streak Dispatch",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Brief progress indicator while sending TikTok streaks"
        }
        val alerts = NotificationChannel(
            CHANNEL_ALERTS,
            "Streak Alerts",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "Delivery summaries and TikTok session expiration alerts"
        }
        nm.createNotificationChannel(progress)
        nm.createNotificationChannel(alerts)
    }

    fun buildRunningNotification(text: String): Notification {
        return NotificationCompat.Builder(context, CHANNEL_RUNNING)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("TikTok Streak Bot")
            .setContentText(text)
            .setOngoing(true)
            .setSilent(true)
            .setContentIntent(openAppIntent())
            .build()
    }

    override fun notifySessionExpired() {
        postAlert(
            id = NOTIF_ID_EXPIRED,
            title = "TikTok Session Expired",
            text = "Tap to open TikTok Streak Bot and press RE-LOGIN."
        )
    }

    override fun notifyDispatchComplete(sentCount: Int, failedCount: Int) {
        val msg = if (failedCount == 0) {
            "Sent $sentCount streak(s) successfully."
        } else {
            "Sent $sentCount streak(s), $failedCount failed."
        }
        postAlert(
            id = NOTIF_ID_SUMMARY,
            title = "Streak Run Complete",
            text = msg
        )
    }

    override fun notifyRetriesExhausted() {
        postAlert(
            id = NOTIF_ID_SUMMARY,
            title = "Streak Send Failed",
            text = "All 5 retries failed (offline or TikTok error). Tap to inspect Activity Log."
        )
    }

    fun notifyBackgroundBlocked() {
        postAlert(
            id = NOTIF_ID_SUMMARY,
            title = "Background Run Blocked by Android",
            text = "Enable Unrestricted Battery & Exact Alarms in the app, or tap RUN NOW."
        )
    }

    private fun postAlert(id: Int, title: String, text: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) return
        }
        val notif = NotificationCompat.Builder(context, CHANNEL_ALERTS)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(text)
            .setAutoCancel(true)
            .setContentIntent(openAppIntent())
            .build()
        runCatching { NotificationManagerCompat.from(context).notify(id, notif) }
    }

    private fun openAppIntent(): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        return PendingIntent.getActivity(
            context,
            2001,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    companion object {
        const val CHANNEL_RUNNING = "streak_running"
        const val CHANNEL_ALERTS = "streak_alerts"
        const val NOTIF_ID_RUNNING = 101
        const val NOTIF_ID_EXPIRED = 102
        const val NOTIF_ID_SUMMARY = 103
    }
}
```

Create `android/app/src/main/java/com/tiktokstreakbot/scheduler/DispatchForegroundService.kt`:

```kotlin
package com.tiktokstreakbot.scheduler

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.tiktokstreakbot.TikTokStreakApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class DispatchForegroundService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val app = application as TikTokStreakApp
        val action = intent?.action ?: ACTION_DISPATCH_SCHEDULED
        val statusText = when (action) {
            ACTION_REFRESH_INBOX -> "Syncing TikTok inbox..."
            ACTION_SEND_TEST -> "Sending test streak..."
            else -> "Sending TikTok streaks..."
        }

        val notif = app.notificationHelper.buildRunningNotification(statusText)
        val fgType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        } else {
            0
        }
        ServiceCompat.startForeground(this, NotificationHelper.NOTIF_ID_RUNNING, notif, fgType)

        serviceScope.launch {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            val wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "TikTokStreakBot:DispatchLock")
            wakeLock.acquire(MAX_WAKELOCK_MS)
            try {
                when (action) {
                    ACTION_DISPATCH_FORCE -> {
                        app.coordinator.runDispatch(force = true, triggerSource = "manual")
                    }
                    ACTION_DISPATCH_SCHEDULED -> {
                        app.coordinator.runDispatch(force = false, triggerSource = "scheduled")
                    }
                    ACTION_DISPATCH_ROLLOVER -> {
                        app.coordinator.runDispatch(force = false, triggerSource = "rollover")
                    }
                    ACTION_DISPATCH_BOOT_CATCHUP -> {
                        app.coordinator.runDispatch(force = false, triggerSource = "boot_catchup")
                    }
                    ACTION_DISPATCH_RETRY -> {
                        val attempt = intent?.getIntExtra(EXTRA_RETRY_ATTEMPT, 1) ?: 1
                        app.coordinator.runDispatch(force = false, triggerSource = "retry", retryAttempt = attempt)
                    }
                    ACTION_REFRESH_INBOX -> {
                        app.coordinator.runRefreshInbox()
                    }
                    ACTION_SEND_TEST -> {
                        val uid = intent?.getStringExtra(EXTRA_USER_ID).orEmpty()
                        val name = intent?.getStringExtra(EXTRA_USER_NAME).orEmpty()
                        val msg = intent?.getStringExtra(EXTRA_TEST_MESSAGE) ?: "🔥"
                        if (uid.isNotBlank()) {
                            app.coordinator.runSendTest(uid, name, msg)
                        }
                    }
                }
            } catch (e: Exception) {
                app.logStore.append("✗ Background service error: ${e.message ?: e::class.java.simpleName}")
            } finally {
                if (wakeLock.isHeld) {
                    runCatching { wakeLock.release() }
                }
                stopSelf(startId)
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        serviceScope.cancel()
        super.onDestroy()
    }

    companion object {
        const val ACTION_DISPATCH_FORCE = "com.tiktokstreakbot.ACTION_DISPATCH_FORCE"
        const val ACTION_DISPATCH_SCHEDULED = "com.tiktokstreakbot.ACTION_DISPATCH_SCHEDULED"
        const val ACTION_DISPATCH_ROLLOVER = "com.tiktokstreakbot.ACTION_DISPATCH_ROLLOVER"
        const val ACTION_DISPATCH_BOOT_CATCHUP = "com.tiktokstreakbot.ACTION_DISPATCH_BOOT_CATCHUP"
        const val ACTION_DISPATCH_RETRY = "com.tiktokstreakbot.ACTION_DISPATCH_RETRY"
        const val ACTION_REFRESH_INBOX = "com.tiktokstreakbot.ACTION_REFRESH_INBOX"
        const val ACTION_SEND_TEST = "com.tiktokstreakbot.ACTION_SEND_TEST"

        const val EXTRA_RETRY_ATTEMPT = "extra_retry_attempt"
        const val EXTRA_USER_ID = "extra_user_id"
        const val EXTRA_USER_NAME = "extra_user_name"
        const val EXTRA_TEST_MESSAGE = "extra_test_message"

        private const val MAX_WAKELOCK_MS = 3 * 60 * 1000L

        fun startForceDispatch(context: Context) {
            ContextCompat.startForegroundService(
                context,
                Intent(context, DispatchForegroundService::class.java).setAction(ACTION_DISPATCH_FORCE)
            )
        }

        fun startRefreshInbox(context: Context) {
            ContextCompat.startForegroundService(
                context,
                Intent(context, DispatchForegroundService::class.java).setAction(ACTION_REFRESH_INBOX)
            )
        }

        fun startSendTest(context: Context, userId: String, name: String, message: String) {
            val intent = Intent(context, DispatchForegroundService::class.java).apply {
                action = ACTION_SEND_TEST
                putExtra(EXTRA_USER_ID, userId)
                putExtra(EXTRA_USER_NAME, name)
                putExtra(EXTRA_TEST_MESSAGE, message)
            }
            ContextCompat.startForegroundService(context, intent)
        }
    }
}
```

Create `android/app/src/main/java/com/tiktokstreakbot/scheduler/AlarmReceiver.kt`:

```kotlin
package com.tiktokstreakbot.scheduler

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import com.tiktokstreakbot.TikTokStreakApp

class AlarmReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val app = context.applicationContext as TikTokStreakApp
        val trigger = intent?.getStringExtra(EXTRA_TRIGGER) ?: TRIGGER_DAILY
        val retryAttempt = intent?.getIntExtra(EXTRA_RETRY_ATTEMPT, 0) ?: 0

        val serviceAction = when (trigger) {
            TRIGGER_ROLLOVER -> DispatchForegroundService.ACTION_DISPATCH_ROLLOVER
            TRIGGER_RETRY -> DispatchForegroundService.ACTION_DISPATCH_RETRY
            TRIGGER_BOOT_CATCHUP -> DispatchForegroundService.ACTION_DISPATCH_BOOT_CATCHUP
            else -> DispatchForegroundService.ACTION_DISPATCH_SCHEDULED
        }

        val serviceIntent = Intent(context, DispatchForegroundService::class.java).apply {
            action = serviceAction
            putExtra(DispatchForegroundService.EXTRA_RETRY_ATTEMPT, retryAttempt)
        }

        try {
            ContextCompat.startForegroundService(context, serviceIntent)
        } catch (e: Exception) {
            app.logStore.append("✗ Could not start background service (${e::class.java.simpleName}). Grant Unrestricted Battery & Exact Alarms.")
            app.notificationHelper.notifyBackgroundBlocked()
            app.alarmScheduler.rescheduleAll(app.configStore.getConfig())
        }
    }

    companion object {
        const val ACTION_ALARM_FIRED = "com.tiktokstreakbot.ACTION_ALARM_FIRED"
        const val EXTRA_TRIGGER = "extra_trigger"
        const val EXTRA_RETRY_ATTEMPT = "extra_retry_attempt"

        const val TRIGGER_DAILY = "daily"
        const val TRIGGER_ROLLOVER = "rollover"
        const val TRIGGER_RETRY = "retry"
        const val TRIGGER_BOOT_CATCHUP = "boot_catchup"
    }
}
```

Create `android/app/src/main/java/com/tiktokstreakbot/scheduler/BootReceiver.kt`:

```kotlin
package com.tiktokstreakbot.scheduler

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.tiktokstreakbot.TikTokStreakApp
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED &&
            action != Intent.ACTION_MY_PACKAGE_REPLACED &&
            action != Intent.ACTION_TIME_CHANGED &&
            action != Intent.ACTION_TIMEZONE_CHANGED
        ) {
            return
        }

        val app = context.applicationContext as TikTokStreakApp
        val cfg = app.configStore.getConfig()
        app.alarmScheduler.rescheduleAll(cfg)

        if (!cfg.schedule.enabled || !cfg.schedule.autoSendOnBoot) return

        val now = ZonedDateTime.now()
        val today = now.toLocalDate().format(DateTimeFormatter.ISO_LOCAL_DATE)
        val shouldCatchup = RolloverCalculator.shouldRunBootRolloverCatchup(
            now = now,
            rolloverTimeHHMM = cfg.schedule.rolloverTime,
            lastRolloverDoneDay = cfg.schedule.lastRolloverDoneDay
        )

        if (shouldCatchup && app.configStore.hasPendingStreaksToday(today)) {
            app.logStore.append("Device booted/time updated with pending streaks — scheduling catch-up in 15s.")
            // Schedule +15s alarm (avoids Android 15 BOOT_COMPLETED dataSync FGS restriction & waits for network)
            app.alarmScheduler.scheduleBootCatchup(delayMillis = 15_000L)
        }
    }
}
```

- [ ] **Step 4: Commit scheduler layer and unit tests**

```bash
git add android/app/src/main/java/com/tiktokstreakbot/scheduler/ android/app/src/test/java/com/tiktokstreakbot/scheduler/
git commit -m "feat(android): add alarm scheduler, foreground service, boot recovery, and unit tests"
```

---

### Task 5: Application Container, Monochrome Compose UI, Permission Strip & Login WebView

**Files:**
- Create: `android/app/src/main/java/com/tiktokstreakbot/TikTokStreakApp.kt`
- Create: `android/app/src/main/java/com/tiktokstreakbot/ui/Theme.kt`
- Create: `android/app/src/main/java/com/tiktokstreakbot/ui/PermissionHelper.kt`
- Create: `android/app/src/main/java/com/tiktokstreakbot/ui/MainViewModel.kt`
- Create: `android/app/src/main/java/com/tiktokstreakbot/ui/ActivityLogTab.kt`
- Create: `android/app/src/main/java/com/tiktokstreakbot/ui/FriendsTab.kt`
- Create: `android/app/src/main/java/com/tiktokstreakbot/ui/ScheduleTab.kt`
- Create: `android/app/src/main/java/com/tiktokstreakbot/ui/MainActivity.kt`
- Create: `android/app/src/main/java/com/tiktokstreakbot/ui/LoginWebViewActivity.kt`

**Interfaces:**
- Consumes: `ConfigStore`, `ActivityLogStore`, `SessionStore`, `TikTokWebViewEngine`, `StreakAlarmScheduler`, `NotificationHelper`, `DispatchCoordinator`, `DispatchForegroundService`, `RolloverCalculator`, `TikTokDomScripts`, `DomScriptParser` from Tasks 2–4.
- Produces: Complete launchable Android application (`TikTokStreakApp`, `MainActivity`, `LoginWebViewActivity`) with monochrome dark UI matching `tiktok_bot/theme.py`, auto-hiding permission setup strip, 3 tabs (`ACTIVITY LOG` default, `FRIENDS`, `SCHEDULE`), live 1s countdown, 3s status pulse, and interactive TikTok login with OAuth popup support.

- [ ] **Step 1: Create `TikTokStreakApp.kt`**

Create `android/app/src/main/java/com/tiktokstreakbot/TikTokStreakApp.kt`:

```kotlin
package com.tiktokstreakbot

import android.app.Application
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.tiktokstreakbot.data.ActivityLogStore
import com.tiktokstreakbot.data.ConfigStore
import com.tiktokstreakbot.data.SessionStore
import com.tiktokstreakbot.engine.TikTokWebViewEngine
import com.tiktokstreakbot.scheduler.ConnectivityPort
import com.tiktokstreakbot.scheduler.DispatchCoordinator
import com.tiktokstreakbot.scheduler.NotificationHelper
import com.tiktokstreakbot.scheduler.StreakAlarmScheduler
import java.io.File

class TikTokStreakApp : Application() {

    lateinit var configStore: ConfigStore
        private set
    lateinit var logStore: ActivityLogStore
        private set
    lateinit var sessionStore: SessionStore
        private set
    lateinit var alarmScheduler: StreakAlarmScheduler
        private set
    lateinit var notificationHelper: NotificationHelper
        private set
    lateinit var webViewEngine: TikTokWebViewEngine
        private set
    lateinit var coordinator: DispatchCoordinator
        private set

    override fun onCreate() {
        super.onCreate()
        configStore = ConfigStore(File(filesDir, "config.json"))
        logStore = ActivityLogStore(File(filesDir, "activity_log.json"))
        sessionStore = SessionStore(this)
        alarmScheduler = StreakAlarmScheduler(this)
        notificationHelper = NotificationHelper(this).also { it.ensureChannels() }
        webViewEngine = TikTokWebViewEngine(this, configStore, sessionStore)

        val connectivity = object : ConnectivityPort {
            override fun isOnline(): Boolean {
                val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
                val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
                return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            }
        }

        coordinator = DispatchCoordinator(
            configStore = configStore,
            logStore = logStore,
            engine = webViewEngine,
            alarmScheduler = alarmScheduler,
            connectivity = connectivity,
            notifier = notificationHelper
        )

        alarmScheduler.rescheduleAll(configStore.getConfig())
    }
}
```

- [ ] **Step 2: Create `ui/Theme.kt` and `ui/PermissionHelper.kt`**

Create `android/app/src/main/java/com/tiktokstreakbot/ui/Theme.kt`:

```kotlin
package com.tiktokstreakbot.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

object MonoColors {
    val BgDark = Color(0xFF121212)
    val PanelBg = Color(0xFF1A1A1A)
    val Border = Color(0xFF333333)
    val TextWhite = Color(0xFFFFFFFF)
    val TextMuted = Color(0xFF888888)
    val ActiveBg = Color(0xFF2B2B2B)
    val ButtonWhite = Color(0xFFEDEDED)
    val StatusGreen = Color(0xFF16A34A)
    val StatusGreenPulse = Color(0xFF86EFAC)
    val StatusRed = Color(0xFFDC2626)
    val StatusRedPulse = Color(0xFFFCA5A5)
    val WarningBg = Color(0xFF2A1F12)
    val WarningBorder = Color(0xFF78350F)
}

private val MonochromeScheme = darkColorScheme(
    primary = MonoColors.ButtonWhite,
    onPrimary = MonoColors.BgDark,
    background = MonoColors.BgDark,
    onBackground = MonoColors.TextWhite,
    surface = MonoColors.PanelBg,
    onSurface = MonoColors.TextWhite,
    outline = MonoColors.Border
)

@Composable
fun TikTokStreakTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = MonochromeScheme,
        content = content
    )
}
```

Create `android/app/src/main/java/com/tiktokstreakbot/ui/PermissionHelper.kt`:

```kotlin
package com.tiktokstreakbot.ui

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlarmManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.core.content.ContextCompat

data class PermissionStatus(
    val batteryUnrestricted: Boolean,
    val exactAlarmsAllowed: Boolean,
    val notificationsAllowed: Boolean
) {
    val allGranted: Boolean
        get() = batteryUnrestricted && exactAlarmsAllowed && notificationsAllowed
}

object PermissionHelper {

    fun check(context: Context): PermissionStatus {
        val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        val batteryOk = pm.isIgnoringBatteryOptimizations(context.packageName)

        val exactOk = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            am.canScheduleExactAlarms()
        } else {
            true
        }

        val notifOk = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }

        return PermissionStatus(
            batteryUnrestricted = batteryOk,
            exactAlarmsAllowed = exactOk,
            notificationsAllowed = notifOk
        )
    }

    @SuppressLint("BatteryLife")
    fun batteryExemptionIntent(context: Context): Intent {
        return Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
            data = Uri.parse("package:${context.packageName}")
        }
    }

    fun exactAlarmSettingsIntent(context: Context): Intent {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM).apply {
                data = Uri.parse("package:${context.packageName}")
            }
        } else {
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.parse("package:${context.packageName}")
            }
        }
    }
}
```

- [ ] **Step 3: Create `ui/MainViewModel.kt`**

Create `android/app/src/main/java/com/tiktokstreakbot/ui/MainViewModel.kt`:

```kotlin
package com.tiktokstreakbot.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.tiktokstreakbot.TikTokStreakApp
import com.tiktokstreakbot.data.AppConfig
import com.tiktokstreakbot.data.AuthState
import com.tiktokstreakbot.data.ConfigStore
import com.tiktokstreakbot.data.LogEntry
import com.tiktokstreakbot.data.MessageMode
import com.tiktokstreakbot.scheduler.DispatchForegroundService
import com.tiktokstreakbot.scheduler.RolloverCalculator
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as TikTokStreakApp

    val config: StateFlow<AppConfig> = app.configStore.configFlow
    val logs: StateFlow<List<LogEntry>> = app.logStore.entries
    val authState: StateFlow<AuthState> = app.sessionStore.authState
    val isRunning: StateFlow<Boolean> = app.coordinator.isRunning

    private val _countdown = MutableStateFlow("")
    val countdown: StateFlow<String> = _countdown.asStateFlow()

    private val _todayDate = MutableStateFlow(LocalDate.now().format(DateTimeFormatter.ISO_LOCAL_DATE))
    val todayDate: StateFlow<String> = _todayDate.asStateFlow()

    private val _statusPulse = MutableStateFlow(false)
    val statusPulse: StateFlow<Boolean> = _statusPulse.asStateFlow()

    private val _permissions = MutableStateFlow(PermissionHelper.check(app))
    val permissions: StateFlow<PermissionStatus> = _permissions.asStateFlow()

    private val _saveFeedback = MutableStateFlow<String?>(null)
    val saveFeedback: StateFlow<String?> = _saveFeedback.asStateFlow()

    init {
        startCountdownLoop()
        startAuthSyncLoop()
    }

    private fun startCountdownLoop() {
        viewModelScope.launch {
            while (true) {
                runCatching {
                    val now = ZonedDateTime.now()
                    _todayDate.value = now.toLocalDate().format(DateTimeFormatter.ISO_LOCAL_DATE)
                    _countdown.value = RolloverCalculator.nextCountdownLabel(
                        app.configStore.getConfig(),
                        now
                    )
                }
                delay(1000L)
            }
        }
    }

    private fun startAuthSyncLoop() {
        viewModelScope.launch {
            while (true) {
                runCatching {
                    app.sessionStore.refreshAuthState()
                    _statusPulse.value = true
                    delay(360L)
                    _statusPulse.value = false
                }
                delay(2640L)
            }
        }
    }

    fun refreshPermissions() {
        _permissions.value = PermissionHelper.check(app)
    }

    fun refreshAuthNow() {
        app.sessionStore.refreshAuthState()
    }

    fun logout() {
        app.sessionStore.clearSession()
        app.logStore.append("Disconnected TikTok session.")
    }

    fun runNow() {
        DispatchForegroundService.startForceDispatch(app)
    }

    fun refreshInbox() {
        DispatchForegroundService.startRefreshInbox(app)
    }

    fun toggleFriend(userId: String, enabled: Boolean) {
        app.configStore.setFriendEnabled(userId, enabled)
    }

    fun sendTest(userId: String, name: String) {
        val msg = app.configStore.getConfig().messages.defaultText.ifBlank { "🔥" }
        DispatchForegroundService.startSendTest(app, userId, name, msg)
    }

    fun clearLogs() {
        app.logStore.clear()
    }

    fun saveScheduleAndMessages(
        enabled: Boolean,
        dailyTime: String,
        rolloverTime: String,
        autoSendOnBoot: Boolean,
        mode: MessageMode,
        defaultText: String,
        poolText: String
    ) {
        val cleanDaily = dailyTime.trim()
        val cleanRollover = rolloverTime.trim()
        if (!ConfigStore.isValidTimeHHMM(cleanDaily)) {
            _saveFeedback.value = "Invalid Daily Run Time (use 24h HH:MM, e.g. 23:00)"
            return
        }
        if (!ConfigStore.isValidTimeHHMM(cleanRollover)) {
            _saveFeedback.value = "Invalid Rollover Time (use 24h HH:MM, e.g. 00:00)"
            return
        }

        val pool = poolText.lines().map { it.trim() }.filter { it.isNotEmpty() }
        app.configStore.updateSchedule(
            enabled = enabled,
            time = cleanDaily,
            rolloverTime = cleanRollover,
            autoSendOnBoot = autoSendOnBoot
        )
        app.configStore.updateMessages(
            mode = mode,
            defaultText = defaultText,
            customPool = pool
        )
        app.alarmScheduler.rescheduleAll(app.configStore.getConfig())
        app.logStore.append("Saved schedule (Daily $cleanDaily, Reset $cleanRollover, enabled=$enabled).")
        _saveFeedback.value = "Saved! Alarms updated."
    }

    fun clearSaveFeedback() {
        _saveFeedback.value = null
    }
}
```

- [ ] **Step 4: Create tab composables `ActivityLogTab.kt`, `FriendsTab.kt`, and `ScheduleTab.kt`**

Create `android/app/src/main/java/com/tiktokstreakbot/ui/ActivityLogTab.kt`:

```kotlin
package com.tiktokstreakbot.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tiktokstreakbot.data.AppConfig
import com.tiktokstreakbot.data.LogEntry

@Composable
fun ActivityLogTab(
    config: AppConfig,
    todayDate: String,
    countdown: String,
    logs: List<LogEntry>,
    onClearLogs: () -> Unit
) {
    val enabled = config.friends.values.filter { it.enabled }
    val sent = enabled.count { (it.lastSent ?: "").startsWith(todayDate) }
    val pending = enabled.size - sent

    val summaryText = if (enabled.isEmpty()) {
        "NO FRIENDS SELECTED"
    } else {
        "TODAY: $sent / ${enabled.size} SENT ($pending PENDING)"
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(12.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(MonoColors.PanelBg, RoundedCornerShape(4.dp))
                .border(1.dp, MonoColors.Border, RoundedCornerShape(4.dp))
                .padding(12.dp)
        ) {
            Text(
                text = summaryText,
                color = MonoColors.TextWhite,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "Reset ${config.schedule.rolloverTime}  |  Daily ${config.schedule.time}",
                color = MonoColors.TextMuted,
                fontSize = 12.sp,
                fontFamily = FontFamily.Monospace
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = countdown,
                color = MonoColors.ButtonWhite,
                fontSize = 12.sp,
                fontFamily = FontFamily.Monospace
            )
        }

        Spacer(modifier = Modifier.height(10.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "LIVE LOG (${logs.size})",
                color = MonoColors.TextMuted,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace
            )
            OutlinedButton(onClick = onClearLogs) {
                Text("CLEAR", color = MonoColors.TextMuted, fontSize = 11.sp)
            }
        }

        Spacer(modifier = Modifier.height(6.dp))

        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .background(MonoColors.PanelBg, RoundedCornerShape(4.dp))
                .border(1.dp, MonoColors.Border, RoundedCornerShape(4.dp))
                .padding(8.dp),
            reverseLayout = true
        ) {
            val reversed = logs.asReversed()
            items(reversed) { entry ->
                Text(
                    text = "[${entry.timestamp}] ${entry.message}",
                    color = MonoColors.TextWhite,
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                    modifier = Modifier.padding(vertical = 3.dp)
                )
            }
        }
    }
}
```

Create `android/app/src/main/java/com/tiktokstreakbot/ui/FriendsTab.kt`:

```kotlin
package com.tiktokstreakbot.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tiktokstreakbot.data.AppConfig

@Composable
fun FriendsTab(
    config: AppConfig,
    todayDate: String,
    isRunning: Boolean,
    onRefreshInbox: () -> Unit,
    onToggleFriend: (String, Boolean) -> Unit,
    onSendTest: (String, String) -> Unit
) {
    val friendList = config.friends.values.sortedWith(
        compareByDescending<com.tiktokstreakbot.data.FriendTarget> { it.enabled }
            .thenBy { it.name.lowercase() }
    )

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "TARGETS (${friendList.count { it.enabled }} / ${friendList.size})",
                color = MonoColors.TextMuted,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace
            )
            Button(
                onClick = onRefreshInbox,
                enabled = !isRunning,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MonoColors.ButtonWhite,
                    contentColor = MonoColors.BgDark
                ),
                shape = RoundedCornerShape(4.dp)
            ) {
                Text(
                    text = if (isRunning) "SYNCING..." else "REFRESH INBOX",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        if (friendList.isEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MonoColors.PanelBg, RoundedCornerShape(4.dp))
                    .border(1.dp, MonoColors.Border, RoundedCornerShape(4.dp))
                    .padding(16.dp)
            ) {
                Text(
                    text = "No friends synced yet. Tap LOGIN first, then tap REFRESH INBOX.",
                    color = MonoColors.TextMuted,
                    fontSize = 12.sp,
                    fontFamily = FontFamily.Monospace
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(friendList, key = { it.id }) { friend ->
                    val sentToday = (friend.lastSent ?: "").startsWith(todayDate)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(MonoColors.PanelBg, RoundedCornerShape(4.dp))
                            .border(1.dp, MonoColors.Border, RoundedCornerShape(4.dp))
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(
                            checked = friend.enabled,
                            onCheckedChange = { onToggleFriend(friend.id, it) },
                            colors = CheckboxDefaults.colors(
                                checkedColor = MonoColors.ButtonWhite,
                                uncheckedColor = MonoColors.TextMuted,
                                checkmarkColor = MonoColors.BgDark
                            )
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = friend.name,
                                color = MonoColors.TextWhite,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = if (sentToday) "SENT TODAY" else "PENDING",
                                color = if (sentToday) MonoColors.StatusGreen else MonoColors.TextMuted,
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace
                            )
                        }
                        Spacer(modifier = Modifier.width(6.dp))
                        OutlinedButton(
                            onClick = { onSendTest(friend.id, friend.name) },
                            enabled = !isRunning,
                            shape = RoundedCornerShape(4.dp)
                        ) {
                            Text("TEST", color = MonoColors.TextWhite, fontSize = 11.sp)
                        }
                    }
                }
            }
        }
    }
}
```

Create `android/app/src/main/java/com/tiktokstreakbot/ui/ScheduleTab.kt`:

```kotlin
package com.tiktokstreakbot.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tiktokstreakbot.data.AppConfig
import com.tiktokstreakbot.data.MessageMode

@Composable
fun ScheduleTab(
    config: AppConfig,
    saveFeedback: String?,
    onSave: (Boolean, String, String, Boolean, MessageMode, String, String) -> Unit
) {
    var enabled by remember(config.schedule.enabled) { mutableStateOf(config.schedule.enabled) }
    var dailyTime by remember(config.schedule.time) { mutableStateOf(config.schedule.time) }
    var rolloverTime by remember(config.schedule.rolloverTime) { mutableStateOf(config.schedule.rolloverTime) }
    var autoBoot by remember(config.schedule.autoSendOnBoot) { mutableStateOf(config.schedule.autoSendOnBoot) }
    var mode by remember(config.messages.mode) { mutableStateOf(config.messages.mode) }
    var defaultText by remember(config.messages.defaultText) { mutableStateOf(config.messages.defaultText) }
    var poolText by remember(config.messages.customPool) {
        mutableStateOf(config.messages.customPool.joinToString("\n"))
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(MonoColors.PanelBg, RoundedCornerShape(4.dp))
                .border(1.dp, MonoColors.Border, RoundedCornerShape(4.dp))
                .padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("ENABLE AUTOMATIC SCHEDULE", color = MonoColors.TextWhite, fontSize = 13.sp, fontWeight = FontWeight.Bold)
            Switch(checked = enabled, onCheckedChange = { enabled = it })
        }

        OutlinedTextField(
            value = dailyTime,
            onValueChange = { dailyTime = it },
            label = { Text("DAILY RUN TIME (24H HH:MM)") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )

        OutlinedTextField(
            value = rolloverTime,
            onValueChange = { rolloverTime = it },
            label = { Text("ROLLOVER RESET TIME (24H HH:MM)") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(MonoColors.PanelBg, RoundedCornerShape(4.dp))
                .border(1.dp, MonoColors.Border, RoundedCornerShape(4.dp))
                .padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("AUTO-SEND CATCH-UP ON REBOOT", color = MonoColors.TextWhite, fontSize = 12.sp)
            Switch(checked = autoBoot, onCheckedChange = { autoBoot = it })
        }

        Text(
            text = "MESSAGE MODE",
            color = MonoColors.TextMuted,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            fontFamily = FontFamily.Monospace
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            MessageMode.entries.forEach { option ->
                val selected = mode == option
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .background(
                            if (selected) MonoColors.ButtonWhite else MonoColors.PanelBg,
                            RoundedCornerShape(4.dp)
                        )
                        .border(1.dp, MonoColors.Border, RoundedCornerShape(4.dp))
                        .clickable { mode = option }
                        .padding(vertical = 10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = option.name,
                        color = if (selected) MonoColors.BgDark else MonoColors.TextWhite,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }

        OutlinedTextField(
            value = defaultText,
            onValueChange = { defaultText = it },
            label = { Text("DEFAULT MESSAGE") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )

        OutlinedTextField(
            value = poolText,
            onValueChange = { poolText = it },
            label = { Text("CUSTOM MESSAGE POOL (ONE PER LINE)") },
            minLines = 4,
            maxLines = 8,
            modifier = Modifier.fillMaxWidth()
        )

        if (!saveFeedback.isNullOrBlank()) {
            Text(
                text = saveFeedback,
                color = if (saveFeedback.startsWith("Saved")) MonoColors.StatusGreen else MonoColors.StatusRed,
                fontSize = 12.sp,
                fontFamily = FontFamily.Monospace
            )
        }

        Button(
            onClick = { onSave(enabled, dailyTime, rolloverTime, autoBoot, mode, defaultText, poolText) },
            colors = ButtonDefaults.buttonColors(
                containerColor = MonoColors.ButtonWhite,
                contentColor = MonoColors.BgDark
            ),
            shape = RoundedCornerShape(4.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("SAVE SETTINGS", fontWeight = FontWeight.Bold)
        }

        Spacer(modifier = Modifier.height(16.dp))
    }
}
```

- [ ] **Step 5: Create `ui/MainActivity.kt` and `ui/LoginWebViewActivity.kt`**

Create `android/app/src/main/java/com/tiktokstreakbot/ui/MainActivity.kt`:

```kotlin
package com.tiktokstreakbot.ui

import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tiktokstreakbot.data.AuthState

class MainActivity : ComponentActivity() {

    private val viewModel: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            TikTokStreakTheme {
                Surface(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(MonoColors.BgDark)
                        .safeDrawingPadding(),
                    color = MonoColors.BgDark
                ) {
                    MainScreen(viewModel)
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        viewModel.refreshPermissions()
        viewModel.refreshAuthNow()
    }
}

@Composable
private fun MainScreen(vm: MainViewModel) {
    val context = LocalContext.current
    val config by vm.config.collectAsState()
    val logs by vm.logs.collectAsState()
    val authState by vm.authState.collectAsState()
    val isRunning by vm.isRunning.collectAsState()
    val countdown by vm.countdown.collectAsState()
    val todayDate by vm.todayDate.collectAsState()
    val pulse by vm.statusPulse.collectAsState()
    val perms by vm.permissions.collectAsState()
    val saveFeedback by vm.saveFeedback.collectAsState()

    var activeTab by remember { mutableIntStateOf(0) } // 0 = ACTIVITY LOG default

    val loginLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        vm.refreshAuthNow()
    }

    val notifLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {
        vm.refreshPermissions()
    }

    Column(modifier = Modifier.fillMaxSize()) {
        // Header bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(MonoColors.PanelBg)
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column {
                Text(
                    text = "TIKTOK STREAK BOT",
                    color = MonoColors.TextWhite,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace
                )
                Spacer(modifier = Modifier.height(3.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val dotColor = when {
                        authState == AuthState.CONNECTED && pulse -> MonoColors.StatusGreenPulse
                        authState == AuthState.CONNECTED -> MonoColors.StatusGreen
                        pulse -> MonoColors.StatusRedPulse
                        else -> MonoColors.StatusRed
                    }
                    Box(
                        modifier = Modifier
                            .size(9.dp)
                            .background(dotColor, CircleShape)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    val statusLabel = when (authState) {
                        AuthState.CONNECTED -> "CONNECTED"
                        AuthState.DISCONNECTED -> "DISCONNECTED"
                        AuthState.SESSION_EXPIRED -> "EXPIRED"
                    }
                    Text(
                        text = statusLabel,
                        color = MonoColors.TextMuted,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace
                    )
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Button(
                    onClick = { vm.runNow() },
                    enabled = !isRunning,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MonoColors.ButtonWhite,
                        contentColor = MonoColors.BgDark
                    ),
                    shape = RoundedCornerShape(4.dp)
                ) {
                    Text(
                        text = if (isRunning) "BUSY" else "RUN NOW",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold
                    )
                }

                val authBtnLabel = when (authState) {
                    AuthState.CONNECTED -> "LOGOUT"
                    AuthState.DISCONNECTED -> "LOGIN"
                    AuthState.SESSION_EXPIRED -> "RE-LOGIN"
                }
                OutlinedButton(
                    onClick = {
                        if (authState == AuthState.CONNECTED) {
                            vm.logout()
                        } else {
                            loginLauncher.launch(Intent(context, LoginWebViewActivity::class.java))
                        }
                    },
                    shape = RoundedCornerShape(4.dp)
                ) {
                    Text(authBtnLabel, color = MonoColors.TextWhite, fontSize = 11.sp)
                }
            }
        }

        // Auto-hiding permission setup strip
        if (!perms.allGranted) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MonoColors.WarningBg)
                    .border(1.dp, MonoColors.WarningBorder)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = "BACKGROUND SETUP REQUIRED FOR LOCKED-SCREEN RUNS",
                    color = MonoColors.TextWhite,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace
                )
                if (!perms.batteryUnrestricted) {
                    PermissionRow("Unrestricted Battery") {
                        runCatching { context.startActivity(PermissionHelper.batteryExemptionIntent(context)) }
                    }
                }
                if (!perms.exactAlarmsAllowed) {
                    PermissionRow("Exact Alarms") {
                        runCatching { context.startActivity(PermissionHelper.exactAlarmSettingsIntent(context)) }
                    }
                }
                if (!perms.notificationsAllowed && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    PermissionRow("Notifications") {
                        notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    }
                }
            }
        }

        // Sharp monochrome 3-tab strip (ACTIVITY LOG default)
        val tabTitles = listOf("ACTIVITY LOG", "FRIENDS", "SCHEDULE")
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(MonoColors.BgDark)
                .padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            tabTitles.forEachIndexed { idx, title ->
                val selected = activeTab == idx
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .background(
                            if (selected) MonoColors.ActiveBg else MonoColors.PanelBg,
                            RoundedCornerShape(4.dp)
                        )
                        .border(
                            1.dp,
                            if (selected) MonoColors.ButtonWhite else MonoColors.Border,
                            RoundedCornerShape(4.dp)
                        )
                        .clickable {
                            activeTab = idx
                            vm.clearSaveFeedback()
                        }
                        .padding(vertical = 10.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = title,
                        color = if (selected) MonoColors.TextWhite else MonoColors.TextMuted,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace
                    )
                }
            }
        }

        // Active tab body
        Box(modifier = Modifier.weight(1f)) {
            when (activeTab) {
                0 -> ActivityLogTab(
                    config = config,
                    todayDate = todayDate,
                    countdown = countdown,
                    logs = logs,
                    onClearLogs = { vm.clearLogs() }
                )
                1 -> FriendsTab(
                    config = config,
                    todayDate = todayDate,
                    isRunning = isRunning,
                    onRefreshInbox = { vm.refreshInbox() },
                    onToggleFriend = { uid, en -> vm.toggleFriend(uid, en) },
                    onSendTest = { uid, name -> vm.sendTest(uid, name) }
                )
                2 -> ScheduleTab(
                    config = config,
                    saveFeedback = saveFeedback,
                    onSave = { en, daily, roll, boot, mode, defTxt, poolTxt ->
                        vm.saveScheduleAndMessages(en, daily, roll, boot, mode, defTxt, poolTxt)
                    }
                )
            }
        }
    }
}

@Composable
private fun PermissionRow(label: String, onGrant: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            color = MonoColors.ButtonWhite,
            fontSize = 12.sp,
            fontFamily = FontFamily.Monospace
        )
        OutlinedButton(onClick = onGrant, shape = RoundedCornerShape(4.dp)) {
            Text("ALLOW", color = MonoColors.TextWhite, fontSize = 11.sp)
        }
    }
}
```

Create `android/app/src/main/java/com/tiktokstreakbot/ui/LoginWebViewActivity.kt`:

```kotlin
package com.tiktokstreakbot.ui

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.graphics.Color
import android.os.Bundle
import android.os.Message
import android.view.Gravity
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import com.tiktokstreakbot.TikTokStreakApp
import com.tiktokstreakbot.engine.DomScriptParser
import com.tiktokstreakbot.engine.TikTokDomScripts
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class LoginWebViewActivity : ComponentActivity() {

    private var webView: WebView? = null
    private var popupDialog: AlertDialog? = null
    private var loginCompleted = false

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#121212"))
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }

        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(Color.parseColor("#1A1A1A"))
            setPadding(24, 24, 24, 24)
            gravity = Gravity.CENTER_VERTICAL
        }

        val title = TextView(this).apply {
            text = "LOGIN TO TIKTOK"
            setTextColor(Color.WHITE)
            textSize = 14f
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }

        val cancelBtn = Button(this).apply {
            text = "CANCEL"
            setOnClickListener {
                setResult(RESULT_CANCELED)
                finish()
            }
        }

        topBar.addView(title)
        topBar.addView(cancelBtn)

        val wv = WebView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
            configureLoginWebView(this)
        }
        webView = wv

        root.addView(topBar)
        root.addView(wv)
        setContentView(root)

        wv.loadUrl(TikTokDomScripts.TIKTOK_MESSAGES_URL)
        startLoginPolling(wv)
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun configureLoginWebView(target: WebView) {
        target.settings.javaScriptEnabled = true
        target.settings.domStorageEnabled = true
        target.settings.databaseEnabled = true
        target.settings.userAgentString = TikTokDomScripts.DESKTOP_USER_AGENT
        target.settings.javaScriptCanOpenWindowsAutomatically = true
        target.settings.setSupportMultipleWindows(true)

        val cm = CookieManager.getInstance()
        cm.setAcceptCookie(true)
        cm.setAcceptThirdPartyCookies(target, true)

        target.webViewClient = WebViewClient()
        target.webChromeClient = object : WebChromeClient() {
            override fun onCreateWindow(
                view: WebView?,
                isDialog: Boolean,
                isUserGesture: Boolean,
                resultMsg: Message?
            ): Boolean {
                val popup = WebView(this@LoginWebViewActivity).apply {
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.userAgentString = TikTokDomScripts.DESKTOP_USER_AGENT
                    cm.setAcceptThirdPartyCookies(this, true)
                    webViewClient = WebViewClient()
                    webChromeClient = object : WebChromeClient() {
                        override fun onCloseWindow(window: WebView?) {
                            popupDialog?.dismiss()
                        }
                    }
                }
                popupDialog?.dismiss()
                popupDialog = AlertDialog.Builder(this@LoginWebViewActivity)
                    .setView(popup)
                    .setNegativeButton("Close") { d, _ -> d.dismiss() }
                    .setOnDismissListener {
                        runCatching { popup.destroy() }
                    }
                    .show()

                val transport = resultMsg?.obj as? WebView.WebViewTransport ?: return false
                transport.webView = popup
                resultMsg.sendToTarget()
                return true
            }
        }
    }

    private fun startLoginPolling(wv: WebView) {
        val app = application as TikTokStreakApp
        lifecycleScope.launch {
            while (isActive && !loginCompleted) {
                delay(1000L)
                wv.evaluateJavascript(TikTokDomScripts.SCRIPT_CHECK_LOGIN_STATE) { raw ->
                    if (loginCompleted) return@evaluateJavascript
                    val check = DomScriptParser.parseLoginCheck(raw)
                    if (check.hasPositiveSignal) {
                        loginCompleted = true
                        app.sessionStore.markAuthenticated()
                        app.logStore.append("✓ TikTok login successful! Session saved.")
                        setResult(RESULT_OK)
                        finish()
                    }
                }
            }
        }
    }

    override fun onDestroy() {
        popupDialog?.dismiss()
        popupDialog = null
        webView?.let { wv ->
            runCatching { CookieManager.getInstance().flush() }
            runCatching { wv.stopLoading() }
            runCatching { wv.destroy() }
        }
        webView = null
        super.onDestroy()
    }
}
```

- [ ] **Step 6: Commit Application container and UI layer**

```bash
git add android/app/src/main/java/com/tiktokstreakbot/TikTokStreakApp.kt android/app/src/main/java/com/tiktokstreakbot/ui/
git commit -m "feat(android): add monochrome Compose UI, permission strip, and interactive login WebView"
```

---

### Task 6: Android Documentation, CI Verification & Release Readiness

**Files:**
- Create: `android/README.md`

**Interfaces:**
- Consumes: All tasks 1–5 committed on branch + `.github/workflows/release.yml`.
- Produces: Concise sideloading & release keystore guide (`android/README.md`) and verified green GitHub Actions run (`build-android` unit tests + APK artifact) plus verified green Python test suite (`python -m pytest tests/ -v`).

- [ ] **Step 1: Create `android/README.md` with sideload instructions and optional persistent signing key setup**

Create `android/README.md`:

```markdown
# TikTok Streak Bot — Android

Native Kotlin + Jetpack Compose Android version of TikTok Streak Automator.

## Install (Sideload APK)
1. Download `TikTokStreakBot-android.apk` from **GitHub Releases** (or from a **GitHub Actions** workflow artifact).
2. Open the `.apk` on your Android phone and allow **Install unknown apps** when prompted.
3. Launch the app and tap the 3 setup buttons at the top (**Unrestricted Battery**, **Exact Alarms**, **Notifications**) so scheduled background runs fire while your screen is locked.
4. Tap **LOGIN**, sign into TikTok, then go to **FRIENDS -> REFRESH INBOX**, enable your targets, and tap **TEST** to verify delivery.

## Publish Both PC + Android to GitHub Releases
Tag any commit with `v*` and push:
```bash
git tag v1.1.0
git push origin v1.1.0
```
GitHub Actions builds and attaches both `TikTokStreakBot-android.apk` and `TikTokStreakBot-windows.zip` to the GitHub Release.

## Optional: Consistent Release Signing Key (Keeps Login Across APK Updates)
Without a fixed signing key, GitHub Actions signs each build with a fresh debug key (requiring uninstall/reinstall on upgrades). To keep your login and config across updates:
1. Generate a keystore once (requires Java `keytool`):
   ```bash
   keytool -genkeypair -v -keystore release.jks -alias tiktokstreak -keyalg RSA -keysize 2048 -validity 10000
   ```
2. Base64-encode it:
   ```bash
   base64 -w 0 release.jks
   ```
3. Add these 4 Repository Secrets in GitHub (**Settings -> Secrets and variables -> Actions**):
   - `ANDROID_KEYSTORE_BASE64`
   - `ANDROID_KEYSTORE_PASSWORD`
   - `ANDROID_KEY_ALIAS` (`tiktokstreak`)
   - `ANDROID_KEY_PASSWORD`
```

- [ ] **Step 2: Run full Python regression suite and commit `android/README.md`**

Run:
```powershell
python -m pytest tests/ -v
```
Expected: All 65 Python tests PASS.

Commit:
```bash
git add android/README.md
git commit -m "docs(android): add sideloading and GitHub Releases signing guide"
```

- [ ] **Step 3: Push branch and verify GitHub Actions `build-android` workflow runs green**

Run:
```bash
git push origin feat/tiktok-streak-bot
```
Verify on GitHub Actions (`https://github.com/gaykning-crypto/tiktok-streak-bot/actions`) that `Build & Release (Android + Windows)` -> `build-android` completes with:
- `gradle testDebugUnitTest --stacktrace` PASS (all 5 unit test classes green)
- `gradle assembleDebug --stacktrace` PASS
- `TikTokStreakBot-android` APK artifact uploaded cleanly.
