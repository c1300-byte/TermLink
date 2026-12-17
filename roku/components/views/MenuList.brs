' Roku Terminal - MenuList
' Copyright (C) 2026 Roku Terminal contributors
' SPDX-License-Identifier: GPL-3.0-or-later

sub init()
    m.top.focusable = true
    m.first = 0
end sub

sub render()
    m.top.removeChildrenIndex(m.top.getChildCount(), 0)
    th = m.global.theme
    items = m.top.items
    if items = invalid then items = []
    font = mkFont(px(18))
    small = mkFont(px(14))
    titleFont = mkFont(px(22), true)
    w = m.top.boxWidth
    rowH = px(30)
    pad = px(14)
    y = pad
    vis = m.top.maxVisible
    if items.Count() < vis then vis = items.Count()
    fi = m.top.focusIndex
    if fi < m.first then m.first = fi
    if fi >= m.first + vis then m.first = fi - vis + 1
    if m.first < 0 then m.first = 0
    hTitle = 0
    if m.top.title <> "" then hTitle = px(36)
    hSub = 0
    if m.top.subtitle <> "" then hSub = px(26) * (m.top.subtitle.Split(Chr(10)).Count())
    hint = ""
    if fi >= 0 and fi < items.Count() and items[fi].hint <> invalid then hint = items[fi].hint
    hHint = px(28)
    total = pad * 2 + hTitle + hSub + vis * rowH + hHint
    mkRect(m.top, 0, 0, w, total, th.panel)
    mkRect(m.top, 0, 0, w, px(2), th.ui)
    mkRect(m.top, 0, total - px(2), w, px(2), th.ui)
    mkRect(m.top, 0, 0, px(2), total, th.ui)
    mkRect(m.top, w - px(2), 0, px(2), total, th.ui)
    if hTitle > 0 then
        mkLabel(m.top, m.top.title, titleFont, th.accent, pad, y)
        y = y + hTitle
    end if
    if hSub > 0 then
        for each line in m.top.subtitle.Split(Chr(10))
            mkLabel(m.top, line, small, th.uiDim, pad, y)
            y = y + px(26)
        end for
    end if
    for i = m.first to m.first + vis - 1
        it = items[i]
        focused = (i = fi) and m.top.hasFocus()
        col = th.ui
        if it.disabled = true then col = th.uiDim
        if i = fi then
            mkRect(m.top, px(6), y - px(2), w - px(12), rowH, th.ui)
            col = th.bg
        end if
        prefix = "  "
        if i = fi then prefix = "> "
        mkLabel(m.top, prefix + it.label, font, col, pad, y)
        if it.value <> invalid then
            v = it.value
            if i = fi then v = "< " + v + " >"
            lv = mkLabel(m.top, v, font, col, 0, y)
            lv.width = w - pad * 2
            lv.horizAlign = "right"
            lv.translation = [pad, y]
        end if
        y = y + rowH
    end for
    if items.Count() > vis then
        more = mkLabel(m.top, intStr(fi + 1) + "/" + intStr(items.Count()), small, th.uiDim, 0, y + px(4))
        more.width = w - pad * 2
        more.horizAlign = "right"
        more.translation = [pad, y + px(4)]
    end if
    if hint <> "" then mkLabel(m.top, hint, small, th.uiDim, pad, y + px(4))
end sub

function onKeyEvent(key as string, press as boolean) as boolean
    ' a hidden panel can still hold focus on some Roku OS versions: never consume keys then
    if not m.top.visible then return false
    if not press then return false
    items = m.top.items
    if items = invalid or items.Count() = 0 then
        if key = "back" then
            m.top.cancelled = true
            return true
        end if
        return false
    end if
    fi = m.top.focusIndex
    if key = "up" then
        fi = fi - 1
        if fi < 0 then fi = items.Count() - 1
        m.top.focusIndex = fi
        return true
    else if key = "down" then
        fi = fi + 1
        if fi >= items.Count() then fi = 0
        m.top.focusIndex = fi
        return true
    else if key = "OK" then
        if items[fi].disabled <> true then m.top.selected = fi
        return true
    else if key = "left" or key = "right" then
        if items[fi].value <> invalid then
            d = 1
            if key = "left" then d = -1
            m.top.cycled = { index: fi, dir: d }
        end if
        return true
    else if key = "back" then
        m.top.cancelled = true
        return true
    end if
    return false
end function
