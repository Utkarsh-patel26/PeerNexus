package com.example.jtorrent.core;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.jtorrent.encryption.EncryptionMode;
import com.example.jtorrent.scheduler.PeerConnectionManager;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.Socket;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(15)
class InboundListenerLifecycleTest {

    private final PeerConnectionManager limits = new PeerConnectionManager();

    @AfterEach
    void stopManager() {
        limits.shutdown();
    }

    @Test
    void acceptedTransportsShareThePendingLimitAndClosingReleasesTheSocket() throws Exception {
        try (InboundListener listener = listener(1, 10_000); PendingSocket pending = new PendingSocket()) {
            listener.serveAccepted(pending);
            assertThat(pending.readStarted.await(3, TimeUnit.SECONDS)).isTrue();
            try (Socket other = new Socket(InetAddress.getLoopbackAddress(), listener.getPort())) {
                other.setSoTimeout(3000);
                assertThat(other.getInputStream().read()).isEqualTo(-1);
            }
            listener.close();
            assertThat(pending.closed.await(3, TimeUnit.SECONDS)).isTrue();
        }
    }

    @Test
    void deadlineClosesAnUnfinishedHandshakeEvenWhenTheTransportDoesNotTimeOut() throws Exception {
        try (InboundListener listener = listener(1, 1000); PendingSocket pending = new PendingSocket()) {
            listener.serveAccepted(pending);
            assertThat(pending.readStarted.await(3, TimeUnit.SECONDS)).isTrue();
            assertThat(pending.closed.await(5, TimeUnit.SECONDS)).isTrue();
            try (PendingSocket next = new PendingSocket()) {
                listener.serveAccepted(next);
                assertThat(next.readStarted.await(3, TimeUnit.SECONDS)).isTrue();
            }
        }
    }

    @Test
    void invalidAddressKeepsBothListenersClosedAndCorrectedBindUsesOnlySelectedAddress() throws Exception {
        var config = new com.example.jtorrent.config.Config();
        config.setUpnpEnabled(false);
        config.setLsdEnabled(false);
        config.setDhtEnabled(false);
        config.setListenAddress("localhost");
        config.setPort(com.example.jtorrent.support.FreePorts.next());
        var manager = new TorrentSessionManager(config);
        try {
            manager.startListening();
            assertThat(manager.isListening()).isFalse();
            assertThat(manager.udpPort()).isNull();

            config.setListenAddress("127.0.0.1");
            manager.startListening();
            int port = config.getPort();
            assertThat(manager.getListenPort()).isEqualTo(port);
            assertThat(manager.udpPort().localPort()).isEqualTo(port);
            assertIsolated(port);
        } finally {
            manager.shutdown();
        }
    }

    @Test
    void loopbackSkipsPhysicalDiscoveryAndSamePortRebindClosesThePreviousAddress() throws Exception {
        var config = new com.example.jtorrent.config.Config();
        config.setLsdEnabled(true);
        config.setDhtEnabled(false);
        config.setListenAddress("127.0.0.1");
        int port = com.example.jtorrent.support.FreePorts.next();
        config.setPort(port);
        var manager = new TorrentSessionManager(config);
        try {
            manager.startListening();
            var original = manager.udpPort();
            assertThat(manager.localDiscoveryRunning()).isFalse();
            config.setListenAddress("127.0.0.2");
            manager.rebindListener();
            assertThat(manager.localDiscoveryRunning()).isFalse();
            assertThat(manager.udpPort()).isNotNull().isNotSameAs(original);
            InetAddress first = InetAddress.getByName("127.0.0.1");
            try (var tcp = new java.net.ServerSocket(port, 1, first);
                 var udp = new java.net.DatagramSocket(port, first);
                 var connected = new Socket("127.0.0.2", port)) {
                assertThat(tcp.isBound() && udp.isBound() && connected.isConnected()).isTrue();
            }
            config.setListenAddress("localhost");
            manager.rebindListener();
            assertThat(manager.isListening()).isFalse();
            assertThat(manager.udpPort()).isNull();
            config.setListenAddress("127.0.0.1");
            manager.rebindListener();
            assertThat(manager.getListenPort()).isEqualTo(port);
        } finally {
            manager.shutdown();
        }
        manager.startListening();
        assertThat(manager.isListening()).isFalse();
    }

    @Test
    void standaloneSessionAlsoBindsOnlyTheChosenAddress(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir)
            throws Exception {
        var config = new com.example.jtorrent.config.Config();
        config.setListenAddress("127.0.0.1");
        config.setPort(com.example.jtorrent.support.FreePorts.next());
        config.setStateDirectory(dir.resolve("state").toString());
        config.setDhtEnabled(false);
        config.setLsdEnabled(false);
        config.setUpnpEnabled(false);
        var fixture = com.example.jtorrent.support.TorrentFixture.createMultiFile(
                java.nio.file.Files.createDirectories(dir.resolve("src")), new long[] {40_000, 25_001}, 16384,
                "http://127.0.0.1:1/announce");
        var session = new TorrentSession(fixture.torrentPath.toUri(), java.nio.file.Files.createDirectories(
                dir.resolve("out")), config, com.example.jtorrent.logging.Logger.getLogger("bind"),
                new com.example.jtorrent.support.ManualPeriodic());
        session.setFallbackTrackersEnabled(false);
        try (var running = new com.example.jtorrent.support.RunningSession(session)) {
            org.awaitility.Awaitility.await().until(session::isAcceptingPeers);
            assertThat(running.failure()).isNull();
            assertIsolated(config.getPort());
        }
    }

    private static void assertIsolated(int port) throws IOException {
        InetAddress other = InetAddress.getByName("127.0.0.2");
        try (Socket connected = new Socket("127.0.0.1", port);
             var tcp = new java.net.ServerSocket(port, 1, other);
             var udp = new java.net.DatagramSocket(port, other)) {
            assertThat(connected.isConnected()).isTrue();
            assertThat(tcp.getInetAddress()).isEqualTo(other);
            assertThat(udp.getLocalAddress()).isEqualTo(other);
        }
    }

    @Test
    void bindAddressAcceptsIpLiteralsOnly() throws Exception {
        assertThat(InboundListener.bindAddress("::1").isLoopbackAddress()).isTrue();
        assertThat(InboundListener.bindAddress("0.0.0.0").isAnyLocalAddress()).isTrue();
        for (String invalid : List.of("", "localhost", "300.1.1.1", "127.0.0.1:80")) {
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> InboundListener.bindAddress(invalid))
                    .isInstanceOf(IOException.class).hasMessageContaining("listenAddress");
        }
    }

    private InboundListener listener(int limit, int timeoutMillis) throws IOException {
        return new InboundListener(0, address -> false, hash -> null, limits,
            () -> EncryptionMode.DISABLED, List::of, () -> null, limit, timeoutMillis, null);
    }

    private static final class PendingSocket extends Socket {
        private final CountDownLatch readStarted = new CountDownLatch(1);
        private final CountDownLatch closed = new CountDownLatch(1);

        @Override
        public void setSoTimeout(int timeout) {
            // The listener supplies the total deadline even when the transport has no read timer.
        }

        @Override
        public InputStream getInputStream() {
            return new InputStream() {
                @Override
                public int read() throws IOException {
                    readStarted.countDown();
                    try {
                        closed.await();
                        return -1;
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new IOException(e);
                    }
                }
            };
        }

        @Override
        public OutputStream getOutputStream() {
            return OutputStream.nullOutputStream();
        }

        @Override
        public void close() throws IOException {
            super.close();
            closed.countDown();
        }
    }
}
