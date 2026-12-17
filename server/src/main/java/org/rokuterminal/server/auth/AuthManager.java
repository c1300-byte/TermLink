/*
 * Roku Terminal host server
 * Copyright (C) 2026 Roku Terminal contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.rokuterminal.server.auth;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Logger;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.rokuterminal.server.util.Json;
import org.rokuterminal.server.util.Log;

/**
 * Authentication Manager.
 *  - Remote pairing password: generated at every server start, regenerable.
 *  - Pairing: the TV proves knowledge of the password with HMAC-SHA256 over a
 *    server nonce (the password itself is never sent) and receives a random
 *    256-bit device token.
 *  - Later connections: HMAC-SHA256(token, nonce) proof; the token is never sent again.
 *  - Device registry (devices.json, owner-only permissions): revoke / block.
 *  - Failed attempts: temporary per-address blocking.
 */
public final class AuthManager {
    private static final Logger LOG = Log.get("auth");
    private static final String ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"; // no 0/O/1/I

    public static final class Device {
        public String id, name = "Roku", model = "", token, permission = "", lastIp = "";
        public boolean blocked;
        public long created, lastSeen;

        Map<String, Object> toJson() {
            return Json.map("id", id, "name", name, "model", model, "token", token, "permission", permission,
                    "blocked", blocked, "created", created, "lastSeen", lastSeen, "lastIp", lastIp);
        }

        static Device fromJson(Map<String, Object> m) {
            Device d = new Device();
            d.id = Json.str(m, "id", "");
            d.name = Json.str(m, "name", "Roku");
            d.model = Json.str(m, "model", "");
            d.token = (String) m.get("token");
            d.permission = Json.str(m, "permission", "");
            d.blocked = Json.bool(m, "blocked", false);
            d.created = Json.num(m, "created", 0);
            d.lastSeen = Json.num(m, "lastSeen", 0);
            d.lastIp = Json.str(m, "lastIp", "");
            return d;
        }

        public boolean paired() { return token != null; }
    }

    private static final class Failures { int count; long blockedUntil; int strikes; }

    private final Path file;
    private final Map<String, Device> devices = new LinkedHashMap<>();
    private final Map<String, Failures> failures = new ConcurrentHashMap<>();
    private final SecureRandom rng = new SecureRandom();
    private final int maxFailures;
    private final long blockMs;
    private volatile String password;

    public AuthManager(Path home, int maxFailures, int blockMinutes) throws IOException {
        this.file = home.resolve("devices.json");
        this.maxFailures = Math.max(1, maxFailures);
        this.blockMs = Math.max(1, blockMinutes) * 60_000L;
        load();
        regeneratePassword();
    }

    // ------------------------------------------------------------------ password

    public String password() { return password; }

