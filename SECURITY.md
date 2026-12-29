# Security and privacy

## What Footsy connects to

- **Your printer**, at the address you enter. Footsy accepts only home network and VPN addresses. The connection is not encrypted, so use a network you trust.
- **MakerWorld**, when you open it. You sign in on Bambu Lab's own page. Footsy doesn't read your password. **Sign out and clear MakerWorld** removes everything the site stored.

There are no ads, tracking or Footsy servers. The only Android permission is network access. Footsy also checks whether the Tailscale app is installed, to help you with use away from home.

## What stays on your phone

The printer's address, the last known spools and private copies of recent models. Hold a finger on a recent model to remove it. **Forget this printer** removes the printer.

## What Footsy can do to your printer

Each of these needs your tap: send or start a print, pause, resume, cancel, skip a part, and change speed, flow, nozzle and bed temperature, the part fan or the light. Temperatures stay within limits for PLA and PETG. Footsy never changes firmware or calibration.

Footsy checks every sliced file before it can be sent and refuses commands it doesn't know. This is a last line of defense and doesn't replace watching your print. The app has not had an independent security audit.

Anyone on your home network can already control an OpenCreator printer. Footsy doesn't change that. Never open the printer's ports to the internet.

## Report a problem

Don't post security problems in a public issue. Use **Report a vulnerability** on the repository's **Security** tab if it is shown. Otherwise open an issue that only asks for a private contact. Leave out addresses, serial numbers and passwords.

Every check and limit is described in the [technical safety notes](docs/dev/SAFETY.md).
