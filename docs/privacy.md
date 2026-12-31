# Privacy

BLE-Tracker is a local companion app for Bluetooth item trackers. It has no Internet permission, third-party runtime analytics or advertising SDKs, user accounts, GPS location collection, or server connection.

Android may require Nearby devices, Location permissions and the Location setting for full Bluetooth discovery. The app reads BLE advertisements and GATT characteristics, not geographic coordinates. It stores local tracker aliases, candidate identifiers, Bluetooth addresses, last-seen time, battery status, and preferences in app-private storage. Android automatic backup is disabled. The foreground monitoring notification makes continued monitoring visible. Pause monitoring to stop automatic reconnection. Restart recovery is opt-in.

Diagnostic logs are kept in memory and may contain local tracker identifiers and aliases. Copy/share is initiated by the user. Explicit JSON backups contain identities, settings and names, not live connection status or logs; protect the files and choose local storage if you do not want your selected storage provider to sync them. System ringtone and document pickers are provided by Android, and selected sounds may not be portable across phones.

The application is intended for your own belongings or those you have permission to manage. It does not provide geographic or crowd-sourced tracking. The tested tag identity field is not authenticated.

Forget a tracker to remove its saved record; Android app storage can also be cleared. Explicitly exported backups and shared logs must be deleted separately if no longer wanted.
