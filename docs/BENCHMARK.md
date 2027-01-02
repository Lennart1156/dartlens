# Benchmark and measured results

## 1. How the numbers are produced

The `:benchmark` module runs the real `:core` scanner, calibration, camera shift detector and fusion code on frames rendered by `SyntheticBoard` and writes `benchmarks/latest.json` (also copied to `app/src/main/assets/web/data/benchmark.json` for the in-app dashboard). Nothing in these numbers is typed by hand.

```
gradle --no-daemon :benchmark:run
```

Data kind: **synthetic**. Frames are 960x540 and are processed at 640x360. Ground truth positions, labels and segment boundaries come from the renderer and `BoardModel`. The numbers below come from the 3.0.0 run (`generatedAt 2027-01-02T06:14:34Z`, run time 142 s on a shared 4-CPU VM).

All accuracy numbers describe the software renderer. They do not describe real cameras, real boards, room light, glare or motion blur.

## 2. Latest measured results (3.0.0)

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

### Automatic calibration on three synthetic cameras

| Camera | Quality | Max board error | Dart D20 detected as | Time |
| --- | --- | --- | --- | --- |
| 0 | 0.82 | 1.66 mm | D20 | 60 ms |
| 1 | 0.84 | 1.56 mm | D20 | 51 ms |
| 2 | 0.87 | 1.46 mm | S20 | 51 ms |

On camera 2 the board geometry is accurate to 1.46 mm but the angular error at the ring moves a D20 dart about 2 mm sideways across the wire, so it is scored S20. Darts at boundaries such as this are flagged for review.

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
| S20 | S20 | 1.23 mm | 0.70 |
| MISS (off the board) | MISS | 1.19 mm | 0.70 |
| S11 | S11 | 2.47 mm | 0.92 |

Events 4, active darts 4, correct 4, duplicates 0. The three overlapping darts are marked occluded and carry lower confidence, so a doubtful cluster can be corrected by hand.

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
| Mean / median / p95 / max | 98.29 / 95.96 / 126.76 / 132.80 ms |
| CPUs visible | 4 |

**Caveat.** This machine is shared and was under load during the final run: the same benchmark took 81 s earlier and 142 s now, and instrumentation on this sequence showed the new multi-dart splitter is never called on these frames, so the per-frame code path is the same. An earlier 3.0 run of the same latency check on a quiet machine measured 15.16 ms mean; the 1.0.3 baseline measured 21.92 ms mean on a quiet machine earlier the same day. The honest statement is: on a quiet machine 3.0 measured lower than 1.0.3, but the current numbers cannot be compared reliably across runs, so no speedup is claimed.

## 3. Unit test suite (`:core:test`)

65 tests, 0 failures, 0 skipped (9 test classes):

- `GameEngineTest`: game rules, double out, bust, cricket, count up, around the clock, undo.
- `GameModesV3Test`: 701, 1001, custom start, double-in, master-out, legs and sets, Bob's 27, practice drills, checkout practice, undo/redo, resume.
- `StatsEngineTest`: averages, first-nine, checkout %, counts, double accuracy, filters, comparison, practice progress.
- `BoardModelTest`: board dimensions, segments, labels, score at point, segment centres.
- `HomographyAndCalibrationTest`: homography, quality report, camera shift detector, distortion model.
- `DistortionAndSelfTest`: Brown distortion round trip, scanner self-test result.
- `MultiDartClusterTest`: three overlapping darts that share one silhouette are all reported (D20, S20, MISS), plus a separate dart; normal dart after a cluster is not merged.
- `ScannerSyntheticTest`: all 63 segments, boundaries, shadows, noise only, lighting change, camera moved and restored, hidden dart recovery, fusion, automatic calibration, multiple darts.
- `BoardFramingTest`: camera position guide and framing ring.

Web tests: `node scripts/web-test.mjs` runs 15 tests of the shared web scoring/formatting logic in `web-core.js`; all pass.

## 4. Known weaknesses and next steps

- **No real camera data.** All numbers are synthetic. Real accuracy under glare, motion blur, reflections on the steel tip and uneven light is unknown until tested on a phone.
- **Inner-single pairs.** Two darts whose tips are only about 19 mm apart (inner singles of neighbouring sectors) can form one silhouette that is reported as a single dart; one of the two then needs manual entry. The three-dart cluster used in tests has tips about 17 to 20 mm apart in outer rings and is split correctly.
- **Auto-calibration angular error** of about 2 mm on camera 2 can flip a dart on the S20/S1 wire. Boundary darts are flagged.
- **Latency measurement** on the shared build machine is load sensitive (see caveat above).
- **UI never viewed.** Compose screens and the web UI were not rendered on a device or in a browser here. Web logic is covered by Node tests and the Android app compiles, but layout, touch behaviour and real-time WebSocket behaviour on a phone are unverified.
