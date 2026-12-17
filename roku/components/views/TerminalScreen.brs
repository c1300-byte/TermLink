' Roku Terminal - terminal screen
' Copyright (C) 2026 Roku Terminal contributors
' SPDX-License-Identifier: GPL-3.0-or-later

sub init()
    m.top.focusable = true
    m.panes = [m.top.findNode("pane0"), m.top.findNode("pane1")]
    m.menu = m.top.findNode("menu")
    m.keys = m.top.findNode("keys")
    m.osk = m.top.findNode("osk")
    m.tabBar = m.top.findNode("tabBar")
    m.statusBar = m.top.findNode("statusBar")
    m.lostBox = m.top.findNode("lostBox")
    m.menu.observeField("selected", "onMenuSelect")
    m.menu.observeField("cycled", "onMenuCycle")
    m.menu.observeField("cancelled", "onMenuCancel")
    m.keys.observeField("action", "onKeysAction")
    m.osk.observeField("action", "onOskAction")
    m.tabs = []
    m.paneTab = [-1, -1]
    m.active = 0
    m.split = false
    m.mode = "term"     ' term | osk | keys | menu | scroll | lost | rename
    m.available = false
    m.nextRef = 1
    m.sticky = []
    m.oskDirect = false
end sub

' p: {server, transport, ready (the server's "ready" message), settings}
function begin(p as object) as boolean
    m.server = p.server
    m.transport = p.transport
    m.ready = p.ready
    m.settings = p.settings
    m.shells = p.ready.shells
    m.defaultShell = p.ready.defaultShell
    m.perm = p.ready.perm
    m.tabs = []
    m.paneTab = [-1, -1]
    m.active = 0
    m.available = true
    m.lostBox.visible = false
    m.menu.visible = false
    m.keys.visible = false
    m.osk.visible = false
    m.mode = "term"
    relayout()
    if m.perm = "readonly" then
        notify("Read-only access: you can watch terminals that are already open (menu > Watch an existing terminal).", false)
    else
        openTab("")
    end if
    m.top.setFocus(true)
    return true
end function

sub notify(msg as string, important as boolean)
    m.top.request = { type: "notify", msg: msg, important: important }
end sub

sub send(msgs as object)
    if not m.available then return
    m.top.conn.cmd = { op: "send", msgs: msgs }
end sub

' ---------------------------------------------------------------- layout

function relayout(p = invalid as dynamic) as boolean
    th = m.global.theme
    W = m.global.uiW
    H = m.global.uiH
    m.top.findNode("bg").width = W
    m.top.findNode("bg").height = H
    m.top.findNode("bg").color = th.bg
    m.barH = px(30)
    m.statusH = px(28)
    margin = px(6)
    areaY = m.barH + px(2)
    areaH = H - m.barH - m.statusH - px(4)
    fs = fontSizePx(m.settings.fontSize)
    fixedCols = 0
    fixedRows = 0
    if m.settings.termSize <> "auto" then
        parts = m.settings.termSize.Split("x")
        fixedCols = toInt(parts[0], 0)
        fixedRows = toInt(parts[1], 0)
    end if
    if m.split then
        pw = (W - margin * 3) / 2
        for i = 0 to 1
            m.panes[i].paneWidth = pw
            m.panes[i].paneHeight = areaH
            m.panes[i].translation = [margin + i * (pw + margin), areaY]
            m.panes[i].visible = true
            m.grid = m.panes[i].callFunc("setup", { fontSize: fs, boldBright: m.settings.boldBright, cols: fixedCols, rows: fixedRows })
        end for
    else
        m.panes[0].paneWidth = W - margin * 2
        m.panes[0].paneHeight = areaH
        m.panes[0].translation = [margin, areaY]
        m.panes[0].visible = true
        m.panes[1].visible = false
        m.grid = m.panes[0].callFunc("setup", { fontSize: fs, boldBright: m.settings.boldBright, cols: fixedCols, rows: fixedRows })
    end if
    m.statusBar.translation = [0, H - m.statusH]
    m.keys.panelWidth = W - px(80)
    m.keys.translation = [px(40), px(60)]
    updateActive()
    ' every displayed terminal gets the new geometry and a full redraw
    for i = 0 to paneCount() - 1
        t = tabIn(i)
        if t <> invalid and t.sid <> invalid then send([{ t: "resize", s: t.sid, cols: m.grid.cols, rows: m.grid.rows }])
    end for
    sendView()
    drawTabs()
    drawStatus()
    return true
