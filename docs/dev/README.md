# Developer guide

If you only want to use Footsy, read the [README](../../README.md) and [setup](../SETUP.md).

## Build Footsy

1. Install Android Studio with Android SDK platform 36, build tools 35.0.0, NDK 27.0.12077973 and CMake 3.22.1.
2. Build the slicer once with the [engine guide](../../engine/README.md). This needs Docker. Do it again only after a change to the slicer.
3. Double-click **Build Footsy.bat**. It tests and builds the app and puts it in the `release` folder.

The first time it creates a signing key and asks you to choose a password. Keep the key and its password safe, and never publish them. Android only installs an update that is signed with the same key.

The slicer is included when `private/orca/jniLibs/arm64-v8a/libfootsy_orca.so` exists. The printer profile is part of this repository, see [PROFILE](PROFILE.md).

## Work on the code

Without the slicer the app does everything except slicing. From the repository folder on Windows:

```powershell
.\gradlew.bat assembleDebug testDebugUnitTest lintDebug
```

On Linux or macOS use `./gradlew` with JDK 17 or 21. The app is then at `app/build/outputs/apk/debug/app-debug.apk`. Tests need no printer or model files. A debug version and a signed release can't replace each other, so uninstall one before you install the other.

## Technical documents

| Document | What it is |
| --- | --- |
| [SAFETY](SAFETY.md) | Every limit, check and printer command. Read it before you change anything that reaches the printer. |
| [PROFILE](PROFILE.md) | Where the printer settings come from. |
| [REMOTE](REMOTE.md) | Ways to use Footsy away from home, and the plan for Tailscale on the printer. |
| [PROJECT](PROJECT.md) | Decisions, their reasons and test results. |
| [CONVERSION](CONVERSION.md) | How Bambu projects become Creator 5 projects. |
| [ENGINE](ENGINE.md) | History of the slicer tests on Android. |
| [ENGINEERING](ENGINEERING.md) | History of early milestones and tests. |

## Before a public release

- Push the exact source of the app first, including the engine scripts, as the AGPL requires. After a change to the slicer's libraries, collect their licenses again with `engine/licenses.py`.
- Tell the OpenCreator team. The profile follows their published slicer settings.
- Check Google's [developer verification](https://developer.android.com/developer-verification) for apps outside the Play Store.
- Test on a Creator 5 Pro, or clearly say that it is untested.

## Next

- Alerts when a print finishes or fails while Footsy is closed.
- Print again and print history, timelapse.
- Laying a model on another side, coloring single parts and a print queue.
