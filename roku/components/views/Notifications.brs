' Roku Terminal - Notifications
' Copyright (C) 2026 Roku Terminal contributors
' SPDX-License-Identifier: GPL-3.0-or-later

sub init()
    m.list = []
    m.nextId = 1
end sub

' p: {msg, important}
function notify(p as object) as integer
    t = CreateObject("roSGNode", "Timer")
    t.repeat = false
    if p.important = true then
        t.duration = 30
    else
        t.duration = 10
    end if
    id = m.nextId
    m.nextId = m.nextId + 1
    t.id = "n" + intStr(id)
    t.observeField("fire", "onExpire")
    m.top.appendChild(t)
    t.control = "start"
    m.list.Unshift({ id: id, msg: p.msg, important: p.important = true, timer: t })
    while m.list.Count() > 4
        old = m.list.Pop()
        old.timer.control = "stop"
        m.top.removeChild(old.timer)
    end while
    draw()
    return id
end function

sub onExpire(ev as object)
    node = ev.getRoSGNode()
    for i = 0 to m.list.Count() - 1
        if m.list[i].timer.id = node.id then
            m.list.Delete(i)
            exit for
        end if
    end for
    m.top.removeChild(node)
    draw()
end sub

function dismissNewest(p = invalid as dynamic) as boolean
    if m.list.Count() = 0 then return false
    n = m.list.Shift()
    n.timer.control = "stop"
    m.top.removeChild(n.timer)
    draw()
    return true
end function

function dismissAll(p = invalid as dynamic) as boolean
    while m.list.Count() > 0
        dismissNewest()
    end while
    return true
end function

sub draw()
    ' remove drawn boxes (keep timers)
    for i = m.top.getChildCount() - 1 to 0 step -1
        c = m.top.getChild(i)
        if c.subtype() <> "Timer" then m.top.removeChild(c)
    end for
    th = m.global.theme
    font = mkFont(px(15))
    small = mkFont(px(12))
    w = m.top.boxWidth
    y = 0
    for each n in m.list
        lines = wrapText(n.msg, Int((w - px(24)) / (px(15) * 0.61)))
        h = px(14) + lines.Count() * px(20) + px(18)
        col = th.ui
        if n.important then col = th.warn
        g = CreateObject("roSGNode", "Group")
        g.translation = [0, y]
        m.top.appendChild(g)
        mkRect(g, 0, 0, w, h, th.panel)
        mkRect(g, 0, 0, px(4), h, col)
        ly = px(8)
        for each ln in lines
            mkLabel(g, ln, font, col, px(14), ly)
            ly = ly + px(20)
        end for
        mkLabel(g, "PLAY: dismiss", small, th.uiDim, px(14), ly)
        y = y + h + px(6)
    end for
    m.top.count = m.list.Count()
end sub

function wrapText(s as string, n as integer) as object
    out = []
    line = ""
    for each word in s.Split(" ")
        if Len(line) + Len(word) + 1 > n and line <> "" then
            out.Push(line)
            line = word
        else if line = "" then
            line = word
        else
            line = line + " " + word
        end if
    end for
    if line <> "" then out.Push(line)
    return out
end function
