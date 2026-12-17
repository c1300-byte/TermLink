#!/bin/sh
# Runs the Android app's protocol core (pure Java) on the desktop JVM against two real host servers.
# Usage: android/scripts/test-core.sh   (needs dist/roku-terminal-server.jar; run scripts/build-server.sh first)
set -e
ROOT=$(cd "$(dirname "$0")/../.." && pwd)
JAR="$ROOT/dist/roku-terminal-server.jar"
OUT=$(mktemp -d)
unset JAVA_TOOL_OPTIONS _JAVA_OPTIONS
start() {  # home base extra
  printf 'network.plain_port=%d\nnetwork.tls_port=%d\nnetwork.discovery_port=%d\nnetwork.admin_port=%d\n%b' \
    $(($2+1)) $(($2+2)) $2 $(($2+3)) "$3" > "$1/server.conf"
  java -jar "$JAR" --home "$1" run > "$1/stdout.log" 2>&1 &
  echo $! > "$1/pid"
  for i in $(seq 100); do grep -q "ROKU TERMINAL SERVER" "$1/stdout.log" 2>/dev/null && break; sleep 0.1; done
}
H1=$(mktemp -d); H2=$(mktemp -d)
start "$H1" 47900 "security.encryption=preferred\n"
start "$H2" 47950 "security.encryption=required\nsecurity.local_requires_pairing=true\n"
PW=$(grep "pairing password:" "$H2/stdout.log" | head -1 | cut -d: -f2 | tr -d ' ')
trap 'kill $(cat "$H1/pid") $(cat "$H2/pid") 2>/dev/null; rm -rf "$OUT"' EXIT
javac -d "$OUT" "$ROOT"/android/src/org/termlink/android/core/*.java "$ROOT/android/test/CoreTest.java"
java -cp "$OUT" CoreTest 47900 47950 "$PW"
