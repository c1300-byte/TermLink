/*
 * Roku Terminal host server
 * Copyright (C) 2026 Roku Terminal contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.rokuterminal.server.config;

import java.io.IOException;
import java.io.InputStream;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Properties;

/**
 * Configuration Manager. Reads server.conf (Java properties syntax, documented in
 * docs/CONFIGURATION.md). Unknown keys produce warnings, invalid values produce
 * errors that stop startup with an explanation.
 */
public final class ServerConfig {

    public enum Encryption { REQUIRED, PREFERRED, DISABLED }
    public enum Permission { FULL, READONLY, RESTRICTED, NONE }

    private final Properties p = new Properties();
    private final Path home;
    private final Path file;
    private final List<String> warnings = new ArrayList<>();
    private final List<String> errors = new ArrayList<>();

    private static final List<String> KNOWN = Arrays.asList(
        "server.name",
        "network.bind_address", "network.tls_port", "network.plain_port", "network.discovery_port",
        "network.discovery_enabled", "network.announce_interval_seconds", "network.admin_port",
        "network.allowed_connection_methods", "network.allowed_clients", "network.local_networks",
        "security.encryption", "security.local_requires_pairing", "security.max_failed_attempts",
        "security.block_minutes", "security.tls_extra_names", "security.max_clients",
        "access.local_permission", "access.remote_permission", "access.restricted_shells",
        "sessions.max", "sessions.scrollback_lines", "sessions.default_shell", "sessions.login_shell",
        "sessions.start_directory", "sessions.frame_interval_ms", "sessions.extra_shells",
        "shutdown.hangup_timeout_ms", "shutdown.terminate_timeout_ms",
        "clipboard.osc52", "clipboard.max_bytes",
        "logging.level", "logging.file", "logging.max_file_kb", "logging.file_count",
        "pty.helper");

    private ServerConfig(Path home, Path file) {
        this.home = home;
        this.file = file;
    }

    /** Resolves the configuration/data directory. */
    public static Path defaultHome() {
        String env = System.getenv("ROKU_TERMINAL_HOME");
        if (env != null && !env.isBlank()) return Paths.get(env);
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        if (os.contains("win")) {
            String appdata = System.getenv("APPDATA");
            if (appdata != null) return Paths.get(appdata, "RokuTerminal");
            return Paths.get(System.getProperty("user.home"), "AppData", "Roaming", "RokuTerminal");
        }
        String xdg = System.getenv("XDG_CONFIG_HOME");
        if (xdg != null && !xdg.isBlank()) return Paths.get(xdg, "roku-terminal");
        return Paths.get(System.getProperty("user.home"), ".config", "roku-terminal");
    }

    public static ServerConfig load(Path home, Path explicitFile) throws IOException {
        Path f = explicitFile != null ? explicitFile : home.resolve("server.conf");
        Files.createDirectories(home);
        if (!Files.exists(f)) writeDefault(f);
        ServerConfig c = new ServerConfig(home, f);
        try (Reader r = Files.newBufferedReader(f, StandardCharsets.UTF_8)) {
            c.p.load(r);
        }
        c.validate();
        return c;
    }

    public static void writeDefault(Path f) throws IOException {
        try (InputStream in = ServerConfig.class.getResourceAsStream("/default-server.conf")) {
            if (in == null) throw new IOException("default configuration resource missing from the build");
            Files.createDirectories(f.toAbsolutePath().getParent());
            Files.write(f, in.readAllBytes());
        }
    }

    private void validate() {
        for (String k : p.stringPropertyNames()) {
            if (!KNOWN.contains(k)) warnings.add("Unknown configuration key '" + k + "' (ignored)");
        }
        checkPort("network.tls_port", true);
        checkPort("network.plain_port", true);
        checkPort("network.discovery_port", true);
        checkPort("network.admin_port", true);
        try { encryption(); } catch (IllegalArgumentException e) { errors.add(e.getMessage()); }
        try { permission("access.local_permission"); permission("access.remote_permission"); }
        catch (IllegalArgumentException e) { errors.add(e.getMessage()); }
        if (integer("sessions.max", 8) < 1) errors.add("sessions.max must be at least 1");
        if (integer("sessions.scrollback_lines", 2000) < 0) errors.add("sessions.scrollback_lines must be >= 0");
        String m = str("network.allowed_connection_methods", "local,remote").toLowerCase(Locale.ROOT);
        for (String s : m.split(",")) {
            s = s.trim();
            if (!s.isEmpty() && !s.equals("local") && !s.equals("remote"))
                errors.add("network.allowed_connection_methods: unknown method '" + s + "' (use local, remote)");
        }
        if (encryption() == Encryption.DISABLED && port("network.plain_port", 47621) == 0)
            errors.add("Encryption is disabled but network.plain_port is 0: no connection method would be available");
        if (encryption() == Encryption.REQUIRED && port("network.tls_port", 47622) == 0)
            errors.add("security.encryption=required but network.tls_port is 0");
    }

    private void checkPort(String key, boolean zeroAllowed) {
        String v = p.getProperty(key);
        if (v == null || v.isBlank()) return;
        try {
            int n = Integer.parseInt(v.trim());
            if (n < (zeroAllowed ? 0 : 1) || n > 65535) errors.add(key + " must be between 0 and 65535");
        } catch (NumberFormatException e) {
            errors.add(key + " is not a number: '" + v + "'");
        }
    }

    // ---------------------------------------------------------------- accessors

    public Path home() { return home; }
    public Path file() { return file; }
    public List<String> warnings() { return warnings; }
    public List<String> errors() { return errors; }

    public String str(String k, String def) {
        String v = p.getProperty(k);
        return v == null || v.isBlank() ? def : v.trim();
    }

    public int integer(String k, int def) {
        try { return Integer.parseInt(str(k, String.valueOf(def))); }
        catch (NumberFormatException e) { return def; }
    }

    public int port(String k, int def) { return integer(k, def); }

    public boolean bool(String k, boolean def) {
        String v = str(k, String.valueOf(def)).toLowerCase(Locale.ROOT);
        return v.equals("true") || v.equals("yes") || v.equals("on") || v.equals("1");
    }

    public List<String> list(String k) {
        List<String> out = new ArrayList<>();
        for (String s : str(k, "").split(",")) if (!s.isBlank()) out.add(s.trim());
        return out;
    }

    public Encryption encryption() {
        String v = str("security.encryption", "required").toUpperCase(Locale.ROOT);
        try { return Encryption.valueOf(v); }
        catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("security.encryption must be required, preferred or disabled (got '" + v.toLowerCase(Locale.ROOT) + "')");
        }
    }

    public Permission permission(String key) {
        String v = str(key, "full").toUpperCase(Locale.ROOT).replace("-", "");
        try { return Permission.valueOf(v); }
        catch (IllegalArgumentException e) {
            throw new IllegalArgumentException(key + " must be full, readonly, restricted or none");
        }
    }

    public boolean localAllowed() { return str("network.allowed_connection_methods", "local,remote").toLowerCase(Locale.ROOT).contains("local"); }
    public boolean remoteAllowed() { return str("network.allowed_connection_methods", "local,remote").toLowerCase(Locale.ROOT).contains("remote"); }

    public String serverName() {
        String n = str("server.name", "");
        if (!n.isEmpty()) return n;
        try { return java.net.InetAddress.getLocalHost().getHostName(); }
        catch (IOException e) {
            String h = System.getenv("COMPUTERNAME");
            if (h == null) h = System.getenv("HOSTNAME");
            return h != null ? h : "computer";
        }
    }
}
