# Installation

## On your phone

1. In the phone's browser, open this repository's **Releases** page.
2. Download **AIVisionAnalyzer-arm64.apk** from the newest release.
3. Open the downloaded file. Android asks you to allow installing from this browser or file manager; allow it.
4. Tap **Install**. If Play Protect warns about an unknown developer, choose *Install anyway*; the app is not
   from the Play Store.

| File | Use it when |
|---|---|
| `AIVisionAnalyzer-arm64.apk` | Almost every phone from the last several years |
| `AIVisionAnalyzer-arm32.apk` | The arm64 file says "app not compatible" |
| `AIVisionAnalyzer-universal.apk` | You are not sure; it is much larger |
| `AIVisionAnalyzer-arm64-debug.apk` | Debugging; larger and slower |

Requires Android 9 or newer. Keep a few hundred MB free: the app stores its own copy of each video.

## First use

1. Tap **Start New Analysis**, choose a short clip (10 to 30 seconds is a good first try).
2. Leave the settings on **Balanced** and tap **Start analysis**.
3. When it finishes, tap **Open results**. Tap a box to inspect that object.
4. The chart icon opens the dashboard and reports; the download icon exports the annotated video.

## Permissions

Asked only when needed: **Camera** (live detection, recording), **Microphone** (only if you switch on sound
while recording), **Notifications** (progress of background analysis). No storage permission is needed.

## Updating, and a note on signing

Android only updates an app in place if the new APK is signed with the same key. Without a signing key
configured, each GitHub build is signed with a temporary key, so you must **uninstall before installing a
newer build**, which deletes the app's stored results. Save what you need first.

To get in-place updates, add your own key under **Settings → Secrets and variables → Actions**:

| Secret | Value |
|---|---|
| `KEYSTORE_BASE64` | your keystore file, base64 encoded |
| `KEYSTORE_PASSWORD` | keystore password |
| `KEY_ALIAS` | key alias |
| `KEY_PASSWORD` | key password |

Create a key and encode it (any computer with Java):

```bash
keytool -genkeypair -v -keystore release.jks -alias aivision -keyalg RSA -keysize 2048 -validity 10000
base64 -w0 release.jks > release.jks.base64       # Linux
# PowerShell: [Convert]::ToBase64String([IO.File]::ReadAllBytes("release.jks")) > release.jks.base64
```

Never commit the keystore to the repository. Keep a backup: without it you cannot ship updates.

## Uninstalling

Uninstalling removes all videos, results, reports and downloaded models held by the app. Files you saved or
shared elsewhere stay.
