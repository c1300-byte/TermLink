#!/bin/sh
# Builds the portable host server JAR: dist/roku-terminal-server.jar
# Requirements: JDK 17 or newer (javac, jar). No other build tools, no downloads.
# The native PTY helpers (native/build.sh) are embedded if they have been built.
set -eu
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
SRC="$ROOT/server/src/main/java"
RES="$ROOT/server/src/main/resources"
OUT="$ROOT/server/build"
VERSION="$(sed -n 's/.*APP = "\(.*\)";/\1/p' "$SRC/org/rokuterminal/server/Version.java")"
unset JAVA_TOOL_OPTIONS _JAVA_OPTIONS 2>/dev/null || true
rm -rf "$OUT"
mkdir -p "$OUT/classes" "$ROOT/dist"
find "$SRC" -name '*.java' > "$OUT/sources.txt"
javac --release 17 -encoding UTF-8 -Xlint:all,-serial -d "$OUT/classes" @"$OUT/sources.txt"
cp -R "$RES/." "$OUT/classes/"
cp "$ROOT/LICENSE" "$OUT/classes/LICENSE"
for p in linux-x86_64/rtpty windows-x86_64/rtconpty.exe; do
  if [ -f "$ROOT/native/build/$p" ]; then
    mkdir -p "$OUT/classes/native/$(dirname "$p")"
    cp "$ROOT/native/build/$p" "$OUT/classes/native/$p"
  else
    echo "note: native/build/$p not built; the JAR will not contain it (run native/build.sh)" >&2
  fi
done
cat > "$OUT/MANIFEST.MF" <<MF
Main-Class: org.rokuterminal.server.Main
Implementation-Title: Roku Terminal Server
Implementation-Version: $VERSION
License: GPL-3.0-or-later
MF
jar --create --file "$ROOT/dist/roku-terminal-server.jar" --manifest "$OUT/MANIFEST.MF" -C "$OUT/classes" .
echo "built dist/roku-terminal-server.jar ($VERSION)"
