# BLE-Tracker

A privacy-first Android key and item finder for compatible GIF-family Bluetooth Low Energy tags, tested with the GIF8612/OB.

## Features (v0.9.0)

- Save and name multiple trackers, choose icons and reorder the dashboard.
- Ring and stop a tracker; press its physical button to find your phone using a configurable alarm.
- Automatic reconnection, background monitoring with a visible notification, optional restart recovery.
- Find Nearby uses relative Bluetooth signal strength and optional proximity pulses with a selectable system notification sound.
- Optional separation and low-battery notifications, light/dark/system appearance and compact cards.
- Local JSON backup and restore of saved tracker identities, names, order and settings. Restore replaces the current list only after confirmation. Sound references may need reselecting on a different phone; battery and connection status are read afresh.
- No Internet permission, advertising SDKs, analytics, GPS fixes, accounts or cloud service. Android's BLE permissions and Location switch may still be required for discovery. System file pickers can offer storage providers; choose local storage for an offline backup.

## Compatible devices

The GIF8612/OB advertises service FFE0. The app verifies the expected GATT alert and notification characteristics before use. A candidate identifier comes from the first six bytes of the eleven-byte manufacturer payload (company 0x0105); otherwise the address is used. Neither is authenticated, and address fallback cannot follow rotated addresses. Multiple phones cannot connect to the tested tracker at once. Signal strength is not exact distance, direction or geographic location.

## Install and build

Download the APK from [GitHub Releases](https://github.com/art101mark46/BLE-Tracker/releases). Current builds are debug APKs; Android may require uninstalling an earlier build if the signing keys differ. Export a backup before uninstalling.

Open in Android Studio (JDK 17, Android SDK 35) or run `gradle --no-daemon :app:testDebugUnitTest :app:assembleDebug` using Gradle 8.9. The GitHub Actions workflow builds and tests on main, and attaches the APK when a version tag is pushed.

See [hardware test plan](docs/tracker-testing.md). Stable release signing and alternative distribution are planned for v1.0.
