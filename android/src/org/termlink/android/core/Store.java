/*
 * TermLink for Android - saved computers, settings, keybinds, secrets
 * Plain data is kept as JSON in a key/value store (SharedPreferences on Android); pinned certificates
 * and pairing tokens go through a SecretBox (Android Keystore encryption on Android).
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.termlink.android.core;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

public final class Store {

    public interface KV {
        String get(String key);
        void put(String key, String value);   // null removes
        Set<String> keys();
    }

    /** Encrypts/decrypts small secrets. */
    public interface SecretBox {
        String seal(String plain);
        String open(String sealed);
    }

    // ------------------------------------------------------------ models

    public static final class Profile {
        public String id = UUID.randomUUID().toString();
        public String label = "";
        public String host = "";
        public int port = 47622;
        public boolean encrypted = true;

        Map<String, Object> toMap() {
            return Json.map("id", id, "label", label, "host", host, "port", port, "encrypted", encrypted);
        }

        static Profile from(Map<String, Object> m) {
            Profile p = new Profile();
            p.id = Json.str(m, "id", p.id);
            p.label = Json.str(m, "label", "");
            p.host = Json.str(m, "host", "");
            p.port = (int) Json.num(m, "port", 47622);
            p.encrypted = Json.bool(m, "encrypted", true);
            return p;
        }
    }

    public static final class Computer {
        public String id = UUID.randomUUID().toString();
        public String name = "";
        public String serverId;
        public List<Profile> profiles = new ArrayList<>();

        Map<String, Object> toMap() {
            List<Object> ps = new ArrayList<>();
            for (Profile p : profiles) ps.add(p.toMap());
            return Json.map("id", id, "name", name, "serverId", serverId, "profiles", ps);
        }

        static Computer from(Map<String, Object> m) {
            Computer c = new Computer();
            c.id = Json.str(m, "id", c.id);
            c.name = Json.str(m, "name", "");
            c.serverId = Json.str(m, "serverId", null);
            for (Object o : Json.arr(m, "profiles")) if (o instanceof Map) c.profiles.add(Profile.from(asMap(o)));
            return c;
        }
    }

    public static final class Keybind {
        public static final String KEY = "key", TEXT = "text", STICKY = "sticky";
        public String label = "";
        public String kind = KEY;
        public String key = "";
        public List<String> mods = new ArrayList<>();
        public String text = "";
        public String sticky = "ctrl";

        public static Keybind combo(String label, String key, String... mods) {
            Keybind b = new Keybind();
            b.label = label; b.key = key;
            for (String m : mods) b.mods.add(m);
            return b;
        }

        public static Keybind text(String label, String text) {
            Keybind b = new Keybind();
            b.label = label; b.kind = TEXT; b.text = text;
            return b;
        }

        public static Keybind sticky(String label, String mod) {
            Keybind b = new Keybind();
            b.label = label; b.kind = STICKY; b.sticky = mod;
            return b;
        }

        public Keybind copy() { return from(toMap()); }

        Map<String, Object> toMap() {
            return Json.map("label", label, "kind", kind, "key", key, "mods", new ArrayList<Object>(mods), "text", text, "sticky", sticky);
        }

        static Keybind from(Map<String, Object> m) {
            Keybind b = new Keybind();
            b.label = Json.str(m, "label", "");
            b.kind = Json.str(m, "kind", KEY);
            b.key = Json.str(m, "key", "");
            for (Object o : Json.arr(m, "mods")) b.mods.add(String.valueOf(o));
            b.text = Json.str(m, "text", "");
            b.sticky = Json.str(m, "sticky", "ctrl");
            return b;
        }

        public static List<Keybind> defaults() {
            List<Keybind> d = new ArrayList<>();
            d.add(combo("Ctrl+C", "c", "ctrl")); d.add(combo("Ctrl+D", "d", "ctrl")); d.add(combo("Ctrl+Z", "z", "ctrl"));
            d.add(combo("Ctrl+L", "l", "ctrl")); d.add(combo("Tab", "Tab")); d.add(combo("Esc", "Escape"));
            d.add(sticky("Alt (next)", "alt")); d.add(sticky("Ctrl (next)", "ctrl"));
            d.add(combo("Up", "Up")); d.add(combo("Down", "Down")); d.add(combo("Left", "Left")); d.add(combo("Right", "Right"));
            d.add(combo("PgUp", "PageUp")); d.add(combo("PgDn", "PageDown")); d.add(combo("Home", "Home")); d.add(combo("End", "End"));
            d.add(combo("Ctrl+A", "a", "ctrl")); d.add(combo("Ctrl+E", "e", "ctrl")); d.add(combo("Ctrl+R", "r", "ctrl"));
            d.add(combo("Ctrl+O", "o", "ctrl")); d.add(combo("Ctrl+X", "x", "ctrl")); d.add(combo("Ctrl+W", "w", "ctrl"));
            d.add(combo("F1", "F1")); d.add(combo("F2", "F2")); d.add(combo("F5", "F5")); d.add(combo("F10", "F10"));
            d.add(combo("Shift+Tab", "Tab", "shift")); d.add(combo("Enter", "Enter"));
            d.add(text(":wq", ":wq\r")); d.add(text("ls -la", "ls -la\r"));
            return d;
        }

        public static final String[] KEY_NAMES;
        static {
            List<String> n = new ArrayList<>();
            for (char c = 'a'; c <= 'z'; c++) n.add(String.valueOf(c));
            for (int i = 0; i <= 9; i++) n.add(String.valueOf(i));
            String[] more = {"Enter", "Tab", "Escape", "Backspace", "Delete", "Insert", "Home", "End", "PageUp", "PageDown",
                    "Up", "Down", "Left", "Right", "Space"};
            for (String s : more) n.add(s);
            for (int i = 1; i <= 12; i++) n.add("F" + i);
            String[] sym = {"[", "]", "\\", "/", "-", "=", ";", "'", ",", ".", "`", "@", "^", "_", "?"};
            for (String s : sym) n.add(s);
            KEY_NAMES = n.toArray(new String[0]);
        }
    }

    public static final class Settings {
        public int fontSize = 14;
        public String theme = "phosphor";
        public String termSize = "auto";   // auto, 80x24, 100x30, 120x36, 132x43
        public int scrollback = 2000;
        public boolean boldBright = true;
        public boolean discovery = true;
        public boolean keyBar = true;

        Map<String, Object> toMap() {
            return Json.map("fontSize", fontSize, "theme", theme, "termSize", termSize, "scrollback", scrollback,
                    "boldBright", boldBright, "discovery", discovery, "keyBar", keyBar);
        }

        static Settings from(Map<String, Object> m) {
            Settings s = new Settings();
            if (m == null) return s;
            s.fontSize = (int) Json.num(m, "fontSize", 14);
            s.theme = Json.str(m, "theme", "phosphor");
            s.termSize = Json.str(m, "termSize", "auto");
            s.scrollback = (int) Json.num(m, "scrollback", 2000);
            s.boldBright = Json.bool(m, "boldBright", true);
            s.discovery = Json.bool(m, "discovery", true);
            s.keyBar = Json.bool(m, "keyBar", true);
            return s;
        }
    }

    // ------------------------------------------------------------ store

    private final KV kv;
    private final SecretBox box;
    public final String deviceId;
    public final List<Computer> computers = new ArrayList<>();
    public Settings settings;
    public final List<Keybind> keybinds = new ArrayList<>();
    public final Map<String, Long> lastUsed = new LinkedHashMap<>();

    public Store(KV kv, SecretBox box) {
        this.kv = kv;
        this.box = box;
        String id = kv.get("deviceId");
        if (id == null || id.isEmpty()) { id = UUID.randomUUID().toString(); kv.put("deviceId", id); }
        deviceId = id;
        for (Object o : parseList(kv.get("computers"))) computers.add(Computer.from(asMap(o)));
        settings = Settings.from(parseMap(kv.get("settings")));
        String kb = kv.get("keybinds");
        if (kb == null) keybinds.addAll(Keybind.defaults());
        else for (Object o : parseList(kb)) keybinds.add(Keybind.from(asMap(o)));
        Map<String, Object> lu = parseMap(kv.get("lastUsed"));
        if (lu != null) for (Map.Entry<String, Object> e : lu.entrySet())
            if (e.getValue() instanceof Number) lastUsed.put(e.getKey(), ((Number) e.getValue()).longValue());
    }

    public void saveComputers() {
        List<Object> l = new ArrayList<>();
        for (Computer c : computers) l.add(c.toMap());
        kv.put("computers", Json.write(l));
    }

    public void saveSettings() { kv.put("settings", Json.write(settings.toMap())); }

    public void saveKeybinds() {
        List<Object> l = new ArrayList<>();
        for (Keybind b : keybinds) l.add(b.toMap());
        kv.put("keybinds", Json.write(l));
    }

    public void touch(String serverId) {
        lastUsed.put(serverId, System.currentTimeMillis());
        kv.put("lastUsed", Json.write(new LinkedHashMap<String, Object>(lastUsed)));
    }

    public Computer computer(String id) {
        for (Computer c : computers) if (c.id.equals(id)) return c;
        return null;
    }

    // secrets, keyed by the server's id
    private String secret(String k) { String v = kv.get(k); return v == null ? null : box.open(v); }
    private void setSecret(String k, String v) { kv.put(k, v == null ? null : box.seal(v)); }

    public String pin(String serverId) { return serverId == null ? null : secret("pin:" + serverId); }
    public void setPin(String serverId, String pem) { setSecret("pin:" + serverId, pem); }
    public String token(String serverId) { return serverId == null ? null : secret("token:" + serverId); }
    public void setToken(String serverId, String t) { setSecret("token:" + serverId, t); }

    public void forget(String serverId) { setPin(serverId, null); setToken(serverId, null); }

    public void forgetAll() {
        Set<String> ids = new HashSet<>();
        for (String k : kv.keys()) {
            if (k.startsWith("pin:")) ids.add(k.substring(4));
            if (k.startsWith("token:")) ids.add(k.substring(6));
        }
        for (String id : ids) forget(id);
    }

    // ------------------------------------------------------------ helpers

    @SuppressWarnings("unchecked")
    static Map<String, Object> asMap(Object o) { return o instanceof Map ? (Map<String, Object>) o : new LinkedHashMap<String, Object>(); }

    private static List<Object> parseList(String s) {
        if (s == null) return new ArrayList<>();
        try { Object o = Json.parse(s); if (o instanceof List) { @SuppressWarnings("unchecked") List<Object> l = (List<Object>) o; return l; } }
        catch (Exception ignored) {}
        return new ArrayList<>();
    }

    private static Map<String, Object> parseMap(String s) {
        if (s == null) return null;
        try { return Json.parseObject(s); } catch (Exception e) { return null; }
    }

    /** Private-range addresses and local names count as local (no pairing password needed for first contact). */
    public static boolean isRemoteHost(String h) {
        String host = h.toLowerCase(java.util.Locale.ROOT);
        if (host.endsWith(".local") || host.equals("localhost")) return false;
        String[] parts = host.split("\\.");
        if (parts.length == 4) {
            try {
                int a = Integer.parseInt(parts[0]), b = Integer.parseInt(parts[1]);
                Integer.parseInt(parts[2]); Integer.parseInt(parts[3]);
                if (a == 10 || a == 127) return false;
                if (a == 192 && b == 168) return false;
                if (a == 172 && b >= 16 && b <= 31) return false;
                if (a == 169 && b == 254) return false;
                if (a == 100 && b >= 64 && b <= 127) return false;
                return true;
            } catch (NumberFormatException ignored) {}
        }
        if (!host.contains(".") && !host.contains(":")) return false;
        if (host.startsWith("fd") || host.startsWith("fe80")) return false;
        return true;
    }
}
