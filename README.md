# RSOS Lock

A lightweight, OLED-dark Android 12 (`API 31`) visual gatekeeper layer designed for rooted custom ROMs (LineageOS 19.1 / RSOS) where the native system screen lock is set to **None** so background services (Tailscale VPN, SSH daemon, Termux) boot immediately and stay unrestricted.

## Screenshots

| Lock Screen (Swipe + Battery Bar) | Lock Screen (PIN Mode) | Control Panel |
| :---: | :---: | :---: |
| ![Lock Screen Swipe Mode with Top Battery Bar](docs/screenshots/01-lock-swipe.png) | ![Lock Screen PIN Mode](docs/screenshots/05-lock-pin.png) | ![RSOS Control Panel](docs/screenshots/02-control-panel.png) |
| Swipe unlock with top battery progress bar, charging state (`Charging` / `Not Plugged` / `Charging Suspended`), and percentage | 4–6 digit salted SHA-256 PIN entry with brute-force cooldown protection | Security & PIN status, Target Main Launcher picker, and Notification Panel Guard |

| Lock Screen Display Controls | Face Recognition & Permissions Health | Set Security PIN |
| :---: | :---: | :---: |
| ![Lock Screen Display Controls](docs/screenshots/06-control-panel-display.png) | ![Face Recognition and Permissions Health](docs/screenshots/03-control-panel-face-permissions.png) | ![Set Security PIN Dialog](docs/screenshots/04-set-pin-dialog.png) |
| Sliders for clock visibility, `12H`/`24H` time format, and battery bar, percentage, and charging status toggles | Offline multi-user face profiles (`7` samples), camera permission status, overlay, battery, and `su` health | 4–6 digit PIN setup modal accessible from the Control Panel |

| Fingerprint Gestures (Screen-Off / Screen-On) | Fingerprint Setup & Timing Tuning |
| :---: | :---: |
| ![Fingerprint Gestures Controls](docs/screenshots/07-control-panel-fingerprint-gestures.png) | ![Fingerprint Setup and Timing Tuning](docs/screenshots/08-control-panel-fingerprint-setup.png) |
| Master toggle (dims child rows when off) with Screen-Off (`Wake Screen`, `Flashlight`, `Disabled`) and Screen-On (`Lock Screen`, `RSOS Control Panel`, `Power Options`, `Flashlight`, `Open App`, `Disabled`) dropdowns | Collapsible node setup with `/dev/input/eventX` field, `Detect` picker, 5s live-tap `Test` confirmation, and `Long-tap` (`400–800 ms`) / `Double-tap` (`200–400 ms`) sliders |

## Key Features

- **Non-Home Gatekeeper Architecture:** `MainActivity` intentionally omits `CATEGORY_HOME`. Unlocking forwards directly to your chosen launcher (e.g., Trebuchet), and Home, Recents, app switching, and notification gestures work natively while unlocked.
- **Zero-Flash Screen-Off Staging:** `LockMonitorService` (`START_STICKY`) listens for `ACTION_SCREEN_OFF` and `ACTION_SCREEN_ON` and stages `MainActivity` on `SCREEN_OFF` so waking the phone never flashes the launcher.
- **Direct-Boot & Task-Removal Resilience:** `BootReceiver` (`directBootAware="true"`) starts `LockMonitorService` and engages the lock on `LOCKED_BOOT_COMPLETED` / `BOOT_COMPLETED`, while `onTaskRemoved()` schedules restart via `AlarmManager`.
- **Two Lock Modes:**
  - **Mode A (No PIN Configured):** OLED dark screen (`#0A0B0E`) with clock/date, live `Services Active` indicator, and a bottom horizontal `Swipe to unlock →` slider (`>= 85%` threshold).
  - **Mode B (4–6 Digit PIN):** Salted SHA-256 PIN verification (`SecurityPrefs` on Device-Protected Storage), animated 4–6 dot indicator, 3×4 tactile keypad, shake + red error flash, and reboot-safe escalating brute-force lockouts (`5 -> 30s`, `10 -> 2m`, `15+ -> 5m` cap) managed by `LockoutManager`.
- **Top Battery Bar & Customizable Clock Display:**
  - Displays a rounded battery progress bar at the top of the lock screen alongside a centered charging state label (`Charging`, `Not Plugged`, or `Charging Suspended`) and right-aligned battery percentage.
  - Dynamically interpolates the battery bar from red (`<= 15%`) through amber (`50%`) to green (`100%`) while unplugged or suspended, and uses cyan (`#38BDF8`) whenever actively charging (`BatteryStatusHelper`).
  - Control Panel **Lock Screen Display** settings include sliders to show/hide the lock-screen clock, switch between `12H` and `24H` time formats (`ClockFormatter`), and independently show/hide the battery progress bar, percentage, and charging status label.
