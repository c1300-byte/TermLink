DISCLAIMER: Not all feture have been tested. I have only tested local network and the app running on a local network,
so if your using it from a seprate network, I don't if it works right.

# Roku Terminal — install guides

Roku Terminal lets you use the real terminals of your computer (bash, zsh, PowerShell, cmd…) from a
TV or a phone. One program runs on the computer (the **host server**); the apps only show the screen
and send your typing.

| Part | File you install | Guide |
|---|---|---|
| Host server (Windows 11 or Linux) | `roku-terminal-server.jar` | `1-START-THE-SERVER.md` (in the separate **Server-Start-Guide.zip**) |
| Roku TV app "Roku Terminal" | `RokuTerminal-Roku.zip` | [2-ROKU-TV-APP.md](2-ROKU-TV-APP.md) |
| iPhone / iPad app "TermLink" | the `ios` project folder (built with xtool) | [3-IPHONE-IPAD-APP.md](3-IPHONE-IPAD-APP.md) |
| Android app "TermLink" | `TermLink-Android.apk` | [4-ANDROID-APP.md](4-ANDROID-APP.md) |

**Start with the server** — every app needs it running on the computer you want to control. Its guide is in the separate Server-Start-Guide.zip.

## The basic idea
1. Start the server on your computer from a terminal window (see Server-Start-Guide.zip). Leave that window open.
2. Open the app on the TV or phone. Computers on the same Wi-Fi appear in the list by themselves.
3. Pick your computer, confirm, and a terminal opens.
4. Computers on your home network connect without a password. Computers reached from outside
   (a public IP address or VPN) ask once for the pairing password the server prints.

## License
Roku Terminal and TermLink are free software under the **GNU General Public License, version 3 or later**
(GPL-3.0-or-later). The full text is in [LICENSE.txt](LICENSE.txt). In short: you may use, study, share
and change the programs; if you give modified versions to others, you must share their source code
under the same license. There is no warranty.
