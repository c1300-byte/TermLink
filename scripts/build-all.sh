#!/bin/sh
# Builds everything that can be built on Linux without extra downloads:
#   native helpers, portable JAR, Debian package, Roku package.
# AppImage and the Windows installer: scripts/build-appimage.sh, scripts/build-windows-installer.sh
set -eu
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
"$ROOT/native/build.sh"
"$ROOT/scripts/build-server.sh"
"$ROOT/scripts/build-deb.sh"
"$ROOT/scripts/build-roku.sh"
ls -l "$ROOT/dist"
