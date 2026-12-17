/*
 * TermLink for Android - transports (docs/NETWORK_PROTOCOL.md)
 *  - secure WebSocket (wss://host:47622/v1/ws) with the server's private CA pinned
 *  - plain line-JSON TCP (port 47621) when encryption is disabled
 *  - small HTTPS GET helper for /v1/ca and /v1/info
 * Network I/O runs on background threads; callbacks are delivered through a Poster (UI thread on Android).
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.termlink.android.core;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ConnectException;
import java.net.InetSocketAddress;
import java.net.NoRouteToHostException;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.util.Map;
import java.util.concurrent.LinkedBlockingQueue;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLHandshakeException;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509TrustManager;

public final class Net {
    private Net() {}

    /** Runs callbacks on the right thread (Android: main looper). */
    public interface Poster {
        void post(Runnable r);
        void postDelayed(Runnable r, long ms);
        void cancel(Runnable r);
    }

    public interface Listener {
        void onOpen();
        void onMessage(Map<String, Object> m);
        void onClose(String reason);
    }

    public interface JsonCallback { void done(Map<String, Object> obj, String error); }

    // ---------------------------------------------------------------- TLS

    /** SSL context that trusts only the pinned CA (or anything, for the first /v1/ca fetch). */
    public static SSLContext sslContext(String pinnedPem) throws Exception {
        TrustManager[] tms;
        if (pinnedPem == null) {
            tms = new TrustManager[]{new X509TrustManager() {
                public void checkClientTrusted(X509Certificate[] c, String a) {}
                public void checkServerTrusted(X509Certificate[] c, String a) {}  // verified afterwards by fingerprint + MAC
                public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
            }};
        } else {
            X509Certificate ca = Crypto.certFromPem(pinnedPem);
            if (ca == null) throw new IOException("Stored certificate is invalid");
            KeyStore ks = KeyStore.getInstance(KeyStore.getDefaultType());
            ks.load(null, null);
            ks.setCertificateEntry("ca", ca);
            TrustManagerFactory tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
            tmf.init(ks);
            tms = tmf.getTrustManagers();
        }
        SSLContext ctx = SSLContext.getInstance("TLS");
        ctx.init(null, tms, new SecureRandom());
        return ctx;
    }

    static Socket openSocket(String host, int port, String pinnedPem, boolean tls, int timeoutMs) throws Exception {
        Socket raw = new Socket();
        raw.connect(new InetSocketAddress(host, port), timeoutMs);
        raw.setTcpNoDelay(true);
        if (!tls) return raw;
        SSLSocket s = (SSLSocket) sslContext(pinnedPem).getSocketFactory().createSocket(raw, host, port, true);
        s.setSoTimeout(timeoutMs);
        s.startHandshake();
        s.setSoTimeout(0);
        return s;
    }

    public static String describe(Throwable e) {
        if (e instanceof SSLHandshakeException)
            return "The computer's certificate does not match the one saved for it. If the server was reinstalled, use 'Forget pairing' and connect again.";
        if (e instanceof ConnectException) return "Could not connect. Is the Roku Terminal host server running and the port open?";
        if (e instanceof SocketTimeoutException) return "No answer from the computer (timed out). Check the address, port and firewall.";
        if (e instanceof UnknownHostException) return "Unknown computer name: " + e.getMessage();
        if (e instanceof NoRouteToHostException) return "The computer is not reachable on this network.";
        if (e instanceof EOFException) return "The computer closed the connection.";
        String m = e.getMessage();
        return m == null || m.isEmpty() ? e.getClass().getSimpleName() : m;
    }

    // ---------------------------------------------------------------- HTTPS GET

    /** GET https://host:port/path, JSON body. pinnedPem null = accept any certificate (only for /v1/ca and /v1/info). */
    public static void getJson(final String host, final int port, final String path, final String pinnedPem,
                               final int timeoutMs, final Poster poster, final JsonCallback cb) {
        Thread t = new Thread(new Runnable() {
            public void run() {
                Map<String, Object> obj = null;
                String err = null;
                Socket s = null;
                try {
                    s = openSocket(host, port, pinnedPem, true, timeoutMs);
                    s.setSoTimeout(timeoutMs);
                    OutputStream out = s.getOutputStream();
                    out.write(("GET " + path + " HTTP/1.1\r\nHost: " + hostHeader(host, port)
                            + "\r\nConnection: close\r\nAccept: application/json\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
                    out.flush();
                    InputStream in = s.getInputStream();
                    String status = readLine(in);
                    int len = -1;
                    for (String h; (h = readLine(in)) != null && !h.isEmpty(); ) {
                        int c = h.indexOf(':');
                        if (c > 0 && h.substring(0, c).trim().equalsIgnoreCase("content-length"))
                            len = Integer.parseInt(h.substring(c + 1).trim());
                    }
                    ByteArrayOutputStream body = new ByteArrayOutputStream();
                    byte[] buf = new byte[8192];
                    int n;
                    while ((len < 0 || body.size() < len) && (n = in.read(buf)) > 0) body.write(buf, 0, n);
                    if (status == null || !status.contains(" 200")) err = "Unexpected answer from the computer: " + status;
                    else obj = Json.parseObject(new String(body.toByteArray(), StandardCharsets.UTF_8));
                } catch (Exception e) {
                    err = describe(e);
                } finally {
                    try { if (s != null) s.close(); } catch (IOException ignored) {}
                }
                final Map<String, Object> fo = obj;
                final String fe = err;
                poster.post(new Runnable() { public void run() { cb.done(fo, fe); } });
            }
        }, "https-get");
        t.setDaemon(true);
        t.start();
    }

    static String hostHeader(String host, int port) {
        return (host.contains(":") ? "[" + host + "]" : host) + ":" + port;
    }

    static String readLine(InputStream in) throws IOException {
        StringBuilder sb = new StringBuilder();
        int c;
        while ((c = in.read()) >= 0) {
            if (c == '\n') break;
            if (c != '\r') sb.append((char) c);
            if (sb.length() > 16384) throw new IOException("Header line too long");
        }
        if (c < 0 && sb.length() == 0) return null;
        return sb.toString();
    }

    // ---------------------------------------------------------------- transports

    public abstract static class Transport {
        protected final Poster poster;
        protected Listener listener;
        protected volatile boolean closed;   // closed on purpose by the app: no more callbacks
        private volatile boolean ended;      // the connection is gone (for any reason)
        protected volatile Socket socket;
        private final LinkedBlockingQueue<byte[]> outQ = new LinkedBlockingQueue<>();
        private static final byte[] STOP = new byte[0];
        private boolean closeReported;

        Transport(Poster poster) { this.poster = poster; }

        public void setListener(Listener l) { listener = l; }

        public void start() {
            Thread t = new Thread(new Runnable() { public void run() { runIo(); } }, "transport-read");
            t.setDaemon(true);
            t.start();
        }

        /** Connect, then read until closed. */
        private void runIo() {
            String reason;
            try {
                connect();
                if (closed) return;
                Thread w = new Thread(new Runnable() { public void run() { writeLoop(); } }, "transport-write");
                w.setDaemon(true);
                w.start();
                poster.post(new Runnable() { public void run() { if (!closed && listener != null) listener.onOpen(); } });
                readLoop();
                reason = "The computer closed the connection.";
            } catch (Exception e) {
                reason = closed ? "closed" : describe(e);
            }
            reportClose(reason);
        }

        protected void deliver(final String json) {
            final Map<String, Object> m;
            try { m = Json.parseObject(json); } catch (Exception e) { return; }
            if (m == null) return;
            poster.post(new Runnable() { public void run() { if (!closed && listener != null) listener.onMessage(m); } });
        }

        protected void reportClose(final String reason) {
            synchronized (this) { if (closeReported) return; closeReported = true; }
            ended = true;
            outQ.offer(STOP);
            try { if (socket != null) socket.close(); } catch (IOException ignored) {}
            // messages that arrived before the close are delivered first (same queue), then this
            poster.post(new Runnable() { public void run() { if (!closed && listener != null) listener.onClose(reason); } });
        }

        public void send(Map<String, Object> m) {
            if (closed || ended) return;
            outQ.offer(frame(Json.write(m)));
        }

        protected void enqueue(byte[] b) { if (!closed && !ended) outQ.offer(b); }

        private void writeLoop() {
            try {
                OutputStream out = socket.getOutputStream();
                while (true) {
                    byte[] b = outQ.take();
                    if (b == STOP) break;
                    out.write(b);
                    if (outQ.isEmpty()) out.flush();
                }
            } catch (Exception e) {
                reportClose(closed ? "closed" : describe(e));
            }
        }

        public void close() {
            if (closed) return;
            closed = true;
            byte[] goodbye = closeFrame();
            if (goodbye != null) outQ.offer(goodbye);
            outQ.offer(STOP);
            final Socket s = socket;
            // give the writer a moment to send the close frame, then drop the socket
            Thread t = new Thread(new Runnable() { public void run() {
                try { Thread.sleep(300); } catch (InterruptedException ignored) {}
                try { if (s != null) s.close(); } catch (IOException ignored) {}
            }});
            t.setDaemon(true);
            t.start();
        }

        public abstract String name();
        protected abstract void connect() throws Exception;
        protected abstract void readLoop() throws Exception;
        protected abstract byte[] frame(String json);
        protected byte[] closeFrame() { return null; }
    }

    /** Plain TCP: one JSON object per line. Only used when the user turned encryption off. */
    public static final class TcpTransport extends Transport {
        private final String host;
        private final int port;

        public TcpTransport(String host, int port, Poster poster) { super(poster); this.host = host; this.port = port; }

        public String name() { return "tcp"; }

        protected void connect() throws Exception { socket = openSocket(host, port, null, false, 10000); }

        protected void readLoop() throws Exception {
            InputStream in = socket.getInputStream();
            ByteArrayOutputStream line = new ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int n;
            while (!closed && (n = in.read(buf)) > 0) {
                for (int i = 0; i < n; i++) {
                    if (buf[i] == '\n') {
                        deliver(new String(line.toByteArray(), StandardCharsets.UTF_8));
                        line.reset();
                    } else line.write(buf[i]);
                }
            }
        }

        protected byte[] frame(String json) { return (json + "\n").getBytes(StandardCharsets.UTF_8); }
    }

    /** RFC 6455 client over TLS with the pinned CA. */
    public static final class WebSocketTransport extends Transport {
        private final String host;
        private final int port;
        private final String pinnedPem;
        private final SecureRandom rng = new SecureRandom();

        public WebSocketTransport(String host, int port, String pinnedPem, Poster poster) {
            super(poster);
            this.host = host; this.port = port; this.pinnedPem = pinnedPem;
        }

        public String name() { return "wss"; }

        protected void connect() throws Exception {
            socket = openSocket(host, port, pinnedPem, true, 10000);
            byte[] keyBytes = new byte[16];
            rng.nextBytes(keyBytes);
            String key = Crypto.base64Encode(keyBytes);
            OutputStream out = socket.getOutputStream();
            out.write(("GET /v1/ws HTTP/1.1\r\nHost: " + hostHeader(host, port) + "\r\nUpgrade: websocket\r\n"
                    + "Connection: Upgrade\r\nSec-WebSocket-Key: " + key + "\r\nSec-WebSocket-Version: 13\r\n\r\n")
                    .getBytes(StandardCharsets.US_ASCII));
            out.flush();
            socket.setSoTimeout(10000);
            InputStream in = socket.getInputStream();
            String status = readLine(in);
            if (status == null || !status.contains(" 101")) throw new IOException("The computer refused the secure connection: " + status);
            String accept = null;
            for (String h; (h = readLine(in)) != null && !h.isEmpty(); ) {
                int c = h.indexOf(':');
                if (c > 0 && h.substring(0, c).trim().equalsIgnoreCase("sec-websocket-accept")) accept = h.substring(c + 1).trim();
            }
            java.security.MessageDigest sha1 = java.security.MessageDigest.getInstance("SHA-1");
            String expect = Crypto.base64Encode(sha1.digest((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").getBytes(StandardCharsets.US_ASCII)));
            if (!expect.equals(accept)) throw new IOException("Invalid WebSocket answer from the computer");
            socket.setSoTimeout(0);
        }

        protected void readLoop() throws Exception {
            java.io.DataInputStream in = new java.io.DataInputStream(new java.io.BufferedInputStream(socket.getInputStream(), 32768));
            ByteArrayOutputStream msg = new ByteArrayOutputStream();
            while (!closed) {
                int b0 = in.readUnsignedByte(), b1 = in.readUnsignedByte();
                boolean fin = (b0 & 0x80) != 0;
                int op = b0 & 0x0f;
                long len = b1 & 0x7f;
                if (len == 126) len = in.readUnsignedShort();
                else if (len == 127) len = in.readLong();
                if (len < 0 || len > (64 << 20)) throw new IOException("Message too large");
                byte[] mask = null;
                if ((b1 & 0x80) != 0) { mask = new byte[4]; in.readFully(mask); }
                byte[] p = new byte[(int) len];
                in.readFully(p);
                if (mask != null) for (int i = 0; i < p.length; i++) p[i] ^= mask[i & 3];
                if (op == 8) return;                              // close
                if (op == 9) { sendRaw(10, p); continue; }       // ping -> pong
                if (op == 10) continue;
                if (op == 1 || op == 2) msg.reset();
                else if (op != 0) continue;
                msg.write(p);
                if (fin) {
                    deliver(new String(msg.toByteArray(), StandardCharsets.UTF_8));
                    msg.reset();
                }
            }
        }

        private void sendRaw(int op, byte[] p) { enqueue(encode(op, p)); }

        protected byte[] frame(String json) { return encode(1, json.getBytes(StandardCharsets.UTF_8)); }

        protected byte[] closeFrame() { return encode(8, new byte[]{0x03, (byte) 0xe8}); }

        private byte[] encode(int op, byte[] p) {
            ByteArrayOutputStream f = new ByteArrayOutputStream(p.length + 14);
            f.write(0x80 | op);
            if (p.length < 126) f.write(0x80 | p.length);
            else if (p.length < 65536) { f.write(0x80 | 126); f.write(p.length >> 8); f.write(p.length & 255); }
            else {
                f.write(0x80 | 127);
                for (int i = 7; i >= 0; i--) f.write((int) (((long) p.length >> (8 * i)) & 255));
            }
            byte[] mask = new byte[4];
            rng.nextBytes(mask);
            f.write(mask, 0, 4);
            for (int i = 0; i < p.length; i++) f.write(p[i] ^ mask[i & 3]);
            return f.toByteArray();
        }
    }
}
