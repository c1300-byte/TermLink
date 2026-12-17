#!/bin/sh
# Optional: upload dist/RokuTerminal-Roku.zip to a Roku in Developer Mode.
# Usage: scripts/roku-sideload.sh <tv-ip-address>
# You will be asked for the developer password you chose when enabling Developer Mode.
# (Same as using the web page http://<tv-ip-address> described in docs/ROKU_INSTALLATION.md.)
set -eu
[ $# -ge 1 ] || { echo "usage: $0 <tv-ip-address>"; exit 2; }
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
ZIP="$ROOT/dist/RokuTerminal-Roku.zip"
[ -f "$ZIP" ] || { echo "Build first: scripts/build-roku.sh"; exit 1; }
printf "Roku developer password for user 'rokudev': "
stty -echo 2>/dev/null || true; read -r PASS; stty echo 2>/dev/null || true; echo
curl --fail-with-body -sS --digest -u "rokudev:$PASS" \
  -F "mysubmit=Install" -F "archive=@$ZIP" "http://$1/plugin_install" | sed -n 's/.*<font color="red">\(.*\)<\/font>.*/\1/p'
echo "Done. If no error is shown above, Roku Terminal is installed (see 'dev' app on the home screen)."
