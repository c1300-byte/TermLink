/*
 * Roku Terminal host server
 * Copyright (C) 2026 Roku Terminal contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.rokuterminal.server.session;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.rokuterminal.server.ServerCore;
import org.rokuterminal.server.Version;
import org.rokuterminal.server.auth.AuthManager;
import org.rokuterminal.server.config.ServerConfig;
import org.rokuterminal.server.emu.RowEncoder;
import org.rokuterminal.server.emu.Terminal;
import org.rokuterminal.server.net.Connection;
import org.rokuterminal.server.shell.ShellManager;
import org.rokuterminal.server.util.Json;
import org.rokuterminal.server.util.Log;

/**
 * Connection Manager for one TV: protocol state machine, authentication,
 * terminal tabs, screen-update streaming and disconnection handling.
 */
public final class ClientSession implements Connection.Handler, TerminalSession.Owner {
    private static final Logger LOG = Log.get("client");
    private static final long KEEPALIVE_MS = 15_000, DEAD_MS = 50_000;

    private enum State { NEW, AWAIT_AUTH, READY, CLOSING, CLOSED }

    private final ServerCore core;
    private final Connection conn;
    private final String addr;
    private volatile State state = State.NEW;
    private String nonce;
    private boolean local;
    private String deviceId = "", deviceName = "Roku", deviceModel = "";
    private ServerConfig.Permission perm = ServerConfig.Permission.NONE;

    /** Per-terminal view state for this TV. */
    private static final class View {
        final TerminalSession s;
        final boolean owned;
        String[] rows = new String[0];
        int cols = -1, nrows = -1, offset;
        long anchor, version = -1;
        String cursor = "";
        boolean force = true;
        View(TerminalSession s, boolean owned) { this.s = s; this.owned = owned; }
    }

    private final Map<Integer, View> views = new ConcurrentHashMap<>();
    private volatile Set<Integer> visible = new LinkedHashSet<>();
    private final Object pumpLock = new Object();
    private volatile boolean dirty;
    private volatile long lastRecv = System.currentTimeMillis(), lastSend = System.currentTimeMillis();
    private long lastBell;

    public ClientSession(ServerCore core, Connection conn) {
        this.core = core;
        this.conn = conn;
        this.addr = conn.remoteAddress().getHostAddress();
        conn.setHandler(this);
        Thread t = new Thread(this::pump, "frames-" + addr);
        t.setDaemon(true);
        t.start();
    }

    public String deviceId() { return deviceId; }
    public String deviceName() { return deviceName; }
    public String address() { return addr; }
    public boolean isLocal() { return local; }
    public String transport() { return conn.transport(); }
    public boolean ready() { return state == State.READY; }
    public int sessionCount() { int n = 0; for (View v : views.values()) if (v.owned) n++; return n; }

    private void send(Map<String, Object> m) { sendRaw(Json.write(m)); }

    private void sendRaw(String json) {
        if (state == State.CLOSED) return;
        lastSend = System.currentTimeMillis();
        conn.send(json);
    }

    private void error(String code, String msg, Object sid) {
        Map<String, Object> m = Json.map("t", "err", "code", code, "msg", msg);
        if (sid != null) m.put("s", sid);
        send(m);
    }

    public void note(String level, String msg) { send(Json.map("t", "note", "level", level, "msg", msg)); }

    public void clipboard(String text) { if (state == State.READY) send(Json.map("t", "clip", "text", text)); }

    // ------------------------------------------------------------------ incoming

