# ARM64 Orca proof of concept

This optional instrumentation build uses OrcaStudio's Android toolchain, dependency recipes and headless CMake configuration with the exact OrcaSlicer source revision it targets. It slices a generated 20 mm cube or an explicitly reviewed converter fixture. It calls upstream load_bbs_3mf, Print::apply, Print::validate, Print::process and Print::export_gcode. The normal APK has no dependency on this build. The instrumentation app has a separate package, cache and process, with no launcher or file picker.

## Source and build boundaries

- [OrcaStudio Android](https://github.com/BaIanced/OrcaStudio-Android/tree/f2dde7a946cf365bfc9025271c19ce50438d6ae4) and [OrcaSlicer](https://github.com/OrcaSlicer/OrcaSlicer/tree/4dc0120bb59e1c38afa74cbd604cfc3a7ebab072) are AGPL projects. The JNI experiment follows [OrcaEngine.cpp](https://github.com/BaIanced/OrcaStudio-Android/blob/f2dde7a946cf365bfc9025271c19ce50438d6ae4/android/core/jni/OrcaEngine.cpp). Keep notices, modifications, corresponding source and all dependency license obligations together before distribution. No release binary is provided.
- Network access is required to obtain sources, the pinned Ubuntu base, Ubuntu packages and the Google Linux NDK r28c. Review the Android NDK license before installing. The lock file uses upstream recipe SHA-256 values. The NDK archive was also checked against Google's SDK index. The Ubuntu package versions are not locked. This is a source build, without a bit-for-bit reproducibility claim.
- The build container has network disabled, no Docker socket, no credentials, a non-root user and read-only inputs. Keep the input directories exclusive to this experiment. The build reuses upstream CMake recipes and a Python source generator. It excludes upstream Android app startup, update checks, the Bambu networking bridge, embedded Python plugins, CAD, STEP and standalone SVG import. No OrcaStudio optional editing or memory patches are required by this test.
- Only the selected Android files and Orca source directories enter the build. The test uses the port's Android API 29 target. Normal viewer builds still target API 28 and above. Use an ARM64 API 29+ device for this test.

## Build on a Linux x86-64 host with Docker

Run from the repository root with Git, Python 3, curl and Docker. Use a fresh work directory, container and volume on a revision change. The first build needs substantial disk space and memory. The examples assume at least 16 GiB available to Docker.

```bash
set -eu
base="$PWD/private/orca"
mkdir -p "$base/input" "$base/jniLibs/arm64-v8a"
git init "$base/upstream"
git -C "$base/upstream" fetch --no-tags --depth=1 https://github.com/OrcaSlicer/OrcaSlicer.git 4dc0120bb59e1c38afa74cbd604cfc3a7ebab072
git -C "$base/upstream" -c core.autocrlf=false archive -o "$base/input/engine.tar" FETCH_HEAD deps deps_src cmake src version.inc
git init "$base/port"
git -C "$base/port" fetch --no-tags --depth=1 https://github.com/BaIanced/OrcaStudio-Android.git f2dde7a946cf365bfc9025271c19ce50438d6ae4
git -C "$base/port" -c core.autocrlf=false archive -o "$base/input/port.tar" FETCH_HEAD \
    android/deps android/core/CMakeLists.txt android/core/jni/nanosvg_impl.cpp \
    android/android-toolchain.cmake android/patches/src-orca android/scripts/extract_color_space.py
python3 engine/fetch.py "$base/cache"
docker build -t footsy-orca-tools:1 engine
docker run -d --name footsy-orca-arm64 --network none --cap-drop ALL \
    --security-opt no-new-privileges --memory 13g --cpus 16 --pids-limit 1024 \
    -v "$base/input:/input:ro" -v "$base/cache:/cache:ro" -v "$PWD/engine:/overlay:ro" \
    -v footsy-orca-arm64-v1:/home/ubuntu/work footsy-orca-tools:1 sleep infinity
docker exec footsy-orca-arm64 bash /overlay/deps.sh
docker exec footsy-orca-arm64 bash /overlay/core.sh
docker cp footsy-orca-arm64:/home/ubuntu/work/libfootsy_orca.so "$base/jniLibs/arm64-v8a/"
docker stop footsy-orca-arm64
./gradlew -PorcaProbe=true assembleDebug assembleDebugAndroidTest
```

Keep the build volume for incremental compiles. For an unchanged source tree, restart the container and repeat core.sh after editing probe.cpp. Use a clean volume for changes to the preparation scripts. Never install a downloaded engine binary.

## Use the engine in the app

Add `-PlocalSlicer=true` together with `-PlocalCreator=true`, without `orcaProbe`, to package the library in the normal local APK. The same probe.cpp exports the in-app entry points with polled progress and cancellation. It also writes `plate.paths`, a compact copy of Orca’s extrusion moves for the layer preview. The format is described at `write_paths()`. `SliceTest` covers tool assignments, cancel, a killed slicer process and an optional model staged as `cache/slice-fixture.3mf`. Do not distribute this APK.

## Test locally

Install the two resulting debug APKs on the chosen test device. Run the generated fixture with the device serial set locally in ANDROID_SERIAL.

```bash
adb shell am instrument -w -e class 'org.footsy.app.OrcaProbe#testCube' \
    com.chriuus.footsy.probe.test/android.test.InstrumentationTestRunner
```

The optional testReference case requires a reviewed, resolved single-material four-head fixture staged as cache/orca-reference.json in the probe package. Never use raw downloaded settings. This case retains cache/orca-reference.gcode for offline comparison. Confirm that the instrumentation result includes the reference=true line. A missing fixture skips that work. Retrieve output with run-as, then remove both private files. Compare with a matching trusted desktop cube using `python3 engine/compare.py DESKTOP MOBILE`. The comparator checks selected settings, layer heights, specific machine commands and the exact ordered G0–G3 motion lines.

## Converted plate experiment

Only use a trusted local converter output whose complete archive, configuration, machine commands, paths and embedded settings have already been reviewed. Record its SHA-256 at review time. A matching digest checks identity only. This runner is not a general 3MF sanitizer. Never use an original MakerWorld download directly. Keep all fixtures and outputs under the ignored private directory.

```bash
python3 -B -m unittest discover -s engine
python3 -B engine/run_fixture.py "$FIXTURE" "$REVIEWED_SHA256" private/mobile.gcode --serial "$ANDROID_SERIAL" --plate 1
python3 -B engine/paths.py "$DESKTOP_GCODE" private/mobile.gcode
```

The runner explicitly stages one archive via USB, checks it with Footsy's reader and passes the original reviewed bytes to Orca. The display mesh is released before slicing. The test accepts only the converter's 256 mm square plate grid, four 0.4 mm heads and unambiguous instance IDs for multi-plate inputs. Unsupported or unmatched instances fail the test. No original files are written. The runner retrieves the generated text and checks the embedded mix rows against the fixture. It removes the staged files on completion. A crash can leave a private orca-probe directory. Uninstall both `org.footsy.app.probe.test` and `org.footsy.app.probe` to clear the experiment.

The streaming comparator assumes relative E, linear motion, explicit Orca layer comments and the tested OpenCreator macros. Add `--paired` only for the two-component ratio and gradient coupons. The strict check reports a mismatch even when asynchronous heat requests merely change order between different tools. It measures outer-wall area by nominal layer and physical tool, without certifying collisions, timing, safety or exact geometry. Never send test output to a printer.
