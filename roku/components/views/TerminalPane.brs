' Roku Terminal - terminal pane renderer
' Copyright (C) 2026 Roku Terminal contributors
' SPDX-License-Identifier: GPL-3.0-or-later
'
' The host runs the terminal emulator; this pane only draws rows of styled runs
' ([col, text, fg, bg, flags]) received in frames. Nodes are pooled per row and
' only changed rows are touched, which keeps the render thread cheap on low-end TVs.

sub init()
    m.rows = 0
    m.cols = 0
    m.rowBg = []
    m.rowTx = []
    m.cur = [0, 0, 0]
    m.built = false
end sub

' params: {fontSize, theme, boldBright, cols (0 = fit), rows (0 = fit)}
function setup(p as object) as object
    m.theme = m.global.theme
    m.pal = buildPalette(m.theme)
    m.boldBright = p.boldBright
    fs = p.fontSize
    pad = px(4)
    ' optional fixed geometry: choose the largest font that fits
    if p.cols <> invalid and p.cols > 0 then
        while fs > px(8)
            c = measureCell(mkFont(fs))
            if c.w * p.cols <= m.top.paneWidth - pad * 2 and c.h * p.rows <= m.top.paneHeight - pad * 2 then exit while
            fs = fs - 1
        end while
    end if
    m.font = mkFont(fs)
    m.bold = mkFont(fs, true)
    cell = measureCell(m.font)
    m.cw = cell.w
    m.ch = cell.h
    m.pad = pad
    m.fitCols = Int((m.top.paneWidth - pad * 2) / m.cw)
    m.fitRows = Int((m.top.paneHeight - pad * 2) / m.ch)
    if p.cols <> invalid and p.cols > 0 then
        if p.cols < m.fitCols then m.fitCols = p.cols
        if p.rows < m.fitRows then m.fitRows = p.rows
    end if
    if m.fitCols < 10 then m.fitCols = 10
    if m.fitRows < 3 then m.fitRows = 3
    build()
    return gridSize()
end function

function gridSize(p = invalid as dynamic) as object
    return { cols: m.fitCols, rows: m.fitRows, cw: m.cw, ch: m.ch }
end function

sub build()
    m.top.removeChildrenIndex(m.top.getChildCount(), 0)
    th = m.theme
    m.bgRect = mkRect(m.top, 0, 0, m.top.paneWidth, m.top.paneHeight, th.bg)
    m.content = CreateObject("roSGNode", "Group")
    m.content.translation = [m.pad, m.pad]
    m.top.appendChild(m.content)
    m.bgLayer = CreateObject("roSGNode", "Group")
    m.content.appendChild(m.bgLayer)
    m.cursor = mkRect(m.content, 0, 0, m.cw, m.ch, th.cursor)
    m.cursor.opacity = 0.55
    m.cursor.visible = false
    m.txLayer = CreateObject("roSGNode", "Group")
    m.content.appendChild(m.txLayer)
    m.border = []
    bw = px(2)
    w = m.top.paneWidth
    h = m.top.paneHeight
    m.border.Push(mkRect(m.top, 0, 0, w, bw, th.ui))
    m.border.Push(mkRect(m.top, 0, h - bw, w, bw, th.ui))
    m.border.Push(mkRect(m.top, 0, 0, bw, h, th.ui))
    m.border.Push(mkRect(m.top, w - bw, 0, bw, h, th.ui))
    m.overlayBg = mkRect(m.top, 0, h - m.ch - px(10), w, m.ch + px(10), th.panel)
    m.overlay = mkLabel(m.top, "", mkFont(px(15)), th.accent, px(10), h - m.ch - px(6))
    m.overlayBg.visible = false
    m.overlay.visible = false
    m.rowBg = []
    m.rowTx = []
    m.rows = 0
    m.cols = 0
    m.built = true
    drawBorder()
end sub

sub drawBorder()
    if not m.built then return
    for each b in m.border
        b.visible = m.top.active
    end for
    if m.cursor <> invalid then m.cursor.visible = m.top.active and m.cur[2] = 1
end sub

function reset(p = invalid as dynamic) as boolean
    for y = 0 to m.rows - 1
        hideFrom(m.rowBg[y], 0)
        hideFrom(m.rowTx[y], 0)
    end for
    m.cursor.visible = false
    setOverlay("")
    return true
end function

function setOverlay(text as string) as boolean
    if not m.built then return false
    m.overlay.text = text
    m.overlay.visible = text <> ""
    m.overlayBg.visible = text <> ""
    return true
end function

