/*
 * Roku Terminal host server
 * Copyright (C) 2026 Roku Terminal contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.rokuterminal.server;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Map;

import org.rokuterminal.server.config.ServerConfig;
import org.rokuterminal.server.shell.ShellManager;
import org.rokuterminal.server.util.Json;
import org.rokuterminal.server.util.Log;
import org.rokuterminal.server.util.NetUtil;

/** Command line entry point: runs the server or talks to a running one. */
public final class Main {
    private Main() {}

    private static final String USAGE = String.join("\n",
        "Roku Terminal host server " + Version.APP + "  (GPL-3.0-or-later)",
        "",
        "Usage: roku-terminal-server [--home DIR] [--config FILE] <command>",
        "",
        "  run                 Start the server in the foreground (default)",
        "  stop                Stop the running server gracefully",
        "  status              Show the running server, connected TVs and terminals",
        "  password            Show the remote pairing password",
        "  password --regenerate   Create a new pairing password (old one stops working for new pairings)",
        "  devices             List known TVs (paired, blocked, online)",
        "  revoke <device>     Revoke a TV's access immediately and disconnect it",
        "  unblock <device>    Allow a revoked TV again (remote TVs must pair again)",
        "  forget <device>     Remove a TV from the list",
        "  clip <text...>      Send text to the TV clipboard (host -> TV)",
        "  clip -              Send standard input to the TV clipboard (e.g. xclip -o | ... clip -)",
        "  clip --system       Send this computer's clipboard to the TV",
        "  shells              List detected shells",
        "  config-path         Print the configuration file location",
        "  version             Print the version",
        "",
        "Environment: ROKU_TERMINAL_HOME overrides the configuration/data directory.");

    public static void main(String[] args) {
        Path home = null, configFile = null;
        List<String> rest = new ArrayList<>();
        for (int i = 0; i < args.length; i++) {
            if (args[i].equals("--home") && i + 1 < args.length) home = Paths.get(args[++i]);
            else if (args[i].equals("--config") && i + 1 < args.length) configFile = Paths.get(args[++i]);
            else rest.add(args[i]);
        }
        if (home == null) home = ServerConfig.defaultHome();
        String cmd = rest.isEmpty() ? "run" : rest.get(0);
        try {
            switch (cmd) {
                case "run": run(home, configFile); return;
                case "help": case "--help": case "-h": System.out.println(USAGE); return;
                case "version": case "--version": System.out.println(Version.APP + " (protocol " + Version.PROTOCOL_MAJOR + "." + Version.PROTOCOL_MINOR + ")"); return;
                case "config-path": System.out.println(configFile != null ? configFile : home.resolve("server.conf")); return;
                case "shells": {
                    ServerConfig cfg = ServerConfig.load(home, configFile);
                    ShellManager sm = new ShellManager(cfg.bool("sessions.login_shell", true), cfg.list("sessions.extra_shells"));
                    for (ShellManager.Shell s : sm.list()) System.out.printf("%-12s %-22s %s %s%n", s.id, s.name, s.path, String.join(" ", s.args));
                    return;
                }
                case "status": status(home); return;
                case "stop": System.out.println(admin(home, "shutdown", "").get("message")); return;
                case "password":
                    if (rest.contains("--regenerate")) {
                        Map<String, Object> r = admin(home, "regenerate", "");
                        System.out.println("New remote pairing password: " + r.get("password"));
                        System.out.println(r.get("note"));
                    } else {
                        System.out.println("Remote pairing password: " + admin(home, "password", "").get("password"));
                        System.out.println("(Local-network TVs do not need it. Regenerate with: roku-terminal-server password --regenerate)");
                    }
                    return;
                case "devices": devices(home); return;
                case "revoke": case "unblock": case "forget":
                    if (rest.size() < 2) { System.err.println("Usage: " + cmd + " <device id, id prefix or name>"); System.exit(2); }
                    System.out.println(admin(home, cmd, rest.get(1)).get("message"));
                    return;
                case "clip": clip(home, rest); return;
                default:
                    System.err.println("Unknown command '" + cmd + "'.\n\n" + USAGE);
                    System.exit(2);
            }
        } catch (AdminException e) {
            System.err.println(e.getMessage());
            System.exit(1);
        } catch (IOException e) {
            System.err.println("Error: " + e.getMessage());
            System.exit(1);
        }
    }

