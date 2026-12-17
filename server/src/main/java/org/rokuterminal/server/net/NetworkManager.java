/*
 * Roku Terminal host server
 * Copyright (C) 2026 Roku Terminal contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.rokuterminal.server.net;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLSocket;

import org.rokuterminal.server.util.Json;
import org.rokuterminal.server.util.Log;

/**
 * Network Manager: owns the listening sockets.
 *  - plain port: newline-delimited JSON over TCP (LineConnection)
 *  - TLS port:   HTTP/1.1 over TLS, serving
 *        GET  /v1/info           public server information
 *        GET  /v1/ca?nonce=N     CA certificate (+ password-keyed MAC for remote first contact)
 *        GET  /v1/ws             WebSocket upgrade (secure WebSocket transport)
 *        POST /v1/open           start an HTTPS long-poll session  -> {"cid":...}
 *        POST /v1/send?cid=      JSON array of client messages
 *        GET  /v1/poll?cid=&ack= long-poll for server messages
 *        POST /v1/close?cid=     end a long-poll session
 */
public final class NetworkManager {
    private static final Logger LOG = Log.get("net");

    public interface Acceptor {
        boolean allowed(InetAddress a);
        Map<String, Object> info();
        Map<String, Object> caInfo(String nonce);
        void accept(Connection c);
    }

    private final Acceptor acceptor;
    private final Supplier<SSLContext> tls;
    private ServerSocket plain;
    private SSLServerSocket secure;
    private volatile boolean running;
    private final Map<String, PollConnection> polls = new ConcurrentHashMap<>();
    private final SecureRandom rng = new SecureRandom();

    public NetworkManager(Acceptor acceptor, Supplier<SSLContext> tls) {
        this.acceptor = acceptor;
        this.tls = tls;
    }

    public void start(String bind, int plainPort, int tlsPort) throws IOException {
        running = true;
        InetAddress addr = InetAddress.getByName(bind);
        if (plainPort > 0) {
            plain = new ServerSocket();
            plain.setReuseAddress(true);
            try {
                plain.bind(new InetSocketAddress(addr, plainPort), 50);
            } catch (IOException e) {
                throw new IOException("Cannot listen on TCP port " + plainPort + " (" + e.getMessage()
                        + "). Is another Roku Terminal server running? Change network.plain_port.", e);
            }
            thread("plain-accept", this::plainLoop);
            LOG.info("Listening (unencrypted TCP) on " + bind + ":" + plainPort);
        }
        if (tlsPort > 0) {
            SSLContext ctx = tls.get();
            secure = (SSLServerSocket) ctx.getServerSocketFactory().createServerSocket();
            secure.setReuseAddress(true);
            try {
                secure.bind(new InetSocketAddress(addr, tlsPort), 50);
            } catch (IOException e) {
                throw new IOException("Cannot listen on TLS port " + tlsPort + " (" + e.getMessage()
                        + "). Change network.tls_port.", e);
            }
            secure.setEnabledProtocols(filter(secure.getSupportedProtocols(), "TLSv1.3", "TLSv1.2"));
            thread("tls-accept", this::tlsLoop);
            thread("poll-reaper", this::reapLoop);
            LOG.info("Listening (TLS: secure WebSocket + HTTPS) on " + bind + ":" + tlsPort);
        }
    }

    private static String[] filter(String[] supported, String... wanted) {
        return java.util.Arrays.stream(wanted).filter(w -> java.util.Arrays.asList(supported).contains(w)).toArray(String[]::new);
    }

    /** Called when the TLS certificate is re-issued: new connections use the new context. */
    public synchronized void reloadTls(int tlsPort, String bind) {
        if (secure == null) return;
        try {
            SSLServerSocket old = secure;
            SSLServerSocket s = (SSLServerSocket) tls.get().getServerSocketFactory().createServerSocket();
            old.close();
            s.setReuseAddress(true);
            s.bind(new InetSocketAddress(InetAddress.getByName(bind), tlsPort), 50);
            s.setEnabledProtocols(filter(s.getSupportedProtocols(), "TLSv1.3", "TLSv1.2"));
            secure = s;
            thread("tls-accept", this::tlsLoop);
            LOG.info("TLS listener reloaded with the new certificate");
        } catch (IOException e) {
            LOG.severe("Could not reload the TLS listener: " + e.getMessage());
        }
    }

    public void stop() {
        running = false;
        try { if (plain != null) plain.close(); } catch (IOException ignored) { }
        try { if (secure != null) secure.close(); } catch (IOException ignored) { }
        for (PollConnection p : polls.values()) p.close("server shutting down");
    }

