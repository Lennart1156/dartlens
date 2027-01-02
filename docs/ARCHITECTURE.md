# Architecture

## 1. Modules

```
:core        pure Kotlin JVM library, no Android APIs
  geometry/  Vec2, Segment, BoardDimensions, Homography
  calibration/ CalibrationPoints, CameraCalibration, CalibrationQuality, BoardAutoDetector, BoardFraming
  scanner/   ScannerModels, DartDetector, ScannerSession, CameraShiftDetector
  game/      GameEngine, GameMode, GameConfig, DartThrow, ThrowSource, CheckoutCalculator
  image/     GrayImage, RgbImage, ScanFrame, ImageOps
  synthetic/ SyntheticBoard renderer with ground truth (used by tests and benchmark)
:app         Android application (Compose UI, CameraX, Room, Ktor, web assets)
:benchmark   JVM main that runs the core pipeline on synthetic frames and writes JSON
```

Rule: camera, image processing, game logic and web serving stay in separate layers. `:core` has no Android dependency, so all scoring logic runs in plain JVM tests.

No third-party CV library is used: the scanner is deterministic geometry written in Kotlin. No Autodarts or Winmau code, assets, logos or board images are copied. Graphics in the app are drawn by code (vector launcher icon, Compose Canvas, web Canvas).

## 2. Board model and scoring

`BoardDimensions` holds the standard dartboard dimensions in millimetres: board radius, double/triple ring radii, outer and inner bull, segment radius 170 mm. `BoardModel.scoreAt(xMm, yMm)` maps board-plane millimetres to a `Segment(number, multiplier)` and reports the distance to the nearest boundary. `Segment.label` gives `T20`, `D16`, `S5`, `25`, `BULL`, `MISS`. `Segment.fromLabel` also accepts common variants (`20`, `SB`, `DB`, `50`).

## 3. Calibration

`CalibrationPoints` stores five normalised points (0..1 of the calibration image): centre, top 20, right 6, bottom 3, left 11. `CameraCalibration` stores them with camera id, calibration size, quality, timestamp, auto flag, a small greyscale fingerprint and notes.

Manual calibration: `CalibrationQuality.evaluate` turns the five points into a `Homography` (weighted DLT) and reports quality and geometry notes. `CameraCalibration.homography(width, height)` scales the points to the frame and returns the mapping used by the scanner.

Automatic calibration (`BoardAutoDetector.detect`, works at 480 px width):

1. Threshold and connected components; find the ring shaped component.
2. Refine the outer edge with an ellipse fit over 72 rays.
3. Lock the board centre to the inner bull blob (`bullCx/bullCy`). The centre of the ring ellipse is on the far side of the board plane, so it is kept separately as `cx/cy`.
4. Trace the 20 colour boundaries on the double ring.
5. Assign boundaries to numbers cyclically (40 rotations, handedness check, "20 up"), then run an iterative DLT with two constraint sets: colour boundary transitions at radius 165 mm for angles and inner/outer double-ring radial edges at 162 mm and 170 mm for radii. Up to 5 iterations; require at least 24 matches and RMS at most 4 px. If that fails, use an affine fallback.

Quality and measured errors are in [BENCHMARK.md](BENCHMARK.md).

### Camera position guide and confirmation

`BoardFraming` drives the red/green ring around the camera preview and works without any model or training:

- Before calibration, `scan(frame)` builds a quick red/green colour mask at 480 px, joins the double-ring cells into one component and checks the ring bounding box: inside the frame with a margin, centred, large enough, and not viewed at a steep angle. It returns a `Guide(ok, code, message)` with a short instruction (move left/right/up/down, closer, back, turn the camera) or green "Board in view. Ready to calibrate." It runs every fifth frame while no calibration is active.
- After calibration, `forCalibration(cal, width, height, cameraMoved, correlation)` projects the double ring plus a small margin through the calibration homography and requires it inside the frame, the calibration quality at least 0.55, and the camera not moved. Otherwise the ring is red with the reason ("Camera moved", "Move the camera ...", "Calibration confidence is low").

