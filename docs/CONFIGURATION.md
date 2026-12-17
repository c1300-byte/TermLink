# Server configuration

File: `server.conf` in the server's home directory (`roku-terminal-server config-path`).

| OS | Home directory |
|---|---|
| Linux | `$XDG_CONFIG_HOME/roku-terminal` or `~/.config/roku-terminal` |
| Windows | `%APPDATA%\RokuTerminal` |
| any | `$ROKU_TERMINAL_HOME`, or `--home DIR` on the command line; `--config FILE` for another file |

The file is created with comments on first start (see
`server/src/main/resources/default-server.conf`). Syntax: Java properties (`key = value`,
`#` comments, `\\` for a backslash). Restart the server after changes. Unknown keys produce
warnings; invalid values stop the server with an explanation.

| Key | Default | Meaning |
|---|---|---|
| `server.name` | host name | name shown on the TV |
| `network.bind_address` | `0.0.0.0` | listen address (all IPv4 interfaces) |
| `network.tls_port` | `47622` | encrypted port (0 = off) |
| `network.plain_port` | `47621` | unencrypted port (0 = off); also answers info/ping |
| `network.discovery_port` | `47620` | UDP discovery |
| `network.discovery_enabled` | `true` | broadcast and answer probes |
| `network.announce_interval_seconds` | `30` | broadcast period |
| `network.admin_port` | `47623` | loopback admin port for the CLI |
| `network.allowed_connection_methods` | `local,remote` | which kinds of TV may connect |
| `network.allowed_clients` | *(empty = all)* | CIDR allow list, e.g. `192.168.1.40/32` |
| `network.local_networks` | `auto` | what counts as local; `auto` = interface subnets, plus CIDRs |
| `security.encryption` | `required` | `required` · `preferred` (both) · `disabled` (warned) |
| `security.local_requires_pairing` | `false` | require the password for local TVs too |
| `security.max_failed_attempts` | `5` | before a temporary block |
| `security.block_minutes` | `10` | block length (doubles on repeat) |
| `security.tls_extra_names` | *(empty)* | extra certificate names (DDNS name, public IP) |
| `security.max_clients` | `4` | simultaneously connected TVs |
| `access.local_permission` | `full` | `full` · `readonly` · `restricted` · `none` |
| `access.remote_permission` | `full` | same values |
| `access.restricted_shells` | *(empty)* | shell ids or paths allowed with `restricted` |
| `sessions.max` | `8` | terminals open at once (all TVs) |
| `sessions.scrollback_lines` | `2000` | history per terminal (kept on the host) |
| `sessions.default_shell` | *(empty)* | shell id; empty = remembered choice, `$SHELL`, bash / PowerShell |
| `sessions.login_shell` | `true` | start POSIX shells as login shells (`-l`) |
| `sessions.start_directory` | home | starting directory |
| `sessions.frame_interval_ms` | `33` | minimum time between screen updates |
| `sessions.extra_shells` | *(empty)* | extra shell paths |
| `shutdown.hangup_timeout_ms` | `5000` | wait after hang-up |
| `shutdown.terminate_timeout_ms` | `3000` | wait after SIGTERM before killing |
| `clipboard.osc52` | `true` | forward program clipboard writes (OSC 52) to the TV |
| `clipboard.max_bytes` | `65536` | clipboard size limit |
| `logging.level` | `INFO` | `SEVERE`, `WARNING`, `INFO`, `FINE` |
| `logging.file` | `true` | write `logs/server.N.log` |
| `logging.max_file_kb` / `logging.file_count` | `1024` / `3` | log rotation |
| `pty.helper` | *(bundled)* | path to `rtpty` / `rtconpty.exe` |

### Other files in the home directory
| File | Content |
|---|---|
| `devices.json` | known TVs: id, name, last IP, pairing token, blocked, per-device `permission` (owner-only) |
| `state.json` | server id, remembered default shell |
| `tls/` | private CA and server certificate (owner-only) |
| `admin.token` | secret for the CLI while the server runs (owner-only) |
| `logs/` | rotating logs (the pairing password is never logged) |

### Examples
Accept only one TV, no remote access:
```properties
network.allowed_connection_methods = local
network.allowed_clients = 192.168.1.40/32
```
Remote access through a dynamic DNS name:
```properties
security.tls_extra_names = myhome.example.net
access.remote_permission = full
```
Read-only TVs on the LAN, full access only for paired ones:
```properties
access.local_permission = readonly
security.local_requires_pairing = false
```
(then set `"permission":"full"` for a device in `devices.json` while the server is stopped).

## TV settings (in the app: Settings)

Font size (small/medium/large/x-large), theme (Green phosphor, Amber monitor, IBM white,
Classic VGA, High contrast), terminal size (auto / 80×24 / 100×30 / 120×36 / 132×43 — fixed
sizes choose the largest font that fits), scrollback request, bold as bright colors, button
hints, keyboard position (auto/top/bottom), phone keyboard target in split mode,
encrypted transport (auto/HTTPS only), discovery on/off, reset keybinds, forget all
certificates and pairings.
