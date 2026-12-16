# Earbud Guard — Android MVP

A small native Kotlin Android starter app for a **left-behind alert**. Choose a paired device, start monitoring while it is connected, and the app saves the phone's location and posts a local notification when Android reports the Bluetooth link disconnected.

## What this MVP does

1. Lists devices already paired in Android Bluetooth settings.
2. Keeps a user-started foreground service running with an ongoing notification.
3. Watches Android's low-level Bluetooth ACL connect/disconnect broadcasts and (on supported Android versions) LE Audio profile connection-state broadcasts for the selected device. A short debounce suppresses quick reconnects.
4. On disconnect, requests a fresh phone location for up to 12 seconds, then falls back to the most recent cached phone location if available.
5. Stores the last event on the phone and posts an alert; tapping it opens the saved coordinates in a map app.

## Important scope and limitations

- **This is a phone-location-at-disconnect app, not a tracker inside the earbuds.** Bluetooth alone cannot report the earbuds' location after they leave range. The saved point is where the phone was when the link dropped.
- Android reports a lost connection, not why it happened. Walking out of range, powering the buds off, a dead battery, turning Bluetooth off, or a temporary link drop can all look like a disconnect.
- This version listens for Android's low-level Bluetooth ACL link events and, on supported Android versions, LE Audio profile disconnect events; it **does not scan BLE advertisements**. Android's API identifies the link transport on ACL events, but real-world observability still depends on the phone, Android version, and earbud firmware. Some devices expose only vendor-specific presence signals or advertise intermittently. Test with the exact earbuds; a BLE-presence/Companion Device Manager mode would be a separate feature.
- I interpreted “Nothing 2a” as your **Nothing Phone (2a)**. The earbud model is still unknown; this app lets you select any paired device, but compatibility needs a real-device test.
- Start monitoring while the earbuds are connected. Keep Bluetooth, Location, and notifications enabled. Android shows an ongoing notification while the watcher is active. Force-stopping the app, some battery-management settings, or a phone restart can stop monitoring; reopen the app and start it again.
- The app requests Nearby devices, Location, and (on Android 13+) Notifications permissions. Location is used only to save a phone fix at disconnect; this MVP does not upload or share it.
- This source project is an MVP, not a Play Store-reviewed release. The sandbox has no Android SDK or Java compiler, so the APK could not be built or device-tested here.

## Create the APK online with GitHub Actions

The project includes `.github/workflows/android-apk.yml` for a free debug build workflow (subject to GitHub account limits). To use it:

1. Download and extract the project ZIP.
2. Create a GitHub repository.
3. Upload the **contents of the `earbud-guard` folder** to the repository root, including `.github/workflows/android-apk.yml`, then commit them. The workflow is already configured to run on a push.
4. On GitHub, open the repository's **Actions** tab and select **Build Android APK**. Wait for the run to finish successfully.
5. Open that run, scroll to **Artifacts**, and download **earbud-guard-debug-apk**. The APK inside is `app-debug.apk`.

This is a debug-signed APK for personal testing/sideloading, not a Play Store release. You do not need to put a signing key or password in GitHub for this debug build. GitHub's official Actions guide covers Gradle builds and downloadable workflow artifacts: https://docs.github.com/en/actions/tutorials/build-and-test-code/java-with-gradle

## Build and try it locally

1. Open this folder in Android Studio (JDK 17; Android SDK Platform 35 or newer recommended) and allow Gradle sync. The included Gradle wrapper uses Gradle 8.11.1.
2. Or build from a terminal with `./gradlew :app:assembleDebug`; the debug APK will be under `app/build/outputs/apk/debug/`.
3. Connect a physical Android phone. An emulator is not suitable for testing earbud range.
4. Pair the earbuds in **Settings → Bluetooth** and connect them.
5. Launch **Earbud Guard**, grant Nearby devices, Location, and notification access, select the earbuds, then tap **Start monitoring**.
6. Keep the phone in place and walk away with the earbuds until the Bluetooth connection drops. The phone should save its location and show an alert. Reconnecting resets the alert for the next disconnect.

## Project details

- Package: `com.example.earbudguard`
- Minimum Android version: 10 (API 29)
- Target/compile SDK: 35
- UI: native Android views; no third-party runtime libraries
- Location data: stored locally in SharedPreferences

## Android permission references

- [Bluetooth permissions](https://developer.android.com/develop/connectivity/bluetooth/bt-permissions)
- [BluetoothDevice API](https://developer.android.com/reference/android/bluetooth/BluetoothDevice)
- [Foreground service types](https://developer.android.com/develop/background-work/services/fgs/service-types)
