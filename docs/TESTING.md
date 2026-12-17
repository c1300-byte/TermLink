# Testing

## What has been tested (development environment, 2026-12-14)

Environment: Linux x86-64 (Ubuntu 24.04 userland, 2 CPU cores), OpenJDK 21, bash 5, vim, nano.
**No Roku TV and no Windows computer were available.**

### Automated host tests — `python3 tools/e2e_test.py` — 30/30 passed
Real servers, real shells and programs in real PTYs, driven over the real protocol:

| Area | Checks |
|---|---|
| Discovery | UDP probe answered (ping ~0.6 ms loopback) |
| Transports | secure WebSocket (with pinned CA + host-name check), HTTPS long-poll, plain TCP |
| Terminal | run commands, resize → `stty size`, history (Up), Backspace, Ctrl+C, 16/256/true colors, bold |
| Tabs | independent cwd and environment; programs keep running in hidden tabs |
| Scrollback | host-side history view |
| Full-screen | vim (insert, Escape, arrows in application mode, `:wq` → file content exact), nano (Ctrl+O, Ctrl+X → file exact) |
| Clipboard | OSC 52 from a program; CLI `clip` |
| Admin | `status`, `devices`, `revoke` (immediate disconnect + block), `password --regenerate` |
| Isolation | `kill -9` of one shell leaves the others working |
| Limits | `sessions.max` enforced with an explanation |
| Disconnects | `bye` closes everything gracefully (background jobs gone); abrupt socket loss closes that TV's terminals, no restore |
| Security | `encryption=required` refuses plain TCP; remote first contact verifies the CA with the password MAC (wrong password detected); wrong pairing password rejected; pairing yields a token; token reconnect works after password regeneration; repeated failures block the address |
| Versions | protocol major mismatch → warning, connection continues |

### Roku client checks
* `bsc` (BrighterScript 0.73.9) validation of every BrightScript/XML file: **0 errors**.
* BrightScript unit tests (`roku/tests/UtilTests.brs`, brs-engine): **19/19 passed**, including
  HMAC pairing proofs and certificate fingerprints that match the Java server byte for byte.
* UI in the brs-engine simulator (1280×720), driven by ECP key presses: computer list, profile
  editor, on-screen keyboard (field and terminal mode), keybind panel, main menu, notifications,
  connection progress dialog.
* Terminal rendering in the simulator using **frames recorded from the real server**
  (`tools/record_frames.py` + a test-only replay task): shell prompt colors, `ls --color`, 256-color
  palette, bold/underline/inverse/dim/strike, true color, DEC box drawing, cursor, and vim with
  syntax highlighting and line numbers all render correctly at 116×30.
* **Not verifiable in the simulator:** network connections from Task nodes (simulator limitation)
  and TLS behaviour of Roku OS.

### Packaging
* `.deb` built; its installed layout was extracted and run: detached `start`, `status`, bundled
  helper found, graceful `stop`.
* AppImage and Windows installer: recipes written; **not built** here (building required running
  downloaded third-party tools, which was not done in this environment). CI workflow provided.

## Measurements (Linux, loopback, `tools/perf.py`, launcher JVM flags)
| Metric | Result |
|---|---|
| Startup to "ready" (first run, creates TLS CA + certificate) | ~3.5 s |
| Startup to "ready" (normal) | 0.35–0.55 s (whole JVM launch ≈ 0.5–0.7 s) |
| Memory, idle | 65 MB RSS |
| Memory, 1 / 10 terminals | 86 MB / 88 MB RSS |
| CPU idle with 10 terminals | 0.15 % |
| Keystroke → echo frame latency | median 8–19 ms, max ≈ 52 ms (loopback, includes 33 ms frame pacing) |
| Network idle | ~43 bytes/min per connected TV (keep-alive) |
| One echoed keystroke | ~130 bytes |
| Full-screen redraw (vim, 116×30) | ~2.1 KB |
| `seq 1 200000` output flood | ~4.8 KB sent to the TV, 0.16 s CPU |

TV-side figures (frame apply time, memory) must be measured on the TV
(Roku *Resource Monitor* in Developer Mode).

## Physical test plan — TCL Roku TV 32S335 (to do)

Record Roku OS version (Settings › System › About) and network (Wi-Fi/Ethernet).

