# Changelog

## Unreleased
### Added
- Android app TermLink (`android/`, Java, no external libraries): discovery by broadcast, pinned-TLS WebSocket,
  plain TCP, pairing and tokens (Android Keystore encrypted), tabs, split screen, key bar, keybind panel,
  settings, USB/Bluetooth keyboard support. Protocol core tested against the real server.
- iPhone/iPad app TermLink (`ios/`, SwiftUI + UIKit) built from Linux with xtool: discovery by subnet probe,
  pinned-TLS WebSocket, pairing, tabs, split screen, keybinds, hardware keyboard support. Not yet compiled.
### Fixed
- Linux: Ctrl+C did not interrupt programs when the server had been started in the background
  (nohup, `&`, the `start` launcher): ignored SIGINT/SIGQUIT were inherited by the shell. The PTY
  helper now resets all signals before starting the shell.
- Windows: shells read the helper's control pipe instead of the pseudo console ("D" typed instead of commands).
- Roku: hidden keyboard/menus kept remote focus, so OK could not reopen the keyboard.

## 0.1.0 — 2026-12-14 (first development release)
### Added
- Java host server (JDK only): xterm-256color emulator on the host, row-diff frames, shell
  detection, multiple sessions, scrollback, resize, graceful shutdown policy, crash isolation.
- Native PTY helpers: Linux `rtpty` (static, forkpty), Windows `rtconpty.exe` (ConPTY, untested).
- Transports: secure WebSocket, HTTPS long-poll (TLS 1.2/1.3), plain TCP (optional).
- Private CA with certificate pinning; pairing password (HMAC challenge), device tokens,
  revocation, rate limiting, permissions (full/readonly/restricted/none).
- UDP discovery (probe + broadcast), admin CLI (status, password, devices, revoke, clip, stop).
- Roku app: computer list, profiles, confirmation, terminal with tabs and split screen,
  on-screen keyboard, keybind panel with editor, notifications, settings, themes.
- Packaging: portable JAR, .deb, systemd units; AppImage and NSIS/WinSW installer recipes; CI.
- Documentation set and test tools.
### Known limitations
- Not yet tested on a physical Roku TV or on Windows (see docs/TESTING.md).
