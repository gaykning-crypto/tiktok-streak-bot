# In-App GitHub Releases Auto-Updater Specification (Android + Windows PC)

## Overview
Adds a lightweight, zero-dependency in-app update checker and 1-tap updater to both the **Windows PC** app (`tiktok_bot/`) and the **Android** app (`android/`), reading official releases from `https://api.github.com/repos/gaykning-crypto/tiktok-streak-bot/releases/latest`.

## Shared Contract
- **Release API:** `https://api.github.com/repos/gaykning-crypto/tiktok-streak-bot/releases/latest` (requires repository visibility set to Public).
- **Version Comparison:** Strips leading `v`/`V`, compares numeric semver tuples (`1.2.0 > 1.1.0`), ignores `draft == true` and `prerelease == true`, and rejects invalid version strings cleanly.
- **Download Host Allowlist:** Download URLs must be `https://` and hosted on `github.com`, `objects.githubusercontent.com`, or `release-assets.githubusercontent.com`.
- **Silent Startup Check:** Both apps check once asynchronously shortly after launch; network/rate-limit/404 errors fail silently so startup and normal operation are never disrupted.
- **CI Auto-Versioning:** `.github/workflows/release.yml` passes `APP_VERSION_NAME` extracted from `v*` git tags into Android Gradle so `BuildConfig.VERSION_NAME` and `versionCode` (`major * 10000 + minor * 100 + patch`) always match the GitHub Release tag automatically.

## Windows PC (`tiktok_bot/`)
- `tiktok_bot/version.py`: Single source of truth `APP_VERSION = "1.2.0"` and `GITHUB_REPO = "gaykning-crypto/tiktok-streak-bot"`.
- `tiktok_bot/updater.py`:
  - `parse_version(raw: str) -> Optional[tuple[int, ...]]` & `is_newer_version(current: str, latest: str) -> bool`
  - `is_trusted_download_url(url: str) -> bool`
  - `check_for_update(current_version: str = APP_VERSION, timeout: float = 8.0) -> Optional[UpdateInfo]` — finds `TikTokStreakBot-windows.zip` asset in latest release JSON.
  - `download_and_apply_windows_update(update: UpdateInfo, progress_cb=None) -> str`:
    - When `sys.frozen` (standalone `.exe` install): downloads zip to `%TEMP%`, extracts into a staging folder (guarding against Zip Slip path traversal), verifies `TikTokStreakBot.exe` exists in the extracted bundle, writes a detached helper `.bat` that waits for current PID to exit → copies updated files via `robocopy /E /NFL /NDL /NJH /NJS` → relaunches `TikTokStreakBot.exe` → cleans up temp files, spawns it detached, and returns `"restarting"`.
    - When running from Python source (non-frozen): opens `update.html_url` in the default browser and returns `"opened_browser"`.
- `tiktok_bot/ui.py`:
  - Hidden-by-default compact monochrome **Update Banner** inserted right below the header (`UPDATE AVAILABLE: vX.Y.Z` + `UPDATE NOW` + `✕`).
  - Manual **`CHECK UPDATES`** button + version label (`v1.2.0`) in `SCHEDULE & CONFIG`.
  - Startup check deferred via `self.after(2500, self._check_updates_background)` (cancelled in `destroy()`).

## Android (`android/`)
- `android/app/build.gradle.kts`: Enables `buildFeatures { buildConfig = true }`, reads optional `APP_VERSION_NAME` env var (`default "1.2.0"`), computes monotonic `versionCode`.
- `android/app/src/main/AndroidManifest.xml` & `res/xml/file_paths.xml`:
  - Adds `<uses-permission android:name="android.permission.REQUEST_INSTALL_PACKAGES" />`.
  - Registers `androidx.core.content.FileProvider` (`${applicationId}.fileprovider`) exposing `<cache-path name="updates" path="updates/" />`.
- `com.tiktokstreakbot.updater.UpdateChecker.kt`:
  - Pure JVM-testable `parseVersion`, `isNewerVersion`, `isTrustedDownloadUrl`, `parseLatestReleaseJson` (extracts `TikTokStreakBot-android.apk` asset), plus `checkForUpdate(currentVersion)` and `downloadApk(url, destFile, onProgress)` using `HttpURLConnection` (supporting GitHub's 302 redirect to `objects.githubusercontent.com` / `release-assets.githubusercontent.com` while re-validating every redirect host!).
- `com.tiktokstreakbot.updater.ApkInstaller.kt`:
  - Checks `packageManager.canRequestPackageInstalls()`; if false, opens `Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES` for this package; if true, launches `Intent(Intent.ACTION_VIEW)` with `FileProvider.getUriForFile(...)`, MIME `application/vnd.android.package-archive`, and `FLAG_GRANT_READ_URI_PERMISSION | FLAG_ACTIVITY_NEW_TASK`.
- UI (`MainViewModel.kt`, `MainActivity.kt`, `ScheduleTab.kt`):
  - Auto-checks on app start (`viewModelScope` IO coroutine, silent on error).
  - Compact green-bordered **Update Banner** below header when an update exists (`UPDATE AVAILABLE: vX.Y.Z` + `UPDATE` / `DOWNLOADING XX%` + `✕`).
  - Manual `CHECK UPDATES` button + current version (`v1.2.0`) footer inside `ScheduleTab`.

## Testing Plan
- `tests/test_updater.py`: Semver parsing/comparison, prerelease/draft skip, trusted host validation (rejects evil hosts & `http://`), Zip Slip rejection, frozen vs non-frozen apply path, mocked `urllib` response & timeout resilience.
- `tests/test_ui_smoke.py`: Update banner hidden by default, shown when `UpdateInfo` arrives, dismiss button hides banner, manual `CHECK UPDATES` button present, startup timer cancelled cleanly in `destroy()`.
- `android/app/src/test/java/com/tiktokstreakbot/updater/UpdateCheckerTest.kt`: Pure-JVM tests for semver comparison, GitHub release JSON parsing, prerelease/draft filtering, missing APK asset handling, and redirect host allowlist validation.
