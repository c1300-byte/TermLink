' Roku Terminal - main scene
' Copyright (C) 2026 Roku Terminal contributors
' SPDX-License-Identifier: GPL-3.0-or-later

sub init()
    m.appVersion = "0.1.0"
    res = m.top.currentDesignResolution
    W = 1280
    H = 720
    if res <> invalid and res.width <> invalid and res.width > 0 then
        W = res.width
        H = res.height
    end if
    m.settings = loadSettings()
    m.global.addFields({ scale: W / 1280.0, uiW: W, uiH: H, theme: getTheme(m.settings.theme) })
    m.top.backgroundColor = m.global.theme.bg
    m.top.backgroundUri = ""

    m.list = m.top.findNode("list")
    m.term = m.top.findNode("term")
    m.dialog = m.top.findNode("dialog")
    m.field = m.top.findNode("field")
    m.notes = m.top.findNode("notes")
    m.dim = m.top.findNode("dim")
    m.dim.width = W
    m.dim.height = H
    m.dim.color = "0x000000FF"
    m.dim.opacity = 0.6
    m.notes.boxWidth = px(460)
    m.notes.translation = [W - px(480), px(40)]

    m.list.observeField("chosen", "onListChosen")
    m.dialog.observeField("selected", "onDialogSelect")
    m.dialog.observeField("cycled", "onDialogCycle")
    m.dialog.observeField("cancelled", "onDialogCancel")
    m.field.observeField("action", "onFieldAction")
    m.term.observeField("request", "onTermRequest")

    m.computers = regReadJson("computers", [])
    m.pins = regReadJson("pins", {})
    m.tokens = regReadJson("tokens", {})
    m.lastUsed = regReadJson("lastUsed", {})
    m.discovered = []
    m.pings = {}
    m.screen = "list"

    m.disc = CreateObject("roSGNode", "DiscoveryTask")
    m.disc.observeField("computers", "onDiscovered")
    m.disc.observeField("pings", "onPings")
    m.disc.observeField("note", "onDiscNote")
    updatePingTargets()
    if m.settings.discovery then m.disc.control = "run"

    m.conn = CreateObject("roSGNode", "ConnectionTask")
    m.conn.observeField("status", "onConnStatus")
    m.conn.observeField("incoming", "onConnIncoming")
    m.conn.control = "run"
    m.term.conn = m.conn

    refreshList()
    m.list.setFocus(true)
end sub

' ---------------------------------------------------------------- persistence

sub saveComputers()
    regWriteJson("computers", m.computers)
end sub

sub notify(msg as string, important as boolean)
    m.notes.callFunc("notify", { msg: msg, important: important })
end sub

' ---------------------------------------------------------------- computer list

sub updatePingTargets()
    targets = []
    for ci = 0 to m.computers.Count() - 1
        c = m.computers[ci]
        for pi = 0 to c.profiles.Count() - 1
            p = c.profiles[pi]
            targets.Push({ key: intStr(ci) + "." + intStr(pi), host: p.host, tlsPort: p.tlsPort, tcpPort: p.tcpPort, transport: p.transport })
        end for
    end for
    m.disc.profiles = targets
end sub

sub onDiscovered(ev as object)
    m.discovered = ev.getData()
    if m.screen = "list" then refreshList()
end sub

sub onPings(ev as object)
    m.pings = ev.getData()
    if m.screen = "list" then refreshList()
end sub

sub onDiscNote(ev as object)
    notify(ev.getData(), false)
end sub

function savedIndexForId(id as dynamic) as integer
    if id = invalid then return -1
    for i = 0 to m.computers.Count() - 1
        if m.computers[i].serverId = id then return i
    end for
    return -1
end function

function securityText(serverId as dynamic, enc as dynamic, isLocal as boolean) as string
    s = ""
    if serverId <> invalid and m.tokens[serverId] <> invalid then
        s = "Paired"
    else if isLocal then
        s = "Local, open"
    else
        s = "Needs password"
    end if
    if enc = "disabled" then
        s = s + ", NO ENCRYPTION"
    else if serverId <> invalid and m.pins[serverId] <> invalid then
        s = s + ", TLS pinned"
    else if enc <> invalid then
        s = s + ", TLS"
    end if
    return s
end function

function pingText(p as dynamic) as string
    if p = invalid then return "--"
    return intStr(p) + "ms"
end function

