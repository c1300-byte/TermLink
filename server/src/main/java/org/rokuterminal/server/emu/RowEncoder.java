/*
 * Roku Terminal host server
 * Copyright (C) 2026 Roku Terminal contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.rokuterminal.server.emu;

import org.rokuterminal.server.util.Json;

/**
 * Encodes a terminal line as a compact list of styled runs for the Roku renderer:
 * <pre>[[col,"text",fg,bg,flags], ...]</pre>
 * fg/bg: -1 = theme foreground, -2 = theme background, 0..255 = xterm palette,
 * 0x1000000|RRGGBB = true color. Inverse video is resolved here. Blank cells with
 * the default background are omitted unless they sit inside a run of text (fewer nodes on the TV).
 */
public final class RowEncoder {
    private RowEncoder() {}

    private static final int SENT_FLAGS = Terminal.BOLD | Terminal.DIM | Terminal.ITALIC | Terminal.UNDERLINE | Terminal.STRIKE;

    public static String encode(Terminal.Line l, int cols, boolean reverseVideo) {
        StringBuilder out = new StringBuilder(64);
        out.append('[');
        int n = Math.min(cols, l.cp.length);
        boolean firstRun = true;
        int x = 0;
        StringBuilder text = new StringBuilder();
        while (x < n) {
            // blank default cells never start a run (single blanks inside a run are kept)
            if (isPlainBlank(l, x, reverseVideo)) {
                while (x < n && isPlainBlank(l, x, reverseVideo)) x++;
                continue;
            }
            int start = x;
            int fg = fg(l, x, reverseVideo), bg = bg(l, x, reverseVideo), fl = l.fl[x] & SENT_FLAGS;
            text.setLength(0);
            while (x < n) {
                if (x > start) {
                    if (fg(l, x, reverseVideo) != fg || bg(l, x, reverseVideo) != bg || (l.fl[x] & SENT_FLAGS) != fl) break;
                    if (isPlainBlank(l, x, reverseVideo) && x + 1 < n && isPlainBlank(l, x + 1, reverseVideo)) break;
                }
                int c = l.cp[x];
                if (c == Terminal.WIDE_TAIL) { x++; break; } // wide glyph ends a run so columns stay aligned
                if ((l.fl[x] & Terminal.HIDDEN) != 0 || c == 0) c = ' ';
                if (c > 0xFFFF) c = 0x25A1; // outside the Basic Multilingual Plane: show a box
                text.append((char) c);
                x++;
                if (x < n && l.cp[x] == Terminal.WIDE_TAIL) { x++; break; }
            }
            if (text.length() == 0) continue;
            if (!firstRun) out.append(',');
            firstRun = false;
            out.append('[').append(start).append(',');
            Json.quote(out, text.toString());
            out.append(',').append(fg).append(',').append(bg).append(',').append(fl).append(']');
        }
        out.append(']');
        return out.toString();
    }

    private static boolean inverse(Terminal.Line l, int x, boolean rv) {
        return ((l.fl[x] & Terminal.INVERSE) != 0) ^ rv;
    }

    private static int fg(Terminal.Line l, int x, boolean rv) {
        return inverse(l, x, rv) ? l.bg[x] : l.fg[x];
    }

    private static int bg(Terminal.Line l, int x, boolean rv) {
        return inverse(l, x, rv) ? l.fg[x] : l.bg[x];
    }

    private static boolean isPlainBlank(Terminal.Line l, int x, boolean rv) {
        int c = l.cp[x];
        return (c == 0 || c == ' ') && bg(l, x, rv) == Terminal.DEFAULT_BG
                && (l.fl[x] & (Terminal.UNDERLINE | Terminal.STRIKE)) == 0;
    }
}
