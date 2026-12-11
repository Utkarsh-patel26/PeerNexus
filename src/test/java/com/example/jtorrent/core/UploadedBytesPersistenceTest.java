package com.example.jtorrent.core;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.jtorrent.config.Config;
import com.example.jtorrent.logging.Logger;
import com.example.jtorrent.persistence.DownloadState;
import com.example.jtorrent.support.FakeHttpTracker;
import com.example.jtorrent.support.FakeSeeder;
import com.example.jtorrent.support.TorrentFixture;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;

class UploadedBytesPersistenceTest {

    @TempDir
    Path tempDir;

    private final AtomicLong now = new AtomicLong(1_000_000);

    private TransferStats newStats() {
        return new TransferStats(Mockito.mock(Logger.class), "test", now::get);
    }

    private static DownloadState newState() {
        return new DownloadState(new byte[20], "t", 49_152, 3);
    }

    @Test
    void uploadedBytesSurviveStopSaveAndReload() throws Exception {
        TransferStats stats = newStats();
        stats.recordUpload(16_384);
        stats.recordUpload(4_096);
        DownloadState state = newState();
        stats.persistInto(state);
        Path file = tempDir.resolve("t.state");
        state.save(file);

        DownloadState reloaded = DownloadState.load(file);
        assertThat(reloaded.getUploadedBytes()).isEqualTo(20_480);

        TransferStats afterRestart = newStats();
        afterRestart.restoreFrom(reloaded);
        assertThat(afterRestart.getUploadedBytes()).isEqualTo(20_480);
        afterRestart.recordUpload(1_000);
        assertThat(afterRestart.getUploadedBytes()).isEqualTo(21_480);
        assertThat(afterRestart.getUploadRateBytesPerSec()).as("restored bytes are not recent traffic")
                .isEqualTo(1_000 / 5);
    }

    @Test
    @Timeout(90)
    void sessionResumingFromASavedStateKeepsTheEarlierUploadTotal() throws Exception {
        try (FakeHttpTracker tracker = new FakeHttpTracker()) {
            Path source = Files.createDirectories(tempDir.resolve("src"));
            TorrentFixture fixture = TorrentFixture.create(source, 3, 16384, tracker.announceUrl());
            try (FakeSeeder seeder = new FakeSeeder(fixture.torrent.infoHash(), fixture.content, 16384)) {
                tracker.returningPeers(seeder.address());
                Path stateDir = Files.createDirectories(tempDir.resolve("state"));
                DownloadState earlier = new DownloadState(fixture.torrent.infoHash(),
                        fixture.torrent.name(), fixture.torrent.totalLength(),
                        fixture.torrent.pieces().size());
                earlier.setUploadedBytes(7_777);
                earlier.save(stateDir.resolve(earlier.getStateFileName()));

                Config config = new Config();
                config.setPort(TorrentFixture.freePort());
                config.setDhtEnabled(false);
                config.setSeedAfterComplete(false);
                config.setStateDirectory(stateDir.toString());
                TorrentSession session = new TorrentSession(fixture.torrentPath.toUri(),
                        tempDir.resolve("downloads"), config, Logger.getLogger("uploaded-resume"));
                Thread runner = new Thread(() -> {
                    try {
                        session.start();
                    } catch (Exception ignored) {
                        // verified through the persisted state below
                    }
                }, "session-runner");
                runner.setDaemon(true);
                runner.start();
                runner.join(80_000);

                assertThat(runner.isAlive()).isFalse();
                assertThat(session.getTotalUploadedBytes()).isEqualTo(7_777);
                DownloadState reloaded = DownloadState.load(stateDir.resolve(earlier.getStateFileName()));
                assertThat(reloaded.getUploadedBytes()).isEqualTo(7_777);
            }
        }
    }
}
