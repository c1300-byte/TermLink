/*
 * Roku Terminal host server
 * Copyright (C) 2026 Roku Terminal contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.rokuterminal.server;

import java.io.IOException;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Logger;

import org.rokuterminal.server.admin.AdminServer;
import org.rokuterminal.server.auth.AuthManager;
import org.rokuterminal.server.auth.TlsManager;
import org.rokuterminal.server.config.ServerConfig;
import org.rokuterminal.server.discovery.DiscoveryService;
import org.rokuterminal.server.net.Connection;
import org.rokuterminal.server.net.NetworkManager;
import org.rokuterminal.server.pty.PtyProcess;
import org.rokuterminal.server.session.ClientSession;
import org.rokuterminal.server.session.TerminalSession;
import org.rokuterminal.server.shell.ShellManager;
import org.rokuterminal.server.util.Json;
import org.rokuterminal.server.util.Log;
import org.rokuterminal.server.util.NetUtil;

/** Server lifecycle and shared state (Session Manager). */
public final class ServerCore implements NetworkManager.Acceptor {
    private static final Logger LOG = Log.get("core");

    public static final class LimitException extends Exception {
        public LimitException(String m) { super(m); }
    }

    private final ServerConfig cfg;
    private AuthManager auth;
    private TlsManager tls;
    private ShellManager shells;
    private NetworkManager network;
    private DiscoveryService discovery;
    private AdminServer admin;
    private Path helper;
    private final Map<Integer, TerminalSession> sessions = new ConcurrentHashMap<>();
    private final List<ClientSession> clients = new CopyOnWriteArrayList<>();
    private final AtomicInteger nextSid = new AtomicInteger(1);
    private final Map<String, Object> state = new HashMap<>();
    private String serverId;
    private volatile boolean stopping;
    private final long startedAt = System.currentTimeMillis();
    private long readyMs;

    public ServerCore(ServerConfig cfg) { this.cfg = cfg; }

    public ServerConfig config() { return cfg; }
    public AuthManager auth() { return auth; }
    public ShellManager shells() { return shells; }
    public int frameIntervalMs() { return Math.max(5, cfg.integer("sessions.frame_interval_ms", 33)); }

    /** Starts every component; advertises on the network only once everything is ready. */
    public void start() throws Exception {
        long t0 = System.nanoTime();
        loadState();
        auth = new AuthManager(cfg.home(), cfg.integer("security.max_failed_attempts", 5), cfg.integer("security.block_minutes", 10));
        shells = new ShellManager(cfg.bool("sessions.login_shell", true), cfg.list("sessions.extra_shells"));
        if (shells.isEmpty()) throw new IOException("No usable shell was found on this computer.");
        helper = PtyProcess.locateHelper(cfg.str("pty.helper", ""), cfg.home().resolve("native"));
        LOG.info("PTY helper: " + helper);
        int tlsPort = cfg.port("network.tls_port", 47622);
        boolean useTls = tlsPort > 0 && cfg.encryption() != ServerConfig.Encryption.DISABLED;
        if (useTls) {
            tls = new TlsManager(cfg.home(), cfg.serverName(), cfg.list("security.tls_extra_names"));
            tls.init();
        } else {
            LOG.warning("ENCRYPTION IS DISABLED (security.encryption=disabled). Everything typed and displayed travels "
                    + "over the network in clear text.");
        }
        network = new NetworkManager(this, () -> tls.context());
        network.start(cfg.str("network.bind_address", "0.0.0.0"), cfg.port("network.plain_port", 47621), useTls ? tlsPort : 0);
        admin = new AdminServer(this, cfg.home(), cfg.port("network.admin_port", 47623));
        admin.start();
        if (cfg.bool("network.discovery_enabled", true) && cfg.localAllowed()) {
            discovery = new DiscoveryService(cfg.port("network.discovery_port", 47620),
                    cfg.integer("network.announce_interval_seconds", 30), this::info);
            discovery.start(); // only now: the server is fully ready
        }
        readyMs = (System.nanoTime() - t0) / 1_000_000;
        Thread maint = new Thread(this::maintenance, "maintenance");
        maint.setDaemon(true);
        maint.start();
    }

