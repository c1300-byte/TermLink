# Architecture

```
 ┌────────────────────── Roku TV ───────────────────────┐        ┌──────────────────── Host computer ─────────────────────┐
 │ MainScene (render thread)                            │        │ Java host server (one process, JDK only)              │
 │  ├ ComputerList · dialogs · Settings · Notifications │        │  ServerCore ─ lifecycle, session registry              │
 │  └ TerminalScreen                                    │        │  ├ NetworkManager  plain TCP │ TLS: WebSocket + HTTPS  │
 │      ├ TerminalPane ×2  (draws rows of runs)         │  TLS   │  ├ DiscoveryService  UDP probe answers + broadcasts    │
 │      ├ OnScreenKeyboard · KeybindPanel · MenuList    │◄──────►│  ├ AuthManager · TlsManager (keytool)                  │
 │ DiscoveryTask (thread)  UDP probe + listen, pings    │  JSON  │  ├ ClientSession (per TV)  protocol, frames, input      │
 │ ConnectionTask (thread) wss │ https-poll │ tcp        │        │  ├ TerminalSession (per tab) ── Terminal (emulator)    │
 └──────────────────────────────────────────────────────┘        │  │        └── PtyProcess ── rtpty / rtconpty.exe ── shell│
                                                                 │  ├ ShellManager · ServerConfig · Log · AdminServer      │
                                                                 └───────────────────────────────────────────────────────┘
```

## Host server modules (`server/src/main/java/org/rokuterminal/server`)

| Requested component | Class(es) | Responsibility |
|---|---|---|
| Network Manager | `net/NetworkManager`, `LineConnection`, `WebSocketConnection`, `PollConnection` | listening sockets; three transports carrying the same JSON messages |
| Discovery Manager | `discovery/DiscoveryService` | UDP probe replies, periodic broadcast on every interface, "gone" on shutdown |
| Terminal Manager | `emu/Terminal`, `RowEncoder`, `KeyEncoder`, `CharWidth` | xterm-256color emulator, row encoding, key → byte sequences |
| Shell Manager | `shell/ShellManager` | shell detection and command lines |
| Session Manager | `ServerCore`, `session/TerminalSession` | session registry, limits, process lifecycle, graceful shutdown |
| Authentication Manager | `auth/AuthManager`, `auth/TlsManager` | password, pairing, tokens, rate limits, device registry, TLS identity |
| Configuration Manager | `config/ServerConfig` + `resources/default-server.conf` | load, validate, explain errors |
| Logging Manager | `util/Log` | console + rotating file |
| Connection Manager | `session/ClientSession` | per-TV state machine, permissions, frame streaming, disconnect handling |
| (admin interface) | `admin/AdminServer`, `Main` | loopback admin endpoint + CLI |

No third-party Java libraries are used. Native code is limited to the PTY helpers
(`native/`), justified in FEASIBILITY.md §6.

### Process model and failure isolation

Each terminal is `java → rtpty → shell` (Linux) or `java → rtconpty.exe → shell` (Windows).
The helper speaks a tiny framed protocol on stdin (`D` data, `R` resize, `S` signal) and
writes raw terminal output to stdout. Consequences:

* A shell or helper crash ends only its own `TerminalSession` (own reader thread, own
  process). Emulator exceptions are caught per session. Tested: `kill -9 $$` in one tab
  leaves the others working.
* If the Java server dies, the helpers see EOF on stdin and hang up their shells
  (SIGHUP, then SIGKILL after 3 s) — no orphaned interactive shells.

### Terminal emulation on the host

`Terminal` implements the VT100/VT220/xterm subset used in practice: cursor movement,
scroll regions, insert/delete line/char, erase, SGR (16/256/true color, bold, dim,
italic, underline, inverse, hidden, strike), alternate screen (47/1047/1049), DECSC/DECRC,
origin/autowrap/insert modes, DEC special graphics, tab stops, application cursor/keypad
modes, bracketed paste, DSR/DA/window-size replies, OSC 0/2 titles, OSC 10/11 queries,
OSC 52 clipboard. Wide characters occupy two cells; combining marks are dropped.
Scrollback lives on the host (trimmed lines, configurable length).

