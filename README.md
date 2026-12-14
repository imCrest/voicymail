<img src=".github/assets/banner.svg" width="100%" alt="Voicymail — live voicemail for rooted Android 17, arm64-v8a, libxposed API 102" />

Voicymail answers an incoming call after a configurable delay, plays a saved greeting and transcribes the caller as they speak. Tap **Pick Up Call** to continue the call in your stock dialer, or let the caller finish and listen later in **Inbox**.

## Features

- **Incoming calls** — Set the ring time to 5–30 seconds (15 by default), or send a ringing call straight to voicemail from **System**. A voicemail session lasts up to 90 seconds, including the greeting.
- **Greeting** — Record up to 30 seconds, import the first 42 seconds of an audio file, or render a script. Preview the result and set a 1–3 second beep.
- **Inbox** — See the caller, timestamp and recording length. Expand a message to read the transcript, seek through the recording, share audio or text, or delete both.
- **Diagnostics** — Check the Vector connection, permissions, speech model and telephony routes in **System**.

## Architecture and hooks

<img src=".github/assets/flow.svg" width="100%" alt="Ringing → Telecom timeout → telephony TX uplink greeting → RX downlink transcription → pick up in the stock dialer" />

| Stage | Implementation |
| --- | --- |
| Call routing | [VoicymailModule](app/src/main/java/com/sujal/voicymail/xposed/VoicymailModule.kt) runs in `system_server`. It hooks Telecom’s `LocalVoicemailController` to select the service and set the timeout. [AudioPermissionPolicy](app/src/main/java/com/sujal/voicymail/xposed/AudioPermissionPolicy.kt) scopes audio permission overrides to Voicymail. |
| Session | Android 17 calls [VoicemailService](app/src/main/java/com/sujal/voicymail/service/VoicemailService.kt). [VoicemailSessionService](app/src/main/java/com/sujal/voicymail/service/VoicemailSessionService.kt) runs the foreground session and updates the live transcript. |
| Uplink (TX) | [CallAudioInjector](app/src/main/java/com/sujal/voicymail/audio/CallAudioInjector.kt) plays the greeting and beep through a stereo `AudioTrack` routed to `TYPE_TELEPHONY`. |
| Downlink (RX) | After playback, [CallAudioTranscriber](app/src/main/java/com/sujal/voicymail/audio/CallAudioTranscriber.kt) captures 16 kHz mono PCM from `VOICE_DOWNLINK`. If that source fails, it tries `VOICE_CALL`, which can include both sides of the call. |
| Pickup | The app stops voicemail audio. The `CallsManager` hook checks the call ID, answers the tracked call, unmutes it and brings the stock dialer forward. |

The project compiles against SDK 35 using a [compile-only framework stub](framework-stub). Android 17 supplies the real `LocalVoicemailService`. Call routing depends on the device’s Telecom implementation and audio hardware.

## Build and Magisk setup

Use JDK 17, Android SDK Platform 35, Build Tools 35.0.0, Python 3, Bash, `zip` and `unzip`.

```sh
./gradlew testDebugUnitTest assembleDebug lintDebug
./scripts/verify_apk.py
./scripts/build_magisk_zip.sh
```

The verifier checks the debug APK’s resources, speech models, native libraries, Xposed metadata and DEX contents before copying it to `build/voicymail.apk`. The module script builds and checks `build/voicymail-magisk.zip`. The [Android build workflow](.github/workflows/build.yml) uploads **voicymail.apk** and **voicymail-magisk**. Extract the Actions downloads before installing the APK or flashing the module ZIP.

1. On a rooted **arm64 Android 17** phone, install Vector with libxposed API 102. Install the APK with `adb install -r build/voicymail.apk`.
2. Enable Voicymail in Vector and select the **system** scope. Flash `build/voicymail-magisk.zip` in Magisk or APatch and reboot. The module grants microphone and notification permissions, enables full-screen alerts and applies the scope if the LSPosed CLI is available.
3. Open **System**, confirm Vector is bound and check permissions. While the phone is idle, tap **Run Audio Self-Test**. The uplink test briefly requests call redirection and sends silence.
4. Choose the transcription language, preview a greeting and set the ring timeout. Make a test call to check the greeting, beep and transcript. Tap **Pick Up Call** and confirm both people can hear each other.

## Speech and privacy

Choose a language in **Inbox** or **System**. The selection applies to new calls.

| Option | What leaves the phone |
| --- | --- |
| Hindi (default) or Indian English | Neither mode sends audio to a speech service. Both use bundled Vosk models. |
| Hinglish | Sends caller audio to Google Speech when using `VOICE_DOWNLINK`. Offline Hindi takes over if recognition fails or capture switches to `VOICE_CALL`. The option appears only on Android 17 with the `holi` board and Google’s recognition service installed. |
| Studio Neural or Google Network | Sends the greeting script to Microsoft or Google, respectively, when you render it. Calls play the saved audio offline. |
| Google Local, recorded or imported greeting | Uses an installed voice or an audio file on the phone. |

Recordings and transcripts stay in the app’s private `files/voicemails` directory as WAV and JSON files. Android backup and device transfer are disabled for that data. Contacts access is optional and supplies saved caller names. Sharing a message passes the selected audio or text to the app you choose.