    @Override public void onMessage(String json) {
        lastRecv = System.currentTimeMillis();
        Map<String, Object> m;
        try { m = Json.parseObject(json); }
        catch (IllegalArgumentException e) { error("bad_message", "Malformed message: " + e.getMessage(), null); return; }
        String t = Json.str(m, "t", "");
        try {
            switch (t) {
                case "ping": send(Json.map("t", "pong", "n", m.get("n"))); return;
                case "info": send(core.info()); return;
                case "ca": send(core.caInfo(Json.str(m, "nonce", ""))); return;
                case "hello": hello(m); return;
                case "auth": auth(m); return;
                case "bye": bye(); return;
                default: break;
            }
            if (state != State.READY) {
                if (state != State.CLOSING) error("not_authenticated", "Authenticate first", null);
                return;
            }
            switch (t) {
                case "open": open(m); break;
                case "in": input(m); break;
                case "key": key(m); break;
                case "resize": resize(m); break;
                case "view": view(m); break;
                case "scroll": scroll(m); break;
                case "close": closeTab(m); break;
                case "shells": send(Json.map("t", "shells", "list", shellList(), "default", core.defaultShellId())); break;
                case "prefs":
                    if (m.containsKey("defaultShell")) core.rememberShell(Json.str(m, "defaultShell", ""));
                    break;
                case "sessions": send(Json.map("t", "sessions", "list", core.sessionList())); break;
                case "watch": watch(m); break;
                default: error("unknown_message", "Unknown message type '" + t + "'", null);
            }
        } catch (IOException e) {
            error("io", "Terminal I/O failed: " + e.getMessage(), m.get("s"));
        } catch (RuntimeException e) {
            LOG.log(Level.WARNING, "Error handling '" + t + "' from " + addr, e);
            error("internal", "Server error: " + e, m.get("s"));
        }
    }

    private void hello(Map<String, Object> m) {
        if (state != State.NEW) { error("protocol", "hello already received", null); return; }
        List<Object> proto = Json.arr(m, "proto");
        long major = proto.isEmpty() ? 0 : ((Number) proto.get(0)).longValue();
        long minor = proto.size() > 1 ? ((Number) proto.get(1)).longValue() : 0;
        Map<String, Object> dev = Json.obj(m, "device");
        deviceId = Json.str(dev, "id", "").replaceAll("[^A-Za-z0-9-]", "");
        deviceName = Json.str(dev, "name", "Roku");
        deviceModel = Json.str(dev, "model", "");
        String app = Json.str(m, "app", "?");
        if (deviceId.isEmpty()) { refuse("bad_device", "The TV did not identify itself."); return; }

        String compat = "ok", warn = null;
        if (major != Version.PROTOCOL_MAJOR) {
            compat = "warn";
            warn = "Version mismatch: the TV app (" + app + ", protocol " + major + "." + minor + ") and this server ("
                    + Version.APP + ", protocol " + Version.PROTOCOL_MAJOR + "." + Version.PROTOCOL_MINOR
                    + ") use different protocol versions. Connecting anyway; some features may not work. Update both to the same release.";
        } else if (minor != Version.PROTOCOL_MINOR) {
            compat = "minor";
            warn = "The TV app (" + app + ") and server (" + Version.APP + ") are different releases; they are compatible.";
        }

        local = core.isLocal(conn.remoteAddress());
        ServerConfig cfg = core.config();
        if (local && !cfg.localAllowed() && !cfg.remoteAllowed()) { refuse("method_not_allowed", "This server accepts no connections."); return; }
        if (local && !cfg.localAllowed()) local = false; // treat as remote (requires pairing)
        if (!local && !cfg.remoteAllowed()) { refuse("remote_disabled", "This server does not accept remote connections (network.allowed_connection_methods)."); return; }
        if (!conn.encrypted() && cfg.encryption() == ServerConfig.Encryption.REQUIRED) {
            refuse("encryption_required", "This server requires an encrypted connection. Choose 'Encrypted' in the connection settings, or set security.encryption=preferred on the computer.");
            return;
        }
        AuthManager.Device d = core.auth().device(deviceId);
        if (d != null && d.blocked) { refuse("revoked", "Access for this TV was revoked on the computer."); return; }
        long blocked = core.auth().blockedFor(addr);
        if (blocked > 0) { refuse("blocked", "Too many failed attempts. Try again in " + (blocked / 60000 + 1) + " minute(s)."); return; }

        perm = cfg.permission(local ? "access.local_permission" : "access.remote_permission");
        if (d != null && !d.permission.isEmpty()) {
            try { perm = ServerConfig.Permission.valueOf(d.permission.toUpperCase()); } catch (IllegalArgumentException ignored) { }
        }
        if (perm == ServerConfig.Permission.NONE) { refuse("no_access", "This TV has no access to this computer (permission: none)."); return; }

        nonce = core.auth().nonce();
        boolean needAuth = !local || cfg.bool("security.local_requires_pairing", false);
        Map<String, Object> w = Json.map("t", "welcome", "proto", new int[]{Version.PROTOCOL_MAJOR, Version.PROTOCOL_MINOR},
                "server", core.info(), "compat", compat, "nonce", nonce, "local", local, "encrypted", conn.encrypted(),
                "auth", needAuth ? (d != null && d.paired() ? "token" : "pair") : "none",
                "paired", d != null && d.paired());
        if (warn != null) w.put("warn", warn);
        if (!conn.encrypted()) w.put("encWarn", "This connection is NOT encrypted. Anyone on the network path can read what you type and see.");
        send(w);
        LOG.info("Hello from " + deviceName + " (" + deviceModel + ", app " + app + ") at " + addr + " via " + conn.transport()
                + (local ? " [local]" : " [remote]"));
        if (!needAuth) {
            core.auth().touch(deviceId, deviceName, deviceModel, addr);
            ready(null);
        } else state = State.AWAIT_AUTH;
    }

