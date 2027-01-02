# Benchmark and measured results

## 1. How the numbers are produced

The `:benchmark` module runs the real `:core` scanner, calibration, camera shift detector and fusion code on frames rendered by `SyntheticBoard` and writes `benchmarks/latest.json` (also copied to `app/src/main/assets/web/data/benchmark.json` for the in-app dashboard). Nothing in these numbers is typed by hand.

```
gradle --no-daemon :benchmark:run
```

Data kind: **synthetic**. Frames are 960x540 and are processed at 640x360. Ground truth positions, labels and segment boundaries come from the renderer and `BoardModel`. The numbers below come from the run after 3.0.0 (`generatedAt 2027-01-02T16:30:27Z`, run time 256 s on a shared 4-CPU VM; the run now includes automatic acquisition and tracking scenarios).

All accuracy numbers describe the software renderer. They do not describe real cameras, real boards, room light, glare or motion blur.

## 2. Latest measured results (after 3.0.0)

### All scoring segments (63 darts, one per segment)

| Metric | Value |
| --- | --- |
| Segments tested / detected / correct | 63 / 63 / 63 (100 %) |
| Missed darts | 0 |
| Extra (false) dart events | 0 |
| Mean tip error | 1.65 mm |
| Median tip error | 1.66 mm |
| p95 tip error | 3.09 mm |
| Maximum tip error | 3.34 mm |
| Auto-accepted | 58 of 63 (92.1 %) |
| Auto-accepted that were correct | 58 of 58 |

### Darts near segment boundaries (8 cases, 0.4 to 4.0 mm from a wire)

| Metric | Value |
| --- | --- |
| Correct | 6 of 8 |
| Flagged for review | 5 of 8 |
| Wrong auto-accepts | 0 |
| Not detected | 0 |

The two wrong scores were darts 1 to 2 mm from the S20/S1 wire and were flagged for review, not scored silently. At 2.0 mm the S20 dart was auto-accepted correctly.

### Scoring rings (26 darts across all ring types)

| Ring | Darts | Correct | Auto-accepted (correct) | Mean tip error |
| --- | --- | --- | --- | --- |
| Outer bull | 1 | 1 | 1 (1) | 1.02 mm |
| Inner bull | 1 | 1 | 0 (0) | 1.41 mm |
| Outer single | 6 | 6 | 6 (6) | 2.09 mm |
| Inner single | 6 | 6 | 6 (6) | 2.51 mm |
| Triple | 6 | 6 | 4 (4) | 1.62 mm |
| Double | 6 | 6 | 4 (4) | 1.50 mm |

Total: 26 of 26 correct, 21 auto-accepted and all 21 correct.

### Lighting change and flicker

| Metric | Value |
| --- | --- |
| False darts during lighting change | 0 |
| Duplicate events during flicker | 0 |
| Dart detected and scored correctly after the change | yes |

### Shadow and noise

| Metric | Value |
| --- | --- |
| Noise-only frames | 25 |
| False darts on noise-only frames | 0 |
| Harsh-shadow darts detected / correct | 3 / 3 |
| Extra events under harsh shadow | 0 |

### Camera movement (shift fingerprint)

| Metric | Value |
| --- | --- |
| Camera-moved events | 1 |
| Darts accepted while moved | 0 |
| Camera-restored events | 1 |
| Dart correct after restore | yes |
| Shift score: same view / with dart / moved camera | 1.000 / 0.997 / 0.879 (threshold 0.92) |

### Occlusion and hidden darts

| Metric | Value |
| --- | --- |
| First dart detected | yes |
| Revealed dart scored correctly | yes |
| Revealed dart reported as recovered | yes |
| Recovered dart auto-accepted | no |

### Automatic calibration on four synthetic cameras (camera 3 is off-centre)

| Camera | Quality | Max board error | Dart D20 detected as | Time |
| --- | --- | --- | --- | --- |
| 0 | 0.82 | 1.66 mm | D20 | 96 ms |
| 1 | 0.84 | 1.56 mm | D20 | 82 ms |
| 2 | 0.87 | 1.46 mm | S20 | 88 ms |
| 3 (off-centre) | 0.81 | 1.58 mm | D20 | 73 ms |

