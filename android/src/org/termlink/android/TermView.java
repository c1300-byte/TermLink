/*
 * TermLink for Android - terminal pane: draws the server's screen frames and turns touch,
 * on-screen keyboard and hardware keyboard (USB / Bluetooth) input into protocol messages.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.termlink.android;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.text.InputType;
import android.view.GestureDetector;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.inputmethod.BaseInputConnection;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.view.inputmethod.InputMethodManager;

import org.termlink.android.core.Session;

import java.util.ArrayList;
import java.util.List;

final class TermView extends View {
    private final Session session;
    final int pane;
    private Theme theme = Theme.ALL[0];
    private boolean boldBright = true;
    private float baseSize = 14;
    private String termSize = "auto";
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
    private final Paint fill = new Paint();
    private final Typeface regular = Typeface.MONOSPACE, bold = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD);
    private float cw = 10, ch = 20, ascent = 16;
    private float scrollAcc;
    private final GestureDetector gestures;
    private Session.Buffer watched;
    private final Runnable redraw = new Runnable() { public void run() { invalidate(); } };

    TermView(Context c, Session s, int pane) {
        super(c);
        session = s;
        this.pane = pane;
        setFocusable(true);
        setFocusableInTouchMode(true);
        gestures = new GestureDetector(c, new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onDown(MotionEvent e) { scrollAcc = 0; return true; }
            @Override public boolean onSingleTapUp(MotionEvent e) {
                session.setActivePane(TermView.this.pane);
                showKeyboard();
                return true;
            }
            @Override public boolean onScroll(MotionEvent a, MotionEvent b, float dx, float dy) {
                session.setActivePane(TermView.this.pane);
                scrollAcc += -dy / ch;          // finger down = older lines (positive "by")
                int lines = (int) scrollAcc;
                if (lines != 0) { scrollAcc -= lines; session.scroll(lines); }
                return true;
            }
        });
    }

    void configure(Theme t, float fontSp, String size, boolean bb) {
        boolean relayout = baseSize != fontSp || !termSize.equals(size);
        theme = t; baseSize = fontSp; termSize = size; boldBright = bb;
        if (relayout) measureFont(getWidth(), getHeight());
        invalidate();
    }

    private float sp(float v) { return v * getResources().getDisplayMetrics().scaledDensity; }

    private void measureFont(int w, int h) {
        float size = sp(baseSize);
        int[] fixed = fixedSize();
        if (fixed != null && w > 0 && h > 0) {
            paint.setTextSize(100);
            paint.setTypeface(regular);
            float wRatio = paint.measureText("M") / 100f;
            Paint.FontMetrics fm = paint.getFontMetrics();
            float hRatio = (fm.descent - fm.ascent) / 100f;
            size = Math.min(w / (fixed[0] * wRatio), h / (fixed[1] * hRatio));
        }
        paint.setTextSize(size);
        paint.setTypeface(regular);
        cw = paint.measureText("M");
        Paint.FontMetrics fm = paint.getFontMetrics();
        ch = (float) Math.ceil(fm.descent - fm.ascent);
        ascent = -fm.ascent;
        if (w > 0 && h > 0) {
            int cols = fixed != null ? fixed[0] : Math.max(20, (int) (w / cw));
            int rows = fixed != null ? fixed[1] : Math.max(5, (int) (h / ch));
            session.paneResized(pane, cols, rows);
        }
    }

    private int[] fixedSize() {
        if ("auto".equals(termSize)) return null;
        String[] p = termSize.split("x");
        try { return new int[]{Integer.parseInt(p[0]), Integer.parseInt(p[1])}; } catch (Exception e) { return null; }
    }

    @Override protected void onSizeChanged(int w, int h, int ow, int oh) { measureFont(w, h); }

    /** Re-hook to whichever tab this pane now shows. */
    void bind() {
        Session.Tab t = session.tabInPane(pane);
        Session.Buffer b = t == null ? null : t.buffer;
        if (watched != b) {
            if (watched != null && watched.onChange == redraw) watched.onChange = null;
            watched = b;
            if (b != null) b.onChange = redraw;
            if (getWidth() > 0) measureFont(getWidth(), getHeight());
        }
        invalidate();
    }

    @Override protected void onDraw(Canvas c) {
        c.drawColor(theme.bg);
        Session.Tab tab = session.tabInPane(pane);
        if (tab == null) {
            paint.setColor(theme.dim);
            paint.setTypeface(regular);
            c.drawText(session.isConnected() ? "No terminal here. Use + to open one." : "", cw, ch, paint);
            return;
        }
        Session.Buffer b = tab.buffer;
        Session.Run[][] lines = b.lines;
        for (int y = 0; y < lines.length; y++) {
            Session.Run[] runs = lines[y];
            if (runs == null) continue;
            float top = y * ch;
            for (Session.Run r : runs) {
                int cells = r.text.codePointCount(0, r.text.length());
                float x = r.col * cw;
                if (r.bg != -2) {
                    fill.setColor(theme.color(r.bg, false, false));
                    c.drawRect(x, top, x + cells * cw, top + ch, fill);
                }
                boolean isBold = (r.flags & 1) != 0;
                int fg = theme.color(r.fg, isBold, boldBright);
                if ((r.flags & 2) != 0) fg = (fg & 0x00ffffff) | 0x99000000;
                paint.setColor(fg);
                paint.setTypeface(isBold ? bold : regular);
                paint.setTextSkewX((r.flags & 4) != 0 ? -0.2f : 0f);
                paint.setUnderlineText((r.flags & 8) != 0);
                paint.setStrikeThruText((r.flags & 128) != 0);
                boolean simple = true;   // plain Latin text: one call; anything else cell by cell to stay on the grid
                for (int k = 0; k < r.text.length() && simple; k++) simple = r.text.charAt(k) < 0x0300;
                if (simple) {
                    if (!r.text.trim().isEmpty() || (r.flags & (8 | 128)) != 0) c.drawText(r.text, x, top + ascent, paint);
                    continue;
                }
                int i = 0, col = 0;
                while (i < r.text.length()) {
                    int cp = r.text.codePointAt(i);
                    int n = Character.charCount(cp);
                    if (cp != ' ' || (r.flags & (8 | 128)) != 0) c.drawText(r.text, i, i + n, x + col * cw, top + ascent, paint);
                    i += n;
                    col++;
                }
            }
        }
        paint.setUnderlineText(false);
        paint.setStrikeThruText(false);
        paint.setTextSkewX(0);
        if (b.cursorVisible && b.scrollOffset == 0 && tab.exitReason == null) {
            fill.setColor(theme.cursor);
            float x = b.cursorX * cw, top = b.cursorY * ch;
            boolean focused = hasFocus() && session.activePane == pane;
            if (focused) {
                fill.setAlpha(150);
                c.drawRect(x, top, x + cw, top + ch, fill);
            } else {
                fill.setStyle(Paint.Style.STROKE);
                fill.setStrokeWidth(2);
                c.drawRect(x + 1, top + 1, x + cw - 1, top + ch - 1, fill);
                fill.setStyle(Paint.Style.FILL);
            }
            fill.setAlpha(255);
        }
        if (b.scrollOffset > 0) banner(c, "History: " + b.scrollOffset + " of " + b.scrollTotal + " lines back (type or Live to return)");
        if (tab.exitReason != null) banner(c, "[" + tab.exitReason + "]  Close this tab from the menu.");
        if (session.split && session.activePane == pane) {
            fill.setColor(theme.ui);
            fill.setStyle(Paint.Style.STROKE);
            fill.setStrokeWidth(3);
            c.drawRect(1, 1, getWidth() - 1, getHeight() - 1, fill);
            fill.setStyle(Paint.Style.FILL);
        }
    }

    private void banner(Canvas c, String text) {
        paint.setTypeface(regular);
        float top = getHeight() - ch - 4;
        fill.setColor(theme.panel);
        c.drawRect(0, top, getWidth(), getHeight(), fill);
        paint.setColor(theme.ui);
        c.drawText(text, 4, top + ascent + 2, paint);
    }

    // ------------------------------------------------------------------ touch

    @Override public boolean onTouchEvent(MotionEvent e) {
        requestFocus();
        return gestures.onTouchEvent(e) || super.onTouchEvent(e);
    }

    void showKeyboard() {
        requestFocus();
        InputMethodManager imm = (InputMethodManager) getContext().getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) imm.showSoftInput(this, InputMethodManager.SHOW_IMPLICIT);
    }

    void hideKeyboard() {
        InputMethodManager imm = (InputMethodManager) getContext().getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) imm.hideSoftInputFromWindow(getWindowToken(), 0);
    }

    // ------------------------------------------------------------------ on-screen keyboard

    @Override public boolean onCheckIsTextEditor() { return true; }

    @Override public InputConnection onCreateInputConnection(EditorInfo out) {
        out.inputType = InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS;
        out.imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI | EditorInfo.IME_FLAG_NO_FULLSCREEN | EditorInfo.IME_ACTION_NONE;
        return new BaseInputConnection(this, false) {
            private String composing = "";

            private void typed(CharSequence cs) {
                String s = cs.toString();
                StringBuilder chunk = new StringBuilder();
                for (int i = 0; i < s.length(); i++) {
                    char ch = s.charAt(i);
                    if (ch == '\n') { flush(chunk); key("Enter"); }
                    else chunk.append(ch);
                }
                flush(chunk);
            }

            private void flush(StringBuilder sb) { if (sb.length() > 0) { session.sendText(sb.toString(), false); sb.setLength(0); } }

            /** Keyboards that still compose words: send the difference as it changes. */
            private void updateComposing(String now) {
                int common = 0;
                while (common < composing.length() && common < now.length() && composing.charAt(common) == now.charAt(common)) common++;
                for (int i = composing.length(); i > common; i--) key("Backspace");
                if (now.length() > common) typed(now.substring(common));
                composing = now;
            }

            @Override public boolean commitText(CharSequence text, int pos) {
                if (!composing.isEmpty()) { updateComposing(text.toString()); composing = ""; }
                else typed(text);
                return true;
            }

            @Override public boolean setComposingText(CharSequence text, int pos) { updateComposing(text.toString()); return true; }

            @Override public boolean finishComposingText() { composing = ""; return true; }

            @Override public boolean deleteSurroundingText(int before, int after) {
                if (!composing.isEmpty()) {
                    String now = composing.substring(0, Math.max(0, composing.length() - before));
                    updateComposing(now);
                    return true;
                }
                for (int i = 0; i < before; i++) key("Backspace");
                for (int i = 0; i < after; i++) key("Delete");
                return true;
            }

            @Override public boolean sendKeyEvent(KeyEvent e) {
                if (e.getAction() == KeyEvent.ACTION_DOWN) onKeyDown(e.getKeyCode(), e);
                return true;
            }
        };
    }

    private void key(String name) { session.sendKey(name, null); }

    // ------------------------------------------------------------------ hardware keyboards (USB / Bluetooth) and IME key events

    private static String special(int code) {
        switch (code) {
            case KeyEvent.KEYCODE_DPAD_UP: return "Up";
            case KeyEvent.KEYCODE_DPAD_DOWN: return "Down";
            case KeyEvent.KEYCODE_DPAD_LEFT: return "Left";
            case KeyEvent.KEYCODE_DPAD_RIGHT: return "Right";
            case KeyEvent.KEYCODE_MOVE_HOME: return "Home";
            case KeyEvent.KEYCODE_MOVE_END: return "End";
            case KeyEvent.KEYCODE_PAGE_UP: return "PageUp";
            case KeyEvent.KEYCODE_PAGE_DOWN: return "PageDown";
            case KeyEvent.KEYCODE_ESCAPE: return "Escape";
            case KeyEvent.KEYCODE_TAB: return "Tab";
            case KeyEvent.KEYCODE_ENTER: case KeyEvent.KEYCODE_NUMPAD_ENTER: case KeyEvent.KEYCODE_DPAD_CENTER: return "Enter";
            case KeyEvent.KEYCODE_DEL: return "Backspace";
            case KeyEvent.KEYCODE_FORWARD_DEL: return "Delete";
            case KeyEvent.KEYCODE_INSERT: return "Insert";
            default:
                if (code >= KeyEvent.KEYCODE_F1 && code <= KeyEvent.KEYCODE_F12) return "F" + (code - KeyEvent.KEYCODE_F1 + 1);
                return null;
        }
    }

    @Override public boolean onKeyDown(int code, KeyEvent e) {
        if (code == KeyEvent.KEYCODE_BACK) return super.onKeyDown(code, e);   // the activity asks before disconnecting
        if (KeyEvent.isModifierKey(code)) return true;
        List<String> mods = new ArrayList<>();
        if (e.isCtrlPressed()) mods.add("ctrl");
        if (e.isAltPressed()) mods.add("alt");
        String sp = special(code);
        if (sp != null) {
            if (e.isShiftPressed()) mods.add("shift");
            session.sendKey(sp, mods);
            return true;
        }
        if (code == KeyEvent.KEYCODE_SPACE && mods.isEmpty()) { session.sendText(" ", false); return true; }
        int meta = e.getMetaState() & ~(KeyEvent.META_CTRL_MASK | KeyEvent.META_ALT_MASK);
        int uc = e.getUnicodeChar(meta);
        if (uc == 0 || (uc & KeyCharacterMapCombining) != 0) return super.onKeyDown(code, e);
        String ch = new String(Character.toChars(uc));
        if (!mods.isEmpty()) {
            if (code == KeyEvent.KEYCODE_SPACE) ch = "Space";
            else if (ch.length() == 1 && Character.isLetter(ch.charAt(0))) ch = ch.toLowerCase(java.util.Locale.ROOT);
            session.sendKey(ch, mods);
        } else {
            session.sendText(ch, false);
        }
        return true;
    }

    private static final int KeyCharacterMapCombining = 0x80000000;

    @Override public boolean onKeyMultiple(int code, int count, KeyEvent e) {
        if (code == KeyEvent.KEYCODE_UNKNOWN && e.getCharacters() != null) { session.sendText(e.getCharacters(), false); return true; }
        for (int i = 0; i < count; i++) onKeyDown(code, e);
        return true;
    }
}
