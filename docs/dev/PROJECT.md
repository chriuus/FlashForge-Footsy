# Footsy decision log

Keep this file current when a product decision changes. Describe a feature in the README only after verifying it. Document a changed decision here with its reason, alternatives considered and test evidence.

## The goal

Footsy is a replacement for Bambu Handy for people who run OpenCreator on a Creator 5 or Creator 5 Pro. It is a one-stop shop: find a model on MakerWorld, open it in Footsy and print it. Simple mode should feel like Handy. Advanced mode adds more of Orca and OpenCreator, including camera and failure detection. The conversion proven in the desktop converter, including complex color mixing, is a core part of the app. Models made for more colors or toolheads than the Creator 5 has must be handled intelligently, with the choices explained.

The interface is open to a full redesign. Nothing about the current screens is settled.

## Printer safety

A bad file can crash a nozzle and damage a printer. OpenCreator's team designed its start, tool change and end handling to prevent that, so Footsy stays inside it.

1. **Orca writes the toolpaths.** Footsy never writes, edits or reorders movement commands.
2. **OpenCreator runs the machine.** It owns [homing, leveling, nozzle height, purging, docking and parking](https://opencreatorcfw.github.io/reference/print-workflow/print-start/) and the [end of the print](https://opencreatorcfw.github.io/reference/print-workflow/stop-and-cancel/). Footsy adds none of these.
3. **Downloaded machine code is discarded.** Scripts, temperatures and machine limits in a MakerWorld file are replaced by the reviewed Creator 5 profile.
4. **Only known commands.** Before Footsy can send any file, it must check it against a list of allowed commands, the bed and height limits, and temperature and speed limits, and refuse anything else. Built as `GcodeCheck`: every slice is checked, and only one that passed can be sent.
5. **First prints are supervised** and small, with someone at the printer ready to stop it.
6. **Nothing starts on its own.** Every print needs explicit approval. Firmware settings and calibration are never changed.

Evidence on 2026-12-26: four phone slices (one color, four colors, and two painted mixed-color models) used exactly the same set of commands as desktop Orca 2.5.4 slices of matching projects. None contained homing, Z offset, calibration, firmware or lane-mapping commands. All moves stayed within the 256 mm volume, at or above the 0.2 mm first layer and at or below 500 mm/s, against a 600 mm/s profile limit. This checks commands and limits. It does not prove tool clearance or a safe print.

Evidence on 2026-12-27: the checker accepted 24 earlier OpenCreator slices from desktop and phone Orca, up to 8.3 million lines, including the owner’s three mask plates. It refused both slices made for the stock firmware, and every altered file in its tests, such as files with homing, Z offset, calibration, wrong heat, moves below finished layers or a missing end. It also found a real problem: with layers below the profile’s 0.08 mm minimum, Orca prints the tower one layer behind, so the nozzle dips 0.05 mm below finished models beside it. Conversion now raises such files to 0.08 mm, and prints layer by layer even when the author chose one object after another. Two rules follow what Orca really writes. A plain travel before the first height command is allowed, because Orca relies on the height where OpenCreator left the nozzle. A project with the author’s mixed sublayers may step back within the current layer, never below it.

**First print, prepared on 2026-12-27.** Two generated models were sliced on the phone with the owner’s loaded colors: one 25 mm black tile (3 min of printing, Tool 1 only) and eight small blocks with four spool colors and four mixes (37 min, 91 tool selections). Their start, tool-change and end commands have the same form as files from desktop Orca 2.5.4, apart from material values. A desktop slice of the same two projects was not possible, because no working desktop Orca was available. OpenCreator draws its purge line 10 mm from the models and does not know the tower. In the second model the tower is far from it, but that is not checked in general. Not printed yet.

**Filament brands.** OpenCreator’s lanes report `spool_vendor` and `material`, and the remaining weight. Footsy matches brand and exact type to Orca’s profiles and does not guess: SUNLU “PLA” stays generic, because Orca only has SUNLU PLA+ and special types. Verified on the phone on 2026-12-27: with SUNLU PLA+ on Tools 2 to 4, model extrusion on those tools rose by exactly the flow ratio (1.0 against 0.98), Tool 1 and the tower did not change, and a hotter test profile heated only its own tool.

## What we agreed for the first release

| Decision | User experience and reason |
| --- | --- |
| Orca on Android | Build on OrcaStudio Android and upstream OrcaSlicer. Orca owns slicing, placement geometry and actual toolpaths. Use the current inspector to check imports against Orca. Keep the UI replaceable and compare renderers on the same devices. Section and wall estimates are frozen experiments. |
| Standalone Android | The phone imports, converts, slices, previews and controls the job. Benchmark on a recent high-performance Android device. A PC is optional infrastructure for secure remote access. Desktop slicing stays on hold until we measure real performance. |
| Creator family first | Support the standard OpenCreator Creator 5 with four 0.4 mm tools first. Verify the Pro independently, including its chamber controls. Keep the printer interface extensible for other Klipper machines. |
| Simple and Advanced | Simple mode starts from the author's profile, shows changes and offers a short route to the preview. Advanced exposes compatible Orca process, filament, placement and purge controls progressively. Both modes use one project and the same checks. |
| Signed-in MakerWorld | Built: Footsy shows MakerWorld’s own mobile site in a tab next to the printer, and Download 3MF opens the model on the plate. The user signs in on Bambu Lab’s page with an email address. Google and Facebook refuse to sign people in inside other apps, so the normal browser with Open / Share to Footsy stays available. Local files work without an account. |
| Preserve the original | Edit a working copy. Save as a new project with a distinct name. Preserve undo and reset. Recoloring, editing recipes and adding text are future features. Keep the user's download available for comparison. |
| Slicing in a disposable process | Orca runs one job at a time in its own process with progress and cancel. A crash or low memory ends the job and leaves the project open. Results belong to one plate and tool choice and are marked stale when either changes. The app identity is shared, so this is containment, not a sandbox. |
| Too many colors | When a plate needs more physical colors than the printer has, offer both options: reassign a color to one that is already on a tool (merge), or recreate it as a mix of loaded colors. Suggest the closest match, show the result before slicing and let the user change it. Never reduce colors silently. Implemented for one material family. |
| Combined colors | Implemented for one material family. Source colors that share a tool become the same project row in paint, parts, supports and recipes, so Orca sees one filament. A recipe left with one color becomes a plain color. |
| First prints | On 2026-12-27 the owner printed the one-color test tile (“perfect”) and then eight blocks with four spools and four mixed colors, sent and started from the app. Mixing looked a little weak at 0.20 mm layers, as expected. |
| Mixed colors | Implemented with Orca’s mixed filaments and Orca’s pigment model. A source color can print as a repeating pattern of whole layers from two or three spools, for example two yellow and one red. Patterns are at most five layers and about 1.2 mm long. Spools do not have to be colors from the model. Colors with a lot of flat surface are not mixed, because a flat top shows one layer. Thin sublayers are never added by Footsy: a 20% share of a 0.2 mm layer is 0.04 mm, below the profile’s 0.08 mm minimum. |
| Layer height | A copy can use 0.08 to 0.28 mm layers instead of the file’s height, because thin layers blend better. Shell layer counts grow so the shells keep their thickness. The prime tower gets wider when it no longer fits. |
| Spool matching | Downloaded files list filaments in any order, so tools must follow the printer, not the file. Implemented under **My printer**. Footsy reads the lanes that OpenCreator’s filament system (AFC) reports, using the lane mapped to each T number, and refreshes them when a file opens. Colors can also be entered by hand. The owner approved this read-only contact. Verified on the owner’s Creator 5 on 2026-12-27: four spools with color and material. Before a print, the loaded spools are checked again. |
| Send and start | The owner chose upload plus a start that asks for confirmation every time. Implemented as two buttons on a slice that passed the safety check. Reason for keeping them apart: Fluidd’s arrow in the top bar uploads and starts at once, which surprised the owner on 2026-12-27. Tested against a pretend printer. |
| Weak connection | On 2026-12-27 a start failed after four seconds, the connection limit, before the command was sent. Footsy now tries to connect three times. The start command itself is still sent at most once. |
| Plates for larger printers | The owner packs one large plate for a larger printer and splits it for smaller printers. Footsy now does that on opening: move, pack again, then add plates, with a clear message for a part that cannot fit. |
| Plate picture | Shown in the start question, on the printer’s screen and on its web page, as with files from desktop Orca. The phone engine has no renderer for thumbnails, so Footsy draws the models with its plate view and writes them in Orca’s format. All other lines of the file stay the same. HappyScreen and Fluidd read it through Moonraker. Not yet seen on the real screen. |
| Supports and brim | The owner stopped a large mixed print because it lifted, and wants supports as a basic option. Both are choices on the model screen: as in the file, off, or a small set of Orca’s own settings (tree, tree from the plate only, normal; 5 or 10 mm brim). A choice also replaces the setting of single models in the file. Implemented and sliced on an ARM64 phone with one to four tools, the tower and mixed colors. Every slice passed the G-code check. Not printed yet. Reminding PLA users about enclosure heat is not built. |
| Screens | The owner asked for an intuitive, refined look instead of a developer screen. Home shows the printer and recent models. The model screen starts with the few choices most prints need, and **More options** opens the rest. Technical results sit behind **Details**. Light and dark follow the phone. |
| App ID and icon | `com.chriuus.footsy`, from a domain the owner has, chosen before anyone else installs the app, because Android treats another ID as another app. The icon is a walking nozzle, picked by the owner from four sketches. |
| Installable app | On 2026-12-28 the owner asked for one APK to send to another phone, with the same access. **Build Footsy.bat** makes it, signed with a key that only the owner has. The printer profile ships with the app, because it consists of Orca’s own files plus OpenCreator’s published settings. |
| Away from home, second phone | Footsy guides the user through Tailscale instead of building in a connection of its own, which would mean running a network service. Each person gets their own Tailscale sign-in. |
| Opening files | A 3MF can be opened from the browser’s download or shared to Footsy. Recent models stay as private copies. |
| Watching a print | Status, progress, time left, temperatures, spools and the camera while the app is open. The home screen and the full screen show the live stream, which stops when the app is left. The owner asked for pause and play, and for the video to pause by itself after about four minutes, like Handy and Flash Studio. A picture every three seconds, meant to spare the printer, looked broken to the owner next to Fluidd. |
| Pause, resume, cancel | Through Moonraker’s own print endpoints, so OpenCreator’s macros do the work. Footsy asks first, checks that the same file is still printing, and sends an order once. If the answer is lost, it reads the status instead of repeating. The owner paused and resumed a real print on 2026-12-28. Canceling from Footsy has only been tested with a pretend printer. |
| Skip a part | Klipper’s `EXCLUDE_OBJECT`, the command Fluidd uses. In Orca’s files for several tools, most tool changes happen inside a part’s turn (150 of 152 in one sample), where Klipper would drop the moves of the tool change too. OpenCreator documents nothing about that, so those parts can’t be skipped. Open: ask the OpenCreator team how a tool change behaves there. If it is unsafe, moving the labels around the tool change would make every part skippable. On 2026-12-28 the owner skipped a block of a five-block, one-color plate on a real Creator 5 and reported that it worked. |
| Speed and light | OpenCreator’s touchscreen sends `M220` for the speed and `SET_LED` for `chamber_led`, and Footsy sends the same. The speed has six steps from 50 to 150%. The owner asked for 150%. It can ask for more plastic than the filament’s flow limit, so the choice says so. Orca writes `M220 S100` before every tool change (151 times in one sample) and has no way to bring the old speed back on Klipper, so in such prints a changed speed lasts only until the next change. Open: leaving those lines out of the sliced file would keep the speed, but the prime tower and the filament moves of a tool change would then follow it too. Used on a real print on 2026-12-28. |
| Very detailed models | A plate with more triangles than the phone can show is simplified for the screen only. Orca gets every triangle. A 5.6 million triangle card that was refused before now opens. On the owner’s phone (Galaxy S25 Ultra, 2026-12-28) a made-up card of that size opened in under 10 seconds and sliced in just under 5 minutes, with about 1.1 GB of memory at the peak. |
| Plate editing | Standard Orca editing on the phone: select several objects and drag them together, turn, resize and copy them, undo and redo, and turn printing on or off per object. Edits reach the converted file and mark an earlier slice as out of date. Implemented. Models that are off are left out of the copy, including their colors. Turning is around the upright axis only: laying a model on another side, mirroring, stretching one direction and arranging on demand are not built. The warning compares the real outlines from above. |
| Flow, heat and fans | Modeled on HappyScreen, with Footsy’s own limits because OpenCreator’s are far wider (see [SAFETY](SAFETY.md)). Z offset and pressure advance are left out for now, as the owner asked. Klipper resets the flow at a tool change (`_handle_activate_extruder` in `gcode_move.py`). One value is chosen and sent once, instead of one command per tap. The owner used flow, nozzle, bed, fan and speed during a real print on 2026-12-28 and reported that all of them work. A changed part fan held for several minutes: that file sets the fan on only 16 of its 150 layers. |
| Build plate | The owner prints on a cool plate that has its PLA and PETG temperatures printed on it, and cool plates differ. So Footsy asks for those numbers instead of using Orca’s 35 °C. The plate belongs to the printer, so it is remembered for all models. |
| Print alerts | The owner asked for alerts with the app closed. Android allows a foreground service for this. There is no server and no account, so only a print that Footsy knows about is followed. A deeply sleeping phone lets it look only about every ten minutes, so the last ten minutes keep the phone awake enough for a look every 20 seconds. Tested on the emulator in forced deep sleep: the alert came 56 seconds after the end. |
| Filament runout | The owner asked for an alert with the choices of HappyScreen: load, or switch to another tool. Footsy reads the pause reason, the tool and the four filament switches, and sends OpenCreator’s own macros (`printer.filament.cfg`). The values were read from the owner’s printer during a real runout on 2026-12-29, and loading was watched there, started from HappyScreen. Loading and switching from Footsy have only been tested with a pretend printer. After that load the wheel sensor reported a clog, which Footsy shows only as a pause without the reason. |
| Timelapse | Uses the Moonraker Timelapse that OpenCreator installs, without head parking. The videos appear with their print in the history. Rendering on the printer takes minutes. |
| Shelved | On 2026-12-28 the owner set aside a warning for too little filament, a choice for faster prints, and keeping speed and flow through tool changes. Print speed stays as on HappyScreen. |
| Failure detection | Footsy reads the status of the Creator 5 AI plugin (port 7180) during a print and warns once when it raises an alarm. It never changes the plugin’s settings, including photo sharing. Its alarms with the app closed stay with the plugin and ntfy. |
| Rows follow tools | A color is written on the project row of its chosen tool because Orca derives T numbers from rows. Recording the choice only in filament_map had no effect. |
| Open development | Keep code and shareable fixtures in Git. Keep account data, machine addresses, private projects and signing material local. Maintain a separate desktop converter throughout. |

## Compared with Flash Studio and Bambu Handy

Looked at on the owner’s phone on 2026-12-27: Flash Studio 1.22.0 (its printer page was offline, because it needs the stock firmware) and Bambu Handy with a Bambu Lab printer.

| Feature | Flash Studio | Handy | Footsy |
| --- | --- | --- | --- |
| Pause, cancel, camera | Not seen, printer offline | Yes | Yes |
| Infill and wall count | Yes, with speed and strength bars | Not on the pages seen | Yes, also the pattern |
| Rotate, scale, copy a model | Yes | Copies only | Yes, turning flat on the bed only |
| Change a part’s color | Yes | In its 3D preview | By tool, not by part |
| Skip a failed part while printing | Yes, set before the print | Yes | Yes, except parts with a tool change inside |
| Flow, nozzle, bed and fan | Not seen | Not checked | Yes, nozzle and flow until the next tool change in prints with several tools |
| Timelapse | Yes | Yes, with a library | Yes, with its print in the history |
| Models built in | Own library | MakerWorld | Yes, downloads open on the plate |
| Print speed and light | Not seen | Yes | Yes, speed until the next tool change in prints with several tools |
| Print again, history | Not seen | Yes | Yes, from the printer’s own history. Only files sliced by Footsy can be started again |
| Queue | Not seen | Yes | No |
| Supports and brim | Yes | Not on the pages seen | Yes |
| Match loaded spools | Yes | Yes | Yes, also mixes colors |
| More than four colors | Not seen | Not seen | Yes |
| Real layer preview, any 3MF, no account | Not seen | Not seen | Yes |

Alerts with the app closed and timelapse are built. Neither has been used with the real printer yet.

## The intended phone workflow

1. **Discover.** Browse, download the specific author profile, or open a saved file. Show all plates and preserve their arrangement. Choose a plate before calculating filament demand.
2. **Prepare.** Display a rotatable plate and a top-down placement view with the target printable area, exclusions and orientation. Drag an object or the tower, nudge precisely, undo, reset or auto-place. Keep multipart assemblies and their modifiers aligned. Show invalid areas and collisions before slicing.
3. **Choose purge behavior.** For a multi-tool job offer **Prime tower** or **Prime to bin**. Keep the tower movable and preserve valid placement. For bin mode verify firmware support and ask the user to confirm a fitted bucket. Explain the recommended wiper, show the per-change amount and estimate waste. Hide the tower only when the slicer is configured to omit it. Never silently switch modes to solve a collision. A single tool needs no tool-change purge.
4. **Match spools.** Show required physical colors separately from virtual colors. Suggest a one-to-one assignment by compatible material, color and available weight. Let the user choose another lane. Show physical head, color and material together. Keep correcting loaded spool metadata separate from changing a job assignment. Editing metadata cannot physically replace filament. Changing material requires a compatible preset and a fresh slice.
5. **Slice and inspect.** Show a real toolpath preview with layer slider, materials, first model extrusion, tower or bin, temperatures, time and per-spool consumption. Explain differences between initial priming and the first model color. Any edit affecting the toolpaths invalidates this preview. Block an unsupported mix and explain why.
6. **Confirm.** Refresh the printer state. Stop on changed spools or routing, incompatible tools, insufficient known inventory, missing plate, alarms or a busy printer. Require explicit approval of the final printer, plate and assignments. Never auto-start on download, share, reconnect or retry.
7. **Monitor.** Show progress, temperatures, camera and active tool. Integrate pause, resume and cancel with clear confirmation. Keep existing AI/ntfy alerts independent. History and reprint with a new readiness check are built.

## Away from home

This works through a VPN. The owner used Footsy over a cell connection on 2026-12-28, with Tailscale on the phone and the printer’s home address, and the camera worked. Slicing stays on the phone. Never publish an open Moonraker endpoint. A lost connection after an upload requires checking the printer before offering another start. A notification never authorizes changing a job.

Ways without a computer at home, looked at on 2026-12-29. Nothing here is built or tried yet:

- **Tailscale on the printer itself.** Free for private use, encrypted from phone to printer, and the camera works too. A [community guide](https://github.com/FlashForge-C5-Modding-Group/Creator-5-Mods/tree/main/Intermediate/Tailscale%20Remote%20Access) did it on a Creator 5 with the stock firmware, through Entware and in userspace mode. Open: whether it runs under OpenCreator, and what it costs in memory and processor time during a print, above all on printers with 256 MB. Footsy already accepts Tailscale addresses.
- **OctoEverywhere.** There is an [independent plugin](https://github.com/KidCe/opencreator-octoeverywhere) for OpenCreator. Other apps may connect, with video, but only for printer owners who pay for its [Supporter Perks](https://docs.octoeverywhere.com/app-connections/overview/). Its documentation does not promise end-to-end encryption.
- **A relay of our own.** Small enough for the free plan of [Cloudflare Durable Objects](https://developers.cloudflare.com/durable-objects/platform/pricing/) without video. It needs a program on the printer, pairing, end-to-end encryption and somebody who runs it for years.

## Open questions

- Which OrcaStudio scene controls and renderer give the best interaction latency, memory use and mixed-color fidelity? Compare the same painted plates before replacing the viewer.

- Can the Android engine reproduce the desktop gradient and sublayer toolpaths within usable memory and time?
- Which exact OpenCreator releases support the required inventory edits, lane mapping and Notower options on each model?
