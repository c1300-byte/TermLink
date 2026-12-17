/*
 * Roku Terminal host server
 * Copyright (C) 2026 Roku Terminal contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.rokuterminal.server.discovery;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import java.util.logging.Logger;

import org.rokuterminal.server.util.Json;
import org.rokuterminal.server.util.Log;
import org.rokuterminal.server.util.NetUtil;

/**
 * Discovery Manager (UDP, local network only).
 *  - Answers probes from the TV ("RKTERM1 DISCOVER <nonce>") with a unicast reply.
 *  - Broadcasts an announcement every N seconds on every IPv4 interface
 *    (Ethernet, Wi-Fi, ...) and a "gone" message on shutdown.
 * Broadcasts do not cross routers, so only computers on the TV's own network appear.
 */
public final class DiscoveryService {
    private static final Logger LOG = Log.get("discovery");
    public static final String PROBE = "RKTERM1 DISCOVER";

    private final int port;
    private final int intervalSec;
    private final Supplier<Map<String, Object>> info;
    private DatagramSocket socket;
    private volatile boolean running;

    public DiscoveryService(int port, int intervalSec, Supplier<Map<String, Object>> info) {
        this.port = port;
        this.intervalSec = Math.max(5, intervalSec);
        this.info = info;
    }

    public void start() {
        try {
            socket = new DatagramSocket(null);
            socket.setReuseAddress(true);
            socket.setBroadcast(true);
            socket.bind(new InetSocketAddress(port));
        } catch (SocketException e) {
            LOG.warning("Discovery disabled: cannot use UDP port " + port + " (" + e.getMessage()
                    + "). TVs can still connect by entering this computer's address manually.");
            return;
        }
        running = true;
        Thread r = new Thread(this::receiveLoop, "discovery-rx");
        r.setDaemon(true);
        r.start();
        Thread a = new Thread(this::announceLoop, "discovery-announce");
        a.setDaemon(true);
        a.start();
        LOG.info("Discovery active on UDP port " + port + " (announcing every " + intervalSec + " s)");
    }

    private void receiveLoop() {
        byte[] buf = new byte[1500];
        while (running) {
            DatagramPacket p = new DatagramPacket(buf, buf.length);
            try {
                socket.receive(p);
                String msg = new String(p.getData(), 0, p.getLength(), StandardCharsets.US_ASCII).trim();
                if (!msg.startsWith(PROBE)) continue;
                String nonce = msg.substring(PROBE.length()).trim();
                Map<String, Object> m = info.get();
                m.put("t", "here");
                m.put("n", nonce);
                byte[] out = Json.write(m).getBytes(StandardCharsets.US_ASCII);
                socket.send(new DatagramPacket(out, out.length, p.getAddress(), p.getPort()));
            } catch (IOException e) {
                if (running) LOG.fine("Discovery receive error: " + e.getMessage());
            }
        }
    }

    private void announceLoop() {
        while (running) {
            announce("announce");
            try { Thread.sleep(intervalSec * 1000L); } catch (InterruptedException e) { return; }
        }
    }

    private void announce(String type) {
        Map<String, Object> m = info.get();
        m.put("t", type);
        byte[] out = Json.write(m).getBytes(StandardCharsets.US_ASCII);
        Set<InetAddress> targets = new LinkedHashSet<>();
        for (NetUtil.Iface i : NetUtil.interfaces()) if (i.broadcast != null) targets.add(i.broadcast);
        try { targets.add(InetAddress.getByName("255.255.255.255")); } catch (IOException ignored) { }
        for (InetAddress t : targets) {
            try { socket.send(new DatagramPacket(out, out.length, t, port)); }
            catch (IOException e) { LOG.fine("Announce to " + t + " failed: " + e.getMessage()); }
        }
    }

    public void stop() {
        if (!running) return;
        announce("gone");
        running = false;
        socket.close();
    }
}
