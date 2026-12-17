/*
 * Roku Terminal host server
 * Copyright (C) 2026 Roku Terminal contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.rokuterminal.server.session;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.rokuterminal.server.emu.KeyEncoder;
import org.rokuterminal.server.emu.Terminal;
import org.rokuterminal.server.pty.PtyProcess;
import org.rokuterminal.server.shell.ShellManager;
import org.rokuterminal.server.util.Log;

/**
 * One terminal: an independent shell process in its own PTY plus the emulator
 * holding its screen. Sessions share nothing, so one crashing shell cannot affect
 * another; a failure inside a session is contained by its own reader thread.
 */
public final class TerminalSession {
    private static final Logger LOG = Log.get("session");

    /** Events delivered to the owner (the connected client). */
    public interface Owner {
        void sessionChanged(TerminalSession s);
        void sessionExited(TerminalSession s, int code, String reason);
        void sessionTitle(TerminalSession s, String title);
        void sessionBell(TerminalSession s);
        void sessionClipboard(TerminalSession s, String text);
    }

    public final int id;
    public final ShellManager.Shell shell;
    private final Terminal term;
    private final PtyProcess pty;
    private final Owner owner;
    private final java.util.concurrent.CopyOnWriteArrayList<Owner> observers = new java.util.concurrent.CopyOnWriteArrayList<>();
    private volatile boolean exited;
    private volatile boolean closing;
    private volatile int exitCode = Integer.MIN_VALUE;
    private final long started = System.currentTimeMillis();

    private TerminalSession(int id, ShellManager.Shell shell, Terminal term, PtyProcess pty, Owner owner) {
        this.id = id; this.shell = shell; this.term = term; this.pty = pty; this.owner = owner;
        observers.add(owner);
    }

    public static TerminalSession start(int id, ShellManager.Shell shell, Path helper, Map<String, String> env,
                                        String cwd, int cols, int rows, int scrollback, Owner owner) throws IOException {
        final PtyProcess[] holder = new PtyProcess[1];
        final TerminalSession[] self = new TerminalSession[1];
        Terminal term = new Terminal(cols, rows, scrollback, new Terminal.Listener() {
            @Override public void reply(byte[] bytes) {
                try { if (holder[0] != null) holder[0].write(bytes); } catch (IOException ignored) { }
            }
            @Override public void title(String t) { if (self[0] != null) for (Owner o : self[0].observers) o.sessionTitle(self[0], t); }
            @Override public void bell() { if (self[0] != null) for (Owner o : self[0].observers) o.sessionBell(self[0]); }
            @Override public void clipboard(String text) { if (self[0] != null) self[0].owner.sessionClipboard(self[0], text); }
        });
        List<String> cmd = shell.command();
        PtyProcess pty = PtyProcess.start(helper, cmd, env, cwd, cols, rows);
        holder[0] = pty;
        TerminalSession s = new TerminalSession(id, shell, term, pty, owner);
        self[0] = s;
        Thread t = new Thread(s::readLoop, "pty-reader-" + id);
        t.setDaemon(true);
        t.start();
        LOG.info("Session " + id + " started: " + shell.name + " (" + shell.path + "), pid " + pty.pid() + ", " + cols + "x" + rows);
        return s;
    }

    private void readLoop() {
        byte[] buf = new byte[16384];
        InputStream in = pty.output();
        try {
            int n;
            while ((n = in.read(buf)) > 0) {
                synchronized (term) {
                    term.process(buf, 0, n);
                }
                for (Owner o : observers) o.sessionChanged(this);
            }
        } catch (IOException e) {
            if (!closing) LOG.log(Level.FINE, "Session " + id + " output stream ended", e);
        } catch (RuntimeException e) {
            LOG.log(Level.SEVERE, "Session " + id + " emulator failure (session contained)", e);
        }
        int code = Integer.MIN_VALUE;
        try { code = pty.waitFor(5000); } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
        exitCode = code;
        exited = true;
        String reason;
        if (closing) reason = "closed";
        else if (code == Integer.MIN_VALUE) reason = "the terminal stopped responding";
        else if (code == 127 && System.currentTimeMillis() - started < 3000) reason = "the shell could not be started";
        else if (code > 128 && code < 160) reason = "terminated by signal " + (code - 128);
        else reason = "exited with code " + code;
        LOG.info("Session " + id + " ended: " + reason);
        for (Owner o : observers) o.sessionExited(this, code, reason);
    }

    public Terminal terminal() { return term; }
    public Owner owner() { return owner; }
    public void addObserver(Owner o) { observers.addIfAbsent(o); }
    public void removeObserver(Owner o) { if (o != owner) observers.remove(o); }
    public boolean exited() { return exited; }
    public int exitCode() { return exitCode; }

    public void input(byte[] b) throws IOException {
        if (!exited && !closing) pty.write(b);
    }

    public boolean key(String key, Collection<String> mods) throws IOException {
        byte[] b;
        synchronized (term) { b = KeyEncoder.encode(key, mods, term.appCursor()); }
        if (b == null) return false;
        input(b);
        return true;
    }

    public void text(String s, boolean paste) throws IOException {
        byte[] b;
        synchronized (term) { b = KeyEncoder.text(s, paste, term.bracketedPaste()); }
        input(b);
    }

    public void resize(int cols, int rows) throws IOException {
        synchronized (term) { term.resize(cols, rows); }
        if (!exited) pty.resize(cols, rows);
        for (Owner o : observers) o.sessionChanged(this);
    }

    /**
     * Graceful shutdown policy (docs/ARCHITECTURE.md, "Terminal shutdown"):
     * hang-up (SIGHUP / CTRL_CLOSE_EVENT), wait hupMs; SIGTERM, wait termMs; force kill.
     * Blocks the calling thread; returns the exit code or MIN_VALUE.
     */
    public int closeGracefully(long hupMs, long termMs) {
        closing = true;
        try {
            if (!pty.isAlive()) return exitCode;
            try { pty.signal(PtyProcess.SIGHUP); } catch (IOException e) { pty.closeControl(); }
            int c = pty.waitFor(hupMs);
            if (c != Integer.MIN_VALUE) return c;
            LOG.info("Session " + id + " did not exit after hang-up; sending SIGTERM");
            try { pty.signal(PtyProcess.SIGTERM); } catch (IOException ignored) { }
            c = pty.waitFor(termMs);
            if (c != Integer.MIN_VALUE) return c;
            LOG.warning("Session " + id + " ignored SIGTERM; forcing termination");
            try { pty.signal(PtyProcess.SIGKILL); } catch (IOException ignored) { }
            c = pty.waitFor(1000);
            if (c == Integer.MIN_VALUE) { pty.destroyForcibly(); c = pty.waitFor(2000); }
            return c;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            pty.destroyForcibly();
            return Integer.MIN_VALUE;
        }
    }

    public boolean isClosing() { return closing; }
}
