# Engineering plan and evidence

## Foundation decision

The foundation for slicing and scene management is [OrcaStudio Android](https://github.com/BaIanced/OrcaStudio-Android/tree/f2dde7a946cf365bfc9025271c19ce50438d6ae4) with its matching upstream OrcaSlicer. Keep Footsy's Kotlin import checks, recipe parsing and OpenGL ES viewer as a comparison baseline. The app ID and UI are provisional. Keep [U1 Slicer v5.0.15](https://github.com/taylormadearmy/u1-slicer-for-android/tree/95ed8c0ef0300d331770872a0fce852ce53c9c6b) as a reference for mobile editing.

The reviewed U1 checkout has draggable placement in `PlacementViewerScreen.kt`, an OpenGL renderer, Moonraker transport and a MakerWorld WebView. Evaluate the editor with real assemblies, multiple plates and the Creator bed. That WebView captures session cookies. Footsy’s own (`ShopScreen.kt`) does not: Android keeps them, no script is added to a page and nothing is read from one except its title. `ShopDownload` fetches a file the user tapped, over HTTPS only, and passes on only the cookies that the site stored for that exact address, as a browser does. `Shop` decides which links stay inside, open the browser, or are a file. **Sign out and clear MakerWorld** removes everything the site stored.

U1 describes its engine as Snapmaker Orca 2.2.4. Its gitlink points to `taylormadearmy/OrcaSlicer` at `f3c6081993c9b7b7b704b22d0f15ec8019f3c5b3`. The normal Android build includes a compiled ARM64 library. A direct fetch of the pinned PrintConfig.cpp path returned HTTP 404 during review. Verify the checkout and source build before relying on it. A search of the parent repository found no explicit native `filament_mixed_*` or `enable_mixed_color_sublayer` handling. U1's surface ColorMix alone cannot establish Orca gradient fidelity. The native submodule and binary have not been audited, built or tested. No U1 code or binary is in this repository.

[Print Handy](https://github.com/catduckgnaf/print-handy/blob/main/docs/OPENCREATOR.md) is a useful reference for readiness and resolving existing AFC maps. Its host requirement conflicts with phone-only slicing. [OpenCreator Send](https://github.com/FlashForge-C5-Modding-Group/opencreator-send) is the behavioral reference for matching and print options. No desktop GUI plugin should run inside the Android path.

## Milestones and exit criteria

1. **Inspector and geometry preview — built.** Verified in an Android emulator and on ARM64 hardware. The device test covers native decoding and offscreen rendering. Interactive feedback is still needed on each target device.
2. **Engine feasibility — demonstrated for reviewed conversions.** See the [nine-plate comparison](ENGINE.md#converted-3mf-experiments) and [offline build](../../engine/README.md). Resolve remaining differences with desktop OrcaSlicer 2.5.4. Preserve upstream history and notices for any code adopted.
3. **Conversion.** Port the tested desktop rules module by module. Resolve per-plate paint, object, support, feature, modifier and component dependencies. Keep logical IDs, virtual recipes, physical definitions and tool lanes distinct. Ignore genuinely unused physical rows. Preserve IDs through remapping, ratios, gradient ranges, curves, per-part behavior and mixed sublayers. Reject over-capacity jobs, unsupported mixes and incompatible polymers explicitly. No silent color substitution.
4. **Profiles.** Preserve compatible author process settings, transforms, instances, assembly structure and all plates. Replace hardware limits, printable masks, temperatures, nozzle mappings and machine G-code from a trusted resolved target including intentionally empty values. Require label and exclude objects, no arc fitting, the embedded configuration block and Moonraker-compatible reporting. Verify the standard four-tool preset against desktop output. Pro requires its own verified hardware and chamber profile.
5. **Prepare and Preview — partial.** Drag, reset, height cutaway, approximate tower and bin display are in 0.2. Still needed are bed exclusions, brim, tower depth and actual sliced clearance after every change. Check [Notower](https://opencreatorcfw.github.io/reference/print-workflow/notower/) separately. Slice without a tower and configure the approved startup path once. An explicit C5_PRINT_START needs its POOP parameter because the file comment is ignored in that case. Never duplicate start, priming, homing, parking, tool changes or end. Require a new slice on mode change.
6. **Connection and routing.** Use a printer interface with capability discovery, inventory, readiness, upload and start separated. Test offline against a fake printer, then read-only against hardware with permission. Resolve the existing AFC map before matching and verify the resulting route exactly once. SET_MAP swaps assignments and can persist. Require consent for persistent changes, re-read after each swap and abort on disagreement. Never rewrite project colors to synchronize inventory. Validate tool-specific temperatures against the final routing.
7. **Remote and release.** Add authenticated monitoring, then separately authorized upload and start. Test stale camera, duplicate request, network loss, cancellation and recovery on a simulator. No automatic hardware tests. Verify signed releases and publish corresponding source with third-party notices.

## Regression record

The public test suite builds synthetic archives in memory. The 17 JVM cases cover metadata, invalid references and ratios, archive boundaries, XML rejection, geometry transforms, layout, dependency counts, gradients, mesh cache keys, orbit direction, layer centers and wall settings. Seven device tests exercise the NDK decoder, child ordering, triangle areas, invalid data, cube sections, holes, open edges, offsets and two instanced plates. These passed on an API 35 x86-64 emulator and ARM64 hardware. An eighth device test is the optional benchmark.

### 0.2.1 rotation fix

The original renderer looked up the GPU buffer using a Kotlin data class whose hash included a direct ByteBuffer. Each lookup scanned all remaining vertex bytes. Meshes now have reference identity, and the cache uses IdentityHashMap. Rotation trigonometry is evaluated once per frame, the bed and tower reuse staging storage, and paint decoding avoids per-digit synchronized writes. No preview triangles are dropped while dragging.

The optional RenderBench device test reads only an explicitly staged `orbit-benchmark.3mf` in the debug app's private cache. Omit the file to skip the workload. Remove the test copy afterward. The test times import, a single buffer hash as a baseline, repeated identity lookups and 21 warmed full-mesh views on a 1080 × 1440 EGL surface with GPU completion waits. It excludes the Android compositor, user input, and auxiliary tower. Report actual gesture performance separately. Keep private inputs and identifying measurements out of public commits.

Build both APKs using `gradlew.bat --offline assembleDebug assembleDebugAndroidTest`. Install the debug and test APKs on a dedicated emulator and run `adb -s <emulator-id> shell am instrument -w com.chriuus.footsy.test/android.test.InstrumentationTestRunner`. Device tests do not require models or network access. `PrinterTest` reads a real printer only when its address is staged as cache/printer.txt.

Manual emulator checks included both fixed and gradient projects, navigating two plates, moving objects, creating a tower overlap, hiding the tower, the height cutaway and returning to the inspector. Limits include regular plate grid assumptions (1.2 times source bed dimensions), millimeter units, rectangular bounds, a 32 mm provisional tower depth and 1/64 mm preview quantization. Non-normal parts such as negative volumes and modifiers are omitted from display. No Boolean subtraction is performed. Unsupported geometry falls back to metadata when possible. No layout changes are written.

| Generated case | Inspector check | Future slicer test |
| --- | --- | --- |
| Large palette | 4 physical, 28 fixed mixes, sublayers on | Count physical dependencies and preserve painted mix references |
| Per-part gradient | 5 physical, 3 mixes, 2 gradients, custom curve and per-part flag | Remove unused slots and verify the gradient direction by layer |

Run `gradlew.bat --offline testDebugUnitTest --rerun-tasks` after caching dependencies. Use synthetic or freely licensed assets in CI.

Future cases include one through four physical filaments, unused definitions, five genuinely required, scrambled spools, PLA to PETG changes, nested assemblies, modifiers, multi-plate, tower overlap, bin mode, invalid curves and malicious archives. Compare layer-by-layer deposition by color and position, first model tool, heating, extrusion mode, reporting, purge and end sequences. A correct Prepare screenshot alone cannot pass.

On each test device record import time, peak memory, time to first preview, slice duration, thermal throttling, cancellation, background transitions and repeated slices. Investigate a desktop companion only if on-device results prove inadequate.
