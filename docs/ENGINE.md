# Android slicing engine investigation

## Decision

Keep the working preview independent of the slicer. No third-party slicer app, binary, networking layer or plugin loader has been integrated. The [desktop comparison baseline](https://github.com/OrcaSlicer/OrcaSlicer/tree/74449c731fb5ebcbb13dd950aa2016feef83a76c) is OrcaSlicer 2.5.4. Its PrintConfig defines physical and mixed rows, gradient range, curve, per-part mode and mixed sublayers. The preview decoder follows the reverse traversal and child ordering in [TriangleSelector](https://github.com/OrcaSlicer/OrcaSlicer/blob/74449c731fb5ebcbb13dd950aa2016feef83a76c/src/libslic3r/TriangleSelector.cpp#L1404).

## Reproducibility findings

- U1's pinned submodule fetch returned “not our ref” for `f3c6081993c9b7b7b704b22d0f15ec8019f3c5b3`. In the published recovery, colormix-topsurface and v2.3.3-android-m1 branches, PrintConfig.cpp lacked the native mixed, gradient and sublayer keys. A precompiled library cannot establish the required source provenance or compatibility.
- [OrcaStudio Android](https://github.com/BaIanced/OrcaStudio-Android/tree/f2dde7a946cf365bfc9025271c19ce50438d6ae4) pins upstream `4dc0120bb59e1c38afa74cbd604cfc3a7ebab072` (2.6.0-dev). Its configuration does include gradient fields. That is a prerequisite only. No slice comparison was performed.
- In a separate clean 2.5.4 tree, sequentially applying the Android port's numbered src-orca patches with `git apply --ignore-space-change` succeeded for 01, 03, 04, 06–09 and 11. Patches 02, 05, 10 and 12–14 failed, affecting paint edges, STEP, Clipper and G-code processing. Continuing after a rejected patch only measures textual fit. An [earlier snapshot](https://github.com/BaIanced/OrcaStudio-Android/tree/9f4a5a918e6ddfde2e1e44e42964cc06a0a96eb7) also rejected 02 and 05 out of its six patches.
- OrcaStudio's complete build uses Linux with NDK 28.2.13676358, a dependency superbuild, code generation, a Python plugin host and a Bambu networking bridge. Its app can check for updates. Pulling in that entire build would expand the runtime and communication surface. Only source inspection and patch trials have been done.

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

## Next build experiment

1. Use an isolated Linux build environment and pin the reviewed sources and hashes. Audit transitive download and build steps before executing. Target the geometry and slicing libraries only. Omit update checks, Bambu networking, plugin execution, STEP and editing patches unrelated to 3MF.
2. Start with the port's matching upstream revision as a candidate and compare with 2.5.4. Test a tiny, generated single-tool mesh with a trusted target configuration. Return progress, cancellation and output to app-private storage. Keep the raw untrusted input outside the slicing boundary.
3. Exercise four solids, an unused row, fixed mixes, per-part gradients and multipart plates. Compare real toolpaths by height, physical tool, color location and extrusion. Check print start, temperature, purge, tower, end and configuration block against the desktop baseline. Keep printing disabled until reviewed.
4. Record ARM64 peak memory, slice time, cancellation, repeated imports and thermal behavior. Revisit optional remote slicing only after on-device measurements.

The 3D preview slider clips rendered triangles. Section mode computes mesh intersections and optional estimated wall centers. Neither view establishes printability.
