#!/bin/sh
# Builds the Roku Developer Mode package: dist/RokuTerminal-Roku.zip
# Requirements: zip. Optional: Node.js + brighterscript for validation
#   (npm install -g brighterscript   or   set BSC=/path/to/bsc).
set -eu
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
APP="$ROOT/roku"
OUT="$ROOT/dist/RokuTerminal-Roku.zip"
mkdir -p "$ROOT/dist"
BSC="${BSC:-$(command -v bsc || true)}"
if [ -n "$BSC" ]; then
  echo "Validating BrightScript with $BSC ..."
  (cd "$APP" && "$BSC" --project bsconfig.json --createPackage false >/tmp/rt-bsc.log 2>&1) || { cat /tmp/rt-bsc.log; echo "Validation failed" >&2; exit 1; }
  grep -q "Found [1-9][0-9]* error" /tmp/rt-bsc.log && { cat /tmp/rt-bsc.log; exit 1; }
  echo "Validation passed."
else
  echo "note: brighterscript (bsc) not found; skipping validation" >&2
fi
rm -f "$OUT"
cd "$APP"
# manifest must be at the root of the archive; only runtime files are packaged
zip -q -9 -r "$OUT" manifest source components images fonts -x '*.DS_Store'
echo "built dist/RokuTerminal-Roku.zip ($(wc -c < "$OUT") bytes)"
