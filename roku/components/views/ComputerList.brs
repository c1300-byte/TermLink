' Roku Terminal - ComputerList
' Copyright (C) 2026 Roku Terminal contributors
' SPDX-License-Identifier: GPL-3.0-or-later

sub init()
    m.top.focusable = true
    m.sel = 0
    m.first = 0
    m.actCol = 0
    m.actions = [{ l: "Add computer", a: "add" }, { l: "Refresh", a: "refresh" }, { l: "Settings", a: "settings" }]
    m.top.observeField("focusedChild", "render")
end sub

function rowCount() as integer
    e = m.top.entries
    if e = invalid then return 0
    return e.Count()
end function

sub render()
    m.top.removeChildrenIndex(m.top.getChildCount(), 0)
    th = m.global.theme
    W = m.global.uiW
    H = m.global.uiH
    mkRect(m.top, 0, 0, W, H, th.bg)
    big = mkFont(px(34), true)
    font = mkFont(px(16))
    head = mkFont(px(14), true)
    small = mkFont(px(13))
    x0 = px(40)
    mkLabel(m.top, "ROKU TERMINAL", big, th.ui, x0, px(28))
    mkLabel(m.top, "Select a computer.  Computers on your network appear automatically (refreshed every 30 s).", small, th.uiDim, x0, px(78))
    mkRect(m.top, x0, px(100), W - x0 * 2, px(2), th.uiDim)
    ' columns: name, address, os, ping, version, security, last used
    cols = [0, 250, 420, 640, 720, 800, 1010]
    heads = ["COMPUTER", "ADDRESS", "OPERATING SYSTEM", "PING", "VER", "SECURITY", "LAST CONNECTED"]
    y = px(112)
    for i = 0 to heads.Count() - 1
        mkLabel(m.top, heads[i], head, th.uiDim, x0 + px(cols[i]), y)
    end for
    y = y + px(26)
    rowH = px(44)
    n = rowCount()
    maxRows = Int((H - y - px(110)) / rowH)
    total = n + 1 ' + action row
    if m.sel >= total then m.sel = total - 1
    if m.sel < 0 then m.sel = 0
    if m.sel < n then
        if m.sel < m.first then m.first = m.sel
        if m.sel >= m.first + maxRows then m.first = m.sel - maxRows + 1
    end if
    if n = 0 then
        mkLabel(m.top, "No computers found yet.", font, th.ui, x0, y + px(8))
        mkLabel(m.top, "Start the Roku Terminal server on your computer, or choose 'Add computer' to enter an address.", small, th.uiDim, x0, y + px(34))
    end if
    for i = m.first to m.first + maxRows - 1
        if i >= n then exit for
        e = m.top.entries[i]
        focused = (i = m.sel) and m.top.isInFocusChain()
        col = th.ui
        if focused then
            mkRect(m.top, x0 - px(8), y - px(4), W - x0 * 2 + px(16), rowH - px(4), th.ui)
            col = th.bg
        end if
        mkLabel(m.top, padRight(e.name, 22), font, col, x0 + px(cols[0]), y)
        if e.sub <> invalid and e.sub <> "" then mkLabel(m.top, padRight(e.sub, 28), small, col, x0 + px(cols[0]), y + px(20))
        mkLabel(m.top, padRight(e.ip, 18), font, col, x0 + px(cols[1]), y)
        mkLabel(m.top, padRight(e.os, 22), small, col, x0 + px(cols[2]), y + px(2))
        mkLabel(m.top, e.ping, font, col, x0 + px(cols[3]), y)
        mkLabel(m.top, e.version, font, col, x0 + px(cols[4]), y)
        mkLabel(m.top, padRight(e.security, 24), small, col, x0 + px(cols[5]), y + px(2))
        mkLabel(m.top, e.lastUsed, small, col, x0 + px(cols[6]), y + px(2))
        y = y + rowH
    end for
    if n > maxRows then mkLabel(m.top, intStr(m.sel + 1) + " of " + intStr(n), small, th.uiDim, W - x0 - px(80), y)
    ' action buttons
    by = H - px(96)
    bx = x0
    for i = 0 to m.actions.Count() - 1
        bw = px(200)
        isSel = (m.sel >= n and m.actCol = i)
        bg = th.panel
        fg = th.ui
        if isSel then
            bg = th.ui
            fg = th.bg
        end if
        mkRect(m.top, bx, by, bw, px(40), bg)
        l = mkLabel(m.top, m.actions[i].l, font, fg, bx, by + px(9))
        l.width = bw
        l.horizAlign = "center"
        bx = bx + bw + px(12)
    end for
    msg = "UP/DOWN: choose   OK: select   PLAY: dismiss notification   BACK: exit"
    if m.top.status <> invalid and m.top.status <> "" then msg = m.top.status
    mkLabel(m.top, msg, small, th.uiDim, x0, H - px(40))
end sub

function onKeyEvent(key as string, press as boolean) as boolean
    ' a hidden panel can still hold focus on some Roku OS versions: never consume keys then
    if not m.top.visible then return false
    if not press then return false
    n = rowCount()
    if m.actCol = invalid then m.actCol = 0
    if key = "up" then
        if m.sel >= n then
            m.sel = n - 1
        else if m.sel > 0 then
            m.sel = m.sel - 1
        end if
        if m.sel < 0 then m.sel = n
        render()
        return true
    else if key = "down" then
        if m.sel < n then m.sel = m.sel + 1
        render()
        return true
    else if key = "left" or key = "right" then
        if m.sel >= n then
            d = 1
            if key = "left" then d = -1
            m.actCol = (m.actCol + d + m.actions.Count()) mod m.actions.Count()
            render()
        end if
        return true
    else if key = "OK" then
        if m.sel < n then
            m.top.chosen = { kind: "entry", index: m.sel }
        else
            m.top.chosen = { kind: "action", a: m.actions[m.actCol].a }
        end if
        return true
    end if
    return false
end function