sub refreshList()
    entries = []
    m.entryRefs = []
    shown = {}
    for each d in m.discovered
        si = savedIndexForId(d.id)
        name = d.name
        subName = "local network"
        if si >= 0 then
            name = m.computers[si].name
            subName = d.name + " (saved)"
        end if
        entries.Push({ name: name, sub: subName, ip: d.ip, os: d.os, ping: pingText(d.ping), version: d.version, security: securityText(d.id, d.enc, true), lastUsed: fmtTime(m.lastUsed[d.id]) })
        m.entryRefs.Push({ kind: "disc", d: d, saved: si })
        if si >= 0 then shown[intStr(si)] = true
    end for
    for ci = 0 to m.computers.Count() - 1
        if shown[intStr(ci)] = invalid then
            c = m.computers[ci]
            p0 = c.profiles[0]
            r = m.pings[intStr(ci) + ".0"]
            os = "?"
            ver = "?"
            pt = "--"
            if r <> invalid then
                if r.online then
                    pt = pingText(r.ping)
                    if r.info <> invalid then
                        os = r.info.os
                        ver = r.info.version
                    end if
                else
                    pt = "offline"
                end if
            end if
            enc = "required"
            if p0.transport = "plain" then enc = "disabled"
            lu = invalid
            if c.serverId <> invalid then lu = m.lastUsed[c.serverId]
            subName = intStr(c.profiles.Count()) + " profile(s), saved"
            entries.Push({ name: c.name, sub: subName, ip: p0.host, os: os, ping: pt, version: ver, security: securityText(c.serverId, enc, not isRemoteHost(p0.host)), lastUsed: fmtTime(lu) })
            m.entryRefs.Push({ kind: "saved", saved: ci })
        end if
    end for
    m.list.entries = entries
end sub

sub onListChosen(ev as object)
    c = ev.getData()
    if c.kind = "action" then
        if c.a = "add" then
            openEditor(-1, -1, invalid)
        else if c.a = "refresh" then
            m.disc.refresh = true
            notify("Searching for computers...", false)
        else if c.a = "settings" then
            openSettings()
        end if
    else
        m.selRef = m.entryRefs[c.index]
        openDetail()
    end if
end sub

' ---------------------------------------------------------------- dialogs

sub showDialog(kind as string, title as string, subtitle as string, items as object, width = 760 as integer)
    m.dialogKind = kind
    m.dialogItems = items
    m.dialog.boxWidth = px(width)
    m.dialog.title = title
    m.dialog.subtitle = subtitle
    m.dialog.maxVisible = 10
    m.dialog.focusIndex = 0
    m.dialog.items = items
    m.dialog.translation = [(m.global.uiW - px(width)) / 2, px(70)]
    m.dim.visible = true
    m.dialog.visible = true
    m.dialog.setFocus(true)
end sub

sub closeDialog()
    m.dialog.setFocus(false)
    m.dialog.visible = false
    m.dim.visible = false
    m.dialogKind = ""
    if m.screen = "term" then
        m.term.callFunc("refocus", {})
    else
        m.list.setFocus(true)
    end if
end sub

sub onDialogCancel()
    if m.dialogKind = "connecting" then
        m.conn.cmd = { op: "abort" }
    end if
    if m.dialogKind = "settings" and m.screen = "term" then
        closeDialog()
        return
    end if
    closeDialog()
end sub

' ---------------------------------------------------------------- confirmation / detail screen