- **Passive Offline Face Recognition (Personalization Only):**
  - Strictly a non-authentication personalization layer for lock-screen greetings (`Hello, {username}` + `Good Morning` / `Good Afternoon` / `Good Evening`). When a face fails to match with `> 90%` non-match confidence across consecutive frames, displays `Hello, Intruder`; lower-confidence or uncertain matches remain silent with nothing displayed. Never unlocks the device or bypasses PIN/swipe checks.
  - Runs 100% locally via CameraX front-camera `ImageAnalysis`, standalone Google ML Kit Face Detection, and bundled `mobilefacenet.tflite` (`112×112` RGB → `192`-D L2-normalized embedding).
  - Multi-user Room persistence (`FaceUser` + `FaceEmbedding`) encrypted at rest with Android Keystore AES-256-GCM; raw camera frames are discarded immediately after embedding extraction.
  - CameraX is bound only to the visible `MainActivity` lifecycle and stops automatically once a user is matched, on timeout, or on `ACTION_SCREEN_OFF`.
- **Capacitive Fingerprint Gestures (No Biometrics Required):**
  - Turns the fingerprint sensor into a state-aware capacitive hardware button inside `LockMonitorService` without Android's native screen lock or enrolled fingerprint templates.
  - Default mapping:
    - **Screen Off:** Single Tap / Long Tap → Wake Screen (`Double Tap` ignored).
    - **Screen On (Home / Unlocked):** Single Tap → Lock Screen, Double Tap → Open RSOS Control Panel, Long Tap → Power Options.
    - **Inside RSOS Lock:** All taps ignored to prevent accidental loops.
  - Extra selectable dropdown actions: **Flashlight** toggle (both Screen-Off and Screen-On, synced via `CameraManager.TorchCallback`) and **Open App** (Screen-On / Unlocked only, with a per-gesture installed-app picker).
  - Single blocking `su -c "exec getevent -lt /dev/input/eventX"` reader process (zero polling, no permanent wake lock, capped exponential backoff restart, auto-pause on screen off when screen-off gestures are disabled, and live reload via `OnSharedPreferenceChangeListener`).
  - Control Panel **Fingerprint Gestures** card includes a master toggle (default **Off** until the node is confirmed), customizable dropdowns, collapsible **Setup & Timing Tuning** (`Detect`, 5s live-tap `Test`, `400–800 ms` long-tap threshold slider, `200–400 ms` double-tap window slider).
- **Hardware, Navigation & Power-Menu Guards (While Locked):**
  - Hides navigation bars via `WindowInsetsController`, consumes Back via `OnBackPressedCallback`, and blocks `KEYCODE_VOLUME_UP`, `KEYCODE_VOLUME_DOWN`, and `KEYCODE_VOLUME_MUTE` in `dispatchKeyEvent()`.
  - Gesture-navigation escape shield (`TYPE_APPLICATION_OVERLAY` + `LockMonitorService` foreground watchdog) prevents switching to Recents or other apps while locked.
  - Configurable **Notification Panel Guard** in Control Panel hides the status bar (`shortEdges` cutout mode) and collapses pull-down attempts while locked.
  - Asynchronously toggles `persist.rsos.locked` (`1` locked / `0` unlocked) via `su -c setprop` and handles `com.rsos.lock.ACTION_POWER_LONG_PRESS` (plus root fallback focus dismissal) with an auto-dismissing `"Unlock First"` warning banner.
- **Built-in Control Panel:** PIN-protected when locked and a PIN is set; manages Set/Update/Remove PIN, Target Main Launcher picker (excluding `com.rsos.lock`), Notification Panel Guard toggle, **Lock Screen Display** toggles (`12H`/`24H` clock and top battery indicators), **Face Recognition** user enrollment & management (Add, Edit Name, Re-enroll, Delete), **Fingerprint Gestures** mapping, node detection/testing, and timing tuning, and live System Permissions Health checks (`SYSTEM_ALERT_WINDOW`, battery optimization exemption, camera permission, and `su` root access).

## Project Structure