end function

function paneCount() as integer
    if m.split then return 2
    return 1
end function

function tabIn(pane as integer) as dynamic
    i = m.paneTab[pane]
    if i < 0 or i >= m.tabs.Count() then return invalid
    return m.tabs[i]
end function

function activeTab() as dynamic
    return tabIn(m.active)
end function

sub updateActive()
    for i = 0 to 1
        m.panes[i].active = (i = m.active) or not m.split
    end for
end sub

sub sendView()
    sids = []
    for i = 0 to paneCount() - 1
        t = tabIn(i)
        if t <> invalid and t.sid <> invalid then
            sids.Push(t.sid)
            m.panes[i].sid = t.sid
        else
            m.panes[i].sid = -1
        end if
    end for
    send([{ t: "view", s: sids }])
end sub

' ---------------------------------------------------------------- tabs

sub openTab(shell as string)
    ref = m.nextRef
    m.nextRef = m.nextRef + 1
    name = shell
    if name = "" then name = m.defaultShell
    m.tabs.Push({ ref: ref, sid: invalid, name: name, title: "", custom: false, exited: false })
    showTabInActive(m.tabs.Count() - 1)
    send([{ t: "open", ref: ref, shell: shell, cols: m.grid.cols, rows: m.grid.rows, scrollback: m.settings.scrollback }])
end sub

sub watchSession(sid as integer)
    ref = m.nextRef
    m.nextRef = m.nextRef + 1
    m.tabs.Push({ ref: ref, sid: invalid, name: "watch", title: "", custom: false, exited: false, watch: true })
    showTabInActive(m.tabs.Count() - 1)
    send([{ t: "watch", ref: ref, s: sid }])
end sub

sub showTabInActive(idx as integer)
    other = 1 - m.active
    if m.split and m.paneTab[other] = idx then
        ' swap the panes' tabs
        m.paneTab[other] = m.paneTab[m.active]
    end if
    m.paneTab[m.active] = idx
    m.panes[m.active].callFunc("reset", {})
    t = m.tabs[idx]
    if t.sid <> invalid then send([{ t: "resize", s: t.sid, cols: m.grid.cols, rows: m.grid.rows }])
    if t.exited then m.panes[m.active].callFunc("setOverlay", "[" + t.exitReason + "]  OK: close tab   BACK: menu")
    sendView()
    drawTabs()
    drawStatus()
end sub

sub cycleTab(dir as integer)
    n = m.tabs.Count()
    if n <= 1 then return
    i = m.paneTab[m.active]
    for k = 1 to n
        j = (i + dir * k + n * 4) mod n
        if not (m.split and m.paneTab[1 - m.active] = j) then
            showTabInActive(j)
            return
        end if
    end for
end sub

sub closeActiveTab()
    t = activeTab()
    if t = invalid then return
    if t.sid <> invalid then
        send([{ t: "close", s: t.sid }])
        t.closing = true
        m.panes[m.active].callFunc("setOverlay", "Closing... (programs are given time to exit)")
    else
        removeTab(m.paneTab[m.active])
    end if
end sub

sub removeTab(idx as integer)
    m.tabs.Delete(idx)
    for p = 0 to 1
        if m.paneTab[p] = idx then
            m.paneTab[p] = -1
        else if m.paneTab[p] > idx then
            m.paneTab[p] = m.paneTab[p] - 1
        end if
    end for
    for p = 0 to paneCount() - 1
        if m.paneTab[p] = -1 then
            m.panes[p].callFunc("reset", {})
            ' show some tab that is not in the other pane
            for j = 0 to m.tabs.Count() - 1
                if j <> m.paneTab[1 - p] then
                    m.paneTab[p] = j
                    t = m.tabs[j]
                    if t.sid <> invalid then send([{ t: "resize", s: t.sid, cols: m.grid.cols, rows: m.grid.rows }])
                    exit for
                end if
            end for
        end if
    end for
    if m.tabs.Count() = 0 then
        m.panes[0].callFunc("setOverlay", "No terminals open.  OK: new terminal   BACK: menu")
    end if
    sendView()
    drawTabs()
    drawStatus()
end sub

