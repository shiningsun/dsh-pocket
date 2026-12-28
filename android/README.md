# Android app

The app is called **DSH Pocket** on the phone (package `dev.dshcompanion`). Native Kotlin/Compose client for the [desktop plugin](../README.md). Requires Android 12 (API 31) or later and the Tailscale app, signed in to the same account as the desktop.

## Build and install

Needs JDK 17 or later and an Android SDK. Put `sdk.dir=<path to SDK>` in `local.properties`.

```powershell
.\gradlew.bat testDebugUnitTest assembleRelease
adb install -r app\build\outputs\apk\release\app-release.apk
```

A release build is signed with the key described by `~/dsh-pocket-signing/keystore.properties` (or the file named in `DSH_POCKET_SIGNING`), with `storeFile` and `password` entries and the key alias `dsh-pocket`. Without it, the debug key is used, and that build cannot update an app installed from Releases.

## Use

Enter the desktop's address, such as `https://name.tailnet.ts.net:8443`, and allow notifications. While connected, an ongoing notification shows the app is listening for approvals.

**Several computers:** tap the computer name at the top of the sidebar to switch between computers or add one. Each runs its own DSH with the plugin and has its own address. The app listens to one at a time: approvals and failures from the others are not notified, and a message queued for one is sent when you switch back to it.

The sidebar button (top left) lists sessions by workspace, with a **Workspaces** / **Archived** switch and a new-session button beside each workspace.

The paperclip (below the message box) sends a new camera photo, photos and videos from the gallery, or any file (up to 200 MB each, 20 per message). **Take photo** and **Photos and videos** each have a **Compressed** (default) / **Raw** switch. Compressed shrinks photos to a 2048-pixel long edge and videos to 720p on the phone, drops photo metadata such as location, and sends photos to the model as pictures. Raw, like anything chosen through **Files**, is stored unchanged as a file. DSH keeps its copies under `$DSH_HOME/attachments`. The chat shows a thumbnail for each photo and video sent from this phone; other attachments show their names.

**Dictation** works like DSH's desktop voice input: tap the microphone, speak, tap stop, and the transcript appears in the message box to edit and send. Recognition runs on the desktop, so DSH's voice input plugin must be enabled and its model downloaded. Recordings are limited to 120 seconds and are not stored.

## Testing without Tailscale Serve

Debug builds install beside the release app and also accept `http://127.0.0.1:<port>`, for use with `adb reverse` and a local proxy that sets `Host` and `Tailscale-User-Login`. Release builds accept `https://*.ts.net` addresses and Tailscale IPs.

## Not yet verified

- Behavior after hours in the background, or after Android stops the service or the phone restarts. The app does not start itself on boot.
- Loading earlier history, and recovery of an unsent prompt after the app is killed.
