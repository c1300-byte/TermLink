/*
 * TermLink for Android - certificate fingerprints and pairing proofs
 * Same constructions as the server, the Roku app and the iOS app (docs/NETWORK_PROTOCOL.md).
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.termlink.android.core;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

public final class Crypto {
    private Crypto() {}

    private static final SecureRandom RNG = new SecureRandom();
    private static final char[] HEX = "0123456789abcdef".toCharArray();

    public static String hex(byte[] b) {
        char[] c = new char[b.length * 2];
        for (int i = 0; i < b.length; i++) { c[2 * i] = HEX[(b[i] >> 4) & 15]; c[2 * i + 1] = HEX[b[i] & 15]; }
        return new String(c);
    }

    public static String sha256Hex(byte[] data) {
        try { return hex(MessageDigest.getInstance("SHA-256").digest(data)); }
        catch (Exception e) { throw new IllegalStateException(e); }
    }

    public static String hmacHex(String key, String message) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return hex(mac.doFinal(message.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) { throw new IllegalStateException(e); }
    }

    /** Pairing passwords are compared without dashes/spaces and case-insensitively. */
    public static String normalizePassword(String pw) {
        return pw.toUpperCase(java.util.Locale.ROOT).replace("-", "").replace(" ", "");
    }

    public static String randomHex(int bytes) {
        byte[] b = new byte[bytes];
        RNG.nextBytes(b);
        return hex(b);
    }

    public static boolean equalHex(String a, String b) {
        if (a == null || b == null) return false;
        return MessageDigest.isEqual(a.toLowerCase(java.util.Locale.ROOT).getBytes(StandardCharsets.US_ASCII),
                b.toLowerCase(java.util.Locale.ROOT).getBytes(StandardCharsets.US_ASCII));
    }

    /** DER bytes of the first certificate in a PEM string, or null. */
    public static byte[] derFromPem(String pem) {
        if (pem == null) return null;
        int a = pem.indexOf("-----BEGIN CERTIFICATE-----");
        int b = pem.indexOf("-----END CERTIFICATE-----");
        if (a < 0 || b < a) return null;
        String body = pem.substring(a + 27, b).replaceAll("\\s", "");
        return base64Decode(body);
    }

    public static X509Certificate certFromPem(String pem) {
        byte[] der = derFromPem(pem);
        if (der == null) return null;
        try {
            return (X509Certificate) CertificateFactory.getInstance("X.509").generateCertificate(new ByteArrayInputStream(der));
        } catch (Exception e) { return null; }
    }

    /** Standard base64 (java.util.Base64 needs Android 8; this works everywhere). */
    public static byte[] base64Decode(String s) {
        int[] map = new int[128];
        java.util.Arrays.fill(map, -1);
        String alpha = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
        for (int i = 0; i < 64; i++) map[alpha.charAt(i)] = i;
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream(s.length() * 3 / 4);
        int buf = 0, bits = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '=') break;
            if (c >= 128 || map[c] < 0) return null;
            buf = (buf << 6) | map[c];
            bits += 6;
            if (bits >= 8) { bits -= 8; out.write((buf >> bits) & 0xff); }
        }
        return out.toByteArray();
    }

    public static String base64Encode(byte[] b) {
        String alpha = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < b.length; i += 3) {
            int n = (b[i] & 0xff) << 16 | (i + 1 < b.length ? (b[i + 1] & 0xff) << 8 : 0) | (i + 2 < b.length ? b[i + 2] & 0xff : 0);
            sb.append(alpha.charAt((n >> 18) & 63)).append(alpha.charAt((n >> 12) & 63));
            sb.append(i + 1 < b.length ? alpha.charAt((n >> 6) & 63) : '=');
            sb.append(i + 2 < b.length ? alpha.charAt(n & 63) : '=');
        }
        return sb.toString();
    }
}
