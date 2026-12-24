package com.example.jtorrent.support;

import java.io.IOException;
import java.net.DatagramSocket;
import java.net.ServerSocket;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.IntSupplier;

/**
 * Ports for tests. A port is only handed out when it can be bound for TCP <em>and</em> UDP (the client listens on
 * both with the same number, and the operating system keeps separate books for the two), and never twice in the same
 * run. The ports are below the ones the system gives to sockets that ask for any port (from 32768 on Linux, from 49152
 * on Windows and macOS): one of those could be taken by a tracker or a peer of the test before the client listens on it.
 */
public final class FreePorts {

    static final int FIRST = 20_000;
    static final int LAST = 32_000;

    private static final Set<Integer> HANDED_OUT = new HashSet<>();

    private FreePorts() {
    }

    /** A port that is free for both TCP and UDP right now. */
    public static int next() throws IOException {
        return next(FreePorts::belowTheSystemsOwn);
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

    /** Random, so that two test runs on one computer seldom try the same port at the same moment. */
    static int belowTheSystemsOwn() {
        return ThreadLocalRandom.current().nextInt(FIRST, LAST);
    }

    static boolean freeForBoth(int port) {
        try (ServerSocket tcp = new ServerSocket(port); DatagramSocket udp = new DatagramSocket(port)) {
            return tcp.getLocalPort() == port && udp.getLocalPort() == port;
        } catch (IOException e) {
            return false;
        }
    }
}
