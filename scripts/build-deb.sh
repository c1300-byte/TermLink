#!/bin/sh
# Builds dist/roku-terminal-server_<version>_amd64.deb (uses the system Java 17+).
# Requirements: dpkg-deb, a built JAR (scripts/build-server.sh) and native/build.sh output.
set -eu
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
VERSION="$(sed -n 's/.*APP = "\(.*\)";/\1/p' "$ROOT/server/src/main/java/org/rokuterminal/server/Version.java")"
[ -f "$ROOT/dist/roku-terminal-server.jar" ] || "$ROOT/scripts/build-server.sh"
[ -f "$ROOT/native/build/linux-x86_64/rtpty" ] || "$ROOT/native/build.sh"
P="$ROOT/build/deb/roku-terminal-server"
rm -rf "$ROOT/build/deb"; mkdir -p "$P/DEBIAN" "$P/usr/bin" "$P/usr/lib/roku-terminal/native/linux-x86_64" \
  "$P/usr/lib/systemd/user" "$P/usr/lib/systemd/system" "$P/usr/share/doc/roku-terminal-server"
install -m 0644 "$ROOT/dist/roku-terminal-server.jar" "$P/usr/lib/roku-terminal/"
install -m 0755 "$ROOT/native/build/linux-x86_64/rtpty" "$P/usr/lib/roku-terminal/native/linux-x86_64/"
install -m 0755 "$ROOT/packaging/linux/roku-terminal-server" "$P/usr/bin/"
install -m 0644 "$ROOT/packaging/linux/roku-terminal.service" "$P/usr/lib/systemd/user/"
install -m 0644 "$ROOT/packaging/linux/roku-terminal@.service" "$P/usr/lib/systemd/system/"
install -m 0644 "$ROOT/README.md" "$P/usr/share/doc/roku-terminal-server/README.md"
cat > "$P/usr/share/doc/roku-terminal-server/copyright" <<CP
Format: https://www.debian.org/doc/packaging-manuals/copyright-format/1.0/
Upstream-Name: Roku Terminal
Files: *
Copyright: 2026 Roku Terminal contributors
License: GPL-3+
 On Debian systems the full text is in /usr/share/common-licenses/GPL-3.
CP
SIZE=$(du -sk "$P/usr" | cut -f1)
cat > "$P/DEBIAN/control" <<CTL
Package: roku-terminal-server
Version: $VERSION
Section: net
Priority: optional
Architecture: amd64
Depends: default-jre-headless (>= 2:1.17) | java17-runtime-headless
Installed-Size: $SIZE
Maintainer: Roku Terminal contributors <roku-terminal@users.noreply.github.com>
Homepage: https://github.com/roku-terminal/roku-terminal
Description: Host server for Roku Terminal (use your computer's shells from a Roku TV)
 Runs real shells (bash, zsh, fish, ...) in pseudo-terminals and streams them
 to the Roku Terminal app. Local network discovery, TLS encryption by default,
 password pairing for remote TVs. No cloud service, no account.
CTL
cat > "$P/DEBIAN/postinst" <<'PI'
#!/bin/sh
set -e
if [ "$1" = "configure" ]; then
  echo "Roku Terminal server installed. Start it for your user with:"
  echo "    systemctl --user enable --now roku-terminal      (and optionally: loginctl enable-linger \$USER)"
  echo "or run it in the foreground with: roku-terminal-server"
  command -v systemctl >/dev/null 2>&1 && systemctl daemon-reload >/dev/null 2>&1 || true
fi
exit 0
PI
cat > "$P/DEBIAN/postrm" <<'PR'
#!/bin/sh
set -e
command -v systemctl >/dev/null 2>&1 && systemctl daemon-reload >/dev/null 2>&1 || true
exit 0
PR
chmod 0755 "$P/DEBIAN/postinst" "$P/DEBIAN/postrm"
OUT="$ROOT/dist/roku-terminal-server_${VERSION}_amd64.deb"
dpkg-deb --root-owner-group --build "$P" "$OUT" >/dev/null
echo "built $(basename "$OUT")"
