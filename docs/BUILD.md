# Build instructions

## 1. Toolchain

DartLens needs JDK 17, Gradle 8.11.1 and the Android SDK (platform 35, build-tools 35.0.0). In this workspace they live in the user home, not in the system:

- `$HOME/tools/jdk` - Temurin 17
- `$HOME/tools/gradle-8.11.1` - Gradle
- `$HOME/tools/android-sdk` - Android SDK, with `platforms;android-35` and `build-tools;35.0.0`

`scripts-download-toolchain.sh` downloads these three items into `$HOME/tools`. It does not install system packages. Then create `local.properties` in the project root:

```
sdk.dir=/absolute/path/to/tools/android-sdk
```

On a normal machine with Android Studio you can use the JDK and SDK that come with Android Studio instead.

## 2. Environment for every command

```
export JAVA_HOME=$HOME/tools/jdk
export PATH=$JAVA_HOME/bin:$HOME/tools/gradle-8.11.1/bin:$PATH
```

Versions are pinned in the Gradle build files: AGP 8.7.3, Kotlin 2.1.0, Compose BOM 2024.12.01, CameraX 1.4.1, Room 2.6.1, Ktor 2.3.13, ZXing 3.5.3, kotlinx-serialization-json 1.7.3. `compileSdk = 35`, `targetSdk = 34`, `minSdk = 26`. App version: `versionCode = 7`, `versionName = "3.2.0"`.

## 3. Memory settings for small machines

The default Gradle and Kotlin daemons together can be killed for out-of-memory on small machines. These flags work:

```
gradle --no-daemon --max-workers=1 \
  -Dorg.gradle.jvmargs="-Xmx1900m -XX:MaxMetaspaceSize=640m -Dfile.encoding=UTF-8" \
  -Pkotlin.compiler.execution.strategy=in-process <task>
```

For the release package the dex merge step is heavier. If the daemon stops during `assembleRelease`, compile first with the line above, then assemble with a smaller heap:

```
gradle --no-daemon --max-workers=1 \
  -Dorg.gradle.jvmargs="-Xmx1200m -XX:MaxMetaspaceSize=512m -Dfile.encoding=UTF-8" \
  -Pkotlin.compiler.execution.strategy=in-process :app:assembleRelease
```

Build times in this workspace (shared 4-CPU VM): `:core:test` about 2.5 to 3.5 minutes, `:benchmark:run` about 1.5 to 3 minutes, `:app:assembleRelease` about 2.5 to 4 minutes.

## 4. Tests

```
gradle --no-daemon :core:test
node scripts/web-test.mjs
```

`:core` contains 87 tests in 13 classes, all on the JVM without an Android device:

- `GameEngineTest`, `GameModesV3Test`, `StatsEngineTest`: rules for every game mode, practice drills, statistics, undo/redo, resume.
- `BoardModelTest`, `HomographyAndCalibrationTest`, `DistortionAndSelfTest`, `BoardFramingTest`: board geometry, calibration quality, camera shift, Brown distortion, scanner self-test, framing guide.
- `ScannerSyntheticTest`, `MultiDartClusterTest`: full scanner pipeline on frames from `SyntheticBoard`, including overlapping darts, removal, shadows, lighting, camera move, occlusion and automatic calibration.
- `AutoBoardAcquisitionTest`, `TrackingRobustnessTest`: automatic two-frame board acquisition, re-acquisition after a camera move, resting jitter, short loss, close darts and cluster pull-out.
- `FeatureV31Test`: Shanghai rules, smart checkout routes and table, favourite double, caller phrases, doubles by target and the DartBot opponent (validation, auto-play, determinism, averages).
- `FeatureV32Test`: shortest won leg (`MatchStats.bestLegDarts`), segment hit counts per player including a live unfinished visit, and the finished-match X01 summary with a fresh rematch state.

`node scripts/web-test.mjs` runs 17 tests of the web scoring, caller, hit map and formatting helpers (`web-core.js`) with the built-in Node test runner. It needs Node 18 or newer and no packages.

## 5. Benchmark

```
gradle --no-daemon :benchmark:run
```

The tool runs the real scanner, auto-calibration, shift detector and fusion code on synthetic frames and writes:

- `benchmarks/latest.json`
- `app/src/main/assets/web/data/benchmark.json` (copied into the APK for the Benchmark dashboard)

Rebuild the APK after a benchmark run so the web dashboard shows the new numbers. Latency numbers are load sensitive on a shared machine; see `docs/BENCHMARK.md`.

## 6. Signing and release APK

`app/build.gradle.kts` signs release builds with `app/dartlens-release.jks` when that file exists:

- alias: `dartlens`
- store and key password: environment variables `DARTLENS_KEYSTORE_PASSWORD` and `DARTLENS_KEY_PASSWORD`, default `dartlens-local-release`

The keystore in this repository was generated for local installs only. **Before you publish widely, make your own keystore with your own passwords.** Never reuse the default password for a public release. Keep the keystore and passwords out of version control.

Build and verify:

```
gradle --no-daemon :app:assembleRelease
cp app/build/outputs/apk/release/app-release.apk dist/DartLens-3.2.0.apk
export PATH=$JAVA_HOME/bin:$ANDROID_SDK/build-tools/35.0.0:$PATH
apksigner verify --verbose --print-certs dist/DartLens-3.2.0.apk
aapt2 dump badging dist/DartLens-3.2.0.apk | head -3
sha256sum dist/DartLens-3.2.0.apk
```

The APK uses APK Signature Scheme v2. `minSdk 26` does not need v1.

## 7. Debug build and install

```
gradle --no-daemon :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Or install the release file directly:

```
adb install -r dist/DartLens-3.2.0.apk
```

## 8. Web UI and site

The Android web app is plain files in `app/src/main/assets/web/` (`index.html`, `styles.css`, `app.js`, `web-core.js`, `data/benchmark.json`). There is no npm build step and no CDN. Edit, run `node scripts/web-test.mjs`, rebuild the APK.

The public static site in `site/` is generated from `docs/`, `benchmarks/latest.json` and the APK metadata:

```
python3 scripts/build-pages.py
```

## 9. What cannot be checked here

The build machine has no Android device, no emulator and no camera, and no browser to view the web UI. Compilation, unit tests, the benchmark, web logic tests, APK signing and APK contents were checked. CameraX capture, Android runtime permissions, the foreground service, Room on a device, the Ktor server and WebSocket sync on a phone, Compose layout and touch behaviour, and browser rendering were not run here.
