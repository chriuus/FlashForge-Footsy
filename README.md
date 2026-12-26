# FlashForge Footsy

FlashForge Footsy is an independent Android app for inspecting the colors in Bambu Studio 3MF files. Our goal is to prepare and print MakerWorld projects from a phone on the Flashforge Creator 5 and Creator 5 Pro running OpenCreator.

## What works today

**0.1.0-dev** is a read-only filament inspector. Select a local 3MF up to 128 MiB with the Android file picker. Footsy displays physical filament definitions, fixed mixes, gradient direction, per-part flags and mixed sublayer status. It works offline and requests no Android permissions.

The inspector counts every definition, including unused colors. It cannot yet calculate the number of spools a plate needs. There is no printer connection in this build.

## Roadmap

- Convert compatible project settings while preserving geometry, paint, modifiers, plates and native mix recipes.
- Move models and the prime tower on a plate, or select OpenCreator bucket purging on supported hardware.
- Slice on the phone, preview actual layers and check assignments against loaded spools before confirming a print.

These features are planned. Neither printer has been validated with the Android app yet.

- [Decisions and user experience](docs/PROJECT.md)
- [Engineering plan, upstream review and acceptance tests](docs/ENGINEERING.md)
- [Contributing](CONTRIBUTING.md)
- [Privacy and project file boundaries](SECURITY.md)

## Try the inspector

1. Choose a local Bambu Studio 3MF or download an editable print profile from MakerWorld in your browser.
2. Launch Footsy, tap **Open a 3MF file** and choose the download. The picker allows all extensions because file providers vary in how they identify 3MFs.
3. Compare the colors with the source. A row such as **#2 40% + #4 60%** refers to two source IDs. It says nothing about which physical head will feed each color.

## Build from source

Use Android Studio with JDK 17 or 21, Android SDK platform 36 and build tools 35.0.0. Set ANDROID_HOME or use Android Studio's local SDK path. On Windows run the following from this folder. On Linux or macOS use ./gradlew.

```powershell
.\gradlew.bat assembleDebug testDebugUnitTest lintDebug
```

The first build needs Gradle, Google and Maven repositories. Add `--offline` once the dependencies are cached. The development APK is at `app/build/outputs/apk/debug/app-debug.apk`. The tests generate their own 3MF metadata in memory. No model downloads or printer connection are required.

## License

[GNU AGPL v3 or later](LICENSE) for Footsy source. The Gradle wrapper and third-party build and runtime dependencies retain their own licenses. No upstream slicer binaries, private presets, sample models or printer credentials are distributed here.

This community project is independent of Flashforge, Bambu Lab and the OpenCreator team.
