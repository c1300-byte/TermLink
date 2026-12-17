# Troubleshooting

Server log: `<home>/logs/server.0.log` (`roku-terminal-server config-path` shows `<home>`).
Status: `roku-terminal-server status`. TV app console: `telnet <TV-IP> 8085` (Developer Mode).

## The computer does not appear on the TV
* Is the server running? `roku-terminal-server status`.
* Same network? Discovery uses UDP broadcast, which does not cross routers, guest-network
  isolation or VPN boundaries. Use **Add computer** with the IP address instead.
* Firewall: allow UDP 47620 and TCP 47621–47622 (HOST_INSTALLATION.md › Firewall).
* Server log line `Discovery disabled: cannot use UDP port 47620` → another program uses the port.
* Wait up to 30 s, or choose **Refresh**.

## "Connection failed"
| Message | Meaning / fix |
|---|---|
| *No answer … (timed out)* | Server not running, wrong address/port, or firewall. |
| *requires an encrypted connection* | You chose *Unencrypted* but the server has `security.encryption=required`. Use *Encrypted*. |
| *certificate fingerprint does not match / changed since discovery* | Something answered with a different certificate. If you reinstalled the server or deleted `<home>/tls`, use **Forget certificate and pairing** on the computer's detail screen. Otherwise do not connect. |
| *HTTPS failed … certificate not trusted* | Same as above, or (open item U2) the TV rejected the pinned certificate — see SECURITY.md › TLS. |
| *pairing password is wrong* | Use the current password (`roku-terminal-server password`); it changes at every server restart. |
| *Too many failed attempts* | Wait (default 10 min) or restart the server. |
| *Access for this TV was revoked* | `roku-terminal-server unblock <device>` on the computer, then pair again. |
| *at most N terminals* | Close a tab, or raise `sessions.max`. |

## Connection works on the LAN but not from outside
Read HOST_INSTALLATION.md › Remote access. Check that TCP 47622 is forwarded to the right
computer, that your provider does not use CGNAT, and that the profile uses your public address
or DNS name.

## The terminal shows wrong characters
* Missing glyphs (boxes) for CJK/emoji: the bundled font does not contain them (COMPATIBILITY.md).
* Programs think the terminal is something else: the server sets `TERM=xterm-256color`; check
  your shell profile does not override `TERM`.
* Garbled line drawing in old programs: try `export NCURSES_NO_UTF8_ACS=1`.

## Keys do not work in a program
Use **Direct** mode on the on-screen keyboard (each key is sent immediately), or the keybind
panel for Ctrl/Alt/F-keys. Arrow keys on the remote always go to the terminal.

## Shell does not start
`roku-terminal-server shells` lists what was detected. Log lines `the shell could not be started`
or `PTY helper` errors: on Linux a `noexec` home prevents running the bundled helper — set
`pty.helper` to a copy of `rtpty` in an executable location. On Windows, ConPTY needs
Windows 10 1809 or newer.

## Programs in the terminal lack my PATH / desktop variables
The server (especially as a service) has its own environment. Keep `sessions.login_shell=true`,
put PATH changes in `~/.profile`, and see HOST_INSTALLATION.md › Background service.

## High latency
Encrypted transport on TVs without secure WebSocket uses HTTPS long-polling, which adds a little
latency. On a trusted network you can choose *Unencrypted* (warned) — or use a wired connection.
Lower `sessions.frame_interval_ms` only if the network is fast.
