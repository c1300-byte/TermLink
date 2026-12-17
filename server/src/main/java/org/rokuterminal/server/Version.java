/*
 * Roku Terminal host server
 * Copyright (C) 2026 Roku Terminal contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.rokuterminal.server;

/** Release and protocol versions. See docs/NETWORK_PROTOCOL.md "Versioning". */
public final class Version {
    private Version() {}
    public static final String APP = "0.1.0";
    public static final int PROTOCOL_MAJOR = 1;
    public static final int PROTOCOL_MINOR = 0;
}
