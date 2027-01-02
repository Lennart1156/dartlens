# Changelog

All notable changes to DartLens.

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
- `:app:assembleRelease`: signed APK `dist/DartLens-3.0.0.apk`, 15,244,402 bytes, SHA-256 `ee02a4da91bae29094a8e013d636d4d0bf71b604ef6a67dddc3154f4744f6c5d`.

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
