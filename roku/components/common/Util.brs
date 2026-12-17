' Roku Terminal - shared helpers (included by components)
' Copyright (C) 2026 Roku Terminal contributors
' SPDX-License-Identifier: GPL-3.0-or-later

' ---------------------------------------------------------------- layout

' Scales a length designed for 1280x720 to the current UI resolution.
function px(v as float) as integer
    sc = 1.0
    if m.global <> invalid and m.global.scale <> invalid and m.global.scale > 0 then sc = m.global.scale
    return Int(v * sc + 0.5)
end function

function mkFont(size as integer, bold = false as boolean) as object
    f = CreateObject("roSGNode", "Font")
    if bold then
        f.uri = "pkg:/fonts/DejaVuSansMono-Bold.ttf"
    else
        f.uri = "pkg:/fonts/DejaVuSansMono.ttf"
    end if
    f.size = size
    return f
end function

function mkLabel(parent as object, text as string, font as object, color as string, x as float, y as float) as object
    l = CreateObject("roSGNode", "Label")
    l.text = text
    l.font = font
    l.color = color
    l.translation = [x, y]
    if parent <> invalid then parent.appendChild(l)
    return l
end function

function mkRect(parent as object, x as float, y as float, w as float, h as float, color as string) as object
    r = CreateObject("roSGNode", "Rectangle")
    r.translation = [x, y]
    r.width = w
    r.height = h
    r.color = color
    if parent <> invalid then parent.appendChild(r)
    return r
end function

' Measures the advance of one character cell for a monospaced font.
function measureCell(font as object) as object
    l = CreateObject("roSGNode", "Label")
    l.font = font
    l.text = String(100, "M")
    b = l.boundingRect()
    w = b.width / 100.0
    l.text = "Mg|"
    h = l.boundingRect().height
    if w <= 0 then w = font.size * 0.602
    if h <= 0 then h = font.size * 1.18
    return { w: w, h: h }
end function

' ---------------------------------------------------------------- strings and numbers

function hex2(n as integer) as string
    d = "0123456789ABCDEF"
    return Mid(d, ((n >> 4) and 15) + 1, 1) + Mid(d, (n and 15) + 1, 1)
end function

function rgbStr(r as integer, g as integer, b as integer) as string
    return "0x" + hex2(r) + hex2(g) + hex2(b) + "FF"
end function

function intStr(n as dynamic) as string
    if n = invalid then return ""
    return StrI(Int(n)).Trim()
end function

function padRight(s as string, n as integer) as string
    if Len(s) >= n then return Left(s, n)
    return s + String(n - Len(s), " ")
end function

function isStr(v as dynamic) as boolean
    return v <> invalid and GetInterface(v, "ifString") <> invalid
end function

function isArr(v as dynamic) as boolean
    return v <> invalid and GetInterface(v, "ifArray") <> invalid
end function

function isAA(v as dynamic) as boolean
    return v <> invalid and GetInterface(v, "ifAssociativeArray") <> invalid
end function

function toInt(v as dynamic, def as integer) as integer
    if v = invalid then return def
    if isStr(v) then
        if v = "" then return def
        return Int(Val(v))
    end if
    return Int(v)
end function

' Accepts "host", "host:port", "rt://host:port", "https://host:port/", "[v6]:port".
function parseHostPort(text as string, defPort as integer) as object
    t = text.Trim()
    p = Instr(1, t, "://")
    if p > 0 then t = Mid(t, p + 3)
    slash = Instr(1, t, "/")
    if slash > 0 then t = Left(t, slash - 1)
    host = t
    port = defPort
    if Left(t, 1) = "[" then
        e = Instr(1, t, "]")
        if e > 0 then
            host = Mid(t, 2, e - 2)
            rest = Mid(t, e + 1)
            if Left(rest, 1) = ":" then port = toInt(Mid(rest, 2), defPort)
        end if
    else
        c = Instr(1, t, ":")
        if c > 0 and Instr(c + 1, t, ":") = 0 then
            host = Left(t, c - 1)
            port = toInt(Mid(t, c + 1), defPort)
        end if
    end if
    return { host: host, port: port }