sub openDetail()
    r = m.selRef
    items = []
    lines = []
    serverId = invalid
    name = ""
    if r.kind = "disc" then
        d = r.d
        serverId = d.id
        name = d.name
        if r.saved >= 0 then name = m.computers[r.saved].name + "  (" + d.name + ")"
        lines.Push("Address: " + d.ip + "   OS: " + d.os + "   Server: " + d.version + "   Ping: " + pingText(d.ping))
        encText = "encrypted"
        if d.enc = "disabled" then encText = "NOT encrypted (disabled on the computer)"
        items.Push({ label: "Connect on the local network (" + d.ip + ", " + encText + ")", act: "connectDisc", hint: "No password needed on your local network" })
    else
        name = m.computers[r.saved].name
        serverId = m.computers[r.saved].serverId
    end if
    if r.saved >= 0 then
        c = m.computers[r.saved]
        for pi = 0 to c.profiles.Count() - 1
            p = c.profiles[pi]
            port = p.tlsPort
            enc = "encrypted"
            if p.transport = "plain" then
                port = p.tcpPort
                enc = "UNENCRYPTED"
            end if
            st = ""
            pr = m.pings[intStr(r.saved) + "." + intStr(pi)]
            if pr <> invalid then
                if pr.online then
                    st = ", " + pingText(pr.ping)
                else
                    st = ", offline"
                end if
            end if
            items.Push({ label: "Connect via '" + p.label + "' - " + p.host + ":" + intStr(port) + " (" + enc + st + ")", act: "connectProf", pi: pi })
        end for
        items.Push({ label: "Add another connection profile", act: "addProfile" })
        for pi = 0 to c.profiles.Count() - 1
            items.Push({ label: "Edit profile '" + c.profiles[pi].label + "'", act: "editProfile", pi: pi })
        end for
        items.Push({ label: "Delete saved computer", act: "deleteSaved" })
    else
        items.Push({ label: "Save this computer (add connection profiles)", act: "saveDisc" })
    end if
    if serverId <> invalid and (m.pins[serverId] <> invalid or m.tokens[serverId] <> invalid) then
        items.Push({ label: "Forget certificate and pairing", act: "forget", hint: "Use after reinstalling the server or regenerating its certificate" })
    end if
    items.Push({ label: "Back", act: "back" })
    lu = "Not Used"
    if serverId <> invalid then lu = fmtTime(m.lastUsed[serverId])
    lines.Push("Last connected: " + lu + "    Security: " + securityText(serverId, invalid, r.kind = "disc"))
    lines.Push("Connect to this computer?")
    m.detailServerId = serverId
    showDialog("detail", name, lines.Join(Chr(10)), items, 900)
end sub

sub detailAction(it as object)
    r = m.selRef
    a = it.act
    if a = "connectDisc" then
        d = r.d
        transport = m.settings.transport
        if d.enc = "disabled" then transport = "plain"
        startConnect({ host: d.ip, tlsPort: d.tls, tcpPort: d.tcp, transport: transport, serverId: d.id, expectFp: d.fp, remote: false, label: d.name })
    else if a = "connectProf" then
        c = m.computers[r.saved]
        p = c.profiles[it.pi]
        startConnect({ host: p.host, tlsPort: p.tlsPort, tcpPort: p.tcpPort, transport: p.transport, serverId: c.serverId, remote: isRemoteHost(p.host), label: c.name, savedIdx: r.saved })
    else if a = "addProfile" then
        openEditor(r.saved, -1, invalid)
    else if a = "editProfile" then
        openEditor(r.saved, it.pi, invalid)
    else if a = "saveDisc" then
        openEditor(-1, -1, r.d)
    else if a = "deleteSaved" then
        m.computers.Delete(r.saved)
        saveComputers()
        updatePingTargets()
        closeDialog()
        refreshList()
        notify("Saved computer deleted", false)
    else if a = "forget" then
        id = m.detailServerId
        m.pins.Delete(id)
        m.tokens.Delete(id)
        regWriteJson("pins", m.pins)
        regWriteJson("tokens", m.tokens)
        closeDialog()
        refreshList()
        notify("Certificate and pairing forgotten. The next connection will verify the computer again.", false)
    else if a = "back" then
        closeDialog()
    end if
end sub

' Hosts outside private address ranges are treated as remote: the first encrypted
' contact must be verified with the pairing password.
function isRemoteHost(h as string) as boolean
    if Right(LCase(h), 6) = ".local" then return false
    parts = h.Split(".")
    if parts.Count() = 4 then
        a = toInt(parts[0], -1)
        b = toInt(parts[1], -1)
        if a = 10 or a = 127 then return false
        if a = 192 and b = 168 then return false
        if a = 172 and b >= 16 and b <= 31 then return false
        if a = 169 and b = 254 then return false
        if a = 100 and b >= 64 and b <= 127 then return false ' CGNAT / Tailscale-style VPNs
        if a >= 0 then return true
    end if
    if Instr(1, h, ".") = 0 and Instr(1, h, ":") = 0 then return false ' bare LAN host name
    if Left(LCase(h), 2) = "fd" or Left(LCase(h), 4) = "fe80" then return false
    return true
end function

' ---------------------------------------------------------------- profile editor

