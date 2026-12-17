# Requirements

Three categories (project rule):

* **CONFIRMED** — explicitly requested by the project owner.
* **PROPOSED** — a technical decision made by the implementers to satisfy a confirmed requirement. Can be changed.
* **UNDECIDED** — needs research, a physical test or an owner decision. Never silently treated as confirmed.

Status values: **Done** (implemented and verified as described in TESTING.md) ·
**Done (host-verified)** (implemented; the server side is tested, the TV side needs the physical test) ·
**Implemented, untested** (code exists, could not be run in the development environment) ·
**Partial** · **Not possible** (platform limitation, alternative given) · **Future**.

## CONFIRMED requirements

### General / project
| # | Requirement | Status |
|---|---|---|
| C1 | Roku TV is display + input; a separate computer runs shells and sends output | Done (host-verified) |
| C2 | Execute commands, browse directories, manage files, run headless and interactive programs | Done (host-verified: bash, vim, nano) |
| C3 | Multiple terminal sessions and tabs | Done (host-verified); tabs UI checked in simulator |
| C4 | Two terminals side by side | Implemented (TV side needs physical test) |
| C5 | Connect to local-network computers and to remote computers by IP or URL | Done (host-verified); TV needs physical test |
| C6 | Local-first, lightweight, open source, no subscription, account, cloud, mandatory Internet, proprietary protocol, unnecessary background services | Done |
| C7 | Initial TV: TCL Roku TV 32S335; other Roku TVs where possible | Implemented; physical test pending |
| C8 | Native Roku app (not a web page) | Done |
| C9 | GNU GPL-3.0; GPL-compatible open-source dependencies only | Done (see THIRD_PARTY_NOTICES.md) |
| C10 | Document what cannot be implemented | Done (FEASIBILITY.md §8) |

### Platforms
| # | Requirement | Status |
|---|---|---|
| C11 | Roku app installable through Developer Mode as a ZIP | Done (`dist/RokuTerminal-Roku.zip`) |
| C12 | Host: Windows 11, Linux (incl. Debian 13), x86-64 | Linux Done; Windows Implemented, untested |
| C13 | Older Linux where possible | Static PTY helper (glibc-independent); Java 17+ required |
| C14 | ARM64 out of initial scope | — |

### Architecture
| # | Requirement | Status |
|---|---|---|
| C15 | Two applications: Roku client, host server | Done |
| C16 | Roku never executes host commands locally | Done |
| C17 | Server in Java (networking, sessions, config, shells, processes, logging, auth, lifecycle) | Done |
| C18 | C/Rust only for a genuine Java limitation | C used for PTY/ConPTY only; justification in FEASIBILITY.md §6 |
| C19 | Modular server (network, discovery, terminal, shell, session, auth, config, logging, connection managers) | Done (see ARCHITECTURE.md) |
| C20 | Architecture allows multi-user later | Done (sessions have owners + observers; devices registry) |

### Discovery and computer list
| # | Requirement | Status |
|---|---|---|
| C21 | Automatic discovery using host broadcasting AND Roku-side active discovery | Done (host-verified) |
| C22 | Refresh every 30 s; offline computers disappear | Implemented (70 s expiry = two missed rounds + margin) |
| C23 | Advertise on all interfaces, only when fully ready | Done |
| C24 | Only LAN computers in the automatic list; remote ones added manually | Done (broadcast does not cross routers) |
| C25 | Manual entry: IP, URL/host name, port, custom name | Done (checked in simulator) |
| C26 | Multiple saved profiles per computer, unlimited | Done (limited only by Roku's 16 KB app registry) |
| C27 | List shows name, custom name, IP, OS, ping, server version, security status, last connected ("Not Used") | Done (checked in simulator) |
| C28 | Ping refreshed every 30 s | Implemented |
| C29 | Confirmation screen before connecting | Done |

### Terminal
| # | Requirement | Status |
|---|---|---|
| C30 | Retro-looking terminal UI | Done (5 themes) |
| C31 | Independent sessions, processes, cwd, environment, history | Done (host-verified) |
| C32 | Rename and switch tabs; programs keep running in background tabs | Done (host-verified; UI implemented) |
| C33 | Scrollback, configurable limit | Done (host-side, `sessions.scrollback_lines` + TV setting) |
| C34 | Full-screen programs (nano, vim, micro) | nano + vim Done (host-verified, rendered in simulator); micro untested |
| C35 | ANSI colors, cursor positioning, resizing, escape sequences, control characters — real terminal emulation, not line-based | Done (xterm-256color emulator on host) |
| C36 | Output accurately represents the program's output | Done (host emulator; TV draws the emulator's screen) |
| C37 | Default layout adapts to TV resolution; customizable font size, dimensions, theme | Done |

