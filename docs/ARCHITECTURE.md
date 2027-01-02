# Architecture

Version 3.0.0.

## 1. Modules

- `:core` - pure Kotlin JVM library, no Android dependency: board geometry and score lookup, homography and Brown lens distortion, calibration detection and quality report, camera shift detector, scanner pipeline (`DartDetector`, `ScannerSession`), game engine for all modes and practice drills, statistics engine, multi-view fusion, synthetic board renderer for tests and benchmark.
- `:app` - Android app: Compose UI 3.0, CameraX capture, foreground camera service, Room database, embedded Ktor server (REST + WebSocket) and the offline web app in `app/src/main/assets/web/`.
- `:benchmark` - JVM tool that runs the real `:core` pipeline on labelled synthetic frames and writes `benchmarks/latest.json` plus the copy shipped in the APK.

## 2. Board model and scoring

`BoardModel` holds the standard dartboard dimensions in millimetres: inner bull 6.35, outer bull 15.9, triple ring 99 to 107, double ring 162 to 170, 20 sectors of 18 degrees with 20 at the top. `scoreAt(x, y)` returns segment, multiplier, label (for example `T20`, `D16`, `BULL`, `MISS`), score and the distance to the nearest ring or sector boundary. `segmentCenter` gives a point well inside a ring and sector. The physical tip position determines the score; shaft and flight are only used to find the tip.

## 3. Calibration and distortion

- Automatic calibration detects the outer double ellipse, inner bull and colour boundaries on the double ring, fits a perspective homography and reports a quality score, orientation and notes. A low-confidence fit is not applied.
- Manual calibration uses five tapped points (bull, D20, D6, D3, D11).
- Brown radial distortion (k1, k2) is applied in the board mapping in both directions. Distortion is manual: `k1Estimated = 0` and the app never claims automatic estimation.
- `CameraShiftDetector` compares a fingerprint of the calibrated view with the live frame. When the camera moves, scoring pauses, a warning is shown and the user must restore or recalibrate.
- Several calibration profiles are stored in Room with name, quality, matrix and distortion terms.

## 4. Scanner pipeline (`DartDetector`)

