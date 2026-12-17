# Roku Terminal network protocol — version 1.0

All messages are JSON objects with a type field `t`. The server writes **pure ASCII**
JSON (characters ≥ 0x7F are `\uXXXX`-escaped; characters outside the Basic Multilingual
Plane are replaced by U+25A1) so the TV never has to decode UTF-8 from a byte stream.

## Ports and transports

| Port (default) | Transport | Framing | Encrypted |
|---|---|---|---|
| UDP 47620 | discovery | one JSON object per datagram | no (public information only) |
| TCP 47621 | `tcp` | one JSON message per line (`\n`) | **no** |
| TCP 47622 | `wss` — `GET /v1/ws` WebSocket upgrade (RFC 6455) | one JSON message per text frame | TLS 1.2/1.3 |
| TCP 47622 | `https-poll` — HTTP/1.1 keep-alive | see below | TLS 1.2/1.3 |
| 127.0.0.1:47623 | admin (CLI only) | one JSON request/response line | loopback only |

### HTTPS endpoints (port 47622)

| Request | Purpose |
|---|---|
| `GET /v1/info` | server info (same as the `info` message) |
| `GET /v1/ca?nonce=N` | `{pem, fp, mac?}` — the server's CA certificate, its SHA-256 fingerprint (DER, lower-case hex) and `mac = HMAC-SHA256(password, "ca|"+N+"|"+fp)` when remote connections are allowed |
| `POST /v1/open` | create a long-poll connection → `{cid}` |
| `POST /v1/send?cid=` | body: JSON array of client messages |
| `GET /v1/poll?cid=&ack=S` | waits up to 20 s; returns `{seq, closed, m:[...]}` with every message numbered above `S`. Unacknowledged messages are re-sent, so a lost response loses nothing. |
| `POST /v1/close?cid=` | end the connection |

A long-poll connection is dropped after 45 s without a poll.

## Discovery

* TV → broadcast `255.255.255.255:47620`: ASCII `RKTERM1 DISCOVER <nonce>`.
* Server → unicast reply: info object with `"t":"here"` and `"n":<nonce>` (round trip = ping).
* Server → broadcast every 30 s on each interface broadcast address and 255.255.255.255:
  info object with `"t":"announce"`; on shutdown `"t":"gone"`.
* The server only starts discovery after every other component is ready.

Info object: `{id, name, os, version, proto:[1,0], tcp, tls, enc:"required|preferred|disabled", remote, addrs:[...], fp}`.

## Session messages

### Before authentication (any transport)
| TV → server | Server → TV |
|---|---|
| `{"t":"info"}` | info object |
| `{"t":"ca","nonce":N}` | `{"t":"ca",pem,fp,mac?}` |
| `{"t":"ping","n":X}` | `{"t":"pong","n":X}` |
| `{"t":"hello","proto":[1,0],"app":"0.1.0","device":{"id","name","model"}}` | `welcome` or `refused` |

`welcome`: `{proto, server:<info>, compat:"ok|minor|warn", warn?, nonce, local, encrypted, auth:"none|token|pair", paired, encWarn?}`

`refused`: `{code, msg}` with codes `encryption_required`, `remote_disabled`, `revoked`,
`blocked`, `no_access`, `bad_device`, `kicked`.

### Authentication
| TV → server | Meaning |
|---|---|
| `{"t":"auth","method":"token","proof":hex(HMAC-SHA256(token, "auth\|"+nonce+"\|"+deviceId))}` | paired TV |
| `{"t":"auth","method":"pair","proof":hex(HMAC-SHA256(P, "pair\|"+nonce+"\|"+deviceId))}` | first remote contact; `P` = password upper-cased without `-`/spaces |

Server: `{"t":"ready",perm,shells,defaultShell,maxSessions,scrollback,token?}` or
`{"t":"autherr",reason,msg,nonce,retry}` (a fresh nonce for the next attempt).

### Terminals
| TV → server | Server → TV |
|---|---|
| `{"t":"open","ref":R,"shell":"bash","cols":C,"rows":H}` | `{"t":"opened","ref":R,"s":SID,"shell","shellName","cols","rows"}` or `{"t":"openerr","ref":R,"msg"}` |
| `{"t":"watch","ref":R,"s":SID}` | `opened` with `"watch":true` (read-only view) |
| `{"t":"sessions"}` | `{"t":"sessions","list":[{s,shell,title,owner,cols,rows}]}` |
| `{"t":"view","s":[SID,...]}` | full frames for newly visible terminals; only visible terminals are streamed |
| `{"t":"in","s":SID,"d":"text","paste":false}` | — (newlines become CR; bracketed paste if `paste` and enabled) |
| `{"t":"key","s":SID,"k":"Up","m":["ctrl","alt","shift"],"n":1}` | — |
| `{"t":"resize","s":SID,"cols":C,"rows":H}` | full frame |
| `{"t":"scroll","s":SID,"off":N}` or `{"by":±N}` | frame of the history view |
| `{"t":"close","s":SID}` | `{"t":"closed","s":SID}` after the shutdown policy |
| `{"t":"prefs","defaultShell":"zsh"}` | remembered on the computer |
| `{"t":"shells"}` | `{"t":"shells","list","default"}` |
| `{"t":"bye"}` | `closed` per terminal, then `{"t":"byeok"}`, then the server closes |
| | `{"t":"exit","s","code","reason"}` process ended |
| | `{"t":"title","s","title"}` · `{"t":"bell","s"}` (max 1/s) |
| | `{"t":"clip","text"}` host clipboard (CLI or OSC 52) |
| | `{"t":"note","level":"info|important","msg"}` · `{"t":"err","code","msg","s"?}` |
| | `{"t":"ka"}` keep-alive after 15 s of silence |

Key names: single characters, `Enter Tab Backspace Escape Space Up Down Left Right Home End
Insert Delete PageUp PageDown F1`…`F12`.

### Frames
```
{"t":"f","s":SID,"c":COLS,"h":ROWS,"full":bool,
 "r":[[row, [[col,"text",fg,bg,flags], ...]], ...],
 "cur":[x,y,visible],"sb":[offset,historyLines],"alt":bool,"rv":bool}
```
* Only changed rows are included unless `full`.
* Colors: `-1` theme foreground, `-2` theme background, `0–255` xterm palette, `0x1000000|RRGGBB` true color. Inverse video is already applied.
* Flags: 1 bold, 2 dim, 4 italic, 8 underline, 128 strike-through.
* Blank cells with the default background are omitted; runs never start with them.

### Keep-alive and loss detection
* Either side sends something (`ping`/`ka`) after 15 s of silence.
* The server treats 50 s without data as a lost connection; the TV does the same.

## Versioning and compatibility

`proto: [major, minor]`. Same major → compatible (a different minor only produces an
informational note). Different major → the server warns (`compat:"warn"`) and still
continues, so an older TV app can try; unknown message types are answered with an `err`
and never close the connection. Releases bump the minor for additions and the major only
for incompatible changes. There is no automatic update check.

## Admin endpoint (CLI ↔ server, loopback only)

Request line: `{"token":<contents of admin.token>,"cmd":"status|password|regenerate|devices|revoke|unblock|forget|clip|shutdown","arg":"..."}`.
`admin.token` is created with owner-only permissions in the server's home directory.
