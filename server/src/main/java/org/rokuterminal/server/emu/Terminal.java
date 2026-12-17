/*
 * Roku Terminal host server
 * Copyright (C) 2026 Roku Terminal contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.rokuterminal.server.emu;

import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

/**
 * An xterm-compatible (TERM=xterm-256color) terminal emulator.
 *
 * The emulator runs on the host so the Roku only renders finished screen rows.
 * It implements the VT100/VT220/xterm subset used by shells and full-screen
 * programs (vim, nano, micro, htop, less, tmux): cursor addressing, scroll
 * regions, insert/delete, erase, SGR colors (16/256/truecolor), alternate
 * screen, DEC line drawing, application cursor/keypad modes, bracketed paste,
 * device status / attribute replies, OSC title and OSC 52 clipboard.
 *
 * Not thread-safe: callers synchronize on the instance.
 */
public final class Terminal {

    /** Callbacks raised while processing output. */
    public interface Listener {
        void reply(byte[] bytes);              // bytes to write back to the program (DSR, DA, ...)
        default void title(String title) {}
        default void bell() {}
        default void clipboard(String text) {}
    }

    // Cell attribute flags
    public static final int BOLD = 1, DIM = 2, ITALIC = 4, UNDERLINE = 8, BLINK = 16, INVERSE = 32, HIDDEN = 64, STRIKE = 128;
    public static final int DEFAULT_FG = -1, DEFAULT_BG = -2, TRUECOLOR = 0x1000000;
    static final int WIDE_TAIL = -1;

    /** One screen line. cp==0 means blank cell. */
    public static final class Line {
        int[] cp, fg, bg;
        byte[] fl;
        boolean wrapped;

        Line(int cols, int bgColor) {
            cp = new int[cols]; fg = new int[cols]; bg = new int[cols]; fl = new byte[cols];
            java.util.Arrays.fill(fg, DEFAULT_FG);
            java.util.Arrays.fill(bg, bgColor);
        }

        int length() { return cp.length; }

        void clear(int from, int to, int bgColor) {
            for (int i = Math.max(0, from); i < Math.min(to, cp.length); i++) {
                cp[i] = 0; fg[i] = DEFAULT_FG; bg[i] = bgColor; fl[i] = 0;
            }
        }

        void resize(int cols) {
            int old = cp.length;
            if (old == cols) return;
            cp = java.util.Arrays.copyOf(cp, cols);
            fg = java.util.Arrays.copyOf(fg, cols);
            bg = java.util.Arrays.copyOf(bg, cols);
            fl = java.util.Arrays.copyOf(fl, cols);
            for (int i = old; i < cols; i++) { fg[i] = DEFAULT_FG; bg[i] = DEFAULT_BG; }
            if (cols > 0 && cp[cols - 1] != 0 && CharWidth.of(cp[cols - 1]) == 2) cp[cols - 1] = 0;
        }

        /** Copy trimmed to the last non-blank cell (used for scrollback to save memory). */
        Line trimmedCopy() {
            int n = cp.length;
            while (n > 0 && cp[n - 1] == 0 && bg[n - 1] == DEFAULT_BG && fl[n - 1] == 0) n--;
            Line l = new Line(0, DEFAULT_BG);
            l.cp = java.util.Arrays.copyOf(cp, n); l.fg = java.util.Arrays.copyOf(fg, n);
            l.bg = java.util.Arrays.copyOf(bg, n); l.fl = java.util.Arrays.copyOf(fl, n);
            l.wrapped = wrapped;
            return l;
        }

        public String text() {
            StringBuilder sb = new StringBuilder();
            for (int c : cp) if (c != WIDE_TAIL) sb.appendCodePoint(c == 0 ? ' ' : c);
            int e = sb.length();
            while (e > 0 && sb.charAt(e - 1) == ' ') e--;
            sb.setLength(e);
            return sb.toString();
        }
    }

    private static final class SavedCursor {
        int x, y, fg = DEFAULT_FG, bg = DEFAULT_BG, fl; boolean origin, autowrap = true; int g0, g1, gl;
    }

    private final Listener listener;
    private int cols, rows;
    private Line[] screen;
    private Line[] mainScreen, altScreen;
    private boolean altActive;
    private final ArrayDeque<Line> history = new ArrayDeque<>();
    private int maxHistory;
    private long historyPushed; // total lines ever pushed (for scroll anchoring)

