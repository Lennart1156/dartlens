# Changelog

All notable changes to DartLens.

## 3.2.0 - 2027-01-02

Version 3.2 adds a match summary with quick rematch, a hit map by target and shortest-leg statistics. Version code 7, APK `dist/DartLens-3.2.0.apk`.

### Added

- **Match summary**: when an X01 match ends, `MatchStats.compute` numbers are shown per player on the phone Game tab and on the web Game screen: 3-dart average, checkout ratio and percent, highest checkout, 180s and shortest leg in darts. `/api/games/{id}` (and the game state) adds `matchSummary` for finished X01 games.
- **Rematch**: `ScanCoordinator.rematch` starts a new match with the current game configuration (players, mode, rules, legs, sets, bot). Phone Game tab: **Rematch** button on the finished card. Web Game tab: **Rematch** button. API: `POST /api/game/rematch`; WebSocket command `rematch`. An unfinished match is closed before the rematch starts.
- **Hit map**: `StatsEngine.career` adds `segments` (`SegmentHit`: label, hits) counting every recorded dart per player by segment (triples, doubles and singles 1 to 20, 25, BULL, MISS), including a live unfinished visit. The phone Stats tab and the web Stats screen draw a shaded hit map. `/api/stats` adds `segments`.
- **Shortest leg**: `MatchStats.bestLegDarts(state)` returns the fewest darts in a won X01 leg per player; `StatsEngine.career` adds `bestLegDarts` (minimum over matches, 0 when no leg was won). Shown on phone and web player cards, in the match summary and in `/api/stats`.
- **Tests**: `FeatureV32Test` (3 core tests: shortest leg, segment hit counts including a live visit, finished-match summary numbers and fresh rematch state). Total `:core` tests: 87 in 13 classes. Web tests: 17 (new test for `segmentMatrix`, hit map rendering, rematch action and version).

### Changed

- App version 3.2.0 (versionCode 7). Backup version 3.2.0.
- Web settings/about box and web tests updated for 3.2.0.

### Verified in this change

- `:core:test`: 87 tests, 0 failures.
- `node scripts/web-test.mjs`: 17 tests pass.
- `:app:compileDebugKotlin`: passes.
- `:app:assembleRelease`: signed APK `dist/DartLens-3.2.0.apk`, 15,282,154 bytes, SHA-256 `1d3b46459d52bb08042e455e66a0289fa07343970c7a5b4aeba26feb0ff9e785`. `apksigner verify` reports APK Signature Scheme v2 with certificate SHA-256 `3b50a6c280cd660718c9378568f6656a55c1e0d3cd72fdc9dcd3ea803542e9de` (same key as 3.0.0 and 3.1.0). `aapt2 dump badging` reports package `dev.dartlens`, versionCode 7, versionName 3.2.0. The APK contains the updated web assets (`segmentMatrix`, hit map styles, rematch action, match summary) and the new `bestLegDarts` / `rematch` code in the dex files.
- Scanner benchmark not rerun: no scanner code changed in 3.2.0. The numbers in `benchmarks/latest.json` and `docs/BENCHMARK.md` remain the measured values from the 3.0 rebuild (synthetic frames).

### Not verified

- No real phone, camera or browser: the match summary, Rematch buttons, hit map grid and shortest-leg lines on the phone and web screens were not viewed.
- Rematch was not run on a device or through a real browser session; it is covered by code review, the core fresh-state test and the web tests only.
- Installation over 3.1.0 was not run on a phone.

## 3.1.0 - 2027-01-02

Version 3.1 adds voice, smart checkout, a bot opponent, a new party mode and deeper doubles statistics, with ideas taken from other dart scoring apps (referee voice callers, checkout route hints, practice bots, party modes like Shanghai and per-target doubles statistics). Version code 6, APK `dist/DartLens-3.1.0.apk`. It also includes the automatic board detection, auto-fit guide ring and tracking changes that were built but not published after 3.0.0 (listed under "3.0.0 rebuild" below).

### Added