function tabIndexBySid(sid as integer) as integer
    for i = 0 to m.tabs.Count() - 1
        if m.tabs[i].sid = sid then return i
    end for
    return -1
end function

function tabIndexByRef(ref as dynamic) as integer
    for i = 0 to m.tabs.Count() - 1
        if m.tabs[i].ref = ref then return i
    end for
    return -1
end function

sub drawTabs()
    m.tabBar.removeChildrenIndex(m.tabBar.getChildCount(), 0)
    th = m.global.theme
    font = mkFont(px(15))
    mkRect(m.tabBar, 0, 0, m.global.uiW, m.barH, th.panel)
    x = px(6)
    for i = 0 to m.tabs.Count() - 1
        t = m.tabs[i]
        label = intStr(i + 1) + ":" + tabLabel(t)
        if Len(label) > 22 then label = Left(label, 21) + "~"
        w = (Len(label) + 2) * px(15) * 0.61
        shownActive = m.paneTab[m.active] = i
        shownOther = m.split and m.paneTab[1 - m.active] = i
        bg = th.panel
        fg = th.uiDim
        if shownActive then
            bg = th.ui
            fg = th.bg
        else if shownOther then
            fg = th.ui
        end if
        mkRect(m.tabBar, x, px(3), w, m.barH - px(6), bg)
        mkLabel(m.tabBar, " " + label, font, fg, x, px(6))
        x = x + w + px(4)
    end for
end sub

function tabLabel(t as object) as string
    if t.custom then return t.name
    if t.title <> invalid and t.title <> "" then return t.title
    return t.name
end function

sub drawStatus()
    m.statusBar.removeChildrenIndex(m.statusBar.getChildCount(), 0)
    th = m.global.theme
    font = mkFont(px(14))
    mkRect(m.statusBar, 0, 0, m.global.uiW, m.statusH, th.panel)
    enc = "ENCRYPTED"
    if m.transport = "tcp" then enc = "UNENCRYPTED"
    state = "ONLINE"
    col = th.ui
    if not m.available then
        state = "DISCONNECTED"
        col = th.warn
    end if
    name = ""
    if m.server <> invalid then name = m.server.name
    t = activeTab()
    info = ""
    if t <> invalid then info = "  tab " + intStr(m.paneTab[m.active] + 1) + "/" + intStr(m.tabs.Count()) + "  " + intStr(m.grid.cols) + "x" + intStr(m.grid.rows)
    if m.split then
        side = "LEFT"
        if m.active = 1 then side = "RIGHT"
        info = info + "  [SPLIT: " + side + " active]"
    end if
    mkLabel(m.statusBar, " " + state + "  " + name + "  " + enc + " (" + m.transport + ")" + info, font, col, px(4), px(5))
    if m.settings.hints then
        hint = "OK:keyboard  *:keybinds  BACK:menu  <<>>:tabs"
        if m.split then hint = hint + "  REPLAY:switch pane"
        hl = mkLabel(m.statusBar, hint, font, th.uiDim, 0, px(5))
        hl.width = m.global.uiW - px(10)
        hl.horizAlign = "right"
    end if
end sub

' ---------------------------------------------------------------- server messages

function handleMessages(list as object) as boolean
    for each j in list
        handleMessage(j)
    end for
    return true
end function

sub handleMessage(j as object)
    t = j.t
    if t = "f" then
        for p = 0 to paneCount() - 1
            if m.panes[p].sid = j.s then
                m.panes[p].callFunc("applyFrame", j)
                if p = m.active then m.lastCursorRow = j.cur[1]
            end if
        end for
    else if t = "opened" then
        i = tabIndexByRef(j.ref)
        if i >= 0 then
            m.tabs[i].sid = j.s
            m.tabs[i].name = j.shell
            if j.watch = true then m.tabs[i].name = "watch:" + j.shellName
            sendView()
            send([{ t: "resize", s: j.s, cols: m.grid.cols, rows: m.grid.rows }])
            drawTabs()
            drawStatus()
        end if
    else if t = "openerr" then
        i = tabIndexByRef(j.ref)
        if i >= 0 then removeTab(i)
        notify(j.msg, true)
    else if t = "title" then
        i = tabIndexBySid(j.s)
        if i >= 0 then
            m.tabs[i].title = j.title
            drawTabs()
        end if
    else if t = "exit" then
        i = tabIndexBySid(j.s)
        if i >= 0 then
            m.tabs[i].exited = true
            m.tabs[i].exitReason = "process " + j.reason
            for p = 0 to paneCount() - 1
                if m.panes[p].sid = j.s then m.panes[p].callFunc("setOverlay", "[" + m.tabs[i].exitReason + "]  OK: close tab   BACK: menu")
            end for
        end if
    else if t = "closed" then
        i = tabIndexBySid(j.s)
        if i >= 0 then removeTab(i)
    else if t = "clip" then
        m.top.clipboard = j.text
        m.osk.clipboard = j.text
        preview = j.text
        if Len(preview) > 40 then preview = Left(preview, 40) + "..."
        notify("Clipboard received from the computer: " + preview + "  (keyboard > Paste)", false)
    else if t = "bell" then
        ' no sound effects: a short note is enough
    else if t = "note" then
        notify(j.msg, j.level = "important")
    else if t = "err" then
        notify(j.msg, false)
    else if t = "sessions" then
        showSessionsMenu(j.list)
    else if t = "shells" then
        m.shells = j.list
    end if
