/*
 * Roku Terminal host server
 * Copyright (C) 2026 Roku Terminal contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.rokuterminal.server.net;

import java.net.InetAddress;

/**
 * A message-oriented client connection. Every transport (plain TCP lines,
 * secure WebSocket, HTTPS long-polling) carries the same JSON messages
 * described in docs/NETWORK_PROTOCOL.md.
 */
public interface Connection {

    interface Handler {
        void onMessage(String json);
        /** @param clean true if the client said goodbye, false on network failure */
        void onClosed(String reason, boolean clean);
    }

    void setHandler(Handler h);

    /** Queue a JSON message for delivery. Thread-safe; never blocks for long. */
    void send(String json);

    /** Close the connection; the handler's onClosed is called once. */
    void close(String reason);

    InetAddress remoteAddress();

    boolean encrypted();

    /** "tcp", "wss" or "https-poll". */
    String transport();
}
