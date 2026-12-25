# BLE-Tracker

Clean Android Bluetooth LE diagnostics for the GIF8612/OB tracker.

## Current prototype: Tracker Inspector 0.1.0
- Scans BLE advertisements and shows name, current address, RSSI and advertised service UUIDs.
- Connects to a selected device and lists discovered GATT services, characteristics and properties.
- Offers a read-only Battery Service (180F/2A19) read when supported.
- Sends no characteristic writes or undocumented commands.
- Contains no advertising/analytics SDKs and requests no internet permission.

The tracker has previously appeared with a resolvable private address (RPA), so its displayed Bluetooth address may change and must not be treated as a stable identity.

## Build
Open this repository in Android Studio (JDK 17+, Android SDK 35), sync Gradle, then select **Build > Build Bundle(s) / APK(s) > Build APK(s)**.

A GitHub Actions workflow builds a debug APK on pushes to `main` and via manual workflow dispatch. Download it from the workflow run's Artifacts section.

## Next
Use the diagnostic output to establish the exact GATT characteristics and their properties. Only then should we consider carefully controlled protocol experiments.
