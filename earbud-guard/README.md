# Earbud Guard — BLE left-behind MVP

A native Kotlin Android app that monitors a user-entered BLE MAC address **without pairing or connecting to the earbud**. It alerts when Android has not received an advertisement from that address for 10 seconds, then saves the phone's location.

## How it works

- The user enters a BLE MAC address in `AA:BB:CC:DD:EE:FF` format.
- The app starts one filtered BLE scan in a user-started foreground service. A watchdog checks the last-seen time once per second and triggers one alert after 10 seconds without a matching advertisement. When the address is seen again, the alert is re-armed.
- At the missing-device threshold, the app posts the notification immediately and saves the phone's last known location. If a fresh phone location arrives shortly afterward, the same notification/event is updated.
- Scan results and saved location remain on the phone. The app does not upload them.

The scanner is kept active rather than stopped/restarted every 10 seconds; restarting scans repeatedly can be throttled by Android. `SCAN_MODE_LOW_LATENCY` is used to make the 10-second timeout useful, so long monitoring sessions can use more battery. Android recommends time-limiting BLE scans where possible. See [Android BLE scanning guidance](https://developer.android.com/develop/connectivity/bluetooth/ble/find-ble-devices) and [background BLE guidance](https://developer.android.com/develop/connectivity/bluetooth/ble/background).

## Important limitations

- The app can only detect a device while it is advertising BLE packets. Some earbuds stop advertising while connected, advertise only in pairing mode, or use a vendor-specific locator network. If there are no advertisements, the app will report “not detected” even when the earbuds are nearby.
- The address must be the BLE address used in advertisements and must remain stable. Earbuds can use rotating/private addresses; a classic Bluetooth address shown in Android Settings may not be the BLE address. Some address types cannot be filtered by ordinary third-party apps. Verify the MAC with a BLE scanner while the earbuds are advertising.
- This is not a remote earbud tracker. The map point is the phone's location when the BLE signal disappeared. A missing signal can also be caused by the earbuds being powered off, Bluetooth being disabled, interference, or Android stopping the scan.
- Keep Bluetooth, Location, and notifications enabled. The app uses an ongoing notification while monitoring. Force-stopping the app, some vendor battery controls, or restarting the phone can stop the watcher.
- Minimum supported Android version: Android 12 (API 31). The app needs Nearby devices permissions for BLE scanning, precise Location permission for scan/location compatibility and the phone's last location, and notification permission on Android 13+.
- This is an MVP, not a Play Store release. The sandbox used to create it has no Android SDK or Java compiler, so the APK could not be built or tested on a physical device here.

## Online APK build with GitHub Actions

The project includes `.github/workflows/android-apk.yml`. It works if the Android project is at the repository root or inside a folder named `earbud-guard`.

1. Download and extract the project ZIP.
2. Create a GitHub repository.
3. Upload the extracted project contents to the repository root, including the root `.github/workflows/android-apk.yml`, then commit. If the Android project stays inside an `earbud-guard/` subfolder, the workflow file must still be at the repository root; this workflow supports either layout.
4. Open **Actions** → **Build Android APK**, wait for the run to succeed, then download **earbud-guard-debug-apk** from the run's **Artifacts** section.
5. Extract the downloaded artifact ZIP to get `app-debug.apk`.

The debug APK is for personal testing/sideloading, not a Play Store release. No release-signing key is needed for this debug build. See [GitHub's Gradle Actions guide](https://docs.github.com/en/actions/tutorials/build-and-test-code/java-with-gradle).

## Build and test locally

1. Open this folder in Android Studio with JDK 17 and Android SDK Platform 35 or newer; Gradle wrapper 8.11.1 is included.
2. Or run `./gradlew :app:assembleDebug`; the APK will be in `app/build/outputs/apk/debug/`.
3. Test on a physical Android phone. Find the earbud's BLE address with a BLE scanner while it is advertising, enter the address, grant permissions, and tap **Start BLE monitoring**.
4. Confirm the app shows a recent BLE signal/RSSI. Move out of range or stop the earbud's advertisements; after 10 seconds it should show an alert and the phone's last location.

## Project details

- Package: `com.example.earbudguard`
- Minimum Android version: 12 (API 31)
- Target/compile SDK: 35
- UI: native Android views; no third-party runtime libraries
- Location data: stored locally in SharedPreferences
