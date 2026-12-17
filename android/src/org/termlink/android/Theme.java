/*
 * TermLink for Android - colour themes (same as the Roku and iOS apps)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.termlink.android;

final class Theme {
    final String name, title;
    final int bg, fg, cursor, ui, dim, panel, warn;
    final int[] palette = new int[256];

    private Theme(String name, String title, int bg, int fg, int cursor, int ui, int dim, int panel, int warn, int[] p16) {
        this.name = name; this.title = title;
        this.bg = 0xff000000 | bg; this.fg = 0xff000000 | fg; this.cursor = 0xff000000 | cursor;
        this.ui = 0xff000000 | ui; this.dim = 0xff000000 | dim; this.panel = 0xff000000 | panel; this.warn = 0xff000000 | warn;
        for (int i = 0; i < 16; i++) palette[i] = 0xff000000 | p16[i];
        int[] lv = {0, 95, 135, 175, 215, 255};
        int k = 16;
        for (int r = 0; r < 6; r++) for (int g = 0; g < 6; g++) for (int b = 0; b < 6; b++)
            palette[k++] = 0xff000000 | lv[r] << 16 | lv[g] << 8 | lv[b];
        for (int i = 0; i < 24; i++) { int v = 8 + i * 10; palette[k++] = 0xff000000 | v << 16 | v << 8 | v; }
    }

    private static final int[] XTERM = {0x000000, 0xCD3131, 0x0DBC79, 0xE5E510, 0x2472C8, 0xBC3FBC, 0x11A8CD, 0xE5E5E5,
            0x666666, 0xF14C4C, 0x23D18B, 0xF5F543, 0x3B8EEA, 0xD670D6, 0x29B8DB, 0xFFFFFF};
    private static final int[] VGA = {0x000000, 0xAA0000, 0x00AA00, 0xAA5500, 0x0000AA, 0xAA00AA, 0x00AAAA, 0xAAAAAA,
            0x555555, 0xFF5555, 0x55FF55, 0xFFFF55, 0x5555FF, 0xFF55FF, 0x55FFFF, 0xFFFFFF};
    private static final int[] PAPER = {0x000000, 0xB00000, 0x007000, 0x806000, 0x0030B0, 0x900090, 0x007080, 0x606060,
            0x404040, 0xD00000, 0x009000, 0x907000, 0x0040D0, 0xB000B0, 0x008FA0, 0x202020};

    static final Theme[] ALL = {
            new Theme("phosphor", "Green phosphor", 0x050A05, 0x33FF66, 0x33FF66, 0x33FF66, 0x1C6B33, 0x0C1A0E, 0xFF6644, XTERM),
            new Theme("amber", "Amber monitor", 0x120A00, 0xFFB000, 0xFFB000, 0xFFB000, 0x7A5400, 0x1E1300, 0xFF5555, XTERM),
            new Theme("paper", "IBM white", 0xF2F2EA, 0x1A1A1A, 0x1A1A1A, 0x1A1A1A, 0x8A8A80, 0xDCDCD2, 0xB00000, PAPER),
            new Theme("classic", "Classic VGA", 0x000000, 0xAAAAAA, 0xAAAAAA, 0x55FFFF, 0x0000AA, 0x0000AA, 0xFF5555, VGA),
            new Theme("contrast", "High contrast", 0x000000, 0xFFFFFF, 0xFFFF00, 0xFFFFFF, 0x9A9A9A, 0x202020, 0xFF4040, XTERM),
    };

    static Theme named(String n) {
        for (Theme t : ALL) if (t.name.equals(n)) return t;
        return ALL[0];
    }

    /** Server colour value: -1 theme fg, -2 theme bg, 0..255 palette, 0x1000000|RGB true colour. */
    int color(int c, boolean bold, boolean boldBright) {
        if (c == -1) return fg;
        if (c == -2) return bg;
        if ((c & 0x1000000) != 0) return 0xff000000 | (c & 0xffffff);
        if (c >= 0 && c < 256) {
            if (bold && boldBright && c < 8) c += 8;
            return palette[c];
        }
        return fg;
    }
}
