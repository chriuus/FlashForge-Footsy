# Set up Footsy

Only steps 1 and 2 are needed to print. The rest is optional.

There is no ready-made app to download yet. Until then, build it with the [developer guide](dev/README.md).

## 1. Printer

1. Install OpenCreator with its [own instructions](https://opencreatorcfw.github.io/getting-started/installation-and-safety/). Make the backup it offers, because this replaces the stock firmware.
2. Connect the printer to your home network.
3. Set the color, material and, if you like, the brand of each spool on the printer's screen. Footsy uses them to choose toolheads and filament profiles.
4. Find the printer's IP address on its screen or in your router. Reserve that address in your router so it doesn't change.

Footsy uses what OpenCreator already includes. You don't need to install anything else on the printer.

## 2. Phone

1. Join the same network as the printer.
2. Open Footsy, tap **Connect** and enter the printer's IP address.
3. The home screen shows the printer and its four spools.

**If it doesn't connect:** open `http://PRINTER-IP` in the phone's browser. If that page doesn't open either, the phone can't reach the printer. Check the address, and that the phone isn't on a guest network. If Footsy says the printer refused to answer, add your network to `trusted_clients` in OpenCreator's Moonraker settings.

## 3. MakerWorld

Tap **Find models on MakerWorld** and sign in with your email address and password. Google and Facebook sign-in don't work inside other apps. On a model page, tap the arrow next to the green button and choose **Download 3MF**.

You can also download in your browser and open the file with Footsy.

## 4. Away from home (optional)

Footsy has no cloud service. A VPN lets your phone reach your home network from anywhere. These steps use Tailscale.

1. Install Tailscale on a computer at home that stays on, and on your phone. Sign in to the same account on both.
2. On that computer, share your home network as a [subnet route](https://tailscale.com/kb/1019/subnets), then approve the route in the Tailscale admin page.
3. Turn off Wi-Fi on the phone, turn on Tailscale and open Footsy. Keep using the printer's normal home address.

The computer only passes the connection along. It doesn't need Footsy, a slicer or Fluidd, but it has to be on and awake.

> [!WARNING]
> Never open the printer's ports to the internet in your router. Anyone who finds them could control your printer. Footsy refuses public addresses.

## 5. Failure alerts (optional)

The [Creator 5 AI](https://github.com/FlashForge-C5-Modding-Group/c5-ai) plugin watches the camera and sends the alerts. Footsy only shows its result.

1. Connect to the printer [over SSH](https://opencreatorcfw.github.io/getting-started/installer/root-login/) and run:

   ```sh
   oc-plugin install https://github.com/FlashForge-C5-Modding-Group/c5-ai.git
   ```

2. Install [ntfy](https://ntfy.sh) on your phone and subscribe to a topic. Choose a long, random name, because anyone who knows it can read your alerts.
3. Open `http://PRINTER-IP:7180` and add `ntfy://YOUR-TOPIC` under **Notifications**.

The first address installs a helper called Apprise on the printer, about 23 MB. If your printer has 256 MB of memory, the plugin's authors recommend running [Apprise on another computer](https://github.com/caronc/apprise-api) instead.

The plugin can miss failures and give false alarms. It is not a safety device.

## Which part does what

| Part | Runs on | Port | Needed for |
| --- | --- | --- | --- |
| Moonraker, part of OpenCreator | Printer | 7125 | Status, spools, sending and controlling prints |
| Camera, part of OpenCreator | Printer | 8080 or 80 | Live video |
| Creator 5 AI | Printer | 7180 | Failure detection |
| ntfy | Phone | | Failure alerts |
| Tailscale | Phone and a home computer | | Use away from home |
| Fluidd, part of OpenCreator | Printer | 80 | Not used by Footsy. Handy in a browser. |
