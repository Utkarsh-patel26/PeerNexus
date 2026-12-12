package com.example.jtorrent.relay;

import com.example.jtorrent.identity.IdentityStore;
import com.example.jtorrent.identity.NodeIdentity;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.LinkedBlockingQueue;

/** Helpers shared by the relay tests. */
final class RelayTestSupport {

    private RelayTestSupport() {
    }

    static NodeIdentity identity(Path dir, String name) throws Exception {
        return new IdentityStore(Files.createDirectories(dir.resolve(name))).loadOrCreate();
    }

    static RelayServer started(RelayConfig config) throws Exception {
        RelayServer server = new RelayServer(config.bindAddress("127.0.0.1").ports(0, 0, 0));
        server.start();
        return server;
    }

    static InetSocketAddress address(RelayServer server) {
        return new InetSocketAddress("127.0.0.1", server.tcpPort());
    }

    /** A node that accepts every connect request and records the sessions it was given. */
    static final class Acceptor implements RelayClient.Incoming {
        final LinkedBlockingQueue<RelaySession> sessions = new LinkedBlockingQueue<>();
        final CopyOnWriteArrayList<byte[]> tags = new CopyOnWriteArrayList<>();
        volatile boolean accepting = true;

        @Override
        public boolean accept(byte[] fromNodeId, byte[] tag) {
            tags.add(tag);
            return accepting;
        }

        @Override
        public void opened(RelaySession session, byte[] fromNodeId, byte[] tag) {
            sessions.add(session);
        }
    }
}
