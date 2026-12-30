<p align="center"><img src="docs/icon.svg" alt="Footsy icon: a smiling nozzle with two feet" width="120"></p>

<h1 align="center">FlashForge Footsy</h1>

<p align="center"><b>Find it on MakerWorld, open it in Footsy, print it on your Creator 5.</b></p>

Footsy is an Android app for Flashforge Creator 5 owners who run [OpenCreator](https://opencreatorcfw.github.io/) firmware. It finds, slices, sends and watches prints from your phone. You don't need a PC to slice.

<p align="center">
<img src="docs/images/home.png" alt="Home screen during a print, with progress, controls, temperatures and spools" width="160" align="top">
<img src="docs/images/camera.png" alt="Live camera picture during a print, with pause and full screen buttons" width="160" align="top">
<img src="docs/images/model.png" alt="A sliced four-color model, ready to send" width="160" align="top">
<img src="docs/images/colors.png" alt="A seven-color model matched to four spools" width="160" align="top">
<img src="docs/images/layers.png" alt="The sliced layers of the model" width="160" align="top">
</p>

> [!IMPORTANT]
> **There is no public download yet.** You can [build Footsy yourself](docs/dev/README.md#build-footsy). An installable version is planned on this page.

## What it does

- **MakerWorld inside the app.** Switch between MakerWorld and your printer at the bottom of the screen. Download a 3MF and it opens on the plate. Other Bambu Studio and OrcaSlicer 3MF files work too.
- **Matches your spools.** Footsy reads what is loaded on the printer and puts each color on the right toolhead.
- **More than four colors.** Extra colors are mixed from your spools or combined with a similar one. You see the result before you slice.
- **Slices on the phone with OrcaSlicer.** Choose quality, build plate, infill, walls, supports and brim, then look through the real layers.
- **Fits your plate.** Move, turn, resize, copy or leave out models. Plates made for larger printers are rearranged.
- **Shows the camera.** Live video on the home screen or full screen.
- **Controls the print.** Pause, cancel, skip a failed part, speed, flow, temperatures, part fan and light.
- **Switches the nozzle wiper.** Turn OpenCreator's wipe after each purge on or off. Footsy shows which [printed part](https://makerworld.com/en/models/3756397-opencreator-creator-5-5-pro-poop-bucket) it needs and how to test it.
- **Helps when a spool runs out.** You get an alert, then load new filament or continue with another tool from your phone.
- **Tells you when it's done.** Get an alert when a print is finished, paused or stopped with a problem, also while Footsy is closed.
- **Records timelapses.** The printer makes the video. Watch it in the print history and save it to your phone.
- **Prints again.** The print history shows past prints with picture and result. Footsy can start its own files again without slicing, after checking the file and the spools.
- **Shows failure detection** from the Creator 5 AI plugin, if you use it.

## What you need

| | What | Why |
| --- | --- | --- |
| **Required** | Creator 5 with [OpenCreator firmware](https://opencreatorcfw.github.io/getting-started/installation-and-safety/) | Footsy doesn't work with the stock firmware. The Creator 5 Pro has not been tested. |
| **Required** | Android 9 or later | Slicing needs a 64-bit ARM phone with Android 10 or later. |
| **Required** | Phone and printer on the same network | Or connected through a VPN, see below. |
| For downloads | MakerWorld account with an email sign-in | Google and Facebook block signing in inside other apps. |
| Optional | A VPN such as [Tailscale](https://tailscale.com/kb/1019/subnets) and a computer that stays on at home | Use Footsy away from home. |
| Optional | [Creator 5 AI](https://github.com/FlashForge-C5-Modding-Group/c5-ai) plugin and the [ntfy](https://ntfy.sh) app | Alerts on your phone when a print looks wrong. |

You do **not** need Fluidd, Bambu Studio, OrcaSlicer on a PC, or a server at home. Footsy prints PLA and PETG with 0.4 mm nozzles.

For print alerts, start the print with Footsy or open Footsy once while it prints. A sleeping phone can tell you a few minutes late. To save battery it doesn't look all the time.

**[Set it up step by step](docs/SETUP.md)**, also for a [second phone](docs/SETUP.md#5-another-phone-optional)

## Your first print

1. Set the color and material of each spool on the printer's screen.
2. Tap **Connect** in Footsy and enter the printer's IP address.
3. Tap **MakerWorld** at the bottom to find a model, or **Open a model** for a file on your phone.
4. Check the spools, then tap **Slice**.
5. Tap **Send to printer**, then **Start print**. Footsy asks you to confirm that the bed is empty.

Stay near the printer for your first prints.

## Safety and privacy

OrcaSlicer creates the print paths, and OpenCreator handles homing, tool changes and parking. Footsy checks every line of a sliced file against known commands and limits before you can send it. Nothing starts without your tap. This is an extra check, not a guarantee.

Footsy has no ads, tracking or account of its own. It talks only to your printer, and to MakerWorld when you open it. See [security and privacy](SECURITY.md).

## Known limits

- In prints with several tools, a changed speed or flow goes back to 100% at the next tool change.
- A part with a tool change inside it can't be skipped.
- Footsy doesn't check whether enough filament is left on a spool.
- Alerts about a print that looks wrong come only from the Creator 5 AI plugin while Footsy is closed.

## Help and development

Found a problem? [Open an issue](https://github.com/chriuus/FlashForge-Footsy/issues) with your phone model, Android version and OpenCreator version. Leave out addresses, serial numbers and private models.

Footsy is a hobby project, shared as it is. There is no promise of support, and not every issue or suggested change will get an answer or a review. You are welcome to make your own version under the license below.

To build or change Footsy, see the [developer guide](docs/dev/README.md) and [contributing](CONTRIBUTING.md).

## License and credits

Footsy is free software under the [GNU AGPL, version 3 or later](LICENSE). You may use, change and share it. If you share a changed version, even a paid one, you must keep the credits and offer its full source code under the same license.

It builds on OrcaSlicer, OrcaStudio Android, FF-3MF-Converter and others. See [credits and the note on Footsy's name](CREDITS.md).

Footsy is an independent community project. It is not affiliated with or endorsed by Flashforge, Bambu Lab, MakerWorld, OrcaSlicer or the OpenCreator team.
