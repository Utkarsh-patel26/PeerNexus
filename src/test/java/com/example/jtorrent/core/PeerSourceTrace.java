package com.example.jtorrent.core;

import com.example.jtorrent.config.Config;
import com.example.jtorrent.web.TorrentController;
import com.example.jtorrent.metadata.TorrentCreator;
import com.example.jtorrent.parser.BencodeParser;
import com.example.jtorrent.parser.TorrentFile;
import com.example.jtorrent.persistence.DownloadList;
import com.example.jtorrent.support.FakeHttpTracker;
import com.example.jtorrent.support.FakeSeeder;
import com.example.jtorrent.support.FreePorts;
import java.util.function.BooleanSupplier;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

/** Controlled by scripts/bench/peer_source_linux.sh in a disposable network namespace. */
public final class PeerSourceTrace {
    private static void await(String phase, BooleanSupplier condition) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(25);
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() >= deadline) {
                throw new AssertionError(phase);
            }
            java.util.concurrent.locks.LockSupport.parkNanos(25_000_000L);
        }
    }

    private static void step(String phase) throws Exception {
        System.out.println("STEP " + phase);
        if (System.in.read() != 'y') {
            throw new AssertionError("Controller disconnected");
        }
    }

    private static void stopped(TorrentSession session, TorrentController api) throws Exception {
        stopped(session, api, "Restore the configured address");
    }

    private static void stopped(TorrentSession session, TorrentController api, String message) throws Exception {
        long start = System.nanoTime();
        await(message, () -> !session.isRunning() && session.getSessionError() != null
                && api.list().contains("ERROR") && api.list().contains(message));
        if (System.nanoTime() - start > TimeUnit.SECONDS.toNanos(6)) {
            throw new AssertionError("Delayed source failure");
        }
    }

    private static void serve(TorrentFile torrent, byte[] bytes) throws Exception {
        try (FakeSeeder peer = new FakeSeeder(torrent.infoHash(), bytes, 16384, "192.0.2.1")
                .withMetadata(BencodeParser.encode(torrent.infoMap())).gated()) {
            System.out.println("STEP " + peer.address().getPort());
            await("remote block request", () -> !peer.requestedBlocks().isEmpty());
            step("requested");
            peer.release();
            step("released");
            if (peer.clientSources().size() < 2 || peer.clientSources().stream().anyMatch(ip -> !ip.equals("192.0.2.9"))) {
                throw new AssertionError("Unexpected remote peer source");
            }
            System.out.println("PASS remote peer");
        }
    }

    private static void vpn(TorrentSessionManager manager, TorrentSession session, TorrentController api,
                            String hash, Path payload, java.net.InetSocketAddress remote) throws Exception {
        if (System.getProperty("jdk.net.hosts.file") == null) {
            throw new AssertionError("Missing isolated hosts file");
        }
        try {
            java.net.InetAddress.getByName("absent.invalid");
            throw new AssertionError("Unexpected DNS answer");
        } catch (java.net.UnknownHostException expected) {
            // Only the launcher hosts file is available.
        }
        manager.startTorrent(hash);
        await("initial download", () -> session.getConnectedPeerCount() > 0);
        step("remove-route");
        stopped(session, api, "VPN route unavailable");
        manager.startTorrent(hash);
        stopped(session, api, "VPN route unavailable");
        try (var socket = com.example.jtorrent.net.PeerTcpSource.configured().socket(false)) {
            socket.connect(remote, 2000);
            throw new AssertionError("Dial attempted without the route");
        } catch (java.net.BindException expected) {
            if (!expected.getMessage().contains("VPN route unavailable")) {
                throw expected;
            }
        }
        step("restore-route");
        if (session.isRunning() || session.isComplete()) {
            throw new AssertionError("Unexpected automatic retry");
        }
        manager.startTorrent(hash);
        await("resumed download", session::isComplete);
        if (Files.mismatch(payload, payload.resolveSibling("out").resolve(payload.getFileName())) != -1) {
            throw new AssertionError("Downloaded bytes differ");
        }
        System.out.println("PASS tunnel and session recovery");
    }

    public static void main(String[] args) throws Exception {
        Path root = Path.of(System.getProperty("user.home"));
        byte[] bytes = new byte[32768];
        new java.util.Random(42).nextBytes(bytes);
        Path payload = Files.write(root.resolve("fixture.bin"), bytes);
        Path file = root.resolve("fixture.torrent");
        try (FakeHttpTracker tracker = new FakeHttpTracker()) {
            new TorrentCreator.Builder().addTracker(tracker.announceUrl()).setPrivate(true)
                    .setPieceSize(16384).build().createTorrent(payload, file, null);
            TorrentFile torrent = TorrentFile.parse(file.toFile());
            if (args.length == 1 && "seeder".equals(args[0])) {
                serve(torrent, bytes);
                return;
            }
            String hash = torrent.infoHashHex();
            String link = "magnet:?xt=urn:btih:" + hash + ("&tr="
                    + URLEncoder.encode(tracker.announceUrl(), StandardCharsets.UTF_8));
            try (FakeSeeder peer = new FakeSeeder(torrent.infoHash(), bytes, 16384)
                    .withMetadata(BencodeParser.encode(torrent.infoMap())).stalling()) {
                tracker.returningPeers(peer.address());
                Config config = new Config();
                config.setAutoStart(false);
                config.setPort(FreePorts.next());
                config.setListenAddress("127.0.0.1");
                config.setTransport("auto");
                config.setStateDirectory(root.resolve("state").toString());
                config.setUpnpEnabled(false);
                config.setLsdEnabled(false);
                config.setDhtEnabled(false);
                var manager = new TorrentSessionManager(config);
                manager.setDownloadList(new DownloadList(root.resolve("downloads.json")));
                try {
                    var api = new TorrentController(manager);
                    manager.addTorrent(link, root.resolve("out").toString());
                    var session = manager.getSession(hash);
                    session.setFallbackTrackersEnabled(false);
                    if (args.length == 2 && "vpn".equals(args[0])) {
                        var remote = new java.net.InetSocketAddress("192.0.2.1", Integer.parseInt(args[1]));
                        tracker.returningPeers(remote);
                        vpn(manager, session, api, hash, payload, remote);
                        return;
                    }
                    manager.startTorrent(hash);
                    stopped(session, api);
                    if (!tracker.announces().isEmpty() || !peer.clientSources().isEmpty()) {
                        throw new AssertionError("Traffic before binding");
                    }
                    step("add");
                    var release = new java.util.concurrent.CountDownLatch(1);
                    tracker.returningPeers().answeringOnlyAfter(release);
                    try {
                        manager.startTorrent(hash);
                        await("discovery", () -> !tracker.announces().isEmpty());
                        step("discovery-loss");
                        stopped(session, api);
                    } finally {
                        release.countDown();
                    }
                    step("cooldown");
                    manager.startTorrent(hash);
                    await("tracker cooldown", () -> String.valueOf(session.getMetadataStatus()).startsWith("Retrying"));
                    step("cooldown-loss");
                    stopped(session, api);
                    step("selection");
                    tracker.returningPeers(peer.address());
                    session.holdForFileSelection(true);
                    manager.startTorrent(hash);
                    await("awaiting selection", session::isAwaitingFileSelection);
                    step("move");
                    boolean named = System.getenv("PEERNEXUS_PEER_TCP_INTERFACE") != null;
                    stopped(session, api, named ? "wrong interface" : "interface changed");
                    int before = peer.clientSources().size();
                    if (named) {
                        manager.startTorrent(hash);
                        stopped(session, api, "wrong interface");
                        if (peer.clientSources().size() != before) {
                            throw new AssertionError("Contact on disallowed interface");
                        }
                    }
                    step("return");
                    manager.startTorrent(hash);
                    await("selection retained", session::isAwaitingFileSelection);
                    if (!peer.requestedBlocks().isEmpty()) {
                        throw new AssertionError("Payload before confirmation");
                    }
                    session.confirmFileSelection();
                    await("metadata and payload", () -> peer.clientSources().size() >= 2
                            && !peer.requestedBlocks().isEmpty());
                    step("remove");
                    stopped(session, api);
                    int connections = peer.clientSources().size();
                    int requests = peer.requestedBlocks().size();
                    manager.startTorrent(hash);
                    stopped(session, api);
                    if (peer.clientSources().size() != connections) {
                        throw new AssertionError("Unexpected fallback");
                    }
                    step("restore");
                    manager.startTorrent(hash);
                    await("retry", () -> peer.clientSources().size() > connections
                            && peer.requestedBlocks().size() > requests);
                    if (peer.clientSources().stream().anyMatch(ip -> !ip.equals("192.0.2.9"))
                            || session.getSessionError() != null) {
                        throw new AssertionError("Unexpected client source or stale error");
                    }
                    System.out.println("PASS bound connections=" + peer.clientSources().size());
                } finally {
                    manager.shutdown();
                }
            }
        }
    }
}
