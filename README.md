# BLE-Tracker

A privacy-first Android key and item finder for compatible GIF-family Bluetooth Low Energy tags, tested with the GIF8612/OB.

## Features (v1.0.0)

- Save and name multiple trackers, choose icons and reorder the dashboard.
- Ring and stop a tracker; press its physical button to find your phone using a configurable alarm (up to five minutes).
- Automatic reconnection, background monitoring with a visible notification, optional restart recovery.
- Find Nearby uses relative Bluetooth signal strength and optional proximity pulses with a selectable system notification sound, adjustable playback from 350 ms to 2 seconds, and longer previews.
- Optional separation and low-battery notifications, light/dark/system appearance and compact cards.
- Local JSON backup and restore of saved tracker identities, names, order and settings. Restore replaces the current list only after confirmation. Sound references may need reselecting on a different phone; battery and connection status are read afresh.
- No Internet permission, advertising SDKs, analytics, GPS fixes, accounts or cloud service. Android's BLE permissions and Location switch may still be required for discovery. System file pickers can offer storage providers; choose local storage for an offline backup.

## Compatible devices

The GIF8612/OB advertises service FFE0. The app verifies the expected GATT alert and notification characteristics before use. A candidate identifier comes from the first six bytes of the eleven-byte manufacturer payload (company 0x0105); otherwise the address is used. Neither is authenticated, and address fallback cannot follow rotated addresses. Multiple phones cannot connect to the tested tracker at once. Signal strength is not exact distance, direction or geographic location.

## Install and build

Download the APK from [GitHub Releases](https://github.com/art101mark46/BLE-Tracker/releases). Stable releases use BLE-Tracker.apk when the maintainer has configured production signing. Tag builds without signing secrets are explicitly marked as debug pre-releases. Android may require a one-time uninstall when switching signing keys; export a backup first.

Open in Android Studio (JDK 17, Android SDK 35) or run `gradle --no-daemon :app:testDebugUnitTest :app:assembleDebug` using Gradle 8.9. The GitHub Actions workflow builds and tests on main, and attaches an APK when a version tag is pushed. Verified release builds also include a SHA-256 checksum.

See [hardware test plan](docs/tracker-testing.md). See [release signing and distribution](docs/release-signing.md) and [privacy](docs/privacy.md). Hardware acceptance, signing setup and distribution verification are still required before calling the release fully stable.