    public long readyMillis() { return readyMs; }

    private void maintenance() {
        while (!stopping) {
            try { Thread.sleep(30_000); } catch (InterruptedException e) { return; }
            if (tls != null) {
                try {
                    if (tls.refreshIfNeeded()) network.reloadTls(cfg.port("network.tls_port", 47622), cfg.str("network.bind_address", "0.0.0.0"));
                } catch (Exception e) {
                    LOG.warning("TLS certificate refresh failed: " + e.getMessage());
                }
            }
        }
    }

    public void stop() {
        if (stopping) return;
        stopping = true;
        LOG.info("Shutting down");
        if (discovery != null) discovery.stop();
        for (ClientSession c : clients) c.kick("The computer's Roku Terminal server is shutting down.");
        List<Thread> ts = new ArrayList<>();
        long hup = cfg.integer("shutdown.hangup_timeout_ms", 5000), term = cfg.integer("shutdown.terminate_timeout_ms", 3000);
        for (TerminalSession s : sessions.values()) {
            Thread t = new Thread(() -> s.closeGracefully(hup, term), "shutdown-" + s.id);
            t.start();
            ts.add(t);
        }
        for (Thread t : ts) { try { t.join(hup + term + 4000); } catch (InterruptedException ignored) { } }
        if (network != null) network.stop();
        if (admin != null) admin.stop();
        LOG.info("Stopped");
    }

    // ------------------------------------------------------------------ Acceptor

    @Override public boolean allowed(InetAddress a) {
        List<String> allow = cfg.list("network.allowed_clients");
        if (allow.isEmpty() || a.isLoopbackAddress()) return true;
        for (String c : allow) if (NetUtil.inCidr(a, c)) return true;
        return false;
    }

    @Override public void accept(Connection c) {
        if (stopping) { c.close("server shutting down"); return; }
        new ClientSession(this, c);
    }

    public boolean isLocal(InetAddress a) {
        List<String> nets = cfg.list("network.local_networks");
        if (nets.isEmpty()) nets = List.of("auto");
        return NetUtil.isLocal(a, nets);
    }

    @Override public Map<String, Object> info() {
        Map<String, Object> m = Json.map("t", "info", "id", serverId, "name", cfg.serverName(),
                "os", System.getProperty("os.name") + " " + System.getProperty("os.version"),
                "version", Version.APP, "proto", new int[]{Version.PROTOCOL_MAJOR, Version.PROTOCOL_MINOR},
                "tcp", cfg.port("network.plain_port", 47621),
                "tls", tls == null ? 0 : cfg.port("network.tls_port", 47622),
                "enc", cfg.encryption().name().toLowerCase(Locale.ROOT),
                "remote", cfg.remoteAllowed(),
                "addrs", NetUtil.addressStrings());
        if (tls != null) m.put("fp", tls.caFingerprint());
        return m;
    }

    @Override public Map<String, Object> caInfo(String nonce) {
        if (tls == null) return Json.map("t", "ca", "error", "TLS is disabled on this server");
        Map<String, Object> m = Json.map("t", "ca", "pem", tls.caPem(), "fp", tls.caFingerprint());
        if (nonce != null && nonce.matches("[0-9A-Za-z]{8,64}") && cfg.remoteAllowed()) m.put("mac", auth.caMac(nonce, tls.caFingerprint()));
        return m;
    }

    // ------------------------------------------------------------------ sessions

