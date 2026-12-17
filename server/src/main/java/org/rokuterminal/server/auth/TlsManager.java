/*
 * Roku Terminal host server
 * Copyright (C) 2026 Roku Terminal contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.rokuterminal.server.auth;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.cert.Certificate;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.TreeSet;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;

import org.rokuterminal.server.util.Log;
import org.rokuterminal.server.util.NetUtil;

/**
 * Creates and maintains the server's TLS identity using the JDK's own keytool
 * (no custom cryptography, no extra libraries):
 *  - a long-lived private certificate authority (CA) for this server only. The TV
 *    pins this CA certificate after first contact (or after verifying it with the
 *    remote pairing password).
 *  - a server certificate signed by that CA whose subjectAltNames list this
 *    computer's current IP addresses, host name and configured extra names. It is
 *    re-issued automatically when the addresses change; the pin stays valid.
 */
public final class TlsManager {
    private static final Logger LOG = Log.get("tls");

    private final Path dir;
    private final String serverName;
    private final List<String> extraNames;
    private volatile SSLContext context;
    private volatile String caPem;
    private volatile String caFingerprint;
    private String sanKey = "";
    private char[] storePass;

    public TlsManager(Path home, String serverName, List<String> extraNames) {
        this.dir = home.resolve("tls");
        this.serverName = serverName;
        this.extraNames = extraNames;
    }

    public synchronized void init() throws IOException, GeneralSecurityException {
        Files.createDirectories(dir);
        restrict(dir);
        Path passFile = dir.resolve("keystore.pass");
        if (!Files.exists(passFile)) {
            byte[] r = new byte[24];
            new SecureRandom().nextBytes(r);
            Files.write(passFile, Base64.getUrlEncoder().withoutPadding().encodeToString(r).getBytes(StandardCharsets.US_ASCII));
            restrict(passFile);
        }
        storePass = new String(Files.readAllBytes(passFile), StandardCharsets.US_ASCII).trim().toCharArray();
        Path ca = dir.resolve("ca.p12");
        if (!Files.exists(ca)) {
            LOG.info("Creating this server's private certificate authority (one-time)");
            String cn = "Roku Terminal CA " + serverName.replaceAll("[,=+\"\\\\<>;]", " ");
            keytool("-genkeypair", "-alias", "ca", "-keyalg", "RSA", "-keysize", "2048", "-validity", "7300",
                    "-dname", "CN=" + cn, "-ext", "bc:c=ca:true", "-ext", "KeyUsage=keyCertSign,cRLSign",
                    "-keystore", ca.toString(), "-storetype", "PKCS12", "-storepass:file", dir.resolve("keystore.pass").toString());
            restrict(ca);
            Files.deleteIfExists(dir.resolve("server.p12"));
        }
        Path pem = dir.resolve("ca.pem");
        if (!Files.exists(pem)) {
            keytool("-exportcert", "-rfc", "-alias", "ca", "-keystore", ca.toString(), "-storepass:file", dir.resolve("keystore.pass").toString(),
                    "-file", pem.toString());
        }
        caPem = new String(Files.readAllBytes(pem), StandardCharsets.US_ASCII).replace("\r", "").trim() + "\n";
        KeyStore caKs = KeyStore.getInstance("PKCS12");
        try (InputStream in = Files.newInputStream(ca)) { caKs.load(in, storePass); }
        caFingerprint = hex(MessageDigest.getInstance("SHA-256").digest(caKs.getCertificate("ca").getEncoded()));
        refreshIfNeeded();
    }

