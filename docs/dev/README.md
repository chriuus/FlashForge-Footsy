# Developer guide

If you only want to use Footsy, read the [README](../../README.md) and [setup](../SETUP.md).

## Build the basic app

This version opens and previews models, shows MakerWorld and connects to the printer. It can't convert or slice.

You need JDK 17 or 21, Android SDK platform 36, build tools 35.0.0, NDK 27.0.12077973 and CMake 3.22.1. Android Studio can install them. Set `ANDROID_HOME`, or let Android Studio set the SDK path. From the repository folder on Windows:

```powershell
.\gradlew.bat assembleDebug testDebugUnitTest lintDebug
```

On Linux or macOS use `./gradlew`. The app is then at `app/build/outputs/apk/debug/app-debug.apk`. The first build downloads its dependencies. Tests need no printer or model files.

## Build the full app

Two more parts are needed. Both stay in the ignored `private/` folder.

1. **Printer profile.** Pack a Creator 5 profile that you have reviewed. See [private developer setup](CONVERSION.md#private-developer-setup).
2. **Slicer.** Build OrcaSlicer for Android with Docker. See the [engine guide](../../engine/README.md).

Then build with both:

```powershell
.\gradlew.bat -PlocalCreator=true -PlocalSlicer=true assembleDebug
```

Don't share this APK. The questions under [before a public release](#before-a-public-release) are still open.

## Technical documents

| Document | What it is |
| --- | --- |
| [SAFETY](SAFETY.md) | Every limit, check and printer command. Read it before you change anything that reaches the printer. |
| [PROJECT](PROJECT.md) | Decisions, their reasons and test results. |
| [CONVERSION](CONVERSION.md) | How Bambu projects become Creator 5 projects. |
| [ENGINE](ENGINE.md) | History of the slicer tests on Android. |
| [ENGINEERING](ENGINEERING.md) | History of early milestones and tests. |

## Before a public release

- Confirm that the printer and filament profiles may be shared, or replace them.
- Publish the exact source and build steps for the slicer that is inside the app, as the AGPL requires.
- Show the license, credits and a link to the source inside the app.
- Sign the app with a release key and keep a safe backup of that key.
- Test on a Creator 5 Pro, or clearly say that it is untested.

## Next

- Alerts when a print finishes or fails while Footsy is closed.
- Guided first setup, print again and print history, timelapse.
- Laying a model on another side, coloring single parts and a print queue.
