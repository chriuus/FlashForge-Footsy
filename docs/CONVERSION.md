# Creator 5 conversion in 0.5

## Using a local build

Open a trusted editable Bambu 3MF. The four spools under the model are what to load. **More options** lists every color. Tool 1 corresponds to T0, through Tool 4 corresponding to T3. Tap a spool to change its color or swap two tools. Tap a color to choose the spool or mix that prints it. Tap **Creator 5 project copy** and wait for the saved filename. Open the new project from **Downloads/Footsy** in Orca and inspect the sliced result. Avoid overwriting the project colors with printer synchronization. Footsy can read the loaded spools from your printer.

**Matching the spools on the printer.** Files list their filaments in any order. Footsy reads the color and material on each tool from OpenCreator, or you enter them by hand. Enter the printer’s address once. Footsy then reads the spools again each time a file opens. It uses the spool that each T number is mapped to in OpenCreator, which can differ from the toolhead order. A spool of another material is never matched to a color, and the screen names it. Reading only sends status requests and changes nothing on the printer. Every file opened after that puts its spools on the tools that already hold a similar color, and the screen says which spools are ready, which are only similar and which to load. Paint, supports, features and mixes follow the move. **Spool set** with **What’s on my printer** matches all colors to exactly those spools instead.

The first list is for tool routing. The source inspector below it includes unused physical rows and virtual colors. Whole-project conversion keeps every recipe and its dependencies, drops unreferenced physical definitions, and rewrites paint, object, part, support, feature, component and plate references. It rejects more than four required physical tools or 32 retained paint rows. Each physical color is written on the row that matches its chosen tool, so row 3 is Tool 3 and T2. Paint, recipes, supports and feature references move with it. A skipped tool number gets an unused gray row, which counts toward the 32-row limit. A virtual row's map entry follows its first component. The recipe ratios, curves and painted regions are unchanged.

**Why rows follow tools.** Orca's `GCodeWriter::toolchange` emits `T` plus the zero-based project row. It does not consult `filament_map`. Before 0.6.0 Footsy recorded the choice only in the maps, so a changed assignment had no effect on the G-code. Copies saved by earlier versions with a changed tool order must be saved again. Copies in the default order are unaffected.

### Separate plates

The buttons above the model switch between plates. A slice and a saved copy belong to the plate on screen. When all plates together need at most four colors, **All plates** saves them in one copy. Each selection remembers its assignments while the file stays open. Match the numbered tool to the actual loaded spool each time. Reuse of a head across plates may require changing spools.

Each plate copy retains its own build instances, dependent mesh resources, part settings and referenced mixes. It includes shared support and feature references, which may require additional tools. The writer rebases build and assembly instance positions to the first bed, compacts instance numbers and rewrites tool references. Local component transforms stay unchanged. A plate that needs more than four tools remains unavailable. The complete source palette appears under **Source file** even for a single-plate export.

**Scope.** Use a single material family per job, either PLA or PETG. The local choices are Generic PLA and Flashforge HS PETG. The standard four-head 0.4 mm Creator 5 is the only reviewed conversion target. Printer synchronization, automatic routing, OpenCreator Send, Pro presets and printing are absent. The public build does not ship a slicer library.

**More than four colors.** A plate that needs 5 to 32 physical colors of one material gets a suggested set of four. Footsy compares every combination by how well those four, alone or mixed, recreate all colors. The comparison uses color distance in OKLab weighted by visible surface, and the user can change it. Colors that differ in the file are kept apart where that costs little accuracy, so green does not quietly become yellow. **Best color from any spools** also considers common spools the model does not contain, and uses one only if it is a clear gain. Colors in different materials cannot share a tool.

**Mixed colors.** A mix is one of Orca's own mixed filament rows with two or three spools as components. Orca prints one whole layer from one spool, then the next, following the ratio. The estimate on screen uses the FilamentMixer model from OrcaSlicer, included under its MIT license. Real filament differs in tint and opacity, so expect some deviation. The estimate for a color is penalized for long patterns and for the share of its surface that is nearly horizontal. Supports use the main spool of a mix, because Orca prints supports with one filament. A color that belongs to an author's gradient stays on one spool. Author mixes are rewritten for the new spools. **Spool set** switches between the best set, the model's own colors, the printer's spools and cyan-magenta-yellow with black or white.

The matching was tuned on random palettes, not on one model: real PLA colors, free author colors and character-like sets, 5 to 9 colors each, at 0.08 to 0.30 mm. On palettes not used for tuning, mixing lowered the average estimated error per color from about 8 to 5 (CIEDE2000, which the matching itself does not use) compared with combining only. Keeping colors apart reduced pairs of different colors that ended up alike from 1.8% to 0.6%. These numbers compare estimates. They do not measure printed plastic.

**Layer height.** The copy keeps the file's height unless another is chosen. A file with layers under 0.08 mm, the profile’s minimum, is raised to 0.08 mm. A lower height raises the shell layer counts to keep their thickness. It also adds layers, tool changes and tower material. The tower gets deeper too. When the usual 28 mm wide tower does not fit, Footsy tries 35, 45 and 60 mm, which are less deep. If none fits, it says so.

**Supports and brim.** By default both follow the file. A choice sets only Orca’s own options (`enable_support`, `support_type`, `support_style`, `support_on_build_plate_only`, `brim_type`, `brim_width`) for the project and drops the same options from single objects and parts, so nothing in the file undoes it. Painted supports in the file still count when supports are on. The prime tower keeps the brim width as extra distance, and 6 mm more with supports when the plate has room, because supports can stand outside the model.

