#!/bin/sh
# Builds dist/RokuTerminal-Server-Setup.exe with NSIS (makensis on Linux, or run on Windows via Git Bash).
# Downloads: Eclipse Temurin 21 JRE for Windows x64 (GPLv2+CE) and WinSW 2.12 (MIT).
# NOT run in the original development environment (see docs/TESTING.md) - built by CI on Windows.
set -eu
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
JRE_URL="${JRE_URL:-https://github.com/adoptium/temurin21-binaries/releases/download/jdk-21.0.5%2B11/OpenJDK21U-jre_x64_windows_hotspot_21.0.5_11.zip}"
WINSW_URL="${WINSW_URL:-https://github.com/winsw/winsw/releases/download/v2.12.0/WinSW-x64.exe}"
MAKENSIS="${MAKENSIS:-makensis}"
command -v "$MAKENSIS" >/dev/null 2>&1 || { echo "makensis (NSIS 3) is required" >&2; exit 1; }
[ -f "$ROOT/dist/roku-terminal-server.jar" ] || "$ROOT/scripts/build-server.sh"
[ -f "$ROOT/native/build/windows-x86_64/rtconpty.exe" ] || "$ROOT/native/build.sh"
W="$ROOT/packaging/windows"; S="$W/stage"
rm -rf "$S" "$ROOT/build/win-dl"; mkdir -p "$S/native/windows-x86_64" "$ROOT/build/win-dl"
curl -fsSL -o "$ROOT/build/win-dl/jre.zip" "$JRE_URL"
curl -fsSL -o "$S/RokuTerminalService.exe" "$WINSW_URL"
(cd "$ROOT/build/win-dl" && { unzip -q jre.zip 2>/dev/null || 7z x -y jre.zip >/dev/null || python -m zipfile -e jre.zip .; } && mv jdk-*-jre "$S/jre")
cp "$ROOT/dist/roku-terminal-server.jar" "$S/"
cp "$ROOT/native/build/windows-x86_64/rtconpty.exe" "$S/native/windows-x86_64/"
cp "$ROOT/LICENSE" "$S/LICENSE.txt"
VERSION="$(sed -n 's/.*APP = "\(.*\)";/\1/p' "$ROOT/server/src/main/java/org/rokuterminal/server/Version.java")"
(cd "$W" && "$MAKENSIS" -V2 -DVERSION="$VERSION" RokuTerminal.nsi)
echo "built dist/RokuTerminal-Server-Setup.exe"