- **Voice caller** (setting `voiceCaller`, default off; Compose Settings, web Settings, backup/restore, `/api/settings`). Android `VoiceCaller` uses the system TextToSpeech engine; the web app uses `speechSynthesis`. Phrases come from `DartCaller` on the phone and `callerLine` in `web-core.js` for the same turn: score total, 180, 140, 100, no score, bust, checkout, game shot for leg, set and match. `ScanCoordinator` speaks each turn that finishes after a throw.
- **Smart checkout**: `CheckoutCalculator.suggestRoutes` returns up to three valid routes for the finish rule, tries the favourite double first and avoids duplicate leading darts; `CheckoutCalculator.table` gives the best route for every score 2 to 170. New setting `favouriteDouble` (0 = none, 1..20 = Dn, 25 = bull). The phone Game tab shows up to three routes and an expandable checkout table; the web Game tab shows the same. `/api/game` adds `checkoutRoutes` and `checkoutTable`.
- **DartBot opponent** for X01: `BotPlayer` in the core engine plays the bot's visit automatically after the human turn, following checkout routes when a finish exists and aiming at triple 20 otherwise. Levels 40 to 100 set the 3-dart average. The bot must be the last player; its darts are deterministic from the game state and throw count, so undo, redo, correction and match replay rebuild the same turns (bot throws are not stored as rows). Phone Quick Start and the web new-game form add a bot. Room database version 3 adds `botPlayer` and `botAverage` to games (migration 2 to 3, existing games keep no bot); backup version 3.1.0 and the REST API carry the fields.
- **Shanghai** game mode on phone and web: rounds 1 to 20, three darts at the round number; singles, doubles and triples score. A single, double and triple of the round number in one visit wins at once; otherwise the highest total after round 20 wins.
- **Best and worst doubles**: `StatsEngine.career` adds `DoubleTargetStat` per double target (D1 to D20 and bull). The phone Stats tab and the web Stats screen list best and worst three doubles; `/api/stats` adds `doubleTargets`.
- **Tests**: `FeatureV31Test` (12 core tests: Shanghai rules, checkout routes, favourite double, checkout table, caller phrases, doubles by target, bot validation, automatic turn, replay determinism, bot averages). Total `:core` tests: 84 in 12 classes. Web tests: 16 (Shanghai mode, caller lines, doubles leaders).

### Verified in this change

- `:core:test`: 84 tests, 0 failures.
- `node scripts/web-test.mjs`: 16 tests pass.
- `:app:compileDebugKotlin`: passes.
- `:app:assembleRelease`: signed APK `dist/DartLens-3.1.0.apk`, 15,264,562 bytes, SHA-256 `33fd84102f9bbc862ea575eb4b208d98a47007dabb949fdb4119db20f8741546`. `apksigner verify` reports APK Signature Scheme v2 with certificate SHA-256 `3b50a6c280cd660718c9378568f6656a55c1e0d3cd72fdc9dcd3ea803542e9de` (same key as 3.0.0). `aapt2 dump badging` reports package `dev.dartlens`, versionCode 6, versionName 3.1.0. The APK contains the updated web assets and the `VoiceCaller` / `DartCaller` / `BotPlayer` classes.
- Bot calibration in a 9-leg synthetic X01 match, human always misses: level 50 averaged 57.8 and level 100 averaged 103.3 (3-dart average, busts counted as 0). Levels are approximate. These are model numbers from the JVM test, not measurements of real players.
- Scanner code is unchanged in 3.1.0, so the benchmark numbers in `benchmarks/latest.json` and `docs/BENCHMARK.md` stay the same; the benchmark was not rerun for this release.

### Not verified

- No real phone, camera or browser: the new Compose screens (voice switch, favourite double chips, routes, checkout table, bot switches, Shanghai UI, doubles lines) and the web UI changes were not viewed.
- The voice caller was not heard: Android TextToSpeech behaviour, available voices and browser speech synthesis were not run on a device or browser.
- DartBot was not played on a device. Its averages are from the synthetic engine test only.
- Installation over 3.0.0 and the Room migration 2 to 3 were not run on a phone.

## 3.0.0 rebuild (included in 3.1.0, not published separately)

Automatic board detection with an auto-fit guide ring, and better tracking. Was built as `dist/DartLens-3.0.0.apk` with the new code included (same version 3.0.0, versionCode 5, same signing key).

### Added