On camera 2 the board geometry is accurate to 1.46 mm but the angular error at the ring moves a D20 dart about 2 mm sideways across the wire, so it is scored S20. Darts at boundaries such as this are flagged for review. Camera 3 aims left of the board, so the board sits right of centre (ring centre x = 0.633); detection and scoring work without centring.

### Automatic acquisition (no centring, no button press)

Two clean frames per camera are offered to `AutoBoardAcquisition`; the second arrives 1.2 s after the first.

| Camera | Quality | Centre x | Centre y | Applied on first frame | Applied after 2 frames | Streak |
| --- | --- | --- | --- | --- | --- | --- |
| 0 | 0.82 | 0.499 | 0.498 | no | yes | 2 |
| 1 | 0.85 | 0.499 | 0.498 | no | yes | 2 |
| 2 | 0.87 | 0.499 | 0.498 | no | yes | 2 |
| 3 (off-centre) | 0.81 | 0.633 | 0.525 | no | yes | 2 |

Applied on 4 of 4 cameras; first-frame applies 0. The unit tests also check that a weak detection (0.60), a jumped board position, a missing board and a 10 s gap do not apply.

### Multi-view fusion (5 views, truth at x = 42 mm, y = -60 mm)

| Metric | Value |
| --- | --- |
| Views agreeing | 4 of 5 |
| Single-view mean error | 0.29 mm |
| Fused error | 1.17 mm |
| Outlier views kept separate | 1 |

Fusion is slightly less accurate than the mean single view in this test.

### Dart removal (3 darts, middle dart pulled out, then the rest)

| Metric | Value |
| --- | --- |
| Darts thrown / landed / active | 3 / 3 / 3 |
| Removal events for the pulled dart | 1 |
| Correct dart removed | yes |
| Active after one removal | 2 |
| Extra landings when a dart was pulled | 0 |
| Remaining scores correct | yes |
| All three removed, active after all removed | yes, 0 |

The three darts are placed at segment centres (D20, S5, D13) so this check measures removal and not boundary rounding.

### Multiple and overlapping darts (4 darts: D20, S20 and MISS overlap, S11 is separate)

| Truth | Detected | Tip error | Confidence |
| --- | --- | --- | --- |
| D20 | D20 | 1.99 mm | 0.57 |
| S20 | S20 | 1.25 mm | 0.65 |
| MISS (off the board) | MISS | 1.19 mm | 0.70 |
| S11 | S11 | 2.47 mm | 0.92 |

Events 4, active darts 4, correct 4, duplicates 0. The three overlapping darts are marked occluded and carry lower confidence, so a doubtful cluster can be corrected by hand.

### Tracking robustness (nested `multipleDarts.tracking`)

| Check | Result |
| --- | --- |
| Resting dart jitter over 22 held frames (std X / std Y) | 0.023 / 0.027 mm |
| Dart lost for 2 frames, then back: same track, new landings, removals | yes, 0, 0 |
| Two close darts 18.0 mm apart (S20 and S1): landing events / active at end | 2 / 2 |
| Three overlapping darts (D20, S20, MISS): landing events / active | 3 / 3 |
| Pull middle dart out of the cluster: right dart removed, active after, extra landings | yes, 2, 0 |

The pull-out check is new: before this change the middle dart stayed on the board (3 active) when it was pulled out of the cluster.

### Lens distortion (Brown k1/k2 model)

| Metric | Value |
| --- | --- |
| Board coordinate error with distortion terms | 0.00 mm |
| Board coordinate error without distortion terms | 1.98 mm |
| Darts scored correctly with / without terms | 4 / 4 and 4 / 4 |

Distortion correction matters for coordinate accuracy; in this mild synthetic case it does not change the four scores. Distortion is manual only: there is no automatic estimation.

### Processing latency

| Metric | Value |
| --- | --- |
| Frames | 40 (1 to 3 darts, changing every frame) |
| Resolution | 960x540 input, 640x360 processing |
| Mean / median / p95 / max | 153.93 / 148.13 / 189.63 / 197.24 ms |
| CPUs visible | 4 |

