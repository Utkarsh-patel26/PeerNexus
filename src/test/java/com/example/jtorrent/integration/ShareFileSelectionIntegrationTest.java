package com.example.jtorrent.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.example.jtorrent.config.Config;
import com.example.jtorrent.core.TorrentSession;
import com.example.jtorrent.core.TorrentSessionManager;
import com.example.jtorrent.share.ShareLink;
import com.example.jtorrent.share.ShareReceiver;
import com.example.jtorrent.storage.FilePriority;
import com.example.jtorrent.support.FakeHttpTracker;
import com.example.jtorrent.support.FakeSeeder;
import com.example.jtorrent.support.TorrentFixture;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** After the file list arrives the user chooses; nothing is downloaded or written before that. */
class ShareFileSelectionIntegrationTest {

    private static final int PIECE = 16384;
    private static final long[] LENGTHS = {40_000, 100_000, 60_000};

    @TempDir
    Path tempDir;

    private TorrentSessionManager sessions;

    @BeforeEach
    void setUp() throws Exception {
        Config config = new Config();
        config.setPort(TorrentFixture.freePort());
        config.setListenAddress("127.0.0.3");
        config.setDhtEnabled(false);
        config.setStateDirectory(Files.createDirectories(tempDir.resolve("state")).toString());
        sessions = new TorrentSessionManager(config);
    }

    @AfterEach
    void tearDown() {
        sessions.shutdown();
    }

    @Test
    @Timeout(180)
    void theSessionWaitsWithTheFileListThenDownloadsOnlyWhatWasChosen() throws Exception {
        try (FakeHttpTracker tracker = new FakeHttpTracker().withInterval(1800)) {
            TorrentFixture fixture = TorrentFixture.createMultiFile(Files.createDirectories(tempDir.resolve("src")),
                    LENGTHS, PIECE, tracker.announceUrl());
            try (FakeSeeder seeder = new FakeSeeder(fixture.torrent.infoHash(), fixture.content, PIECE).noise(com.example.jtorrent.support.TestIdentity.sender(tempDir))
                    .withMetadata(fixture.torrent.infoBytes())) {
                String link = ShareLink.of(fixture.torrent.infoHash(), com.example.jtorrent.support.TestIdentity.sender(tempDir).nodeId(), List.<URI>of(),
                        List.of("127.0.0.1:" + seeder.address().getPort()), "album", fixture.content.length, null)
                        .toPeerNexusUri();
                Path out = Files.createDirectories(tempDir.resolve("out"));

                String hash = new ShareReceiver(sessions).add(link, out, true);
                sessions.startTorrent(hash);
                TorrentSession session = sessions.getSession(hash);

                await().atMost(Duration.ofSeconds(60)).until(session::isAwaitingFileSelection);
                assertThat(session.getTorrentFile().files()).extracting(f -> f.path())
                        .containsExactly("a.bin", "b.bin", "c.bin");
                assertThat(seeder.bytesServed()).as("no data before the choice").isZero();
                assertThat(out.resolve("album")).as("no file before the choice").doesNotExist();

                session.setFilePriority(1, FilePriority.SKIP);
                session.confirmFileSelection();

                await().atMost(Duration.ofSeconds(120)).until(session::isComplete);
                assertThat(session.isAwaitingFileSelection()).isFalse();
                byte[] a = java.util.Arrays.copyOfRange(fixture.content, 0, (int) LENGTHS[0]);
                byte[] c = java.util.Arrays.copyOfRange(fixture.content, (int) (LENGTHS[0] + LENGTHS[1]),
                        fixture.content.length);
                assertThat(Files.readAllBytes(out.resolve("album").resolve("a.bin"))).isEqualTo(a);
                assertThat(Files.readAllBytes(out.resolve("album").resolve("c.bin"))).isEqualTo(c);
                assertThat(seeder.bytesServed()).as("the skipped file's own pieces were not fetched")
                        .isLessThan(fixture.content.length);
            }
        }
    }

    @Test
    @Timeout(120)
    void stoppingWhileWaitingEndsTheSessionWithoutDownloading() throws Exception {
        try (FakeHttpTracker tracker = new FakeHttpTracker().withInterval(1800)) {
            TorrentFixture fixture = TorrentFixture.createMultiFile(Files.createDirectories(tempDir.resolve("src")),
                    LENGTHS, PIECE, tracker.announceUrl());
            try (FakeSeeder seeder = new FakeSeeder(fixture.torrent.infoHash(), fixture.content, PIECE).noise(com.example.jtorrent.support.TestIdentity.sender(tempDir))
                    .withMetadata(fixture.torrent.infoBytes())) {
                String link = ShareLink.of(fixture.torrent.infoHash(), com.example.jtorrent.support.TestIdentity.sender(tempDir).nodeId(), List.<URI>of(),
                        List.of("127.0.0.1:" + seeder.address().getPort()), "album", fixture.content.length, null)
                        .toPeerNexusUri();
                String hash = new ShareReceiver(sessions).add(link, tempDir.resolve("out2"), true);
                sessions.startTorrent(hash);
                TorrentSession session = sessions.getSession(hash);
                await().atMost(Duration.ofSeconds(60)).until(session::isAwaitingFileSelection);

                sessions.stopTorrent(hash);

                await().atMost(Duration.ofSeconds(30)).until(() -> !session.isAwaitingFileSelection());
                assertThat(seeder.bytesServed()).isZero();
            }
        }
    }
}