- **Automatic board detect and auto-fit** (new setting `autoDetect`, on by default; Compose Settings, web Settings and backup/restore). No centring and no button press: the board is found anywhere in the view, the candidate overlay is shown, and the calibration is applied automatically after two consecutive consistent detections (quality at least 0.65, centres within 0.04, not more than 4 s apart). The first frame never applies.
- **Guide ring auto-fit**: `BoardFraming.Guide` now carries the board centre and radii (`radiusX`, `radiusY`, `fitted`). `BoardFraming.scan` fits the ring from the detected coloured ring (margin 1.10) and accepts an off-centre board as `board_ok`; `BoardFraming.forCalibration` fits the ring from the calibrated homography. The Compose preview and the web live view draw an ellipse around the detected board instead of a fixed centred circle. The old `move_left/right/up/down` steps are gone; only too far, cut-off and out-of-frame stay red.
- **Re-acquisition after a camera move**: while the camera stays moved (1.2 s), the coordinator runs the board detector in the background (about every 0.9 s) and applies a matching new calibration when the board is found again. A manual Auto-calibrate candidate is never overridden.
- **Tracking**: adaptive tip smoothing (0.60 weight for the first two updates, then 0.18 to 0.28 depending on tip margin; jump cap and velocity clamp), velocity prediction for split tips, alternate owner matching when a silhouette flickers but a compatible dart is still at the predicted position, duplicate candidate rejection by corridor or 55 % bounding-box overlap, and close-dart acceptance.
- **Tests**: `AutoBoardAcquisitionTest` (off-centre cameras, two-frame apply, weak/jumping/gap/missing board cases, end-to-end off-centre dart score), `TrackingRobustnessTest` (resting jitter, short loss keeps the track, close darts S20/S1, cluster pull-out), extra `BoardFramingTest` auto-fit and off-centre cases. 72 `:core` tests in total.
- **Benchmark**: fourth off-centre camera row in `autoCalibration`, nested `autoAcquisition` rows (4 cameras, two frames), nested `multipleDarts.tracking` metrics (jitter, short loss, close darts, cluster pull-out). Web benchmark screen shows both.

### Fixed

- A dart pulled out of the middle of an overlapping cluster was not removed when the merged silhouette still had no tip for it; the track now counts missing frames while it has no own tip and no foreground at its old tip (below 0.08 of the tip disc), and is removed after the usual missing frames. The two remaining darts stay tracked and scored.

### Verified in this change

- `:core:test`: 72 tests, 0 failures.
- `node scripts/web-test.mjs`: 15 tests pass.
- `:app:compileDebugKotlin`: passes.
- `:app:assembleRelease`: signed APK `dist/DartLens-3.0.0.apk`, 15,245,946 bytes, SHA-256 `78bdefaab16d533ed7ff9b279ec58486868cb819b91515eb0581ea16f6227ad6`. Signature verified (APK Signature Scheme v2) with the same certificate as the first 3.0.0 APK (certificate SHA-256 `3b50a6c280cd660718c9378568f6656a55c1e0d3cd72fdc9dcd3ea803542e9de`). Inside the APK: `assets/web/index.html` has `setAutoDetect`, `assets/web/app.js` has the fitted-ring and auto-detect code, `assets/web/data/benchmark.json` has the new auto-acquire and tracking metrics, and `classes2.dex` contains `AutoBoardAcquisition`.
- `:benchmark:run`: all 63 segments correct, mean tip error 1.65 mm, max 3.34 mm, auto-accepted 58 of 58 correct; auto-acquire applied 4 of 4 cameras after 2 frames with 0 first-frame applies (off-centre camera centre x = 0.633, quality 0.81, board error 1.58 mm); tracking jitter std 0.023 / 0.027 mm, short loss keeps the track, close darts 18 mm apart both detected and active, cluster pull-out removes only the pulled dart (2 active after, 0 extra landings); removal 3/3 checks true; multiple darts 4/4 with 0 duplicates.

### Not verified

- No real phone, camera or browser: the Compose auto-fit ellipse and the web live-view ellipse were not viewed, and real-camera auto-detection quality is unknown. All numbers are synthetic.
- The rebuilt APK was not installed on a phone or emulator. Installation over an older 3.0.0 build and runtime behaviour on a device are untested.

## 3.0.0 - 2027-01-02

Version 3.0 is a complete quality and accuracy overhaul. Version code 5, APK `dist/DartLens-3.0.0.apk`.

### Added

