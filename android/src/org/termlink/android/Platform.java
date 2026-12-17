/*
 * TermLink for Android - Android implementations of the core's platform hooks
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.termlink.android;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;

import org.termlink.android.core.Crypto;
import org.termlink.android.core.Net;
import org.termlink.android.core.Store;

import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.HashSet;
import java.util.Set;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

final class Platform {
    private Platform() {}

    /** Callbacks on the main (UI) thread. */
    static final class MainPoster implements Net.Poster {
        private final Handler h = new Handler(Looper.getMainLooper());
        public void post(Runnable r) { h.post(r); }
        public void postDelayed(Runnable r, long ms) { h.postDelayed(r, ms); }
        public void cancel(Runnable r) { h.removeCallbacks(r); }
    }

    /** App-private SharedPreferences. */
    static final class PrefsKV implements Store.KV {
        private final SharedPreferences p;
        PrefsKV(Context c) { p = c.getSharedPreferences("termlink", Context.MODE_PRIVATE); }
        public String get(String k) { return p.getString(k, null); }
        public void put(String k, String v) {
            if (v == null) p.edit().remove(k).apply(); else p.edit().putString(k, v).apply();
        }
        public Set<String> keys() { return new HashSet<>(p.getAll().keySet()); }
    }

    /**
     * Encrypts pinned certificates and pairing tokens with an AES key that lives in the Android Keystore
     * (it never leaves the device's secure key storage). Falls back to app-private storage if the Keystore fails.
     */
    static final class KeystoreBox implements Store.SecretBox {
        private static final String ALIAS = "termlink-secrets";
        private SecretKey key;

        KeystoreBox() {
            try {
                KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
                ks.load(null);
                if (ks.containsAlias(ALIAS)) {
                    key = ((KeyStore.SecretKeyEntry) ks.getEntry(ALIAS, null)).getSecretKey();
                } else {
                    KeyGenerator g = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
                    g.init(new KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                            .setKeySize(256).build());
                    key = g.generateKey();
                }
            } catch (Exception e) {
                key = null;
            }
        }

        public String seal(String plain) {
            if (key != null) {
                try {
                    Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
                    c.init(Cipher.ENCRYPT_MODE, key);
                    byte[] iv = c.getIV();
                    byte[] ct = c.doFinal(plain.getBytes(StandardCharsets.UTF_8));
                    return "k1:" + Crypto.base64Encode(iv) + ":" + Crypto.base64Encode(ct);
                } catch (Exception ignored) {}
            }
            return "p0:" + plain;
        }

        public String open(String sealed) {
            if (sealed == null) return null;
            if (sealed.startsWith("p0:")) return sealed.substring(3);
            if (!sealed.startsWith("k1:") || key == null) return null;
            try {
                String[] parts = sealed.split(":");
                Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
                c.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, Crypto.base64Decode(parts[1])));
                return new String(c.doFinal(Crypto.base64Decode(parts[2])), StandardCharsets.UTF_8);
            } catch (Exception e) {
                return null;
            }
        }
    }
}