sub openEditor(savedIdx as integer, profIdx as integer, disc as dynamic)
    m.ed = { savedIdx: savedIdx, profIdx: profIdx, name: "", label: "Local", host: "", port: 47622, transport: "auto", target: savedIdx }
    if disc <> invalid then
        m.ed.name = disc.name
        m.ed.host = disc.ip
        m.ed.port = disc.tls
        m.ed.serverId = disc.id
        m.ed.label = "Local network"
    end if
    if savedIdx >= 0 then
        c = m.computers[savedIdx]
        m.ed.name = c.name
        m.ed.label = "Profile " + intStr(c.profiles.Count() + 1)
        if profIdx >= 0 then
            p = c.profiles[profIdx]
            m.ed.label = p.label
            m.ed.host = p.host
            m.ed.transport = p.transport
            m.ed.port = p.tlsPort
            if p.transport = "plain" then m.ed.port = p.tcpPort
        end if
    end if
    showEditor()
end sub

function transportName(t as string) as string
    if t = "plain" then return "Unencrypted (TCP)"
    if t = "poll" then return "Encrypted (HTTPS only)"
    return "Encrypted (automatic)"
end function

sub showEditor()
    e = m.ed
    targetName = "New computer"
    if e.target >= 0 then targetName = m.computers[e.target].name
    items = [
        { label: "Computer name", value: e.name, act: "name", hint: "OK: edit. Shown in the computer list." }
        { label: "Profile name", value: e.label, act: "label", hint: "OK: edit. e.g. Home LAN, Internet, VPN" }
        { label: "Address", value: e.host, act: "host", hint: "OK: edit. IP address, host name or URL (host:port works too)" }
        { label: "Port", value: intStr(e.port), act: "port", hint: "Encrypted port is 47622, unencrypted is 47621 by default" }
        { label: "Connection", value: transportName(e.transport), act: "transport", hint: "LEFT/RIGHT to change. Unencrypted is readable by anyone on the network." }
    ]
    if e.profIdx < 0 then items.Push({ label: "Save to", value: targetName, act: "target", hint: "LEFT/RIGHT: a new computer or an existing one (several profiles per computer)" })
    items.Push({ label: "Save", act: "save" })
    items.Push({ label: "Save and connect", act: "saveConnect" })
    items.Push({ label: "Cancel", act: "cancel" })
    fi = 0
    if m.dialogKind = "editor" then fi = m.dialog.focusIndex
    showDialog("editor", "Connection profile", "", items, 820)
    m.dialog.focusIndex = fi
end sub

sub editorCycle(c as object)
    it = m.dialogItems[c.index]
    e = m.ed
    if it.act = "transport" then
        order = ["auto", "poll", "plain"]
        i = 0
        for j = 0 to 2
            if order[j] = e.transport then i = j
        end for
        e.transport = order[(i + c.dir + 3) mod 3]
        if e.transport = "plain" and e.port = 47622 then e.port = 47621
        if e.transport <> "plain" and e.port = 47621 then e.port = 47622
    else if it.act = "target" then
        n = m.computers.Count() + 1
        e.target = ((e.target + 1 + c.dir + n) mod n) - 1
        if e.target >= 0 then e.name = m.computers[e.target].name
    end if
    showEditor()
end sub

sub editorSelect(it as object)
    a = it.act
    e = m.ed
    if a = "name" or a = "label" or a = "host" or a = "port" then
        titles = { name: "Computer name", label: "Profile name", host: "Address (IP, host name or URL)", port: "Port number" }
        values = { name: e.name, label: e.label, host: e.host, port: intStr(e.port) }
        askText(titles[a], values[a], "editor:" + a)
    else if a = "save" or a = "saveConnect" then
        if e.host = "" then
            notify("Enter an address first.", false)
            return
        end if
        hp = parseHostPort(e.host, e.port)
        prof = { label: e.label, host: hp.host, tlsPort: 47622, tcpPort: 47621, transport: e.transport }
        if e.transport = "plain" then
            prof.tcpPort = hp.port
        else
            prof.tlsPort = hp.port
        end if
        name = e.name
        if name = "" then name = hp.host
        if e.savedIdx >= 0 and e.profIdx >= 0 then
            m.computers[e.savedIdx].profiles[e.profIdx] = prof
            m.computers[e.savedIdx].name = name
            ci = e.savedIdx
        else if e.target >= 0 then
            m.computers[e.target].profiles.Push(prof)
            ci = e.target
        else
            m.computers.Push({ name: name, serverId: e.serverId, profiles: [prof] })
            ci = m.computers.Count() - 1
        end if
        saveComputers()
        updatePingTargets()
        closeDialog()
        refreshList()
        notify("Saved " + name, false)
        if a = "saveConnect" then
            c = m.computers[ci]
            startConnect({ host: prof.host, tlsPort: prof.tlsPort, tcpPort: prof.tcpPort, transport: prof.transport, serverId: c.serverId, remote: isRemoteHost(prof.host), label: c.name, savedIdx: ci })
        end if
    else if a = "cancel" then
        closeDialog()
    end if
