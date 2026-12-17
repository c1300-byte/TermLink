/*
 * Roku Terminal host server
 * Copyright (C) 2026 Roku Terminal contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.rokuterminal.server;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Reads the desktop clipboard for "clip --system". Runs in the CLI process, which
 * lives in the user's desktop session even when the server runs as a service.
 * Tries the platform tools first (wl-paste, xclip, xsel, PowerShell), then AWT.
 */
final class SystemClipboard {
    private SystemClipboard() {}

    static String read() throws IOException {
        boolean win = System.getProperty("os.name", "").toLowerCase().contains("win");
        List<List<String>> tools = win
                ? List.of(List.of("powershell.exe", "-NoProfile", "-Command", "Get-Clipboard -Raw"))
                : List.of(List.of("wl-paste", "--no-newline"), List.of("xclip", "-selection", "clipboard", "-o"),
                          List.of("xsel", "--clipboard", "--output"));
        for (List<String> cmd : tools) {
            try {
                Process p = new ProcessBuilder(cmd).redirectErrorStream(false).start();
                byte[] out = p.getInputStream().readAllBytes();
                if (p.waitFor(5, TimeUnit.SECONDS) && p.exitValue() == 0) {
                    String s = new String(out, StandardCharsets.UTF_8);
                    if (win && s.endsWith("\r\n")) s = s.substring(0, s.length() - 2);
                    return s;
                }
            } catch (IOException e) {
                // tool not installed; try the next one
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        try {
            Class<?> tk = Class.forName("java.awt.Toolkit");
            Object toolkit = tk.getMethod("getDefaultToolkit").invoke(null);
            Object cb = tk.getMethod("getSystemClipboard").invoke(toolkit);
            Class<?> flavorCls = Class.forName("java.awt.datatransfer.DataFlavor");
            Object flavor = flavorCls.getField("stringFlavor").get(null);
            Object data = cb.getClass().getMethod("getData", flavorCls).invoke(cb, flavor);
            return String.valueOf(data);
        } catch (ReflectiveOperationException | LinkageError | RuntimeException e) {
            throw new IOException("Cannot read the system clipboard here (no wl-paste/xclip/xsel and no desktop session). "
                    + "Pipe text instead, e.g.: echo hello | roku-terminal-server clip -");
        }
    }
}