sub ensureRows(n as integer)
    while m.rowBg.Count() < n
        y = m.rowBg.Count()
        g1 = CreateObject("roSGNode", "Group")
        g1.translation = [0, y * m.ch]
        m.bgLayer.appendChild(g1)
        g2 = CreateObject("roSGNode", "Group")
        g2.translation = [0, y * m.ch]
        m.txLayer.appendChild(g2)
        m.rowBg.Push({ grp: g1, nodes: [], used: 0 })
        m.rowTx.Push({ grp: g2, nodes: [], used: 0 })
    end while
    ' rows beyond the new size are hidden
    for y = n to m.rowBg.Count() - 1
        hideFrom(m.rowBg[y], 0)
        hideFrom(m.rowTx[y], 0)
    end for
end sub

sub hideFrom(pool as object, idx as integer)
    for i = idx to pool.used - 1
        pool.nodes[i].n.visible = false
    end for
    pool.used = idx
end sub

function rectAt(pool as object, i as integer) as object
    if i < pool.nodes.Count() then
        r = pool.nodes[i].n
    else
        r = CreateObject("roSGNode", "Rectangle")
        pool.grp.appendChild(r)
        pool.nodes.Push({ n: r })
    end if
    r.visible = true
    return r
end function

function labelAt(pool as object, i as integer) as object
    if i < pool.nodes.Count() then
        it = pool.nodes[i]
    else
        l = CreateObject("roSGNode", "Label")
        l.font = m.font
        pool.grp.appendChild(l)
        it = { n: l, bold: false }
        pool.nodes.Push(it)
    end if
    it.n.visible = true
    return it
end function

' frame: {s, c, h, full, r:[[y, runs]], cur:[x,y,vis], sb:[offset,total], alt, rv}
function applyFrame(f as object) as boolean
    if not m.built then return false
    rows = f.h
    if rows <> m.rows or f.c <> m.cols then
        ensureRows(rows)
        m.rows = rows
        m.cols = f.c
    end if
    for each row in f.r
        drawRow(row[0], row[1])
    end for
    m.cur = f.cur
    m.cursor.translation = [m.cur[0] * m.cw, m.cur[1] * m.ch]
    m.cursor.visible = m.top.active and m.cur[2] = 1
    if f.sb <> invalid and f.sb[0] > 0 then
        setOverlay("SCROLLBACK  " + intStr(f.sb[0]) + " of " + intStr(f.sb[1]) + " lines up   UP/DOWN << >> scroll   OK: back to live")
    else if m.overlay.text <> "" and Left(m.overlay.text, 10) = "SCROLLBACK" then
        setOverlay("")
    end if
    return true
end function

sub drawRow(y as integer, runs as object)
    if y < 0 or y >= m.rowBg.Count() then return
    bgPool = m.rowBg[y]
    txPool = m.rowTx[y]
    bi = 0
    ti = 0
    th = m.theme
    for each rn in runs
        col = rn[0]
        text = rn[1]
        fg = rn[2]
        bg = rn[3]
        fl = rn[4]
        x = col * m.cw
        n = Len(text)
        if bg <> -2 then
            r = rectAt(bgPool, bi)
            bi = bi + 1
            r.translation = [x, 0]
            r.width = n * m.cw
            r.height = m.ch
            r.color = colorOf(bg, m.pal, th)
            r.opacity = 1
        end if
        isBold = (fl and 1) <> 0
        if isBold and m.boldBright and fg >= 0 and fg < 8 then fg = fg + 8
        fgc = colorOf(fg, m.pal, th)
        if (fl and 8) <> 0 or (fl and 128) <> 0 then
            ' underline / strike-through
            u = rectAt(bgPool, bi)
            bi = bi + 1
            uh = Int(m.ch / 14) + 1
            if (fl and 8) <> 0 then
                u.translation = [x, m.ch - uh - 1]
            else
                u.translation = [x, Int(m.ch / 2)]
            end if
            u.width = n * m.cw
            u.height = uh
            u.color = fgc
            u.opacity = 1
        end if
        if text.Trim() <> "" then
            it = labelAt(txPool, ti)
            ti = ti + 1
            l = it.n
            if it.bold <> isBold then
                if isBold then
                    l.font = m.bold
                else
                    l.font = m.font
                end if
                it.bold = isBold
            end if
            l.text = text
            l.translation = [x, 0]
            l.color = fgc
            if (fl and 2) <> 0 then
                l.opacity = 0.6
            else
                l.opacity = 1
            end if
        end if
    end for
    hideFrom(bgPool, bi)
    hideFrom(txPool, ti)
end sub