end function

' Character carried by a "Lit_" key event. Some senders URL-encode it (Lit_%20).
function litChar(key as string) as string
    ch = Mid(key, 5)
    if Len(ch) = 3 and Left(ch, 1) = "%" then
        v = Val(Mid(ch, 2), 16)
        if v > 0 then return Chr(v)
    end if
    return ch
end function

' ---------------------------------------------------------------- time

function nowSec() as integer
    dt = CreateObject("roDateTime")
    return dt.AsSeconds()
end function

function fmtTime(sec as dynamic) as string
    if sec = invalid or sec = 0 then return "Not Used"
    dt = CreateObject("roDateTime")
    dt.FromSeconds(sec)
    dt.ToLocalTime()
    return intStr(dt.GetYear()) + "-" + Right("0" + intStr(dt.GetMonth()), 2) + "-" + Right("0" + intStr(dt.GetDayOfMonth()), 2) + " " + Right("0" + intStr(dt.GetHours()), 2) + ":" + Right("0" + intStr(dt.GetMinutes()), 2)
end function

' ---------------------------------------------------------------- registry (16 KB limit per app)

function regRead(key as string, def as dynamic) as dynamic
    sec = CreateObject("roRegistrySection", "RokuTerminal")
    if sec.Exists(key) then return sec.Read(key)
    return def
end function

sub regWrite(key as string, value as string)
    sec = CreateObject("roRegistrySection", "RokuTerminal")
    sec.Write(key, value)
    sec.Flush()
end sub

function regReadJson(key as string, def as dynamic) as dynamic
    s = regRead(key, "")
    if s = "" then return def
    v = ParseJson(s)
    if v = invalid then return def
    return v
end function

sub regWriteJson(key as string, value as dynamic)
    regWrite(key, FormatJson(value))
end sub

function deviceId() as string
    id = regRead("deviceId", "")
    if id = "" then
        id = CreateObject("roDeviceInfo").GetRandomUUID()
        regWrite("deviceId", id)
    end if
    return id
end function

' ---------------------------------------------------------------- crypto (Roku OS built-ins only)

function sha256HexOfBytes(ba as object) as string
    d = CreateObject("roEVPDigest")
    d.Setup("sha256")
    return LCase(d.Process(ba))
end function

function hmacHex(key as string, msg as string) as string
    h = CreateObject("roHMAC")
    k = CreateObject("roByteArray")
    k.FromAsciiString(key)
    if h.Setup("sha256", k) <> 0 then return ""
    b = CreateObject("roByteArray")
    b.FromAsciiString(msg)
    return LCase(h.Process(b).ToHexString())
end function

function normPw(pw as string) as string
    s = UCase(pw)
    out = ""
    for i = 1 to Len(s)
        c = Mid(s, i, 1)
        if c <> "-" and c <> " " then out = out + c
    end for
    return out
end function

' SHA-256 of the DER bytes inside a PEM certificate, lower-case hex.
function pemFingerprint(pem as string) as string
    b64 = ""
    for each line in pem.Split(Chr(10))
        line = line.Trim()
        if line <> "" and Left(line, 5) <> "-----" then b64 = b64 + line
    end for
    ba = CreateObject("roByteArray")
    ba.FromBase64String(b64)
    if ba.Count() = 0 then return ""
    return sha256HexOfBytes(ba)
end function

function randomHex(n as integer) as string
    s = ""
    for i = 1 to n
        s = s + Mid("0123456789abcdef", Rnd(16), 1)
    end for
    return s
end function

' ---------------------------------------------------------------- settings

