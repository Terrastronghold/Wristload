# WristLoad — notes for future sessions

Android phone app (Kotlin, Views) that installs/manages apps on Eli's Galaxy Watch over wireless ADB
(libadb-android + Conscrypt). Package `com.elisalas.wristload`.

## Building
- Needs Android SDK (platform 35, build-tools 35.0.0), Gradle 8.14, JDK 17+.
- Maven Central may rate-limit; `settings.gradle.kts` already uses Google's Maven Central mirror.
- Signing key `wristload.jks` (store/key password `wristload`, alias `wristload`) is NOT in this repo.
  Eli keeps it in `WristLoad-source.zip`. Without it, updates won't install over his copy — ask him to attach the zip.
- Run `gradle assembleRelease` BEFORE `gradle testReleaseUnitTest` (one test reads the built APK).

## Shipping an update (no manual download for Eli)
1. Bump `versionCode` and `versionName` in `app/build.gradle.kts`.
2. `gradle assembleRelease`, run tests, commit to `main`, push.
3. `./publish-update.sh "release notes"` — force-pushes the orphan `updates` branch containing
   `latest.json` + `WristLoad.apk`. The app reads
   `https://raw.githubusercontent.com/Terrastronghold/Wristload/updates/latest.json`.
   (GitHub Releases can't be created from Claude sessions, so we don't use them.)
