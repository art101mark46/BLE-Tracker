# Stable release signing and distribution

Android accepts in-place APK updates only when application ID and signing identity are compatible. BLE-Tracker retains the existing application ID. The previous debug builds may have different debug certificates; the transition to a production certificate may require a one-time uninstall. Export a local backup first and restore it after installing the production APK.

## One-time maintainer setup

Use a computer you trust, with JDK 17 installed. Generate the release key **locally**, not in the public repository or a GitHub Actions runner:

```
keytool -genkeypair -v -keystore ble-tracker-release.jks -alias ble-tracker -keyalg RSA -keysize 3072 -validity 10000
```

Choose strong passwords and keep the keystore and passwords in secure backed-up storage. Losing this key may prevent future in-place updates. Do not commit the keystore, passwords or base64 representation to GitHub, paste them into an issue/chat, or send them over email. Base64 is encoding, not encryption.

Open the repository's Settings > Secrets and variables > Actions > New repository secret and create:

| Secret | Value |
| --- | --- |
| BLE_KEYSTORE_BASE64 | Base64-encoded contents of the JKS file |
| BLE_SIGNING_STORE_PASSWORD | Keystore password |
| BLE_SIGNING_KEY_ALIAS | Key alias (ble-tracker if using the command above) |
| BLE_SIGNING_KEY_PASSWORD | Key password (may be the same as the store password) |

On Linux/macOS use `base64 < ble-tracker-release.jks | tr -d '\n'` locally. On PowerShell use `[Convert]::ToBase64String([IO.File]::ReadAllBytes((Resolve-Path 'ble-tracker-release.jks')))`. Copy the output directly into the secret field and clear your clipboard afterwards.

Run the Android workflow manually against main to check signed APK generation. It will attach a signed artifact and SHA-256 checksum. The workflow checks signatures and disallowed manifest permissions. Compare the printed certificate SHA-256 with the certificate from your own keystore (`keytool -list -v -keystore ble-tracker-release.jks -alias ble-tracker`).

## Release

After successful testing, create a version tag, such as `v1.0.0`, on the tested commit. If all four secrets are present the workflow publishes a production-signed BLE-Tracker.apk and SHA-256 checksum. If no secrets exist it publishes a **pre-release debug preview** instead; partial configuration fails rather than silently falling back. A signed build and an unsigned/debug build must not be confused. If converting an existing preview release into a stable release, remove the old debug asset from the release manually, rerun the workflow with all secrets configured and confirm the release is marked stable. Prefer a new patch release if the first tag has already been distributed.

## Obtainium

Add the repository URL `https://github.com/art101mark46/BLE-Tracker` in Obtainium once a signed stable release is available. Use the BLE-Tracker.apk asset and keep pre-releases excluded. This project has not yet been tested in Obtainium on a phone. Subsequent production releases must keep the same signing key and increasing versionCode.

## F-Droid preparation

Store metadata lives in fastlane/metadata/android/en-US. F-Droid inclusion is not automatic and has not been requested or verified. The project still needs an explicit maintainer-selected free-software license, a review of build dependencies and reproducibility, and the relevant submission process. F-Droid may sign its own builds; migration between differently signed distributions may require a backup and reinstall.