function defaultSettings() as object
    return {
        fontSize: "medium"
        theme: "phosphor"
        termSize: "auto"
        scrollback: 2000
        boldBright: true
        hints: true
        litTarget: "active"
        discovery: true
        oskPos: "auto"
        transport: "auto"
    }
end function

function loadSettings() as object
    s = defaultSettings()
    saved = regReadJson("settings", invalid)
    if isAA(saved) then
        for each k in saved
            s[k] = saved[k]
        end for
    end if
    return s
end function

function fontSizePx(name as string) as integer
    sizes = { small: 14, medium: 18, large: 22, xlarge: 28 }
    v = sizes[name]
    if v = invalid then v = 18
    return px(v)
end function

' ---------------------------------------------------------------- themes

function themeList() as object
    return ["phosphor", "amber", "paper", "classic", "contrast"]
end function

function themeNames() as object
    return { phosphor: "Green phosphor", amber: "Amber monitor", paper: "IBM white", classic: "Classic VGA", contrast: "High contrast" }
end function

function getTheme(name as string) as object
    vga = ["0x000000FF", "0xAA0000FF", "0x00AA00FF", "0xAA5500FF", "0x0000AAFF", "0xAA00AAFF", "0x00AAAAFF", "0xAAAAAAFF", "0x555555FF", "0xFF5555FF", "0x55FF55FF", "0xFFFF55FF", "0x5555FFFF", "0xFF55FFFF", "0x55FFFFFF", "0xFFFFFFFF"]
    xterm = ["0x000000FF", "0xCD3131FF", "0x0DBC79FF", "0xE5E510FF", "0x2472C8FF", "0xBC3FBCFF", "0x11A8CDFF", "0xE5E5E5FF", "0x666666FF", "0xF14C4CFF", "0x23D18BFF", "0xF5F543FF", "0x3B8EEAFF", "0xD670D6FF", "0x29B8DBFF", "0xFFFFFFFF"]
    if name = "amber" then
        return { bg: "0x120A00FF", fg: "0xFFB000FF", cursor: "0xFFB000FF", ui: "0xFFB000FF", uiDim: "0x7A5400FF", panel: "0x1E1300FF", accent: "0xFFD480FF", warn: "0xFF5555FF", pal: xterm }
    else if name = "paper" then
        return { bg: "0xF2F2EAFF", fg: "0x1A1A1AFF", cursor: "0x1A1A1AFF", ui: "0x1A1A1AFF", uiDim: "0x8A8A80FF", panel: "0xDCDCD2FF", accent: "0x0040A0FF", warn: "0xB00000FF", pal: ["0x000000FF", "0xB00000FF", "0x007000FF", "0x806000FF", "0x0030B0FF", "0x900090FF", "0x007080FF", "0x606060FF", "0x404040FF", "0xD00000FF", "0x009000FF", "0x907000FF", "0x0040D0FF", "0xB000B0FF", "0x008FA0FF", "0x202020FF"] }
    else if name = "classic" then
        return { bg: "0x000000FF", fg: "0xAAAAAAFF", cursor: "0xAAAAAAFF", ui: "0x55FFFFFF", uiDim: "0x0000AAFF", panel: "0x0000AAFF", accent: "0xFFFF55FF", warn: "0xFF5555FF", pal: vga }
    else if name = "contrast" then
        return { bg: "0x000000FF", fg: "0xFFFFFFFF", cursor: "0xFFFF00FF", ui: "0xFFFFFFFF", uiDim: "0x9A9A9AFF", panel: "0x202020FF", accent: "0xFFFF00FF", warn: "0xFF4040FF", pal: xterm }
    end if
    return { bg: "0x050A05FF", fg: "0x33FF66FF", cursor: "0x33FF66FF", ui: "0x33FF66FF", uiDim: "0x1C6B33FF", panel: "0x0C1A0EFF", accent: "0xB6FFC8FF", warn: "0xFF6644FF", pal: xterm }
end function

