#!/bin/sh
# Builds the native PTY helpers. Output: native/build/{linux-x86_64/rtpty,windows-x86_64/rtconpty.exe}
# Linux helper: gcc static build (runs on old and new x86-64 distributions).
# Windows helper: cross-compiled with Zig (pip install ziglang) or x86_64-w64-mingw32-gcc.
set -eu
cd "$(dirname "$0")"
mkdir -p build/linux-x86_64 build/windows-x86_64
CC_LINUX="${CC_LINUX:-gcc}"
if "$CC_LINUX" -O2 -Wall -Wextra -static -o build/linux-x86_64/rtpty linux/rtpty.c -lutil 2>build/linux.log; then
  echo "built native/build/linux-x86_64/rtpty (static)"
else
  cat build/linux.log
  echo "static link failed, trying dynamic"; "$CC_LINUX" -O2 -Wall -o build/linux-x86_64/rtpty linux/rtpty.c -lutil
fi
strip build/linux-x86_64/rtpty 2>/dev/null || true
if command -v x86_64-w64-mingw32-gcc >/dev/null 2>&1; then
  x86_64-w64-mingw32-gcc -O2 -Wall -o build/windows-x86_64/rtconpty.exe windows/rtconpty.c -lshell32
elif python3 -m ziglang version >/dev/null 2>&1; then
  python3 -m ziglang cc -target x86_64-windows-gnu -O2 -Wall -o build/windows-x86_64/rtconpty.exe windows/rtconpty.c -lshell32
  rm -f build/windows-x86_64/rtconpty.pdb
else
  echo "WARNING: no Windows cross compiler (install mingw-w64 or 'pip install ziglang'); skipping rtconpty.exe" >&2
fi
ls -l build/*/
