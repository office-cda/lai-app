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
| Talk | Starts listening. In *single question* mode, records until you pause or tap **Send**, then plays the reply. In *realtime* mode, keeps the microphone open until you tap **Stop** or 30 s pass in silence. |
| Hands-free on/off | Waits for the wake phrase and the headset button. |
| More → Send my notifications | Sends the current notifications to the model, which summarizes them aloud. Ask follow-up questions with **Talk** (or just speak, in realtime mode). |
| More → Attach location / screenshot | Attaches it to the next spoken message (immediately, during a realtime conversation). Screenshots need Android's consent each time. |
| More → Clear conversation | Forgets the history and pending attachments. |

### Microphone

*Auto* uses the Bluetooth headset when connected and the phone otherwise; *Phone* and *Bluetooth headset*
force one. An open Bluetooth microphone switches the headset to call quality, so choose *Phone* if you want
to keep music quality while waiting for the wake phrase.

### Realtime

Set **Conversation** to *Realtime* and enter the name of a LocalAI
[realtime pipeline model](https://localai.io/features/openai-realtime/) (VAD, transcription, LLM and TTS).
Speaking over the reply interrupts it. Realtime connects straight to LocalAI, so each conversation starts
without earlier history.

### Wake phrase

Tap **Download wake word model** once. This fetches the English
[Vosk small model](https://alphacephei.com/vosk/models) over your normal internet connection. Detection runs
on the phone. The phrase must consist of words in the model's vocabulary ("computer" works; invented names
may not).

### Headset button

While hands-free is on, the play/pause button starts talking, sends, or stops. Leave the wake phrase blank
to use only the button. A long press ("voice command") also starts LAI if you choose it as the handler, with
the phone unlocked.

### Notifications

Allow notification access from the settings screen. For a sideloaded APK on Android 13+, first enable
**App info → ⋮ → Allow restricted settings**.

## Limitations

- A small dialog is shown briefly when an action starts, because Android requires a visible window for
  microphone use.
- The headset button may not be delivered while the Bluetooth microphone is open (headsets treat it as a
  call button), and another media app that starts playing takes the button over.
- Notifications can contain one-time codes and private messages. They are read only when you ask, then sent
  to your server and, outside realtime mode, kept in the conversation history.
- Any app can open the voice-command entry point and start listening; the notification shows when it does.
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
Each CI run signs with a new debug key, so uninstall the previous build before installing a new one
(settings and the wake word model must then be set up again).
