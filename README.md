# LAI

A notification-only Android (12+) voice client for [LocalAI](https://localai.io), reached over WireGuard.
The only screen is the configuration.

## Setup

1. Install the official WireGuard app, import your tunnel and connect it. Its `AllowedIPs` must include the LocalAI server.
2. On LocalAI, install a chat model (vision-capable for screenshots), a transcription model and a TTS model.
3. Install LAI, open it, enter the server URL and model names, then tap **Save and enable notification**.

## Use

| Notification action | Behaviour |
| --- | --- |
| Speak | Records from the Bluetooth headset (phone microphone otherwise) until you pause or tap **Send**, then plays the reply. |
| Location | Attaches the current location to the next spoken message. |
| Screenshot | Asks for Android's capture consent, then attaches one screenshot to the next spoken message. |

## Limitations

- A small dialog is shown while an action runs, because Android requires a visible window for microphone use.
- Consent is required for every screenshot.
- The conversation (last 10 exchanges) and pending attachments are held in memory. Android may discard
  them when it stops the app in the background. Conversation history, including prior screenshots and
  locations, is sent again with subsequent messages until cleared or it ages out.
- Reopen LAI after a reboot, or after dismissing the notification, and tap **Save** again.
- LAI requires an active VPN and binds its connections to it, but cannot verify that the VPN is WireGuard
  or that its routes cover the server. Check your tunnel configuration before sending private data.
  `http://` URLs provide no transport security outside the tunnel; use HTTPS where possible.
- The API key is stored in the app's private storage, excluded from backups.

## Build

Requires JDK 17 and the Android SDK (platform 35).

```sh
./gradlew testDebugUnitTest lintDebug assembleDebug
```

The APK is written to `app/build/outputs/apk/debug/`. GitHub Actions uploads it as `lai-debug-apk`.