**Layout.** The writer uses the saved project transforms plus any moves from the plate view. Models that are turned off, by the author or in Footsy, are left out together with colors only they need. Turning a model on or off matches the colors again. The bin preview does not modify the export. A tower that was dragged stays where it was put when that spot is clear. The tower is sized with Orca’s own estimate plus a margin, including its cone and brim, and placed in the nearest free spot that clears the model’s outline from above. Projects whose author enabled mixed sublayers keep a deeper reserve because Orca’s estimate does not cover them. A multi-tool project uses the target tower with zero rotation. Verify the actual sliced envelope, exclusions and tool clearances. A layout outside the 256 mm target, unpopulated plates, unsupported geometry or a multi-plate source with different bed dimensions can prevent whole-project export. Complex modifier semantics, per-plate overrides, assembly metadata, variable layers and arbitrary third-party extensions have not been verified. Unsupported metadata is omitted. Names are generalized and extra files are dropped. Keep the original project.

### Large projects

Preview reads up to six million source triangles and 3.5 million vertices across a project, subject to the 128 MiB archive and 512 MiB XML budgets. Paint subdivision and repeated instances can increase the preview count. The expanded limit is device-dependent, up to five million triangles on one plate and ten million across plates. Import still parses all plates. Preview limits also gate conversion. No mesh simplification is applied to exports. Allow time for initial import and saving on detailed models.

A device test exercised five million repeated triangles through the buffer and paint expansion code. This measures capacity, not interactive frame rate. A separate two-plate test retained every vertex and triangle and sliced with one and four physical tools respectively in the offline Android Orca probe. The single-tool test G-code lacked explicit tool selection and nozzle heating commands. Treat probe output as diagnostic only. OpenCreator [documents](https://opencreatorcfw.github.io/reference/print-workflow/print-start/) this case. With no heating line it uses `nozzle_temperature_initial_layer` from the configuration block, and with no T line it uses the first tool with filament used. The generated files contain both fields. This has not been tested on a printer. The printer's own AFC lane map can still redirect a T number.

## Private developer setup

The standard repository build provides the inspector. Use a separately reviewed, resolved local OpenCreator profile set in the [FF-3MF-Converter](https://github.com/GhsVilela/FF-3MF-Converter) directory structure. A stock upstream checkout may lack the customized target. Footsy's process filtering, reverse-nibble paint translation, recipe routing and tower rules adapt the AGPL desktop converter approach. Review all machine scripts and filament values before packing. The packer is not a trust verifier.

From the repository root, create the ignored private/creator-assets directory, then run the following with the local profiles directory as PROFILES.

```bash
python3 -B engine/pack_target.py "$PROFILES" private/creator-assets/creator-target.json "$ORCA/resources/profiles"
./gradlew --offline -PlocalCreator=true assembleDebug assembleDebugAndroidTest testDebugUnitTest lintDebug
```

Add `-PlocalSlicer=true` to include the [locally built engine](../engine/README.md) and show **Slice plate** on ARM64 devices with Android 10 or later.

`$ORCA` is a checkout of the OrcaSlicer revision that the engine is built from. This optional argument adds Orca’s PLA and PETG brand profiles for the Creator 5. The packer copies only a fixed list of numeric settings, such as temperature, flow and fan, and skips profiles outside the limits of the safety check. G-code, retraction and purge settings stay with the reviewed profile.

**Filament per tool.** Every project row takes the profile of its tool. `filament_self_index` must name the filament of each column. Without it Orca silently uses the first column for all tools. `filament_printable` is 15 for every row, because Orca’s own brand presets allow only two tools and stop with a nozzle error.

The packer requires a new output file. Keep this directory limited to the one JSON file. The opt-in debug APK embeds its contents. Do not publish private builds or local profile data. Android 10 or later is required for the Downloads write path. The source and output are distinct, and an input change since opening requires reopening. The file provider controls its own storage. Choose local files to stay offline.

The separate [instrumentation build](../engine/README.md) accepts a private conversion job over USB. Use `python3 -B engine/convert_fixture.py SOURCE TARGET_JSON NEW_OUTPUT --serial "$ANDROID_SERIAL"`. Inspect the result independently before any engine test. The native test is separate from the conversion operation.

## Evidence

Two original painted Bambu projects were converted on ARM64. The first removed one unused physical row and retained four physical colors, three mixes and two gradient curves. The second retained four physical colors and 28 mixed definitions. All 657,292 triangles, including the remapped paint strings, matched the corresponding local desktop conversions. Vertex coordinates matched the sources. The final project-specific preset names avoid selecting two-tool system defaults on desktop. The second project preserves the author's build-plate-only support setting, which differed in the prior desktop conversion.

| Fixture | Conversion including inspection | Native slice | Layers | Tool commands |
| --- | ---: | ---: | ---: | ---: |
| Three mixes | 12.35 s | 16.00 s | 371 | 1,007 |
| 28 mixes | 22.03 s | 89.47 s | 774 | 3,081 |

These are individual runs. The UI reuses the original inspection when saving. Reviewed outputs were transferred over USB for separate offline slicing tests. Both matched desktop 2.5.4 in layer heights, ordered physical tool commands, selected recipe fields and tower extrusion bounds. The smaller model differed in cross-tool ordering of background M104 requests. Each tool's temperature sequence matched. Aggregate per-tool, per-layer outer-wall area differences were 0.273% and 0.050%. See [measurement limitations](ENGINE.md). No printer connection or hardware test took place.

The offline emulator picker and save flow was tested with a 1↔4 swap. Only the tool maps and plate mapping changed. That check predates 0.6.0 and did not inspect the resulting G-code. An Android regression test verifies a new Downloads file, unchanged input, remapped support, mixed paint, local temperature, intentionally empty command fields and removal of synthetic untrusted commands. The JVM suite covers one to four physical tools, overflow, missing routes, recipe-only dependencies, extended paint, curves, process filtering and PETG defaults.
