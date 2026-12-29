# FlashForge Footsy

<img src="docs/icon.svg" alt="Footsy icon: a smiling nozzle with two feet" width="112">

**Find it on MakerWorld, open it in Footsy, print it on your Creator 5.**

FlashForge Footsy is an independent Android app that aims to give Flashforge Creator 5 and Creator 5 Pro owners running [OpenCreator](https://opencreatorcfw.github.io/) firmware what Bambu Handy gives Bambu owners: one place to find a model, print it and keep an eye on it, straight from a phone.

- **Simple mode.** Browse MakerWorld, open a model in Footsy, match its colors to your spools and print.
- **Smart conversion.** Bambu projects are adapted to the Creator 5's four toolheads while keeping the author's colors, painting, color mixes and compatible settings. When a model needs more colors than the printer has, Footsy explains the options instead of silently changing it.
- **Advanced mode.** More of what OrcaSlicer and OpenCreator offer, for the same project.
- **Monitoring.** Camera, progress and failure alerts, at home or away.
- **Printer safety first.** Orca generates the toolpaths and OpenCreator runs the machine. Footsy does not write its own movement code. See [printer safety](docs/PROJECT.md#printer-safety).

> **Early development.** Footsy opens 3MF files from MakerWorld or your phone, and private development builds also convert, slice, send and start them. The owner has printed a one-color and a four-tool color-mixed model on a Creator 5 straight from the phone. Public builds do not include the slicer or printer profiles.

## What works today

**0.8.0-dev** has a home screen, MakerWorld, the model and the sliced layers.

**Home** shows your printer, the models you opened recently, and the way to MakerWorld. Enter the printer’s address once. While Footsy is open it shows what the printer is doing, with progress, time left, temperatures and the four loaded spools.

**MakerWorld** is the real website inside Footsy, and a 3MF you download there opens straight on the plate. Sign in with your email address and Bambu Lab password. Google and Facebook don’t allow signing in inside other apps, so for those use your browser. Footsy does not read your password or your account. The menu has a button that signs you out and removes everything the site stored.

**Opening a model.** Use **Open a model**, or tap a downloaded 3MF and choose Footsy. Files can be up to 128 MiB. Footsy keeps a private copy, so recent models open again after the download is gone.

**The model screen** starts simple: the model, your spools, layer quality, infill, walls, supports, brim and one main button. **More options** adds colors, exact layer height, the infill pattern, spool sets, the prime tower, a copy for desktop Orca and details about the file. The buttons on the model arrange the plate (select, drag, turn, resize, copy, undo, leave models out) and look inside it. A part that is too large gets one button that turns or shrinks it to fit.

**Plates for larger printers** are moved onto your bed when you open them. If the parts don’t fit on one plate, Footsy spreads them over more plates. A part that is too large is named with its size.

**Colors.** Files list their colors in any order, so Footsy reads the loaded spools from OpenCreator and puts each color on the tool that already has it. When a plate needs more than four colors, it mixes the others by alternating layers or combines them with a similar color, and shows the estimated result. A combined color is one filament, so it needs no tool change. Thinner layers blend mixes better. Each tool is sliced with Orca’s own profile for the brand and type set in OpenCreator, such as SUNLU PLA+. A type without a profile uses generic settings, and you can pick another.

**Infill, walls, supports and brim** follow the file unless you choose otherwise. Orca generates all of them. An area that the author made stronger on purpose keeps its own infill and walls.

**Slicing** needs an ARM64 phone and a local build with the Orca engine. Orca runs in a separate process with progress and cancel. Footsy then checks every line of the sliced file against the commands and limits it knows for this printer. **Send to printer** uploads the checked file and never starts it. **Start print** is a separate step. It checks that the printer is idle, that the file is unchanged and that every tool holds the right filament, then shows a picture and asks you to confirm that the bed is empty.

**While it prints**, the home screen shows progress, the camera and buttons to pause, resume or cancel. **Skip a part** leaves out one that failed so the others can finish. It works for prints sent from Footsy, for parts without a tool change inside them. **Speed** runs the print at 50 to 150% of the sliced speed, **Flow** gives it 80 to 120% of the filament, and the bulb switches the chamber light. In a print with several tools, speed and flow go back to 100% at every tool change. The nozzle, bed and fan tiles show what the printer reports. Tap one to change it, also between prints. Footsy heats only nozzles with PLA or PETG on them and stays within the limits it uses for slicing. Only the part cooling fan can be changed, because OpenCreator runs the others by temperature. The file sets that fan too, on some layers or on every layer, and a change by hand lasts until then. Pausing, canceling and skipping ask first. Everything only acts on the print you see. With the [Creator 5 AI](https://github.com/FlashForge-C5-Modding-Group/c5-ai) plugin on the printer, Footsy also shows what its failure check says. The plugin itself sends the alerts to your phone, for example through ntfy.

A build without the local profiles only opens and previews files. The app has one Android permission, network access, used for the printer on your own network, and for MakerWorld when you open it. See [conversion setup and limitations](docs/CONVERSION.md).

## Roadmap

Next: timelapse. See [how Footsy compares](docs/PROJECT.md#compared-with-flash-studio-and-bambu-handy).

Footsy is moving to [OrcaStudio Android](https://github.com/BaIanced/OrcaStudio-Android) and its upstream OrcaSlicer engine. The [developer-only engine test](engine/README.md) sliced nine reviewed converted plates on Android, including painted models with mixed filaments and gradients. See [comparison results and limitations](docs/ENGINE.md#converted-3mf-experiments). The existing section and wall views are frozen experiments. The layer preview uses Orca's generated toolpaths.

- Validate the sliced prime tower footprint and implement OpenCreator bucket purging on supported hardware.
- Warn when a spool does not hold enough filament for the job.

These features are planned. The Creator 5 Pro has not been tested.

- [Decisions and user experience](docs/PROJECT.md)
- [Engineering plan, upstream review and acceptance tests](docs/ENGINEERING.md)
- [Contributing](CONTRIBUTING.md)
- [Privacy and project file boundaries](SECURITY.md)

## Try the preview

1. Tap **Find models on MakerWorld**, sign in there and open a model. Tap the small arrow next to the green button and choose **Download 3MF**. It opens on the plate. Any other Bambu Studio or OrcaSlicer 3MF works too.
2. For a file you already have, tap **Open a model**, or tap the file and choose Footsy. The picker allows all files because apps vary in how they identify 3MFs.
3. Drag to turn the model and pinch to zoom. Gradient colors approximate the source curve.
4. Tap the arrows button to arrange the plate from above. Tap models to select several, then drag one to move them together. Turn, resize or copy what you selected, or tap the angle or the percentage to enter an exact number. You can leave models out, and undo or redo every edit. Footsy warns when a model that you changed comes closer than about 1 mm to another one.
5. Tap the cut button to look inside. The outlines show where the painted surface meets the chosen height. **Walls** estimates wall centers with fixed widths. These are previews and do not show toolpaths or supports.
6. Tap **More options** for the details of the file.

## Build from source

Use Android Studio with JDK 17 or 21, Android SDK platform 36, build tools 35.0.0, NDK 27.0.12077973 and CMake 3.22.1. Set ANDROID_HOME or use Android Studio's local SDK path. The preview requires OpenGL ES 3.0 and ARM64 or x86-64. On Windows run the following from this folder. On Linux or macOS use ./gradlew.

```powershell
.\gradlew.bat assembleDebug testDebugUnitTest lintDebug
```

The first build needs Gradle, Google and Maven repositories. Add `--offline` once the dependencies are cached. The development APK is at `app/build/outputs/apk/debug/app-debug.apk`. The tests generate their own 3MF metadata in memory. No model downloads or printer connection are required.

## License

[GNU AGPL v3 or later](LICENSE) for Footsy source. The [section adapter](app/src/main/cpp/orca_facet.inc) includes a modified routine from OrcaSlicer 2.5.4. See [source attribution and limitations](docs/ENGINE.md). The Gradle wrapper and third-party build and runtime dependencies retain their own licenses. No upstream slicer binaries, private presets, sample models or printer credentials are distributed here.

The native wall estimator uses [Clipper2](app/src/main/cpp/clipper2) under the [Boost Software License 1.0](app/src/main/cpp/clipper2/LICENSE_1_0.txt).

This community project is independent of Flashforge, Bambu Lab and the OpenCreator team.