    private int cx, cy;
    private boolean pendingWrap;
    private int curFg = DEFAULT_FG, curBg = DEFAULT_BG, curFl;
    private int top, bottom; // scroll region, inclusive
    private boolean autowrap = true, originMode, insertMode, lnm, appCursor, appKeypad,
            cursorVisible = true, bracketedPaste, reverseVideo;
    private int mouseMode; // tracked only (mouse not supported by the Roku client)
    private boolean[] tabs;
    private int g0, g1, gl; // 0 = ASCII, 1 = DEC special graphics
    private SavedCursor savedMain = new SavedCursor(), savedAlt = new SavedCursor();
    private String title = "";
    private int lastPrinted = ' ';
    private long version;

    // parser
    private static final int GROUND = 0, ESC = 1, CSI = 2, OSC = 3, STRING = 4, CHARSET = 5, ESC_HASH = 6, ESC_SP = 7;
    private int state = GROUND;
    private final int[] params = new int[32];
    private final boolean[] subParam = new boolean[32];
    private int nParams;
    private boolean paramStarted;
    private char csiPrivate; // '?', '>', '=', '<' or 0
    private char csiIntermediate;
    private final StringBuilder osc = new StringBuilder();
    private boolean stringEsc;
    private int charsetTarget;
    private int utf8Need, utf8Cp;

    public Terminal(int cols, int rows, int maxHistory, Listener listener) {
        this.cols = Math.max(2, cols);
        this.rows = Math.max(1, rows);
        this.maxHistory = Math.max(0, maxHistory);
        this.listener = listener;
        mainScreen = newScreen(this.cols, this.rows);
        altScreen = newScreen(this.cols, this.rows);
        screen = mainScreen;
        top = 0; bottom = this.rows - 1;
        resetTabs();
    }

    private static Line[] newScreen(int c, int r) {
        Line[] s = new Line[r];
        for (int i = 0; i < r; i++) s[i] = new Line(c, DEFAULT_BG);
        return s;
    }

    private void resetTabs() {
        tabs = new boolean[cols];
        for (int i = 8; i < cols; i += 8) tabs[i] = true;
    }

    // ------------------------------------------------------------------ accessors

    public int cols() { return cols; }
    public int rows() { return rows; }
    public int cursorX() { return Math.min(cx, cols - 1); }
    public int cursorY() { return cy; }
    public boolean cursorVisible() { return cursorVisible; }
    public boolean appCursor() { return appCursor; }
    public boolean appKeypad() { return appKeypad; }
    public boolean bracketedPaste() { return bracketedPaste; }
    public boolean reverseVideo() { return reverseVideo; }
    public boolean altScreen() { return altActive; }
    public String title() { return title; }
    public long version() { return version; }
    public int historySize() { return altActive ? 0 : history.size(); }
    public long historyPushed() { return historyPushed; }
    public void setMaxHistory(int n) { maxHistory = Math.max(0, n); trimHistory(); }

    /** Line at view row {@code row} when scrolled back {@code offset} lines (0 = live screen). */
    public Line viewLine(int row, int offset) {
        if (offset <= 0 || altActive) return screen[row];
        int hs = history.size();
        offset = Math.min(offset, hs);
        int idx = hs - offset + row;
        if (idx < hs) return historyGet(idx);
        return screen[idx - hs];
    }

    private ArrayList<Line> historyCache; // random access snapshot, rebuilt lazily
    private long historyCacheVersion = -1;

    private Line historyGet(int idx) {
        if (historyCache == null || historyCacheVersion != historyPushed || historyCache.size() != history.size()) {
            historyCache = new ArrayList<>(history);
            historyCacheVersion = historyPushed;
        }
        return historyCache.get(idx);
    }

    /** Plain text of the visible screen (diagnostics and tests). */
    public String screenText() {
        StringBuilder sb = new StringBuilder();
        for (Line l : screen) sb.append(l.text()).append('\n');
        return sb.toString();
    }

    // ------------------------------------------------------------------ resize

