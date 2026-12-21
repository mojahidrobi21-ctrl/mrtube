# MRTube publish checklist (parent)

1. Mojahid creates public GitHub repo `mojahidrobi21-ctrl/mrtube`
   (Muse's GitHub app cannot create repositories).
2. Push staged source from `~/workspace/mrtube-repo/` (no keystore,
   no keystore.properties, no local.properties, no .gradle-home).
3. Push `releases/v1.0/part-001.b64` … parts (each ≤9.6 MB, one or two
   per snapshot push under the 16 MiB limit).
4. Push `version.json` **last** — only then does the in-app Update
   button offer v1.0+ to older installs.
5. Verify live:
   `https://raw.githubusercontent.com/mojahidrobi21-ctrl/mrtube/main/version.json`
6. Future release: bump versionCode/versionName in `app/build.gradle`,
   build with the **same** `mrtube.keystore`, regenerate parts +
   `version.json` (apk_parts, apk_sha256, apk_size, notes_bn), repeat 2–5.

Build command that works in this environment (proxy env breaks the
Gradle daemon socket; /tmp is a small tmpfs):

```bash
env -u http_proxy -u https_proxy -u HTTP_PROXY -u HTTPS_PROXY \
  -u ALL_PROXY -u all_proxy \
  JAVA_HOME=~/workspace/android-tools/jdk-17.0.21.1+2 \
  ANDROID_HOME=~/workspace/android-tools/sdk \
  GRADLE_USER_HOME=~/workspace/mrtube-app/.gradle-home \
  GRADLE_OPTS="-Djava.net.preferIPv4Stack=true" \
  ~/workspace/android-tools/gradle-8.7/bin/gradle --no-daemon \
  -Djava.net.preferIPv4Stack=true assembleRelease \
  -Pandroid.builder.sdkDownload=false --offline
```