    public synchronized TerminalSession openSession(ShellManager.Shell sh, int cols, int rows, int scrollback, ClientSession owner)
            throws IOException, LimitException {
        int max = cfg.integer("sessions.max", 8);
        if (sessions.size() >= max) {
            throw new LimitException("The computer allows at most " + max + " terminals at once (sessions.max). Close a tab first.");
        }
        Map<String, String> env = new HashMap<>(System.getenv());
        env.keySet().removeIf(k -> k.startsWith("RTPTY_") || k.equals("JAVA_TOOL_OPTIONS") || k.equals("_JAVA_OPTIONS"));
        if (!PtyProcess.isWindows()) {
            env.put("TERM", "xterm-256color");
            env.put("COLORTERM", "truecolor");
            if (!env.containsKey("LANG") && !env.containsKey("LC_ALL")) env.put("LANG", "C.UTF-8");
            env.remove("COLUMNS");
            env.remove("LINES");
        }
        env.put("ROKU_TERMINAL", Version.APP);
        String cwd = cfg.str("sessions.start_directory", System.getProperty("user.home"));
        if (!Files.isDirectory(Paths.get(cwd))) cwd = System.getProperty("user.home");
        int sid = nextSid.getAndIncrement();
        int maxScroll = cfg.integer("sessions.scrollback_lines", 2000);
        int lines = scrollback < 0 ? maxScroll : Math.min(scrollback, maxScroll);
        TerminalSession s = TerminalSession.start(sid, sh, helper, env, cwd, cols, rows, lines, owner);
        sessions.put(sid, s);
        return s;
    }

    public void sessionClosed(TerminalSession s) { sessions.remove(s.id); }

    public TerminalSession findSession(int id) { return sessions.get(id); }

    public List<Object> sessionList() {
        List<Object> out = new ArrayList<>();
        for (TerminalSession s : sessions.values()) {
            String owner = s.owner() instanceof ClientSession ? ((ClientSession) s.owner()).deviceName() : "?";
            out.add(Json.map("s", s.id, "shell", s.shell.name, "title", s.terminal().title(), "owner", owner,
                    "cols", s.terminal().cols(), "rows", s.terminal().rows()));
        }
        return out;
    }

    public int sessionCount() { return sessions.size(); }

    // ------------------------------------------------------------------ clients

    public void clientReady(ClientSession c) {
        int max = cfg.integer("security.max_clients", 4);
        long n = clients.stream().filter(ClientSession::ready).count();
        clients.add(c);
        if (n >= max) c.kick("Too many TVs are connected to this computer (security.max_clients=" + max + ").");
    }

    public void clientGone(ClientSession c) { clients.remove(c); }

    public List<ClientSession> clients() { return new ArrayList<>(clients); }

    /** Host clipboard -> every connected TV (one-way, see docs/USER_GUIDE.md). */
    public int pushClipboard(String text) {
        int max = cfg.integer("clipboard.max_bytes", 65536);
        if (text.length() > max) text = text.substring(0, max);
        int n = 0;
        for (ClientSession c : clients) if (c.ready()) { c.clipboard(text); n++; }
        return n;
    }

    /** Disconnects every connection of a device (used when access is revoked). */
    public int kickDevice(String deviceId, String why) {
        int n = 0;
        for (ClientSession c : clients) if (c.deviceId().equals(deviceId)) { c.kick(why); n++; }
        return n;
    }

    // ------------------------------------------------------------------ remembered state

    public String defaultShellId() {
        ShellManager.Shell s = shells.defaultShell(cfg.str("sessions.default_shell", ""), (String) state.get("defaultShell"));
        return s == null ? "" : s.id;
    }

    public synchronized void rememberShell(String id) {
        if (shells.get(id) == null) return;
        state.put("defaultShell", id);
        saveState();
    }

    public String serverId() { return serverId; }
    public long uptimeMs() { return System.currentTimeMillis() - startedAt; }
    public String caFingerprint() { return tls == null ? "" : tls.caFingerprint(); }

    private void loadState() {
        Path f = cfg.home().resolve("state.json");
        try {
            if (Files.exists(f)) state.putAll(Json.parseObject(new String(Files.readAllBytes(f), StandardCharsets.UTF_8)));
        } catch (IOException | IllegalArgumentException e) {
            LOG.warning("Ignoring unreadable state.json: " + e.getMessage());
        }
        serverId = (String) state.get("serverId");
        if (serverId == null) { serverId = UUID.randomUUID().toString(); state.put("serverId", serverId); saveState(); }
    }

    private void saveState() {
        try { Files.write(cfg.home().resolve("state.json"), Json.write(state).getBytes(StandardCharsets.UTF_8)); }
        catch (IOException e) { LOG.warning("Cannot save state.json: " + e.getMessage()); }
    }
}
