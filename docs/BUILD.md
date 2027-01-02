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

Versions are pinned directly in the Gradle build files: AGP 8.7.3, Kotlin 2.1.0, Compose BOM 2024.12.01, CameraX 1.4.1, Room 2.6.1, Ktor 2.3.13, ZXing 3.5.3, kotlinx-serialization-json 1.7.3. `compileSdk = 35`, `targetSdk = 34`, `minSdk = 26`.

## 3. Memory settings for small machines

The workspace has 2 CPUs and about 4 GB RAM. The default Gradle and Kotlin daemons together can be killed for out-of-memory. These flags worked:

```
gradle --no-daemon --max-workers=1 \
  -Dorg.gradle.jvmargs="-Xmx1900m -XX:MaxMetaspaceSize=640m -Dfile.encoding=UTF-8" \
  -Pkotlin.compiler.execution.strategy=in-process <task>
```

For the release package the dex merge step is also heavy. If the daemon stops during `assembleRelease`, compile first with the line above, then assemble with a smaller heap:

```
gradle --no-daemon --max-workers=1 \
  -Dorg.gradle.jvmargs="-Xmx1900m -XX:MaxMetaspaceSize=640m -Dfile.encoding=UTF-8" \
  -Pkotlin.compiler.execution.strategy=in-process :app:compileReleaseKotlin

gradle --no-daemon --max-workers=1 \
  -Dorg.gradle.jvmargs="-Xmx1200m -XX:MaxMetaspaceSize=512m -Dfile.encoding=UTF-8" \
  -Pkotlin.compiler.execution.strategy=in-process :app:assembleRelease
```

## 4. Tests

```
gradle --no-daemon :core:test
```

36 tests in `:core`:

- `GameEngineTest` (16): all game modes, double out, bust, cricket marks, count up, around the clock, undo by replay.
- `BoardModelTest` (5): board dimensions, segments, labels, score at point.
- `HomographyAndCalibrationTest` (5): homography, quality report, camera shift detector.
- `ScannerSyntheticTest` (10): all 63 segments, near boundaries, shadows, noise only, lighting change, camera moved and restored, hidden dart recovery, multi-view fusion, automatic calibration, multiple darts without duplicates.

The tests use frames rendered by `core/.../synthetic/SyntheticBoard.kt`. They do not need an Android device.

## 5. Benchmark

```
gradle --no-daemon :benchmark:run
```

The tool runs the real scanner, auto-calibration, shift detector and fusion code on synthetic frames and writes:

- `benchmarks/latest.json`
- `app/src/main/assets/web/data/benchmark.json` (copied into the APK for the Benchmark tab)

A full run takes about 80-90 seconds here. Rebuild the APK after a benchmark run so the web dashboard shows the new numbers.

## 6. Signing and release APK

`app/build.gradle.kts` signs release builds with `app/dartlens-release.jks` when that file exists:

- alias: `dartlens`
- store and key password: environment variables `DARTLENS_KEYSTORE_PASSWORD` and `DARTLENS_KEY_PASSWORD`, default `dartlens-local-release`

The keystore in this repository was generated for local installs only:

```
keytool -genkeypair -keystore app/dartlens-release.jks -alias dartlens \
  -keyalg RSA -keysize 2048 -validity 10000 \
  -storepass dartlens-local-release -keypass dartlens-local-release \
  -dname "CN=DartLens Local, OU=DartLens, O=DartLens, L=Local, ST=Local, C=US"
```

**Before you publish or share a release widely, make your own keystore with your own passwords.** Never reuse the default password for a public release. Keep the keystore and passwords out of version control.

Build:

```
gradle --no-daemon :app:assembleRelease
```

Output: `app/build/outputs/apk/release/app-release.apk`. A copy of the current build is in `dist/DartLens-1.0.3.apk`.

Verify the signature (with `JAVA_HOME` on `PATH`):

```
$ANDROID_SDK/build-tools/35.0.0/apksigner verify --verbose --print-certs dist/DartLens-1.0.3.apk
```

The APK uses APK Signature Scheme v2. `minSdk 26` does not need v1.

## 7. Debug build and install

```
gradle --no-daemon :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Or install the release file directly:

```
adb install -r dist/DartLens-1.0.3.apk
```

Or copy the APK to the phone and open it; allow "install unknown apps" for the file manager.

## 8. After changing the web UI

The web UI is plain files in `app/src/main/assets/web/` (`index.html`, `styles.css`, `app.js`, `data/benchmark.json`). There is no npm build step. Edit the files and rebuild the APK. The JavaScript has no dependencies and no CDN links.

## 9. What cannot be checked here

The build machine has no Android device, no emulator and no camera. Compilation, unit tests, the benchmark, APK signing and APK contents were checked. CameraX capture, Android runtime permissions, the foreground service, Room on a device, the Ktor server on a phone and the browser UI in a real browser were not run here.
