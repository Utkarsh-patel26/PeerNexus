package com.example.jtorrent.support;

import java.io.IOException;
import java.net.DatagramSocket;
import java.net.ServerSocket;
import java.util.HashSet;
import java.util.Set;
import java.util.function.IntSupplier;

/**
 * Ports for tests. A port is only handed out when it can be bound for TCP <em>and</em> UDP (the client listens on
 * both with the same number, and the operating system keeps separate books for the two), and never twice in the same
 * run.
 */
public final class FreePorts {

    private static final Set<Integer> HANDED_OUT = new HashSet<>();

    private FreePorts() {
    }

    /** A port that is free for both TCP and UDP right now. */
    public static int next() throws IOException {
        return next(FreePorts::askTheSystem);
    }

    /** Like {@link #next()}, but the candidates come from {@code candidates} (so a test can offer bad ones). */
    static synchronized int next(IntSupplier candidates) throws IOException {
        for (int attempt = 0; attempt < 1000; attempt++) {
            int port = candidates.getAsInt();
            if (!HANDED_OUT.contains(port) && freeForBoth(port)) {
                HANDED_OUT.add(port);
                return port;
            }
        }
        throw new IOException("no port that is free for both TCP and UDP");
    }

    private static int askTheSystem() {
        try (ServerSocket probe = new ServerSocket(0)) {
            return probe.getLocalPort();
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    private static boolean freeForBoth(int port) {
        try (ServerSocket tcp = new ServerSocket(port); DatagramSocket udp = new DatagramSocket(port)) {
            return tcp.getLocalPort() == port && udp.getLocalPort() == port;
        } catch (IOException e) {
            return false;
        }
    }
}
