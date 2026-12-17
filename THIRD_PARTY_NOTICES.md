# Third-party components

| Component | Where | License |
|---|---|---|
| DejaVu Sans Mono (regular, bold), unmodified | `roku/fonts/` (in the Roku package) | Bitstream Vera Fonts license + public-domain changes — `roku/fonts/DejaVu-LICENSE.txt` |
| Eclipse Temurin 21 JRE | bundled only in the AppImage and Windows installer (downloaded at build time) | GPLv2 with Classpath Exception — legal notices inside `jre/legal/` |
| WinSW 2.12 | bundled only in the Windows installer (downloaded at build time) | MIT |
| NSIS | build tool for the Windows installer; its stub is part of the installer executable | zlib/libpng license |
| appimagetool + AppImage runtime | build tool / runtime embedded in the AppImage | MIT |
| C runtime (glibc, statically linked into `rtpty`) | `native/build/linux-x86_64/rtpty` | LGPL-2.1-or-later (static linking with a GPL-3.0 program; source of glibc is available from the GNU project / your distribution) |
| MinGW-w64 runtime (via Zig) | `rtconpty.exe` | permissive (MinGW-w64 public domain / ZPL / MIT parts) |

Development-only tools (not distributed): BrighterScript (MIT), brs-engine / brs-node (MIT),
Zig (MIT). The Java server has no third-party runtime dependencies.
