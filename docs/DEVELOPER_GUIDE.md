# Developer guide

## Repository layout
```
server/   Java host server (JDK 17+, no dependencies)    → docs/ARCHITECTURE.md
native/   PTY helpers: linux/rtpty.c, windows/rtconpty.c
roku/     Roku app (BrightScript + SceneGraph), roku/tests/ BrightScript unit tests
packaging/ linux (launcher, systemd), appimage, windows (NSIS, WinSW, .cmd)
scripts/  build-*.sh, roku-sideload.sh, make-roku-images.py
tools/    rtclient.py (protocol client), e2e_test.py, perf.py, record_frames.py
docs/     documentation
dist/     build outputs
```

## Build

| Command | Needs | Produces |
|---|---|---|
| `native/build.sh` | gcc (static libc), and `pip install ziglang` or mingw-w64 for Windows | `native/build/linux-x86_64/rtpty`, `native/build/windows-x86_64/rtconpty.exe` |
| `scripts/build-server.sh` | JDK 17+ | `dist/roku-terminal-server.jar` (embeds the helpers if built) |
| `scripts/build-deb.sh` | dpkg-deb | `dist/roku-terminal-server_<v>_amd64.deb` |
| `scripts/build-roku.sh` | zip; optional `npm i -g brighterscript` (validation) | `dist/RokuTerminal-Roku.zip` |
| `scripts/build-appimage.sh` | curl, network | `dist/RokuTerminal-Server-x86_64.AppImage` |
| `scripts/build-windows-installer.sh` | NSIS 3 (`makensis`), curl | `dist/RokuTerminal-Server-Setup.exe` |
| `scripts/build-all.sh` | the first four | all of those |

There is no Maven/Gradle build on purpose: `javac` + `jar` keep the build offline and
dependency-free. IDEs can import `server/src/main/java` as a plain source folder.

Windows developers: run the scripts in Git Bash or WSL; the server itself runs natively.

## Tests
* `python3 tools/e2e_test.py` — starts real servers and drives real shells/programs through all
  transports (30 checks). Needs bash, vim, nano.
* `python3 tools/perf.py` — memory, CPU and traffic measurements.
* Roku helpers: `cat roku/components/common/Util.brs roku/tests/UtilTests.brs > /tmp/t.brs && brs-cli /tmp/t.brs`
  (`npm i brs-node`). Checks HMAC/fingerprint compatibility with the server.
* Manual suite: docs/TESTING.md.

### Simulator notes (brs-engine)
`brs-cli dist/RokuTerminal-Roku.zip -e -s shot.png` runs the UI with an ECP server (send keys with
`curl -d '' localhost:8060/keypress/Select`) and Ctrl+S screenshots. In brs-engine 2.7.3, sockets
inside Task nodes do not receive data and `EnablePeerVerification(false)` is not honoured, so
connections must be tested on a real Roku. `tools/record_frames.py` records real frames that a
test-only replay build can render (see TESTING.md).

## Coding notes
* BrightScript identifiers are **case-insensitive**: a local `s` hides a function `S()`.
  Validate with `bsc` (part of `build-roku.sh`).
* Networking only in Task nodes; UI only on the render thread; communicate through fields
  (`cmd`, `incoming`, `status`).
* Server output must stay ASCII JSON (`Json.quote` escapes everything ≥ 0x7F).
* Never block the PTY reader thread; frames are produced by each client's pump thread.
* Keep `docs/` in sync with behaviour (REQUIREMENTS.md status column, protocol changes).

## Protocol changes
Add fields compatibly (ignore unknown fields on both sides). New message types: bump
`Version.PROTOCOL_MINOR`. Incompatible changes: bump the major and document in
NETWORK_PROTOCOL.md › Versioning. Keep `manifest` / `MainScene.brs` `appVersion` and
`Version.APP` in step.

## Releasing
1. Update `CHANGELOG.md`, versions (`Version.java`, `roku/manifest`, `MainScene.brs`).
2. `scripts/build-all.sh`, `python3 tools/e2e_test.py`.
3. Run the manual checks in TESTING.md on a real TV.
4. Tag; CI (`.github/workflows/build.yml`) builds the AppImage and Windows installer.
