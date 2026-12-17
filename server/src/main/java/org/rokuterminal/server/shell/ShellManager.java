/*
 * Roku Terminal host server
 * Copyright (C) 2026 Roku Terminal contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.rokuterminal.server.shell;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import org.rokuterminal.server.pty.PtyProcess;
import org.rokuterminal.server.util.Json;

/** Shell Manager: detects installed shells and builds their command lines. */
public final class ShellManager {

    public static final class Shell {
        public final String id, name, path;
        public final List<String> args;
        Shell(String id, String name, String path, List<String> args) { this.id = id; this.name = name; this.path = path; this.args = args; }
        public List<String> command() { List<String> c = new ArrayList<>(); c.add(path); c.addAll(args); return c; }
        public Map<String, Object> toJson() { return Json.map("id", id, "name", name, "path", path); }
    }

    private final Map<String, Shell> shells = new LinkedHashMap<>();
    private final boolean login;

    public ShellManager(boolean loginShells, List<String> extra) {
        this.login = loginShells;
        if (PtyProcess.isWindows()) detectWindows(); else detectPosix();
        for (String e : extra) {
            Path p = Paths.get(e);
            if (Files.isExecutable(p)) add(idFor(p), prettyName(idFor(p)), p.toString(), defaultArgs(idFor(p)));
        }
    }

    public List<Shell> list() { return new ArrayList<>(shells.values()); }
    public Shell get(String id) { return id == null ? null : shells.get(id); }
    public boolean isEmpty() { return shells.isEmpty(); }

    /** Default: configured preference, then remembered preference, then $SHELL, then a sensible fallback. */
    public Shell defaultShell(String configured, String remembered) {
        if (get(configured) != null) return get(configured);
        if (get(remembered) != null) return get(remembered);
        if (!PtyProcess.isWindows()) {
            String sh = System.getenv("SHELL");
            if (sh != null) for (Shell s : shells.values()) if (s.path.equals(sh) || s.id.equals(idFor(Paths.get(sh)))) return s;
            if (get("bash") != null) return get("bash");
        } else if (get("powershell") != null) return get("powershell");
        return shells.isEmpty() ? null : shells.values().iterator().next();
    }

    private void detectPosix() {
        Set<String> candidates = new LinkedHashSet<>();
        String[] names = {"bash", "zsh", "fish", "sh", "dash", "ksh", "mksh", "tcsh", "csh", "nu", "elvish", "xonsh", "pwsh"};
        String path = System.getenv().getOrDefault("PATH", "/usr/local/bin:/usr/bin:/bin");
        for (String n : names) {
            for (String dir : (path + ":/usr/local/bin:/usr/bin:/bin").split(":")) {
                Path p = Paths.get(dir, n);
                if (Files.isExecutable(p) && !Files.isDirectory(p)) { candidates.add(p.toString()); break; }
            }
        }
        try {
            for (String l : Files.readAllLines(Paths.get("/etc/shells"), StandardCharsets.UTF_8)) {
                l = l.trim();
                if (!l.isEmpty() && !l.startsWith("#") && Files.isExecutable(Paths.get(l))) candidates.add(l);
            }
        } catch (IOException ignored) { /* /etc/shells is optional */ }
        Set<String> seenReal = new LinkedHashSet<>();
        for (String c : candidates) {
            Path p = Paths.get(c);
            String real;
            try { real = p.toRealPath().toString(); } catch (IOException e) { real = c; }
            String id = idFor(p);
            if (id.equals("rbash") || id.equals("git-shell") || id.equals("nologin") || id.equals("false")) continue;
            if (!seenReal.add(real) || shells.containsKey(id)) continue;
            add(id, prettyName(id), c, defaultArgs(id));
        }
    }

    private void detectWindows() {
        String sysRoot = System.getenv().getOrDefault("SystemRoot", "C:\\Windows");
        Path ps = Paths.get(sysRoot, "System32", "WindowsPowerShell", "v1.0", "powershell.exe");
        if (Files.exists(ps)) add("powershell", "Windows PowerShell", ps.toString(), List.of("-NoLogo"));
        Path pwsh = null;
        for (String base : new String[]{System.getenv("ProgramFiles"), "C:\\Program Files"}) {
            if (base == null) continue;
            Path cand = Paths.get(base, "PowerShell", "7", "pwsh.exe");
            if (Files.exists(cand)) { pwsh = cand; break; }
        }
        if (pwsh == null) pwsh = findOnPath("pwsh.exe");
        if (pwsh != null) add("pwsh", "PowerShell 7", pwsh.toString(), List.of("-NoLogo"));
        String comspec = System.getenv().getOrDefault("ComSpec", sysRoot + "\\System32\\cmd.exe");
        if (Files.exists(Paths.get(comspec))) add("cmd", "Command Prompt", comspec, List.of());
        for (String base : new String[]{System.getenv("ProgramFiles"), "C:\\Program Files"}) {
            if (base == null) continue;
            Path gb = Paths.get(base, "Git", "bin", "bash.exe");
            if (Files.exists(gb)) { add("gitbash", "Git Bash", gb.toString(), List.of("--login", "-i")); break; }
        }
        Path wsl = Paths.get(sysRoot, "System32", "wsl.exe");
        if (Files.exists(wsl)) add("wsl", "WSL (default distribution)", wsl.toString(), List.of());
    }

    private static Path findOnPath(String exe) {
        String path = System.getenv("PATH");
        if (path == null) return null;
        for (String d : path.split(java.io.File.pathSeparator)) {
            Path p = Paths.get(d, exe);
            if (Files.exists(p)) return p;
        }
        return null;
    }

    private void add(String id, String name, String path, List<String> args) {
        shells.putIfAbsent(id, new Shell(id, name, path, args));
    }

    private static String idFor(Path p) {
        String n = p.getFileName().toString().toLowerCase(Locale.ROOT);
        return n.endsWith(".exe") ? n.substring(0, n.length() - 4) : n;
    }

    private List<String> defaultArgs(String id) {
        if (!login) return List.of();
        switch (id) {
            case "bash": case "zsh": case "fish": case "sh": case "dash": case "ksh": case "mksh": return List.of("-l");
            case "tcsh": case "csh": return List.of("-l");
            default: return List.of();
        }
    }

    private static String prettyName(String id) {
        switch (id) {
            case "bash": return "Bash";
            case "zsh": return "Zsh";
            case "fish": return "Fish";
            case "sh": return "POSIX sh";
            case "dash": return "Dash";
            case "ksh": return "KornShell";
            case "mksh": return "MirBSD Korn Shell";
            case "tcsh": return "tcsh";
            case "csh": return "C shell";
            case "nu": return "Nushell";
            case "pwsh": return "PowerShell 7";
            default: return id;
        }
    }
}
