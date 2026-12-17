# Security

Roku Terminal gives a TV **full shell access to your computer**, as your user account.
Read this page before enabling remote access.

## Threat model in one table

| Situation | Default protection | Residual risk |
|---|---|---|
| Someone on your Wi-Fi/LAN | No password for local TVs (project requirement). Encryption on. | Anyone who can run the Roku app (or a protocol client) on your local network can open a shell. Use `security.local_requires_pairing=true`, `network.allowed_clients=<TV IP>/32`, or a separate guest network if that is not acceptable. |
| Eavesdropping on the network | TLS 1.2/1.3 (secure WebSocket or HTTPS) by default | If you set `security.encryption=preferred/disabled` or choose *Unencrypted* on the TV, everything you type (including passwords) is readable on the network. Both server and TV show warnings. |
| Someone on the Internet | Remote connections need pairing with the 80-bit password; then a 256-bit device token | Exposing the port forwards attackers to the login step; rate limiting slows guessing. Prefer a VPN. |
| Man-in-the-middle on first contact | Local: trust on first use (the CA fingerprint is shown in the server banner and compared with the discovery announcement). Remote: the certificate is verified with `HMAC(password, fingerprint)` before anything else is sent. | Local first contact on a hostile LAN can be intercepted. Compare the fingerprint if in doubt. |
| Stolen TV / registry | Device tokens are per TV | `roku-terminal-server revoke <device>` disconnects it immediately and blocks it. |

## What is "local"?

A client is local if its address is loopback, link-local, or inside the subnet of one of the
computer's network interfaces (`network.local_networks=auto`). Add CIDRs (e.g. a VPN subnet)
to treat them as local. Port-forwarded Internet connections are always remote.

## Pairing and tokens

* A new 16-character password (`ABCD-EFGH-JKMN-PQRS`, 80 bits, no ambiguous characters) is
  generated at every server start. Show it with `roku-terminal-server password`; it is printed
  in the console banner but **never written to log files**.
* `password --regenerate` invalidates the old password for new pairings; paired TVs keep working.
* The TV never sends the password: it answers `HMAC-SHA256(password, "pair|nonce|deviceId")`
  for a fresh server nonce. Later connections answer `HMAC-SHA256(token, "auth|nonce|deviceId")`.
* Tokens are stored in `devices.json` (owner-only file permissions on Linux/macOS file systems;
  under `%APPDATA%` on Windows) and in the TV's app registry.
* After `security.max_failed_attempts` failures (default 5) an address is blocked for
  `security.block_minutes` (default 10), doubling on repeated offences.

## TLS

* `TlsManager` uses the JDK's `keytool` to create a private certificate authority (RSA-2048,
  20 years) and a server certificate (825 days) whose names list the computer's addresses,
  host name and `security.tls_extra_names`. The server certificate is re-issued automatically
  when addresses change; the CA (what the TV pins) stays the same.
* Files: `<home>/tls/ca.p12`, `server.p12`, `keystore.pass` (all owner-only).
* The TV pins the CA certificate per computer. **Forget certificate and pairing** on the TV
  (computer detail screen) is needed after deleting `<home>/tls` or reinstalling.
* Protocols: TLS 1.3 and 1.2 only.
* The Roku side uses Roku OS TLS (`roWebSocket`, `roUrlTransfer`) with the pinned CA as the only
  trusted certificate (`SetCertificatesFile`) and host-name checking disabled (trust comes from
  the pin, so changing IP addresses do not break connections).

**Open item (needs the physical TV):** whether Roku OS accepts a certificate file written to
`tmp:` at run time. If it does not, the encrypted connection will fail with a certificate error
and the safe fallbacks are: (a) use a VPN and the unencrypted transport inside it, or
(b) a future build that embeds the CA in the package (`pkg:`) for a specific computer.

## Permissions

`access.local_permission`, `access.remote_permission` (and per device in `devices.json`):

* `full` — normal terminal access.
* `readonly` — can only *watch* terminals opened by another TV; all input is refused.
* `restricted` — only shells listed in `access.restricted_shells` (e.g. `rbash`) can be started.
* `none` — refused.

## Services and accounts

* Run the server as **your** user. On Linux use the systemd *user* unit, or the
  `roku-terminal@<user>` system unit. Never run it as root unless you intend root shells.
* On Windows the default is a sign-in scheduled task (your account). The optional service asks
  for an account — do **not** use LocalSystem (it would give SYSTEM shells).

## Reporting vulnerabilities

Please open a GitHub security advisory (private) rather than a public issue.