' 256-entry xterm palette as Roku color strings.
function buildPalette(theme as object) as object
    p = []
    for i = 0 to 15
        p.Push(theme.pal[i])
    end for
    lv = [0, 95, 135, 175, 215, 255]
    for r = 0 to 5
        for g = 0 to 5
            for b = 0 to 5
                p.Push(rgbStr(lv[r], lv[g], lv[b]))
            end for
        end for
    end for
    for i = 0 to 23
        v = 8 + i * 10
        p.Push(rgbStr(v, v, v))
    end for
    return p
end function

' Resolves a protocol color (-1 theme fg, -2 theme bg, 0..255 palette, 0x1000000|RGB) to a color string.
function colorOf(c as dynamic, pal as object, theme as object) as string
    if c = -1 then return theme.fg
    if c = -2 then return theme.bg
    if c >= 0 and c < 256 then return pal[c]
    if c >= &h1000000 then
        v = c - &h1000000
        return rgbStr((v >> 16) and 255, (v >> 8) and 255, v and 255)
    end if
    return theme.fg
end function

' ---------------------------------------------------------------- keybinds

function defaultKeybinds() as object
    return [
        { label: "Ctrl+C", key: "c", mods: ["ctrl"] }
        { label: "Ctrl+D", key: "d", mods: ["ctrl"] }
        { label: "Ctrl+Z", key: "z", mods: ["ctrl"] }
        { label: "Ctrl+L", key: "l", mods: ["ctrl"] }
        { label: "Tab", key: "Tab", mods: [] }
        { label: "Esc", key: "Escape", mods: [] }
        { label: "Alt (next)", sticky: "alt" }
        { label: "Ctrl (next)", sticky: "ctrl" }
        { label: "Up", key: "Up", mods: [] }
        { label: "Down", key: "Down", mods: [] }
        { label: "Left", key: "Left", mods: [] }
        { label: "Right", key: "Right", mods: [] }
        { label: "PgUp", key: "PageUp", mods: [] }
        { label: "PgDn", key: "PageDown", mods: [] }
        { label: "Home", key: "Home", mods: [] }
        { label: "End", key: "End", mods: [] }
        { label: "Ctrl+A", key: "a", mods: ["ctrl"] }
        { label: "Ctrl+E", key: "e", mods: ["ctrl"] }
        { label: "Ctrl+R", key: "r", mods: ["ctrl"] }
        { label: "Ctrl+O", key: "o", mods: ["ctrl"] }
        { label: "Ctrl+X", key: "x", mods: ["ctrl"] }
        { label: "Ctrl+W", key: "w", mods: ["ctrl"] }
        { label: "F1", key: "F1", mods: [] }
        { label: "F2", key: "F2", mods: [] }
        { label: "F5", key: "F5", mods: [] }
        { label: "F10", key: "F10", mods: [] }
        { label: "Shift+Tab", key: "Tab", mods: ["shift"] }
        { label: "Enter", key: "Enter", mods: [] }
        { label: ":wq", text: ":wq" + Chr(13) }
        { label: "ls -la", text: "ls -la" + Chr(13) }
    ]
end function

function loadKeybinds() as object
    kb = regReadJson("keybinds", invalid)
    if isArr(kb) then return kb
    return defaultKeybinds()
end function

' All key names the server understands (used by the keybind editor).
function keyNames() as object
    names = []
    for i = Asc("a") to Asc("z")
        names.Push(Chr(i))
    end for
    for i = 0 to 9
        names.Push(intStr(i))
    end for
    for each s in ["Enter", "Tab", "Escape", "Backspace", "Delete", "Insert", "Home", "End", "PageUp", "PageDown", "Up", "Down", "Left", "Right", "Space", "F1", "F2", "F3", "F4", "F5", "F6", "F7", "F8", "F9", "F10", "F11", "F12", "[", "]", "\", "/", "-", "=", ";", "'", ",", ".", "`", "@", "^", "_", "?"]
        names.Push(s)
    end for
    return names
end function
