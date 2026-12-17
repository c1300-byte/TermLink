/*
 * Roku Terminal host server
 * Copyright (C) 2026 Roku Terminal contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.rokuterminal.server.net;

import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicBoolean;

/** Plain TCP transport: one JSON message per line ("\n" terminated, ASCII). */
public final class LineConnection implements Connection {
    private static final int MAX_LINE = 4 * 1024 * 1024;
    private static final String POISON = "\u0000close";

    private final Socket socket;
    private volatile Handler handler;
    private final LinkedBlockingQueue<String> out = new LinkedBlockingQueue<>();
    private final AtomicBoolean closed = new AtomicBoolean();
    private volatile boolean clean;

    public LineConnection(Socket s) { this.socket = s; }

    @Override public void setHandler(Handler h) { this.handler = h; }

    /** Starts reader and writer threads. Call after setHandler. */
    public void start() {
        Thread w = new Thread(this::writeLoop, "tcp-writer-" + socket.getInetAddress().getHostAddress());
        w.setDaemon(true);
        w.start();
        Thread r = new Thread(this::readLoop, "tcp-reader-" + socket.getInetAddress().getHostAddress());
        r.setDaemon(true);
        r.start();
    }

    private void readLoop() {
        String reason = "connection closed by the TV";
        try (InputStream in = socket.getInputStream()) {
            ByteArrayOutputStream line = new ByteArrayOutputStream(256);
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                int start = 0;
                for (int i = 0; i < n; i++) {
                    if (buf[i] == '\n') {
                        line.write(buf, start, i - start);
                        String msg = line.toString(StandardCharsets.UTF_8).trim();
                        line.reset();
                        start = i + 1;
                        if (!msg.isEmpty() && handler != null) handler.onMessage(msg);
                    }
                }
                line.write(buf, start, n - start);
                if (line.size() > MAX_LINE) { reason = "message too large"; break; }
            }
        } catch (IOException e) {
            reason = "network error: " + e.getMessage();
        }
        finish(reason);
    }

    private void writeLoop() {
        try (OutputStream os = new BufferedOutputStream(socket.getOutputStream(), 16384)) {
            for (;;) {
                String m = out.take();
                if (m == POISON) break;
                os.write(m.getBytes(StandardCharsets.UTF_8));
                os.write('\n');
                String next;
                while ((next = out.poll()) != null) {
                    if (next == POISON) { os.flush(); return; }
                    os.write(next.getBytes(StandardCharsets.UTF_8));
                    os.write('\n');
                }
                os.flush();
            }
            os.flush();
        } catch (IOException | InterruptedException e) {
            finish("network error while sending");
        } finally {
            try { socket.close(); } catch (IOException ignored) { }
        }
    }

    @Override public void send(String json) { if (!closed.get()) out.add(json); }

    /** Send then close after the queue drains (used for refusals and goodbyes). */
    public void sendAndClose(String json, String reason) {
        clean = true;
        send(json);
        out.add(POISON);
        finish(reason);
    }

    @Override public void close(String reason) {
        clean = true;
        out.add(POISON);
        finish(reason);
    }

    private void finish(String reason) {
        if (closed.compareAndSet(false, true)) {
            out.add(POISON);
            Handler h = handler;
            if (h != null) h.onClosed(reason, clean);
            // give the writer a moment to flush queued messages, then close the socket
            Thread t = new Thread(() -> {
                try { Thread.sleep(500); } catch (InterruptedException ignored) { }
                try { socket.close(); } catch (IOException ignored) { }
            }, "tcp-closer");
            t.setDaemon(true);
            t.start();
        }
    }

    @Override public InetAddress remoteAddress() { return socket.getInetAddress(); }
    @Override public boolean encrypted() { return false; }
    @Override public String transport() { return "tcp"; }
}
