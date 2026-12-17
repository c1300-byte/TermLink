# Compatibility

## Roku devices
| Device | Expected | Verified |
|---|---|---|
| TCL Roku TV 32S335 (720p) | supported (HD layout) | **not yet** — physical test pending |
| Other Roku TVs / players, HD or FHD | supported (layout adapts; FHD uses 1.5× scaling) | no |
| Roku OS without `roWebSocket` | encrypted transport falls back to HTTPS long-poll | no |
| Roku OS < 8.1 | phone-app keyboard characters not delivered | no |

Rendering: DejaVu Sans Mono covers Latin, Greek, Cyrillic, box drawing, block elements and many
symbols. CJK and emoji are not in the font; wide characters still occupy two columns. Italic is
not drawn; blinking text is shown steady.

## Host operating systems
| OS | PTY | Status |
|---|---|---|
| Linux x86-64 (tested: Ubuntu 24.04 kernel 6.x, JDK 21) | `forkpty`, static helper | **tested** |
| Debian 13 | same | expected (JDK 21 in Debian 13, `.deb` depends on Java 17+) — not run |
| Older Linux (glibc-independent helper; needs Java 17) | same | expected |
| Windows 11 / Windows 10 1809+ | ConPTY | implemented, **untested** |
| Windows before 1809 | no ConPTY | not supported (clear error message) |
| macOS | — | not a target; would need a macOS helper build |
| ARM64 | — | out of scope (helpers are x86-64) |

Java: 17 or newer (built with `--release 17`; tested on 21).

## Shells and programs
| Shell/program | Status |
|---|---|
| bash | tested (history, Ctrl+C, resize, colors) |
| sh | detected, basic use |
| zsh, fish | detected when installed; not installed in the development environment — manual test |
| PowerShell (5.1, 7), Command Prompt, Git Bash, WSL | detection implemented; untested |
| vim | tested (insert/escape/arrows/`:wq`, syntax colors rendered) |
| nano | tested (Ctrl+O / Ctrl+X) |
| micro, htop, less, tmux | expected (xterm-256color subset); manual test |
| Mouse-driven programs | no mouse on Roku; mouse modes are tracked but no events are sent |

## Network
IPv4 is the primary path (discovery is IPv4 broadcast). IPv6 addresses work for manual profiles
(`[fd00::5]:47622`) where the TV supports them.
