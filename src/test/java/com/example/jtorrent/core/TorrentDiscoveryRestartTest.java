package com.example.jtorrent.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.example.jtorrent.config.Config;
import com.example.jtorrent.metadata.TorrentCreator;
import com.example.jtorrent.support.FakeHttpTracker;
import com.example.jtorrent.support.TorrentFixture;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

@Timeout(45)
class TorrentDiscoveryRestartTest {

    @Test
    void resumesThroughAResponsiveTrackerWhileThePreviousDiscoveryWaitsForUdp(@TempDir Path dir) throws Exception {
        Config config = new Config();
        config.setPort(TorrentFixture.freePort());
        config.setTransport("tcp");
        config.setStateDirectory(Files.createDirectory(dir.resolve("state")).toString());
        config.setDhtEnabled(false);
        config.setLsdEnabled(false);
        config.setUpnpEnabled(false);
        TorrentSessionManager manager = new TorrentSessionManager(config);
        try (FakeHttpTracker tracker = new FakeHttpTracker();
                DatagramSocket unanswered = new DatagramSocket(0, InetAddress.getByName("127.0.0.1"))) {
            Path source = Files.write(dir.resolve("payload.bin"), new byte[65536]);
            Path torrent = dir.resolve("payload.torrent");
            new TorrentCreator.Builder()
                    .addTracker(tracker.announceUrl())
                    .addTracker("udp://127.0.0.1:" + unanswered.getLocalPort() + "/announce")
                    .setPieceSize(16384)
                    .build()
                    .createTorrent(source, torrent, null);
            String hash = manager.addTorrent(torrent.toString(), dir.resolve("download").toString());
            manager.startTorrent(hash);
            unanswered.setSoTimeout(10_000);
            unanswered.receive(new DatagramPacket(new byte[32], 32));
            await().atMost(Duration.ofSeconds(10)).until(() -> tracker.events().contains("started"));
            // Wait for the HTTP response to be consumed so STOPPED can be sent by the current session.
            await().atMost(Duration.ofSeconds(5)).until(() -> manager.getSession(hash).getTrackerStatuses().stream()
                    .anyMatch(status -> status.state() == TrackerStatus.State.OK));

            manager.stopTorrent(hash);
            manager.startTorrent(hash);
            await().atMost(Duration.ofSeconds(4)).untilAsserted(() ->
                    assertThat(tracker.events()).containsSubsequence("started", "stopped", "started"));
        } finally {
            manager.shutdown();
        }
    }
}
