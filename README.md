# MRTube

Android YouTube-style app by **Mujahid** — ad-free video watching with
background play. Approved demo 2026-12-21, name **MRTube** chosen by Mojahid.

## Features

- **YouTube-app-style dark feed**: full-width thumbnails, duration badge,
  channel avatar + **channel name**, views, age; chips সব/গান/ওয়াজ/খবর/সিনেমা/খেলা
- **Instant**: cached feed/search renders immediately (stale-while-revalidate,
  skeleton only when empty), search-as-you-type with debounce + 1-day cache,
  small thumbnails with disk cache, feed prefetched at app start
- **Tap = play**: progressive stream (≤720p) fetched fast and cached,
  thumbnail + spinner while loading, related videos below
- **Background play**: phone lock / screen off audio keeps playing,
  lock-screen + notification controls, floating PiP window, touch-lock
- **No ads**: direct stream, nothing injected
- **No Gmail/Google login**: Google blocks sign-in inside other apps and
  taking a Gmail password would be unsafe — the app never asks for one and
  explains this in the আমি (About) tab. Feed/search/play/download all work
  without login; only the subscription list is unavailable.
- Like / Share / Download / Audio only; Download hands off to
  Mojahid Downloader when installed, otherwise simple in-app download to
  `Downloads/MRTube`
- Library (favorites) + history, resume position, recent searches — all local
- **In-app update** via GitHub `mojahidrobi21-ctrl/mrtube` `version.json`
  (split base64 parts + SHA-256, same system as Mojahid Downloader).
  Repo may not exist yet — the app explains gracefully on 404.
- Download-engine (yt-dlp) auto-update in the background, manual button too
- Simple Bengali UI, developer name "Mujahid"

## Build

JDK 17, Android SDK 34, Gradle 8.7 (IPv4 flags needed in this environment):

```bash
export JAVA_HOME=/path/to/jdk-17
export ANDROID_HOME=/path/to/android-sdk
gradle assembleRelease -Djava.net.preferIPv4Stack=true -Pandroid.builder.sdkDownload=false
# APK: app/build/outputs/apk/release/app-release.apk
```

- Package `com.mojahid.mrtube`, versionName 1.0 (versionCode 1)
- ABIs arm64-v8a + armeabi-v7a; engine is youtubedl-android 0.18.1
  (bundled Python + yt-dlp + QuickJS; no ffmpeg/aria2 — progressive
  formats only, nothing to merge)
- Signing: `mrtube.keystore` in the project root, passwords in gitignored
  `keystore.properties`. **Keep the keystore safe, never commit it** —
  every update must use the same key.

Unit tests:

```bash
javac -encoding UTF-8 -cp <android.jar>:<org.json jar> -d /tmp/test-classes \
  app/src/main/java/com/mojahid/mrtube/YtFormat.java \
  app/src/main/java/com/mojahid/mrtube/Errors.java \
  app/src/main/java/com/mojahid/mrtube/PartsUtil.java \
  app/src/main/java/com/mojahid/mrtube/Yt.java \
  app/src/main/java/com/mojahid/mrtube/Engine.java \
  app/src/main/java/com/mojahid/mrtube/Store.java \
  tests/com/mojahid/mrtube/Tests.java
java -cp /tmp/test-classes:<org.json jar> com.mojahid.mrtube.Tests
```

## Publish (parent)

Stage source + `releases/v1.0/part-*.b64` + `version.json` in
`~/workspace/mrtube-repo/`; push source → parts → `version.json` last to
`mojahidrobi21-ctrl/mrtube` (Mojahid creates the repo first).
