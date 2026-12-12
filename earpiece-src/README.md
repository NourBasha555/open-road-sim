# Earpiece app (سماعة المكالمات)

Android app that sends the sound that would play on the loudspeaker out of the
top call earpiece, and lets WhatsApp record voice notes while it runs.

Package `com.saif.earpiece`. Current version **1.6** (versionCode 7).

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

So 1.6 holds the call mode **only while another app is playing sound**:

- `AudioManager.getActivePlaybackConfigurations()` plus
  `registerAudioPlaybackCallback` decide whether anything is playing. The app's
  own keep-alive track is tagged `USAGE_MEDIA` + `CONTENT_TYPE_SONIFICATION` so
  it can be told apart from real playback.
- When nothing is playing for 0.7s the app calls `setMode(MODE_NORMAL)` and the
  microphone is free again.
- A recording that starts while the call mode is on
  (`getActiveRecordingConfigurations`) releases it at once and keeps it released
  until that recording ends.
- `ACTION_PAUSE` frees the mic by hand for two minutes (button in the app and in
  the notification).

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
    --min-sdk-version 26 --target-sdk-version 33 --version-code 7 --version-name 1.6
(cd out/dex && zip -q -X ../base.apk classes.dex)
$BT/zipalign -f -p 4 out/base.apk out/aligned.apk
$BT/apksigner sign --ks earpiece.keystore --ks-pass pass:earpiece2026 \
    --key-pass pass:earpiece2026 --ks-key-alias earpiece --out earpiece-1-6.apk out/aligned.apk
```

`earpiece.keystore.b64` is the signing key (base64, decode it to
`earpiece.keystore`). It is committed on purpose: the key for builds up to 1.5
was lost with the machine that made it, so 1.6 uses a new key and anyone
updating the app has to keep using this one or the app has to be uninstalled
first. Store password and key password are both `earpiece2026`, alias
`earpiece`. Keep the same key for every later build.

## Publishing

GitHub's web upload refuses APKs (the commit fails with HTTP 400), so the APK is
embedded in `earpiece.html` as base64 and the page's button builds the file in
the browser and downloads it as `earpiece-1-6.apk`. When you bump the version,
replace the `B64` string in that page with the new file, update the texts, and
keep the download file name in step with the version.
