' Roku Terminal - keybind panel
' Copyright (C) 2026 Roku Terminal contributors
' SPDX-License-Identifier: GPL-3.0-or-later

sub init()
    m.top.focusable = true
    m.grid = m.top.findNode("gridGroup")
    m.editor = m.top.findNode("editor")
    m.osk = m.top.findNode("osk")
    m.editor.observeField("selected", "onEditorSelect")
    m.editor.observeField("cycled", "onEditorCycle")
    m.editor.observeField("cancelled", "onEditorCancel")
    m.osk.observeField("action", "onOsk")
    m.editMode = false
    m.sel = 0
    m.cols = 5
end sub

function open(p = invalid as dynamic) as boolean
    m.binds = loadKeybinds()
    m.editMode = false
    m.state = "grid"
    m.editor.visible = false
    m.osk.visible = false
    drawGrid()
    m.top.setFocus(true)
    return true
end function

sub save()
    regWriteJson("keybinds", m.binds)
end sub

function controls() as object
    if m.editMode then return [{ l: "Done editing", a: "edit" }, { l: "Add keybind", a: "add" }, { l: "Reset to defaults", a: "reset" }, { l: "Close", a: "close" }]
    return [{ l: "Edit", a: "edit" }, { l: "Close", a: "close" }]
end function

sub drawGrid()
    m.grid.removeChildrenIndex(m.grid.getChildCount(), 0)
    th = m.global.theme
    w = m.top.panelWidth
    pad = px(12)
    bw = (w - pad * 2) / m.cols
    bh = px(34)
    font = mkFont(px(16))
    title = mkFont(px(20), true)
    n = m.binds.Count()
    nrows = Int((n + m.cols - 1) / m.cols) + 1
    h = pad * 3 + px(30) + nrows * (bh + px(4)) + px(24)
    mkRect(m.grid, 0, 0, w, h, th.panel)
    mkRect(m.grid, 0, 0, w, px(2), th.ui)
    mkRect(m.grid, 0, h - px(2), w, px(2), th.ui)
    t = "KEYBINDS  - OK runs the selected key"
    if m.editMode then t = "EDIT KEYBINDS  - OK edits the selected key"
    mkLabel(m.grid, t, title, th.accent, pad, pad)
    y0 = pad + px(36)
    m.items = []
    for i = 0 to n - 1
        b = m.binds[i]
        x = pad + (i mod m.cols) * bw
        y = y0 + Int(i / m.cols) * (bh + px(4))
        m.items.Push({ x: x, y: y, w: bw - px(6), label: b.label, kind: "bind", idx: i })
    end for
    cy = y0 + Int((n + m.cols - 1) / m.cols) * (bh + px(4)) + px(6)
    cx = pad
    for each c in controls()
        cw = px(200)
        m.items.Push({ x: cx, y: cy, w: cw, label: c.l, kind: "ctl", a: c.a })
        cx = cx + cw + px(8)
    end for
    if m.sel >= m.items.Count() then m.sel = m.items.Count() - 1
    m.nodes = []
    for i = 0 to m.items.Count() - 1
        it = m.items[i]
        r = mkRect(m.grid, it.x, it.y, it.w, bh, th.bg)
        l = mkLabel(m.grid, it.label, font, th.ui, it.x, it.y + px(6))
        l.width = it.w
        l.horizAlign = "center"
        m.nodes.Push({ r: r, l: l })
    end for
    mkLabel(m.grid, "Arrows: move   OK: select   BACK: close", mkFont(px(13)), th.uiDim, pad, h - px(22))
    paintGrid()
end sub

sub paintGrid()
    th = m.global.theme
    for i = 0 to m.nodes.Count() - 1
        if i = m.sel then
            m.nodes[i].r.color = th.ui
            m.nodes[i].l.color = th.bg
        else
            m.nodes[i].r.color = th.bg
            m.nodes[i].l.color = th.ui
        end if
    end for
end sub

