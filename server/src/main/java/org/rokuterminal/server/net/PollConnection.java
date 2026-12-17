/*
 * Roku Terminal host server
 * Copyright (C) 2026 Roku Terminal contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.rokuterminal.server.net;

import java.net.InetAddress;
import java.util.ArrayList;
import java.util.ArrayDeque;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import org.rokuterminal.server.util.Json;

/**
 * HTTPS long-polling transport, for Roku OS versions without roWebSocket.
 * Server-to-TV messages are numbered; the TV acknowledges the highest number it
 * processed in each poll so a lost HTTP response is simply re-delivered.
 */
public final class PollConnection implements Connection {
    static final long POLL_WAIT_MS = 20_000;
    static final long DEAD_AFTER_MS = 45_000;

    final String id;
    private final InetAddress remote;
    private volatile Handler handler;
    private final ArrayDeque<Object[]> pending = new ArrayDeque<>(); // {Long seq, String json}
    private long nextSeq = 1;
    private volatile long lastPoll = System.currentTimeMillis();
    private final AtomicBoolean closed = new AtomicBoolean();
    private volatile String closeReason;

    PollConnection(String id, InetAddress remote) { this.id = id; this.remote = remote; }

    @Override public void setHandler(Handler h) { handler = h; }

    void received(List<Object> messages) {
        lastPoll = System.currentTimeMillis();
        Handler h = handler;
        if (h == null) return;
        for (Object o : messages) h.onMessage(o instanceof String ? (String) o : Json.write(o));
    }

    /** Blocks up to POLL_WAIT_MS for messages newer than {@code ack}; returns the response body. */
    String poll(long ack) throws InterruptedException {
        lastPoll = System.currentTimeMillis();
        long deadline = System.currentTimeMillis() + POLL_WAIT_MS;
        synchronized (pending) {
            while (!pending.isEmpty() && (Long) pending.peekFirst()[0] <= ack) pending.pollFirst();
            while (pending.isEmpty() && !closed.get()) {
                long w = deadline - System.currentTimeMillis();
                if (w <= 0) break;
                pending.wait(w);
            }
            // brief coalescing window so a burst of output goes out in one response
            if (!pending.isEmpty() && !closed.get()) pending.wait(10);
            StringBuilder sb = new StringBuilder("{\"seq\":");
            long last = ack;
            List<String> msgs = new ArrayList<>();
            for (Object[] p : pending) { msgs.add((String) p[1]); last = (Long) p[0]; }
            sb.append(last).append(",\"closed\":").append(closed.get() && pending.isEmpty() ? "true" : "false").append(",\"m\":[");
            for (int i = 0; i < msgs.size(); i++) { if (i > 0) sb.append(','); sb.append(msgs.get(i)); }
            sb.append("]}");
            lastPoll = System.currentTimeMillis();
            return sb.toString();
        }
    }

    boolean isDead() {
        return closed.get() || System.currentTimeMillis() - lastPoll > DEAD_AFTER_MS;
    }

    void expire() { finish("the TV stopped polling (network interruption)", false); }

    @Override public void send(String json) {
        if (closed.get()) return;
        synchronized (pending) {
            pending.addLast(new Object[]{nextSeq++, json});
            if (pending.size() > 5000) pending.pollFirst(); // the TV is gone or far behind
            pending.notifyAll();
        }
    }

    @Override public void close(String reason) { finish(reason, true); }

    void clientClosed() { finish("closed by the TV", true); }

    private void finish(String reason, boolean clean) {
        if (closed.compareAndSet(false, true)) {
            closeReason = reason;
            synchronized (pending) { pending.notifyAll(); }
            Handler h = handler;
            if (h != null) h.onClosed(reason, clean);
        }
    }

    boolean isClosed() { return closed.get(); }

    @Override public InetAddress remoteAddress() { return remote; }
    @Override public boolean encrypted() { return true; }
    @Override public String transport() { return "https-poll"; }
}