    public synchronized String regeneratePassword() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 16; i++) {
            if (i > 0 && i % 4 == 0) sb.append('-');
            sb.append(ALPHABET.charAt(rng.nextInt(ALPHABET.length())));
        }
        password = sb.toString();
        return password;
    }

    /** Password normalised for HMAC: upper case, separators removed (typing on a TV is hard). */
    private static String norm(String pw) { return pw.replace("-", "").replace(" ", "").toUpperCase(java.util.Locale.ROOT); }

    // ------------------------------------------------------------------ crypto helpers

    public static String hmacHex(String key, String msg) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return TlsManager.hex(mac.doFinal(msg.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private static boolean eq(String a, String b) {
        if (a == null || b == null) return false;
        return MessageDigest.isEqual(a.toLowerCase().getBytes(StandardCharsets.US_ASCII), b.toLowerCase().getBytes(StandardCharsets.US_ASCII));
    }

    public String nonce() {
        byte[] b = new byte[16];
        rng.nextBytes(b);
        return TlsManager.hex(b);
    }

    /** Lets a TV verify the CA certificate it received using the pairing password (remote first contact). */
    public String caMac(String nonce, String fingerprint) {
        return hmacHex(norm(password), "ca|" + nonce + "|" + fingerprint);
    }

    // ------------------------------------------------------------------ rate limiting

    /** @return milliseconds the address is still blocked, or 0 */
    public long blockedFor(String ip) {
        Failures f = failures.get(ip);
        if (f == null) return 0;
        long left = f.blockedUntil - System.currentTimeMillis();
        return Math.max(0, left);
    }

    private void fail(String ip) {
        Failures f = failures.computeIfAbsent(ip, k -> new Failures());
        synchronized (f) {
            f.count++;
            if (f.count >= maxFailures) {
                f.strikes++;
                long ms = blockMs * (1L << Math.min(5, f.strikes - 1)); // doubles on repeat offences
                f.blockedUntil = System.currentTimeMillis() + ms;
                f.count = 0;
                LOG.warning("Blocking " + ip + " for " + (ms / 60000) + " minute(s) after repeated failed authentication");
            }
        }
    }

    // ------------------------------------------------------------------ verification

    public enum Result { OK, BAD_PROOF, BLOCKED, UNKNOWN_DEVICE, REVOKED }

    public synchronized Result verifyToken(String deviceId, String nonce, String proof, String ip) {
        if (blockedFor(ip) > 0) return Result.BLOCKED;
        Device d = devices.get(deviceId);
        if (d == null || d.token == null) { fail(ip); return Result.UNKNOWN_DEVICE; }
        if (d.blocked) return Result.REVOKED;
        if (!eq(hmacHex(d.token, "auth|" + nonce + "|" + deviceId), proof)) { fail(ip); return Result.BAD_PROOF; }
        failures.remove(ip);
        return Result.OK;
    }

    /** Verifies a pairing proof; on success returns a new device token, else null. */
    public synchronized String pair(String deviceId, String name, String model, String nonce, String proof, String ip, Result[] result) {
        if (blockedFor(ip) > 0) { result[0] = Result.BLOCKED; return null; }
        Device existing = devices.get(deviceId);
        if (existing != null && existing.blocked) { result[0] = Result.REVOKED; return null; }
        if (!eq(hmacHex(norm(password), "pair|" + nonce + "|" + deviceId), proof)) {
            fail(ip);
            result[0] = blockedFor(ip) > 0 ? Result.BLOCKED : Result.BAD_PROOF;
            return null;
        }
        failures.remove(ip);
        byte[] t = new byte[32];
        rng.nextBytes(t);
        Device d = existing != null ? existing : new Device();
        d.id = deviceId;
        d.name = name;
        d.model = model;
        d.token = TlsManager.hex(t);
        d.created = System.currentTimeMillis();
        devices.put(deviceId, d);
        save();
        LOG.info("Paired device " + name + " (" + deviceId + ") from " + ip);
        result[0] = Result.OK;
        return d.token;
    }

    // ------------------------------------------------------------------ registry

    public synchronized Device device(String id) { return devices.get(id); }

    /** Records a device seen on a local (no-password) connection so it appears in device management. */
    public synchronized Device touch(String id, String name, String model, String ip) {
        Device d = devices.get(id);
        if (d == null) { d = new Device(); d.id = id; d.created = System.currentTimeMillis(); devices.put(id, d); }
        d.name = name; d.model = model; d.lastIp = ip; d.lastSeen = System.currentTimeMillis();
        save();
        return d;
    }

    public synchronized List<Device> list() { return new ArrayList<>(devices.values()); }

    /** Revokes pairing (token) and blocks the device until unblocked. */
    public synchronized boolean revoke(String idOrPrefix) {
        Device d = find(idOrPrefix);
        if (d == null) return false;
        d.token = null;
        d.blocked = true;
        save();
        LOG.info("Revoked access for device " + d.name + " (" + d.id + ")");
        return true;
    }

    public synchronized boolean unblock(String idOrPrefix) {
        Device d = find(idOrPrefix);
        if (d == null) return false;
        d.blocked = false;
        save();
        return true;
    }

    public synchronized boolean forget(String idOrPrefix) {
        Device d = find(idOrPrefix);
        if (d == null) return false;
        devices.remove(d.id);
        save();
        return true;
    }

    public synchronized Device find(String idOrPrefix) {
        if (idOrPrefix == null || idOrPrefix.isEmpty()) return null;
        if (devices.containsKey(idOrPrefix)) return devices.get(idOrPrefix);
        Device hit = null;
        for (Device d : devices.values()) {
            if (d.id.startsWith(idOrPrefix) || d.name.equalsIgnoreCase(idOrPrefix)) {
                if (hit != null) return null; // ambiguous
                hit = d;
            }
        }
        return hit;
    }

    @SuppressWarnings("unchecked")
    private void load() throws IOException {
        if (!Files.exists(file)) return;
        try {
            Map<String, Object> root = Json.parseObject(new String(Files.readAllBytes(file), StandardCharsets.UTF_8));
            for (Object o : Json.arr(root, "devices")) {
                if (o instanceof Map) {
                    Device d = Device.fromJson((Map<String, Object>) o);
                    if (!d.id.isEmpty()) devices.put(d.id, d);
                }
            }
        } catch (IllegalArgumentException e) {
            Path bad = file.resolveSibling("devices.json.corrupt");
            Files.move(file, bad, StandardCopyOption.REPLACE_EXISTING);
            LOG.severe("devices.json was unreadable (" + e.getMessage() + "); moved to " + bad + ". Paired TVs must pair again.");
        }
    }

    private void save() {
        try {
            List<Object> arr = new ArrayList<>();
            for (Device d : devices.values()) arr.add(d.toJson());
            Path tmp = file.resolveSibling("devices.json.tmp");
            Files.write(tmp, Json.write(Json.map("version", 1, "devices", arr)).getBytes(StandardCharsets.UTF_8));
            TlsManager.restrict(tmp);
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            LOG.severe("Cannot save device registry " + file + ": " + e.getMessage());
        }
    }
}
