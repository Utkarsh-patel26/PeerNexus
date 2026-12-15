package com.example.jtorrent.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.example.jtorrent.config.Config;
import com.example.jtorrent.logging.Logger;
import com.example.jtorrent.persistence.DownloadState;
import com.example.jtorrent.support.FakeHttpTracker;
import com.example.jtorrent.support.FakeLeecher;
import com.example.jtorrent.support.FakeSeeder;
import com.example.jtorrent.support.ManualPeriodic;
import com.example.jtorrent.support.TorrentFixture;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

class TorrentSessionPeerTableTest {

    private static final int PIECE = 16384;

    @TempDir
    Path tempDir;

    @Test
    @Timeout(120)
    void peerTableListsInboundAndOutboundPeersWithTheSameColumnsAndPerPeerUploadRate() throws Exception {
        try (FakeHttpTracker tracker = new FakeHttpTracker().withInterval(1800)) {
            Path source = Files.createDirectories(tempDir.resolve("src"));
            TorrentFixture fixture = TorrentFixture.create(source, 4, PIECE, tracker.announceUrl());
            // The remote seeder stalls, so the session stays mid-download with it connected (outbound);
            // the session already holds piece 0 and serves it to the leecher that dials in (inbound).
            try (FakeSeeder seeder = new FakeSeeder(fixture.torrent.infoHash(), fixture.content, PIECE).stalling()) {
                tracker.returningPeers(seeder.address());
                Path downloads = Files.createDirectories(tempDir.resolve("downloads"));
                Files.write(downloads.resolve("payload.bin"), fixture.content);
                Path stateDir = Files.createDirectories(tempDir.resolve("state"));
                DownloadState resumed = new DownloadState(fixture.torrent.infoHash(), fixture.torrent.name(),
                        fixture.torrent.totalLength(), fixture.torrent.pieces().size());
                resumed.markPieceComplete(0);
                resumed.setDownloadedBytes(PIECE);
                resumed.save(stateDir.resolve(resumed.getStateFileName()));

                Config config = new Config();
                config.setPort(TorrentFixture.freePort());
                config.setDhtEnabled(false);
                config.setStateDirectory(stateDir.toString());
                ManualPeriodic chokeTimer = new ManualPeriodic();
                TorrentSession session = new TorrentSession(fixture.torrentPath.toUri(), downloads, config,
                        Logger.getLogger("peer-table"), chokeTimer);
                Thread runner = new Thread(() -> {
                    try {
                        session.start();
                    } catch (Exception ignored) {
                        // stopped by the test
                    }
                }, "session-runner");
                runner.setDaemon(true);
                runner.start();

                try {
                    assertThat(seeder.awaitHandshake(30, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
                    try (FakeLeecher leecher = new FakeLeecher(fixture.torrent.infoHash(), config.getPort())) {
                        leecher.sendInterested();
                        await().atMost(Duration.ofSeconds(30)).until(() -> {
                            chokeTimer.fire();
                            return leecher.isUnchoked();
                        });
                        leecher.request(0, 0, PIECE);
                        await().atMost(Duration.ofSeconds(30)).until(() -> leecher.bytesReceived() == PIECE);

                        @SuppressWarnings("unchecked")
                        List<java.util.Map<String, Object>> rows = (List<java.util.Map<String, Object>>)
                                ((java.util.Map<String, Object>) com.example.jtorrent.web.JsonResponse.parse(
                                        new com.example.jtorrent.web.PeerController(null).peersOf(session))
                                        .get("data")).get("peers");

                        assertThat(rows).as("one outbound and one inbound peer").hasSize(2);
                        String outboundAddress = "127.0.0.1:" + seeder.address().getPort();
                        java.util.Map<String, Object> outbound = rows.stream()
                                .filter(r -> String.valueOf(r.get("address")).endsWith(outboundAddress))
                                .findFirst().orElseThrow();
                        java.util.Map<String, Object> inbound = rows.stream()
                                .filter(r -> !String.valueOf(r.get("address")).endsWith(outboundAddress))
                                .findFirst().orElseThrow();

                        assertThat(String.valueOf(inbound.get("address"))).contains("127.0.0.1:");
                        assertThat(inbound.get("client")).isEqualTo("FL 0.0.0.1");
                        assertThat(outbound.get("client")).isEqualTo("FS 0.0.0.1");
                        assertThat(((Number) inbound.get("uploaded")).longValue()).as("inbound peer received a piece")
                                .isEqualTo(PIECE);
                        assertThat(((Number) outbound.get("uploaded")).longValue()).as("nothing uploaded to the seeder")
                                .isZero();
                    }
                } finally {
                    session.stop();
                    runner.join(15_000);
                }
            }
        }
    }
}
