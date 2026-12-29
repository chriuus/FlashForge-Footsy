# Printer profile

`app/src/main/assets/creator-target.json` holds the settings that every slice starts from. It is generated and contains no personal settings.

- **Source.** OrcaSlicer's own Creator 5 machine, process and filament files (AGPL-3.0), at the revision the engine is built from, `4dc0120bb59e1c38afa74cbd604cfc3a7ebab072`.
- **Changes.** [profile.json](../../engine/profile.json) lists every change. Most only spell a value the way Orca writes it in a project, or fill in a value that Orca adds itself. The ones that affect printing follow OpenCreator's [slicer settings](https://opencreatorcfw.github.io/getting-started/slicer-config/settings/) and [machine G-code](https://opencreatorcfw.github.io/getting-started/slicer-config/machine-gcode/): Moonraker as host, no arcs, object labels, the settings block at the end of the file, layer reporting, and no movement in the start and end code.
- **Brands.** Orca's PLA and PETG profiles for this printer, reduced to a fixed list of numbers such as temperature, flow and fan. Profiles outside the limits of the [safety check](SAFETY.md) are left out.

On 2026-12-28 the generated file matched the profile that Footsy had used until then in every setting.

To generate it again from the OrcaSlicer checkout in the [engine guide](../../engine/README.md):

```bash
python3 -B engine/make_profile.py private/orca/upstream app/src/main/assets/creator-target.json
```

Read the difference before you commit it. A changed profile needs new slicing tests and a supervised print.
