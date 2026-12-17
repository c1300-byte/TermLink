#!/bin/sh
# Builds dist/RokuTerminal-Server-x86_64.AppImage with a bundled Java runtime (Eclipse Temurin 21 JRE,
# GPLv2 + Classpath Exception) so it runs on Linux distributions without Java (glibc 2.17+).
# Requirements: curl, tar, a built JAR + native helper. Downloads Temurin JRE and appimagetool.
# NOT run in the original development environment (see docs/TESTING.md) - built by CI.
set -eu
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
JRE_URL="${JRE_URL:-https://github.com/adoptium/temurin21-binaries/releases/download/jdk-21.0.5%2B11/OpenJDK21U-jre_x64_linux_hotspot_21.0.5_11.tar.gz}"
TOOL_URL="${TOOL_URL:-https://github.com/AppImage/appimagetool/releases/download/continuous/appimagetool-x86_64.AppImage}"
[ -f "$ROOT/dist/roku-terminal-server.jar" ] || "$ROOT/scripts/build-server.sh"
[ -f "$ROOT/native/build/linux-x86_64/rtpty" ] || "$ROOT/native/build.sh"
W="$ROOT/build/appimage"; A="$W/RokuTerminal.AppDir"
rm -rf "$W"; mkdir -p "$A/usr/bin" "$A/usr/lib/roku-terminal/native/linux-x86_64" "$W/dl"
curl -fsSL -o "$W/dl/jre.tar.gz" "$JRE_URL"
curl -fsSL -o "$W/dl/appimagetool" "$TOOL_URL"; chmod +x "$W/dl/appimagetool"
mkdir -p "$A/usr/lib/roku-terminal/jre"
tar -xzf "$W/dl/jre.tar.gz" -C "$A/usr/lib/roku-terminal/jre" --strip-components=1
install -m 0644 "$ROOT/dist/roku-terminal-server.jar" "$A/usr/lib/roku-terminal/"
install -m 0755 "$ROOT/native/build/linux-x86_64/rtpty" "$A/usr/lib/roku-terminal/native/linux-x86_64/"
install -m 0755 "$ROOT/packaging/linux/roku-terminal-server" "$A/usr/bin/"
install -m 0755 "$ROOT/packaging/appimage/AppRun" "$A/AppRun"
install -m 0644 "$ROOT/packaging/appimage/roku-terminal-server.desktop" "$A/"
install -m 0644 "$ROOT/roku/images/icon_focus_hd.png" "$A/roku-terminal-server.png"
ARCH=x86_64 "$W/dl/appimagetool" --appimage-extract-and-run "$A" "$ROOT/dist/RokuTerminal-Server-x86_64.AppImage"
echo "built dist/RokuTerminal-Server-x86_64.AppImage"