    private static void thread(String name, Runnable r) {
        Thread t = new Thread(r, name);
        t.setDaemon(true);
        t.start();
    }

    private void plainLoop() {
        ServerSocket ss = plain;
        while (running && !ss.isClosed()) {
            try {
                Socket s = ss.accept();
                if (!acceptor.allowed(s.getInetAddress())) {
                    LOG.info("Refused connection from " + s.getInetAddress().getHostAddress() + " (not in network.allowed_clients)");
                    s.close();
                    continue;
                }
                s.setTcpNoDelay(true);
                s.setKeepAlive(true);
                LineConnection c = new LineConnection(s);
                acceptor.accept(c);
                c.start();
            } catch (IOException e) {
                if (running && !ss.isClosed()) LOG.warning("Accept failed on plain port: " + e.getMessage());
            }
        }
    }

    private void tlsLoop() {
        SSLServerSocket ss = secure;
        while (running && !ss.isClosed()) {
            try {
                Socket s = ss.accept();
                if (!acceptor.allowed(s.getInetAddress())) { s.close(); continue; }
                thread("https-" + s.getInetAddress().getHostAddress(), () -> serveHttp((SSLSocket) s));
            } catch (IOException e) {
                if (running && !ss.isClosed()) LOG.warning("Accept failed on TLS port: " + e.getMessage());
            }
        }
    }

    private void reapLoop() {
        while (running) {
            try { Thread.sleep(5000); } catch (InterruptedException e) { return; }
            for (Map.Entry<String, PollConnection> e : polls.entrySet()) {
                PollConnection p = e.getValue();
                if (p.isClosed()) polls.remove(e.getKey());
                else if (p.isDead()) { p.expire(); polls.remove(e.getKey()); }
            }
        }
    }

    // ------------------------------------------------------------------ HTTP over TLS