    public void resize(int newCols, int newRows) {
        newCols = Math.max(2, Math.min(newCols, 1000));
        newRows = Math.max(1, Math.min(newRows, 500));
        if (newCols == cols && newRows == rows) return;
        mainScreen = resizeScreen(mainScreen, newCols, newRows, true);
        altScreen = resizeScreen(altScreen, newCols, newRows, false);
        screen = altActive ? altScreen : mainScreen;
        cols = newCols;
        rows = newRows;
        top = 0; bottom = rows - 1;
        boolean[] old = tabs;
        resetTabs();
        for (int i = 0; i < Math.min(old.length, tabs.length); i++) tabs[i] = old[i];
        cx = Math.min(cx, cols - 1);
        cy = Math.min(Math.max(cy, 0), rows - 1);
        pendingWrap = false;
        version++;
    }

    private Line[] resizeScreen(Line[] s, int nc, int nr, boolean isMain) {
        List<Line> lines = new ArrayList<>(java.util.Arrays.asList(s));
        boolean active = (isMain && !altActive) || (!isMain && altActive);
        // Shrinking: drop blank lines below the cursor first, then push top lines to history.
        while (lines.size() > nr) {
            int last = lines.size() - 1;
            if ((!active || last > cy) && lines.get(last).text().isEmpty()) {
                lines.remove(last);
            } else {
                Line l = lines.remove(0);
                if (isMain) pushHistory(l);
                if (active) cy = Math.max(0, cy - 1);
            }
        }
        // Growing: pull lines back from history (main screen only), else add blanks.
        while (lines.size() < nr) {
            if (isMain && active && !history.isEmpty()) {
                lines.add(0, history.pollLast());
                historyPushed++;
                cy++;
            } else lines.add(new Line(nc, DEFAULT_BG));
        }
        for (Line l : lines) l.resize(nc);
        return lines.toArray(new Line[0]);
    }

    // ------------------------------------------------------------------ input

    public void process(byte[] b, int off, int len) {
        for (int i = off; i < off + len; i++) {
            int c = b[i] & 0xff;
            if (utf8Need > 0) {
                if ((c & 0xC0) == 0x80) {
                    utf8Cp = (utf8Cp << 6) | (c & 0x3f);
                    if (--utf8Need == 0) codepoint(utf8Cp);
                    continue;
                }
                utf8Need = 0;
                codepoint(0xFFFD);
            }
            if (c < 0x80) codepoint(c);
            else if ((c & 0xE0) == 0xC0) { utf8Need = 1; utf8Cp = c & 0x1f; }
            else if ((c & 0xF0) == 0xE0) { utf8Need = 2; utf8Cp = c & 0x0f; }
            else if ((c & 0xF8) == 0xF0) { utf8Need = 3; utf8Cp = c & 0x07; }
            else codepoint(0xFFFD);
        }
        version++;
    }

    public void process(String s) {
        byte[] b = s.getBytes(StandardCharsets.UTF_8);
        process(b, 0, b.length);
    }

    private void codepoint(int c) {
        switch (state) {
            case GROUND:
                if (c < 0x20 || c == 0x7f) control(c);
                else print(c);
                return;
            case ESC: escape(c); return;
            case CSI: csi(c); return;
            case OSC: oscChar(c); return;
            case STRING: stringChar(c); return;
            case CHARSET:
                if (charsetTarget == 0) g0 = (c == '0') ? 1 : 0; else g1 = (c == '0') ? 1 : 0;
                state = GROUND;
                return;
            case ESC_HASH:
                if (c == '8') decaln();
                state = GROUND;
                return;
            case ESC_SP:
                state = GROUND;
                return;
            default: state = GROUND;
        }
    }

    private void control(int c) {
        switch (c) {
            case 0x07: listener.bell(); break;
            case 0x08: cx = Math.min(cx, cols - 1); if (cx > 0) cx--; pendingWrap = false; break;
            case 0x09: tab(1); break;
            case 0x0a: case 0x0b: case 0x0c: linefeed(); if (lnm) cx = 0; break;
            case 0x0d: cx = 0; pendingWrap = false; break;
            case 0x0e: gl = 1; break;
            case 0x0f: gl = 0; break;
            case 0x1b: state = ESC; csiIntermediate = 0; break;
            case 0x18: case 0x1a: state = GROUND; break;
            default: break;
        }
    }

    // DEC special graphics -> Unicode box drawing
    private static final String DEC_GFX = "◆▒␉␌␍␊°±␤␋┘┐┌└┼⎺⎻─⎼⎽├┤┴┬│≤≥π≠£·";

