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
