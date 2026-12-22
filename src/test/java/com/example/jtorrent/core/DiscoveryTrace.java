package com.example.jtorrent.core;

import com.example.jtorrent.config.Config;
import com.example.jtorrent.dht.DhtNode;
import com.example.jtorrent.dht.DhtSettings;
import com.example.jtorrent.discovery.LoopbackLsdNetwork;
import com.example.jtorrent.metadata.TorrentCreator;
import com.example.jtorrent.parser.BencodeParser;
import com.example.jtorrent.parser.TorrentFile;
import com.example.jtorrent.persistence.DownloadList;
import com.example.jtorrent.support.FakeHttpTracker;
import com.example.jtorrent.support.FakeSeeder;
import com.example.jtorrent.support.FreePorts;
import java.net.NetworkInterface;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;

/** Standalone loopback trace. Run with scripts/bench/discovery_trace_linux.sh after packaging. */
public final class DiscoveryTrace {
    private DiscoveryTrace() {
    }

    public static void main(String[] args) throws Exception {
        for (NetworkInterface network : NetworkInterface.networkInterfaces().toList()) {
            if (network.isUp() && !network.isLoopback()) {
                throw new IllegalStateException("Use a private network namespace with only loopback");
            }
        }
        for (boolean restricted : List.of(true, false)) {
            for (boolean bare : List.of(false, true)) {
                trace(Files.createTempDirectory("sample"), restricted, bare);
            }
        }
    }

    private static void trace(Path root, boolean restricted, boolean bare) throws Exception {
        byte[] bytes = new byte[32768];
        Path payload = Files.write(root.resolve("fixture.bin"), bytes);
        Path file = root.resolve("fixture.torrent");
        try (FakeHttpTracker tracker = new FakeHttpTracker()) {
            new TorrentCreator.Builder().addTracker(tracker.announceUrl()).setPrivate(restricted)
                    .setPieceSize(16384).build().createTorrent(payload, file, null);
            TorrentFile torrent = TorrentFile.parse(file.toFile());
            String hash = torrent.infoHashHex();
            String link = "magnet:?xt=urn:btih:" + hash + (bare ? "" : "&tr="
                    + URLEncoder.encode(tracker.announceUrl(), StandardCharsets.UTF_8));
            for (boolean restart : List.of(false, true)) {
                try (DhtNode hub = new DhtNode(DhtSettings.loopback());
                     FakeSeeder peer = new FakeSeeder(torrent.infoHash(), bytes, 16384)
                             .withMetadata(BencodeParser.encode(torrent.infoMap())).stalling()) {
                    tracker.returningPeers(peer.address());
                    int announces = tracker.announces().size();
                    Config config = new Config();
                    config.setAutoStart(false);
                    config.setPort(FreePorts.next());
                    config.setListenAddress("127.0.0.1");
                    config.setTransport("tcp");
                    config.setStateDirectory(root.resolve("state").toString());
                    config.setUpnpEnabled(false);
                    config.setPexEnabled(true);
                    config.setLsdEnabled(true);
                    config.setDhtEnabled(true);
                    config.setDhtPort(FreePorts.next());
                    config.setDhtBootstrapNodes(List.of("127.0.0.1:" + hub.getPort()));
                    var lan = new LoopbackLsdNetwork().join();
                    var manager = new TorrentSessionManager(config);
                    manager.useLocalDiscovery(List.of(lan));
                    manager.setDownloadList(new DownloadList(root.resolve("downloads.json")));
                    try {
                        if (restart) {
                            if (manager.restoreDownloads() != 1) {
                                throw new AssertionError("Restore failed");
                            }
                        } else {
                            manager.addTorrent(link, root.resolve("out").toString());
                        }
                        TorrentSession session = manager.getSession(hash);
                        boolean unknownBare = bare && !(restricted && restart);
                        List<String> trackers = session.metadataTrackers(session.magnet());
                        boolean expectedTrackers = bare ? trackers.isEmpty() != unknownBare
                                : trackers.equals(List.of(tracker.announceUrl()));
                        if (session.allowsPublicDiscovery() != unknownBare || !expectedTrackers) {
                            throw new AssertionError("Unexpected pre-metadata policy");
                        }
                        // No public tracker names are contacted. Inject a controlled LAN candidate instead.
                        session.setFallbackTrackersEnabled(false);
                        manager.startTorrent(hash);
                        if (unknownBare) {
                            // A preloaded candidate short-circuits discovery before the DHT worker runs.
                            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
                            while (hub.stats().nodes() == 0 && System.nanoTime() < deadline) {
                                java.util.concurrent.locks.LockSupport.parkNanos(10_000_000L);
                            }
                        }
                        session.addLocalPeer(peer.address());
                        boolean blocked = restricted && bare;
                        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(25);
                        while (System.nanoTime() < end) {
                            if (blocked ? session.getMetadataError() != null && !session.isRunning()
                                    : !peer.requestedBlocks().isEmpty() && (restricted || peer.pexOffers() > 0)) {
                                break;
                            }
                            java.util.concurrent.locks.LockSupport.parkNanos(30_000_000L);
                        }
                        boolean dht = hub.stats().nodes() > 0;
                        boolean local = lan.sentCount() > 0;
                        boolean trackerUsed = tracker.announces().size() > announces;
                        boolean requested = !peer.requestedBlocks().isEmpty();
                        boolean pex = peer.pexOffers() > 0;
                        System.out.printf("TRACE private=%s bare=%s restart=%s tracker=%s dht=%s lan=%s pex=%s data=%s%n",
                                restricted, bare, restart, trackerUsed, dht, local, pex, requested);
                        if (trackerUsed == bare || local != unknownBare || dht != (unknownBare || !restricted)
                                || requested == blocked || pex == restricted || session.allowsPublicDiscovery() == restricted
                                || (restricted && session.getDhtPort() != 0)
                                || (blocked && session.getMetadataError() == null)) {
                            throw new AssertionError("Unexpected discovery trace");
                        }
                    } finally {
                        manager.shutdown();
                    }
                }
            }
        }
    }
}
