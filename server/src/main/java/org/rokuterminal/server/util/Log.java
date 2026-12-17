/*
 * Roku Terminal host server
 * Copyright (C) 2026 Roku Terminal contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.rokuterminal.server.util;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.logging.ConsoleHandler;
import java.util.logging.FileHandler;
import java.util.logging.Formatter;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

/** Logging Manager: java.util.logging with a compact single-line format. */
public final class Log {
    private Log() {}

    public static final Logger ROOT = Logger.getLogger("rokuterminal");

    public static Logger get(String name) { return Logger.getLogger("rokuterminal." + name); }

    private static final class LineFormat extends Formatter {
        private final SimpleDateFormat df = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS");
        @Override public synchronized String format(LogRecord r) {
            StringBuilder sb = new StringBuilder(128);
            sb.append(df.format(new Date(r.getMillis()))).append(' ')
              .append(String.format("%-7s", r.getLevel().getName())).append(' ')
              .append(r.getLoggerName().replace("rokuterminal.", "")).append(": ")
              .append(formatMessage(r)).append(System.lineSeparator());
            if (r.getThrown() != null) {
                java.io.StringWriter sw = new java.io.StringWriter();
                r.getThrown().printStackTrace(new java.io.PrintWriter(sw));
                sb.append(sw);
            }
            return sb.toString();
        }
    }

    public static void init(Level level, Path logDir, boolean toFile, int maxKb, int count) {
        ROOT.setUseParentHandlers(false);
        for (Handler h : ROOT.getHandlers()) ROOT.removeHandler(h);
        ROOT.setLevel(level);
        ConsoleHandler ch = new ConsoleHandler();
        ch.setLevel(level);
        ch.setFormatter(new LineFormat());
        ROOT.addHandler(ch);
        if (toFile && logDir != null) {
            try {
                Files.createDirectories(logDir);
                FileHandler fh = new FileHandler(logDir.resolve("server.%g.log").toString(),
                        Math.max(64, maxKb) * 1024, Math.max(1, count), true);
                fh.setLevel(level);
                fh.setFormatter(new LineFormat());
                ROOT.addHandler(fh);
            } catch (IOException e) {
                ROOT.warning("Cannot open log file in " + logDir + ": " + e.getMessage() + " (logging to console only)");
            }
        }
    }

    public static Level parseLevel(String s) {
        try { return Level.parse(s.trim().toUpperCase(java.util.Locale.ROOT)); }
        catch (IllegalArgumentException e) { return Level.INFO; }
    }
}