### Input
| # | Requirement | Status |
|---|---|---|
| C38 | Roku remote is the initial input device; no physical keyboard required | Done |
| C39 | Custom on-screen keyboard with ~ / \ \| & ; $ * ( ) { } [ ] < > | Done (checked in simulator) |
| C40 | Move text cursor, select/insert/delete single characters, fix mistakes without clearing | Done |
| C41 | Configurable keybind panel (Ctrl+C/D/Z/L, Alt, Tab, Esc, arrows, F-keys) with Edit, add/remove/edit, custom combinations | Done |
| C42 | Physical keyboard desirable, USB first | **Not possible** on Roku TVs; mobile-app keyboard supported instead |
| C43 | Future controller support with every button customizable | **Future / Restricted** (FEASIBILITY.md §4) |
| C44 | Single mode: one active input device; split mode: devices assigned independently per terminal | **Partial**: remote vs phone keyboard can be assigned; individual remotes/controllers cannot be told apart |

### Clipboard
| # | Requirement | Status |
|---|---|---|
| C45 | One-way clipboard host → TV only | Done (CLI `clip`, `clip --system`, OSC 52; paste on TV) |

### Connection
| # | Requirement | Status |
|---|---|---|
| C46 | Ethernet, Wi-Fi, local and remote | Implemented |
| C47 | One computer connected at a time (on the TV) | Done |
| C48 | Open protocols + documented custom protocol | Done (TLS, WebSocket, HTTP, JSON; NETWORK_PROTOCOL.md) |
| C49 | No continuous traffic when nothing changes | Done (~43 bytes/min idle keep-alive, measured) |
| C50 | Remote access without cloud relay; document port forwarding, firewall, VPN, NAT, hostnames | Done (HOST_INSTALLATION.md) |
| C51 | Unexpected disconnect: stop input, keep UI, explain, Reconnect button, no auto-reconnect, no session restore | Done (TV UI implemented; server side verified) |
| C52 | Intentional disconnect: graceful program shutdown, then close tabs and connection | Done (host-verified) |
| C53 | Document the timeout/escalation policy | Done (ARCHITECTURE.md › Terminal shutdown) |

### Server
| # | Requirement | Status |
|---|---|---|
| C54 | Detect shells (PowerShell, cmd, bash, zsh, fish, others), selectable, remembered preference | Done on Linux; Windows detection implemented, untested |
| C55 | Multiple sessions, resizing, interruption handling, permissions, logs, config file | Done |
| C56 | Windows .exe installer, manual launch, background service | Installer + service recipe implemented, **not built here** (see TESTING.md) |
| C57 | Linux portable JAR, .deb, AppImage | JAR + .deb Done; AppImage recipe implemented, not built here |
| C58 | Keeps running after the launching window closes and after logout | Linux Done (`start`, systemd + linger); Windows via service |
| C59 | Configuration file with the listed settings; documented; default provided | Done |

### Security
| # | Requirement | Status |
|---|---|---|
| C60 | Local connections need no password or pairing prompt (configurable) | Done |
| C61 | Remote: password generated at startup, visible in console and admin interface, regenerable | Done |
| C62 | Paired devices remembered via tokens, password not re-sent | Done (HMAC challenge–response; password never transmitted) |
| C63 | Revoke paired devices immediately | Done |
| C64 | Encryption on by default, configurable, can be disabled with clear warnings | Done |
| C65 | Established cryptography only | Done (TLS by JDK and Roku OS; HMAC-SHA256) |
| C66 | Permissions: full, read-only, restricted shell, none | Done |
| C67 | Temporary blocking after repeated failures | Done |
| C68 | Host shows connected devices (name, IP, status) | Done (`status`, `devices`) |
| C69 | Server listens without manual enabling each time | Done |