' nearest item in a direction (simple spatial navigation)
sub moveSel(dx as integer, dy as integer)
    cur = m.items[m.sel]
    best = -1
    bestD = 1.0e9
    for i = 0 to m.items.Count() - 1
        if i <> m.sel then
            it = m.items[i]
            ddx = it.x - cur.x
            ddy = it.y - cur.y
            ok = false
            if dx > 0 and ddx > 0 and Abs(ddy) < px(10) then ok = true
            if dx < 0 and ddx < 0 and Abs(ddy) < px(10) then ok = true
            if dy > 0 and ddy > px(10) then ok = true
            if dy < 0 and ddy < -px(10) then ok = true
            if ok then
                d = Abs(ddx) + Abs(ddy) * 3
                if d < bestD then
                    bestD = d
                    best = i
                end if
            end if
        end if
    end for
    if best >= 0 then
        m.sel = best
        paintGrid()
    end if
end sub

sub activate()
    it = m.items[m.sel]
    if it.kind = "ctl" then
        if it.a = "close" then
            m.top.action = { type: "close" }
        else if it.a = "edit" then
            m.editMode = not m.editMode
            drawGrid()
        else if it.a = "add" then
            m.binds.Push({ label: "New key", key: "a", mods: ["ctrl"] })
            save()
            m.sel = m.binds.Count() - 1
            drawGrid()
            openEditor(m.sel)
        else if it.a = "reset" then
            m.binds = defaultKeybinds()
            save()
            drawGrid()
        end if
    else
        if m.editMode then
            openEditor(it.idx)
        else
            m.top.action = { type: "exec", bind: m.binds[it.idx] }
        end if
    end if
end sub

' ---------------------------------------------------------------- editor

function bindKind(b as object) as string
    if b.sticky <> invalid then return "sticky"
    if b.text <> invalid then return "text"
    return "key"
end function

function hasMod(b as object, md as string) as boolean
    if b.mods = invalid then return false
    for each x in b.mods
        if x = md then return true
    end for
    return false
end function

function onOff(v as boolean) as string
    if v then return "on"
    return "off"
end function

function shownText(t as string) as string
    out = ""
    for i = 1 to Len(t)
        c = Mid(t, i, 1)
        if c = Chr(13) then
            out = out + "<Enter>"
        else
            out = out + c
        end if
    end for
    return out
end function

sub openEditor(idx as integer)
    m.editIdx = idx
    m.draft = ParseJson(FormatJson(m.binds[idx]))
    m.state = "editor"
    refreshEditor()
    m.editor.boxWidth = px(620)
    m.editor.translation = [(m.top.panelWidth - px(620)) / 2, px(20)]
    m.editor.visible = true
    m.editor.focusIndex = 0
    m.editor.setFocus(true)
end sub

sub refreshEditor()
    b = m.draft
    k = bindKind(b)
    items = [{ label: "Label", value: b.label, hint: "OK: edit the label shown on the button", act: "label" }]
    items.Push({ label: "Type", value: k, hint: "LEFT/RIGHT: key combination, text, or sticky modifier", act: "kind" })
    if k = "key" then
        items.Push({ label: "Key", value: b.key, hint: "LEFT/RIGHT: choose the key", act: "key" })
        items.Push({ label: "Ctrl", value: onOff(hasMod(b, "ctrl")), act: "ctrl" })
        items.Push({ label: "Alt", value: onOff(hasMod(b, "alt")), act: "alt" })
        items.Push({ label: "Shift", value: onOff(hasMod(b, "shift")), act: "shift" })
    else if k = "text" then
        t = b.text
        enter = Right(t, 1) = Chr(13)
        if enter then t = Left(t, Len(t) - 1)
        items.Push({ label: "Text", value: shownText(t), hint: "OK: edit the text that is typed", act: "text" })
        items.Push({ label: "Press Enter after", value: onOff(enter), act: "enter" })
    else
        items.Push({ label: "Modifier", value: b.sticky, hint: "Applies to the next key you press", act: "sticky" })
    end if
    items.Push({ label: "Save", act: "save" })
    items.Push({ label: "Delete keybind", act: "delete" })
    items.Push({ label: "Move earlier", act: "up" })
    items.Push({ label: "Move later", act: "down" })
    items.Push({ label: "Cancel", act: "cancel" })
    m.editorItems = items
    m.editor.title = "Edit keybind"
    m.editor.items = items
end sub

sub toggleMod(md as string)
    b = m.draft
    mods = []
    found = false
    if b.mods <> invalid then
        for each x in b.mods
            if x = md then
                found = true
            else
                mods.Push(x)
            end if
        end for
    end if
    if not found then mods.Push(md)
    b.mods = mods
