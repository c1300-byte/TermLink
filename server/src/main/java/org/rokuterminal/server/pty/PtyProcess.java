/*
 * Roku Terminal host server
 * Copyright (C) 2026 Roku Terminal contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.rokuterminal.server.pty;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * A program running inside a pseudo-terminal, driven through the native helper
 * (rtpty on Linux, rtconpty.exe on Windows). See native/README.md for why a
 * helper is used instead of a Java binding library.
 */
public final class PtyProcess {
    public static final int SIGHUP = 1, SIGINT = 2, SIGKILL = 9, SIGTERM = 15;

    private final Process process;
    private final OutputStream control;
    private final InputStream output;

    private PtyProcess(Process p) {
        this.process = p;
        this.control = p.getOutputStream();
        this.output = p.getInputStream();
    }

    public static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
    }

    /**
     * Starts {@code command} in a new PTY.
     * @param env complete environment for the program
     */
    public static PtyProcess start(Path helper, List<String> command, Map<String, String> env, String cwd, int cols, int rows)
            throws IOException {
        List<String> argv = new ArrayList<>();
        argv.add(helper.toString());
        argv.add(String.valueOf(cols));
        argv.add(String.valueOf(rows));
        ProcessBuilder pb = new ProcessBuilder();
        pb.environment().clear();
        pb.environment().putAll(env);
        if (isWindows()) {
            pb.environment().put("RTPTY_CMDLINE", windowsCommandLine(command));
            if (cwd != null) pb.environment().put("RTPTY_CWD", cwd);
        } else {
            argv.add(cwd == null ? "-" : cwd);
            argv.addAll(command);
        }
        pb.command(argv);
        pb.redirectError(ProcessBuilder.Redirect.INHERIT);
        if (cwd != null && new File(cwd).isDirectory()) pb.directory(new File(cwd));
        return new PtyProcess(pb.start());
    }

    /** Quotes arguments following the MSVC CommandLineToArgvW rules. */
    static String windowsCommandLine(List<String> args) {
        StringBuilder sb = new StringBuilder();
        for (String a : args) {
            if (sb.length() > 0) sb.append(' ');
            if (!a.isEmpty() && a.chars().noneMatch(c -> c == ' ' || c == '\t' || c == '"')) { sb.append(a); continue; }
            sb.append('"');
            int bs = 0;
            for (char c : a.toCharArray()) {
                if (c == '\\') { bs++; continue; }
                if (c == '"') { sb.append("\\".repeat(bs * 2 + 1)).append('"'); bs = 0; continue; }
                sb.append("\\".repeat(bs)).append(c); bs = 0;
            }
            sb.append("\\".repeat(bs * 2)).append('"');
        }
        return sb.toString();
    }

    public InputStream output() { return output; }

    private synchronized void frame(char type, byte[] payload) throws IOException {
        byte[] hdr = {(byte) type, (byte) (payload.length >>> 24), (byte) (payload.length >>> 16),
                (byte) (payload.length >>> 8), (byte) payload.length};
        control.write(hdr);
        control.write(payload);
        control.flush();
    }

    public void write(byte[] data) throws IOException {
        if (data.length > 0) frame('D', data);
    }

    public void resize(int cols, int rows) throws IOException {
        frame('R', new byte[]{(byte) (cols >> 8), (byte) cols, (byte) (rows >> 8), (byte) rows});
    }

    public void signal(int sig) throws IOException {
        frame('S', new byte[]{(byte) sig});
    }

    public boolean isAlive() { return process.isAlive(); }

    public long pid() { return process.pid(); }

    /** @return exit code, or Integer.MIN_VALUE if still running after the timeout */
    public int waitFor(long millis) throws InterruptedException {
        if (process.waitFor(millis, TimeUnit.MILLISECONDS)) return process.exitValue();
        return Integer.MIN_VALUE;
    }

    /** Closing the control stream makes the helper hang up the program (SIGHUP / console close). */
    public void closeControl() {
        try { control.close(); } catch (IOException ignored) { }
    }

    public void destroyForcibly() {
        process.descendants().forEach(ProcessHandle::destroyForcibly);
        process.destroyForcibly();
    }

    // ------------------------------------------------------------------ helper location

    public static String platformDir() {
        String arch = System.getProperty("os.arch", "").toLowerCase(Locale.ROOT);
        String a = (arch.equals("amd64") || arch.equals("x86_64")) ? "x86_64" : arch;
        return (isWindows() ? "windows-" : "linux-") + a;
    }

    public static String helperName() { return isWindows() ? "rtconpty.exe" : "rtpty"; }

    /**
     * Finds the helper: explicit path, next to the installed jar, or extracted from
     * the jar's resources into {@code cacheDir}.
     */
    public static Path locateHelper(String configured, Path cacheDir) throws IOException {
        if (configured != null && !configured.isBlank()) {
            Path p = Paths.get(configured);
            if (!Files.isExecutable(p)) throw new IOException("pty.helper '" + configured + "' is not an executable file");
            return p;
        }
        String env = System.getenv("ROKU_TERMINAL_PTY_HELPER");
        if (env != null && Files.isExecutable(Paths.get(env))) return Paths.get(env);
        try {
            Path jar = Paths.get(PtyProcess.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            Path dir = Files.isDirectory(jar) ? jar : jar.getParent();
            for (Path cand : new Path[]{dir.resolve("native").resolve(platformDir()).resolve(helperName()),
                    dir.resolve(helperName())}) {
                if (Files.isRegularFile(cand) && Files.isExecutable(cand)) return cand;
            }
        } catch (URISyntaxException | SecurityException | NullPointerException ignored) { }
        String res = "/native/" + platformDir() + "/" + helperName();
        try (InputStream in = PtyProcess.class.getResourceAsStream(res)) {
            if (in == null) {
                throw new IOException("No PTY helper for platform " + platformDir() + " is bundled. "
                        + "Build it with native/build.sh and set pty.helper in server.conf.");
            }
            byte[] data = in.readAllBytes();
            Path dir = cacheDir.resolve(platformDir() + "-" + Integer.toHexString(java.util.Arrays.hashCode(data)));
            Files.createDirectories(dir);
            Path out = dir.resolve(helperName());
            if (!Files.exists(out) || Files.size(out) != data.length) {
                Path tmp = Files.createTempFile(dir, "helper", ".tmp");
                Files.write(tmp, data);
                Files.move(tmp, out, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            }
            if (!isWindows() && !out.toFile().setExecutable(true, true)) {
                throw new IOException("Cannot mark " + out + " executable (is the file system mounted noexec?). "
                        + "Set pty.helper to an executable copy of rtpty.");
            }
            return out;
        }
    }
}