- `app/src/main/AndroidManifest.xml` — Permissions (`SYSTEM_ALERT_WINDOW`, `CAMERA`, `WAKE_LOCK`, etc.), `<queries>` for Home launchers and launchable apps, Direct-Boot components, non-Home `MainActivity`, `FaceEnrollmentActivity`
- `app/src/main/assets/` — Bundled offline `mobilefacenet.tflite` model and `MODEL_INFO.md`
- `app/src/main/java/com/rsos/lock/`
  - `MainActivity.kt` — Lock screen (Mode A / B), Control Panel, modals, hardware/nav guards, visible camera lifecycle, live clock & battery UI
  - `BatteryStatusHelper.kt` — Battery percentage, charging state (`Charging` / `Not Plugged` / `Charging Suspended`), and red-to-green / charging color mapping
  - `ClockFormatter.kt` — `12H` (`h:mm AM/PM`) and `24H` (`HH:mm`) lock-screen clock and date formatting
  - `LockMonitorService.kt` — Persistent foreground service (`RSOS Security Layer`), screen receiver, overlay guards
  - `BootReceiver.kt` — Direct-Boot & boot receiver
  - `SecurityPrefs.kt` — Device-protected `SharedPreferences`, random 16-byte salted SHA-256 PIN storage, passive greeting, and display/battery visibility preferences
  - `LockoutManager.kt` — Reboot-safe brute-force attempt tracking & escalating cooldowns
  - `RootPropertyHelper.kt` — Async `su` helper for `persist.rsos.locked` and focus/shade guards
  - `SwipeToUnlockView.kt` — Custom horizontal unlock slider
  - `LauncherUtils.kt`, `LauncherAdapter.kt`, `LauncherAppInfo.kt` — Installed Home launcher & launchable app discovery, forwarding, and per-gesture app launching
  - `data/` — `FaceDatabase.kt`, `FaceUser.kt`, `FaceEmbedding.kt`, `FaceUserWithEmbeddings.kt`, `FaceUserDao.kt`, `EmbeddingCrypto.kt`, `FaceRepository.kt`
  - `face/` — `FaceCameraManager.kt`, `FaceDetector.kt`, `FaceEmbedder.kt`, `FaceEnrollmentManager.kt`, `FaceMatcher.kt`, `FaceRecognitionManager.kt`, `FaceRecognitionResult.kt`
  - `fingerprint/` — `FingerprintGestureConfig.kt`, `FingerprintEventParser.kt`, `FingerprintGestureDetector.kt`, `FingerprintActionExecutor.kt`, `FingerprintGestureController.kt`
  - `ui/` — `FaceControlPanel.kt`, `FaceEnrollmentActivity.kt`, `FaceUserAdapter.kt`, `FaceRecognitionView.kt`, `FingerprintControlPanel.kt`
- `app/src/main/res/` — OLED XML layouts, vector icons, and drawables
- `app/src/test/java/com/rsos/lock/` — JVM unit tests (`BatteryStatusHelperTest.kt`, `ClockFormatterTest.kt`, `LockoutManagerTest.kt`, `FaceMatcherTest.kt`, `GreetingFormatterTest.kt`, `EmbeddingSerializationTest.kt`, `FingerprintEventParserTest.kt`, `FingerprintGestureDetectorTest.kt`)

## Setup & Permissions on Device

1. Build and install the debug APK (or signed release APK) on Android 12+ (`minSdk = 31`, `targetSdk = 31`).
2. Set the system screen lock in Android Settings to **None**.
3. Open **RSOS Lock → Control Panel**:
   - Grant **Display Over Other Apps** (`SYSTEM_ALERT_WINDOW`) for instant wake staging and gesture-escape shielding.
   - Grant **Battery Optimization Exempt** so `LockMonitorService` stays active.
   - Allow **RSOS Lock** in **Magisk / KernelSU → Superuser** and tap **Test su** to enable `persist.rsos.locked`, power-menu dismissal, and notification shade collapse.
   - Select your **Target Main Launcher** and optionally set a 4–6 digit PIN.
   - Optionally grant **Camera** permission under **Face Recognition** and tap **+ Add User** to enroll 7 local face samples for personalized greetings.
   - Optionally expand **Fingerprint Gestures → Setup & Timing Tuning**, tap **Detect** (or enter `/dev/input/eventX`), tap **Test** and touch the sensor to confirm it, then toggle **Enable fingerprint gesture listener** on.

## Building & Testing

```powershell
# Run JVM unit tests and build debug + release APKs
.\gradlew.bat testDebugUnitTest assembleDebug assembleRelease
```