end sub

sub onEditorCycle(ev as object)
    c = ev.getData()
    it = m.editorItems[c.index]
    b = m.draft
    if it.act = "kind" then
        order = ["key", "text", "sticky"]
        k = bindKind(b)
        i = 0
        for j = 0 to 2
            if order[j] = k then i = j
        end for
        i = (i + c.dir + 3) mod 3
        b.Delete("key")
        b.Delete("text")
        b.Delete("sticky")
        b.Delete("mods")
        if order[i] = "key" then
            b.key = "a"
            b.mods = ["ctrl"]
        else if order[i] = "text" then
            b.text = ""
        else
            b.sticky = "ctrl"
        end if
    else if it.act = "key" then
        names = keyNames()
        i = 0
        for j = 0 to names.Count() - 1
            if names[j] = b.key then i = j
        end for
        b.key = names[(i + c.dir + names.Count()) mod names.Count()]
    else if it.act = "ctrl" or it.act = "alt" or it.act = "shift" then
        toggleMod(it.act)
    else if it.act = "enter" then
        if Right(b.text, 1) = Chr(13) then
            b.text = Left(b.text, Len(b.text) - 1)
        else
            b.text = b.text + Chr(13)
        end if
    else if it.act = "sticky" then
        if b.sticky = "ctrl" then
            b.sticky = "alt"
        else
            b.sticky = "ctrl"
        end if
    end if
    fi = m.editor.focusIndex
    refreshEditor()
    m.editor.focusIndex = fi
end sub

sub onEditorSelect(ev as object)
    it = m.editorItems[ev.getData()]
    a = it.act
    if a = "label" or a = "text" then
        m.oskField = a
        m.osk.mode = "field"
        if a = "label" then
            m.osk.title = "Keybind label"
            m.osk.text = m.draft.label
        else
            t = m.draft.text
            if Right(t, 1) = Chr(13) then t = Left(t, Len(t) - 1)
            m.osk.title = "Text to type"
            m.osk.text = t
        end if
        m.osk.callFunc("start", {})
        m.osk.translation = [(m.top.panelWidth - m.osk.kbWidth) / 2, px(10)]
        m.osk.visible = true
        m.osk.setFocus(true)
        m.state = "osk"
    else if a = "save" then
        m.binds[m.editIdx] = m.draft
        save()
        closeEditor()
    else if a = "delete" then
        m.binds.Delete(m.editIdx)
        save()
        m.sel = 0
        closeEditor()
    else if a = "up" or a = "down" then
        j = m.editIdx - 1
        if a = "down" then j = m.editIdx + 1
        if j >= 0 and j < m.binds.Count() then
            tmp = m.binds[j]
            m.binds[j] = m.binds[m.editIdx]
            m.binds[m.editIdx] = tmp
            m.editIdx = j
            save()
            m.sel = j
        end if
        closeEditor()
    else if a = "cancel" then
        closeEditor()
    end if
end sub

sub onEditorCancel()
    closeEditor()
end sub

sub closeEditor()
    m.editor.visible = false
    m.state = "grid"
    drawGrid()
    m.top.setFocus(true)
end sub

sub onOsk(ev as object)
    a = ev.getData()
    if a.type <> "done" then return
    m.osk.visible = false
    if a.ok then
        if m.oskField = "label" then
            m.draft.label = a.text
        else
            enter = Right(m.draft.text, 1) = Chr(13)
            m.draft.text = a.text
            if enter then m.draft.text = a.text + Chr(13)
        end if
    end if
    m.state = "editor"
    fi = m.editor.focusIndex
    refreshEditor()
    m.editor.focusIndex = fi
    m.editor.setFocus(true)
end sub

function onKeyEvent(key as string, press as boolean) as boolean
    ' a hidden panel can still hold focus on some Roku OS versions: never consume keys then
    if not m.top.visible then return false
    if not press then return false
    if m.state <> "grid" then return false
    if key = "left" then
        moveSel(-1, 0)
    else if key = "right" then
        moveSel(1, 0)
    else if key = "up" then
        moveSel(0, -1)
    else if key = "down" then
        moveSel(0, 1)
    else if key = "OK" then
        activate()
    else if key = "back" or key = "options" then
        m.top.action = { type: "close" }
    else
        return false
    end if
    return true
end function
