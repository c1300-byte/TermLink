/*
 * Roku Terminal host server
 * Copyright (C) 2026 Roku Terminal contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.rokuterminal.server.util;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Network interface enumeration and CIDR matching. */
public final class NetUtil {
    private NetUtil() {}

    /** An IPv4 interface address with its prefix length and broadcast address. */
    public static final class Iface {
        public final String name;
        public final InetAddress address;
        public final InetAddress broadcast;
        public final int prefix;
        Iface(String name, InetAddress a, InetAddress b, int p) { this.name = name; address = a; broadcast = b; prefix = p; }
        @Override public String toString() { return name + " " + address.getHostAddress() + "/" + prefix; }
    }

    /** All up, non-loopback IPv4 interface addresses (Ethernet, Wi-Fi, VPN ...). */
    public static List<Iface> interfaces() {
        List<Iface> out = new ArrayList<>();
        try {
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                try {
                    if (!ni.isUp() || ni.isLoopback()) continue;
                } catch (SocketException e) { continue; }
                for (InterfaceAddress ia : ni.getInterfaceAddresses()) {
                    if (ia.getAddress() instanceof Inet4Address) {
                        out.add(new Iface(ni.getName(), ia.getAddress(), ia.getBroadcast(), ia.getNetworkPrefixLength()));
                    }
                }
            }
        } catch (SocketException e) {
            Log.get("net").warning("Cannot enumerate network interfaces: " + e.getMessage());
        }
        return out;
    }

    public static boolean inCidr(InetAddress a, String cidr) {
        try {
            String[] parts = cidr.trim().split("/");
            InetAddress net = InetAddress.getByName(parts[0]);
            int prefix = parts.length > 1 ? Integer.parseInt(parts[1]) : (net.getAddress().length * 8);
            return sameNet(a, net, prefix);
        } catch (UnknownHostException | NumberFormatException e) {
            return false;
        }
    }

    public static boolean sameNet(InetAddress a, InetAddress b, int prefix) {
        byte[] x = a.getAddress(), y = b.getAddress();
        if (x.length != y.length) return false;
        int bits = Math.min(prefix, x.length * 8);
        for (int i = 0; i < bits; i++) {
            int mask = 0x80 >> (i % 8);
            if ((x[i / 8] & mask) != (y[i / 8] & mask)) return false;
        }
        return true;
    }

    /** Is the client on a local network according to the configuration ("auto" + CIDRs)? */
    public static boolean isLocal(InetAddress client, List<String> localNetworks) {
        if (client.isLoopbackAddress()) return true;
        InetAddress c = client;
        if (c.getAddress().length == 16) {
            byte[] b = c.getAddress();
            boolean mapped = true;
            for (int i = 0; i < 10; i++) if (b[i] != 0) mapped = false;
            if (mapped && (b[10] & 0xff) == 0xff && (b[11] & 0xff) == 0xff) {
                try { c = InetAddress.getByAddress(new byte[]{b[12], b[13], b[14], b[15]}); }
                catch (UnknownHostException ignored) { }
            } else if (c.isLinkLocalAddress()) return true;
        }
        if (c.isLinkLocalAddress()) return true;
        for (String n : localNetworks) {
            if (n.equalsIgnoreCase("auto")) {
                for (Iface i : interfaces()) if (sameNet(c, i.address, i.prefix)) return true;
            } else if (inCidr(c, n)) return true;
        }
        return false;
    }

    public static List<String> addressStrings() {
        List<String> out = new ArrayList<>();
        for (Iface i : interfaces()) out.add(i.address.getHostAddress());
        return out;
    }
}