- **New design system and every screen redesigned**: dark charcoal theme with subtle red accent, light / dark / system mode, six accent colours, Compact and Comfortable density, cards, chips, animated score changes, optional sounds (dart detected, score confirmed, bust, checkout, leg won, match won), animations and sounds switchable.
- **Dashboard**: Quick Start for every mode, resume match, scanner health indicator, camera preview, calibration status, server status and devices, recent matches, player statistics, average score, highest checkout, recent performance; ten widgets that can be hidden and reordered with saved layout.
- **Compose UI 3.0** with bottom navigation Home / Scan / Game / Stats / Settings and screens for History, Diagnostics and Network (Kotlin files under `app/src/main/kotlin/dev/dartlens/app/ui/`).
- **Scanner improvements**: radial tip splitter for overlapping darts that share one silhouette, corridor pixel ownership so each dart in a cluster is tracked and removed on its own, improved stem/notch rejection, steel-tip extension, tip-covered removal check, Brown distortion correction used in board mapping.
- **Confidence system**: detection, tip, calibration and score confidence for every dart; low confidence always goes to review.
- **Calibration**: live overlay, quality score, orientation, manual 5-point correction, Brown lens distortion sliders (manual only), multiple profiles, camera movement warning.
- **Diagnostics screen**: camera FPS, processing FPS, latency, resolution, CPU and memory, thermal status, confidence, calibration status, dropped frames, performance graph, log export and scanner self-test.
- **Games**: 701, 1001, Custom X01 starting score, Bob's 27, Practice mode and Checkout Practice added to 501, 301, Cricket, Count Up and Around the Clock. Double-in, master-out, custom names, legs and sets, redo, correction and resume.
- **Practice drills**: Around the Clock, target doubles, target triples, bullseye, random target; progress over time from recorded results.
- **Statistics**: three-dart average, first-nine average, checkout percentage, highest checkout, 180 / 140+ / 100+ counts, double accuracy, scoring distribution, win rate, performance history, player comparison, filters by date, mode, player and match, bar and line charts.
- **Network**: QR join, device management, guest joining, host controls, guest permissions, real-time WebSocket sync, automatic reconnect, connection quality indicator, clearer error messages.
- **Settings and data**: persistent theme, accent, density, camera, scanner sensitivity, confidence threshold, sound, animation, network and privacy settings; full backup and restore by file or pasted JSON.
- **Web app** updated to 3.0 with shared helper module `web-core.js` and 15 Node tests in `scripts/web-test.mjs`.
- **Tests and benchmark**: new tests for game modes, statistics, distortion and self-test, calibration, framing, multi-dart clusters; benchmark sections for rings, dart removal, multiple/overlapping darts and lens distortion; synthetic evaluation dashboard in the web app.
- `CHANGELOG.md`, `docs/RELEASE_NOTES.md`, regenerated `site/`.

### Changed

- App version 3.0.0 (versionCode 5).
- Scanner background subtraction, shadow and noise rejection, temporal confirmation and camera-move handling refined; larger multi-dart benchmark expanded.
- Benchmark multiple-dart and removal scenarios use segment centres for isolated darts so they measure removal and multi-dart handling rather than boundary rounding.

### Fixed

- Duplicate dart events when a dart landed in a cluster with another dart (overlapping silhouettes are now split).
- A dart pulled out of a cluster was not removed when another dart's box still overlapped its old box.
- Revealed-dart logic no longer misreads a shrinking cluster as a recovered dart.
- Web server exposes host kick and permission setters used by the Network screen.

### Verified in this release

- `:core:test`: 65 tests, 0 failures.
- `node scripts/web-test.mjs`: 15 tests pass.
- `:benchmark:run`: all 63 segments correct, mean tip error 1.65 mm, rings 26/26, removal all checks true, multiple/overlapping darts 4/4 with 0 duplicates, noise-only false darts 0, harsh shadow 3/3, lens distortion coordinate error 0.00 mm with terms (1.98 mm without).
- `:app:assembleRelease`: signed APK, 15,244,402 bytes, SHA-256 `ee02a4da91bae29094a8e013d636d4d0bf71b604ef6a67dddc3154f4744f6c5d` (first 3.0.0 build; `dist/DartLens-3.0.0.apk` now holds the rebuilt APK listed under Unreleased).

### Not verified

- No real Android device, camera, emulator or browser was available: Compose UI, the web UI in a browser, CameraX capture, real-camera accuracy and on-device WebSocket sync were not run. All accuracy numbers are synthetic.

## 1.0.3

- Calibration wizard with camera ring guide, settings (4 accents, processing width, confidence, boundary guard, camera check), new look, improved tip detection, auto-accept. 43 core tests. APK `dist/DartLens-1.0.3.apk` (release v1.0.0).

## 1.0.2

- Calibration profiles, camera move detection, review flow improvements.

## 1.0.1

- Bug fixes and detection tuning after first device install.

## 1.0.0

- First release: 501/301, Cricket, Count Up, Around the Clock, scanner pipeline, LAN web scoreboard, calibration, Room database, benchmark.
