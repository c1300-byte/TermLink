# Stage 1 — Feasibility report

Research date: December 2026. Target TV: **TCL Roku TV 32S335**.

Sources are Roku's official developer documentation (developer.roku.com), the API
definitions shipped with the open-source BrighterScript toolchain (generated from
the same documentation), TCL's product page and Roku community answers from Roku
employees. Every platform claim below that the implementation depends on was
checked against at least one of these; items marked **UNVERIFIED** still need the
physical TV.

## 1. The target television

| Fact | Value | Consequence |
|---|---|---|
| Panel | 1366 × 768, marketed as 720p | Roku renders apps in the **HD (1280 × 720)** UI coordinate space |
| Roku OS | receives Roku OS updates (Roku OS 15 rolled out to Roku TV models 2014–2025) | modern BrightScript/SceneGraph APIs are available; exact OS version on your set: Settings › System › About |
| Inputs | Roku remote; Roku mobile app; USB port (media only) | see §4 |
| CPU/RAM | low-end; not published | the terminal emulator must run on the **host**, the TV only draws rows |

The app declares `ui_resolutions=hd,fhd` and lays itself out from the scene's
`currentDesignResolution`, so 1080p and 4K Roku devices use the FHD layout.

## 2. Roku application platform

* Apps are written in **BrightScript + SceneGraph** and installed in Developer Mode
  from a ZIP whose root contains `manifest` (verified procedure in
  [ROKU_INSTALLATION.md](ROKU_INSTALLATION.md)).
* A web page displayed on the TV is not possible and not used (requirement).
* Networking must run in **Task** nodes (separate threads); UI runs on the render thread.

## 3. Networking capabilities (decisive for the architecture)

| Need | Roku API | Status |
|---|---|---|
| Plain TCP | `roStreamSocket` | Available. **Plain TCP only — no TLS** (Roku employee answer; documented interface has no TLS methods). |
| UDP broadcast / discovery | `roDatagramSocket` with `SetBroadcast` | Available. |
| HTTPS with custom trust | `roUrlTransfer` + `SetCertificatesFile`, `EnablePeerVerification`, `EnableHostVerification` | Available on all supported Roku OS versions. |
| Secure WebSocket | `roWebSocket` (`ifWebSocket`, `ifHttpAgent`, `EnablePeerVerification`, `EnableHostVerification`) | Documented by Roku; **the minimum Roku OS version is not stated** in the documentation. Used when `CreateObject("roWebSocket")` succeeds, otherwise the app falls back to HTTPS. **UNVERIFIED on the 32S335.** |
| Crypto primitives | `roHMAC`, `roEVPDigest` (SHA-256) | Available; used only to *verify* a certificate and to answer pairing challenges. |

**Conclusion.** Encryption by default is achievable only through Roku's HTTPS and
WebSocket stacks (TLS done by the OS, no custom cryptography). Plain sockets are kept
as an explicitly *unencrypted* option for maximum responsiveness.

Open questions for the physical test (TESTING.md lists them):
* Is `roWebSocket` present on the TV's Roku OS version?
* Does `SetCertificatesFile("tmp:/…")` accept a certificate written at run time?
  (Required for certificate pinning; if not, the fallback is documented in SECURITY.md.)
* HTTPS long-poll latency on this TV's CPU.

## 4. Input devices

| Device | Possible? | Notes |
|---|---|---|
| Roku remote | **Yes** | keys: back, up, down, left, right, OK, replay, play, rewind, fastforward, options (`onKeyEvent`) |
| Roku mobile app keyboard / ECP | **Yes** | since Roku OS 8.1 characters arrive as `Lit_<char>` key events — this is the closest thing to a real keyboard |
| USB keyboard | **No** | Roku TVs do not support USB or Bluetooth HID keyboards for apps (no API, confirmed by Roku community/support answers) |
| Mouse | not required | — |
| Game controllers | **Restricted** | some Roku game remotes deliver the same key names as the remote; individual controller buttons/triggers are **not** distinguishable through `onKeyEvent` |
| Several input devices assigned to different panes | **Partially** | the app cannot tell which physical remote sent a key. The one distinguishable pair is *remote keys* vs *mobile-app characters* (`Lit_`), so split mode routes them independently (Settings › Phone keyboard input) |

## 5. Rendering a terminal on Roku

* Roku has no terminal widget. The app draws text with `Label` nodes and colors with
  `Rectangle` nodes, using a bundled monospaced font (DejaVu Sans Mono, Bitstream
  Vera license) so columns align.
* A full VT parser in BrightScript would be slow on a low-end TV. **Decision:** the
  host runs a complete xterm-compatible emulator (like mosh/tmux do) and sends the TV
  only changed rows as styled runs. This keeps the terminal exact while the TV does
  minimal work. Verified in a Roku simulator with frames recorded from the real server.
* Limitations: glyphs missing from the font (CJK, emoji) cannot be shown; italics are
  not rendered; no cursor blinking (deliberately — no unnecessary animation).

## 6. Host side

| Topic | Finding |
|---|---|
| Java PTY / ConPTY | Java SE has no API to allocate a pseudo-terminal, set a controlling terminal or change its size, and no ConPTY API. **This is the genuine limitation that justifies C**: two small helpers (`native/`), ~250 lines each. Maven Central was unreachable during development, which also ruled out JNA-based libraries (pty4j is EPL-1.0 and not GPL-compatible anyway). |
| Linux PTY | `forkpty()` in a statically linked helper — runs on old and new x86-64 distributions. **Verified.** |
| Windows ConPTY | `CreatePseudoConsole` (Windows 10 1809+). Helper cross-compiled with Zig. **Not run on Windows yet.** |
| TLS certificates | JDK `keytool` creates a private CA + server certificate; no extra libraries. **Verified.** |
| Discovery | UDP broadcast on every interface + probe/response. **Verified on the host;** the TV side needs the physical test. |
| Services | Linux: systemd user service + `loginctl enable-linger`, or a system template unit per user. Windows: scheduled task at sign-in, or a WinSW service under the user's account (services run in session 0; a LocalSystem service would give SYSTEM shells, which the installer warns against). |

## 7. Remote (Internet) access

Listening on a port never makes a computer reachable from the Internet by itself.
Users need port forwarding, a VPN (WireGuard/Tailscale/ZeroTier) or IPv6 with a
firewall rule; carrier-grade NAT prevents inbound connections entirely. See
HOST_INSTALLATION.md › Remote access. No relay service is used.

## 8. Impossible, restricted or uncertain on the 32S335

| Requirement | Verdict | Alternative implemented |
|---|---|---|
| USB keyboard input | **Impossible** | Roku mobile-app keyboard (`Lit_` keys) + on-screen keyboard |
| Fully customizable controller buttons | **Restricted** | keybind panel; remote keys mapped; controller = same key names |
| Independent input devices per split pane | **Restricted** | remote → active pane, phone keyboard → configurable pane |
| TLS over raw sockets | **Impossible** | TLS via roWebSocket / HTTPS long-poll |
| Secure WebSocket on this exact TV | **Uncertain** | automatic fallback to HTTPS long-poll |
| Rendering every Unicode glyph | **Restricted** | font covers Latin, Greek, Cyrillic, box drawing, blocks |
| Copy TV → computer | not wanted (requirement) | — |