Frames sent to the TV contain only rows whose encoding changed since the last frame for
that TV, at most one frame per `sessions.frame_interval_ms` (33 ms), and only for
terminals visible on the TV. Output floods are therefore cheap: printing 200 000 lines
sent ~5 KB to the TV (TESTING.md).

### Input

The TV sends *logical* keys (`{"k":"Up","m":["ctrl"]}`) or text. `KeyEncoder` turns
them into the exact bytes an xterm sends in the program's current mode (e.g. `ESC O A`
for Up in vim's application cursor mode, `ESC [1;5A` for Ctrl+Up, bracketed paste for
pasted text). This is why arrows, function keys and Ctrl combinations work in full-screen
programs without the TV knowing about terminal modes.

## Roku client (`roku/`)

| Component | Role |
|---|---|
| `MainScene` | navigation, saved computers/profiles, pins/tokens, connection lifecycle, settings |
| `ComputerList` | selection table (name, address, OS, ping, version, security, last connected) |
| `TerminalScreen` | tabs, split panes, input routing, menu, scroll mode, disconnect overlay |
| `TerminalPane` | draws frames: per row a pool of `Rectangle` (backgrounds, underline) and `Label` (text runs); a block cursor between layers |
| `OnScreenKeyboard` | compose line with movable cursor, symbol page with shell snippets, Ctrl/Alt sticky, direct mode, paste; also used for text fields |
| `KeybindPanel` | grid of keybinds, editor (label, key, Ctrl/Alt/Shift, text macros, sticky modifiers), stored in the registry |
| `Notifications` | stack; 10 s ordinary / 30 s important; PLAY dismisses |
| `DiscoveryTask` | UDP probe every 30 s + listens for announcements; pings saved profiles; expires silent computers after 70 s |
| `ConnectionTask` | certificate fetch/pinning, wss / https-poll / tcp, hello/auth, keep-alive, loss detection |

Persistent data on the TV (`roRegistrySection "RokuTerminal"`, 16 KB limit): device id,
settings, keybinds, saved computers and profiles, pinned CA certificates, pairing tokens,
last-connected times.

## Connection lifecycle

1. **Discover / choose** a computer, confirm.
2. **Transport**: encrypted (default) → fetch or reuse the pinned CA, open secure
   WebSocket; if unavailable, HTTPS long-poll. Unencrypted → plain TCP.
3. **hello / welcome**: versions compared (warn, don't refuse), local/remote decided by
   the server, encryption policy enforced.
4. **auth**: none (local), token proof (paired) or pairing proof (password).
5. **ready** → the TV opens the first tab.
6. **Running**: `open/in/key/resize/view/scroll/close` ↔ `opened/f/title/exit/closed/clip/note`.
7. **End**:
   * *Intentional* (`bye`): the server stops accepting input, closes every terminal with
     the shutdown policy below, sends `byeok`, closes. The TV returns to the list.
   * *Unexpected* (socket error, 50 s silence): the TV disables input, keeps the screen,
     explains, offers **Reconnect** (manual). The server closes that TV's terminals with
     the same graceful policy. Nothing is restored automatically.

### Terminal shutdown policy (requirement: document timeout and escalation)

1. **Hang-up**: SIGHUP to the shell's session and foreground process group
   (Windows: `ClosePseudoConsole` → `CTRL_CLOSE_EVENT`). Editors save recovery data
   (vim `.swp`, nano `.save`).
2. Wait `shutdown.hangup_timeout_ms` (default **5000 ms**).
3. **SIGTERM** (Windows: `TerminateProcess`), wait `shutdown.terminate_timeout_ms`
   (default **3000 ms**).
4. **SIGKILL**, then the process tree is destroyed forcibly.

Closing a single tab uses the same sequence.

## Future remote desktop (not implemented)

Designed-in extension points:
* The protocol is message-typed; a future `desktop` channel (e.g. framebuffer tiles +
  pointer/key events) can share the same authenticated connection (`t` values are
  namespaced; unknown types are answered with `err unknown_message`, never fatal).
* `ClientSession` already multiplexes several streams (terminals) per connection.
* The TV side switches screens in `MainScene`; a `DesktopScreen` would sit beside
  `TerminalScreen`.
Remote desktop over the Internet would use the same direct-connect options as terminals.
