package com.example.jtorrent.core;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.jtorrent.config.Config;
import com.example.jtorrent.logging.Logger;
import com.example.jtorrent.metadata.TorrentCreator;
import com.example.jtorrent.parser.BencodeParser;
import com.sun.net.httpserver.HttpServer;
import java.io.DataInputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

class TorrentSessionPeerIdTest {

    @TempDir
    Path tempDir;

    private TorrentSession sessionFor(URI input, Config config) {
        return new TorrentSession(input, tempDir, config, Logger.getLogger("peer-id-test"));
    }

    @Test
    void peerIdHasClientPrefixAndTwelveRandomNonZeroTrailingBytes() {
        byte[] id = sessionFor(URI.create("file:///none.torrent"), new Config()).getPeerId();

        assertThat(id).hasSize(20);
        assertThat(new String(id, 0, 8, StandardCharsets.US_ASCII)).isEqualTo("-PN0100-");
        assertThat(Arrays.copyOfRange(id, 8, 20)).isNotEqualTo(new byte[12]);
        for (int i = 8; i < 20; i++) {
            assertThat(id[i]).as("byte %d is printable", i).isBetween((byte) 0x21, (byte) 0x7e);
        }
    }

    @Test
    void peerIdIsStableForTheLifetimeOfASession() {
        TorrentSession session = sessionFor(URI.create("file:///none.torrent"), new Config());

        assertThat(session.getPeerId()).isEqualTo(session.getPeerId());
    }

    @Test
    void differentSessionsGetDifferentPeerIds() {
        byte[] first = sessionFor(URI.create("file:///a.torrent"), new Config()).getPeerId();
        byte[] second = sessionFor(URI.create("file:///b.torrent"), new Config()).getPeerId();

        assertThat(first).isNotEqualTo(second);
    }

    @Test
    @Timeout(60)
    void trackerAnnouncesAndPeerHandshakeCarryTheSameRandomPeerId() throws Exception {
        // Fake peer that records the 68-byte handshake it receives.
        ServerSocket fakePeer = new ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"));
        CountDownLatch handshakeSeen = new CountDownLatch(1);
        byte[][] handshakePeerId = new byte[1][];
        ExecutorService pool = Executors.newCachedThreadPool();
        pool.submit(() -> {
            try (var socket = fakePeer.accept()) {
                byte[] handshake = new byte[68];
                new DataInputStream(socket.getInputStream()).readFully(handshake);
                handshakePeerId[0] = Arrays.copyOfRange(handshake, 48, 68);
                handshakeSeen.countDown();
            } catch (Exception ignored) {
                // test ends by closing the socket
            }
            return null;
        });

        // Fake HTTP tracker that records the peer_id of every announce and returns the fake peer.
        List<byte[]> announcedPeerIds = new CopyOnWriteArrayList<>();
        HttpServer tracker = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        tracker.createContext("/announce", exchange -> {
            for (String pair : exchange.getRequestURI().getRawQuery().split("&")) {
                if (pair.startsWith("peer_id=")) {
                    announcedPeerIds.add(URLDecoder.decode(pair.substring(8),
                            StandardCharsets.ISO_8859_1).getBytes(StandardCharsets.ISO_8859_1));
                }
            }
            byte[] compact = new byte[6];
            compact[0] = 127;
            compact[3] = 1;
            compact[4] = (byte) (fakePeer.getLocalPort() >> 8);
            compact[5] = (byte) fakePeer.getLocalPort();
            byte[] body;
            try {
                body = BencodeParser.encode(Map.of("interval", 1800L, "peers", compact));
            } catch (com.example.jtorrent.parser.BencodeException e) {
                throw new java.io.IOException(e);
            }
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        tracker.start();

        Path content = tempDir.resolve("data.bin");
        Files.write(content, new byte[3 * 16384]);
        Path torrent = tempDir.resolve("data.torrent");
        new TorrentCreator.Builder()
                .addTracker("http://127.0.0.1:" + tracker.getAddress().getPort() + "/announce")
                .setPieceSize(16384)
                .build()
                .createTorrent(content, torrent, null);

        int listenPort;
        try (ServerSocket probe = new ServerSocket(0)) {
            listenPort = probe.getLocalPort();
        }
        Config config = new Config();
        config.setPort(listenPort);
        config.setDhtEnabled(false);
        config.setStateDirectory(tempDir.resolve("state").toString());
        Path downloads = tempDir.resolve("downloads");
        TorrentSession session = new TorrentSession(torrent.toUri(), downloads, config,
                Logger.getLogger("peer-id-e2e"));
        Thread runner = new Thread(() -> {
            try {
                session.start();
            } catch (Exception ignored) {
                // session is stopped by the test
            }
        }, "session-runner");
        runner.setDaemon(true);
        runner.start();

        try {
            assertThat(handshakeSeen.await(30, TimeUnit.SECONDS)).as("peer handshake received").isTrue();
        } finally {
            session.stop();
            runner.join(10_000);
            tracker.stop(0);
            fakePeer.close();
            pool.shutdownNow();
        }

        assertThat(announcedPeerIds).isNotEmpty();
        byte[] expected = session.getPeerId();
        assertThat(Arrays.copyOfRange(expected, 8, 20)).isNotEqualTo(new byte[12]);
        for (byte[] announced : announcedPeerIds) {
            assertThat(announced).isEqualTo(expected);
        }
        assertThat(handshakePeerId[0]).isEqualTo(expected);
    }
}