`ScanCoordinator.autoCalibrate()` does not apply its result. It creates a `CalibrationCandidate` (quality, notes, acceptable flag, detected outline polygon and 20 marker for the preview) and waits for `confirmAutoCalibration()`. A candidate below 0.55 quality has `acceptable = false` and cannot be confirmed: the user must adjust the camera or use manual correction. `confirmAutoCalibration()` also compares the live frame with the candidate fingerprint and refuses if the camera view changed. `manualCalibrate()` refuses marker sets that are crossed, have the centre outside the outer quad, or score below 0.25. The LAN API exposes the same flow.

## 4. Scanner pipeline

`ScannerSession.process(ScanFrame)` runs `DartDetector` on the frame and returns `ScanFrameResult` with events, active darts, pending candidates, warnings and camera state.

Per frame:

1. **Scale** to the processing width (default 640) with `ImageOps`.
2. **Camera shift check** (`CameraShiftDetector`): the calibration stores a 240 px wide grey fingerprint. `update()` takes the pixels whose gradient in the fingerprint is above 1.35 times the fingerprint's 90th percentile gradient, then returns the mean over those pixels of `min(1, gradient_current / p90_current)`. Score 1.0 means the same view. Threshold 0.92 with hysteresis +0.05. Below threshold: emit `CameraMoved`, stop detecting; when the view returns: emit `CameraRestored`.
3. **Background**: a running background model per pixel that learns slowly and adapts to lighting. Detection regions are expanded by a margin so cast shadows do not get learned. A lighting change resets or re-adapts the background without creating darts.
4. **Foreground components**: pixels that differ from the background enough, filtered for noise and soft shadows (a component that is only slightly darker and mostly uniform is a shadow, not a dart).
5. **Dart shape analysis**: a dart is a narrow elongated object with a tip and a flight. The tip direction comes from a vanishing-point test (lines through the component towards the camera vanishing point of the homography), with a width/radial fallback. Fragments of one dart are merged. A flight seen edge-on looks like a rod, so a rod partner gets part of its width as side tolerance when fragments are paired; this merges the steel tip/barrel piece with an angled flight. The tip is the end closer to the vanishing point of the board normal.
6. **Tip location**: the tip point along the dart axis, converted by the inverse homography to board millimetres, scored with `BoardModel.scoreAt`. The steel-tip extension follows the ray towards the vanishing point (skewed flight axes do not mislead it) and accepts both brighter and darker pixels than the board, so a steel tip on a red or black bed is found as well as on a cream bed. Limit 0.45 x component length (max 30 px at 640).
7. **Confidence**: combination of stability over frames, shape agreement, distance to segment boundary and background contrast. Confident darts (at least 0.70 and far from boundaries) are auto-accepted. Others become `PendingCandidate` entries and wait for the user.
8. **Temporal tracking**: a dart must be stable for `confirmFrames` (3) before it is reported and absent for `removeFrames` (6) before it is reported removed. The same dart is never counted twice.
9. **Hidden darts**: tracks remember their area when complete. If a track grows (something covers it) and later shrinks back below 72 % of its base area, or it was covered and returns to its base, the scanner reports the old dart removed and creates a new track marked `recovered = true`. Recovered darts are never auto-accepted. A single camera cannot see the hidden dart itself.
10. **Multi-camera fusion** (`MultiViewFusion` in `ScannerModels.kt`): takes observations from several views and clusters them on the board plane. Views that agree are fused (weighted mean, confidence from agreement). Views that disagree stay as separate candidates. The app does not yet connect two cameras; the core and tests cover the logic.

Events: `DartLanded(dart)`, `DartRemoved(dartId)`, `CameraMoved(correlation)`, `CameraRestored(correlation)`, `BackgroundReset(reason)`.

