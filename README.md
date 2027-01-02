# DartLens 3.2

DartLens is an independent dart scanner and scorer for Android. The phone points its camera at a dartboard, finds where each dart tip landed, maps that point to a score and hosts a scoreboard website for phones, tablets and PCs on the same Wi-Fi. The app contains its own scanner, calibration, game engine, local database and web server. It does not use Autodarts or Winmau code, images or cloud services.

- App name: **DartLens**, package `dev.dartlens`, version 3.2.0 (versionCode 7)
- Installable APK: [dist/DartLens-3.2.0.apk](dist/DartLens-3.2.0.apk) (15.3 MB, signed, Android 8.0+ / API 26+), also on the GitHub release `v3.2.0`
- Web app (offline, bundled in the APK and served by the phone): `app/src/main/assets/web/`
- Modules: `:core` (pure Kotlin scanner, calibration, game engine, statistics), `:app` (Android app, camera, Room, LAN server, Compose UI, web UI), `:benchmark` (JVM benchmark tool)

## What is in the box

| Area | What it does |
| --- | --- |
| Look and feel | Dark charcoal theme with a subtle red accent, six accent colours, light / dark / system mode, Compact and Comfortable interface density, cards, chips, animated score changes and consistent spacing on every screen. Sounds and animations can be switched off. |
| Voice caller | Speaks each completed turn (score, 180, no score, bust, checkout, game shot for leg, set and match). Uses the Android text-to-speech engine on the phone and the browser speech voice on the LAN site. Off by default; switch on in Settings. |
| Smart checkout | Up to three checkout routes per turn, favourite double tried first (for example D16), and a full checkout table for 2 to 170 on the phone and the web. Double-out, master-out and straight-out rules are honoured. |
| DartBot opponent | Play X01 against a bot at a chosen level from 40 to 100 (3-dart average). The bot is added as the last player and throws its whole visit at once. Its darts are deterministic, so undo, redo, correction and match replay give the same result. |
| Match summary and rematch | When an X01 match ends, a summary lists each player's 3-dart average, checkout ratio, highest checkout, 180s and shortest leg in darts. **Rematch** starts the same match again (same players, mode, rules, legs, sets and bot) on the phone, the web app and the API (`POST /api/game/rematch`, WebSocket `rematch`). |
| Hit map and shortest leg | Statistics add a hit map per player: dart counts for every triple, double and single on 1 to 20, plus bull and miss, shaded by frequency. The shortest won leg is tracked in darts. |
| Dashboard | Quick Start for every game mode, resume previous match, scanner status and health indicator, camera preview, calibration status, server status and connected devices, recent matches, player statistics, average score, highest checkout and recent performance. Ten widgets can be shown, hidden and moved up or down; the order and hidden state are saved. |
| Scanner | Finds the tip of each dart, not a bounding box, from a before/after background model. Uses temporal confirmation, shape and shadow filters, adaptive noise handling, camera-move pausing, removal tracking, hidden-dart handling and a radial tip splitter for darts that share one silhouette. Tracking adds adaptive tip smoothing (fast settle, then low jitter), velocity prediction, alternate owner matching when a silhouette flickers and pull-out detection inside a cluster (only the pulled dart is removed). Every detection carries detection, tip, calibration and score confidence; low confidence asks for review. |
| Calibration | Automatic board detection and calibration: the board is found and fitted wherever it is in the view (no centring, no button press), applied after two consistent detections, and found again after a camera move. The guide ring auto-fits the detected board (moves and scales with it) and turns green as soon as the board is usable. Also: live overlay, quality score, camera movement warning, manual 5-point correction, Brown lens distortion sliders (k1, k2) and multiple saved profiles. |
| Diagnostics | Dedicated screen with camera FPS, processing FPS, detection latency, resolution, CPU and memory use, thermal status, confidence, calibration status, dropped frames, a performance graph, log export and a scanner self-test. |
| Games | 501, 301, 701, 1001, custom starting score, Cricket, Count Up, Around the Clock, Bob's 27, Shanghai, Practice mode and Checkout Practice. Custom names, legs and sets, double-in, double-out, master-out, turn management, bust detection, undo, redo, correction, resume, rematch, and history. Shanghai: rounds 1 to 20, a single, double and triple of the round number in one visit wins at once, otherwise the highest total after round 20 wins. X01 can be played against DartBot. |
| Practice | Around the Clock, target doubles, target triples, bullseye, random target and checkout practice with progress over time from recorded results. |
| Statistics | Three-dart average, first-nine average, checkout percentage, highest checkout, 180 / 140+ / 100+ counts, double accuracy, best and worst doubles by target (D1 to D20 and bull), shortest won leg, a hit map by target, scoring distribution, win rate, performance history, player comparison, filters by date, mode, player and match, bar and line charts. Only real recorded throws are used. |
| LAN website | Offline web app served by the phone on port 8080: live scoreboard synced over WebSocket with automatic reconnection and a connection quality indicator, QR code joining without installing an app, guest joining, host controls, guest scoring/view permissions, device kick, game, history, statistics, calibration, diagnostics, benchmark dashboard and settings. Includes Shanghai, DartBot in the new-game form, three checkout routes, the checkout table, best and worst doubles, the match summary with Rematch, the hit map and the browser voice caller. |
| Data and settings | Room database (version 3) for calibrations, games, throws, devices and evaluation records; games store the bot player and level after a migration from version 2. Settings for theme, accent, density, camera, sensitivity, confidence threshold, sound, animations, voice caller, favourite checkout double, network and privacy are stored persistently. Full backup and restore as a file or pasted JSON (version 3.2.0). |
| Tests and benchmark | 87 unit and scenario tests in `:core`, 17 web tests (`node scripts/web-test.mjs`), and the `:benchmark` tool that writes measured numbers to `benchmarks/latest.json` and the web dashboard. Version 3.2.0 adds 3 core tests in `FeatureV32Test` and 1 web test; the scanner benchmark is unchanged because no scanner code changed. |

