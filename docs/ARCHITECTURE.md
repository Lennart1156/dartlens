# Architecture

Version 3.2.0.

## 1. Modules

- `:core` - pure Kotlin JVM library, no Android dependency: board geometry and score lookup, homography and Brown lens distortion, calibration detection and quality report, camera shift detector, scanner pipeline (`DartDetector`, `ScannerSession`), game engine for all modes and practice drills, statistics engine, multi-view fusion, synthetic board renderer for tests and benchmark.
- `:app` - Android app: Compose UI 3.0, CameraX capture, foreground camera service, Room database, embedded Ktor server (REST + WebSocket) and the offline web app in `app/src/main/assets/web/`.
- `:benchmark` - JVM tool that runs the real `:core` pipeline on labelled synthetic frames and writes `benchmarks/latest.json` plus the copy shipped in the APK.

## 2. Board model and scoring

`BoardModel` holds the standard dartboard dimensions in millimetres: inner bull 6.35, outer bull 15.9, triple ring 99 to 107, double ring 162 to 170, 20 sectors of 18 degrees with 20 at the top. `scoreAt(x, y)` returns segment, multiplier, label (for example `T20`, `D16`, `BULL`, `MISS`), score and the distance to the nearest ring or sector boundary. `segmentCenter` gives a point well inside a ring and sector. The physical tip position determines the score; shaft and flight are only used to find the tip.

## 3. Calibration and distortion

- Automatic calibration detects the outer double ellipse, inner bull and colour boundaries on the double ring, fits a perspective homography and reports a quality score, orientation and notes. A low-confidence fit is not applied.
- Automatic acquisition (`AutoBoardAcquisition` in `:core`): `offer(result, timestampMs)` returns an `Outcome(apply, quality, streak, centerX, centerY)`. One detection never applies; two consecutive usable detections (quality at least 0.55 for a candidate, 0.65 for automatic apply) with centres within 0.04 and at most 4000 ms apart apply the board. A different position, a missing board, a weak result or a long gap breaks the run. `ScanCoordinator` calls `BoardAutoDetector.detect` on an IO thread about every 900 ms while no calibration exists, and again while the camera stays moved for at least 1200 ms; an applied profile is stored as `Auto board` (`autoDetected = true`) and reused within the session. A pending manual Auto-calibrate candidate or a distortion edit on it blocks the automatic override.
- Guide ring auto-fit (`BoardFraming`): `Guide(ok, code, message, centerX, centerY, radiusX, radiusY, fitted)`. In calibration mode the ring is fitted from the detected coloured double ring (bounding box of the projected double ring, margin 1.10), so an off-centre board is accepted as `board_ok` and the ring follows the board. In calibrated mode the ring comes from the calibrated homography; only out-of-frame keeps a move instruction, and too far / cut-off / moved / weak stay red with `fitted = false` where no valid fit exists.
- Manual calibration uses five tapped points (bull, D20, D6, D3, D11).
- Brown radial distortion (k1, k2) is applied in the board mapping in both directions. Distortion is manual: `k1Estimated = 0` and the app never claims automatic estimation.
- `CameraShiftDetector` compares a fingerprint of the calibrated view with the live frame. When the camera moves, scoring pauses, a warning is shown and the user must restore or recalibrate.
- Several calibration profiles are stored in Room with name, quality, matrix and distortion terms.

## 4. Scanner pipeline (`DartDetector`)