end sub

' ---------------------------------------------------------------- connection state

' Unexpected disconnection: stop input, keep the screen, explain, offer Reconnect.
function connectionLost(reason as string) as boolean
    m.available = false
    m.osk.visible = false
    m.keys.visible = false
    m.menu.visible = false
    for p = 0 to 1
        m.panes[p].callFunc("setOverlay", "DISCONNECTED - terminal unavailable")
    end for
    th = m.global.theme
    m.lostBox.removeChildrenIndex(m.lostBox.getChildCount(), 0)
    w = px(700)
    m.lostBox.translation = [(m.global.uiW - w) / 2, px(140)]
    lm = CreateObject("roSGNode", "MenuList")
    lm.id = "lostMenu"
    lm.boxWidth = w
    lm.title = "Connection lost"
    lm.subtitle = reason + Chr(10) + "Your terminals on the computer were closed; programs received a hang-up signal." + Chr(10) + "Nothing reconnects automatically."
    lm.items = [{ label: "Reconnect" }, { label: "Back to computer list" }]
    lm.observeField("selected", "onLostSelect")
    m.lostBox.appendChild(lm)
    m.lostBox.visible = true
    m.mode = "lost"
    lm.setFocus(true)
    drawStatus()
    return true
end function

sub onLostSelect(ev as object)
    if ev.getData() = 0 then
        m.top.request = { type: "reconnect" }
    else
        m.top.request = { type: "computers" }
    end if
end sub

' ---------------------------------------------------------------- input

sub sendKey(key as string, mods as object)
    t = activeTab()
    if t = invalid or t.sid = invalid or not m.available then return
    if t.exited then return
    allMods = []
    for each x in mods
        allMods.Push(x)
    end for
    for each x in m.sticky
        allMods.Push(x)
    end for
    if m.sticky.Count() > 0 then
        m.sticky = []
        drawStatus()
    end if
    send([{ t: "key", s: t.sid, k: key, m: allMods }])
end sub

sub sendText(text as string, paste as boolean, sid = invalid as dynamic)
    if sid = invalid then
        t = activeTab()
        if t = invalid or t.sid = invalid or t.exited then return
        sid = t.sid
    end if
    if text = "" then return
    send([{ t: "in", s: sid, d: text, paste: paste }])
end sub

sub execBind(b as object)
    if b.sticky <> invalid then
        m.sticky.Push(b.sticky)
        notify(UCase(b.sticky) + " will be applied to the next key", false)
    else if b.text <> invalid then
        sendText(b.text, false)
    else
        sendKey(b.key, b.mods)
    end if
end sub

sub openOsk()
    t = activeTab()
    if t = invalid then return
    m.osk.mode = "terminal"
    m.osk.direct = m.oskDirect
    m.osk.clipboard = m.top.clipboard
    m.osk.callFunc("start", {})
    placeOsk()
    m.osk.visible = true
    m.osk.setFocus(true)
    m.mode = "osk"
end sub