    /** Re-issues the server certificate if the set of names/addresses changed. Cheap when nothing changed. */
    public synchronized boolean refreshIfNeeded() throws IOException, GeneralSecurityException {
        TreeSet<String> names = new TreeSet<>();
        names.add("dns:localhost");
        names.add("ip:127.0.0.1");
        for (String a : NetUtil.addressStrings()) names.add("ip:" + a);
        String host = serverName.replaceAll("[^A-Za-z0-9.-]", "");
        if (!host.isEmpty()) { names.add("dns:" + host); names.add("dns:" + host + ".local"); }
        for (String e : extraNames) names.add(e.matches("[0-9.]+|.*:.*") ? "ip:" + e : "dns:" + e);
        String key = String.join(",", names);
        Path server = dir.resolve("server.p12");
        Path sanFile = dir.resolve("server.names");
        if (context != null && key.equals(sanKey)) return false;
        if (Files.exists(server) && Files.exists(sanFile)
                && new String(Files.readAllBytes(sanFile), StandardCharsets.UTF_8).equals(key)) {
            sanKey = key;
            context = load(server);
            return true;
        }
        LOG.info("Issuing TLS server certificate for: " + key);
        Path tmp = dir.resolve("server-new.p12");
        Files.deleteIfExists(tmp);
        Path csr = dir.resolve("server.csr"), crt = dir.resolve("server.crt");
        Path ca = dir.resolve("ca.p12");
        keytool("-genkeypair", "-alias", "server", "-keyalg", "RSA", "-keysize", "2048", "-validity", "825",
                "-dname", "CN=" + (host.isEmpty() ? "roku-terminal" : host), "-keystore", tmp.toString(),
                "-storetype", "PKCS12", "-storepass:file", dir.resolve("keystore.pass").toString());
        keytool("-certreq", "-alias", "server", "-keystore", tmp.toString(), "-storepass:file", dir.resolve("keystore.pass").toString(), "-file", csr.toString());
        keytool("-gencert", "-alias", "ca", "-keystore", ca.toString(), "-storepass:file", dir.resolve("keystore.pass").toString(), "-infile", csr.toString(),
                "-outfile", crt.toString(), "-rfc", "-validity", "825", "-ext", "SAN=" + key,
                "-ext", "KeyUsage=digitalSignature,keyEncipherment", "-ext", "EKU=serverAuth");
        keytool("-importcert", "-noprompt", "-alias", "ca", "-file", dir.resolve("ca.pem").toString(),
                "-keystore", tmp.toString(), "-storepass:file", dir.resolve("keystore.pass").toString());
        keytool("-importcert", "-noprompt", "-alias", "server", "-file", crt.toString(),
                "-keystore", tmp.toString(), "-storepass:file", dir.resolve("keystore.pass").toString());
        Files.deleteIfExists(csr);
        Files.deleteIfExists(crt);
        Files.move(tmp, server, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        restrict(server);
        Files.write(sanFile, key.getBytes(StandardCharsets.UTF_8));
        sanKey = key;
        context = load(server);
        return true;
    }

    private SSLContext load(Path server) throws IOException, GeneralSecurityException {
        KeyStore ks = KeyStore.getInstance("PKCS12");
        try (InputStream in = Files.newInputStream(server)) { ks.load(in, storePass); }
        KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        kmf.init(ks, storePass);
        SSLContext ctx = SSLContext.getInstance("TLS");
        ctx.init(kmf.getKeyManagers(), null, new SecureRandom());
        Certificate[] chain = ks.getCertificateChain("server");
        if (chain == null || chain.length < 2) LOG.warning("Server certificate chain is incomplete; TVs may reject it");
        return ctx;
    }

    public SSLContext context() { return context; }
    public String caPem() { return caPem; }
    public String caFingerprint() { return caFingerprint; }

    private static void keytool(String... args) throws IOException {
        String exe = System.getProperty("os.name", "").toLowerCase().contains("win") ? "keytool.exe" : "keytool";
        Path kt = Paths.get(System.getProperty("java.home"), "bin", exe);
        List<String> cmd = new ArrayList<>();
        cmd.add(Files.exists(kt) ? kt.toString() : "keytool");
        for (String a : args) cmd.add(a);
        ProcessBuilder pb = new ProcessBuilder(cmd).redirectErrorStream(true);
        pb.environment().remove("JAVA_TOOL_OPTIONS");
        pb.environment().remove("_JAVA_OPTIONS");
        Process p = pb.start();
        String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        try {
            if (!p.waitFor(60, TimeUnit.SECONDS)) { p.destroyForcibly(); throw new IOException("keytool timed out"); }
        } catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IOException("interrupted"); }
        if (p.exitValue() != 0) throw new IOException("keytool " + args[0] + " failed: " + out.trim());
    }

    static void restrict(Path p) {
        try {
            if (Files.getFileStore(p).supportsFileAttributeView("posix")) {
                Files.setPosixFilePermissions(p, java.nio.file.attribute.PosixFilePermissions.fromString(
                        Files.isDirectory(p) ? "rwx------" : "rw-------"));
            }
        } catch (IOException | UnsupportedOperationException ignored) { }
    }

    public static String hex(byte[] b) {
        StringBuilder sb = new StringBuilder(b.length * 2);
        for (byte x : b) sb.append(String.format("%02x", x));
        return sb.toString();
    }
}
