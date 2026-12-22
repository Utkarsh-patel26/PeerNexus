package com.example.jtorrent.core;

import com.example.jtorrent.config.Config;
import com.example.jtorrent.metadata.TorrentCreator;
import com.example.jtorrent.parser.TorrentFile;
import com.example.jtorrent.streaming.StreamingManager;
import com.example.jtorrent.support.FakeHttpTracker;
import com.example.jtorrent.support.FakeSeeder;
import com.example.jtorrent.support.FreePorts;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

/** Only run in the disposable networks created by offline_recovery_linux.sh. */
public final class OfflineRecoveryTrace {
    private static final String SERVER = "192.0.2.1";
    private static final int PIECE = 16384;
    private static final Path ROOT = Path.of(System.getProperty("user.home"));

    private static void check(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    private static void await(BooleanSupplier condition, String message) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(85);
        while (!condition.getAsBoolean()) {
            check(System.nanoTime() < deadline, message);
            java.util.concurrent.locks.LockSupport.parkNanos(25_000_000L);
        }
    }

    private static void step(String name) throws Exception {
        System.out.println("STEP " + name);
        check(System.in.read() == 'y', "controller stopped");
    }

    private static byte[] bytes(int id) {
        byte[] result = new byte[8 * PIECE];
        new java.util.Random(id).nextBytes(result);
        return result;
    }

    private static Path create(int id, String tracker) throws Exception {
        Path input = Files.write(ROOT.resolve(id + ".bin"), bytes(id));
        Path file = ROOT.resolve(id + ".torrent");
        new TorrentCreator.Builder().setPrivate(true).addTracker(tracker).setPieceSize(PIECE)
                .build().createTorrent(input, file, null);
        return file;
    }

    private static FakeSeeder seeder(int id, FakeHttpTracker tracker) throws Exception {
        var torrent = TorrentFile.parse(create(id, tracker.announceUrl()).toFile());
        var peer = new FakeSeeder(torrent.infoHash(), bytes(id), PIECE, SERVER);
        tracker.returningPeers(peer.address());
        return peer;
    }

    private static void serve(String mode) throws Exception {
        try (var first = new FakeHttpTracker(SERVER); var second = new FakeHttpTracker(SERVER);
             var active = seeder(1, first).servingOnlyFirst(2); var cold = seeder(2, second)) {
            step(URI.create(first.announceUrl()).getPort() + " " + URI.create(second.announceUrl()).getPort());
            active.goOffline();
            step("offline");
            active.comeBack(8);
            step("ready");
            String restored = mode.equals("roam") ? "192.0.2.3" : "192.0.2.2";
            check(active.clientSources().getFirst().equals("192.0.2.2")
                    && active.clientSources().getLast().equals(restored), "source change");
            check(cold.clientSources().contains(restored), "cold source");
            check(first.announces().size() >= 2 && !second.announces().isEmpty(), "missing announces");
            int repeats = 0;
            for (var peer : List.of(active, cold)) {
                var requests = peer.requestedBlocks();
                repeats += requests.size() - (int) requests.stream().distinct().count();
            }
            System.out.println("PASS duplicate_requests=" + repeats);
        }
    }

    private static String add(TorrentSessionManager manager, int id, String port) throws Exception {
        Path file = create(id, "http://" + SERVER + ":" + port + "/announce");
        return manager.addTorrent(file.toString(), ROOT.resolve("out").toString());
    }

    private static void client(String[] ports) throws Exception {
        Config config = new Config();
        config.setStateDirectory(ROOT.resolve("state").toString());
        config.setAutoStart(false);
        config.setMaxActiveDownloads(2);
        config.setMaxActiveTorrents(2);
        config.setSeedAfterComplete(true);
        config.setPort(FreePorts.next());
        config.setTransport("tcp");
        config.setDhtEnabled(false);
        config.setUpnpEnabled(false);
        config.setLsdEnabled(false);
        var manager = new TorrentSessionManager(config);
        var streams = new StreamingManager(0);
        try {
            streams.start();
            String hash = add(manager, 1, ports[0]);
            String cold = add(manager, 2, ports[1]);
            String paused = add(manager, 3, ports[1]);
            String queued = add(manager, 4, ports[1]);
            manager.startTorrent(hash);
            TorrentSession session = manager.getSession(hash);
            await(() -> session.getDownloadState() != null
                    && session.getDownloadState().getCompletedPieceCount() == 2, "expected two verified pieces");
            var saved = session.getDownloadState().getCompletedPieces();
            streams.startStreaming(session, 0);
            var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + streams.getPort()
                    + "/stream/" + hash + "/0")).header("Range", "bytes=65536-81919").build();
            var response = HttpClient.newHttpClient().sendAsync(request, HttpResponse.BodyHandlers.ofByteArray());
            step("interrupt");
            manager.startTorrent(cold);
            manager.startTorrent(paused);
            manager.stopTorrent(paused);
            manager.startTorrent(queued);
            var order = manager.queueOrder();
            await(() -> manager.getSession(cold).isRunning() && session.getConnectedPeerCount() == 0, "offline");
            step("waiting");
            check(!response.isDone(), "range expired while offline");
            check(session.isRunning() && manager.getSession(cold).isRunning(), "download withdrew");
            check(session.getDownloadState().getCompletedPieces().equals(saved), "verified progress lost");
            check(manager.isQueued(queued) && !manager.isQueued(paused), "queue state");
            step("restore");
            long start = System.nanoTime();
            var result = response.get(85, TimeUnit.SECONDS);
            long streamMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
            check(result.statusCode() == 206 && Arrays.equals(result.body(),
                    Arrays.copyOfRange(bytes(1), 65536, 81920)), "incorrect resumed range");
            await(() -> session.isComplete() && manager.getSession(cold).isComplete(), "incomplete recovery");
            long bothMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
            check(manager.queueOrder().equals(order) && !manager.getSession(paused).isRunning()
                    && !manager.isQueued(paused), "pause or queue order changed");
            for (int id : List.of(1, 2)) {
                check(Arrays.equals(bytes(id), Files.readAllBytes(ROOT.resolve("out/" + id + ".bin"))), "bytes");
            }
            System.out.println("PASS range_ms=" + streamMs + " both_ms=" + bothMs
                    + " duplicate_blocks=" + (session.getDuplicateBlocksDiscarded()
                    + manager.getSession(cold).getDuplicateBlocksDiscarded()));
        } finally {
            streams.stop();
            manager.shutdown();
        }
    }

    public static void main(String[] args) throws Exception {
        if (args.length == 1) {
            serve(args[0]);
        } else {
            client(args);
        }
    }
}
