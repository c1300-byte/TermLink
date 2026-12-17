/*
 * Roku Terminal host server
 * Copyright (C) 2026 Roku Terminal contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.rokuterminal.server.admin;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.logging.Logger;

import org.rokuterminal.server.ServerCore;
import org.rokuterminal.server.Version;
import org.rokuterminal.server.auth.AuthManager;
import org.rokuterminal.server.auth.TlsManager;
import org.rokuterminal.server.session.ClientSession;
import org.rokuterminal.server.util.Json;
import org.rokuterminal.server.util.Log;

/**
 * Loopback-only administration endpoint used by the command line tool
 * ("roku-terminal-server status | password | devices | revoke | clip ...").
 * Requests must carry the secret from admin.token, which only the server's
 * user account can read.
 */
public final class AdminServer {
    private static final Logger LOG = Log.get("admin");

    private final ServerCore core;
    private final Path tokenFile;
    private final int port;
    private String token;
    private ServerSocket ss;

    public AdminServer(ServerCore core, Path home, int port) {
        this.core = core;
        this.tokenFile = home.resolve("admin.token");
        this.port = port;
    }

    public void start() throws IOException {
        if (port <= 0) return;
        byte[] r = new byte[24];
        new SecureRandom().nextBytes(r);
        token = TlsManager.hex(r);
        ss = new ServerSocket();
        ss.setReuseAddress(true);
        try {
            ss.bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), port), 10);
        } catch (IOException e) {
            LOG.warning("Admin interface disabled: cannot use 127.0.0.1:" + port + " (" + e.getMessage() + ")");
            ss = null;
            return;
        }
        Files.write(tokenFile, (port + " " + token).getBytes(StandardCharsets.US_ASCII));
        restrict(tokenFile);
        Thread t = new Thread(this::loop, "admin");
        t.setDaemon(true);
        t.start();
    }

    private static void restrict(Path p) {
        try {
            if (Files.getFileStore(p).supportsFileAttributeView("posix"))
                Files.setPosixFilePermissions(p, java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"));
        } catch (IOException | UnsupportedOperationException ignored) { }
    }

    public void stop() {
        try { if (ss != null) ss.close(); } catch (IOException ignored) { }
        try { Files.deleteIfExists(tokenFile); } catch (IOException ignored) { }
    }

    private void loop() {
        while (ss != null && !ss.isClosed()) {
            try (Socket s = ss.accept()) {
                s.setSoTimeout(5000);
                BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
                String line = in.readLine();
                Map<String, Object> resp;
                try {
                    resp = handle(Json.parseObject(line == null ? "{}" : line));
                } catch (IllegalArgumentException e) {
                    resp = Json.map("ok", false, "error", "bad request");
                }
                OutputStream out = s.getOutputStream();
                out.write((Json.write(resp) + "\n").getBytes(StandardCharsets.UTF_8));
                out.flush();
            } catch (IOException e) {
                if (ss != null && !ss.isClosed()) LOG.fine("admin: " + e.getMessage());
            }
        }
    }

    private Map<String, Object> handle(Map<String, Object> req) {
        String given = Json.str(req, "token", "");
        if (!MessageDigest.isEqual(given.getBytes(StandardCharsets.US_ASCII), token.getBytes(StandardCharsets.US_ASCII)))
            return Json.map("ok", false, "error", "invalid admin token");
        String cmd = Json.str(req, "cmd", "");
        String arg = Json.str(req, "arg", "");
        AuthManager auth = core.auth();
        switch (cmd) {
            case "status": {
                List<Object> cl = new ArrayList<>();
                for (ClientSession c : core.clients())
                    cl.add(Json.map("device", c.deviceName(), "id", c.deviceId(), "ip", c.address(), "transport", c.transport(),
                            "local", c.isLocal(), "status", c.ready() ? "connected" : "connecting", "terminals", c.sessionCount()));
                return Json.map("ok", true, "version", Version.APP, "name", core.config().serverName(), "id", core.serverId(),
                        "uptimeSec", core.uptimeMs() / 1000, "sessions", core.sessionCount(), "clients", cl,
                        "config", core.config().file().toString(), "fingerprint", core.caFingerprint(),
                        "encryption", core.config().encryption().name().toLowerCase(),
                        "heapUsedMb", (Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()) / (1024 * 1024));
            }
            case "password":
                return Json.map("ok", true, "password", auth.password());
            case "regenerate":
                return Json.map("ok", true, "password", auth.regeneratePassword(),
                        "note", "The old password no longer works for new pairings. Already paired TVs keep working.");
            case "devices": {
                List<Object> ds = new ArrayList<>();
                for (AuthManager.Device d : auth.list()) {
                    boolean online = core.clients().stream().anyMatch(c -> c.deviceId().equals(d.id) && c.ready());
                    ds.add(Json.map("id", d.id, "name", d.name, "model", d.model, "ip", d.lastIp, "paired", d.paired(),
                            "blocked", d.blocked, "online", online, "lastSeen", d.lastSeen, "permission", d.permission));
                }
                return Json.map("ok", true, "devices", ds);
            }
            case "revoke": {
                AuthManager.Device d = auth.find(arg);
                if (d == null) return Json.map("ok", false, "error", "no single device matches '" + arg + "'");
                auth.revoke(d.id);
                int n = core.kickDevice(d.id, "Access for this TV was revoked on the computer.");
                return Json.map("ok", true, "message", "Revoked " + d.name + " (" + d.id + "); disconnected " + n + " connection(s)");
            }
            case "unblock": {
                AuthManager.Device d = auth.find(arg);
                if (d == null || !auth.unblock(d.id)) return Json.map("ok", false, "error", "no single device matches '" + arg + "'");
                return Json.map("ok", true, "message", "Unblocked " + d.name + ". Remote TVs must pair again.");
            }
            case "forget": {
                AuthManager.Device d = auth.find(arg);
                if (d == null) return Json.map("ok", false, "error", "no single device matches '" + arg + "'");
                core.kickDevice(d.id, "This TV was removed on the computer.");
                auth.forget(d.id);
                return Json.map("ok", true, "message", "Forgot " + d.name);
            }
            case "clip": {
                int n = core.pushClipboard(arg);
                return Json.map("ok", true, "message", "Sent " + arg.length() + " characters to " + n + " connected TV(s)");
            }
            case "shutdown": {
                Thread t = new Thread(() -> {
                    try { Thread.sleep(200); } catch (InterruptedException ignored) { }
                    System.exit(0); // runs the shutdown hook: graceful terminal close, discovery "gone"
                }, "admin-shutdown");
                t.start();
                return Json.map("ok", true, "message", "Server is shutting down (terminals get a hang-up signal first)");
            }
            default:
                return Json.map("ok", false, "error", "unknown command '" + cmd + "'");
        }
    }
}
