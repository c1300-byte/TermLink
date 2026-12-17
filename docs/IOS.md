# TermLink — the iPhone and iPad app

TermLink is the iOS client of Roku Terminal (same host server, same protocol).

The `ios/` folder contains a native SwiftUI/UIKit app that connects to the same host server
as the Roku app (no server changes needed). It is built and installed from **Linux** with
[xtool](https://github.com/xtool-org/xtool), an open-source (MIT) Xcode replacement.

**Status:** compiles with xtool on Linux (owner's machine, 2026-12-15); not yet tested on a device.

## What it does
* Finds computers on your Wi-Fi automatically (refresh every 30 s; offline ones disappear),
  saved computers with several connection profiles, a confirmation screen before connecting.
* Encrypted connection (secure WebSocket, the server's certificate pinned), pairing password
  for remote computers, remembered pairing tokens (stored in the iOS Keychain), optional
  unencrypted mode with warnings.
* Real terminal output (colours, vim, nano…) drawn from the server's screen frames.
* Tabs, renaming, split screen (two terminals side by side — best on iPad or in landscape),
  scrollback by dragging, keybind panel with editor, notifications (10 s / 30 s, tap to dismiss),
  disconnect with graceful shutdown, "Connection lost" screen with a manual **Reconnect**.
* **Keyboards:** the iOS on-screen keyboard plus a key bar (Esc, Tab, Ctrl, Alt, arrows, symbols,
  Paste, Keys); **hardware keyboards** — Bluetooth keyboards on iPhone/iPad and USB keyboards on
  iPads with USB-C (and Lightning with an adapter): Ctrl and Option (= Alt) combinations, arrows
  with key repeat, Esc, Tab, Home/End, PgUp/PgDn, F1–F12. ⌘ shortcuts stay with iOS.
* Clipboard from the computer (`roku-terminal-server clip …`, OSC 52) → **Paste** in the key bar.

### Differences from the Roku app
| | Roku | iOS |
|---|---|---|
| Discovery | UDP broadcast + announcements | unicast probe to every address of the Wi-Fi subnet (≤ 1024). iOS blocks broadcast unless Apple grants a special multicast entitlement, which free accounts cannot get. Announcements from the server are therefore not received; probing every 30 s gives the same result. |
| Encrypted fallback | HTTPS long-poll if no WebSocket | not needed (iOS always has secure WebSockets) |
| Keyboard | custom on-screen keyboard, phone-app keyboard | iOS keyboard + key bar + hardware keyboards |
| Split-screen input | remote vs phone keyboard | all input goes to the active pane (tap a pane to activate it) |

## Install from Linux with xtool

You need: a Linux PC (x86-64 or ARM64), a USB cable, the iPhone/iPad, and an Apple ID
(a free one works; see the limits below).

1. **Install the prerequisites** (per xtool's Linux guide): the **Swift 6.3 toolchain or newer**
   from swift.org, and **usbmuxd** (`sudo apt install usbmuxd` on Debian/Ubuntu).
2. **Install xtool** following its Linux installation guide (linked from the xtool README).
3. **Download Xcode** (`Xcode_xx.xip`) from Apple's developer download page with your Apple ID.
   xtool only extracts the iOS SDK from it; Xcode is not run.
4. **Set up xtool:** `xtool setup` — sign in with your Apple ID and give it the path of the `.xip`.
   Check with `xtool auth status` and `swift sdk list`.
5. **Prepare the device:** plug it in, tap **Trust** on the device, then enable
   *Settings › Privacy & Security › Developer Mode* (iOS 16+) and restart when asked.
   `xtool devices` should list it.
6. **Choose a unique bundle ID:** edit `ios/xtool.yml` and change `bundleID` (for example
   `org.termlink.app.yourname`). Free Apple IDs need an ID nobody else registered.
7. **Build and install:**
   ```sh
   cd ios
   xtool dev            # builds, signs and installs on the connected device, then launches it
   ```
   The first build takes a while (SDK modules are compiled once).
   To make an `.ipa` instead: `xtool dev build --ipa`, then `xtool install TermLink.ipa`
   (or install it with another sideloading tool such as Sideloader).
8. **First launch:** with a free account, iOS may require *Settings › General › VPN & Device
   Management › (your Apple ID) › Trust*. Allow **Local Network** access when the app asks —
   without it, discovery and connections to your computer fail.

### Apple account limits (general Apple policy, may change)
* Free Apple ID: apps installed this way stop launching after **7 days**; run `xtool dev` again to
  renew. A limited number of sideloaded apps per device.
* Paid Apple Developer Program: profiles last a year.

### Updating and removing
Update: `git pull` (or copy the new `ios/` folder) and run `xtool dev` again — saved computers and
pairings are kept. Remove: long-press the app icon › Remove App, or `xtool uninstall`.

## Reporting build errors
Run `xtool dev 2>&1 | tee build.log` and send the first errors from `build.log`.

## Code map
| File | Purpose |
|---|---|
| `Core/Crypto.swift` | SHA-256 fingerprints, HMAC proofs (CryptoKit), same as server/Roku |
| `Core/Store.swift` | saved computers/profiles, settings, keybinds (UserDefaults); pins, tokens, device id (Keychain); themes |
| `Core/Transport.swift` | secure WebSocket with CA pinning, plain TCP (Network.framework), HTTPS helpers |
| `Core/Discovery.swift` | subnet probe sweep, offline expiry, pings of saved profiles |
| `Core/Session.swift` | protocol state machine, auth/pairing, tabs/panes, frames, keep-alive, disconnects |
| `Views/TerminalView.swift` | UIKit terminal renderer, on-screen + hardware keyboard input, key bar |
| `Views/*.swift` | SwiftUI screens: computer list, confirmation, profile editor, terminal, keybinds, settings |