    private void auth(Map<String, Object> m) {
        if (state != State.AWAIT_AUTH) { error("protocol", "Not expecting authentication", null); return; }
        String method = Json.str(m, "method", "");
        String proof = Json.str(m, "proof", "");
        if (method.equals("token")) {
            AuthManager.Result r = core.auth().verifyToken(deviceId, nonce, proof, addr);
            if (r == AuthManager.Result.OK) {
                core.auth().touch(deviceId, deviceName, deviceModel, addr);
                ready(null);
                return;
            }
            authFailed(r);
        } else if (method.equals("pair")) {
            AuthManager.Result[] r = new AuthManager.Result[1];
            String token = core.auth().pair(deviceId, deviceName, deviceModel, nonce, proof, addr, r);
            if (token != null) {
                core.auth().touch(deviceId, deviceName, deviceModel, addr);
                ready(token);
                return;
            }
            authFailed(r[0]);
        } else error("protocol", "Unknown auth method '" + method + "'", null);
    }

    private void authFailed(AuthManager.Result r) {
        nonce = core.auth().nonce(); // fresh challenge for the next attempt
        String msg;
        switch (r) {
            case BLOCKED: msg = "Too many failed attempts from this address. Try again later."; break;
            case REVOKED: msg = "Access for this TV was revoked on the computer."; break;
            case UNKNOWN_DEVICE: msg = "This TV is not paired with the computer any more. Enter the pairing password."; break;
            default: msg = "Wrong password. Check the password shown by 'roku-terminal-server password' on the computer.";
        }
        LOG.warning("Authentication failed for " + deviceName + " at " + addr + ": " + r);
        send(Json.map("t", "autherr", "reason", r.name().toLowerCase(), "msg", msg, "nonce", nonce,
                "retry", r != AuthManager.Result.BLOCKED && r != AuthManager.Result.REVOKED));
        if (r == AuthManager.Result.BLOCKED || r == AuthManager.Result.REVOKED) conn.close("authentication refused");
    }

    private void ready(String newToken) {
        state = State.READY;
        Map<String, Object> m = Json.map("t", "ready", "perm", perm.name().toLowerCase(), "shells", shellList(),
                "defaultShell", core.defaultShellId(), "maxSessions", core.config().integer("sessions.max", 8),
                "scrollback", core.config().integer("sessions.scrollback_lines", 2000));
        if (newToken != null) m.put("token", newToken);
        send(m);
        core.clientReady(this);
    }

    private void refuse(String code, String msg) {
        LOG.info("Refused " + addr + ": " + msg);
        send(Json.map("t", "refused", "code", code, "msg", msg));
        state = State.CLOSING;
        conn.close(msg);
    }

    private List<Object> shellList() {
        List<Object> out = new ArrayList<>();
        Collection<String> allowed = core.config().list("access.restricted_shells");
        for (ShellManager.Shell s : core.shells().list()) {
            if (perm == ServerConfig.Permission.RESTRICTED && !allowed.contains(s.id) && !allowed.contains(s.path)) continue;
            out.add(s.toJson());
        }
        return out;
    }

