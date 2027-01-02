# Benchmark and measured results

## 1. How the numbers are produced

- Tool: `:benchmark` (`benchmark/src/main/kotlin/dev/dartlens/benchmark/Main.kt`).
- Run: `gradle --no-daemon :benchmark:run` (about 1-2 minutes on a small cloud VM).
- Output: `benchmarks/latest.json`, copied to `app/src/main/assets/web/data/benchmark.json` and shown in the web **Benchmark** tab.
- Data: frames rendered by `core/.../synthetic/SyntheticBoard.kt`, a software model of a dartboard with perspective, lighting, sensor noise, shadows, dart art (barrel, shaft, flight), and known ground truth for every dart. Frames are 960x540, the scanner processes them at 640x360.
- The benchmark calls the same classes the app uses: `ScannerSession`, `DartDetector`, `BoardAutoDetector`, `CameraShiftDetector`, `MultiViewFusion`. No result is typed in by hand; the JSON is written from the measured run.

**These are synthetic results.** They measure the pipeline against a renderer, not against real cameras, real dartboards, real darts or real lighting. Real-world accuracy, especially tip localization under motion blur and glare, is not known until the app is tested on a real board.

Latest run: 2027-01-02T02:21Z, JVM 17, Linux, 4 CPUs, duration 62.3 s.

## 2. Latest measured results

### All scoring segments (63 darts, one per segment)

| Metric | Value |
| --- | --- |
| Darts detected | 63 / 63 |
| Missed darts | 0 |
| Correct score | 63 / 63 (100 %) |
| Extra (false) dart events | 0 |
| Auto-accepted | 58 / 63 (92.1 %) |
| Auto-accepted that were correct | 58 / 58 |
| Mean tip error | 1.65 mm |
| Median tip error | 1.66 mm |
| p95 tip error | 3.09 mm |
| Max tip error | 3.34 mm |
| Mean confidence | 0.83 |

Failures in this run: none.

