# DartLens

DartLens is an independent dart scanner for Android. The phone points its camera at a dartboard, finds where each dart tip landed, maps that point to a score and hosts a scoreboard website for phones, tablets and PCs on the same Wi-Fi. The app contains its own scanner, calibration, game engine, local database and web server. It does not use Autodarts or Winmau code, images or cloud services.

- App name: **DartLens**, package `dev.dartlens`, version 1.0.2
- Installable APK: [dist/DartLens-1.0.2.apk](dist/DartLens-1.0.2.apk) (15.0 MB, signed, Android 8.0+ / API 26+)
- Modules: `:core` (pure Kotlin scanner, calibration, game engine), `:app` (Android app, camera, Room, LAN server, Compose UI, web UI), `:benchmark` (JVM benchmark tool)

## What is in the box

| Area | What it does |
| --- | --- |
| Scanner | Finds the tip of each dart (not a bounding box) from before/after background comparison, temporal confirmation, shape and shadow filters, camera-move pausing, and removal tracking. |
| Scores | Every detection has image coordinates, board millimetres, segment, score, confidence, calibration state and timestamp. Low-confidence darts are never scored silently: they wait in "Needs review" with Accept / Correct / Reject. |
| Calibration wizard | A red/green ring around the camera preview shows whether the camera position is right and tells you how to move it. Setup: mount the phone, point the camera until the ring is green, run Auto-calibrate, confirm the detected board outline, start playing. A low-confidence detection is not applied; the app asks for manual correction. Automatic detection uses the outer-double ellipse, inner bull, colour boundaries on the double ring and a perspective homography. Manual correction uses 5 points. Stored profiles, quality report and camera movement detection with a fingerprint. No model training. |
| Game engine | 501, 301 (double out), Cricket, Count Up, Around the Clock. Undo, correction of the last throw, checkout suggestions, manual scoring with the camera off. |
| LAN website | Offline dark web UI served by the phone on port 8080: live snapshot with overlay, game and keypad, history and statistics, calibration, connected devices, evaluation log, benchmark dashboard, settings. |
| Admin | Optional PIN. Host can let guests score or view only. Admin is needed for calibration, settings and background reset. |
| Data | Room database for calibrations, games, throws, devices and evaluation records. |
| Tests and benchmark | 42 unit/scenario tests on labelled synthetic frames (including 5 tests for the camera position guide); `:benchmark` writes real measured numbers to `benchmarks/latest.json` and to the web dashboard. |

## Important limits

- **No real camera or phone was available during this build.** The APK compiles and is signed, and the core pipeline is tested on synthetic frames. Version 1.0.0 was installed and run on a phone by the user; versions 1.0.1 and 1.0.2 (calibration wizard and camera position ring) have not been run on a phone, emulator or real camera yet. Test it on your device first.
- **All accuracy numbers are synthetic.** They come from the software renderer in `SyntheticBoard`, not from real dartboards or cameras.
- The scanner is geometric computer vision (no ML model, no OpenCV, no TFLite). On synthetic data 60 of 63 segments score correctly, but T15 and T17 can be called S15/S17 and D20 can be called S20 when the tip is mislocated along the dart.
- One camera cannot see a dart hidden under another dart. The scanner reports it when the front dart is removed and never auto-accepts it. Multi-camera fusion exists in `:core` and can separate views that disagree, but the app currently uses one camera.

## Repository layout

```
core/      pure Kotlin JVM library: geometry, calibration, scanner, game, synthetic renderer, image ops
app/       Android app: Compose UI, CameraX service, Room DB, Ktor LAN server, web assets, release keystore
benchmark/ JVM tool that runs the real pipeline on synthetic frames and writes JSON
benchmarks/latest.json   measured benchmark output
dist/DartLens-1.0.2.apk  signed release APK
docs/      BUILD.md, USER_GUIDE.md, ARCHITECTURE.md, BENCHMARK.md
scripts-download-toolchain.sh  user-space download of JDK 17, Android SDK and Gradle 8.11.1 (used in this workspace)
```

## Quick start

1. Install `dist/DartLens-1.0.2.apk` on an Android phone (Android 8.0 or newer).
2. Open DartLens, allow Camera and Notifications, press **Start LAN server** and **Start camera**.
3. Open the URL shown on the phone (for example `http://192.168.1.20:8080`) on another device in the same Wi-Fi.
4. Point the camera at the whole board. The ring around the preview is red until the position is right, then green. Press **Auto-calibrate**, check the outline of the detected board and press **Confirm board**. If confidence is low, use **Manual correction** and tap bull, D20, D6, D3, D11.
5. Start a game in the Game tab. Throw darts. Low-confidence darts appear under "Needs review" for Accept / Correct / Reject.

Detailed guides:

- [docs/BUILD.md](docs/BUILD.md) - build the APK, run tests and the benchmark.
- [docs/USER_GUIDE.md](docs/USER_GUIDE.md) - install, permissions, calibration, scanning, games, web UI, admin, troubleshooting.
- [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) - modules, pipeline, data model, API, web UI, design decisions.
- [docs/BENCHMARK.md](docs/BENCHMARK.md) - method, latest measured results and known failures.

## Build from source in short

```
export JAVA_HOME=$HOME/tools/jdk PATH=$HOME/tools/jdk/bin:$HOME/tools/gradle-8.11.1/bin:$PATH
gradle --no-daemon :core:test
gradle --no-daemon :benchmark:run
gradle --no-daemon :app:assembleRelease
```

See [docs/BUILD.md](docs/BUILD.md) for memory settings, signing and the toolchain helper.