1. Preprocess the frame (scale to 480/640/800 px processing width), compute a lighting-normalised gray image, adaptive background model with slow blend outside dart boxes, foreground mask from difference to background with contrast normalisation, noise reduction and adaptive thresholding.
2. Connected components with shape statistics; small fragments of the same dart (edge-on flight, separated steel tip) are merged.
3. Track existing darts by the fraction of their own pixels still in the foreground, then by component ownership. When a track's pixels are no longer dominant, `findAlternateOwner` checks other foreground components for a compatible dart near the predicted tip, so blur, flicker or shadow changes do not drop the track. Removal is confirmed after several missing frames; a dart whose tip spot is still covered is treated as hidden instead.
4. Tip smoothing and prediction: a new dart settles with weight 0.60 for its first two updates, then the per-frame weight drops to 0.18 to 0.28 depending on the tip margin (lower when the tip is noisy). A jump cap of 5 px (at 640 px width) and a velocity clamp of 2.5 px limit outliers; the smoothed velocity predicts the tip for the next frame and for matching split tips.
5. Overlapping darts: when a silhouette grows or is shared by several tracks, or a merged cluster must be separated, `findRadialTips` finds tip candidates on the V-facing silhouette boundary along radial lines from the vanishing point (the calibration's board centre image), applies finger, centring, width and steel-tip extension checks, and removes tips that lie in the barrel corridor of another tip. Each dart then stores only its own tip/barrel corridor pixels, so one dart can be pulled out of a cluster while the others stay tracked. In a split silhouette each track takes the nearest unused tip within 14 px (at 640 px width) of its predicted tip; a track with no tip of its own is marked hidden while there is foreground at its old tip, and counts missing frames when the tip disc is empty (below 8 % foreground), so removing a dart from the middle of a cluster removes only that dart. A dart hidden inside the cluster keeps its track.
6. New darts are candidates over consecutive frames (temporal confirmation, drift limit). Stability filters reject shadows, flicker, noise, moving hands and reflections. A dart is accepted only when confirmed and its tip is stable. A split tip is rejected as a duplicate when it lies in the barrel corridor of an existing dart or when its bounding box overlaps an existing track by more than 55 %.
7. Confidence: `ConfidenceBreakdown` combines shape, contrast, tip, persistence, score-margin (distance to boundary), calibration quality and occlusion into detection, tip, calibration and score confidences and a final score confidence. Below threshold, or with weak/moved calibration or a boundary dart, the dart goes to review.
8. Camera motion pauses processing; a hidden dart is reported as recovered when the front dart is removed and is never auto-accepted.
9. Brown distortion correction and the homography map the tip to board millimetres before scoring.

Adaptive processing chooses the processing stride from measured frame time within limits and reports the choice; it never silently reduces accuracy settings. Debug logging is off by default.

## 5. Game engine and statistics

- `GameMode`: `X01_501`, `X01_301`, `X01_701`, `X01_1001`, `X01_CUSTOM`, `CRICKET`, `COUNT_UP`, `AROUND_THE_CLOCK`, `PRACTICE`, `CHECKOUT_PRACTICE`, `BOBS_27`, `SHANGHAI`.
- `GameConfig`: mode, player names (1 to 4), double-in, double-out, master-out, legs and sets to win, custom start score, Count Up rounds, Around the Clock bull, practice drill, target, rounds and seed, Bob's 27 bull, and the bot opponent (`botPlayer`, `botAverage`; X01 only, bot must be the last player).
- `PracticeDrill`: `AROUND_THE_CLOCK`, `DOUBLES`, `TRIPLES`, `BULLSEYE`, `RANDOM_TARGET`.
- Shanghai rounds: 1 to 20, three darts at the round number. Singles, doubles and triples score; a single, double and triple of that number in one visit wins at once; after round 20 the highest total wins.
- `BotPlayer` (X01): deterministic darts derived from the bot seed and dart count, so replay, undo and redo rebuild the same bot turns. The bot follows real checkout routes when a finish exists, aims at triple 20 otherwise, and its accuracy is set by the chosen 3-dart average (40 to 100). The scoring model aims slightly above the label (x1.19) to offset busts and missed doubles; calibrated synthetic run (9 legs): level 50 averages about 57.8, level 100 about 103.3, so the levels are approximate (see `FeatureV31Test`).
- `DartCaller` turns a completed turn into referee words (score, 180, no score, bust, checkout, game shot for leg, set and match). The Android app speaks it with `VoiceCaller` (text-to-speech); the web app uses `speechSynthesis` with the same phrase rules in `web-core.js`.
- Engine events cover throws, busts, visits, legs, sets, match win, undo/redo stacks, correction of the last throw, checkout routes and resume from stored throws.
- `CheckoutCalculator`: `suggest` (best single route, unchanged), `suggestRoutes` (up to three routes honouring the finish rule, with the favourite double tried first) and `table` (best route for every score 2 to 170, cached per rule and favourite).
- `StatsEngine` works only on recorded matches and throws: three-dart average, first-nine average, checkout percentage and highest checkout, 180 / 140+ / 100+ counts, double accuracy, doubles by target (`DoubleTargetStat`, used for best and worst doubles), segment hit counts (`SegmentHit`, used for the hit map), shortest won leg (`bestLegDarts`), scoring distribution, win rate, performance history, player comparison and practice progress, all with filters for date range, mode, player and match.
- `MatchStats.compute(state)` gives per-player numbers for a single game (average, checkout ratio, highest checkout, 180s, doubles and so on) and `MatchStats.bestLegDarts(state)` gives the fewest darts in a won X01 leg per player. The match summary uses both.

## 6. Android app (`:app`)

- Compose UI in `ui/`: `UiKit.kt` (palette, six accents, light/dark theme, cards, chips, segment picker, camera preview with overlay, QR helper), `MainActivity.kt` (root, bottom navigation Home / Scan / Game / Stats / Settings, routes for History, Diagnostics, Network, permission handling, density scaling), `DashboardTab.kt` (ten reorderable widgets), `ScanTab.kt` (calibration, distortion sliders, candidates, review, profiles), `GameTab.kt` (new game, scoreboard, keypad, checkout, undo/redo/correct/end), `StatsTab.kt` (filters, comparison, charts, history), `DiagnosticsTab.kt` (metrics, graph, self-test, log export, network screen), `SettingsTab.kt` (appearance, scanner, network, privacy, backup/restore, tools).
- Dashboard widget order and hidden state are saved in SharedPreferences. Other settings live in DataStore/SharedPreferences and Room.
- `VoiceCaller` speaks caller phrases with the Android text-to-speech engine when the `voiceCaller` setting is on; `ScanCoordinator` calls it for every turn that finishes after a throw. `ScanCoordinator.rematch()` closes an unfinished current game and starts a new one with the same `GameConfig`. GameTab shows up to three checkout routes using `favouriteDouble`, an expandable checkout table, the finished-match summary with **Rematch**, and QuickStart can add a DartBot player to X01; StatsTab shows best and worst doubles, the shortest leg and the hit map.
- `ScanCoordinator` connects CameraX frames, `ScannerSession`, the game session, persistence and the web server. It also runs automatic board detection: a background detection every ~900 ms while uncalibrated, automatic apply after two consistent detections (`autoDetect` setting, default on), and re-acquisition while the camera stays moved for 1.2 s. Its state carries `guideRadiusX`, `guideRadiusY`, `guideFitted`, `autoDetect` and `autoDetecting`, which the Compose preview, the web live overlay and the scan JSON use. `autoDetect` is part of settings, backup/restore and `GET/PUT /api/settings`.
- `WebServer.kt` serves the web assets, REST API and a WebSocket at `/ws` for real-time sync. Network screen uses public wrappers `hostKick(id)` and `hostSetPermission(id, permission)`.
- Sound effects (dart detected, score confirmed, bust, checkout, leg won, match won) and animations can be switched off in Settings.

## 7. REST and WebSocket API

- Static: `/` (web app), `/api/status`, `/api/snapshot.jpg`, `/api/benchmark`, `/api/qr.png`, `/ws`.
- Auth: `POST /api/auth` (guest name or admin PIN, returns token and role).
- Game: `POST /api/game/new`, `/game/throw`, `/game/undo`, `/game/redo`, `/game/correct`, `/game/end`, `/game/resume`; `GET /api/games`, `/games/{id}`, `/stats`, `/checkout`. `POST /api/game/new` accepts `botAverage` (20 to 130) for X01 to add a DartBot as the last player. `POST /api/game/rematch` (WebSocket command `rematch`) starts a new game with the current game configuration. Game JSON adds `checkoutRoutes`, `checkoutTable` (X01), `lastTurn` (for the web voice caller), `matchSummary` (finished X01: per-player average, checkout ratio, highest checkout, 180s, doubles, legs and `bestLegDarts`) and `botPlayer` / `botAverage` in the config. Career stats add `doubleTargets` (`target`, `label`, `attempts`, `hits`, `percent`), `bestLegDarts` and `segments` (`label`, `hits`).
- Scanning: `POST /api/scan/reset`, `/pending/{id}/accept`, `/pending/{id}/reject`.
- Calibration: `POST /api/calibrate/auto`, `/confirm`, `/discard`, `/manual`, `/distortion`; `GET /api/calibrations`; `POST /api/calibrations/{id}/activate`; `DELETE /api/calibrations/{id}`.
- Devices and host: `GET /api/devices`, `/lobby`; `POST /api/devices/{id}/kick`, `/devices/{id}/permission`.
- Diagnostics and data: `GET /api/diagnostics`, `/diagnostics/logs`, `/backup`; `POST /api/diagnostics/selftest`, `/restore`; `GET` and `PUT /api/settings`.
- Every dart in the snapshot carries image coordinates, board millimetres, segment, score, detection/tip/calibration/score confidences, autoAccepted, recovered, occluded, visible and boundary distance.
- Settings (`GET/PUT /api/settings`, `/api/snapshot` host and backup) include `voiceCaller` (default false) and `favouriteDouble` (0 = none, 1..20 = Dn, 25 = bull).

## 8. Web app

`app/src/main/assets/web/` has no build step and no external resources: `index.html`, `styles.css`, `app.js` and `web-core.js` (scoring, formatting, caller lines, doubles leaders and board drawing helpers shared with `scripts/web-test.mjs`). Tabs: Live, Game/Scoreboard, History, Stats, Calibration, Devices, Diagnostics, Benchmark, Settings. The Game tab shows three checkout routes, an expandable checkout table for X01, a bot option in the new game form, Shanghai, and for finished X01 games the match summary with a **Rematch** button; Stats shows best and worst doubles per player, shortest leg and the hit map (`C.segmentMatrix`); Settings has the voice caller toggle and favourite double; the web voice caller speaks new turns with the browser speech synthesizer when the host enables it. The client uses REST for actions and `/ws` for live updates with automatic reconnect and a connection quality indicator. The same dark charcoal and accent design as the phone app, with theme and accent synced from the host settings.

## 9. Data and backup

Room stores calibrations, games, throws, devices and evaluation records. Database version 3 adds `botPlayer` and `botAverage` to games (migration 2 to 3, existing rows get no bot). Version 3.2.0 needs no database change; the new statistics are computed from recorded throws on read. A backup is a JSON document with a version, settings and all tables; restore validates the document before replacing data. `POST /api/backup` returns it and `POST /api/restore` applies it; the Settings screen can also export to a file and restore from a file or pasted JSON.

## 10. Threading and performance

Camera frames are processed on a single background worker per session; the web server runs on Ktor's own threads; UI state is updated on the main thread. Processing is adaptive to frame time and device capability. The benchmark and tests run the same core code on the JVM.

## 11. Design decisions and limits

- Pure Kotlin geometric vision: no ML model, no OpenCV, no cloud.
- Manual Brown distortion only; no automatic estimation.
- Overlapping darts are handled by the radial tip splitter with corridor pixel ownership; very close tip pairs can still merge and need manual correction.
- Multi-camera fusion exists in `:core` but the app uses one camera.
- Not verified on a real device: see `docs/BENCHMARK.md` and the README limits.