sub placeOsk()
    W = m.global.uiW
    H = m.global.uiH
    top = false
    oskPos = m.settings.oskPos
    if m.oskFlip = true then
        if oskPos = "top" then
            oskPos = "bottom"
        else if oskPos = "bottom" then
            oskPos = "top"
        end if
    end if
    if oskPos = "top" then
        top = true
    else if oskPos = "auto" then
        row = 0
        if m.lastCursorRow <> invalid then row = m.lastCursorRow
        top = row > m.grid.rows / 2
        if m.oskFlip = true then top = not top
    end if
    x = (W - m.osk.kbWidth) / 2
    if top then
        m.osk.translation = [x, m.barH + px(4)]
    else
        m.osk.translation = [x, H - m.statusH - m.osk.kbHeight - px(4)]
    end if
end sub

sub onOskAction(ev as object)
    a = ev.getData()
    if a.type = "text" then
        if a.text <> "" then sendText(a.text, a.paste = true)
        if a.enter = true then sendKey("Enter", [])
    else if a.type = "key" then
        sendKey(a.key, a.mods)
    else if a.type = "close" then
        m.oskDirect = m.osk.direct
        m.osk.setFocus(false)
        m.osk.visible = false
        m.mode = "term"
        m.top.setFocus(true)
    else if a.type = "keybinds" then
        m.oskDirect = m.osk.direct
        m.osk.setFocus(false)
        m.osk.visible = false
        openKeys()
    else if a.type = "move" then
        m.oskFlip = not (m.oskFlip = true)
        placeOsk()
    else if a.type = "done" then
        ' field mode: rename tab
        m.osk.setFocus(false)
        m.osk.visible = false
        m.mode = "term"
        if a.ok and m.renameIdx <> invalid and m.renameIdx < m.tabs.Count() then
            m.tabs[m.renameIdx].name = a.text
            m.tabs[m.renameIdx].custom = a.text <> ""
            drawTabs()
        end if
        m.top.setFocus(true)
    end if
end sub

sub openKeys()
    m.keys.callFunc("open", {})
    m.keys.visible = true
    m.mode = "keys"
end sub

sub onKeysAction(ev as object)
    a = ev.getData()
    if a.type = "exec" then
        execBind(a.bind)
    else if a.type = "close" then
        m.keys.setFocus(false)
        m.keys.visible = false
        m.mode = "term"
        m.top.setFocus(true)
    end if
end sub

' ---------------------------------------------------------------- menu

sub openMenu()
    items = []
    t = activeTab()
    items.Push({ label: "Keyboard", act: "osk", hint: "Also: OK in the terminal" })
    items.Push({ label: "Keybinds", act: "keys", hint: "Also: * (options) in the terminal" })
    if m.perm <> "readonly" then
        items.Push({ label: "New terminal tab", act: "new" })
        items.Push({ label: "New tab with shell...", act: "newShell" })
    end if
    items.Push({ label: "Watch an existing terminal...", act: "watch", hint: "View another terminal on this computer (read-only)" })
    if t <> invalid then
        items.Push({ label: "Rename tab", act: "rename" })
        items.Push({ label: "Close tab", act: "close", hint: "Programs get a hang-up signal and time to exit" })
    end if
    if m.tabs.Count() > 1 then
        items.Push({ label: "Next tab", act: "next", hint: "Also: >> (fast forward)" })
        items.Push({ label: "Previous tab", act: "prev", hint: "Also: << (rewind)" })
    end if
    sv = "off"
    if m.split then sv = "on"
    items.Push({ label: "Split screen", value: sv, act: "split", hint: "Two terminals side by side" })
    if m.split then items.Push({ label: "Switch active pane", act: "pane", hint: "Also: REPLAY" })
    if t <> invalid then items.Push({ label: "Scroll back", act: "scroll", hint: "Browse this terminal's history" })
    if m.top.clipboard <> invalid and m.top.clipboard <> "" then items.Push({ label: "Paste clipboard", act: "paste", hint: Left(m.top.clipboard, 50) })
    if t <> invalid and t.sid <> invalid then items.Push({ label: "Use this shell by default", act: "defShell", hint: "The computer remembers your preferred shell" })
    items.Push({ label: "Settings", act: "settings" })
    items.Push({ label: "Dismiss notifications", act: "dismiss" })
    items.Push({ label: "Help: remote buttons", act: "help" })
    items.Push({ label: "Disconnect", act: "disconnect", hint: "Closes all terminals gracefully" })
    showMenu("MENU", "", items)
    m.menuKind = "main"
end sub

