# WristLoad — notes for future sessions

Android phone app (Kotlin, Views) that installs/manages apps on Eli's Galaxy Watch over wireless ADB
(libadb-android + Conscrypt). Package `com.elisalas.wristload`.

## Building
- Needs Android SDK (platform 35, build-tools 35.0.0), Gradle 8.14, JDK 17+.
- Maven Central may rate-limit; `settings.gradle.kts` already uses Google's Maven Central mirror.
- Signing key `wristload.jks` (store/key password `wristload`, alias `wristload`) is NOT in this repo.
  Eli keeps it in `WristLoad-source.zip`. Without it, updates won't install over his copy — ask him to attach the zip.
- Run `gradle assembleRelease` BEFORE `gradle testReleaseUnitTest` (one test reads the built APK).
- `AdbFlowTest` runs installs/pulls against `FakeWatch` (an in-test ADB server). `ScreenshotTest` renders
  every page to `/tmp/shots/*.png` — look at them after UI changes.

## Modules
- `app/` — the phone app (WristLoad). Single activity with "pages" (Home tiles, Install apps, Watch apps,
  PC Stream) shown/hidden in `activity_main.xml`; `MainActivity.showPage()` switches them. New tools:
  add a tile (replace an "Empty slot") + a page.
- `libadb/` — VENDORED libadb-android with two hang fixes (see `libadb/FIXES.md`). Don't swap back to the
  JitPack artifact; those bugs froze installs at 0%.
- `wear/` — "PC Stream" watch app. SAME applicationId (`com.elisalas.wristload`) and signing key as the phone
  app — required for the Wear Data Layer. It's built automatically and bundled into the phone APK as
  `assets/wristload-watch.apk`; WristLoad installs it on the watch ("Install watch app" button).
  Bump `wear/` versionCode when changing it so WristLoad offers "Update watch app".

