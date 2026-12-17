/*
 * TermLink for Android - computer discovery and pings
 * Sends the discovery probe ("RKTERM1 DISCOVER <nonce>", UDP 47620) to the broadcast address of every
 * network interface every 30 seconds and collects the unicast "here" replies. Computers that stop
 * answering disappear after 70 seconds. Saved profiles are pinged through /v1/info.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.termlink.android.core;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class Discovery {
    public static int port = 47620;           // changeable for tests
    /** Extra unicast targets probed with the broadcasts (tests; manual subnets). */
    public final List<InetAddress> extraTargets = new ArrayList<>();

    public static final class Found {
        public String id, name, os, version, ip, enc, fingerprint;
        public int tlsPort, tcpPort;
        public Integer pingMs;
        public long lastSeen;
    }

    public static final class Ping {
        public boolean online;
        public Integer pingMs;
        public String os, version, serverId;
    }

    public final Map<String, Found> found = new LinkedHashMap<>();
    public final Map<String, Ping> pings = new HashMap<>();
    public Runnable onChange;

    private final Net.Poster poster;
    private final Map<String, Long> probes = new HashMap<>();
    private DatagramSocket socket;
    private Runnable cycle;
    private boolean running;

    public Discovery(Net.Poster poster) { this.poster = poster; }

    private void changed() { if (onChange != null) onChange.run(); }

    public List<Found> list() {
        List<Found> l = new ArrayList<>(found.values());
        Collections.sort(l, new java.util.Comparator<Found>() {
            public int compare(Found a, Found b) { return a.name.compareToIgnoreCase(b.name); }
        });
        return l;
    }

    public void start() {
        if (running) return;
        running = true;
        try {
            socket = new DatagramSocket();
            socket.setBroadcast(true);
        } catch (Exception e) {
            socket = null;
        }
        final DatagramSocket s = socket;
        if (s != null) {
            Thread t = new Thread(new Runnable() { public void run() { receive(s); } }, "discovery");
            t.setDaemon(true);
            t.start();
        }
        cycle = new Runnable() { public void run() {
            if (!running) return;
            probe();
            expire();
            poster.postDelayed(this, 30000);
        }};
        poster.post(cycle);
    }

    public void stop() {
        running = false;
        if (cycle != null) poster.cancel(cycle);
        if (socket != null) socket.close();
        socket = null;
    }

    /** Probe again now (pull-to-refresh). */
    public void refresh() { if (running) { probe(); expire(); } }

    private void probe() {
        final DatagramSocket s = socket;
        if (s == null) return;
        final String nonce = Crypto.randomHex(6);
        probes.put(nonce, System.currentTimeMillis());
        Thread t = new Thread(new Runnable() { public void run() {
            byte[] payload = ("RKTERM1 DISCOVER " + nonce).getBytes(StandardCharsets.US_ASCII);
            List<InetAddress> targets = broadcastAddresses();
            targets.addAll(extraTargets);
            for (InetAddress a : targets) {
                try { s.send(new DatagramPacket(payload, payload.length, a, port)); } catch (Exception ignored) {}
            }
        }}, "discovery-probe");
        t.setDaemon(true);
        t.start();
    }

    static List<InetAddress> broadcastAddresses() {
        List<InetAddress> out = new ArrayList<>();
        try {
            Enumeration<NetworkInterface> e = NetworkInterface.getNetworkInterfaces();
            while (e != null && e.hasMoreElements()) {
                NetworkInterface ni = e.nextElement();
                if (!ni.isUp() || ni.isLoopback()) continue;
                for (InterfaceAddress ia : ni.getInterfaceAddresses()) {
                    if (ia.getBroadcast() != null && !out.contains(ia.getBroadcast())) out.add(ia.getBroadcast());
                }
            }
        } catch (Exception ignored) {}
        try { out.add(InetAddress.getByName("255.255.255.255")); } catch (Exception ignored) {}
        return out;
    }

    private void receive(DatagramSocket s) {
        byte[] buf = new byte[4096];
        while (running && !s.isClosed()) {
            try {
                DatagramPacket p = new DatagramPacket(buf, buf.length);
                s.receive(p);
                final long at = System.currentTimeMillis();
                final String ip = p.getAddress().getHostAddress();
                final Map<String, Object> m = Json.parseObject(new String(p.getData(), 0, p.getLength(), StandardCharsets.UTF_8));
                poster.post(new Runnable() { public void run() { handle(m, ip, at); } });
            } catch (Exception e) {
                if (s.isClosed()) return;
            }
        }
    }

    private void handle(Map<String, Object> m, String ip, long at) {
        if (m == null) return;
        String id = Json.str(m, "id", null), t = Json.str(m, "t", "");
        if (id == null || !(t.equals("here") || t.equals("announce"))) return;
        Found f = new Found();
        Found old = found.get(id);
        f.id = id;
        f.name = Json.str(m, "name", ip);
        f.os = Json.str(m, "os", "?");
        f.version = Json.str(m, "version", "?");
        f.ip = ip;
        f.enc = Json.str(m, "enc", "required");
        f.tlsPort = (int) Json.num(m, "tls", 47622);
        f.tcpPort = (int) Json.num(m, "tcp", 47621);
        f.fingerprint = Json.str(m, "fp", null);
        f.lastSeen = at;
        Long sent = probes.get(Json.str(m, "n", ""));
        f.pingMs = sent != null ? (int) (at - sent) : (old != null ? old.pingMs : null);
        found.put(id, f);
        changed();
    }

    private void expire() {
        long now = System.currentTimeMillis();
        boolean any = false;
        for (java.util.Iterator<Found> it = found.values().iterator(); it.hasNext(); ) {
            if (now - it.next().lastSeen > 70000) { it.remove(); any = true; }
        }
        for (java.util.Iterator<Long> it = probes.values().iterator(); it.hasNext(); ) if (now - it.next() > 120000) it.remove();
        if (any) changed();
    }

    /** Ping a saved profile: HTTPS /v1/info when encrypted, line-JSON "info" when not. */
    public void ping(final String profileId, final String host, final int port, boolean encrypted) {
        final long start = System.currentTimeMillis();
        if (encrypted) {
            Net.getJson(host, port, "/v1/info", null, 5000, poster, new Net.JsonCallback() {
                public void done(Map<String, Object> obj, String error) { gotPing(profileId, obj, start); }
            });
            return;
        }
        Thread t = new Thread(new Runnable() { public void run() {
            Map<String, Object> obj = null;
            Socket s = new Socket();
            try {
                s.connect(new InetSocketAddress(host, port), 5000);
                s.setSoTimeout(5000);
                OutputStream out = s.getOutputStream();
                out.write("{\"t\":\"info\"}\n".getBytes(StandardCharsets.US_ASCII));
                out.flush();
                BufferedReader r = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
                obj = Json.parseObject(r.readLine());
            } catch (Exception ignored) {
            } finally {
                try { s.close(); } catch (Exception ignored) {}
            }
            final Map<String, Object> fo = obj;
            poster.post(new Runnable() { public void run() { gotPing(profileId, fo, start); } });
        }}, "ping");
        t.setDaemon(true);
        t.start();
    }

    private void gotPing(String profileId, Map<String, Object> obj, long start) {
        Ping p = new Ping();
        p.online = obj != null;
        p.pingMs = obj != null ? (int) (System.currentTimeMillis() - start) : null;
        if (obj != null) {
            p.os = Json.str(obj, "os", null);
            p.version = Json.str(obj, "version", null);
            p.serverId = Json.str(obj, "id", null);
        }
        pings.put(profileId, p);
        changed();
    }
}