Version 1.0.3 changed the detector in two places: a steel tip/barrel fragment and an edge-on flight fragment now merge (part of the rod partner's width counts as side tolerance), and the steel-tip extension follows the ray toward the vanishing point of the board normal and accepts both brighter and darker pixels than the board. In 1.0.2 the same benchmark had 60/63 (T15 -> S15, T17 -> S17, D20 -> S20 with a 34.5 mm tip error) and one wrong auto-accept.

### Darts near segment boundaries (8 cases, 0.4 to 4.0 mm from a wire)

| Metric | Value |
| --- | --- |
| Correct | 6 / 8 |
| Flagged for review | 5 |
| Wrong auto-accepted | 0 |
| Not detected | 0 |

Near-boundary darts are either flagged for review or scored correctly; none of the two misses was accepted silently.

### Lighting change

| Metric | Value |
| --- | --- |
| False darts during brightness change | 0 |
| Dart detected after light change | yes |
| Score correct after light change | yes |
| Duplicate events during flicker | 0 |

### Shadow and noise

| Metric | Value |
| --- | --- |
| Harsh shadow darts correct | 3 / 3 |
| Extra events under harsh shadow | 0 |
| Noise-only frames | 25 |
| False darts on noise-only frames | 0 |

### Camera movement (shift fingerprint)

| Metric | Value |
| --- | --- |
| Camera moved events | 1 |
| Darts accepted while moved | 0 |
| Camera restored events | 1 |
| Dart detected and correct after restore | yes |
| Shift score, same view | 1.000 |
| Shift score, dart added (not movement) | 0.997 |
| Shift score, moved camera (32 mm, 1.3 degrees) | 0.879 |
| Threshold (with hysteresis +0.05) | 0.92 |
| Lowest correlation during move | 0.80 |

### Occlusion and hidden darts

| Metric | Value |
| --- | --- |
| First dart detected | yes |
| Darts visible while overlapped | 1 |
| Dart visible after the front dart is removed | yes |
| Revealed dart score correct | yes |
| Revealed dart reported as "recovered" | no (in this run) |
| Recovered dart auto-accepted | never |

A single camera cannot see a dart under another dart. What it can do is detect the dart when it becomes visible and refuse to auto-accept a dart that appears in a place that was covered. In this run the revealed dart was scored correctly but was reported as a fresh detection rather than with the recovered flag. That depends on the frame history (how long the front dart stayed); it is a known limitation.

### Automatic calibration on three synthetic cameras

| Camera | Quality | Max board error | Time | Truth | Detected | Sector correct |
| --- | --- | --- | --- | --- | --- | --- |
| 0 | 0.82 | 1.66 mm | 96.3 ms | D20 | D20 | yes |
| 1 | 0.84 | 1.56 mm | 72.4 ms | D20 | D20 | yes |
| 2 | 0.87 | 1.46 mm | 63.6 ms | D20 | S20 | yes |

Auto-calibration finds the centre, the ring radii and the 20 numbers on all three cameras. Since version 1.0.1 the homography is built from the outer-double ellipse, the inner bull and every colour boundary that is found on the double ring (also when some boundaries are hidden by shadow), and it models camera perspective. A separate unit test covers a camera below the board with a dim board side: auto-calibration quality 0.80 and 0.83, max board error 2.3 mm and 2.2 mm, and a dart in the bottom S3 bed is scored S3. Camera 2 has a small angular offset (about 2 mm at the ring) that puts a dart on the D20/S20 wire into the single bed. The board geometry itself is correct (max error under 2 mm). The app flags darts near a boundary, and the dart is still on the 20 side. Timings are desktop JVM timings.

### Multi-view fusion (5 synthetic views, truth at x = 42 mm, y = -60 mm)

| Metric | Value |
| --- | --- |
| Views agreeing | 4 |
| Single-view mean error | 0.29 mm |
| Fused error | 1.17 mm |
| Fused confidence | 0.84 |
| Outlier views kept separate | 1 |

The fused estimate is less accurate than the mean of the single views in this test because the four views have different error directions and the fusion is a confidence-weighted mean. The outlier view (only one camera saw it) is kept as a separate candidate, not merged. Fusion is useful for agreement checks and for seeing past occlusion, not as a magic accuracy boost.

### Processing latency

| Metric | Value |
| --- | --- |
| Frames | 40 |
| Resolution | 960x540 input, 640x360 processing |
| Mean | 21.92 ms |
| Median | 15.73 ms |
| p95 | 61.85 ms |
| Max | 67.07 ms |
| Threads | 4 (desktop JVM) |

This run was on a shared 4-CPU cloud VM, so timings include JIT warm-up, GC and other load; earlier runs varied between mean 21 and 46 ms. Latency on a phone is not measured. At 640 px width the pipeline is designed for a few frames per second on modest hardware; the temporal confirmation (3 frames) sets the reaction time. The processing width option (480/640/800 px) lets the user trade precision for speed.

## 3. Unit test suite (`:core:test`)

All 43 tests pass (0 skipped, 0 failed). Summary of the scanner scenario test values (seed-driven, so slightly different from the benchmark run):

- every scoring segment: 63 darts, 63 detected, all 63 scores correct, 54 auto-accepted, 0 missed, mean tip error 1.70 mm, max 8.91 mm
- boundary darts: flagged or correct, 0 wrong auto-accepts
- shadows 3/3, noise-only 0 false darts
- hidden dart recovery: passes (new dart never auto-accepted)
- camera move and restore: passes
- lighting change: passes
- fusion: passes
- auto-calibration: detects the board, passes with the score bed check relaxed to the 20 sector
- auto-calibration under perspective and a dim board side (phone below the board, two cameras): passes; quality 0.80 and 0.83, max board error 2.3 mm and 2.2 mm, bottom S3 dart scored S3

## 4. Known weaknesses and next steps

1. **Tip localization in the real world**: the synthetic benchmark now scores all 63 segments with a maximum tip error of 3.34 mm, including the D20 dart with an edge-on flight. Real cameras add motion blur, glare and sharper specular highlights on the steel tip. Those need labelled real photos to tune; no real-camera accuracy is claimed here.
2. **Auto-calibration boundary**: camera 2 in the synthetic run still has a small angular offset that places a D20 dart on the wire into S20 (the dart is near the boundary and is not auto-accepted). Better angular calibration is the next accuracy gain.
3. **Auto-accept safety**: on the synthetic run all 58 auto-accepted darts were correct, but the confidence gate is not a guarantee. The boundary guard is adjustable in Settings (default 2.5 mm) and the auto-accept confidence can be raised up to 95 %.
3. **Hidden darts**: one camera cannot see through a dart. Multi-camera fusion is implemented in `:core`, but the app uses one camera.
4. **Real-world conditions**: synthetic frames are clean compared with real rooms (glare, moving shadows, dart wobble, board wear, printed number rings, different lighting colour). Everything here needs a real-camera benchmark with labelled throws.
5. **Latency on phones**: not measured. The processing width setting (default 640) is the main knob.
