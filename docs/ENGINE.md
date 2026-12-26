# Android slicing engine investigation

## Decision

Keep the working preview independent of the slicer. No third-party slicer app, binary, networking layer or plugin loader has been integrated. The [desktop comparison baseline](https://github.com/OrcaSlicer/OrcaSlicer/tree/74449c731fb5ebcbb13dd950aa2016feef83a76c) is OrcaSlicer 2.5.4. Its PrintConfig defines physical and mixed rows, gradient range, curve, per-part mode and mixed sublayers. The preview decoder follows the reverse traversal and child ordering in [TriangleSelector](https://github.com/OrcaSlicer/OrcaSlicer/blob/74449c731fb5ebcbb13dd950aa2016feef83a76c/src/libslic3r/TriangleSelector.cpp#L1404).

## Reproducibility findings

- U1's pinned submodule fetch returned “not our ref” for `f3c6081993c9b7b7b704b22d0f15ec8019f3c5b3`. In the published recovery, colormix-topsurface and v2.3.3-android-m1 branches, PrintConfig.cpp lacked the native mixed, gradient and sublayer keys. A precompiled library cannot establish the required source provenance or compatibility.
- [OrcaStudio Android](https://github.com/BaIanced/OrcaStudio-Android/tree/f2dde7a946cf365bfc9025271c19ce50438d6ae4) pins upstream `4dc0120bb59e1c38afa74cbd604cfc3a7ebab072` (2.6.0-dev). Its configuration does include gradient fields. That is a prerequisite only. No slice comparison was performed.
- In a separate clean 2.5.4 tree, sequentially applying the Android port's numbered src-orca patches with `git apply --ignore-space-change` succeeded for 01, 03, 04, 06–09 and 11. Patches 02, 05, 10 and 12–14 failed, affecting paint edges, STEP, Clipper and G-code processing. Continuing after a rejected patch only measures textual fit. An [earlier snapshot](https://github.com/BaIanced/OrcaStudio-Android/tree/9f4a5a918e6ddfde2e1e44e42964cc06a0a96eb7) also rejected 02 and 05 out of its six patches.
- OrcaStudio's complete build uses Linux with NDK 28.2.13676358, a dependency superbuild, code generation, a Python plugin host and a Bambu networking bridge. Its app can check for updates. Pulling in that entire build would expand the runtime and communication surface. Only source inspection and patch trials have been done.

## Next build experiment

1. Use an isolated Linux build environment and pin the reviewed sources and hashes. Audit transitive download and build steps before executing. Target the geometry and slicing libraries only. Omit update checks, Bambu networking, plugin execution, STEP and editing patches unrelated to 3MF.
2. Start with the port's matching upstream revision as a candidate and compare with 2.5.4. Test a tiny, generated single-tool mesh with a trusted target configuration. Return progress, cancellation and output to app-private storage. Keep the raw untrusted input outside the slicing boundary.
3. Exercise four solids, an unused row, fixed mixes, per-part gradients and multipart plates. Compare real toolpaths by height, physical tool, color location and extrusion. Check print start, temperature, purge, tower, end and configuration block against the desktop baseline. Keep printing disabled until reviewed.
4. Record ARM64 peak memory, slice time, cancellation, repeated imports and thermal behavior. Revisit optional remote slicing only after on-device measurements.

The preview's height slider clips rendered triangles. It does not generate toolpaths or prove a printable result.
