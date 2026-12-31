# BLE-Tracker v1.0 hardware acceptance checklist

Use a real GIF8612/OB tag and an Android 14 phone first. Repeat on other Android versions and multiple tags when available.

## Regression

- Add a tag, name it, select icon, check battery, ring/stop, and press its physical button. Confirm phone finder alarm, vibration, stop controls and selected sound.
- Rotate, lock the screen, background the app and reopen. Check connection and phone finder.
- Turn Bluetooth off for 10 seconds, turn it on, and wait for reconnect without tapping Pause. Allow several 90-second scan windows for intermittent advertisements.
- Walk out of radio range and return. Verify reconnect and optional delayed separation warning.
- Test pause/resume, permission denial, low battery if available, and opt-in reboot recovery.
- Add a second tag, verify identities differ and ring/button events go to the correct tracker. Confirm each reconnects independently; forget one and verify it stays forgotten.
- Leave monitoring enabled for several hours, compare Android battery usage to baseline, and note any unexpected disconnects.

## Range-finder audio

- Settings > Range finder sound > Choose sound. Select a notification sound, try each playback duration (350 ms, 500 ms, 1 s, 1.5 s and 2 s), and verify preview plays up to 5 seconds or stops early when requested. Test phone-finder preview and the optional 3/5-minute phone alarm durations.
- Open Find Nearby, enable Proximity sound, move closer/further. Pauses between custom sound pulses should shorten with stronger signal without cutting off the configured playback window; built-in beeps should retain their original cadence, remain silent without fresh signal, and stop when leaving or backgrounding the dialog.
- Test phone finder during proximity audio; phone alarm should take priority. Choose built-in beep to restore the original sound. Verify selection survives restart.

## Backup / restore

- Save two trackers, change icons, names, order, sound and appearance. Export to Downloads via Settings > Backup & restore.
- Open the exported file and verify it contains settings, not diagnostics or live battery/connection state. Keep it private: it contains tracker identifiers.
- Change some names/settings, restore, cancel once (nothing changes), then confirm. Verify settings and order return, connections recover from fresh advertisements, and ringtone selections work.
- Attempt to restore invalid JSON or unsupported version; existing trackers must remain unchanged. Export again with zero trackers and restore only if intentionally clearing the list.
- On another phone, disconnect the first phone before testing discovery; sound references may require reselection.
- Check launcher icon and settings in both themes.

The local JVM tests cover candidate identity, freshness, retry timing, presentation, proximity pulse timing and backup validation. They do not replace physical Bluetooth or Android UI testing.

## Release acceptance

- Export a backup before migrating to a production certificate. Verify a signed APK installs, then test an in-place upgrade signed with the same key. Check the manifest permission audit, SHA-256 checksum and certificate fingerprint in CI. Test Obtainium with a signed stable release; F-Droid submission is separate.