    private static void run(Path home, Path configFile) {
        ServerConfig cfg;
        try {
            cfg = ServerConfig.load(home, configFile);
        } catch (IOException e) {
            System.err.println("Cannot read configuration: " + e.getMessage());
            System.exit(78);
            return;
        }
        Log.init(Log.parseLevel(cfg.str("logging.level", "INFO")), home.resolve("logs"), cfg.bool("logging.file", true),
                cfg.integer("logging.max_file_kb", 1024), cfg.integer("logging.file_count", 3));
        for (String w : cfg.warnings()) Log.ROOT.warning(w);
        if (!cfg.errors().isEmpty()) {
            for (String e : cfg.errors()) Log.ROOT.severe("Configuration error: " + e);
            Log.ROOT.severe("Fix " + cfg.file() + " and start again.");
            System.exit(78);
        }
        ServerCore core = new ServerCore(cfg);
        Runtime.getRuntime().addShutdownHook(new Thread(core::stop, "shutdown"));
        try {
            core.start();
        } catch (Exception e) {
            Log.ROOT.severe("Startup failed: " + e.getMessage());
            core.stop();
            System.exit(1);
            return;
        }
        banner(cfg, core);
        try { Thread.currentThread().join(); } catch (InterruptedException ignored) { }
    }

    private static void banner(ServerConfig cfg, ServerCore core) {
        StringBuilder sb = new StringBuilder();
        String line = "=".repeat(68);
        sb.append('\n').append(line).append('\n');
        sb.append(" ROKU TERMINAL SERVER ").append(Version.APP).append("  -  ready in ").append(core.readyMillis()).append(" ms\n");
        sb.append(line).append('\n');
        sb.append(" Computer name : ").append(cfg.serverName()).append('\n');
        sb.append(" Addresses     : ").append(String.join(", ", NetUtil.addressStrings())).append('\n');
        int tls = cfg.port("network.tls_port", 47622), tcp = cfg.port("network.plain_port", 47621);
        sb.append(" Ports         : encrypted ").append(cfg.encryption() == ServerConfig.Encryption.DISABLED ? "off" : String.valueOf(tls))
          .append(", plain ").append(tcp == 0 ? "off" : String.valueOf(tcp))
          .append(", discovery UDP ").append(cfg.port("network.discovery_port", 47620)).append('\n');
        sb.append(" Encryption    : ").append(cfg.encryption().name().toLowerCase()).append('\n');
        if (cfg.encryption() != ServerConfig.Encryption.DISABLED)
            sb.append(" Cert (SHA-256): ").append(core.caFingerprint()).append('\n');
        if (cfg.remoteAllowed()) {
            sb.append(" Remote pairing password: ").append(core.auth().password()).append('\n');
            sb.append("   (only needed for TVs outside your local network; regenerate with 'password --regenerate')\n");
        }
        sb.append(" Shells        : ");
        for (ShellManager.Shell s : core.shells().list()) sb.append(s.id).append(' ');
        sb.append("(default: ").append(core.defaultShellId()).append(")\n");
        sb.append(" Config file   : ").append(cfg.file()).append('\n');
        if (cfg.encryption() == ServerConfig.Encryption.DISABLED)
            sb.append(" WARNING: encryption is disabled. Terminal traffic is readable by anyone on the network.\n");
        sb.append(line).append('\n');
        System.out.print(sb);
        System.out.flush();
    }

    // ------------------------------------------------------------------ admin client

    static final class AdminException extends Exception {
        AdminException(String m) { super(m); }
    }