sub showMenu(title as string, subtitle as string, items as object)
    m.menuItems = items
    m.menu.boxWidth = px(560)
    m.menu.title = title
    m.menu.subtitle = subtitle
    m.menu.focusIndex = 0
    m.menu.items = items
    m.menu.translation = [(m.global.uiW - px(560)) / 2, px(50)]
    m.menu.visible = true
    m.menu.setFocus(true)
    m.mode = "menu"
end sub

sub closeMenu()
    m.menu.setFocus(false)
    m.menu.visible = false
    m.mode = "term"
    m.top.setFocus(true)
end sub

sub onMenuCancel()
    closeMenu()
end sub

sub onMenuCycle(ev as object)
    c = ev.getData()
    it = m.menuItems[c.index]
    if it.act = "split" then
        toggleSplit()
        openMenu()
    end if
end sub

sub toggleSplit()
    m.split = not m.split
    if m.split then
        ' second pane: another tab if there is one, else a new terminal
        m.active = 0
        other = -1
        for j = 0 to m.tabs.Count() - 1
            if j <> m.paneTab[0] then other = j
        end for
        m.paneTab[1] = other
        relayout()
        if other = -1 and m.perm <> "readonly" then
            m.active = 1
            updateActive()
            openTab("")
        end if
    else
        m.paneTab[1] = -1
        m.paneTab[0] = m.paneTab[m.active]
        m.active = 0
        relayout()
    end if
end sub

sub onMenuSelect(ev as object)
    it = m.menuItems[ev.getData()]
    a = it.act
    if m.menuKind = "shells" then
        closeMenu()
        if a = "cancel" then return
        openTab(a)
        return
    else if m.menuKind = "sessions" then
        closeMenu()
        if a = "cancel" then return
        watchSession(it.sid)
        return
    else if m.menuKind = "help" then
        closeMenu()
        return
    end if
    closeMenu()
    if a = "osk" then
        openOsk()
    else if a = "keys" then
        openKeys()
    else if a = "new" then
        openTab("")
    else if a = "newShell" then
        items = []
        if m.shells <> invalid then
            for each s in m.shells
                items.Push({ label: s.name, act: s.id, hint: s.path })
            end for
        end if
        items.Push({ label: "Cancel", act: "cancel" })
        showMenu("NEW TAB WITH SHELL", "", items)
        m.menuKind = "shells"
    else if a = "watch" then
        send([{ t: "sessions" }])
    else if a = "rename" then
        m.renameIdx = m.paneTab[m.active]
        m.osk.mode = "field"
        m.osk.title = "Tab name (empty = automatic)"
        m.osk.text = m.tabs[m.renameIdx].name
        m.osk.callFunc("start", {})
        m.osk.translation = [(m.global.uiW - m.osk.kbWidth) / 2, px(120)]
        m.osk.visible = true
        m.osk.setFocus(true)
        m.mode = "rename"
    else if a = "close" then
        closeActiveTab()
    else if a = "next" then
        cycleTab(1)
    else if a = "prev" then
        cycleTab(-1)
    else if a = "split" then
        toggleSplit()
    else if a = "pane" then
        switchPane()
    else if a = "scroll" then
        m.mode = "scroll"
        scrollBy(-Int(m.grid.rows / 2))
    else if a = "paste" then
        sendText(m.top.clipboard, true)
    else if a = "defShell" then
        t = activeTab()
        send([{ t: "prefs", defaultShell: t.name }])
        m.defaultShell = t.name
        notify(t.name + " is now the default shell on this computer", false)
    else if a = "settings" then
        m.top.request = { type: "settings" }
    else if a = "dismiss" then
        m.top.request = { type: "dismiss" }
    else if a = "help" then
        showMenu("REMOTE BUTTONS", "", [
            { label: "OK            on-screen keyboard" }, { label: "Arrows        arrow keys to the terminal" }, { label: "*             keybind panel" }, { label: "BACK          this menu" }, { label: "<< >>         previous / next tab" }, { label: "REPLAY        Tab key (split: switch pane)" }, { label: "PLAY          Enter (or dismiss notification)" }, { label: "Phone app     type directly (Roku mobile app keyboard)" }
        ])
        m.menuKind = "help"
    else if a = "disconnect" then
        m.top.request = { type: "disconnect" }
    end if
end sub