### Performance, UI, updates, testing, docs
| # | Requirement | Status |
|---|---|---|
| C70 | Low idle CPU/RAM, minimal traffic, responsive, fast start, advertise when ready, crash isolation | Done — measured (TESTING.md) |
| C71 | Notifications: 10 s ordinary, 30 s important, all dismissible | Done |
| C72 | No automatic update checks; warn on version mismatch, connect when reasonably compatible | Done |
| C73 | Remote desktop: future, don't block it | Future (ARCHITECTURE.md › Future remote desktop) |
| C74 | Manual compatibility test suite (PowerShell, cmd, bash, zsh, fish, nano, vim, micro) | Suite written; bash/vim/nano run |
| C75 | Physical test on the TCL 32S335 | **Pending — cannot be done from the development environment** |
| C76 | Required documentation set; build command producing `dist/RokuTerminal-Roku.zip` | Done |

### iOS client (added 2026-12-15 by the owner)
| # | Requirement | Status |
|---|---|---|
| C77 | Port the client to iPhone and iPad | Implemented as TermLink (`ios/`); compiles with xtool, install on device pending |
| C78 | Build and install from Linux with an open-source tool | xtool project + instructions (docs/IOS.md) |
| C79 | Android app (Kotlin or Java) — added 2026-12-16 | Implemented in Java (`android/`); APK built; core tested, UI not yet run on a device |
| C80 | Install guides for each app + server start from a terminal, with license | `RokuTerminal-Guides.zip` (docs set) |

## PROPOSED decisions

| # | Decision | Why |
|---|---|---|
| P1 | Terminal emulation runs on the host; TV receives changed rows as styled runs | Accurate emulation, low TV CPU, low traffic |
| P2 | Transports: secure WebSocket → HTTPS long-poll fallback → optional plain TCP | Only TLS-capable APIs on Roku (FEASIBILITY.md §3) |
| P3 | TLS trust: per-server private CA, pinned by the TV; first local contact = trust on first use; first remote contact verified by HMAC(password, certificate fingerprint) | No public CA needed, no custom crypto |
| P4 | Ports: UDP 47620 discovery, TCP 47621 plain, TCP 47622 TLS, 127.0.0.1:47623 admin | Unassigned range, easy to firewall |
| P5 | "Local" = same subnet as one of the host's interfaces, loopback or link-local (configurable) | Requirement C60 without trusting every private IP |
| P6 | Pairing password: 16 characters (80 bits), new at every server start | Requirement C61; strong against offline guessing |
| P7 | Server terminates a TV's terminals after an unexpected disconnect (like an SSH hang-up) | C51 says sessions are not restored |
| P8 | Shutdown escalation: hang-up → 5 s → SIGTERM → 3 s → kill (configurable) | C53 |
| P9 | Native helpers in C instead of a JNA library | Java limitation + no GPL-compatible maintained Java PTY library reachable |
| P10 | Config file in Java properties syntax | No extra parser dependency |
| P11 | Read-only permission can *watch* terminals opened by another TV | Makes "read-only" meaningful; groundwork for multi-user |
| P12 | Single-mode input: all input devices go to the one terminal | Interpretation of C44 |
| P13 | Bundled font DejaVu Sans Mono (regular + bold) | Free license, box-drawing coverage |
| P14 | No cursor blinking, no animations | C15/C17 (avoid unnecessary effects) |
| P15 | iOS discovery = unicast probe sweep of the local subnet (≤ 1024 hosts) | iOS blocks UDP broadcast without Apple's multicast entitlement |
| P16 | iOS input = system keyboard + key bar + hardware keyboards (Bluetooth/USB) | native iOS conventions; real keyboards are possible on iOS |

## UNDECIDED

| # | Question | Needed |
|---|---|---|
| U1 | Is `roWebSocket` available on the 32S335's Roku OS version? | physical test |
| U2 | Does Roku accept a pinned CA written to `tmp:` via `SetCertificatesFile`? | physical test; fallback options in SECURITY.md |
| U3 | Acceptable HTTPS long-poll latency on the 32S335 | physical test |
| U4 | Default font size for 32" viewing distance | owner preference after test |
| U5 | Should the Windows installer default to the sign-in task or the service? | owner decision (default: sign-in task) |
| U6 | Controller button customisation design once Roku exposes distinct controller keys | future |
| U7 | Remote desktop protocol choice (e.g. a VNC/RFB subset over the same connection) | future |
| U9 | Does the Android UI work on a real phone? | first install by the owner |
| U8 | Does the iOS app run correctly on a device? | compiled OK with xtool on the owner's machine; device install pending |