    private static Map<String, Object> admin(Path home, String cmd, String arg) throws AdminException {
        Path tf = home.resolve("admin.token");
        String[] tok;
        try {
            tok = new String(Files.readAllBytes(tf), StandardCharsets.US_ASCII).trim().split(" ");
        } catch (IOException e) {
            throw new AdminException("The Roku Terminal server does not seem to be running for this user (no " + tf + ").\n"
                    + "Start it with 'roku-terminal-server run' or check the service. If it runs as another user, use --home.");
        }
        try (Socket s = new Socket(InetAddress.getLoopbackAddress(), Integer.parseInt(tok[0]))) {
            s.setSoTimeout(10000);
            OutputStream out = s.getOutputStream();
            out.write((Json.write(Json.map("token", tok[1], "cmd", cmd, "arg", arg)) + "\n").getBytes(StandardCharsets.UTF_8));
            out.flush();
            String resp = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8)).readLine();
            Map<String, Object> m = Json.parseObject(resp);
            if (!Json.bool(m, "ok", false)) throw new AdminException("Server: " + Json.str(m, "error", "request failed"));
            return m;
        } catch (IOException | RuntimeException e) {
            if (e instanceof RuntimeException && e.getCause() instanceof AdminException) throw (AdminException) e.getCause();
            throw new AdminException("Cannot reach the running server: " + e.getMessage());
        }
    }

    private static void status(Path home) throws AdminException {
        Map<String, Object> r = admin(home, "status", "");
        System.out.println("Roku Terminal server " + r.get("version") + " \"" + r.get("name") + "\" - running for " + r.get("uptimeSec") + " s");
        System.out.println("Encryption: " + r.get("encryption") + "   terminals open: " + r.get("sessions") + "   heap used: " + r.get("heapUsedMb") + " MB");
        System.out.println("Config: " + r.get("config"));
        List<Object> cl = Json.arr(r, "clients");
        if (cl.isEmpty()) System.out.println("No TVs connected.");
        for (Object o : cl) {
            @SuppressWarnings("unchecked") Map<String, Object> c = (Map<String, Object>) o;
            System.out.printf("  %-20s %-15s %-10s %-6s %-11s terminals: %s  (%s)%n", c.get("device"), c.get("ip"), c.get("transport"),
                    Json.bool(c, "local", false) ? "local" : "remote", c.get("status"), c.get("terminals"), c.get("id"));
        }
    }

    private static void devices(Path home) throws AdminException {
        Map<String, Object> r = admin(home, "devices", "");
        List<Object> ds = Json.arr(r, "devices");
        if (ds.isEmpty()) { System.out.println("No TVs have connected yet."); return; }
        SimpleDateFormat df = new SimpleDateFormat("yyyy-MM-dd HH:mm");
        System.out.printf("%-38s %-18s %-15s %-8s %-8s %-8s %s%n", "ID", "NAME", "LAST IP", "PAIRED", "BLOCKED", "ONLINE", "LAST SEEN");
        for (Object o : ds) {
            @SuppressWarnings("unchecked") Map<String, Object> d = (Map<String, Object>) o;
            long seen = Json.num(d, "lastSeen", 0);
            System.out.printf("%-38s %-18s %-15s %-8s %-8s %-8s %s%n", d.get("id"), d.get("name"), d.get("ip"), d.get("paired"),
                    d.get("blocked"), d.get("online"), seen == 0 ? "-" : df.format(new Date(seen)));
        }
    }

    private static void clip(Path home, List<String> rest) throws AdminException, IOException {
        String text;
        if (rest.size() >= 2 && rest.get(1).equals("-")) {
            text = new String(System.in.readAllBytes(), StandardCharsets.UTF_8);
        } else if (rest.size() >= 2 && rest.get(1).equals("--system")) {
            text = SystemClipboard.read();
        } else if (rest.size() >= 2) {
            text = String.join(" ", rest.subList(1, rest.size()));
        } else {
            System.err.println("Usage: clip <text> | clip - | clip --system");
            System.exit(2);
            return;
        }
        System.out.println(admin(home, "clip", text).get("message"));
    }
}