- `watchface/` — "Photo Face", a Watch Face Format v4 (no-code) face, package `com.elisalas.wristload.face.photo`.
  Photo slot (user fills it in Galaxy Wearable → Customize), per-photo color THEMES, time top/bottom option,
  watch battery ring (left) + phone battery ComplicationSlot (right, default provider =
  `wear/PhoneBatteryComplicationService`). Bundled into the phone APK as `assets/photo-face.apk`.
  - EDIT `watchface/tools/gen_watchface.py` (THEMES list), then run it + `tools/gen_images.py` (preview).
  - Validate with Google's validator: build from github.com/google/watchface
    `third_party/wff/specification/validator` (javac + libs/*.jar, docs.zip of `documents/`), run
    `... DWFValidationApplication 4 watchface/src/main/res/raw/watchface.xml`.
  - Flavors: `photo` (Photo Face, WFF v4 photo slot — Eli's Galaxy Wearable didn't offer the picker, so it's
    no longer shown in the UI) and `my1..my3` (WFF v2 templates with `user_bg.png` + a "photo" ColorOption).
  - FACE MAKER (app `FaceMaker.kt`): user picks a picture IN WRISTLOAD → crop square → Palette theme →
    rewrites template APK entries (`res/drawable-nodpi-v4/user_bg.png`, `preview.png`, `res/raw/watchface.xml`)
    → signs with apksig using a per-phone key (`face_key.pk8`) → installs via the queue. Stable entry paths
    depend on `android.enableResourceOptimizations=false` in gradle.properties — keep it.
  - Copyright: Claude must not embed Eli's pictures of known characters — the face maker on his phone does
    that from his own gallery; Claude only ships templates and color themes.

## Connection reliability
Root cause of drops: Galaxy Watch turns Wi-Fi off while Bluetooth is connected, and Android switches Wireless debugging
off when Wi-Fi drops. Since 1.10.0 (watch helper v3): phone `WatchLink.wake()` sends `/wristload/wifi` over the Data Layer
(Bluetooth) → watch `WifiKeeperService`/`WifiHold` holds a TRANSPORT_WIFI network request (Wear turns Wi-Fi on), sets
`adb_wifi_enabled=1` (WRITE_SECURE_SETTINGS, granted by `grantHelper()` via `pm grant`; also deviceidle whitelist so the
FGS can start from background), and replies `/wristload/wifi-ready` "ip:port" (port 0 if unreadable → mDNS).
`connectInternal` wakes first, then retries mDNS/announced/saved endpoints for up to 25 s. While WristLoad is open the
hold is renewed every ~2 min (released 5 min after the last ask). `setUpSteadyConnection()` auto-installs/updates the
helper after connecting. Can't be unit-tested here (no Data Layer in Robolectric) — ask Eli for a Report if it misbehaves.
While the app is visible, `MainViewModel.setForeground(true)` pings the watch every 15 s (`echo ok`, 8 s timeout
that drops a dead link) and `autoReconnect()` rediscovers the watch via mDNS (port changes) up to 3 times.
A connection lost mid-install reconnects and retries the remaining items once. `ReconnectTest` covers it.

## Phone battery on the watch face
Watch `PhoneBatteryComplicationService` reads the last value; if >5 min old it messages the phone
`/wristload/battery-request`; phone `WatchCommandService` → `BatteryReporter.sendTo()` replies `/wristload/battery`
[level, charging]; watch `WatchListenerService` stores it and requests a complication redraw. Phone also pushes on
charger in/out (`PowerReceiver`).

## PC Stream (watch button → Artemis)
Watch app sends message `/wristload/stream-pc` → phone `WatchCommandService` → `PcStream.launch` opens the
saved `.art` file (exported from Artemis, a Moonlight fork; package `com.limelight.*`) via FileProvider;
Artemis' `ShortcutTrampoline` accepts content:// URIs ending in `.art`. Launching from the background needs
"Display over other apps"; without it a tap-to-start notification is posted. The watch's bottom (Back) key
can't launch apps on Galaxy Watch — use Home-key double press or the tile. On One UI 8 Watch and later
(Watch 8/9) the setting is Settings → Buttons and gestures → Double press; older: Advanced features → Customize keys.

## Shipping an update (no manual download for Eli)
1. Bump `versionCode` and `versionName` in `app/build.gradle.kts`.
2. `gradle assembleRelease`, run tests, commit to `main`, push.
3. `./publish-update.sh "release notes"` — force-pushes the orphan `updates` branch containing
   `latest.json` + `WristLoad.apk`. The app reads
   `https://raw.githubusercontent.com/Terrastronghold/Wristload/updates/latest.json`.
   (GitHub Releases can't be created from Claude sessions, so we don't use them.)
   raw.githubusercontent.com caches latest.json for ~5 minutes, so the new version appears in the app after that.
   The app auto-checks at most every 3 hours; "Check for updates" in the menu checks immediately.

## History
- 1.1.1: first build that reads the `updates` branch (Eli installed it by hand).
- 1.2.0: split-APK bundles (.apkm/.xapk/.apks) — added so Eli can try the official Claude phone app on his Galaxy Watch 9.
- 1.3.0: PC Stream — watch app (Home double-press / tile) that makes the phone open Artemis into the PC stream.
- 1.12.1: Watch REMEMBERS the last-picked UserConfiguration options per face across updates (Eli chose bottom, watch
  kept top). `patchXml` now makes every ColorOption = chosen colors and both layout ListOptions = chosen layout (option
  lists unchanged so stored styles still match). Phone ring used `max()` → "DWF:Expression ... failed" on Samsung; now
  min/max-range math; FaceMakerTest.expressionsUseOnlySupportedFunctions allows only clamp/round/floor/ceil/abs.
- 1.12.0: faces built at the watch's real resolution (`wm size` → prefs watchPx; `FaceMaker.scaleXml` scales geometry
  attrs, user_bg at px) + phone preview drawn at view px — fixes blurry text. Bigger text everywhere (template size tokens
  111/23/19 → FaceStyle time 96/112/128, Tall ×1.12, date 21/24/27, labels 18/20/22; semibold labels; new layout in
  gen_watchface.py). `FaceMaker.themesFrom` = Vivid/Soft/Bold/Duo/Night/White per picture (themeId p0..p4/clean; old
  "photo"→p0). `FaceDesigner` ("Design it for me", auto on new picture; repeat taps cycle themes/fonts): saliency crop,
  time over calmer half, shade/theme by contrast behind text. Editor: auto button, theme circles, essentials + "More
  options". Check /tmp/shots/preview_sheet.png after layout changes.
- 1.11.3: Eli's watch hopped between two home networks (192.168.68.x mesh vs 10.0.0.x router) → no connection.
  `WatchFinder.differentNetwork()` compares the watch's announced IP with the phone's and says so; each connect round
  and failure is logged in the Report.
- 1.11.2: ROOT CAUSE of faces not showing (from Eli's report): phone-battery slot had defaultSystemProviderType="EMPTY",
  not in supportedTypes → androidx IllegalArgumentException in getUserStyleFlavors → watch won't load the face. Now
  RANGED_VALUE; FaceMakerTest.everyComplicationDefaultIsASupportedType guards every slot. Watch 9 = SM-L350, 32-bit
  (armeabi-v7a), Samsung DWF runtime. (Harmless-looking "DWF:ResourceManager Path is empty or null" errors also logged.)
- 1.11.1: Report's watch log catches Samsung's DWF/WFF runtime lines (logcat *:I, wider keywords, 90 lines).
- 1.11.0: faces contained classes.dex despite hasCode=false (WFF faces must have no code) — watchface release now
  minifies (no dex; resources kept) and `FaceMaker.build` drops any *.dex; face versionCode 2. After a made/bundled face
  installs, `setActiveFace()` sends `am broadcast -a com.google.android.wearable.app.DEBUG_SURFACE --es operation
  set-watchface --es watchFaceId <pkg>` (may be ignored by Samsung; message tells Eli the manual way too).
- 1.10.0: steady connection (see Connection reliability) + menu "Watch screen size" (`wm density` 100/80/62% of physical;
  reset = Normal) so phone apps like YouTube fit more inside the round screen.
- 1.9.1: Eli's phone YouTube failed INSTALL_FAILED_NO_MATCHING_ABIS on the Watch 9 (watch can't run that CPU build; not
  bypassable). `PhoneApps.abisOf` checks before sending; `showAbiProblem` dialog explains + "Find it" opens APKMirror search
  for the watch's variant (armeabi-v7a if the watch is 32-bit). Report now includes the watch's cpu abilist.
- 1.9.0: "Send an app from this phone" (Install page) — `PhoneApps.list` (QUERY_ALL_PACKAGES; user apps + updated system
  apps like YouTube) copies base + split APKs into the queue → installMultiple. For YouTube/ReVanced on the watch.
  Don't bundle YouTube itself in updates (public repo; it's Google's app) — Eli sends his phone's copy.
- 1.8.0: face editor style options (clock font Modern/Classic/Tall, text size S/M/L, shade, ring thickness, accent dots
  picked from the picture — all patched into the template by `FaceMaker.patchXml`, 54 combos validated in FaceMakerTest);
  template heart/steps chips use fixed icons (complication icons were a suspect for "face doesn't load");
  `Diagnostics` crash capture + menu/Faces "Report a problem" (app log + watch logcat for watch-face errors, Copy button).
- 1.7.0: drag/pinch crop editor page (CropView), My Face 1-3 slot cards that reopen saved picture+settings,
  optional parts (date/watch/phone/heart/steps via <!--OPT:--> markers), keep-alive ping + auto-reconnect + install retry.
- 1.6.0: face maker — pick a picture in WristLoad, auto colors, live preview, My Face 1-3.
- 1.5.0: Watch faces tile — Photo Face (photo slot + "Jade & Gold" theme for Eli's green/gold art + Clean white),
  phone battery complication; watch helper v2.
- 1.4.3: corrected watch button path for Watch 9 (Buttons and gestures).
- 1.4.2: sharing/opening a .art file to WristLoad sets the PC Stream target (Claude generated Eli's Desktop.art from his Apollo config).
- 1.4.1: PC Stream step 1 uses Artemis wording ("Export Launcher File").
- 1.4.0: tiled home screen redesign; fixed two libadb hangs (Eli saw "0%" forever installing the watch app);
  stall watchdog; icons only load on the Watch apps page.