    private void print(int c) {
        int set = gl == 0 ? g0 : g1;
        if (set == 1 && c >= 0x60 && c <= 0x7e) c = DEC_GFX.charAt(c - 0x60);
        int w = CharWidth.of(c);
        if (w == 0) return; // combining marks are not rendered separately
        if (pendingWrap && autowrap) {
            screen[cy].wrapped = true;
            cx = 0;
            linefeed();
        }
        pendingWrap = false;
        if (w == 2 && cx >= cols - 1) {
            if (autowrap) { screen[cy].clear(cx, cols, curBg); screen[cy].wrapped = true; cx = 0; linefeed(); }
            else return;
        }
        Line l = screen[cy];
        if (insertMode) insertCells(l, cx, w);
        // Overwriting half of a wide character clears the other half.
        if (l.cp[cx] == WIDE_TAIL && cx > 0) l.cp[cx - 1] = 0;
        if (w == 1 && cx + 1 < cols && l.cp[cx + 1] == WIDE_TAIL) l.cp[cx + 1] = 0;
        setCell(l, cx, c);
        if (w == 2) setCell(l, cx + 1, WIDE_TAIL);
        lastPrinted = c;
        if (cx + w >= cols) { cx = cols - 1; pendingWrap = true; }
        else cx += w;
    }

    private void setCell(Line l, int x, int c) {
        l.cp[x] = c; l.fg[x] = curFg; l.bg[x] = curBg; l.fl[x] = (byte) curFl;
    }

    private void insertCells(Line l, int x, int n) {
        for (int i = cols - 1; i >= x + n; i--) {
            l.cp[i] = l.cp[i - n]; l.fg[i] = l.fg[i - n]; l.bg[i] = l.bg[i - n]; l.fl[i] = l.fl[i - n];
        }
        l.clear(x, Math.min(cols, x + n), curBg);
    }

    private void linefeed() {
        pendingWrap = false;
        if (cy == bottom) scrollUp(1);
        else if (cy < rows - 1) cy++;
    }

    private void reverseIndex() {
        pendingWrap = false;
        if (cy == top) scrollDown(1);
        else if (cy > 0) cy--;
    }

    private void pushHistory(Line l) {
        if (maxHistory <= 0) return;
        history.addLast(l.trimmedCopy());
        historyPushed++;
        trimHistory();
    }

    private void trimHistory() {
        while (history.size() > maxHistory) history.pollFirst();
    }

    private void scrollUp(int n) {
        n = Math.min(n, bottom - top + 1);
        for (int k = 0; k < n; k++) {
            Line first = screen[top];
            if (!altActive && top == 0) pushHistory(first);
            System.arraycopy(screen, top + 1, screen, top, bottom - top);
            screen[bottom] = new Line(cols, curBg);
        }
    }

    private void scrollDown(int n) {
        n = Math.min(n, bottom - top + 1);
        for (int k = 0; k < n; k++) {
            System.arraycopy(screen, top, screen, top + 1, bottom - top);
            screen[top] = new Line(cols, curBg);
        }
    }

    private void tab(int n) {
        pendingWrap = false;
        for (int k = 0; k < n; k++) {
            int x = cx + 1;
            while (x < cols - 1 && !tabs[x]) x++;
            cx = Math.min(x, cols - 1);
        }
    }

    private void backTab(int n) {
        for (int k = 0; k < n; k++) {
            int x = cx - 1;
            while (x > 0 && !tabs[x]) x--;
            cx = Math.max(0, x);
        }
    }

    // ------------------------------------------------------------------ ESC

    private void escape(int c) {
        state = GROUND;
        switch (c) {
            case '[': state = CSI; nParams = 0; paramStarted = false; csiPrivate = 0; csiIntermediate = 0;
                java.util.Arrays.fill(params, 0); java.util.Arrays.fill(subParam, false); break;
            case ']': state = OSC; osc.setLength(0); stringEsc = false; break;
            case 'P': case 'X': case '^': case '_': state = STRING; stringEsc = false; break;
            case '(': state = CHARSET; charsetTarget = 0; break;
            case ')': state = CHARSET; charsetTarget = 1; break;
            case '*': case '+': case '-': case '.': case '/': state = CHARSET; charsetTarget = 2; break;
            case '#': state = ESC_HASH; break;
            case ' ': state = ESC_SP; break;
            case '7': saveCursor(); break;
            case '8': restoreCursor(); break;
            case 'D': linefeed(); break;
            case 'E': cx = 0; linefeed(); break;
            case 'M': reverseIndex(); break;
            case 'H': if (cx < cols) tabs[cx] = true; break;
            case 'c': fullReset(); break;
            case '=': appKeypad = true; break;
            case '>': appKeypad = false; break;
            case 'n': gl = 2; break; // LS2 (unsupported set) - treated as ASCII
            case '\\': break; // ST
            default: break;
        }
    }