end sub

' ---------------------------------------------------------------- text entry

sub askText(title as string, value as string, purpose as string)
    m.fieldPurpose = purpose
    m.field.mode = "field"
    m.field.title = title
    m.field.text = value
    m.field.hint = ""
    m.field.callFunc("start", {})
    m.field.translation = [(m.global.uiW - m.field.kbWidth) / 2, px(120)]
    m.dialog.visible = false
    m.dim.visible = true
    m.field.visible = true
    m.field.setFocus(true)
end sub

sub onFieldAction(ev as object)
    a = ev.getData()
    if a.type <> "done" then return
    m.field.setFocus(false)
    m.field.visible = false
    p = m.fieldPurpose
    if Left(p, 7) = "editor:" then
        k = Mid(p, 8)
        if a.ok then
            if k = "port" then
                m.ed.port = toInt(a.text, m.ed.port)
            else
                m.ed[k] = a.text
            end if
        end if
        showEditor()
    else if p = "password" then
        if a.ok and a.text <> "" then
            submitPassword(a.text)
        else
            m.conn.cmd = { op: "abort" }
            m.dim.visible = false
            backToList()
        end if
    end if
end sub

' ---------------------------------------------------------------- connecting

sub startConnect(t as object)
    t.op = "connect"
    t.deviceId = deviceId()
    t.appVersion = m.appVersion
    t.token = invalid
    t.pinPem = invalid
    if t.serverId <> invalid then
        if m.tokens[t.serverId] <> invalid then t.token = m.tokens[t.serverId]
        if m.pins[t.serverId] <> invalid then t.pinPem = m.pins[t.serverId].pem
    end if
    t.password = invalid
    m.lastConnect = t
    if t.remote = true and t.pinPem = invalid then
        ' remote first contact: verify the certificate with the password before anything else
        askText("Pairing password for " + t.label + " (shown on the computer)", "", "password")
        m.passwordFirst = true
        return
    end if
    m.passwordFirst = false
    m.conn.cmd = t
    showConnecting("Connecting to " + t.label + "...")
end sub

sub submitPassword(pw as string)
    t = m.lastConnect
    if m.passwordFirst or t.pinPem = invalid or m.tofu = true then
        ' (re)connect so that the certificate is verified with the password
        t.password = pw
        t.pinPem = invalid
        t.op = "connect"
        m.passwordFirst = false
        m.conn.cmd = t
    else
        m.conn.cmd = { op: "password", value: pw }
    end if
    showConnecting("Pairing with " + t.label + "...")
end sub

sub showConnecting(msg as string)
    showDialog("connecting", "Connecting", msg, [{ label: "Cancel", act: "cancel" }], 760)
end sub

sub onConnStatus(ev as object)
    st = ev.getData()
    s = st.state
    if s = "connecting" or s = "verifying" or s = "open" then
        if m.dialogKind = "connecting" then m.dialog.subtitle = st.msg
    else if s = "needPassword" then
        ' a certificate accepted on first use (no password) is not trusted for pairing
        m.tofu = (m.lastConnect.pinPem = invalid)
        if st.error = true then notify(st.msg, true)
        m.dialog.visible = false
        askText("Pairing password for " + m.lastConnect.label + " (shown on the computer)", "", "password")
    else if s = "ready" then
        onReady(st)
    else if s = "failed" then
        notify("Connection failed: " + st.msg, true)
        closeDialog()
        if m.screen = "term" then
            m.term.callFunc("connectionLost", st.msg)
        else
            refreshList()
        end if
    else if s = "lost" then
        notify("Computer disconnected: " + st.msg, true)
        m.term.callFunc("connectionLost", st.msg)
    else if s = "closing" then
        notify(st.msg, false)
    else if s = "closed" then
        if m.screen = "term" then
            notify("Disconnected from " + m.lastConnect.label, false)
            backToList()
        end if
    end if
