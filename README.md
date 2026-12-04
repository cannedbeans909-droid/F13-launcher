# MinimalUI Galaxy F13 — v13 Stability Update

MinimalUI is a lightweight Android launcher for stock, unrooted Android devices such as the Samsung Galaxy F13. The interface is a bundled HTML/CSS/JavaScript page in one WebView with a small native Kotlin bridge. No third-party runtime libraries have been added. Minimum Android version: 8.0 (API 26). Compile/target SDK: 34.

## v13 fixes

- Removed the duplicate simulated status bar. Android's real status bar remains visible.
- Removed the Essentials / Social / Media / Finance / New folder tile strip from the home screen.
- Removed app star/favourite buttons and Favorites-first sorting from the app drawer. App sorting is now A–Z or Z–A.
- Fixed the home layout's flex sizing: the app list has a constrained, independently scrollable area and cannot slide underneath the quick-note card or bottom dock.
- Kept the quick-note card in normal layout flow instead of allowing it to cover app rows.
- Increased scroll containment on the home app list to reduce accidental page-level scroll movement.

## Retained features

- Native installed-app icons with a small in-memory LRU cache.
- App drawer search, A–Z / Z–A sorting, category filters, and locally hidden apps.
- Home weather widget via Open-Meteo, cached for 30 minutes; no GPS permission.
- Battery dashboard reads on demand / launcher resume; no persistent battery monitor.
- Media-session controls through Android notification access; player support varies.
- Notification hub with app grouping; notification access is optional.
- Focus mode filters selected apps from MinimalUI's home list and drawer only; it does not suspend apps or alter Android Do Not Disturb.
- Backup and restore through Android's document picker. Clipboard history is excluded from backup.
- Pastel gradient wallpaper presets.
- Clipboard shelf captures text only after an explicit user action; no clipboard polling or listener.
- Private DNS helper opens Android's Private DNS settings and copies `dns.adguard-dns.com`; no VPN or DNS interception.
- In-app ambient clock companion; not a replacement for Samsung's lock screen or always-on display.
- Low-power mode and paused WebView timers while the launcher is backgrounded.

## Build with GitHub Actions

For a direct repository build, extract the contents of this archive into the repository root (so `settings.gradle`, `app/`, and `.github/` are at the root), then push to `main` / `master`. Open **Actions → Build MinimalUI v13 APK** and download the `MinimalUI-v13-debug-apk` artifact after a successful run.

The workflow uses JDK 17, Gradle 8.7, Android SDK 34 and build-tools 34.0.0. JavaScript syntax, manifest XML, HTML ID uniqueness and ZIP integrity were checked in the authoring environment. A full Android Gradle build was not run here because the Android SDK/Gradle build environment was unavailable; GitHub Actions is the first full APK compilation test.

## Permissions and limitations

- Notification access is optional and needed for notification and media-session features.
- Modify system settings is needed only for global brightness control.
- Camera permission is requested for camera / flashlight features.
- Private DNS must be confirmed manually in Android Settings.
- A third-party launcher cannot replace Samsung SystemUI, the secure lock screen, the real notification shade, or globally intercept gestures on stock firmware.
- Clipboard history is stored in WebView local storage and is not separately encrypted. Do not capture passwords or other secrets.
- Android manages RAM reclamation. MinimalUI does not force-kill apps or run a RAM-cleaner service.
- No `VpnService`, root requirement, VPN permission prompt, DNS proxy, new foreground/background service, analytics SDK, or external runtime library is included.
