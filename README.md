# RSOS Lock

A lightweight, OLED-dark Android 12 (`API 31`) visual gatekeeper layer designed for rooted custom ROMs (LineageOS 19.1 / RSOS) where the native system screen lock is set to **None** so background services (Tailscale VPN, SSH daemon, Termux) boot immediately and stay unrestricted.

## Key Features

- **Non-Home Gatekeeper Architecture:** `MainActivity` intentionally omits `CATEGORY_HOME`. Unlocking forwards directly to your chosen launcher (e.g., Trebuchet), and Home, Recents, app switching, and notification gestures work natively while unlocked.
- **Zero-Flash Screen-Off Staging:** `LockMonitorService` (`START_STICKY`) listens for `ACTION_SCREEN_OFF` and `ACTION_SCREEN_ON` and stages `MainActivity` on `SCREEN_OFF` so waking the phone never flashes the launcher.
- **Direct-Boot & Task-Removal Resilience:** `BootReceiver` (`directBootAware="true"`) starts `LockMonitorService` and engages the lock on `LOCKED_BOOT_COMPLETED` / `BOOT_COMPLETED`, while `onTaskRemoved()` schedules restart via `AlarmManager`.
- **Two Lock Modes:**
  - **Mode A (No PIN Configured):** OLED dark screen (`#0A0B0E`) with clock/date, live `Services Active` indicator, and a bottom horizontal `Swipe to unlock →` slider (`>= 85%` threshold).
  - **Mode B (4–6 Digit PIN):** Salted SHA-256 PIN verification (`SecurityPrefs` on Device-Protected Storage), animated 4–6 dot indicator, 3×4 tactile keypad, shake + red error flash, and reboot-safe escalating brute-force lockouts (`5 -> 30s`, `10 -> 2m`, `15+ -> 5m` cap) managed by `LockoutManager`.
- **Hardware, Navigation & Power-Menu Guards (While Locked):**
  - Hides navigation bars via `WindowInsetsController`, consumes Back via `OnBackPressedCallback`, and blocks `KEYCODE_VOLUME_UP`, `KEYCODE_VOLUME_DOWN`, and `KEYCODE_VOLUME_MUTE` in `dispatchKeyEvent()`.
  - Gesture-navigation escape shield (`TYPE_APPLICATION_OVERLAY` + `LockMonitorService` foreground watchdog) prevents switching to Recents or other apps while locked.
  - Configurable **Notification Panel Guard** in Control Panel hides the status bar (`shortEdges` cutout mode) and collapses pull-down attempts while locked.
  - Asynchronously toggles `persist.rsos.locked` (`1` locked / `0` unlocked) via `su -c setprop` and handles `com.rsos.lock.ACTION_POWER_LONG_PRESS` (plus root fallback focus dismissal) with an auto-dismissing `"Unlock First"` warning banner.
- **Built-in Control Panel:** PIN-protected when locked and a PIN is set; manages Set/Update/Remove PIN, Target Main Launcher picker (excluding `com.rsos.lock`), Notification Panel Guard toggle, and live System Permissions Health checks (`SYSTEM_ALERT_WINDOW`, battery optimization exemption, and `su` root access).

## Project Structure

- `app/src/main/AndroidManifest.xml` — Permissions, Direct-Boot components, non-Home `MainActivity`
- `app/src/main/java/com/rsos/lock/`
  - `MainActivity.kt` — Lock screen (Mode A / B), Control Panel, modals, hardware/nav guards
  - `LockMonitorService.kt` — Persistent foreground service (`RSOS Security Layer`), screen receiver, overlay guards
  - `BootReceiver.kt` — Direct-Boot & boot receiver
  - `SecurityPrefs.kt` — Device-protected `SharedPreferences`, random 16-byte salted SHA-256 PIN storage
  - `LockoutManager.kt` — Reboot-safe brute-force attempt tracking & escalating cooldowns
  - `RootPropertyHelper.kt` — Async `su` helper for `persist.rsos.locked` and focus/shade guards
  - `SwipeToUnlockView.kt` — Custom horizontal unlock slider
  - `LauncherUtils.kt`, `LauncherAdapter.kt`, `LauncherAppInfo.kt` — Installed Home launcher discovery & forwarding
- `app/src/main/res/` — OLED XML layouts (`activity_main.xml`, `dialog_pin_setup.xml`, `dialog_launcher_picker.xml`, `item_launcher.xml`), vector icons, and drawables
- `app/src/test/java/com/rsos/lock/LockoutManagerTest.kt` — Unit tests for `LockoutManager` and salted SHA-256 hashing

## Setup & Permissions on Device

1. Install `app/release/app-release.apk` (or build from source) on Android 12 (`minSdk = 31`, `targetSdk = 31`).
2. Set the system screen lock in Android Settings to **None**.
3. Open **RSOS Lock → Control Panel**:
   - Grant **Display Over Other Apps** (`SYSTEM_ALERT_WINDOW`) for instant wake staging and gesture-escape shielding.
   - Grant **Battery Optimization Exempt** so `LockMonitorService` stays active.
   - Allow **RSOS Lock** in **Magisk / KernelSU → Superuser** and tap **Test su** to enable `persist.rsos.locked`, power-menu dismissal, and notification shade collapse.
   - Select your **Target Main Launcher** and optionally set a 4–6 digit PIN.

## Building & Testing

```powershell
# Run JVM unit tests and build debug + release APKs
.\gradlew.bat testDebugUnitTest assembleDebug assembleRelease
```