Every `DartObservation` has: id, tip and flight coordinates in image and normalised space, board millimetres, segment, score, boundary distance, confidence, autoAccepted, recovered, occluded, visible, calibration status, timestamp.

## 5. Game engine

Stateless replay: `GameEngine.newGame(config)` and `GameEngine.applyThrow(state, dart)` return a new state and a `ThrowOutcome`. Undo and correction delete or change the last throw in the database and replay all throws. Modes: `X01_501`, `X01_301`, `CRICKET`, `COUNT_UP`, `AROUND_THE_CLOCK`. `ThrowSource`: `SCANNER`, `MANUAL`, `CORRECTED`. `CheckoutCalculator.suggest(score, dartsLeft, doubleOut)` returns a route when one exists.

## 6. Android app (`:app`)

- `DartLensApp`: application object; holds the Room database, `AppSettings` (SharedPreferences), `ScanCoordinator`, `WebServer`, and state flows (`serverRunning`, `serverPort`, `scannerEnabled`, `errorMessage`). `AppSettings` stores admin PIN, guest permission, host name, port, processing width, auto-accept confidence (0.55-0.95), boundary guard (1-6 mm), camera move threshold (0.85-0.98), show guide, keep screen on and accent name; `scannerConfig()` builds the `ScanConfig`, and `ScanCoordinator.applyScannerSettings()` pushes it into the running session (a width change resets the background).
- `data/Db.kt`: Room database `dartlens.db` with entities `CalibrationEntity`, `GameEntity`, `ThrowEntity`, `DeviceEntity`, `EvaluationEntity` and DAOs. `CalibrationMapper` converts between entity and `CameraCalibration`.
- `scan/ScanCoordinator.kt`: the bridge. Owns `ScannerSession`, turns camera frames into state (`ScanUiState` with `DartView` lists, camera guide fields and a `CalibrationCandidate`), runs calibration (auto detect -> confirm/discard, manual), records game throws and evaluation entries, handles pending accept/reject/correct, replays games into `GameView`, encodes snapshot JPEGs (480 px wide) for the LAN UI.
- `service/ScannerService.kt`: foreground service of type camera. Binds CameraX `ImageAnalysis` (YUV 420, 960x540 target, keep only latest) to its own lifecycle, converts Y planes to `GrayImage` and YUV to `RgbImage`, applies the image rotation, calls `coordinator.processFrame`. Handles camera close/reconnect by rebinding after 1.5 s. Notification channel keeps the scan alive in the background.
- `server/WebServer.kt`: embedded Ktor CIO server on `0.0.0.0` (default port 8080). Serves the web assets from `assets/web`, a REST API, a QR PNG endpoint (ZXing) and WebSocket `/ws`. Tracks connected browser sessions and stores device records. Lists LAN IPv4 addresses (`LanAddress.candidates()`).
- `ui/MainActivity.kt`: Jetpack Compose UI (Material 3, dark theme) with the four tabs, live snapshot + overlay canvas, manual calibration by tapping the preview, segment picker dialogs, QR generation with ZXing. The accent colour is provided by `LocalAccent`/`schemeFor` (teal, blue, amber, violet). Scan has a gradient header, card borders and a pulsing red ring when the camera position is wrong. Settings holds Appearance, Scanner options, host, PIN, status, counters and About. Game shows player score cards. `LocalView.keepScreenOn` follows the Keep screen on setting.

### REST API

