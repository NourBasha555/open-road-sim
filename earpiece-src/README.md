# Earpiece app (سماعة المكالمات)

Android app that sends the sound that would play on the loudspeaker out of the
top call earpiece, and lets WhatsApp record voice notes while it runs.

Package `com.saif.earpiece`. Current version **1.8** (versionCode 9).

The download page is `earpiece.html` in the repo root, published at
https://nourbasha555.github.io/open-road-sim/earpiece.html

## How it works

Method 1 (the one that works on the phone, no permission needed): the app sets
`AudioManager` mode to `MODE_IN_COMMUNICATION` with the speakerphone off, which
makes every app's media come out of the earpiece, and plays a silent keep-alive
track so the route holds.

The trap: Android documents ("Voice call + ordinary app" in *Sharing audio
input*) that a voice call is active whenever `AudioManager.getMode()` is
`MODE_IN_CALL` or `MODE_IN_COMMUNICATION`, the call always receives the input
audio, and an ordinary app gets silence. That is why WhatsApp showed
"Can't record voice messages during a phone call" while older builds held that
mode permanently.

So from 1.6 the app holds the call mode **only while another app is playing
sound**, and from 1.7 it stands aside while another app is in a call:

- `AudioManager.getActivePlaybackConfigurations()` plus
  `registerAudioPlaybackCallback` decide whether anything is playing. The app's
  own keep-alive track is tagged `USAGE_MEDIA` + `CONTENT_TYPE_SONIFICATION` so
  it can be told apart from real playback. Playback with usage
  `USAGE_VOICE_COMMUNICATION` or `USAGE_ASSISTANT` is a voice session and is
  never routed by this app.
- When nothing is playing for 0.7s the app calls `setMode(MODE_NORMAL)` and the
  microphone is free again.
- A recording that starts while the call mode is on
  (`getActiveRecordingConfigurations`) releases it at once and keeps it released
  until that recording ends.
- `externalCall()` spots somebody else's call: mode `MODE_IN_CALL`, mode
  `MODE_IN_COMMUNICATION` this app did not set, or a capture from source
  `VOICE_COMMUNICATION`/`VOICE_CALL` that the system is not silencing. While
  that holds the app does nothing at all, and it only ever restores
  `MODE_NORMAL` when the call mode was its own and that call is gone.
- `ACTION_PAUSE` frees the mic by hand for two minutes (button in the app and in
  the notification).

## 1.8: why Gemini had no sound

1.7 released the mic only on the **first** poll after a recording appeared
(`if (engaged && rec && !prevRec) recRelease = true;`). If the app was already
routing when the other app started its session, the next poll saw the recording
already in progress, took `recRelease` as false again, saw the other app's
playback, and re-engaged the call mode. It then held it for the whole session:
Gemini's voice was pulled into the earpiece (inaudible unless the phone is at
your ear) and its microphone was silenced. On top of that, `leaveComm()` only
cleared the communication device on API 31+, so on this phone (API 29) the
earpiece stayed the communication device after the app left.

The decision now lives in `Engine.java`, a plain-Java state machine with no
Android types so it can be tested on a desktop JVM (`EngineTest.java`):

- A call, a voice session (`USAGE_VOICE_COMMUNICATION` / `USAGE_ASSISTANT`
  playback, or a call-type capture, or a foreign `MODE_IN_COMMUNICATION`) or a
  recording that overlaps playback is a session that belongs to the other app.
  The app drops the keep-alive track, gives back the mode and the speakerphone
  flag, and stays out for 45s after the last sign of it (8s for the
  recording-plus-playback case) so it cannot grab the route between two turns.
- Any recording from another app blocks engagement, not just the first poll.
- `leaveComm()` restores the speakerphone flag it saved before switching it off,
  so nothing of the app's route survives its exit on API < 31.

Method 2 (capture): MediaProjection playback capture replayed on an `AudioTrack`
with `USAGE_VOICE_COMMUNICATION` and the earpiece as preferred device, with no
call mode at all. Needs the screen-record permission and cannot capture apps
that block capture.

## Build

Needs a JDK (17 works), Android build-tools 34 and the API 34 `android.jar`.

```
SDK=/path/to/sdk            # with build-tools 34 and platforms/android-34
BT=$SDK/build-tools/34.0.0
PLAT=$SDK/platforms/android-34/android.jar

javac -encoding UTF-8 -source 8 -target 8 -bootclasspath $PLAT -d out/classes $(find src -name '*.java')
$BT/d8 --lib $PLAT --min-api 26 --output out/dex $(find out/classes -name '*.class')
$BT/aapt2 link -o out/base.apk -I $PLAT --manifest AndroidManifest.xml \
    --min-sdk-version 26 --target-sdk-version 33 --version-code 9 --version-name 1.8
(cd out/dex && zip -q -X ../base.apk classes.dex)
$BT/zipalign -f -p 4 out/base.apk out/aligned.apk
$BT/apksigner sign --ks earpiece.keystore --ks-key-alias earpiece \
    --ks-pass pass:<store password> --key-pass pass:<store password> \
    --out earpiece-1-8.apk out/aligned.apk
```

The decision logic can be checked without a phone:

```
javac -d testout src/com/saif/earpiece/Engine.java test/com/saif/earpiece/EngineTest.java
java -cp testout com.saif.earpiece.EngineTest
```

## Signing key

`earpiece.keystore.enc.b64` is the app's signing key: AES-256-CBC (PBKDF2,
200000 iterations) encrypted, then base64. It is stored encrypted because this
repository is public.

Nothing needed to use it is in this repository. Both secrets are in Nour's
Instinct vault, as the logins:

- `earpiece keystore encryption passphrase` - the passphrase for the file above
- `earpiece keystore password` - the keystore's own store and key password

Reading a value out of the vault needs the user's approval for sandbox use, so a
future build asks for that approval once and then:

```
base64 -d earpiece.keystore.enc.b64 > earpiece.keystore.enc
openssl enc -d -aes-256-cbc -pbkdf2 -iter 200000 -in earpiece.keystore.enc \
    -out earpiece.keystore -pass file:passphrase.txt
```

Use the same key for every build. Builds up to 1.5 used a key that was lost with
the machine that made it, so 1.6 onwards use this one and users update in place
without uninstalling. A new key forces every user to uninstall first.

## Publishing

GitHub's web upload refuses APKs (the commit fails with HTTP 400), so the APK is
embedded in `earpiece.html` as base64 and the page's button builds the file in
the browser and downloads it as `earpiece-1-8.apk`. When you bump the version,
replace the `B64` string in that page with the new file, update the texts, and
keep the download file name in step with the version.

## Known exposure (2026-12-12)

The signing key was committed to this public repository in plain base64
(commit 43ce57c5) and its store password was written into this README in the
same hour (commit 8bbafda0), before both were replaced by the encrypted copy
above. Both are still in the git history, so treat this key as exposed. It is
deliberately not rotated: the app is installed on one phone and is not
distributed, so forcing a reinstall now is a worse trade than the risk. Before
this app is ever shared with anyone else, generate a new key, sign the build
with it, and have every user uninstall and reinstall.