    private void decaln() {
        for (Line l : screen) for (int x = 0; x < cols; x++) { l.cp[x] = 'E'; l.fg[x] = DEFAULT_FG; l.bg[x] = DEFAULT_BG; l.fl[x] = 0; }
        cx = 0; cy = 0;
    }

    private void fullReset() {
        mainScreen = newScreen(cols, rows);
        altScreen = newScreen(cols, rows);
        screen = mainScreen;
        altActive = false;
        history.clear();
        cx = cy = 0; pendingWrap = false;
        curFg = DEFAULT_FG; curBg = DEFAULT_BG; curFl = 0;
        top = 0; bottom = rows - 1;
        autowrap = true; originMode = insertMode = lnm = appCursor = appKeypad = bracketedPaste = reverseVideo = false;
        cursorVisible = true; mouseMode = 0;
        g0 = g1 = gl = 0;
        savedMain = new SavedCursor(); savedAlt = new SavedCursor();
        resetTabs();
    }

    private void softReset() {
        cursorVisible = true; originMode = false; autowrap = true; insertMode = false; appCursor = false; appKeypad = false;
        top = 0; bottom = rows - 1; curFg = DEFAULT_FG; curBg = DEFAULT_BG; curFl = 0; g0 = g1 = gl = 0;
        savedMain = new SavedCursor(); savedAlt = new SavedCursor();
    }

    private void saveCursor() {
        SavedCursor s = altActive ? savedAlt : savedMain;
        s.x = cx; s.y = cy; s.fg = curFg; s.bg = curBg; s.fl = curFl; s.origin = originMode; s.autowrap = autowrap;
        s.g0 = g0; s.g1 = g1; s.gl = gl;
    }

    private void restoreCursor() {
        SavedCursor s = altActive ? savedAlt : savedMain;
        cx = Math.min(s.x, cols - 1); cy = Math.min(s.y, rows - 1); curFg = s.fg; curBg = s.bg; curFl = s.fl;
        originMode = s.origin; autowrap = s.autowrap; g0 = s.g0; g1 = s.g1; gl = s.gl;
        pendingWrap = false;
    }

    // ------------------------------------------------------------------ OSC / strings

    private void oscChar(int c) {
        if (stringEsc) {
            stringEsc = false;
            if (c == '\\') { finishOsc(); state = GROUND; return; }
            finishOsc(); state = GROUND; codepoint(0x1b); codepoint(c); return;
        }
        if (c == 0x07) { finishOsc(); state = GROUND; return; }
        if (c == 0x1b) { stringEsc = true; return; }
        if (osc.length() < 1_000_000) osc.appendCodePoint(c);
    }

    private void stringChar(int c) {
        if (stringEsc) { stringEsc = false; if (c == '\\') { state = GROUND; return; } }
        if (c == 0x1b) { stringEsc = true; return; }
        if (c == 0x07) state = GROUND;
    }

    private void finishOsc() {
        String s = osc.toString();
        int semi = s.indexOf(';');
        String code = semi < 0 ? s : s.substring(0, semi);
        String arg = semi < 0 ? "" : s.substring(semi + 1);
        switch (code) {
            case "0": case "2":
                title = arg.length() > 256 ? arg.substring(0, 256) : arg;
                listener.title(title);
                break;
            case "52": {
                int s2 = arg.indexOf(';');
                String data = s2 < 0 ? arg : arg.substring(s2 + 1);
                if (!data.equals("?")) {
                    try {
                        listener.clipboard(new String(Base64.getDecoder().decode(data.trim()), StandardCharsets.UTF_8));
                    } catch (IllegalArgumentException ignored) { /* malformed base64 */ }
                }
                break;
            }
            case "10": if (arg.equals("?")) reply("\u001b]10;rgb:e5e5/e5e5/e5e5\u001b\\"); break;
            case "11": if (arg.equals("?")) reply("\u001b]11;rgb:0000/0000/0000\u001b\\"); break;
            default: break; // 1, 4, 7, 8, 104, 112 ... ignored
        }
    }