**Caveat.** This machine is shared and its load varies between runs: earlier 3.0 runs of the same latency check measured 15.16 ms, 98.29 ms and now 153.93 ms mean, and the full benchmark took 81 s, 142 s and 256 s. The current numbers cannot be compared reliably across runs, so no speedup or slowdown is claimed. The per-frame code path in this sequence is unchanged by the tracking edit (the new split pull-out branch is only reached for a merged silhouette without a tip for a track).

## 3. Unit test suite (`:core:test`)

87 tests, 0 failures, 0 skipped (13 test classes):

- `GameEngineTest`: game rules, double out, bust, cricket, count up, around the clock, undo.
- `GameModesV3Test`: 701, 1001, custom start, double-in, master-out, legs and sets, Bob's 27, practice drills, checkout practice, undo/redo, resume.
- `StatsEngineTest`: averages, first-nine, checkout %, counts, double accuracy, filters, comparison, practice progress.
- `BoardModelTest`: board dimensions, segments, labels, score at point, segment centres.
- `HomographyAndCalibrationTest`: homography, quality report, camera shift detector, distortion model.
- `DistortionAndSelfTest`: Brown distortion round trip, scanner self-test result.
- `MultiDartClusterTest`: three overlapping darts that share one silhouette are all reported (D20, S20, MISS), plus a separate dart; normal dart after a cluster is not merged.
- `ScannerSyntheticTest`: all 63 segments, boundaries, shadows, noise only, lighting change, camera moved and restored, hidden dart recovery, fusion, automatic calibration, multiple darts.
- `BoardFramingTest`: camera guide ring auto-fit (fitted radii, ring encloses the double ring), off-centre board accepted as `board_ok`, too far / cut-off / out-of-frame stay red, calibrated guide fit, weak and moved calibration.
- `AutoBoardAcquisitionTest`: off-centre and angled cameras found and applied after two consistent detections without input, first frame never applies, end-to-end off-centre dart score with the auto-acquired calibration, weak quality / jumped board / long gap / missing board do not apply.
- `TrackingRobustnessTest`: resting dart jitter and short loss (same track, no new landing, no removal), close darts S20/S1 (18 mm apart) both tracked, pull-out from the middle of a three-dart cluster removes only that dart and keeps the other two scored.
- `FeatureV31Test`: Shanghai rules (round scoring, instant Shanghai win, 20-round winner), checkout routes for all finish rules and scores, favourite double first, checkout table (162 possible 3-dart finishes, bogeys absent), caller phrases, doubles by target, DartBot validation, automatic visit, replay determinism and its measured synthetic averages.
- `FeatureV32Test`: shortest won leg in darts, dart counts by segment per player (including a live unfinished visit and the sum equals darts thrown), finished-match X01 summary numbers (average, checkout, 180s, highest checkout) and a fresh state from the same config for rematch.

Web tests: `node scripts/web-test.mjs` runs 17 tests of the shared web scoring/caller/hit-map/formatting logic in `web-core.js`; all pass. The scanner benchmark and its numbers are unchanged in 3.2.0 (no scanner code changed); the features added in 3.1.0 and 3.2.0 are game and UI features tested by the JVM and Node tests.

## 4. Known weaknesses and next steps

- **No real camera data.** All numbers are synthetic. Real accuracy under glare, motion blur, reflections on the steel tip and uneven light is unknown until tested on a phone.
- **Very close darts.** A pair with tips 18 mm apart (S20/S1) is tested and both are tracked. Two darts whose tips are closer than that, or lie almost exactly on top of each other, can still form one silhouette with only one usable tip; one of the two then needs manual entry.
- **Auto-detect and auto-fit are synthetic-tested only.** The two-frame apply rule, off-centre acceptance and fitted ring are covered by synthetic tests and the benchmark; behaviour on real camera noise, motion blur and lighting is unknown until tested on a phone.
- **Auto-calibration angular error** of about 2 mm on camera 2 can flip a dart on the S20/S1 wire. Boundary darts are flagged.
- **Latency measurement** on the shared build machine is load sensitive (see caveat above).
- **UI never viewed.** Compose screens and the web UI were not rendered on a device or in a browser here. Web logic is covered by Node tests and the Android app compiles, but layout, touch behaviour and real-time WebSocket behaviour on a phone are unverified.