| Method | Path | Use |
| --- | --- | --- |
| GET | `/api/status` | Full state: host, urls, scan, game, devices |
| GET | `/api/snapshot.jpg` | Current frame as JPEG (480 px wide) |
| GET | `/api/qr.png?text=` | QR code PNG for a URL |
| POST | `/api/auth` | `{pin}` -> `{ok, token, role}` |
| POST | `/api/game/new` | `{mode, players, doubleOut, countUpRounds, atcIncludeBull}` |
| POST | `/api/game/throw` | `{label}` manual throw |
| POST | `/api/game/undo`, `/api/game/end` | Undo / end |
| POST | `/api/game/correct` | `{label}` correct last throw |
| GET | `/api/games`, `/api/games/{id}`, `/api/stats` | History, details, statistics |
| POST | `/api/pending/{id}/accept` | `{label?}` accept a low-confidence dart |
| POST | `/api/pending/{id}/reject` | Reject a candidate |
| POST | `/api/scan/reset` | Reset background (admin) |
| POST | `/api/calibrate/auto` | Detect the board on the last frame -> confirmation candidate (admin); not applied yet |
| POST | `/api/calibrate/confirm` | Confirm the detected board and make it the active calibration (admin) |
| POST | `/api/calibrate/discard` | Discard the detected board (admin) |
| POST | `/api/calibrate/manual` | `{points: [[x,y] x5], width, height, name}` normalised points (admin) |
| GET | `/api/calibrations` | Profiles |
| POST | `/api/calibrations/{id}/activate` | Activate a profile |
| DELETE | `/api/calibrations/{id}` | Delete a profile (admin) |
| GET | `/api/devices`, `/api/eval`, `/api/settings` | Devices, evaluation log, settings |
| POST | `/api/settings` | `{hostName?, guestPermission?, adminPin?, processingWidth?, acceptConfidence?, boundaryGuardMm?, cameraShiftThreshold?, showGuide?, accent?}` (admin). Scanner changes call `applyScannerSettings()`. |
| GET | `/api/benchmark` | `data/benchmark.json` |
| WS | `/ws` | Pushes `{type:"state", ...}` when the state changes; accepts `{cmd:"hello", name, token}` and commands `accept`, `reject`, `throw`, `newGame`, `undo`, `correct`, `endGame`, `autoCalibrate`, `confirmCalibration`, `discardCalibration`, `reset` |

Permissions: with no admin PIN everyone is host. With a PIN, scoring commands need guest permission `control` (or admin); settings, calibration, scan reset and profile delete need the admin token (`X-DartLens-Token` header, `token` query parameter or `token` field in WebSocket messages).

### Web UI

`app/src/main/assets/web/` contains `index.html`, `styles.css` and `app.js`. It is a single-page app with no frameworks, no build step and no external requests. It keeps one WebSocket, falls back to `/api/status` for the first paint, polls `/api/snapshot.jpg` for the live preview and calibration canvas, and redraws dart markers and the detected-board outline in a Canvas (overlay coordinates are normalised to the preview). The preview border and badge show the camera position guide (red = wrong, green = right; the red ring pulses, and the guide can be turned off in Settings), and state includes `guideOk`, `guideCode`, `guideMessage` and `calCandidate`. `state.host` carries `accent` and `showGuide`; `applyAccent()` sets `--accent`/`--accent-rgb` CSS variables (teal, blue, amber, violet). The Benchmark tab reads `data/benchmark.json` and renders cards, bars and tables without changing the numbers.

### Multi-camera readiness

`ScannerSession` is per camera; `ScanCoordinator` can hold one session per camera. `MultiViewFusion` combines observations in board millimetres. A second camera view mainly helps when a dart is hidden in the first view. The current UI exposes one camera and the benchmark measures fusion only in `:core`.

## 7. Evaluation records

Whenever a low-confidence dart is accepted, accepted with a correction, rejected, or the last throw is corrected, the coordinator writes an `EvaluationEntity` (detected label, corrected label, position, confidence, time, kind). The Statistics and Evaluation views show these records. They are the raw material for measuring scanner quality on a real board after deployment.

## 8. Threading

- Camera analyzer thread: frame conversion and `ScanCoordinator.processFrame` (single thread, sequential).
- Ktor worker threads: API handlers, snapshot reads from the last encoded JPEG.
- Coordinator state is published through `MutableStateFlow`; HTTP handlers call coordinator methods that use `runBlocking` only for short Room operations.
- Room I/O runs on Room's own executors; the web broadcast loop ticks every 250 ms only when clients are connected.