    private void open(Map<String, Object> m) {
        Object ref = m.get("ref");
        if (perm == ServerConfig.Permission.READONLY) {
            error("read_only", "Read-only access: you can watch existing terminals but not start new ones.", null);
            return;
        }
        String shellId = Json.str(m, "shell", "");
        ShellManager.Shell sh = shellId.isEmpty() ? core.shells().get(core.defaultShellId()) : core.shells().get(shellId);
        if (sh == null) { send(Json.map("t", "openerr", "ref", ref, "msg", "Shell '" + shellId + "' is not available on this computer.")); return; }
        if (perm == ServerConfig.Permission.RESTRICTED) {
            Collection<String> allowed = core.config().list("access.restricted_shells");
            if (!allowed.contains(sh.id) && !allowed.contains(sh.path)) {
                send(Json.map("t", "openerr", "ref", ref, "msg", "Restricted access: " + sh.name + " is not an allowed shell."));
                return;
            }
        }
        int cols = (int) Math.max(10, Math.min(500, Json.num(m, "cols", 80)));
        int rows = (int) Math.max(3, Math.min(200, Json.num(m, "rows", 24)));
        TerminalSession s;
        try {
            s = core.openSession(sh, cols, rows, (int) Json.num(m, "scrollback", -1), this);
        } catch (ServerCore.LimitException e) {
            send(Json.map("t", "openerr", "ref", ref, "msg", e.getMessage()));
            return;
        } catch (IOException e) {
            LOG.warning("Failed to start " + sh.path + ": " + e.getMessage());
            send(Json.map("t", "openerr", "ref", ref, "msg", "Could not start " + sh.name + ": " + e.getMessage()));
            return;
        }
        View v = new View(s, true);
        synchronized (s.terminal()) { v.anchor = s.terminal().historyPushed(); }
        views.put(s.id, v);
        send(Json.map("t", "opened", "ref", ref, "s", s.id, "shell", sh.id, "shellName", sh.name, "cols", cols, "rows", rows));
        markDirty();
    }

    private void watch(Map<String, Object> m) {
        int sid = (int) Json.num(m, "s", -1);
        TerminalSession s = core.findSession(sid);
        if (s == null || s.exited()) { send(Json.map("t", "openerr", "ref", m.get("ref"), "msg", "That terminal no longer exists.")); return; }
        View v = new View(s, s.owner() == this);
        views.put(s.id, v);
        s.addObserver(this);
        send(Json.map("t", "opened", "ref", m.get("ref"), "s", s.id, "shell", s.shell.id, "shellName", s.shell.name,
                "cols", s.terminal().cols(), "rows", s.terminal().rows(), "watch", !v.owned));
        markDirty();
    }

    private View ownedView(Map<String, Object> m) {
        View v = views.get((int) Json.num(m, "s", -1));
        if (v == null) { error("no_session", "Unknown terminal", m.get("s")); return null; }
        return v;
    }

    private boolean canInput(View v, Object sid) {
        if (perm == ServerConfig.Permission.READONLY || !v.owned) {
            error("read_only", "This terminal is read-only for this TV.", sid);
            return false;
        }
        return true;
    }

