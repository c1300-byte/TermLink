/*
 * TermLink for Android - connection, authentication, tabs, frames
 * Port of the iOS Session (same protocol state machine as the Roku app's ConnectionTask).
 * All methods must be called on the Poster's thread (Android: main thread).
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.termlink.android.core;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

public final class Session implements Net.Listener {

    // ------------------------------------------------------------ screen model

    public static final class Run {
        public final int col, fg, bg, flags;
        public final String text;
        Run(int col, String text, int fg, int bg, int flags) { this.col = col; this.text = text; this.fg = fg; this.bg = bg; this.flags = flags; }
    }

    /** Filled from server frames; the terminal emulator itself runs on the computer. */
    public static final class Buffer {
        public int cols = 80, rows = 24;
        public Run[][] lines = new Run[24][];
        public int cursorX, cursorY;
        public boolean cursorVisible = true;
        public int scrollOffset, scrollTotal;
        public Runnable onChange;

        void apply(Map<String, Object> f) {
            int c = (int) Json.num(f, "c", cols), h = (int) Json.num(f, "h", rows);
            if (Json.bool(f, "full", false) || c != cols || h != rows || lines.length != h) {
                cols = c; rows = h;
                lines = new Run[Math.max(0, h)][];
            }
            Object rs = f.get("r");
            if (rs instanceof List) {
                for (Object rowO : (List<?>) rs) {
                    if (!(rowO instanceof List) || ((List<?>) rowO).size() != 2) continue;
                    List<?> row = (List<?>) rowO;
                    if (!(row.get(0) instanceof Number) || !(row.get(1) instanceof List)) continue;
                    int y = ((Number) row.get(0)).intValue();
                    if (y < 0 || y >= lines.length) continue;
                    List<?> runs = (List<?>) row.get(1);
                    List<Run> out = new ArrayList<>(runs.size());
                    for (Object rO : runs) {
                        if (!(rO instanceof List)) continue;
                        List<?> r = (List<?>) rO;
                        if (r.size() < 5 || !(r.get(1) instanceof String)) continue;
                        out.add(new Run(num(r.get(0)), (String) r.get(1), num(r.get(2)), num(r.get(3)), num(r.get(4))));
                    }
                    lines[y] = out.toArray(new Run[0]);
                }
            }
            Object cur = f.get("cur");
            if (cur instanceof List && ((List<?>) cur).size() >= 3) {
                List<?> l = (List<?>) cur;
                cursorX = num(l.get(0)); cursorY = num(l.get(1)); cursorVisible = num(l.get(2)) == 1;
            }
            Object sb = f.get("sb");
            if (sb instanceof List && ((List<?>) sb).size() >= 2) {
                scrollOffset = num(((List<?>) sb).get(0)); scrollTotal = num(((List<?>) sb).get(1));
            }
            if (onChange != null) onChange.run();
        }

        private static int num(Object o) { return o instanceof Number ? ((Number) o).intValue() : 0; }
    }

    public static final class Tab {
        public final int ref;
        public Integer sid;
        public String name, title = "";
        public boolean custom, closing, watch;
        public String exitReason;
        public final Buffer buffer = new Buffer();

        Tab(int ref, String name) { this.ref = ref; this.name = name; }

        public String label() { return custom ? name : (title.isEmpty() ? name : title); }
    }

    public static final class Shell {
        public final String id, name, path;
        Shell(String id, String name, String path) { this.id = id; this.name = name; this.path = path; }
    }

    public static final class Toast {
        public final String text;
        public final boolean important;
        Toast(String text, boolean important) { this.text = text; this.important = important; }
    }

    public static final class Target {
        public String host, label, serverId, expectFingerprint, password, savedId;
        public int tlsPort = 47622, tcpPort = 47621;
        public boolean encrypted = true, remote;

        public Target copy() {
            Target t = new Target();
            t.host = host; t.label = label; t.serverId = serverId; t.expectFingerprint = expectFingerprint;
            t.password = password; t.savedId = savedId; t.tlsPort = tlsPort; t.tcpPort = tcpPort;
            t.encrypted = encrypted; t.remote = remote;
            return t;
        }
    }

    public enum State { IDLE, CONNECTING, NEED_PASSWORD, READY, CLOSING, LOST, FAILED }

    // ------------------------------------------------------------ state

    public State state = State.IDLE;
    public String stateText = "";
    public final List<Tab> tabs = new ArrayList<>();
    public final Integer[] paneTab = {null, null};
    public int activePane;
    public boolean split;
    public final List<Toast> toasts = new ArrayList<>();
    public String clipboard;
    public final List<String> sticky = new ArrayList<>();
    public List<Map<String, Object>> otherSessions;
    public String transportName = "", serverName = "", permission = "full", defaultShell = "";
    public final List<Shell> shells = new ArrayList<>();
    public final int[][] paneGrid = {{80, 24}, {80, 24}};

    /** Called after any change the UI should show. */
    public Runnable onChange;

    private final Store store;
    private final Net.Poster poster;
    private final String deviceName, deviceModel;
    private Net.Transport transport;
    private Target target;
    private String nonce = "", newPin, refusedMessage;
    private boolean usedTOFU, intentional, ready;
    private int nextRef = 1;
    private long lastSend, lastRecv;
    private Runnable keepAlive, openTimeout, closingTimeout;

    public Session(Store store, Net.Poster poster, String deviceName, String deviceModel) {
        this.store = store;
        this.poster = poster;
        this.deviceName = deviceName;
        this.deviceModel = deviceModel;
    }

    public boolean isConnected() { return state == State.READY; }
    public Target target() { return target; }

    private void changed() { if (onChange != null) onChange.run(); }

    private void setState(State s, String text) { state = s; stateText = text == null ? "" : text; changed(); }

    // ------------------------------------------------------------ notifications (10 s ordinary, 30 s important)

    public void notify(String text, boolean important) {
        final Toast t = new Toast(text, important);
        toasts.add(0, t);
        while (toasts.size() > 4) toasts.remove(toasts.size() - 1);
        poster.postDelayed(new Runnable() { public void run() { if (toasts.remove(t)) changed(); } }, important ? 30000 : 10000);
        changed();
    }

    public void dismiss(Toast t) { if (toasts.remove(t)) changed(); }

    // ------------------------------------------------------------ connecting

    public void connect(final Target t) {
        teardown();
        target = t;
        intentional = false;
        ready = false;
        refusedMessage = null;
        newPin = null;
        usedTOFU = false;
        tabs.clear();
        paneTab[0] = null; paneTab[1] = null;
        activePane = 0;
        split = false;
        setState(State.CONNECTING, "Connecting to " + t.label + "…");
        if (!t.encrypted) { start(new Net.TcpTransport(t.host, t.tcpPort, poster)); return; }
        String pem = store.pin(t.serverId);
        if (pem != null) { openSecure(t, pem); return; }
        if (t.remote && (t.password == null || t.password.isEmpty())) {
            setState(State.NEED_PASSWORD, "Enter the pairing password shown by 'roku-terminal-server password' on " + t.label + ".");
            return;
        }
        setState(State.CONNECTING, "Checking the computer's certificate…");
        final String n = Crypto.randomHex(12);
        Net.getJson(t.host, t.tlsPort, "/v1/ca?nonce=" + n, null, 10000, poster, new Net.JsonCallback() {
            public void done(Map<String, Object> obj, String error) { gotCA(obj, error, n, t); }
        });
    }

    private void gotCA(Map<String, Object> obj, String err, String n, Target t) {
        if (state != State.CONNECTING || target != t) return;
        String pem = obj == null ? null : Json.str(obj, "pem", null);
        String claimed = obj == null ? null : Json.str(obj, "fp", null);
        byte[] der = Crypto.derFromPem(pem);
        if (pem == null || claimed == null || der == null) {
            fail(err != null ? err : "The computer sent no certificate. Is this a Roku Terminal host server?");
            return;
        }
        String fp = Crypto.sha256Hex(der);
        if (!Crypto.equalHex(fp, claimed)) { fail("Certificate fingerprint mismatch. Connection refused for safety."); return; }
        if (t.expectFingerprint != null && !t.expectFingerprint.isEmpty() && !Crypto.equalHex(t.expectFingerprint, fp)) {
            fail("This computer's certificate changed since it was discovered. Connection refused for safety.");
            return;
        }
        if (t.password != null && !t.password.isEmpty()) {
            String mac = Json.str(obj, "mac", null);
            if (mac == null) { fail("The computer does not allow remote pairing."); return; }
            String expect = Crypto.hmacHex(Crypto.normalizePassword(t.password), "ca|" + n + "|" + fp);
            if (!Crypto.equalHex(expect, mac)) { fail("The pairing password is wrong, or someone is intercepting the connection."); return; }
        } else {
            usedTOFU = true;   // local first contact: trust on first use
        }
        newPin = pem;
        openSecure(t, pem);
    }

    private void openSecure(Target t, String pem) { start(new Net.WebSocketTransport(t.host, t.tlsPort, pem, poster)); }

    private void start(final Net.Transport tr) {
        transport = tr;
        transportName = tr.name();
        tr.setListener(this);
        tr.start();
        openTimeout = new Runnable() { public void run() {
            if (state != State.CONNECTING || transport != tr) return;
            tr.close();
            transport = null;
            fail("No answer from the computer (timed out). Check the address, port and firewall.");
        }};
        poster.postDelayed(openTimeout, 15000);
    }

    @Override public void onOpen() {
        lastRecv = System.currentTimeMillis();
        setState(State.CONNECTING, "Connected, identifying…");
        send(Json.map("t", "hello", "proto", list(1, 0), "app", "android-0.1.0",
                "device", Json.map("id", store.deviceId, "name", deviceName, "model", deviceModel)));
        if (keepAlive != null) poster.cancel(keepAlive);
        keepAlive = new Runnable() { public void run() { tick(); if (transport != null) poster.postDelayed(this, 5000); } };
        poster.postDelayed(keepAlive, 5000);
    }

    private void tick() {
        if (transport == null) return;
        long now = System.currentTimeMillis();
        if (now - lastSend > 15000) send(Json.map("t", "ping", "n", now / 1000));
        if (now - lastRecv > 50000) {
            Net.Transport t = transport;
            transport = null;
            t.close();
            onClose("No response from the computer for 50 seconds.");
        }
    }

    public void submitPassword(String pw) {
        if (target == null) return;
        if (usedTOFU || store.pin(target.serverId) == null || transport == null) {
            Target t = target.copy();     // reconnect so that the certificate itself is verified with the password
            t.password = pw;
            connect(t);
        } else {
            setState(State.CONNECTING, "Pairing…");
            send(Json.map("t", "auth", "method", "pair",
                    "proof", Crypto.hmacHex(Crypto.normalizePassword(pw), "pair|" + nonce + "|" + store.deviceId)));
        }
    }

    public void cancelConnect() {
        intentional = true;
        teardown();
        setState(State.IDLE, null);
    }

    public void reconnect() {
        if (target == null) return;
        Target t = target.copy();
        t.password = null;
        connect(t);
    }

    /** Intentional disconnect: the computer closes the terminals gracefully, then confirms. */
    public void disconnect() {
        if (transport == null || state != State.READY) { teardown(); setState(State.IDLE, null); return; }
        intentional = true;
        setState(State.CLOSING, "Closing terminals on " + serverName + "…");
        send(Json.map("t", "bye"));
        closingTimeout = new Runnable() { public void run() {
            if (state != State.CLOSING) return;
            teardown();
            setState(State.IDLE, null);
        }};
        poster.postDelayed(closingTimeout, 70000);
    }

    private void fail(String msg) {
        teardown();
        setState(State.FAILED, msg);
        notify("Connection failed: " + msg, true);
    }

    @Override public void onClose(String reason) {
        boolean wasReady = ready;
        transport = null;
        if (keepAlive != null) poster.cancel(keepAlive);
        if (openTimeout != null) poster.cancel(openTimeout);
        ready = false;
        if (intentional) { setState(State.IDLE, null); return; }
        if (refusedMessage != null) { setState(State.FAILED, refusedMessage); return; }
        if (wasReady) {
            setState(State.LOST, reason);
            notify("Computer disconnected: " + reason, true);
        } else if (state == State.NEED_PASSWORD) {
            changed();
        } else {
            fail(reason);
        }
    }

    private void teardown() {
        if (openTimeout != null) poster.cancel(openTimeout);
        if (keepAlive != null) poster.cancel(keepAlive);
        if (closingTimeout != null) poster.cancel(closingTimeout);
        keepAlive = null;
        Net.Transport t = transport;
        transport = null;
        if (t != null) t.close();
        ready = false;
    }

    // ------------------------------------------------------------ sending

    public void send(Map<String, Object> m) {
        lastSend = System.currentTimeMillis();
        if (transport != null) transport.send(m);
    }

    public Tab activeTab() { return tabInPane(activePane); }

    public Tab tabInPane(int p) {
        Integer i = paneTab[p];
        return i == null || i >= tabs.size() ? null : tabs.get(i);
    }

    public boolean canType() {
        Tab t = activeTab();
        return isConnected() && !"readonly".equals(permission) && t != null && t.sid != null && t.exitReason == null && !t.watch;
    }

    public void sendKey(String key, List<String> mods) {
        Tab t = activeTab();
        if (!canType() || t == null) return;
        List<Object> all = new ArrayList<>();
        if (mods != null) all.addAll(mods);
        if (!sticky.isEmpty()) { all.addAll(sticky); sticky.clear(); changed(); }
        send(Json.map("t", "key", "s", t.sid, "k", key, "m", all));
    }

    public void sendText(String text, boolean paste) {
        Tab t = activeTab();
        if (!canType() || t == null || text == null || text.isEmpty()) return;
        if (!sticky.isEmpty() && text.codePointCount(0, text.length()) == 1) { sendKey(text, null); return; }
        send(Json.map("t", "in", "s", t.sid, "d", text, "paste", paste));
    }

    public void run(Store.Keybind b) {
        if (Store.Keybind.STICKY.equals(b.kind)) {
            sticky.add(b.sticky);
            notify(b.sticky.toUpperCase(java.util.Locale.ROOT) + " applies to the next key", false);
        } else if (Store.Keybind.TEXT.equals(b.kind)) {
            sendText(b.text, false);
        } else {
            sendKey(b.key, b.mods);
        }
    }

    public void toggleSticky(String mod) {
        if (sticky.contains(mod)) sticky.remove(mod); else sticky.add(mod);
        changed();
    }

    public void scroll(int lines) {
        Tab t = activeTab();
        if (t != null && t.sid != null) send(Json.map("t", "scroll", "s", t.sid, "by", lines));
    }

    public void scrollToLive() {
        Tab t = activeTab();
        if (t != null && t.sid != null) send(Json.map("t", "scroll", "s", t.sid, "off", 0));
    }

    // ------------------------------------------------------------ tabs and panes

    public void openTab(String shell) {
        if (!isConnected() || "readonly".equals(permission)) return;
        int ref = nextRef++;
        Tab t = new Tab(ref, shell.isEmpty() ? defaultShell : shell);
        tabs.add(t);
        show(tabs.size() - 1, activePane);
        int[] g = paneGrid[activePane];
        send(Json.map("t", "open", "ref", ref, "shell", shell, "cols", g[0], "rows", g[1], "scrollback", store.settings.scrollback));
        changed();
    }

    public void watch(int sid) {
        int ref = nextRef++;
        Tab t = new Tab(ref, "watch");
        t.watch = true;
        tabs.add(t);
        show(tabs.size() - 1, activePane);
        send(Json.map("t", "watch", "ref", ref, "s", sid));
        changed();
    }

    public void show(int i, int p) {
        int other = 1 - p;
        if (split && paneTab[other] != null && paneTab[other] == i) paneTab[other] = paneTab[p];
        paneTab[p] = i;
        Tab t = tabs.get(i);
        if (t.sid != null && !t.watch) send(Json.map("t", "resize", "s", t.sid, "cols", paneGrid[p][0], "rows", paneGrid[p][1]));
        sendView();
        changed();
    }

    public void cycleTab(int dir) {
        int n = tabs.size();
        Integer cur = paneTab[activePane];
        if (n < 2 || cur == null) return;
        for (int k = 1; k <= n; k++) {
            int j = ((cur + dir * k) % n + n) % n;
            if (!(split && paneTab[1 - activePane] != null && paneTab[1 - activePane] == j)) { show(j, activePane); return; }
        }
    }

    public void closeActiveTab() {
        Integer i = paneTab[activePane];
        if (i == null) return;
        Tab t = tabs.get(i);
        if (t.sid != null) {
            t.closing = true;
            send(Json.map("t", "close", "s", t.sid));
            changed();
        } else removeTab(i);
    }

    private void removeTab(int i) {
        tabs.remove(i);
        for (int p = 0; p < 2; p++) {
            if (paneTab[p] != null && paneTab[p] == i) paneTab[p] = null;
            else if (paneTab[p] != null && paneTab[p] > i) paneTab[p] = paneTab[p] - 1;
        }
        for (int p = 0; p < (split ? 2 : 1); p++) {
            if (paneTab[p] != null) continue;
            for (int j = 0; j < tabs.size(); j++) {
                Integer o = paneTab[1 - p];
                if (o == null || o != j) { paneTab[p] = j; break; }
            }
        }
        if (split && paneTab[activePane] == null) activePane = paneTab[0] != null ? 0 : (paneTab[1] != null ? 1 : 0);
        sendView();
        changed();
    }

    public void setSplit(boolean on) {
        split = on;
        if (on) {
            activePane = 0;
            Integer other = null;
            for (int j = 0; j < tabs.size(); j++) if (paneTab[0] == null || paneTab[0] != j) { other = j; break; }
            if (other != null) { paneTab[1] = other; sendView(); }
            else { paneTab[1] = null; activePane = 1; openTab(""); }
        } else {
            paneTab[0] = paneTab[activePane];
            paneTab[1] = null;
            activePane = 0;
            sendView();
        }
        changed();
    }

    public void setActivePane(int p) { if (activePane != p) { activePane = p; changed(); } }

    public void rename(Tab t, String name) {
        t.name = name.isEmpty() ? t.name : name;
        t.custom = !name.isEmpty();
        changed();
    }

    public void useAsDefaultShell(Tab t) {
        send(Json.map("t", "prefs", "defaultShell", t.name));
        defaultShell = t.name;
        notify(t.name + " is now the default shell on this computer", false);
    }

    /** Called by a pane when its size in character cells changes. */
    public void paneResized(int p, int cols, int rows) {
        if (paneGrid[p][0] == cols && paneGrid[p][1] == rows) return;
        paneGrid[p][0] = cols; paneGrid[p][1] = rows;
        Tab t = tabInPane(p);
        if (t != null && t.sid != null && !t.watch) send(Json.map("t", "resize", "s", t.sid, "cols", cols, "rows", rows));
    }

    public void sendView() {
        List<Object> sids = new ArrayList<>();
        for (int p = 0; p < (split ? 2 : 1); p++) { Tab t = tabInPane(p); if (t != null && t.sid != null) sids.add(t.sid); }
        send(Json.map("t", "view", "s", sids));
    }

    public void requestSessions() { send(Json.map("t", "sessions")); }

    // ------------------------------------------------------------ incoming

    private Tab bySid(Object s) {
        if (!(s instanceof Number)) return null;
        int sid = ((Number) s).intValue();
        for (Tab t : tabs) if (t.sid != null && t.sid == sid) return t;
        return null;
    }

    @Override public void onMessage(Map<String, Object> m) {
        lastRecv = System.currentTimeMillis();
        String t = Json.str(m, "t", "");
        switch (t) {
            case "welcome": welcome(m); break;
            case "autherr": {
                nonce = Json.str(m, "nonce", nonce);
                String msg = Json.str(m, "msg", "Authentication failed");
                if (Json.bool(m, "retry", false)) setState(State.NEED_PASSWORD, msg);
                else { refusedMessage = msg; fail(msg); }
                break;
            }
            case "ready": becameReady(m); break;
            case "refused": {
                String msg = Json.str(m, "msg", "The computer refused the connection.");
                refusedMessage = msg;
                setState(State.FAILED, msg);
                notify(msg, true);
                break;
            }
            case "byeok":
                teardown();
                setState(State.IDLE, null);
                notify("Disconnected from " + serverName, false);
                break;
            case "f": {
                Tab tab = bySid(m.get("s"));
                if (tab != null) tab.buffer.apply(m);
                break;
            }
            case "opened": {
                long ref = Json.num(m, "ref", -1);
                for (int i = 0; i < tabs.size(); i++) {
                    Tab tab = tabs.get(i);
                    if (tab.ref != ref) continue;
                    tab.sid = m.get("s") instanceof Number ? ((Number) m.get("s")).intValue() : null;
                    tab.name = Json.bool(m, "watch", false) ? "watch:" + Json.str(m, "shellName", "") : Json.str(m, "shell", tab.name);
                    for (int p = 0; p < 2; p++) {
                        if (paneTab[p] != null && paneTab[p] == i && tab.sid != null && !tab.watch)
                            send(Json.map("t", "resize", "s", tab.sid, "cols", paneGrid[p][0], "rows", paneGrid[p][1]));
                    }
                    sendView();
                    changed();
                    break;
                }
                break;
            }
            case "openerr": {
                long ref = Json.num(m, "ref", -1);
                for (int i = 0; i < tabs.size(); i++) if (tabs.get(i).ref == ref) { removeTab(i); break; }
                notify(Json.str(m, "msg", "Could not open a terminal"), true);
                break;
            }
            case "title": {
                Tab tab = bySid(m.get("s"));
                if (tab != null) { tab.title = Json.str(m, "title", ""); changed(); }
                break;
            }
            case "exit": {
                Tab tab = bySid(m.get("s"));
                if (tab != null) { tab.exitReason = "process " + Json.str(m, "reason", "ended"); changed(); }
                break;
            }
            case "closed": {
                Tab tab = bySid(m.get("s"));
                if (tab != null) removeTab(tabs.indexOf(tab));
                break;
            }
            case "clip": {
                String text = Json.str(m, "text", "");
                clipboard = text;
                notify("Clipboard received from the computer: " + (text.length() > 40 ? text.substring(0, 40) + "…" : text)
                        + " (Paste in the key bar)", false);
                break;
            }
            case "note": notify(Json.str(m, "msg", ""), "important".equals(Json.str(m, "level", ""))); break;
            case "err": notify(Json.str(m, "msg", "Error"), false); break;
            case "sessions": {
                List<Map<String, Object>> l = new ArrayList<>();
                for (Object o : Json.arr(m, "list")) {
                    Map<String, Object> s = Store.asMap(o);
                    if (bySid(s.get("s")) == null && s.get("s") instanceof Number) l.add(s);
                }
                otherSessions = l;
                changed();
                break;
            }
            case "shells": parseShells(m.get("list")); changed(); break;
            default: break;
        }
    }

    private void welcome(Map<String, Object> m) {
        nonce = Json.str(m, "nonce", "");
        Map<String, Object> server = Json.obj(m, "server");
        serverName = Json.str(server, "name", target != null ? target.label : "");
        String id = Json.str(server, "id", null);
        if (id != null && target != null) target.serverId = id;
        String w = Json.str(m, "warn", null);
        if (w != null) notify(w, "warn".equals(Json.str(m, "compat", "")));
        String ew = Json.str(m, "encWarn", null);
        if (ew != null) notify(ew, true);
        String auth = Json.str(m, "auth", "none");
        if ("none".equals(auth)) return;
        String token = target == null ? null : store.token(target.serverId);
        if ("token".equals(auth) && token != null) {
            send(Json.map("t", "auth", "method", "token", "proof", Crypto.hmacHex(token, "auth|" + nonce + "|" + store.deviceId)));
        } else if (target != null && target.password != null && !target.password.isEmpty() && !usedTOFU) {
            send(Json.map("t", "auth", "method", "pair",
                    "proof", Crypto.hmacHex(Crypto.normalizePassword(target.password), "pair|" + nonce + "|" + store.deviceId)));
        } else {
            setState(State.NEED_PASSWORD, "This computer requires the pairing password shown by 'roku-terminal-server password'.");
        }
    }

    private void parseShells(Object v) {
        shells.clear();
        if (!(v instanceof List)) return;
        for (Object o : (List<?>) v) {
            Map<String, Object> s = Store.asMap(o);
            String id = Json.str(s, "id", null);
            if (id != null) shells.add(new Shell(id, Json.str(s, "name", id), Json.str(s, "path", "")));
        }
    }

    private void becameReady(Map<String, Object> m) {
        if (openTimeout != null) poster.cancel(openTimeout);
        ready = true;
        permission = Json.str(m, "perm", "full");
        parseShells(m.get("shells"));
        defaultShell = Json.str(m, "defaultShell", "");
        if (target != null && target.serverId != null) {
            String id = target.serverId;
            if (newPin != null) store.setPin(id, newPin);
            String token = Json.str(m, "token", null);
            if (token != null) store.setToken(id, token);
            store.touch(id);
            Store.Computer c = target.savedId == null ? null : store.computer(target.savedId);
            if (c != null && !id.equals(c.serverId)) { c.serverId = id; store.saveComputers(); }
        }
        setState(State.READY, null);
        if ("readonly".equals(permission)) notify("Read-only access: you can watch terminals that are already open (menu › Watch).", false);
        else openTab("");
    }

    private static List<Object> list(Object... v) {
        List<Object> l = new ArrayList<>();
        for (Object o : v) l.add(o);
        return l;
    }
}