1. Preprocess the frame (scale to 480/640/800 px processing width), compute a lighting-normalised gray image, adaptive background model with slow blend outside dart boxes, foreground mask from difference to background with contrast normalisation, noise reduction and adaptive thresholding.
2. Connected components with shape statistics; small fragments of the same dart (edge-on flight, separated steel tip) are merged.
3. Track existing darts by the fraction of their own pixels still in the foreground, then by component ownership. Removal is confirmed after several missing frames; a dart whose tip spot is still covered is treated as hidden instead.
4. Overlapping darts: when a silhouette grows or is shared by several tracks, or a merged cluster must be separated, `findRadialTips` finds tip candidates on the V-facing silhouette boundary along radial lines from the vanishing point (the calibration's board centre image), applies finger, centring, width and steel-tip extension checks, and removes tips that lie in the barrel corridor of another tip. Each dart then stores only its own tip/barrel corridor pixels, so one dart can be pulled out of a cluster while the others stay tracked.
5. New darts are candidates over consecutive frames (temporal confirmation, drift limit). Stability filters reject shadows, flicker, noise, moving hands and reflections. A dart is accepted only when confirmed and its tip is stable.
6. Confidence: `ConfidenceBreakdown` combines shape, contrast, tip, persistence, score-margin (distance to boundary), calibration quality and occlusion into detection, tip, calibration and score confidences and a final score confidence. Below threshold, or with weak/moved calibration or a boundary dart, the dart goes to review.
7. Camera motion pauses processing; a hidden dart is reported as recovered when the front dart is removed and is never auto-accepted.
8. Brown distortion correction and the homography map the tip to board millimetres before scoring.

Adaptive processing chooses the processing stride from measured frame time within limits and reports the choice; it never silently reduces accuracy settings. Debug logging is off by default.

## 5. Game engine and statistics

- `GameMode`: `X01_501`, `X01_301`, `X01_701`, `X01_1001`, `X01_CUSTOM`, `CRICKET`, `COUNT_UP`, `AROUND_THE_CLOCK`, `PRACTICE`, `CHECKOUT_PRACTICE`, `BOBS_27`.
- `GameConfig`: mode, player names (1 to 4), double-in, double-out, master-out, legs and sets to win, custom start score, Count Up rounds, Around the Clock bull, practice drill, target, rounds and seed, Bob's 27 bull.
- `PracticeDrill`: `AROUND_THE_CLOCK`, `DOUBLES`, `TRIPLES`, `BULLSEYE`, `RANDOM_TARGET`.
- Engine events cover throws, busts, visits, legs, sets, match win, undo/redo stacks, correction of the last throw, checkout suggestions and resume from stored throws.
- `StatsEngine` works only on recorded matches and throws: three-dart average, first-nine average, checkout percentage and highest checkout, 180 / 140+ / 100+ counts, double accuracy, scoring distribution, win rate, performance history, player comparison and practice progress, all with filters for date range, mode, player and match.

## 6. Android app (`:app`)

- Compose UI in `ui/`: `UiKit.kt` (palette, six accents, light/dark theme, cards, chips, segment picker, camera preview with overlay, QR helper), `MainActivity.kt` (root, bottom navigation Home / Scan / Game / Stats / Settings, routes for History, Diagnostics, Network, permission handling, density scaling), `DashboardTab.kt` (ten reorderable widgets), `ScanTab.kt` (calibration, distortion sliders, candidates, review, profiles), `GameTab.kt` (new game, scoreboard, keypad, checkout, undo/redo/correct/end), `StatsTab.kt` (filters, comparison, charts, history), `DiagnosticsTab.kt` (metrics, graph, self-test, log export, network screen), `SettingsTab.kt` (appearance, scanner, network, privacy, backup/restore, tools).
- Dashboard widget order and hidden state are saved in SharedPreferences. Other settings live in DataStore/SharedPreferences and Room.
- `ScanCoordinator` connects CameraX frames, `ScannerSession`, the game session, persistence and the web server.
- `WebServer.kt` serves the web assets, REST API and a WebSocket at `/ws` for real-time sync. Network screen uses public wrappers `hostKick(id)` and `hostSetPermission(id, permission)`.
- Sound effects (dart detected, score confirmed, bust, checkout, leg won, match won) and animations can be switched off in Settings.

## 7. REST and WebSocket API

- Static: `/` (web app), `/api/status`, `/api/snapshot.jpg`, `/api/benchmark`, `/api/qr.png`, `/ws`.
- Auth: `POST /api/auth` (guest name or admin PIN, returns token and role).
- Game: `POST /api/game/new`, `/game/throw`, `/game/undo`, `/game/redo`, `/game/correct`, `/game/end`, `/game/resume`; `GET /api/games`, `/games/{id}`, `/stats`, `/checkout`.
- Scanning: `POST /api/scan/reset`, `/pending/{id}/accept`, `/pending/{id}/reject`.
- Calibration: `POST /api/calibrate/auto`, `/confirm`, `/discard`, `/manual`, `/distortion`; `GET /api/calibrations`; `POST /api/calibrations/{id}/activate`; `DELETE /api/calibrations/{id}`.
- Devices and host: `GET /api/devices`, `/lobby`; `POST /api/devices/{id}/kick`, `/devices/{id}/permission`.
- Diagnostics and data: `GET /api/diagnostics`, `/diagnostics/logs`, `/backup`; `POST /api/diagnostics/selftest`, `/restore`; `GET` and `PUT /api/settings`.
- Every dart in the snapshot carries image coordinates, board millimetres, segment, score, detection/tip/calibration/score confidences, autoAccepted, recovered, occluded, visible and boundary distance.

## 8. Web app

`app/src/main/assets/web/` has no build step and no external resources: `index.html`, `styles.css`, `app.js` and `web-core.js` (scoring, formatting and board drawing helpers shared with `scripts/web-test.mjs`). Tabs: Live, Game/Scoreboard, History, Stats, Calibration, Devices, Diagnostics, Benchmark, Settings. The client uses REST for actions and `/ws` for live updates with automatic reconnect and a connection quality indicator. The same dark charcoal and accent design as the phone app, with theme and accent synced from the host settings.

## 9. Data and backup

Room stores calibrations, games, throws, devices and evaluation records. A backup is a JSON document with a version, settings and all tables; restore validates the document before replacing data. `POST /api/backup` returns it and `POST /api/restore` applies it; the Settings screen can also export to a file and restore from a file or pasted JSON.

## 10. Threading and performance

Camera frames are processed on a single background worker per session; the web server runs on Ktor's own threads; UI state is updated on the main thread. Processing is adaptive to frame time and device capability. The benchmark and tests run the same core code on the JVM.

## 11. Design decisions and limits

- Pure Kotlin geometric vision: no ML model, no OpenCV, no cloud.
- Manual Brown distortion only; no automatic estimation.
- Overlapping darts are handled by the radial tip splitter with corridor pixel ownership; very close tip pairs can still merge and need manual correction.
- Multi-camera fusion exists in `:core` but the app uses one camera.
- Not verified on a real device: see `docs/BENCHMARK.md` and the README limits.
