# Footsy decision log

Keep this file current when a product decision changes. Move implemented features into the README only after verifying them. Document a changed decision here with its reason, alternatives considered and test evidence.

## What we agreed for the first release

| Decision | User experience and reason |
| --- | --- |
| Orca on Android | Build on OrcaStudio Android and upstream OrcaSlicer. Orca owns slicing, placement geometry and actual toolpaths. Use the current inspector to check imports against Orca. Keep the UI replaceable and compare renderers on the same devices. Section and wall estimates are frozen experiments. |
| Standalone Android | The phone imports, converts, slices, previews and controls the job. Benchmark on a recent high-performance Android device. A PC is optional infrastructure for secure remote access. Desktop slicing stays on hold until we measure real performance. |
| Creator family first | Support the standard OpenCreator Creator 5 with four 0.4 mm tools first. Verify the Pro independently, including its chamber controls. Keep the printer interface extensible for other Klipper machines. |
| Simple and Advanced | Simple mode starts from the author's profile, shows changes and offers a short route to the preview. Advanced exposes compatible Orca process, filament, placement and purge controls progressively. Both modes use one project and the same checks. |
| Signed-in MakerWorld | Use a browser-backed tab and Open / Share to Footsy. Keep the session in the browser. Test link handling and file handoff across Android browsers. Local files should work without an account. |
| Preserve the original | Edit a working copy. Save as a new project with a distinct name. Preserve undo and reset. Recoloring, editing recipes and adding text are future features. Keep the user's download available for comparison. |
| Slicing in a disposable process | Orca runs one job at a time in its own process with progress and cancel. A crash or low memory ends the job and leaves the project open. Results belong to one plate and tool choice and are marked stale when either changes. The app identity is shared, so this is containment, not a sandbox. |
| Rows follow tools | A color is written on the project row of its chosen tool because Orca derives T numbers from rows. Recording the choice only in filament_map had no effect. |
| Open development | Keep code and shareable fixtures in Git. Keep account data, machine addresses, private projects and signing material local. Maintain a separate desktop converter throughout. |

## The intended phone workflow

1. **Discover.** Browse, download the specific author profile, or open a saved file. Show all plates and preserve their arrangement. Choose a plate before calculating filament demand.
2. **Prepare.** Display a rotatable plate and a top-down placement view with the target printable area, exclusions and orientation. Drag an object or the tower, nudge precisely, undo, reset or auto-place. Keep multipart assemblies and their modifiers aligned. Show invalid areas and collisions before slicing.
3. **Choose purge behavior.** For a multi-tool job offer **Prime tower** or **Prime to bin**. Keep the tower movable and preserve valid placement. For bin mode verify firmware support and ask the user to confirm a fitted bucket. Explain the recommended wiper, show the per-change amount and estimate waste. Hide the tower only when the slicer is configured to omit it. Never silently switch modes to solve a collision. A single tool needs no tool-change purge.
4. **Match spools.** Show required physical colors separately from virtual colors. Suggest a one-to-one assignment by compatible material, color and available weight. Let the user choose another lane. Show physical head, color and material together. Keep correcting loaded spool metadata separate from changing a job assignment. Editing metadata cannot physically replace filament. Changing material requires a compatible preset and a fresh slice.
5. **Slice and inspect.** Show a real toolpath preview with layer slider, materials, first model extrusion, tower or bin, temperatures, time and per-spool consumption. Explain differences between initial priming and the first model color. Any edit affecting the toolpaths invalidates this preview. Block an unsupported mix and explain why.
6. **Confirm.** Refresh the printer state. Stop on changed spools or routing, incompatible tools, insufficient known inventory, missing plate, alarms or a busy printer. Require explicit approval of the final printer, plate and assignments. Never auto-start on download, share, reconnect or retry.
7. **Monitor.** Show progress, temperatures, camera and active tool. Integrate pause, resume and cancel with clear confirmation. Keep existing AI/ntfy alerts independent. Later add history and reprint with a new readiness check.

## Away from home

Plan for an authenticated private route, such as a VPN through an existing home server. Keep the same phone-side slicing path. Validate the actual connection, camera and authorization separately. Never publish an open Moonraker endpoint. Fetch camera and printer status before remote approval. A lost connection after upload requires reconciliation with the printer before offering another start. A notification never authorizes changing a job.

## Open questions

- Which OrcaStudio scene controls and renderer give the best interaction latency, memory use and mixed-color fidelity? Compare the same painted plates before replacing the viewer.

- Can the Android engine reproduce the desktop gradient and sublayer toolpaths within usable memory and time?
- Which exact OpenCreator releases support the required inventory edits, lane mapping and Notower options on each model?
- What remote connection and camera authentication should the first device integration support? Decide before implementing printer access.
- Which shareable machine profiles and brand assets can ship? Confirm licensing, public name and final application ID before a public release.
