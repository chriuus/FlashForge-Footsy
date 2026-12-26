# Engineering plan and evidence

## Foundation decision

Start a small independent Kotlin Android repository. Keep [U1 Slicer v5.0.15](https://github.com/taylormadearmy/u1-slicer-for-android/tree/95ed8c0ef0300d331770872a0fce852ce53c9c6b) as the first candidate for editor and engine integration. The inspector uses ordinary Android views and a JVM-testable reader. It can move into a Compose host. The app ID is provisional.

The reviewed U1 checkout has draggable placement in `PlacementViewerScreen.kt`, an OpenGL renderer, Moonraker transport and a MakerWorld WebView. Evaluate the editor with real assemblies, multiple plates and the Creator bed. The WebView captures session cookies. Footsy will first use the regular browser session and user-selected downloads.

U1 describes its engine as Snapmaker Orca 2.2.4. Its gitlink points to `taylormadearmy/OrcaSlicer` at `f3c6081993c9b7b7b704b22d0f15ec8019f3c5b3`. The normal Android build includes a compiled ARM64 library. A direct fetch of the pinned PrintConfig.cpp path returned HTTP 404 during review. Verify the checkout and source build before relying on it. A search of the parent repository found no explicit native `filament_mixed_*` or `enable_mixed_color_sublayer` handling. U1's surface ColorMix alone cannot establish Orca gradient fidelity. The native submodule and binary have not been audited, built or tested. No U1 code or binary is in this repository.

[Print Handy](https://github.com/catduckgnaf/print-handy/blob/main/docs/OPENCREATOR.md) is a useful reference for readiness and resolving existing AFC maps. Its host requirement conflicts with phone-only slicing. [OpenCreator Send](https://github.com/FlashForge-C5-Modding-Group/opencreator-send) is the behavioral reference for matching and print options. No desktop GUI plugin should run inside the Android path.

## Milestones and exit criteria

1. **Inspector — built.** Read definitions from the selected file. Test real and synthetic projects. Run the picker on the target phone next.
2. **Engine feasibility — next critical decision.** Build from reviewed source for ARM64. Try U1's engine with known-good converted fixtures. Compare with desktop OrcaSlicer 2.5.4. Where necessary port the Android bridge to a compatible Orca baseline. Only adopt a full U1 fork if it reduces ongoing work and passes the same checks. Preserve upstream history and notices for any code adopted.
3. **Conversion.** Port the tested desktop rules module by module. Resolve per-plate paint, object, support, feature, modifier and component dependencies. Keep logical IDs, virtual recipes, physical definitions and tool lanes distinct. Ignore genuinely unused physical rows. Preserve IDs through remapping, ratios, gradient ranges, curves, per-part behavior and mixed sublayers. Reject over-capacity jobs, unsupported mixes and incompatible polymers explicitly. No silent color substitution.
4. **Profiles.** Preserve compatible author process settings, transforms, instances, assembly structure and all plates. Replace hardware limits, printable masks, temperatures, nozzle mappings and machine G-code from a trusted resolved target including intentionally empty values. Require label and exclude objects, no arc fitting, the embedded configuration block and Moonraker-compatible reporting. Verify the standard four-tool preset against desktop output. Pro requires its own verified hardware and chamber profile.
5. **Prepare and Preview.** Measure bed fit including exclusions, brim, tower depth and clearance. Confirm actual sliced geometry after every change. Check [Notower](https://opencreatorcfw.github.io/reference/print-workflow/notower/) separately. Slice without a tower and configure the approved startup path once. An explicit C5_PRINT_START needs its POOP parameter because the file comment is ignored in that case. Never duplicate start, priming, homing, parking, tool changes or end. Require a new slice on mode change.
6. **Connection and routing.** Use a printer interface with capability discovery, inventory, readiness, upload and start separated. Test offline against a fake printer, then read-only against hardware with permission. Resolve the existing AFC map before matching and verify the resulting route exactly once. SET_MAP swaps assignments and can persist. Require consent for persistent changes, re-read after each swap and abort on disagreement. Never rewrite project colors to synchronize inventory. Validate tool-specific temperatures against the final routing.
7. **Remote and release.** Add authenticated monitoring, then separately authorized upload and start. Test stale camera, duplicate request, network loss, cancellation and recovery on a simulator. No automatic hardware tests. Verify signed releases and publish corresponding source with third-party notices.

## Regression record

The public test suite builds synthetic archives in memory. The cases cover single-color metadata, physical and virtual definitions, invalid references and ratios, archive boundaries, custom gradients and large palettes. The tests exercise the JVM reader. Device testing, native slicing and printer communication are separate milestones.

| Generated case | Inspector check | Future slicer test |
| --- | --- | --- |
| Large palette | 4 physical, 28 fixed mixes, sublayers on | Count physical dependencies and preserve painted mix references |
| Per-part gradient | 5 physical, 3 mixes, 2 gradients, custom curve and per-part flag | Remove unused slots and verify the gradient direction by layer |

Run `gradlew.bat --offline testDebugUnitTest --rerun-tasks` after caching dependencies. Use synthetic or freely licensed assets in CI.

Future cases include one through four physical filaments, unused definitions, five genuinely required, scrambled spools, PLA to PETG changes, nested assemblies, modifiers, multi-plate, tower overlap, bin mode, invalid curves and malicious archives. Compare layer-by-layer deposition by color and position, first model tool, heating, extrusion mode, reporting, purge and end sequences. A correct Prepare screenshot alone cannot pass.

On each test device record import time, peak memory, time to first preview, slice duration, thermal throttling, cancellation, background transitions and repeated slices. Investigate a desktop companion only if on-device results prove inadequate.