    private void input(Map<String, Object> m) throws IOException {
        View v = ownedView(m);
        if (v == null || !canInput(v, m.get("s"))) return;
        resetScroll(v);
        v.s.text(Json.str(m, "d", ""), Json.bool(m, "paste", false));
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private void key(Map<String, Object> m) throws IOException {
        View v = ownedView(m);
        if (v == null || !canInput(v, m.get("s"))) return;
        resetScroll(v);
        Collection<String> mods = (Collection) Json.arr(m, "m");
        int repeat = (int) Math.max(1, Math.min(100, Json.num(m, "n", 1)));
        for (int i = 0; i < repeat; i++) {
            if (!v.s.key(Json.str(m, "k", ""), mods)) { error("bad_key", "Unknown key '" + Json.str(m, "k", "") + "'", m.get("s")); return; }
        }
    }

    private void resetScroll(View v) {
        if (v.offset != 0) { v.offset = 0; v.force = true; markDirty(); }
    }

    private void resize(Map<String, Object> m) throws IOException {
        View v = ownedView(m);
        if (v == null) return;
        int cols = (int) Math.max(10, Math.min(500, Json.num(m, "cols", 80)));
        int rows = (int) Math.max(3, Math.min(200, Json.num(m, "rows", 24)));
        if (v.owned) v.s.resize(cols, rows);
        v.force = true;
        markDirty();
    }

    private void view(Map<String, Object> m) {
        Set<Integer> nv = new LinkedHashSet<>();
        for (Object o : Json.arr(m, "s")) if (o instanceof Number) nv.add(((Number) o).intValue());
        for (Integer sid : nv) if (!visible.contains(sid)) { View v = views.get(sid); if (v != null) v.force = true; }
        visible = nv;
        markDirty();
    }

    private void scroll(Map<String, Object> m) {
        View v = ownedView(m);
        if (v == null) return;
        Terminal term = v.s.terminal();
        synchronized (term) {
            int hs = term.historySize();
            int off = m.containsKey("off") ? (int) Json.num(m, "off", 0) : v.offset + (int) Json.num(m, "by", 0);
            v.offset = Math.max(0, Math.min(hs, off));
            v.anchor = term.historyPushed();
        }
        v.force = true;
        markDirty();
    }

    private void closeTab(Map<String, Object> m) {
        View v = views.get((int) Json.num(m, "s", -1));
        if (v == null) { send(Json.map("t", "closed", "s", m.get("s"))); return; }
        if (!v.owned) {
            views.remove(v.s.id);
            v.s.removeObserver(this);
            send(Json.map("t", "closed", "s", v.s.id));
            return;
        }
        Thread t = new Thread(() -> {
            closeSession(v.s);
            views.remove(v.s.id);
            send(Json.map("t", "closed", "s", v.s.id));
        }, "close-" + v.s.id);
        t.setDaemon(true);
        t.start();
    }

    private void closeSession(TerminalSession s) {
        long hup = core.config().integer("shutdown.hangup_timeout_ms", 5000);
        long term = core.config().integer("shutdown.terminate_timeout_ms", 3000);
        s.closeGracefully(hup, term);
        core.sessionClosed(s);
    }

    /** Intentional disconnect: stop input, let programs exit, close tabs, then acknowledge. */
    private void bye() {
        if (state == State.CLOSING || state == State.CLOSED) return;
        state = State.CLOSING;
        LOG.info(deviceName + " at " + addr + " is disconnecting; closing " + sessionCount() + " terminal(s) gracefully");
        Thread t = new Thread(() -> {
            closeAllOwned();
            send(Json.map("t", "byeok"));
            try { Thread.sleep(300); } catch (InterruptedException ignored) { }
            state = State.CLOSED;
            conn.close("disconnected by the user");
        }, "bye-" + addr);
        t.setDaemon(true);
        t.start();
    }

    private void closeAllOwned() {
        List<Thread> ts = new ArrayList<>();
        for (View v : views.values()) {
            if (!v.owned) { v.s.removeObserver(this); continue; }
            if (v.s.exited()) { core.sessionClosed(v.s); continue; }
            Thread t = new Thread(() -> {
                closeSession(v.s);
                if (state != State.CLOSED) send(Json.map("t", "closed", "s", v.s.id));
            }, "close-" + v.s.id);
            t.setDaemon(true);
            t.start();
            ts.add(t);
        }
        for (Thread t : ts) {
            try { t.join(60_000); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        }
        views.clear();
    }

    @Override public void onClosed(String reason, boolean clean) {
        boolean wasClosing = state == State.CLOSING || state == State.CLOSED;
        state = State.CLOSED;
        synchronized (pumpLock) { pumpLock.notifyAll(); }
        if (!views.isEmpty()) {
            if (!wasClosing) LOG.warning("Connection to " + deviceName + " at " + addr + " lost (" + reason
                    + "). Its terminals are being closed (sessions are not restored after a disconnection).");
            Thread t = new Thread(this::closeAllOwned, "cleanup-" + addr);
            t.setDaemon(true);
            t.start();
        } else LOG.info("Connection from " + addr + " closed: " + reason);
        core.clientGone(this);
    }

    public void kick(String why) {
        send(Json.map("t", "refused", "code", "kicked", "msg", why));
        state = State.CLOSING;
        conn.close(why);
    }

    // ------------------------------------------------------------------ session events

    private void markDirty() {
        dirty = true;
        synchronized (pumpLock) { pumpLock.notifyAll(); }
    }

    @Override public void sessionChanged(TerminalSession s) {
        if (visible.contains(s.id)) markDirty();
    }

    @Override public void sessionExited(TerminalSession s, int code, String reason) {
        View v = views.get(s.id);
        if (v == null) return;
        v.force = true;
        markDirty();
        // let the final screen go out first, then report the exit
        Thread t = new Thread(() -> {
            try { Thread.sleep(core.frameIntervalMs() * 2L + 20); } catch (InterruptedException ignored) { }
            send(Json.map("t", "exit", "s", s.id, "code", code == Integer.MIN_VALUE ? null : code, "reason", reason));
            if (v.owned && !s.isClosing()) core.sessionClosed(s);
        }, "exit-" + s.id);
        t.setDaemon(true);
        t.start();
    }

    @Override public void sessionTitle(TerminalSession s, String title) {
        if (views.containsKey(s.id)) send(Json.map("t", "title", "s", s.id, "title", title));
    }

    @Override public void sessionBell(TerminalSession s) {
        long now = System.currentTimeMillis();
        if (now - lastBell < 1000 || !views.containsKey(s.id)) return;
        lastBell = now;
        send(Json.map("t", "bell", "s", s.id));
    }

    @Override public void sessionClipboard(TerminalSession s, String text) {
        if (!core.config().bool("clipboard.osc52", true)) return;
        int max = core.config().integer("clipboard.max_bytes", 65536);
        if (text.length() > max) text = text.substring(0, max);
        send(Json.map("t", "clip", "text", text, "s", s.id));
    }

    // ------------------------------------------------------------------ frame pump

    private void pump() {
        long lastFrame = 0;
        while (state != State.CLOSED) {
            synchronized (pumpLock) {
                if (!dirty && state != State.CLOSED) {
                    try { pumpLock.wait(KEEPALIVE_MS); } catch (InterruptedException e) { return; }
                }
            }
            if (state == State.CLOSED) return;
            long now = System.currentTimeMillis();
            if (now - lastRecv > DEAD_MS && !conn.transport().equals("https-poll")) {
                LOG.warning("No data from " + addr + " for " + (DEAD_MS / 1000) + " s; treating the connection as lost");
                conn.close("connection timed out");
                return;
            }
            if (!dirty) {
                if (now - lastSend >= KEEPALIVE_MS && state == State.READY) send(Json.map("t", "ka"));
                continue;
            }
            long wait = core.frameIntervalMs() - (now - lastFrame);
            if (wait > 0) { try { Thread.sleep(wait); } catch (InterruptedException e) { return; } }
            dirty = false;
            lastFrame = System.currentTimeMillis();
            if (state != State.READY && state != State.CLOSING) continue;
            for (Integer sid : visible) {
                View v = views.get(sid);
                if (v != null) {
                    try { frame(v); }
                    catch (RuntimeException e) { LOG.log(Level.WARNING, "Frame encoding failed for session " + sid, e); }
                }
            }
        }
    }

    private void frame(View v) {
        Terminal term = v.s.terminal();
        StringBuilder sb;
        synchronized (term) {
            long ver = term.version();
            if (ver == v.version && !v.force) return;
            int cols = term.cols(), rows = term.rows();
            boolean full = v.force || cols != v.cols || rows != v.nrows;
            if (v.offset > 0) {
                long pushed = term.historyPushed();
                v.offset = Math.min(term.historySize(), v.offset + (int) (pushed - v.anchor));
                v.anchor = pushed;
            }
            if (full) v.rows = new String[rows];
            sb = new StringBuilder(256);
            sb.append("{\"t\":\"f\",\"s\":").append(v.s.id).append(",\"c\":").append(cols).append(",\"h\":").append(rows)
              .append(",\"full\":").append(full).append(",\"r\":[");
            boolean first = true;
            boolean rv = term.reverseVideo();
            for (int y = 0; y < rows; y++) {
                String enc = RowEncoder.encode(term.viewLine(y, v.offset), cols, rv);
                if (!full && enc.equals(v.rows[y])) continue;
                v.rows[y] = enc;
                if (!first) sb.append(',');
                first = false;
                sb.append('[').append(y).append(',').append(enc).append(']');
            }
            boolean curVis = term.cursorVisible() && v.offset == 0;
            String cur = "[" + term.cursorX() + "," + term.cursorY() + "," + (curVis ? 1 : 0) + "]";
            if (first && cur.equals(v.cursor) && !full) { v.version = ver; return; }
            v.cursor = cur;
            sb.append("],\"cur\":").append(cur).append(",\"sb\":[").append(v.offset).append(',').append(term.historySize())
              .append("],\"alt\":").append(term.altScreen()).append(",\"rv\":").append(rv).append('}');
            v.cols = cols; v.nrows = rows; v.version = ver; v.force = false;
        }
        sendRaw(sb.toString());
    }
}