    // ------------------------------------------------------------------ CSI

    private void csi(int c) {
        if (c >= '0' && c <= '9') {
            if (nParams == 0) nParams = 1;
            int i = nParams - 1;
            if (params[i] < 100000) params[i] = params[i] * 10 + (c - '0');
            paramStarted = true;
            return;
        }
        if (c == ';' || c == ':') {
            if (nParams == 0) nParams = 1;
            if (nParams < params.length) { subParam[nParams] = (c == ':'); nParams++; }
            return;
        }
        if (c == '?' || c == '>' || c == '=' || c == '<') { csiPrivate = (char) c; return; }
        if (c >= 0x20 && c <= 0x2f) { csiIntermediate = (char) c; return; }
        if (c < 0x20) { control(c); return; } // C0 inside CSI is executed
        state = GROUND;
        try {
            dispatchCsi((char) c);
        } catch (RuntimeException e) {
            // A malformed sequence must never break the session.
        }
    }

    private int p(int i, int def) {
        if (i >= nParams) return def;
        int v = params[i];
        return v == 0 ? def : v;
    }

    private void dispatchCsi(char f) {
        if (csiPrivate == '?') { privateMode(f); return; }
        if (csiPrivate == '>') {
            if (f == 'c') reply("\u001b[>1;10;0c");
            return; // other '>' sequences (modifyOtherKeys, XTVERSION) ignored
        }
        if (csiPrivate != 0) return;
        if (csiIntermediate == '!' && f == 'p') { softReset(); return; }
        if (csiIntermediate == ' ' && f == 'q') return; // cursor style
        if (csiIntermediate != 0) return;
        int n = p(0, 1);
        switch (f) {
            case '@': insertCells(screen[cy], Math.min(cx, cols - 1), Math.min(n, cols - cx)); pendingWrap = false; break;
            case 'A': cy = Math.max(cy < top ? 0 : top, cy - n); pendingWrap = false; break;
            case 'B': case 'e': cy = Math.min(cy > bottom ? rows - 1 : bottom, cy + n); pendingWrap = false; break;
            case 'C': case 'a': cx = Math.min(cols - 1, cx + n); pendingWrap = false; break;
            case 'D': cx = Math.max(0, Math.min(cx, cols - 1) - n); pendingWrap = false; break;
            case 'E': cx = 0; cy = Math.min(bottom, cy + n); pendingWrap = false; break;
            case 'F': cx = 0; cy = Math.max(top, cy - n); pendingWrap = false; break;
            case 'G': case '`': cx = Math.min(cols - 1, n - 1); pendingWrap = false; break;
            case 'H': case 'f': cup(p(0, 1), p(1, 1)); break;
            case 'I': tab(n); break;
            case 'J': eraseDisplay(nParams == 0 ? 0 : params[0]); break;
            case 'K': eraseLine(nParams == 0 ? 0 : params[0]); break;
            case 'L': if (cy >= top && cy <= bottom) { int t = top; top = cy; scrollDown(n); top = t; cx = 0; } break;
            case 'M': if (cy >= top && cy <= bottom) { int t = top; top = cy; scrollUpNoHistory(n); top = t; cx = 0; } break;
            case 'P': deleteCells(n); break;
            case 'S': scrollUpNoHistoryRegion(n); break;
            case 'T': if (nParams <= 1) scrollDown(n); break;
            case 'X': { int x0 = Math.min(cx, cols - 1); screen[cy].clear(x0, Math.min(cols, x0 + n), curBg); pendingWrap = false; break; }
            case 'Z': backTab(n); break;
            case 'b': for (int k = 0; k < Math.min(n, 10000); k++) print(lastPrinted); break;
            case 'c': if (p(0, 0) == 0) reply("\u001b[?62;22c"); break;
            case 'd': cy = Math.min(rows - 1, (originMode ? top : 0) + n - 1); pendingWrap = false; break;
            case 'g': { int m = nParams == 0 ? 0 : params[0]; if (m == 0 && cx < cols) tabs[cx] = false; else if (m == 3) java.util.Arrays.fill(tabs, false); break; }
            case 'h': case 'l': {
                boolean on = f == 'h';
                for (int i = 0; i < Math.max(1, nParams); i++) {
                    if (params[i] == 4) insertMode = on;
                    else if (params[i] == 20) lnm = on;
                }
                break;
            }
            case 'm': sgr(); break;
            case 'n':
                if (p(0, 0) == 5) reply("\u001b[0n");
                else if (p(0, 0) == 6) reply("\u001b[" + (cy - (originMode ? top : 0) + 1) + ";" + (Math.min(cx, cols - 1) + 1) + "R");
                break;
            case 'r': {
                int t = p(0, 1) - 1, b = p(1, rows) - 1;
                if (t < b && b < rows) { top = t; bottom = b; } else { top = 0; bottom = rows - 1; }
                cup(1, 1);
                break;
            }
            case 's': saveCursor(); break;
            case 'u': restoreCursor(); break;
            case 't':
                if (p(0, 0) == 18) reply("\u001b[8;" + rows + ";" + cols + "t");
                break;
            default: break;
        }
    }

