/*
 * Roku Terminal host server
 * Copyright (C) 2026 Roku Terminal contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.rokuterminal.server.emu;

import java.nio.charset.StandardCharsets;
import java.util.Collection;
import java.util.Locale;

/**
 * Translates logical key events from the TV (key name + modifiers) into the byte
 * sequences an xterm would send, honouring the current terminal modes
 * (application cursor keys, application keypad, bracketed paste).
 */
public final class KeyEncoder {
    private KeyEncoder() {}

    /** @return bytes to send, or null if the key name is unknown */
    public static byte[] encode(String key, Collection<String> mods, boolean appCursor) {
        boolean ctrl = has(mods, "ctrl"), alt = has(mods, "alt"), shift = has(mods, "shift");
        int m = 1 + (shift ? 1 : 0) + (alt ? 2 : 0) + (ctrl ? 4 : 0);
        String k = key;
        String lower = k.toLowerCase(Locale.ROOT);

        // single printable character
        if (!k.isEmpty() && k.codePointCount(0, k.length()) == 1 && k.codePointAt(0) >= 0x20 && k.codePointAt(0) != 0x7f) {
            int cp = k.codePointAt(0);
            if (shift && cp < 128) cp = Character.toUpperCase(cp);
            String s;
            if (ctrl) {
                int c = ctrlChar(cp);
                if (c < 0) s = new String(Character.toChars(cp));
                else s = String.valueOf((char) c);
            } else s = new String(Character.toChars(cp));
            if (alt) s = "\u001b" + s;
            return s.getBytes(StandardCharsets.UTF_8);
        }

        String seq;
        switch (lower) {
            case "enter": case "return": seq = alt ? "\u001b\r" : "\r"; break;
            case "tab": seq = shift ? "\u001b[Z" : (alt ? "\u001b\t" : "\t"); break;
            case "backspace": seq = ctrl ? "\b" : "\u007f"; if (alt) seq = "\u001b" + seq; break;
            case "escape": case "esc": seq = "\u001b"; break;
            case "space": seq = ctrl ? "\u0000" : " "; if (alt) seq = "\u001b" + seq; break;
            case "up": seq = cursor('A', m, appCursor); break;
            case "down": seq = cursor('B', m, appCursor); break;
            case "right": seq = cursor('C', m, appCursor); break;
            case "left": seq = cursor('D', m, appCursor); break;
            case "home": seq = cursor('H', m, appCursor); break;
            case "end": seq = cursor('F', m, appCursor); break;
            case "insert": seq = tilde(2, m); break;
            case "delete": seq = tilde(3, m); break;
            case "pageup": seq = tilde(5, m); break;
            case "pagedown": seq = tilde(6, m); break;
            case "f1": seq = ss3('P', m); break;
            case "f2": seq = ss3('Q', m); break;
            case "f3": seq = ss3('R', m); break;
            case "f4": seq = ss3('S', m); break;
            case "f5": seq = tilde(15, m); break;
            case "f6": seq = tilde(17, m); break;
            case "f7": seq = tilde(18, m); break;
            case "f8": seq = tilde(19, m); break;
            case "f9": seq = tilde(20, m); break;
            case "f10": seq = tilde(21, m); break;
            case "f11": seq = tilde(23, m); break;
            case "f12": seq = tilde(24, m); break;
            default: return null;
        }
        return seq.getBytes(StandardCharsets.UTF_8);
    }

    /** Text typed or pasted: newlines become CR, optional bracketed paste wrapping. */
    public static byte[] text(String s, boolean paste, boolean bracketed) {
        String t = s.replace("\r\n", "\r").replace('\n', '\r');
        if (paste && bracketed) t = "\u001b[200~" + t.replace("\u001b[201~", "") + "\u001b[201~";
        return t.getBytes(StandardCharsets.UTF_8);
    }

    static int ctrlChar(int cp) {
        if (cp >= 'a' && cp <= 'z') return cp - 'a' + 1;
        if (cp >= 'A' && cp <= 'Z') return cp - 'A' + 1;
        switch (cp) {
            case '@': case ' ': case '2': return 0;
            case '[': case '3': return 27;
            case '\\': case '4': return 28;
            case ']': case '5': return 29;
            case '^': case '6': case '~': return 30;
            case '_': case '7': case '/': case '-': return 31;
            case '?': case '8': return 127;
            default: return -1;
        }
    }

    private static boolean has(Collection<String> mods, String m) {
        if (mods == null) return false;
        for (String s : mods) if (s.equalsIgnoreCase(m)) return true;
        return false;
    }

    private static String cursor(char c, int m, boolean app) {
        if (m > 1) return "\u001b[1;" + m + c;
        return (app ? "\u001bO" : "\u001b[") + c;
    }

    private static String ss3(char c, int m) {
        return m > 1 ? "\u001b[1;" + m + c : "\u001bO" + c;
    }

    private static String tilde(int n, int m) {
        return m > 1 ? "\u001b[" + n + ";" + m + "~" : "\u001b[" + n + "~";
    }
}