| # | Check | Pass criteria |
|---|---|---|
| T1 | Install `dist/RokuTerminal-Roku.zip` (ROKU_INSTALLATION.md) | app launches, list screen readable from the sofa |
| T2 | Server on Debian 13 and/or Windows 11 starts | banner shows addresses and password |
| T3 | Discovery over Wi-Fi | computer appears ≤ 30 s, ping shown; stop server → disappears ≤ ~70 s |
| T4 | Manual entry by IP and by host name | connects |
| T5 | Encrypted connection | status bar shows `ENCRYPTED (wss)` or `(https-poll)`; note which (answers U1/U2) |
| T6 | Type `ls -la` with the on-screen keyboard, Send+Enter | output on TV; runs on the right computer |
| T7 | Phone app keyboard typing incl. **space**, Backspace, Enter | characters arrive |
| T8 | vim / nano / micro in Direct mode | editing works, screen correct |
| T9 | Tabs, rename, split screen, REPLAY switching | independent terminals |
| T10 | Keybind panel: run Ctrl+C; edit/add a keybind; survives app restart | works |
| T11 | Disconnect from menu | programs closed, back to list |
| T12 | Unplug network / stop server | input stops, explanation + Reconnect; nothing auto-reconnects |
| T13 | Reconnect manually | new terminal works |
| T14 | Remote pairing (`security.local_requires_pairing=true` simulates it on the LAN) | password prompt, pairing, later no prompt |
| T15 | `clip "hello"` on the computer | notification; Paste inserts it |
| T16 | Responsiveness | typing echo feels immediate; note HTTPS vs wss difference |

## Manual terminal compatibility suite
For each shell (PowerShell, Command Prompt, bash, zsh, fish) record pass/fail for: prompt colors,
command history with Up/Down, Tab completion (REPLAY or keybind), Ctrl+C interrupt, `clear`/`cls`,
resize (change font size in Settings), Unicode text (`echo héllo ✓`), and running nano, vim and
micro (open, edit, save, quit).

| Shell \ check | colors | history | completion | Ctrl+C | clear | resize | unicode | nano | vim | micro |
|---|---|---|---|---|---|---|---|---|---|---|
| bash (Linux) | ✓ host | ✓ host | – | ✓ host | – | ✓ host | – | ✓ host | ✓ host | – |
| zsh | | | | | | | | | | |
| fish | | | | | | | | | | |
| PowerShell | | | | | | | | | | |
| Command Prompt | | | | | | | | | | |

(✓ host = verified through the protocol client on the host, not yet on the TV.)

## Acceptance criteria status (section 27)
| # | Criterion | Status |
|---|---|---|
| 1 | Server runs on Windows 11 or Debian Linux | Linux ✓ (Ubuntu; Debian expected); Windows untested |
| 2 | App launches on the 32S335 | **pending physical test** (launches in simulator) |
| 3 | Discovery or manual connection | host ✓; TV pending |
| 4 | Real connection | host ✓ with protocol client; TV pending |
| 5 | Type commands with remote + on-screen keyboard | UI ✓ in simulator; end-to-end on TV pending |
| 6 | Commands execute on the host | ✓ |
| 7 | Output appears on the TV | renderer ✓ with real frames in simulator; TV pending |
| 8 | Interactive input works | ✓ host (vim/nano); TV pending |
| 9 | User can disconnect | ✓ host |
| 10 | Unexpected disconnection handled | ✓ host; TV UI pending |
| 11 | Manual reconnection | implemented; TV pending |

**No acceptance criterion involving the TV is claimed as passed.**

## iOS app
Only syntax-checked (tree-sitter Swift grammar, 0 errors); no Swift compiler or iOS SDK was available.
First checks on a device: build with `xtool dev`; Local Network prompt; discovery finds the computer;
encrypted connection and pairing; typing with the on-screen keyboard and key bar; a Bluetooth/USB
keyboard (Ctrl+C, arrows in vim, Esc, Option+key); tabs; split screen on iPad; Disconnect; Wi-Fi off →
Connection lost → Reconnect.

## Simulator screenshots
Taken in brs-engine at 1280×720 (the 32S335's UI resolution). Terminal content is real output
recorded from the server; the TV-side network path was replaced by the test-only replay task.

| | |
|---|---|
| ![shell](screenshots/simulator-terminal-shell.png) | ![vim](screenshots/simulator-terminal-vim.png) |
| ![keybinds](screenshots/simulator-keybinds.png) | ![menu](screenshots/simulator-menu.png) |
| ![editor](screenshots/simulator-profile-editor.png) | ![keyboard](screenshots/simulator-address-entry.png) |
