# Away from home: the options and the test plan

Looked at on 2026-12-29. Only the home server way is in use. **Tailscale has not been tried on a printer with OpenCreator yet.**

## The options

| | Needs | Video | Cost |
| --- | --- | --- | --- |
| **Printer only** | Tailscale on the printer | A picture about every second | Free |
| **Home device** | Anything that stays on and shares the home network through Tailscale: a computer, a small board, an [Apple TV](https://tailscale.com/kb/1280/appletv) | Full | Free |
| **OctoEverywhere** | Its [preview plugin](https://github.com/KidCe/opencreator-octoeverywhere) and an account | See below | [Paid plan](https://octoeverywhere.com/supporter), because the free one doesn't let other apps in |

The first two can work together: the printer answers by itself, and video gets better whenever the home device is on.

OctoEverywhere listed these limits on that day: 20 seconds of video at a time on the free plan, 2 minutes with Supporter Perks ($4.99 a month) and no limit with Elite ($9.99). Its documentation doesn't promise end-to-end encryption. Footsy would need its [App Connection](https://docs.octoeverywhere.com/app-connections/overview/) sign-in. Build it only if people ask for it.

A relay of our own needs a program on every printer, pairing, encryption and somebody who runs it for years. Not planned.

## Why the printer can't send full video

- The camera sends 1280x720 at 29 pictures a second, which is about 32 Mbit/s or 1.1 Mbit for each picture (measured).
- Tailscale has no fast encryption code for 32-bit MIPS, the printer's kind of processor. Reports from routers of that kind, with the processor fully busy: [2 to 3 Mbit/s and about 10 Mbit/s](https://github.com/tailscale/tailscale/issues/17915), and [20 Mbit/s](https://github.com/tailscale/tailscale/issues/10524).
- At 10 Mbit/s that is about 9 pictures a second with a processor core at its limit. That is an estimate. Stage 2 measures it.
- [OpenCreator](https://github.com/FlashForge-C5-Modding-Group/opencreator-fs/blob/main/config-docs/CREATOR5_CPU_PRIORITY.md) had prints stop after tool changes because movement commands came a few milliseconds late, with the camera as one cause. It fixed that, but a busy processor stays a risk to a print. **Full video through the printer's own Tailscale is therefore off the table during a print.**

## What fits already

- OpenCreator includes Entware, which offers Tailscale 1.104.4 for this processor (18 MB to download, 55 MB installed).
- The stock kernel has no TUN device, so Tailscale runs in userspace mode. The [community guide](https://github.com/FlashForge-C5-Modding-Group/Creator-5-Mods/tree/main/Intermediate/Tailscale%20Remote%20Access) did that on a stock-based Creator 5. SSH, web page, Moonraker and camera all answered.
- In that mode connections reach Moonraker from the printer itself (127.0.0.1), which OpenCreator trusts. No change to `moonraker.conf`. The other side of that: **everybody in the Tailscale network controls the printer without a password.** OpenCreator leaves Tailscale's addresses out of its trusted list on purpose.
- OpenCreator runs Klipper on core 0 with the highest priority. Tailscale belongs on core 1 with the lowest.
- Footsy accepts Tailscale addresses (100.64.0.0/10).

Printers with 256 MB have under 90 MB free during a paused print, and running out can stop a print. They stay out until somebody has measured one.

## Test plan

Test on a 512 MB printer. The owner types everything that changes the printer. Stages 1 and 2 need it **idle, with cold heaters and no job waiting**.

### Stage 1: install, without starting at boot

Change the default SSH password first (`passwd opencreator`). Then, over SSH:

```sh
grep MemTotal /proc/meminfo; ls /dev/net/tun; command -v taskset nice
opkg update && opkg install tailscale
/opt/etc/init.d/S06tailscaled stop; chmod -x /opt/etc/init.d/S06tailscaled
```

The last line keeps it from starting by itself, so turning the printer off and on ends the test. Never run `opkg upgrade`, which would also replace packages that OpenCreator uses.

Start it with the lowest priority, on core 1, and first in line if memory runs out:

```sh
mkdir -p /opt/var/lib/tailscale
(echo 900 > /proc/self/oom_score_adj; exec nohup nice -n 19 taskset -c 1 env GOMAXPROCS=1 GOMEMLIMIT=64MiB tailscaled --tun=userspace-networking --no-logs-no-support --state=/opt/var/tailscaled.state --statedir=/opt/var/lib/tailscale) >/dev/null 2>&1 &
tailscale up --hostname=creator5 --accept-dns=false
```

The owner opens the link it prints and signs in. `tailscale ip -4` shows the new address.

### Stage 2: measure while idle

1. Memory and processor load before, after, and while something is connected.
2. Status, spools and history in Footsy through the new address, with the phone's Wi-Fi off.
3. One picture a second for five minutes.
4. Full video for 30 seconds, only to learn the real speed.
5. A small sliced file, sent without starting it.

Go on only if at least 250 MB stay free, core 0 rises by less than 5 points in step 3, and nothing new appears in `printer.log`.

### Stage 3: one small print

A short print with at least ten tool changes and somebody next to it. Read the status only, then add one picture a second. **Stop Tailscale at any "Timer too close", "too far in past", lost connection or visible flaw.** One good print doesn't prove it safe. Use it for a week of normal prints before anybody else is told to install it.

### Stage 4: keep it

Package it as a small OpenCreator plugin with a `service` startup item and `"memory_mb": 512`, so that it starts at boot, shows up in `oc-plugin list` and can be removed cleanly. Turn off [key expiry](https://tailscale.com/kb/1028/key-expiry) for the printer, or it drops out after 180 days. Offer it to the OpenCreator team once it has proven itself.

### Undo

```sh
tailscale logout; killall tailscaled
opkg remove tailscale; rm -rf /opt/var/tailscaled.state /opt/var/lib/tailscale
```

Then remove the printer on Tailscale's Machines page.

## What Footsy needs

1. **Light pictures.** On an address in 100.64.0.0/10, read one still picture a second and never open the stream. This has to come first: today Footsy would ask for full video.
2. **Two addresses.** Home address first, the printer's Tailscale address when home doesn't answer. Through the Tailscale address video would be slow even in the same room. Both have to be the same printer before Footsy sends anything.
3. **A choice in "Use it away from home":** "Just the printer" or "With a device at home", each with its own steps and check.
4. **SETUP.md** once stage 4 is done.