end sub

sub onReady(st as object)
    w = st.welcome
    server = w.server
    id = server.id
    if st.pin <> invalid then
        m.pins[id] = { pem: st.pin.pem, fp: st.pin.fp }
        regWriteJson("pins", m.pins)
    end if
    if st.token <> invalid then
        m.tokens[id] = st.token
        regWriteJson("tokens", m.tokens)
    end if
    m.lastUsed[id] = nowSec()
    regWriteJson("lastUsed", m.lastUsed)
    m.lastConnect.serverId = id
    if m.lastConnect.savedIdx <> invalid and m.lastConnect.savedIdx < m.computers.Count() then
        if m.computers[m.lastConnect.savedIdx].serverId <> id then
            m.computers[m.lastConnect.savedIdx].serverId = id
            saveComputers()
        end if
    end if
    m.dialog.visible = false
    m.dim.visible = false
    m.dialogKind = ""
    if w.warn <> invalid then notify(w.warn, w.compat = "warn")
    if w.encWarn <> invalid then notify(w.encWarn, true)
    m.screen = "term"
    m.list.visible = false
    m.term.visible = true
    m.term.callFunc("begin", { server: server, transport: st.transport, ready: st.readyMsg, settings: m.settings })
    m.term.setFocus(true)
end sub

sub onConnIncoming(ev as object)
    data = ev.getData()
    list = data.list
    if m.screen = "term" then m.term.callFunc("handleMessages", list)
end sub

sub backToList()
    m.screen = "list"
    m.term.visible = false
    m.list.visible = true
    m.dialog.visible = false
    m.dim.visible = false
    refreshList()
    m.list.setFocus(true)
end sub

sub onTermRequest(ev as object)
    r = ev.getData()
    if r.type = "notify" then
        notify(r.msg, r.important)
    else if r.type = "disconnect" then
        m.conn.cmd = { op: "disconnect" }
    else if r.type = "reconnect" then
        t = m.lastConnect
        if t.serverId <> invalid then
            if m.tokens[t.serverId] <> invalid then t.token = m.tokens[t.serverId]
            if m.pins[t.serverId] <> invalid then t.pinPem = m.pins[t.serverId].pem
        end if
        t.op = "connect"
        m.conn.cmd = t
        showConnecting("Reconnecting to " + t.label + "...")
    else if r.type = "computers" then
        m.conn.cmd = { op: "abort" }
        backToList()
    else if r.type = "settings" then
        openSettings()
    else if r.type = "dismiss" then
        m.notes.callFunc("dismissAll", {})
    else if r.type = "playKey" then
        if m.notes.count > 0 then
            m.notes.callFunc("dismissNewest", {})
        else
            m.term.callFunc("playAsEnter", {})
        end if
    end if
end sub

' ---------------------------------------------------------------- settings

sub openSettings()
    s = m.settings
    names = themeNames()
    items = [
        { label: "Font size", value: s.fontSize, act: "fontSize", hint: "Terminal text size (dimensions adapt automatically)" }
        { label: "Theme", value: names[s.theme], act: "theme" }
        { label: "Terminal size", value: s.termSize, act: "termSize", hint: "auto = fill the screen; fixed sizes pick the font that fits" }
        { label: "Scrollback lines", value: intStr(s.scrollback), act: "scrollback", hint: "Kept on the computer (capped by sessions.scrollback_lines there)" }
        { label: "Bold as bright colors", value: onOffText(s.boldBright), act: "boldBright" }
        { label: "Button hints", value: onOffText(s.hints), act: "hints" }
        { label: "Keyboard position", value: s.oskPos, act: "oskPos", hint: "auto = away from the cursor" }
        { label: "Phone keyboard input (split)", value: s.litTarget, act: "litTarget", hint: "Which split pane receives typing from the Roku mobile app" }
        { label: "Encrypted transport", value: s.transport, act: "transport", hint: "auto = secure WebSocket, else HTTPS; poll = HTTPS only" }
        { label: "Discover computers", value: onOffText(s.discovery), act: "discovery" }
        { label: "Reset keybinds to defaults", act: "resetKeys" }
        { label: "Forget all certificates and pairings", act: "forgetAll" }
        { label: "About Roku Terminal", act: "about" }
        { label: "Close", act: "close" }
    ]
    fi = 0
    if m.dialogKind = "settings" then fi = m.dialog.focusIndex
    showDialog("settings", "SETTINGS", "", items, 760)
    m.dialog.focusIndex = fi