    private void serveHttp(SSLSocket s) {
        try {
            s.setTcpNoDelay(true);
            s.setSoTimeout(65_000);
            s.startHandshake();
            InputStream in = new BufferedInputStream(s.getInputStream(), 8192);
            OutputStream out = s.getOutputStream();
            for (;;) {
                Map<String, String> h = new HashMap<>();
                String requestLine = readLine(in);
                if (requestLine == null) break;
                if (requestLine.isEmpty()) continue;
                String line;
                int total = 0;
                while ((line = readLine(in)) != null && !line.isEmpty()) {
                    total += line.length();
                    if (total > 16384) { respond(out, 431, "{\"error\":\"headers too large\"}", false); return; }
                    int c = line.indexOf(':');
                    if (c > 0) h.put(line.substring(0, c).trim().toLowerCase(Locale.ROOT), line.substring(c + 1).trim());
                }
                String[] parts = requestLine.split(" ");
                if (parts.length < 2) { respond(out, 400, "{\"error\":\"bad request\"}", false); return; }
                String method = parts[0], target = parts[1];
                int q = target.indexOf('?');
                String path = q < 0 ? target : target.substring(0, q);
                Map<String, String> query = parseQuery(q < 0 ? "" : target.substring(q + 1));
                int len = 0;
                try { len = Integer.parseInt(h.getOrDefault("content-length", "0")); } catch (NumberFormatException ignored) { }
                if (len < 0 || len > 4 * 1024 * 1024) { respond(out, 413, "{\"error\":\"body too large\"}", false); return; }
                byte[] body = in.readNBytes(len);
                boolean keep = !"close".equalsIgnoreCase(h.get("connection"));

                if (path.equals("/v1/ws") && "websocket".equalsIgnoreCase(h.get("upgrade"))) {
                    String key = h.get("sec-websocket-key");
                    if (key == null) { respond(out, 400, "{\"error\":\"missing Sec-WebSocket-Key\"}", false); return; }
                    String accept = Base64.getEncoder().encodeToString(sha1(key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"));
                    out.write(("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n"
                            + "Sec-WebSocket-Accept: " + accept + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
                    out.flush();
                    s.setSoTimeout(0);
                    WebSocketConnection ws = new WebSocketConnection(s, in, out);
                    acceptor.accept(ws);
                    ws.start(); // blocks until closed
                    return;
                }
                switch (method + " " + path) {
                    case "GET /v1/info":
                        respond(out, 200, Json.write(acceptor.info()), keep);
                        break;
                    case "GET /v1/ca":
                        respond(out, 200, Json.write(acceptor.caInfo(query.getOrDefault("nonce", ""))), keep);
                        break;
                    case "POST /v1/open": {
                        String cid = Long.toHexString(rng.nextLong()) + Long.toHexString(rng.nextLong());
                        PollConnection p = new PollConnection(cid, s.getInetAddress());
                        polls.put(cid, p);
                        acceptor.accept(p);
                        respond(out, 200, Json.write(Json.map("cid", cid)), keep);
                        break;
                    }
                    case "POST /v1/send": {
                        PollConnection p = polls.get(query.getOrDefault("cid", ""));
                        if (p == null || p.isClosed()) { respond(out, 410, "{\"error\":\"unknown or closed session\"}", keep); break; }
                        if (!p.remoteAddress().equals(s.getInetAddress())) { respond(out, 403, "{\"error\":\"address mismatch\"}", keep); break; }
                        Object parsed;
                        try { parsed = Json.parse(new String(body, StandardCharsets.UTF_8)); }
                        catch (IllegalArgumentException e) { respond(out, 400, "{\"error\":\"invalid JSON\"}", keep); break; }
                        @SuppressWarnings("unchecked")
                        List<Object> list = parsed instanceof List ? (List<Object>) parsed : java.util.Collections.singletonList(parsed);
                        p.received(list);
                        respond(out, 200, "{}", keep);
                        break;
                    }
                    case "GET /v1/poll": {
                        PollConnection p = polls.get(query.getOrDefault("cid", ""));
                        if (p == null) { respond(out, 410, "{\"seq\":0,\"closed\":true,\"m\":[]}", keep); break; }
                        if (!p.remoteAddress().equals(s.getInetAddress())) { respond(out, 403, "{\"error\":\"address mismatch\"}", keep); break; }
                        long ack = 0;
                        try { ack = Long.parseLong(query.getOrDefault("ack", "0")); } catch (NumberFormatException ignored) { }
                        respond(out, 200, p.poll(ack), keep);
                        break;
                    }
                    case "POST /v1/close": {
                        PollConnection p = polls.remove(query.getOrDefault("cid", ""));
                        if (p != null && p.remoteAddress().equals(s.getInetAddress())) p.clientClosed();
                        respond(out, 200, "{}", keep);
                        break;
                    }
                    default:
                        respond(out, 404, "{\"error\":\"not found\"}", keep);
                }
                if (!keep) break;
            }
        } catch (SocketTimeoutException | SocketException e) {
            LOG.log(Level.FINE, "HTTPS connection ended: " + e.getMessage());
        } catch (IOException e) {
            LOG.log(Level.FINE, "HTTPS connection error from " + s.getInetAddress().getHostAddress() + ": " + e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            try { s.close(); } catch (IOException ignored) { }
        }
    }

    private static void respond(OutputStream out, int code, String body, boolean keep) throws IOException {
        byte[] b = body.getBytes(StandardCharsets.UTF_8);
        String status;
        switch (code) {
            case 200: status = "OK"; break;
            case 400: status = "Bad Request"; break;
            case 403: status = "Forbidden"; break;
            case 404: status = "Not Found"; break;
            case 410: status = "Gone"; break;
            case 413: status = "Payload Too Large"; break;
            default: status = "Error";
        }
        String hdr = "HTTP/1.1 " + code + " " + status + "\r\nContent-Type: application/json\r\nContent-Length: " + b.length
                + "\r\nCache-Control: no-store\r\nConnection: " + (keep ? "keep-alive" : "close") + "\r\n\r\n";
        out.write(hdr.getBytes(StandardCharsets.US_ASCII));
        out.write(b);
        out.flush();
    }

    private static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream(128);
        int c;
        while ((c = in.read()) != -1) {
            if (c == '\n') break;
            if (c != '\r') b.write(c);
            if (b.size() > 8192) throw new IOException("line too long");
        }
        if (c == -1 && b.size() == 0) return null;
        return b.toString(StandardCharsets.ISO_8859_1);
    }

    private static Map<String, String> parseQuery(String q) {
        Map<String, String> m = new HashMap<>();
        for (String kv : q.split("&")) {
            if (kv.isEmpty()) continue;
            int e = kv.indexOf('=');
            String k = e < 0 ? kv : kv.substring(0, e), v = e < 0 ? "" : kv.substring(e + 1);
            m.put(URLDecoder.decode(k, StandardCharsets.UTF_8), URLDecoder.decode(v, StandardCharsets.UTF_8));
        }
        return m;
    }

    private static byte[] sha1(String s) {
        try { return MessageDigest.getInstance("SHA-1").digest(s.getBytes(StandardCharsets.US_ASCII)); }
        catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }
}
