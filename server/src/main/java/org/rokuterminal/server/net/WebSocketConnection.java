/*
 * Roku Terminal host server
 * Copyright (C) 2026 Roku Terminal contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.rokuterminal.server.net;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicBoolean;

/** RFC 6455 WebSocket server side (text frames carry one JSON message each). Used over TLS ("wss"). */
public final class WebSocketConnection implements Connection {
    private static final int MAX_MESSAGE = 4 * 1024 * 1024;
    private static final byte[] POISON = new byte[0];

    private final Socket socket;
    private final InputStream in;
    private final OutputStream os;
    private volatile Handler handler;
    private final LinkedBlockingQueue<byte[]> out = new LinkedBlockingQueue<>();
    private final AtomicBoolean closed = new AtomicBoolean();
    private volatile boolean clean;

    WebSocketConnection(Socket socket, InputStream in, OutputStream os) {
        this.socket = socket; this.in = in; this.os = os;
    }

    @Override public void setHandler(Handler h) { handler = h; }

    void start() {
        Thread w = new Thread(this::writeLoop, "wss-writer");
        w.setDaemon(true);
        w.start();
        readLoop(); // runs on the accepting connection thread
    }

    private void readLoop() {
        String reason = "connection closed by the TV";
        DataInputStream din = new DataInputStream(in);
        ByteArrayOutputStream msg = new ByteArrayOutputStream();
        int msgOpcode = 0;
        try {
            for (;;) {
                int b0 = din.readUnsignedByte(), b1 = din.readUnsignedByte();
                boolean fin = (b0 & 0x80) != 0;
                int opcode = b0 & 0x0f;
                boolean masked = (b1 & 0x80) != 0;
                long len = b1 & 0x7f;
                if (len == 126) len = din.readUnsignedShort();
                else if (len == 127) len = din.readLong();
                if (len < 0 || len > MAX_MESSAGE) { reason = "frame too large"; break; }
                byte[] mask = new byte[4];
                if (masked) din.readFully(mask);
                byte[] payload = new byte[(int) len];
                din.readFully(payload);
                if (masked) for (int i = 0; i < payload.length; i++) payload[i] ^= mask[i & 3];
                if (opcode == 8) { clean = true; reason = "closed by the TV"; queueFrame(8, new byte[0]); break; }
                if (opcode == 9) { queueFrame(10, payload); continue; }
                if (opcode == 10) continue;
                if (opcode == 1 || opcode == 2) { msg.reset(); msgOpcode = opcode; }
                else if (opcode != 0) continue;
                msg.write(payload);
                if (msg.size() > MAX_MESSAGE) { reason = "message too large"; break; }
                if (fin && msgOpcode != 0) {
                    String text = msg.toString(StandardCharsets.UTF_8).trim();
                    msg.reset();
                    if (!text.isEmpty() && handler != null) handler.onMessage(text);
                }
            }
        } catch (IOException e) {
            if (!closed.get()) reason = "network error: " + e.getMessage();
        }
        finish(reason);
    }

    private void queueFrame(int opcode, byte[] payload) {
        int len = payload.length;
        byte[] f;
        int off;
        if (len < 126) { f = new byte[2 + len]; f[1] = (byte) len; off = 2; }
        else if (len < 65536) { f = new byte[4 + len]; f[1] = 126; f[2] = (byte) (len >> 8); f[3] = (byte) len; off = 4; }
        else {
            f = new byte[10 + len]; f[1] = 127;
            for (int i = 0; i < 8; i++) f[2 + i] = (byte) (((long) len) >>> (56 - 8 * i));
            off = 10;
        }
        f[0] = (byte) (0x80 | opcode);
        System.arraycopy(payload, 0, f, off, len);
        out.add(f);
    }

    private void writeLoop() {
        try {
            for (;;) {
                byte[] f = out.take();
                if (f == POISON) break;
                os.write(f);
                byte[] next;
                while ((next = out.poll()) != null) {
                    if (next == POISON) { os.flush(); return; }
                    os.write(next);
                }
                os.flush();
            }
        } catch (IOException | InterruptedException e) {
            finish("network error while sending");
        } finally {
            try { socket.close(); } catch (IOException ignored) { }
        }
    }

    @Override public void send(String json) {
        if (!closed.get()) queueFrame(1, json.getBytes(StandardCharsets.UTF_8));
    }

    @Override public void close(String reason) {
        clean = true;
        queueFrame(8, new byte[]{0x03, (byte) 0xe8});
        out.add(POISON);
        finish(reason);
    }

    private void finish(String reason) {
        if (closed.compareAndSet(false, true)) {
            out.add(POISON);
            Handler h = handler;
            if (h != null) h.onClosed(reason, clean);
            Thread t = new Thread(() -> {
                try { Thread.sleep(500); } catch (InterruptedException ignored) { }
                try { socket.close(); } catch (IOException ignored) { }
            }, "wss-closer");
            t.setDaemon(true);
            t.start();
        }
    }

    @Override public InetAddress remoteAddress() { return socket.getInetAddress(); }
    @Override public boolean encrypted() { return true; }
    @Override public String transport() { return "wss"; }
}
