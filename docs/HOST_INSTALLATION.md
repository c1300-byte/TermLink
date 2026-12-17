# Installing the host server

The server needs **Java 17 or newer** unless you use a package with a bundled runtime
(AppImage, Windows installer). It uses about 65 MB of memory when idle and almost no CPU.

| Package | File | Java | Status |
|---|---|---|---|
| Portable JAR (Linux/Windows) | `dist/roku-terminal-server.jar` | system Java 17+ | built and tested on Linux |
| Debian/Ubuntu package | `dist/roku-terminal-server_0.1.0_amd64.deb` | system Java 17+ | built and tested (extracted layout) |
| AppImage (any x86-64 Linux, glibc 2.17+) | `RokuTerminal-Server-x86_64.AppImage` | bundled Temurin 21 | recipe `scripts/build-appimage.sh`, built by CI — not yet built |
| Windows installer | `RokuTerminal-Server-Setup.exe` | bundled Temurin 21 | recipe `scripts/build-windows-installer.sh`, built by CI — not yet built |

## Linux

### Debian 13 / Ubuntu (.deb)
```sh
sudo apt install ./roku-terminal-server_0.1.0_amd64.deb     # pulls in default-jre-headless if needed
roku-terminal-server            # run in the foreground; shows addresses and the pairing password
```
Keep it running in the background, also after you close the terminal or log out:
```sh
systemctl --user enable --now roku-terminal
loginctl enable-linger "$USER"        # keep user services running after logout / after boot
roku-terminal-server password         # show the remote pairing password at any time
```
System-wide alternative (one instance per account): `sudo systemctl enable --now roku-terminal@alice`.

Remove: `systemctl --user disable --now roku-terminal; sudo apt remove roku-terminal-server`.
Your settings stay in `~/.config/roku-terminal` (delete it to remove paired TVs and certificates).

### Any distribution (portable JAR)
```sh
java -jar roku-terminal-server.jar              # foreground
setsid -f java -jar roku-terminal-server.jar run >/dev/null 2>&1   # detached
java -jar roku-terminal-server.jar stop
```
The JAR contains the static `rtpty` helper and extracts it to `~/.config/roku-terminal/native/`.
If your home is mounted `noexec`, copy `rtpty` elsewhere and set `pty.helper`.

### AppImage
```sh
chmod +x RokuTerminal-Server-x86_64.AppImage
./RokuTerminal-Server-x86_64.AppImage            # run
./RokuTerminal-Server-x86_64.AppImage start      # detached; then: ... status | password | stop
```

### Background service vs interactive session (Linux)
A systemd service does not inherit your desktop session: `DISPLAY`, `WAYLAND_DISPLAY`,
SSH agent and some PATH additions are missing. Login shells (`sessions.login_shell=true`)
load `~/.profile`/`~/.bash_profile`, which fixes PATH for most setups. GUI programs started
from a terminal on the TV will not appear on your desktop unless you export the display.

## Windows 10 1809+ / Windows 11

### Installer (recommended)
Run `RokuTerminal-Server-Setup.exe`. Components:
* **Server** (required) — installs to `C:\Program Files\RokuTerminal` with a private Java runtime.
* **Windows Firewall rule** (private networks only) — TCP 47621–47622, UDP 47620.
* **Start automatically when I sign in** (default) — a scheduled task running as you, no window.
* **Windows service** (optional) — keeps running after sign-out; asks for **your** account
  and password (do not use LocalSystem: it would give SYSTEM shells).

Start menu: *Roku Terminal Server (console)*, *Start server in background*, *Show pairing
password*, *Server status*, *Stop server*. Command line:
`"C:\Program Files\RokuTerminal\roku-terminal-server.cmd" password`.

Uninstall from *Settings › Apps*. Settings, paired TVs and certificates remain in
`%APPDATA%\RokuTerminal`.

### Portable JAR on Windows
```bat
java -jar roku-terminal-server.jar
start "" javaw -jar roku-terminal-server.jar run      &rem background, no window
java -jar roku-terminal-server.jar stop
```
The JAR contains `rtconpty.exe` (ConPTY helper). Windows Defender SmartScreen may ask
once because the helper is unsigned.

### Service vs interactive (Windows)
Services run in session 0 without your desktop. Shells work (ConPTY works in services —
Windows' own OpenSSH server uses it), but programs that open windows will not be visible,
and the clipboard command `clip --system` must be run from your desktop session.

## Firewall

| Port | Protocol | Needed for |
|---|---|---|
| 47620 | UDP | automatic discovery (local network only — never forward it) |
| 47621 | TCP | unencrypted connections, pings of saved plain profiles |
| 47622 | TCP | encrypted connections (default) |

Linux examples: `sudo ufw allow from 192.168.1.0/24 to any port 47620:47622 proto tcp`
and `... proto udp`; firewalld: `sudo firewall-cmd --add-port=47620/udp --add-port=47621-47622/tcp --permanent`.

## Remote access (outside your home network)

**Listening on a port does not make your computer reachable from the Internet.** Choose one:

1. **VPN (recommended).** WireGuard, Tailscale, ZeroTier or your router's VPN put the TV's
   network and the computer in one private network. No ports are exposed. Add the VPN subnet to
   `network.local_networks` if you want it treated as local, or keep it remote (password pairing).
   Note: the Roku itself cannot run VPN software; the VPN must be on the router of the TV's
   network (site-to-site) or the computer must be reachable through one.
2. **Port forwarding.** On the computer's router forward TCP **47622** (encrypted) to the
   computer's LAN address. Then add a profile on the TV with your public IP or host name.
   * Use a dynamic-DNS name if your public IP changes, and add it to `security.tls_extra_names`.
   * Keep `security.encryption=required` and never forward 47621 (unencrypted) or 47620 (UDP).
   * The first connection asks for the pairing password.
3. **IPv6.** If both networks have IPv6, allow inbound TCP 47622 to the computer in the router's
   IPv6 firewall and connect to the computer's global IPv6 address.

**NAT limitations:** behind carrier-grade NAT (CGNAT; many mobile and some fibre providers) or a
double NAT you cannot receive inbound connections with port forwarding — use a VPN that works
outbound (Tailscale/ZeroTier) or IPv6. No relay service is provided or required.

**Host names:** any DNS name that resolves to your public address works (`rt://myhome.example.net:47622`).