    private void scrollUpNoHistory(int n) {
        n = Math.min(n, bottom - top + 1);
        for (int k = 0; k < n; k++) {
            System.arraycopy(screen, top + 1, screen, top, bottom - top);
            screen[bottom] = new Line(cols, curBg);
        }
    }

    private void scrollUpNoHistoryRegion(int n) { scrollUp(n); }

    private void cup(int row, int col) {
        int base = originMode ? top : 0;
        cy = Math.max(0, Math.min(base + row - 1, originMode ? bottom : rows - 1));
        cx = Math.max(0, Math.min(col - 1, cols - 1));
        pendingWrap = false;
    }

    private void deleteCells(int n) {
        Line l = screen[cy];
        int x = Math.min(cx, cols - 1);
        n = Math.min(n, cols - x);
        for (int i = x; i < cols - n; i++) {
            l.cp[i] = l.cp[i + n]; l.fg[i] = l.fg[i + n]; l.bg[i] = l.bg[i + n]; l.fl[i] = l.fl[i + n];
        }
        l.clear(cols - n, cols, curBg);
        pendingWrap = false;
    }

    private void eraseDisplay(int mode) {
        switch (mode) {
            case 0:
                eraseLine(0);
                for (int y = cy + 1; y < rows; y++) screen[y].clear(0, cols, curBg);
                break;
            case 1:
                eraseLine(1);
                for (int y = 0; y < cy; y++) screen[y].clear(0, cols, curBg);
                break;
            case 2:
                for (int y = 0; y < rows; y++) { screen[y].clear(0, cols, curBg); screen[y].wrapped = false; }
                break;
            case 3:
                history.clear();
                historyPushed++;
                break;
            default: break;
        }
    }

    private void eraseLine(int mode) {
        Line l = screen[cy];
        int x = Math.min(cx, cols - 1);
        if (mode == 0) { l.clear(x, cols, curBg); l.wrapped = false; }
        else if (mode == 1) l.clear(0, x + 1, curBg);
        else if (mode == 2) { l.clear(0, cols, curBg); l.wrapped = false; }
    }

    private void privateMode(char f) {
        if (f == 'n') { if (p(0, 0) == 6) reply("\u001b[?" + (cy + 1) + ";" + (Math.min(cx, cols - 1) + 1) + "R"); return; }
        if (f == 'u') { reply("\u001b[?0u"); return; } // kitty keyboard query: not supported
        if (f != 'h' && f != 'l') return;
        boolean on = f == 'h';
        for (int i = 0; i < Math.max(1, nParams); i++) {
            switch (params[i]) {
                case 1: appCursor = on; break;
                case 5: reverseVideo = on; break;
                case 6: originMode = on; cup(1, 1); break;
                case 7: autowrap = on; break;
                case 25: cursorVisible = on; break;
                case 47: case 1047: setAlt(on, false); break;
                case 1048: if (on) saveCursor(); else restoreCursor(); break;
                case 1049: setAlt(on, true); break;
                case 2004: bracketedPaste = on; break;
                case 9: case 1000: case 1002: case 1003: mouseMode = on ? params[i] : 0; break;
                default: break; // 12 (blink), 1004 (focus), 1006 (SGR mouse), 2026 (sync) ...
            }
        }
    }