sub showSessionsMenu(list as object)
    items = []
    for each s in list
        if tabIndexBySid(s.s) < 0 then items.Push({ label: "#" + intStr(s.s) + " " + s.shell + "  " + s.title, sid: s.s, act: "watch", hint: "opened by " + s.owner + ", " + intStr(s.cols) + "x" + intStr(s.rows) })
    end for
    if items.Count() = 0 then
        notify("There are no other terminals open on this computer.", false)
        return
    end if
    items.Push({ label: "Cancel", act: "cancel" })
    showMenu("WATCH A TERMINAL (read-only)", "", items)
    m.menuKind = "sessions"
end sub

sub switchPane()
    if not m.split then return
    m.active = 1 - m.active
    updateActive()
    drawTabs()
    drawStatus()
end sub

sub scrollBy(n as integer)
    t = activeTab()
    if t = invalid or t.sid = invalid then return
    send([{ t: "scroll", s: t.sid, by: -n }])
end sub

function onKeyEvent(key as string, press as boolean) as boolean
    if not press then return false
    if m.mode = "lost" then
        refocus()
        return true
    end if
    if m.mode = "scroll" then
        if key = "up" then
            scrollBy(-1)
        else if key = "down" then
            scrollBy(1)
        else if key = "rewind" or key = "left" then
            scrollBy(-m.grid.rows + 1)
        else if key = "fastforward" or key = "right" then
            scrollBy(m.grid.rows - 1)
        else if key = "OK" or key = "back" then
            t = activeTab()
            if t <> invalid and t.sid <> invalid then send([{ t: "scroll", s: t.sid, off: 0 }])
            m.mode = "term"
        end if
        return true
    end if
    repairMode()
    if m.mode <> "term" then
        ' an overlay is open but lost the focus: give it back instead of ignoring the key
        refocus()
        return true
    end if
    t = activeTab()
    if key = "back" then
        openMenu()
    else if key = "OK" then
        if t = invalid then
            if m.perm <> "readonly" then openTab("")
        else if t.exited then
            closeActiveTab()
        else
            openOsk()
        end if
    else if key = "options" then
        openKeys()
    else if key = "up" then
        sendKey("Up", [])
    else if key = "down" then
        sendKey("Down", [])
    else if key = "left" then
        sendKey("Left", [])
    else if key = "right" then
        sendKey("Right", [])
    else if key = "rewind" then
        cycleTab(-1)
    else if key = "fastforward" then
        cycleTab(1)
    else if key = "replay" then
        if m.split then
            switchPane()
        else
            sendKey("Tab", [])
        end if
    else if key = "play" then
        m.top.request = { type: "playKey" }
    else if Left(key, 4) = "Lit_" then
        litInput(litChar(key))
    else if LCase(key) = "backspace" then
        sendKey("Backspace", [])
    else if LCase(key) = "enter" then
        sendKey("Enter", [])
    else
        return false
    end if
    return true
end function

' Characters typed on the Roku mobile app keyboard (or sent with ECP).
' In split mode they go to the pane chosen in Settings > Phone keyboard input.
sub litInput(ch as string)
    target = m.active
    if m.split then
        if m.settings.litTarget = "left" then target = 0
        if m.settings.litTarget = "right" then target = 1
    end if
    t = tabIn(target)
    if t = invalid or t.sid = invalid or t.exited then return
    send([{ t: "in", s: t.sid, d: ch }])
end sub

' Called by the scene when PLAY was not used to dismiss a notification.
' Puts the screen back into a consistent state if an overlay was closed without
' resetting the mode, or if remote focus ended up outside this screen.
sub repairMode()
    if (m.mode = "osk" or m.mode = "rename") and not m.osk.visible then m.mode = "term"
    if m.mode = "keys" and not m.keys.visible then m.mode = "term"
    if m.mode = "menu" and not m.menu.visible then m.mode = "term"
    if m.mode = "lost" and not m.lostBox.visible then m.mode = "term"
end sub

function refocus(p = invalid as dynamic) as boolean
    repairMode()
    if m.mode = "lost" and m.lostBox.getChildCount() > 0 then
        m.lostBox.getChild(0).setFocus(true)
    else if m.mode = "osk" then
        m.osk.setFocus(true)
    else if m.mode = "keys" then
        m.keys.setFocus(true)
    else
        m.mode = "term"
        m.top.setFocus(true)
    end if
    return true
end function

function playAsEnter(p = invalid as dynamic) as boolean
    if m.mode = "term" then sendKey("Enter", [])
    return true
end function