end sub

function onOffText(v as boolean) as string
    if v then return "on"
    return "off"
end function

function cycleIn(list as object, cur as dynamic, dir as integer) as dynamic
    i = 0
    for j = 0 to list.Count() - 1
        if list[j] = cur then i = j
    end for
    return list[(i + dir + list.Count()) mod list.Count()]
end function

sub settingsCycle(c as object)
    it = m.dialogItems[c.index]
    s = m.settings
    a = it.act
    if a = "fontSize" then
        s.fontSize = cycleIn(["small", "medium", "large", "xlarge"], s.fontSize, c.dir)
    else if a = "theme" then
        s.theme = cycleIn(themeList(), s.theme, c.dir)
        m.global.theme = getTheme(s.theme)
        m.top.backgroundColor = m.global.theme.bg
    else if a = "termSize" then
        s.termSize = cycleIn(["auto", "80x24", "100x30", "120x36", "132x43"], s.termSize, c.dir)
    else if a = "scrollback" then
        s.scrollback = cycleIn([500, 1000, 2000, 5000, 10000], s.scrollback, c.dir)
    else if a = "boldBright" then
        s.boldBright = not s.boldBright
    else if a = "hints" then
        s.hints = not s.hints
    else if a = "oskPos" then
        s.oskPos = cycleIn(["auto", "top", "bottom"], s.oskPos, c.dir)
    else if a = "litTarget" then
        s.litTarget = cycleIn(["active", "left", "right"], s.litTarget, c.dir)
    else if a = "transport" then
        s.transport = cycleIn(["auto", "poll"], s.transport, c.dir)
    else if a = "discovery" then
        s.discovery = not s.discovery
        if s.discovery then
            m.disc.control = "run"
        else
            m.disc.control = "stop"
            m.discovered = []
        end if
    end if
    regWriteJson("settings", s)
    applySettings()
    openSettings()
end sub

sub applySettings()
    if m.screen = "term" then
        m.term.callFunc("relayout", {})
    else
        refreshList()
    end if
end sub

sub settingsSelect(it as object)
    a = it.act
    if a = "resetKeys" then
        regWriteJson("keybinds", defaultKeybinds())
        notify("Keybinds reset to defaults", false)
    else if a = "forgetAll" then
        m.pins = {}
        m.tokens = {}
        regWriteJson("pins", m.pins)
        regWriteJson("tokens", m.tokens)
        notify("All certificates and pairings forgotten", false)
    else if a = "about" then
        notify("Roku Terminal " + m.appVersion + " - free software under the GNU GPL v3 or later. Source code: see the project repository. Font: DejaVu Sans Mono.", false)
    else if a = "close" then
        closeDialog()
    else
        settingsCycle({ index: m.dialog.focusIndex, dir: 1 })
    end if
end sub

' ---------------------------------------------------------------- dialog dispatch

sub onDialogSelect(ev as object)
    it = m.dialogItems[ev.getData()]
    k = m.dialogKind
    if k = "detail" then
        detailAction(it)
    else if k = "editor" then
        editorSelect(it)
    else if k = "settings" then
        settingsSelect(it)
    else if k = "connecting" then
        m.conn.cmd = { op: "abort" }
        closeDialog()
    end if
end sub

sub onDialogCycle(ev as object)
    c = ev.getData()
    if m.dialogKind = "editor" then
        editorCycle(c)
    else if m.dialogKind = "settings" then
        settingsCycle(c)
    end if
end sub

function onKeyEvent(key as string, press as boolean) as boolean
    if not press then return false
    ' A key reached the scene itself: focus got lost. Hand it back to the visible screen.
    if not m.dialog.visible and not m.field.visible then
        if m.screen = "term" then
            m.term.callFunc("refocus", {})
            if key <> "play" then return true
        else if key <> "back" and key <> "play" then
            m.list.setFocus(true)
            return true
        end if
    end if
    if key = "play" then
        if m.notes.count > 0 then
            m.notes.callFunc("dismissNewest", {})
            return true
        end if
    end if
    return false
end function