    private void setAlt(boolean on, boolean saveRestore) {
        if (on == altActive) return;
        if (on) {
            if (saveRestore) saveCursor();
            altActive = true;
            altScreen = newScreen(cols, rows);
            screen = altScreen;
            if (saveRestore) { SavedCursor m = savedMain; SavedCursor a = savedAlt; a.x = m.x; a.y = m.y; }
        } else {
            altActive = false;
            screen = mainScreen;
            if (saveRestore) restoreCursor();
        }
        top = 0; bottom = rows - 1;
        pendingWrap = false;
    }

    private void sgr() {
        if (nParams == 0) { curFg = DEFAULT_FG; curBg = DEFAULT_BG; curFl = 0; return; }
        for (int i = 0; i < nParams; i++) {
            int v = params[i];
            // collect colon sub-parameters belonging to this parameter
            int j = i + 1;
            while (j < nParams && subParam[j]) j++;
            int subCount = j - i - 1;
            switch (v) {
                case 0: curFg = DEFAULT_FG; curBg = DEFAULT_BG; curFl = 0; break;
                case 1: curFl |= BOLD; break;
                case 2: curFl |= DIM; break;
                case 3: curFl |= ITALIC; break;
                case 4: if (subCount > 0 && params[i + 1] == 0) curFl &= ~UNDERLINE; else curFl |= UNDERLINE; break;
                case 5: case 6: curFl |= BLINK; break;
                case 7: curFl |= INVERSE; break;
                case 8: curFl |= HIDDEN; break;
                case 9: curFl |= STRIKE; break;
                case 21: curFl |= UNDERLINE; break;
                case 22: curFl &= ~(BOLD | DIM); break;
                case 23: curFl &= ~ITALIC; break;
                case 24: curFl &= ~UNDERLINE; break;
                case 25: curFl &= ~BLINK; break;
                case 27: curFl &= ~INVERSE; break;
                case 28: curFl &= ~HIDDEN; break;
                case 29: curFl &= ~STRIKE; break;
                case 39: curFg = DEFAULT_FG; break;
                case 49: curBg = DEFAULT_BG; break;
                case 38: case 48: case 58: {
                    int color;
                    int consumed;
                    if (subCount > 0) {
                        int[] sub = java.util.Arrays.copyOfRange(params, i + 1, j);
                        color = extColor(sub, true);
                        consumed = subCount;
                    } else {
                        int[] rest = java.util.Arrays.copyOfRange(params, i + 1, nParams);
                        color = extColor(rest, false);
                        consumed = rest.length == 0 ? 0 : (rest[0] == 5 ? 2 : rest[0] == 2 ? 4 : 1);
                    }
                    if (color != Integer.MIN_VALUE) {
                        if (v == 38) curFg = color; else if (v == 48) curBg = color;
                    }
                    i += consumed;
                    j = i + 1;
                    break;
                }
                case 59: break;
                default:
                    if (v >= 30 && v <= 37) curFg = v - 30;
                    else if (v >= 40 && v <= 47) curBg = v - 40;
                    else if (v >= 90 && v <= 97) curFg = v - 90 + 8;
                    else if (v >= 100 && v <= 107) curBg = v - 100 + 8;
                    break;
            }
            if (subCount > 0 && v != 38 && v != 48 && v != 58) i += subCount;
        }
    }

    private static int extColor(int[] a, boolean colon) {
        if (a.length == 0) return Integer.MIN_VALUE;
        if (a[0] == 5 && a.length > 1) return Math.max(0, Math.min(255, a[1]));
        if (a[0] == 2) {
            // 38;2;r;g;b  or  38:2:r:g:b  or  38:2:<colorspace>:r:g:b
            int base = (colon && a.length >= 5) ? 2 : 1;
            if (base + 2 >= a.length) return Integer.MIN_VALUE;
            int r = clamp(a[base]), g = clamp(a[base + 1]), b = clamp(a[base + 2]);
            return TRUECOLOR | (r << 16) | (g << 8) | b;
        }
        return Integer.MIN_VALUE;
    }

    private static int clamp(int v) { return Math.max(0, Math.min(255, v)); }

    private void reply(String s) {
        listener.reply(s.getBytes(StandardCharsets.US_ASCII));
    }
}
