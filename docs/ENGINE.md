# Android slicing engine investigation

## Decision

Use OrcaStudio Android's port of upstream OrcaSlicer. All slicing and G-code generation belong to Orca. Stop development of the standalone section and wall estimates. Retain the inspector and preview as regression tools during migration. The [desktop comparison baseline](https://github.com/OrcaSlicer/OrcaSlicer/tree/74449c731fb5ebcbb13dd950aa2016feef83a76c) is OrcaSlicer 2.5.4. Its PrintConfig defines physical and mixed rows, gradient range, curve, per-part mode and mixed sublayers. The preview decoder follows the reverse traversal and child ordering in [TriangleSelector](https://github.com/OrcaSlicer/OrcaSlicer/blob/74449c731fb5ebcbb13dd950aa2016feef83a76c/src/libslic3r/TriangleSelector.cpp#L1404).

## Integration plan

1. Use the [ARM64 experiment](../engine/README.md) to verify the complete Orca slicing pipeline with a fixed cube. Keep its test-only settings entry point separate from the picker.
2. Convert a sanitized 3MF to an Orca model with original full-precision geometry, transforms, modifiers, instances, plates and paint. Use the desktop converter's trusted profile boundaries. Compare physical rows and every virtual recipe against the existing parser after import, printer selection and edits. Stop on loss of ratios, direction, curve, per-part range or sublayers.
3. Adapt [OrcaScene](https://github.com/BaIanced/OrcaStudio-Android/blob/f2dde7a946cf365bfc9025271c19ce50438d6ae4/android/core/jni/OrcaScene.cpp) for transforms, arrangement, tower and plate selection. Share a single Orca scene across Simple and Advanced. Invalidate previous slice results on any edit. Treat rendered meshes as display data only. Benchmark rotation latency, memory and color fidelity against the current renderer before choosing one.
4. Display paths from Orca's GCodeProcessorResult. Check four solids, unused rows, ratios, per-part gradients and multipart plates by layer, tool, extrusion and location. Compare temperatures, purge, end and configuration against the reference. Add cancellable execution in a separate process before exposing arbitrary inputs. Keep printing disabled during validation.

## Initial reproducibility findings

U1 also has a Snapmaker-specific `mixed_filament_definitions` path. It carries ratios and gradient data. The generic-printer path does not pass that same recipe list. This differs from preserving native Bambu mixed arrays and per-part gradient curves through a printer change. See the [U1 native provenance notes](https://github.com/taylormadearmy/u1-slicer-for-android/blob/95ed8c0ef0300d331770872a0fce852ce53c9c6b/docs/native-provenance-colormix-topsurface.md).

- U1's pinned submodule fetch returned “not our ref” for `f3c6081993c9b7b7b704b22d0f15ec8019f3c5b3`. In the published recovery, colormix-topsurface and v2.3.3-android-m1 branches, PrintConfig.cpp lacked the native mixed, gradient and sublayer keys. A precompiled library cannot establish the required source provenance or compatibility.
- [OrcaStudio Android](https://github.com/BaIanced/OrcaStudio-Android/tree/f2dde7a946cf365bfc9025271c19ce50438d6ae4) pins upstream `4dc0120bb59e1c38afa74cbd604cfc3a7ebab072` (2.6.0-dev). Its configuration includes gradient fields. Actual mixed toolpaths remain unverified.
- In a separate clean 2.5.4 tree, sequentially applying the Android port's numbered src-orca patches with `git apply --ignore-space-change` succeeded for 01, 03, 04, 06–09 and 11. Patches 02, 05, 10 and 12–14 failed, affecting paint edges, STEP, Clipper and G-code processing. Continuing after a rejected patch only measures textual fit. An [earlier snapshot](https://github.com/BaIanced/OrcaStudio-Android/tree/9f4a5a918e6ddfde2e1e44e42964cc06a0a96eb7) also rejected 02 and 05 out of its six patches.
- OrcaStudio's complete build uses Linux with NDK 28.2.13676358, a dependency superbuild, code generation, a Python plugin host and a Bambu networking bridge. Its app can check for updates. The test build omits the app, plugin host and networking bridge.

## Native section milestone in 0.3

Footsy compiles the [facet-plane intersection function from OrcaSlicer 2.5.4](https://github.com/OrcaSlicer/OrcaSlicer/blob/74449c731fb5ebcbb13dd950aa2016feef83a76c/src/libslic3r/TriangleMeshSlicer.cpp#L241-L412) directly with the Android NDK. Upstream Git blob `23674b738b9ff9793b5693396df2b06315394e43` is the source for `orca_facet.inc`. This GNU AGPL adaptation uses a local type adapter in `section.cpp`, removes inactive code and guards against degenerate preview facets. No upstream build scripts or precompiled engine are required by the viewer.

Section uses the project first and regular layer heights, defaulting to 0.2 mm if unavailable. Plane centers follow the [constant-height case](https://github.com/OrcaSlicer/OrcaSlicer/blob/74449c731fb5ebcbb13dd950aa2016feef83a76c/src/libslic3r/Slicing.cpp#L820-L880) with a small rounding tolerance. The input is the 1/64 mm display mesh. Paint IDs stay attached to each intersection. Only the selected plane is computed, with a limit of 131,072 segments per frame. Panning and zooming reuse the current section.

The tests check an 80 mm perimeter on a 20 mm cube, 20 mm of painted edge, top and bottom ownership, invalid inputs and bounded output. With a 0.20 mm first layer and 0.16 mm thereafter, the 125 nominal planes match the desktop reference centers within 0.00001 mm. Outer extrusion centers on normal layers are inset 0.21 mm on that reference, as expected for a 0.42 mm extrusion. Footsy draws the original surface boundary. Equivalent G-code has not been generated or validated.

Open segments can appear at quantized paint edges, holes or non-manifold facets. The preview does not perform polygon joining, Boolean operations, modifier evaluation, adaptive layer scheduling, raft generation, interleaved mixed sublayers, support assignment, extrusion planning or machine output.

## Closed outlines and wall centers in 0.4

Wall preview intersects the original transformed facets before paint subdivision. Each intersection retains its source edge or vertex ID. Joining by rounded XY alone can merge unrelated contours. The graph keeps even a short connector whose ends round to the same coordinate. A closed ring must have degree two at every node. Open or ambiguous rings trigger a warning.

Clipper2 2.0.1 comes from [the pinned OrcaSlicer 2.5.4 tree](https://github.com/OrcaSlicer/OrcaSlicer/tree/74449c731fb5ebcbb13dd950aa2016feef83a76c/deps_src/clipper2/Clipper2Lib). The vendored engine, offset sources and headers retain their copyright notices and Boost Software License 1.0. Footsy uses C runtime allocation in place of Orca's TBB allocator. Only the engine and offset sources are compiled. No downloaded build scripts or external runtime are used. Per-mesh even-odd fill respects holes. Each wall uses an absolute mitered inset from the same outline.

The outer center is half the exterior line width inside the boundary. The first plane adds source elephant-foot compensation when present. Center spacing uses half the sum of adjacent widths less layer height times (1 − π/4). Explicit zero widths inherit the base line width. Defaults are 0.42 mm exterior, 0.45 mm interior, 0.50 mm first layer and two walls. Percentages assume a 0.4 mm nozzle. Preview supports one to eight passes and recognizes first and last single-wall flags.

Validation used a 20 mm cube with a 0.2 mm first layer, 0.16 mm regular height, four walls and explicit inherited widths. Against the existing desktop Orca 2.5.4 slice of that same project, 125 planes yielded 500 closed loops. All 1,000 per-layer X center coordinates matched within 0.001 mm. A direct profile with different widths and a single-wall top is a different reference. This check does not validate extrusion or machine behavior.

Mint and amber indicate outer and inner passes. The preview treats parts independently and can lose thin features at an inset. It cannot reproduce all variable-width walls, exposed tops, precise walls, gap fill, material segmentation, seams or flow. The original paint view stays available independently.

## ARM64 Orca cube results

The opt-in test compiled the matching upstream core from source in a non-root, network-disabled container. A debug APK with no Android permissions ran on ARM64 hardware. The native entry point generated the mesh on the device, checked the build volume, ran Orca validation with filament checks enabled, sliced the model and exported G-code and preview moves. A synthetic process initially exceeded the default printer's acceleration limit. Reducing the synthetic process accelerations to 1,000 mm/s² fixed the warning. The reference machine limits were unchanged.

The second test used the trusted project settings of a previously converted single-material Creator 5 cube. The phone generated its own cube in the same position. This isolates slicing from 3MF import. The comparison uses the existing desktop OrcaSlicer 2.5.4 converted-project output. The two on-device reference runs took 170 and 145 ms for the native call, excluding library loading, UI work and file selection. They reproduced the same movement lines. These measurements say little about larger painted projects.

| Check | Desktop 2.5.4 and phone 2.6.0-dev |
| --- | --- |
| Layers and Z values | 125 identical, first layer 0.20 mm, subsequent layers 0.16 mm |
| Inner and outer wall extrusion lines | All 125 layers matched, excluding separate speed commands |
| Selected temperature, mode, start/end markers and layer reporting commands | Matched. The single material exercised no physical tool swaps. |
| G0–G3 lines including speeds | 20,836 desktop and 20,828 phone |
| Sparse infill | Identical extrusion lines on 111 of 117 layers |
| Internal solid infill | Identical XY on all six layers, exact extrusion lines on one |
| Top surface, bottom surface, skirt and internal bridge | Extrusion lines matched |

The strict [comparison](../engine/compare.py) correctly fails for desktop versus phone. The config blocks differ in extruder metadata, flush arrays, nozzle temperature limits, fan speed, hardness, vitrification and ramming values. Matching seven numeric filament properties to the desktop output in an isolated control produced the same phone motions. This leaves profile resolution and version behavior to investigate. [Upstream cooling](https://github.com/OrcaSlicer/OrcaSlicer/blob/4dc0120bb59e1c38afa74cbd604cfc3a7ebab072/src/libslic3r/GCode/CoolingBuffer.cpp#L897-L926) estimates motion time with acceleration. [Desktop 2.5.4](https://github.com/OrcaSlicer/OrcaSlicer/blob/74449c731fb5ebcbb13dd950aa2016feef83a76c/src/libslic3r/GCode/CoolingBuffer.cpp) uses a different slowdown calculation. This is a candidate explanation for speed differences. A matching-version desktop control is still needed.

## Converted 3MF experiments

The next experiment used eight reviewed desktop conversions and nine plate slices. The phone imported the actual 3MF geometry, independently of the inspector mesh. The tested bridge uses Orca's native Bambu/Orca 3MF reader, process settings and machine templates. It rejects layer scripts and extra presets, verifies instance counts against the inspector and runs native build-volume and print validation. It uses the selected plate's instance IDs, the converter's 256 mm grid and the saved tower location. Only the tested two-plate layout has been verified. Arbitrary plate settings, exclusion zones, repeated IDs, non-printable copies and complex assemblies still need coverage.

| Converted plate | Native slice time | Layers | Tool commands |
| --- | ---: | ---: | ---: |
| Single material | 0.15 s | 125 | 0 |
| Multipart | 0.20 s | 125 | 0 |
| Four solids | 0.32 s | 125 | 370 |
| First of two plates | 0.38 s | 125 | 370 |
| Second of two plates | 0.37 s | 125 | 370 |
| 40/60 mix coupon | 0.34 s | 125 | 370 |
| Gradient coupon | 0.35 s | 125 | 371 |
| Painted model with three mixes and two gradients | 17.16 s, repeated at 17.37 s | 371 | 1,007 |
| Painted model with 28 mixed definitions | 102.16 s | 774 | 3,081 |

The times cover the native import, slice and G-code export on ARM64. They exclude Footsy inspection, USB transfer and desktop comparison. Neither the phone nor the converter contacted a printer. The normal viewer has no slicing entry point.

Every slice matched the desktop reference in nominal layer heights, ordered tool IDs by layer, checked color and mapping fields, and prime tower extrusion bounds where enabled. Only T0 through T3 were selected. Each generated file retained its source conversion's filament colors, material types, mapping, nozzle setpoints and applicable recipe fields. The paired coupons matched all 122 measurable T0/T1 outer-wall sublayer ratios. The fixed coupon measured 40% for its first component. The custom gradient decreased from about 89.6% to 10.2% across those layers. Endpoints, direction, curve strings and per-part flags were preserved in the configuration.

Comparing the two painted models by physical tool and nominal layer, the sum of absolute outer-wall area differences divided by total reference wall area was 0.273% and 0.050% respectively. This estimate weights XY segment length by reported layer height on outer and overhang walls. Local side-by-side projections showed similar color regions. They omit travel, infill and tower paths. This is not a measure of color accuracy on a real print.

**Remaining differences.** The strict machine command comparison flagged changed ordering of M104 requests across tools on the four-solid, two-plate, paired and smaller painted projects. Command counts, each tool's M104/M109 sequence and the selected command sequence with M104 removed matched. This does not establish identical heating lead time or safe operation. The larger painted model matched all compared machine commands. Exact path identity, hardware routing, filament changes, purge behavior, thermal limits and bin mode require separate checks. The tower comparison measures the actual extrusion envelope only.

**Memory and isolation.** During the first large slice, a second preview allocation of about 91 MB exhausted the Android managed heap in the shared app process. The instrumentation build now has its own application ID, no launcher and a separate cache. It drops preview references before slicing. A sampled process footprint during the successful export was about 1.7 GB PSS. That sample is not a measured peak. The viewer falls back to the color inspector if that direct buffer allocation fails. Other allocations and native crashes remain possible. Investigate OrcaStudio's segmented move storage, progress reporting, cancellation and a dedicated production worker before enabling user files.

**Next milestone.** Port the desktop sanitizer and trusted target resolution to the phone, with an independent recipe and tool audit before slicing. Bind the Orca scene and sliced preview to the UI. The current test runner explicitly requires a reviewed conversion. Raw MakerWorld downloads, live spool mapping and the Pro variant are outside this test.
