' Roku Terminal - on-screen keyboard
' Copyright (C) 2026 Roku Terminal contributors
' SPDX-License-Identifier: GPL-3.0-or-later

sub init()
    m.top.focusable = true
    m.page = "abc"
    m.caps = false
    m.ctrl = false
    m.alt = false
    m.row = 0
    m.col = 0
    m.buf = ""
    m.cur = 0
    m.built = false
end sub

' Called by the parent each time the keyboard is shown.
function start(params as dynamic) as boolean
    m.buf = m.top.text
    if m.buf = invalid then m.buf = ""
    m.cur = Len(m.buf)
    m.ctrl = false
    m.alt = false
    build()
    return true
end function

function pageRows() as object
    if m.page = "sym" then
        return [
            ["~", "!", "@", "#", "$", "%", "^", "&", "*", "(", ")", "_", "+"]
            ["{", "}", "|", ":", Chr(34), "<", ">", "?", "[", "]", "\", "/", "="]
            ["`", "'", ",", ".", ";", "-", "~/", "./", "../", "&&", "||", ">>", "2>&1"]
            ["$(", "${", "*.", " | ", " > ", " < ", "sudo ", "cd ", "ls ", "cat ", "git ", "exit", "--"]
        ]
    end if
    rows = [
        ["`", "1", "2", "3", "4", "5", "6", "7", "8", "9", "0", "-", "="]
        ["q", "w", "e", "r", "t", "y", "u", "i", "o", "p", "[", "]", "\"]
        ["a", "s", "d", "f", "g", "h", "j", "k", "l", ";", "'", "/", "|"]
        ["z", "x", "c", "v", "b", "n", "m", ",", ".", "~", "$", "&", "*"]
    ]
    if m.caps then
        up = []
        for each r in rows
            nr = []
            for each k in r
                nr.Push(UCase(k))
            end for
            up.Push(nr)
        end for
        rows = up
    end if
    return rows
end function

function controlRows() as object
    capsLabel = "Shift"
    if m.caps then capsLabel = "SHIFT"
    pageLabel = "Sym"
    if m.page = "sym" then pageLabel = "ABC"
    r4 = [
        { l: capsLabel, a: "shift", w: 1.5 }, { l: pageLabel, a: "page", w: 1.5 }, { l: "Space", a: "space", w: 3 },
        { l: "<", a: "left", w: 1 }, { l: ">", a: "right", w: 1 }, { l: "Del", a: "del", w: 1.5 }, { l: "Bksp", a: "bksp", w: 1.5 }, { l: "Clear", a: "clear", w: 2 }
    ]
    if m.top.mode = "field" then
        r5 = [{ l: "OK", a: "ok", w: 4 }, { l: "Cancel", a: "cancel", w: 4 }, { l: "Paste", a: "paste", w: 5 }]
    else
        dl = "Direct"
        if m.top.direct then dl = "DIRECT"
        cl = "Ctrl"
        if m.ctrl then cl = "CTRL"
        al = "Alt"
        if m.alt then al = "ALT"
        r5 = [
            { l: "Send+Enter", a: "sendEnter", w: 2.5 }, { l: "Send", a: "send", w: 1.5 }, { l: dl, a: "direct", w: 1.5 },
            { l: cl, a: "ctrl", w: 1 }, { l: al, a: "alt", w: 1 }, { l: "Esc", a: "esc", w: 1 }, { l: "Tab", a: "tab", w: 1 },
            { l: "Paste", a: "paste", w: 1.5 }, { l: "Keys", a: "keys", w: 1 }, { l: "Move", a: "move", w: 1 }
        ]
    end if
    return [r4, r5]
end function

sub build()
    m.top.removeChildrenIndex(m.top.getChildCount(), 0)
    th = m.global.theme
    m.unit = px(56)
    m.kh = px(38)
    gap = px(4)
    pad = px(10)
    m.font = mkFont(px(18))
    m.boldFont = mkFont(px(18), true)
    m.small = mkFont(px(13))
    w = m.unit * 13 + pad * 2
    composeH = px(44)
    titleH = 0
    if m.top.mode = "field" and m.top.title <> "" then titleH = px(30)
    rows = pageRows()
    ctrl = controlRows()
    h = pad * 2 + titleH + composeH + (rows.Count() + ctrl.Count()) * (m.kh + gap) + px(20)
    m.top.kbWidth = w
    m.top.kbHeight = h
    mkRect(m.top, 0, 0, w, h, th.panel)
    mkRect(m.top, 0, 0, w, px(2), th.ui)
    mkRect(m.top, 0, h - px(2), w, px(2), th.ui)
    y = pad
    if titleH > 0 then
        mkLabel(m.top, m.top.title, m.boldFont, th.accent, pad, y)
        y = y + titleH
    end if
    ' compose line
    m.composeBg = mkRect(m.top, pad, y, w - pad * 2, composeH - px(8), th.bg)
    m.cell = measureCell(m.font)
    m.composeX = pad + px(8)
    m.composeY = y + px(6)
    m.caret = mkRect(m.top, m.composeX, m.composeY, m.cell.w, m.cell.h, th.cursor)
    m.caret.opacity = 0.45
    m.composeLabel = mkLabel(m.top, "", m.font, th.fg, m.composeX, m.composeY)
    m.maxChars = Int((w - pad * 2 - px(16)) / m.cell.w) - 1
    y = y + composeH
    ' keys
    m.keys = []
    allRows = []
    for each r in rows
        kr = []
        for each k in r
            kr.Push({ l: k, a: "char", v: k, w: 1 })
        end for
        allRows.Push(kr)
    end for
    for each r in ctrl
        allRows.Push(r)
    end for
    for each r in allRows
        x = pad
        nodes = []
        for each k in r
            kw = m.unit * k.w - gap
            bg = mkRect(m.top, x, y, kw, m.kh, th.bg)
            lbl = mkLabel(m.top, k.l, m.font, th.ui, x, y + (m.kh - m.cell.h) / 2)
            lbl.width = kw
            lbl.horizAlign = "center"
            nodes.Push({ k: k, bg: bg, lbl: lbl, cx: x + kw / 2 })
            x = x + m.unit * k.w
        end for
        m.keys.Push(nodes)
        y = y + m.kh + gap
    end for
    m.hintLabel = mkLabel(m.top, "", m.small, th.uiDim, pad, y + px(2))
    if m.row >= m.keys.Count() then m.row = m.keys.Count() - 1
    if m.col >= m.keys[m.row].Count() then m.col = m.keys[m.row].Count() - 1
    m.built = true
    paint()
    drawCompose()
end sub

sub paint()
    th = m.global.theme
    for r = 0 to m.keys.Count() - 1
        for c = 0 to m.keys[r].Count() - 1
            n = m.keys[r][c]
            if r = m.row and c = m.col then
                n.bg.color = th.ui
                n.lbl.color = th.bg
            else
                n.bg.color = th.bg
                n.lbl.color = th.ui
            end if
        end for
    end for
    h = "OK: press  REPLAY: backspace  <<  >>: move cursor  PLAY: "
    if m.top.mode = "field" then
        h = h + "OK  BACK: cancel"
    else
        h = h + "send+Enter  *: keybinds  BACK: close"
    end if
    if m.top.hint <> invalid and m.top.hint <> "" then h = m.top.hint
    m.hintLabel.text = h
end sub

sub drawCompose()
    th = m.global.theme
    if m.top.mode = "terminal" and m.top.direct then
        t = "DIRECT MODE - every key goes straight to the terminal"
        if m.ctrl then t = t + "  [Ctrl]"
        if m.alt then t = t + "  [Alt]"
        m.composeLabel.text = t
        m.composeLabel.color = th.accent
        m.caret.visible = false
        return
    end if
    m.composeLabel.color = th.fg
    m.caret.visible = true
    winStart = 0
    if m.cur > m.maxChars - 2 then winStart = m.cur - (m.maxChars - 2)
    shown = Mid(m.buf, winStart + 1, m.maxChars)
    prefix = ""
    if m.ctrl then prefix = "[Ctrl] "
    if m.alt then prefix = prefix + "[Alt] "
    m.composeLabel.text = shown
    if prefix <> "" and m.buf = "" then m.composeLabel.text = prefix + "(press a key)"
    m.caret.translation = [m.composeX + (m.cur - winStart) * m.cell.w, m.composeY]
end sub

sub emit(a as object)
    m.top.action = a
end sub

sub insertText(s as string)
    m.buf = Left(m.buf, m.cur) + s + Mid(m.buf, m.cur + 1)
    m.cur = m.cur + Len(s)
    m.top.text = m.buf
    drawCompose()
end sub

function currentMods() as object
    mods = []
    if m.ctrl then mods.Push("ctrl")
    if m.alt then mods.Push("alt")
    return mods
end function

' A typed character: composed, or sent immediately (direct mode or with Ctrl/Alt).
sub typeChar(ch as string)
    if m.top.mode = "terminal" and (m.top.direct or m.ctrl or m.alt) then
        if Len(ch) = 1 then
            emit({ type: "key", key: ch, mods: currentMods() })
        else
            emit({ type: "text", text: ch, enter: false })
        end if
        if m.ctrl or m.alt then
            m.ctrl = false
            m.alt = false
            build()
        end if
        return
    end if
    insertText(ch)
end sub

sub sendKeyNamed(name as string)
    emit({ type: "key", key: name, mods: currentMods() })
    if m.ctrl or m.alt then
        m.ctrl = false
        m.alt = false
        build()
    end if
end sub

sub pressKey(k as object)
    a = k.a
    direct = m.top.mode = "terminal" and m.top.direct
    if a = "char" then
        typeChar(k.v)
    else if a = "space" then
        typeChar(" ")
    else if a = "shift" then
        m.caps = not m.caps
        build()
    else if a = "page" then
        if m.page = "abc" then
            m.page = "sym"
        else
            m.page = "abc"
        end if
        build()
    else if a = "left" then
        if direct then
            sendKeyNamed("Left")
        else if m.cur > 0 then
            m.cur = m.cur - 1
            drawCompose()
        end if
    else if a = "right" then
        if direct then
            sendKeyNamed("Right")
        else if m.cur < Len(m.buf) then
            m.cur = m.cur + 1
            drawCompose()
        end if
    else if a = "del" then
        if direct then
            sendKeyNamed("Delete")
        else if m.cur < Len(m.buf) then
            m.buf = Left(m.buf, m.cur) + Mid(m.buf, m.cur + 2)
            m.top.text = m.buf
            drawCompose()
        end if
    else if a = "bksp" then
        backspace()
    else if a = "clear" then
        m.buf = ""
        m.cur = 0
        m.top.text = ""
        drawCompose()
    else if a = "send" or a = "sendEnter" then
        if direct then
            if a = "sendEnter" then sendKeyNamed("Enter")
        else
            emit({ type: "text", text: m.buf, enter: (a = "sendEnter") })
            m.buf = ""
            m.cur = 0
            m.top.text = ""
            drawCompose()
        end if
    else if a = "direct" then
        m.top.direct = not m.top.direct
        build()
    else if a = "ctrl" then
        m.ctrl = not m.ctrl
        build()
    else if a = "alt" then
        m.alt = not m.alt
        build()
    else if a = "esc" then
        sendKeyNamed("Escape")
    else if a = "tab" then
        sendKeyNamed("Tab")
    else if a = "paste" then
        clip = m.top.clipboard
        if clip <> invalid and clip <> "" then
            if direct then
                emit({ type: "text", text: clip, enter: false, paste: true })
            else
                insertText(clip)
            end if
        end if
    else if a = "keys" then
        emit({ type: "keybinds" })
    else if a = "move" then
        emit({ type: "move" })
    else if a = "ok" then
        emit({ type: "done", ok: true, text: m.buf })
    else if a = "cancel" then
        emit({ type: "done", ok: false, text: m.buf })
    end if
end sub

sub backspace()
    if m.top.mode = "terminal" and m.top.direct then
        sendKeyNamed("Backspace")
    else if m.cur > 0 then
        m.buf = Left(m.buf, m.cur - 1) + Mid(m.buf, m.cur + 1)
        m.cur = m.cur - 1
        m.top.text = m.buf
        drawCompose()
    end if
end sub

sub moveFocus(dr as integer, dc as integer)
    if dr <> 0 then
        x = m.keys[m.row][m.col].cx
        m.row = (m.row + dr + m.keys.Count()) mod m.keys.Count()
        best = 0
        bestD = 100000
        for c = 0 to m.keys[m.row].Count() - 1
            d = Abs(m.keys[m.row][c].cx - x)
            if d < bestD then
                bestD = d
                best = c
            end if
        end for
        m.col = best
    else
        n = m.keys[m.row].Count()
        m.col = (m.col + dc + n) mod n
    end if
    paint()
end sub

function onKeyEvent(key as string, press as boolean) as boolean
    ' a hidden panel can still hold focus on some Roku OS versions: never consume keys then
    if not m.top.visible then return false
    if not press or not m.built then return false
    if key = "up" then
        moveFocus(-1, 0)
    else if key = "down" then
        moveFocus(1, 0)
    else if key = "left" then
        moveFocus(0, -1)
    else if key = "right" then
        moveFocus(0, 1)
    else if key = "OK" then
        pressKey(m.keys[m.row][m.col].k)
    else if key = "replay" then
        backspace()
    else if key = "rewind" then
        pressKey({ a: "left" })
    else if key = "fastforward" then
        pressKey({ a: "right" })
    else if key = "play" then
        if m.top.mode = "field" then
            pressKey({ a: "ok" })
        else
            pressKey({ a: "sendEnter" })
        end if
    else if key = "options" then
        if m.top.mode = "terminal" then emit({ type: "keybinds" })
    else if key = "back" then
        if m.top.mode = "field" then
            emit({ type: "done", ok: false, text: m.buf })
        else
            emit({ type: "close" })
        end if
    else if Left(key, 4) = "Lit_" then
        ' literal characters from the Roku mobile app keyboard or ECP
        typeChar(litChar(key))
    else if LCase(key) = "backspace" then
        backspace()
    else if LCase(key) = "enter" then
        if m.top.mode = "field" then
            pressKey({ a: "ok" })
        else
            pressKey({ a: "sendEnter" })
        end if
    else
        return false
    end if
    return true
end function
