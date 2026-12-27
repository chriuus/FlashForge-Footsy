# FlashForge Footsy

**Find it on MakerWorld, open it in Footsy, print it on your Creator 5.**

FlashForge Footsy is an independent Android app that aims to give Flashforge Creator 5 and Creator 5 Pro owners running [OpenCreator](https://opencreatorcfw.github.io/) firmware what Bambu Handy gives Bambu owners: one place to find a model, print it and keep an eye on it, straight from a phone.

- **Simple mode.** Browse MakerWorld, open a model in Footsy, match its colors to your spools and print.
- **Smart conversion.** Bambu projects are adapted to the Creator 5's four toolheads while keeping the author's colors, painting, color mixes and compatible settings. When a model needs more colors than the printer has, Footsy explains the options instead of silently changing it.
- **Advanced mode.** More of what OrcaSlicer and OpenCreator offer, for the same project.
- **Monitoring.** Camera, progress and failure alerts, at home or away.
- **Printer safety first.** Orca generates the toolpaths and OpenCreator runs the machine. Footsy does not write its own movement code. See [printer safety](docs/PROJECT.md#printer-safety).

> **Early development.** That is the goal, not the current state. Today Footsy opens and previews downloaded 3MF files. Private development builds also convert and slice them on the phone. MakerWorld browsing, printing and monitoring are not built yet, and nothing has been tested on a printer.

## What works today

**0.8.0-dev** slices converted plates on an ARM64 phone in local builds that include the source-built Orca engine, shows the real sliced layers, and mixes or combines colors when a plate needs more than four. The public build remains an inspector for downloaded files. Footsy previews larger meshes and supports separate plate exports in local builds with reviewed Creator 5 profiles. Select a local 3MF up to 128 MiB. Footsy opens supported geometry in a temporary layout editor on a 256 mm Creator 5 bed. The filament inspector shows physical definitions, fixed mixes, gradient direction, per-part flags and mixed sublayer status. The app has one Android permission, network access, used only for a printer on your own network: to read its status and loaded spools, and to send and start a sliced file when you ask for it.

The plate lists source slots referenced by the visible mesh, including recipe dependencies. Filaments lists all definitions, including unused colors. In a profile-enabled build, choose the physical tools under **Filaments** and tap **Save Creator 5 copy**. For projects with more than four colors across plates, use **Next plate** and then **Filaments**. If the combined project needs more than four tools, save one plate at a time. **Change selection** shows the tool count for each plate. Look in **Downloads/Footsy**. The export uses the layout from the plate view and a fitted tower. Bin mode remains a preview. Verify the copy in Orca before printing.

With the local engine, **Slice plate** appears below the save button. It converts the selected plate, runs Orca in a separate process with progress and **Cancel slicing**, and reports time, layers, filament per tool, tool selections and warnings. Footsy then checks every line of the sliced file against the commands and limits it knows for this printer, and shows the result. The sliced file stays private to the app until you tap **Save sliced file**, which appears only for files that passed. It puts the G-code in Downloads/Footsy. **Send to printer** uploads the same checked file to OpenCreator and never starts it. **Start print** is a separate step. It checks that the printer is idle, that the file is unchanged and that every tool holds the right filament, then shows a picture of the models and asks you to confirm that the bed is empty. The same picture is stored in the sliced file, so the printer’s screen and web page can show it. **View layers** shows Orca’s extrusion paths in 3D or one layer at a time, by tool color or line type.

When a plate needs more than four colors, Footsy suggests four spools that recreate it best. Other colors are mixed by alternating layers, or combined with a similar color. The 3D view shows the estimated result. Tap a spool or a color to change it, or load spools the model does not contain, such as cyan, magenta, yellow and black. Combined colors are written as one filament, so they need no tool change between them. A thinner layer height blends mixes better. Files list their colors in any order, so Footsy can read the loaded spools from OpenCreator (**My printer**) and put each color on the tool that already has it. You can also enter them by hand. A model with more than four colors is matched to the four loaded spools automatically. Footsy also reads the brand and type set in OpenCreator and slices each tool with Orca’s own profile for it, such as SUNLU PLA+. A type without a profile uses generic settings, and **My printer** lets you pick another profile per tool.

The plate view edits the layout: select several models and drag them together, undo and redo, and turn models off so they are not printed. Copies and slices use the edited layout. See [conversion setup and limitations](docs/CONVERSION.md).

## Roadmap

Planned order: a supervised first print, sharing from MakerWorld in the browser, then printing and monitoring from the app. A redesigned Simple and Advanced interface comes with those steps. The current screens are placeholders.

Footsy is moving to [OrcaStudio Android](https://github.com/BaIanced/OrcaStudio-Android) and its upstream OrcaSlicer engine. The [developer-only engine test](engine/README.md) sliced nine reviewed converted plates on Android, including painted models with mixed filaments and gradients. See [comparison results and limitations](docs/ENGINE.md#converted-3mf-experiments). The existing section and wall views are frozen experiments. The layer preview uses Orca's generated toolpaths.

- Convert compatible project settings while preserving geometry, paint, modifiers, plates and native mix recipes.
- Validate the sliced prime tower footprint and implement OpenCreator bucket purging on supported hardware.
- Check assignments against loaded spools before confirming a print.

These features are planned. Neither printer has been validated with the Android app yet.

- [Decisions and user experience](docs/PROJECT.md)
- [Engineering plan, upstream review and acceptance tests](docs/ENGINEERING.md)
- [Contributing](CONTRIBUTING.md)
- [Privacy and project file boundaries](SECURITY.md)

## Try the preview

1. Choose a local Bambu Studio 3MF or download an editable print profile from MakerWorld in your browser.
2. Launch Footsy, tap **Open a 3MF file** and choose the download. The picker allows all extensions because file providers vary in how they identify 3MFs.
3. Drag to orbit and pinch to zoom. Drag up toward a side view and down toward the top view. The height slider cuts away the mesh. It does not show sliced layers. Gradient colors approximate the source curve using linear interpolation between knots.
4. Tap **Edit** for the top view. Drag a model or the amber tower. Tap models to select several, then drag one to move them together. **Don’t print** turns the selection off. **Undo** and **Redo** step through every edit. Bounds warnings use rectangles, so they can appear for models that only nest. **Reset** returns to the layout of the file. **Next plate** cycles populated plates.
5. Tap **Tower on** to hide a source tower for a bin preview. This has no firmware effect. The estimate uses the project width and a placeholder 32 mm depth. Invalid placements may be moved. Verify all clearances in a slicer.
6. Tap **Section** to view painted outlines at a selected height. Drag to pan, pinch to zoom and use **− 1** or **+ 1** to step between nominal layers. The outlines show where the surface intersects the plane. No toolpaths or support structures are generated.
7. In **Section**, tap **Wall preview** to see estimated outer wall centers in mint and inner wall centers in amber. Double-tap a detail to magnify it. Double-tap again for the full bed. Switch back to **Painted outline** to inspect colors at the same height. Wall calculations are per part, with fixed widths. They do not predict all of Orca's variable-width behavior.
8. Tap **Filaments** to inspect definitions. A row such as **#2 40% + #4 60%** refers to two source IDs. The manual tool picker swaps assignments when a tool is occupied. **My printer** reads the actual spools.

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