## Important limits

- **No real camera or phone was available during this build.** The APK compiles, is signed and its contents were checked; the core pipeline is tested on synthetic frames and the web logic runs in Node tests. Version 1.0.0 was installed and run on a phone by the user; versions 1.0.1 to 1.0.3, 3.0.0, 3.1.0 and 3.2.0 have not been run on a phone, emulator or real camera yet. The Compose screens and the web UI in a browser were not viewed, and the voice caller was not heard on a phone or in a browser. Test it on your device first.
- **Version 3.2.0 (versionCode 7) is the current release** and includes 3.1.0 (voice caller, smart checkout, DartBot, Shanghai, best/worst doubles) and the 3.0 rebuild (automatic board detection, auto-fit guide ring, tracking improvements). It is signed with the same local test key as 3.0.0, so it installs over a 3.0.0 or 3.1.0 build. The new match summary, rematch, hit map and shortest-leg numbers are tested in JVM and Node tests only; no phone or browser was available.
- **All accuracy numbers are synthetic.** They come from the software renderer in `SyntheticBoard`, not from real dartboards or cameras.
- The scanner is geometric computer vision (no ML model, no OpenCV, no TFLite). On synthetic frames all 63 segments score correctly (mean tip error 1.65 mm, max 3.34 mm, no wrong auto-accept). Auto-calibration can still place the board about 1.7 mm off on some cameras, so a dart right on a wire can fall into the neighbouring bed; such darts are flagged for review.
- Lens distortion is corrected with manual Brown k1/k2 values. There is no automatic distortion estimation; the default k1 is 0.
- Overlapping darts that form one silhouette are split into their tips (tested with a three-dart cluster). Two darts whose tips are very close together (for example inner singles of neighbouring sectors) can still be reported as one dart and need manual correction.
- One camera cannot see a dart hidden under another dart. The scanner reports it when the front dart is removed and never auto-accepts it. Multi-camera fusion exists in `:core`, but the app uses one camera.
- Latency numbers depend heavily on the build machine load and are reported as measured; see `docs/BENCHMARK.md`.

## Repository layout

```
core/      pure Kotlin JVM library: geometry, distortion, calibration, scanner, game, statistics, synthetic renderer, image ops
app/       Android app: Compose UI 3.0, CameraX service, Room DB, Ktor LAN server, web assets, release keystore
benchmark/ JVM tool that runs the real pipeline on synthetic frames and writes JSON
benchmarks/latest.json   measured benchmark output
dist/DartLens-3.2.0.apk  signed release APK
docs/      BUILD.md, USER_GUIDE.md, ARCHITECTURE.md, BENCHMARK.md, RELEASE_NOTES.md
site/      static GitHub Pages site built by scripts/build-pages.py
CHANGELOG.md
```

## Quick start

1. Install `dist/DartLens-3.2.0.apk` on an Android phone (Android 8.0 or newer).
2. Open DartLens, allow Camera and Notifications. The dashboard shows scanner, camera, calibration and server status.
3. Open **Scan**, press **Start camera** and point the camera at the board. It does not need to be centred: automatic board detection is on by default, finds the board anywhere in the view, fits the guide ring to it and applies the calibration after two matching detections. The ring turns green as soon as the board is usable.
4. To check the fit by hand, run **Auto-calibrate** and press **Confirm**, or use manual 5-point correction or the distortion sliders when confidence is low.
5. In **Settings** choose theme, accent colour, density, sound, animations, processing width, confidence threshold, voice caller, favourite double and network options.
6. Start the server on the dashboard or in **Network**, then scan the QR code on another device in the same Wi-Fi (no app needed) or open the shown URL.
7. Start a game or practice drill in **Game** (or from the dashboard). In Quick Start you can add DartBot to an X01 game. The Game tab shows up to three checkout routes and a checkout table (2-170). When an X01 match ends, a match summary appears with a **Rematch** button. Shanghai is a party mode in the mode list. Low-confidence darts wait for Accept / Correct / Reject.

Detailed guides:

- [CHANGELOG.md](CHANGELOG.md) - what changed in 3.2.0 and earlier versions.
- [docs/RELEASE_NOTES.md](docs/RELEASE_NOTES.md) - release notes for 3.2.0.
- [docs/BUILD.md](docs/BUILD.md) - build the APK, run tests and the benchmark.
- [docs/USER_GUIDE.md](docs/USER_GUIDE.md) - install, permissions, every screen, calibration, scanning, games, statistics, web UI, network, backup, troubleshooting.
- [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) - modules, pipeline, data model, API, web UI, design decisions.
- [docs/BENCHMARK.md](docs/BENCHMARK.md) - method, latest measured results, known weaknesses.

## Build from source in short

```
export JAVA_HOME=$HOME/tools/jdk PATH=$HOME/tools/jdk/bin:$HOME/tools/gradle-8.11.1/bin:$PATH
gradle --no-daemon :core:test
gradle --no-daemon :benchmark:run
gradle --no-daemon :app:assembleRelease
node scripts/web-test.mjs
python3 scripts/build-pages.py
```

See [docs/BUILD.md](docs/BUILD.md) for memory settings, signing and the toolchain helper.
