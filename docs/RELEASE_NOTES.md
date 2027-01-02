# DartLens 3.0.0 release notes

**Release date:** 2027-01-02
**APK:** `DartLens-3.0.0.apk` (15,244,402 bytes, signed, Android 8.0+ / API 26+)
**SHA-256:** `ee02a4da91bae29094a8e013d636d4d0bf71b604ef6a67dddc3154f4744f6c5d`
**Package:** `dev.dartlens`, versionName 3.0.0, versionCode 5

This is the complete 3.0 quality and accuracy overhaul. It touches every screen, the scanner, calibration, games, statistics, the web app and the network layer.

## Highlights

- **New look on every screen**: dark charcoal with subtle red accent, six accent colours, light / dark / system mode, Compact and Comfortable density, animated scores, optional sound effects.
- **Customisable dashboard**: Quick Start for every mode, resume, scanner health, camera preview, calibration, server and devices, recent matches, player statistics, average, highest checkout, recent performance. Hide and reorder widgets.
- **Scanner accuracy**: overlapping darts that share a silhouette are now split into their tips; each dart in a cluster is tracked and removed on its own; distortion correction is applied to board coordinates; confidence is shown as detection, tip, calibration and score confidence and low confidence asks for review.
- **Calibration**: live overlay, quality score, orientation, multiple profiles, camera move warning, manual 5-point correction and Brown k1/k2 distortion sliders.
- **Diagnostics**: FPS, latency, resolution, CPU, memory, thermal status, dropped frames, graph, log export and scanner self-test.
- **More games**: 501, 301, 701, 1001, Custom X01, Cricket, Count Up, Around the Clock, Bob's 27, Practice mode and Checkout Practice. Double-in, master-out, custom names, legs and sets, redo, correction, resume.
- **Practice drills**: Around the Clock, target doubles, target triples, bullseye and random target with recorded progress.
- **Advanced statistics**: three-dart average, first-nine average, checkout %, highest checkout, 180 / 140+ / 100+, double accuracy, scoring distribution, win rate, performance charts, player comparison and filters by date, mode, player and match.
- **Better local network**: QR join without installing an app, connected device management, host controls, guest permissions, real-time sync over WebSocket with automatic reconnect and a connection quality indicator.
- **Backup and restore**: export or paste a complete JSON backup from Settings.
- **Updated web app** bundled in the APK and served by the phone.

## Measured results (synthetic frames only)

- All 63 segments: 63/63 correct, 0 missed, 0 extra events, 58 auto-accepted and all 58 correct.
- Tip error: mean 1.65 mm, median 1.66 mm, p95 3.09 mm, max 3.34 mm.
- Rings: 26/26 correct. Noise-only frames: 0 false darts. Harsh shadow: 3/3 correct. Lighting change: 0 false darts, dart still correct.
- Camera move: 1 event, 0 darts accepted while moved, correct after restore.
- Hidden dart revealed: correct and flagged recovered, never auto-accepted.
- Removal: 3 darts, middle dart pulled out cleanly, extra landings 0, active after all removed 0.
- Multiple and overlapping darts: 4/4 correct, 4 events, 0 duplicates.
- Lens distortion: board coordinate error 0.00 mm with k1/k2, 1.98 mm without.
- Automatic calibration on 3 cameras: quality 0.82 / 0.84 / 0.87, max board error 1.46 to 1.66 mm. Camera 2 still scores a D20 dart as S20 (about 2 mm angular error at the ring), flagged for review.
- Latency: the build machine was shared and loaded for the final run (98.3 ms mean, 126.8 ms p95); an earlier run of the same check on a quiet machine gave 15.2 ms against 21.9 ms for 1.0.3. No reliable latency comparison is claimed.
- Tests: 65 core tests pass, 15 web tests pass.

## Limits and what is not verified

- No phone, emulator, real camera or browser was available in the build environment. The APK compiles, is signed and its contents were checked; the core runs on synthetic frames. The Compose screens, the web UI in a browser, CameraX capture, real-camera accuracy and on-device WebSocket sync were not run here. Please test on your device and report problems.
- All accuracy numbers are synthetic and do not describe real boards, light, glare or motion blur.
- Two darts with tips very close together (for example inner singles of neighbouring sectors) can still be reported as one dart; correct it in the review flow.
- Distortion is manual only. Auto-calibration can be about 2 mm off in angle.
- The repository keystore uses a local default password; make your own keystore before sharing builds widely.

Full details: `CHANGELOG.md`, `docs/BENCHMARK.md`, `docs/USER_GUIDE.md`, `docs/ARCHITECTURE.md`, `docs/BUILD.md`.
