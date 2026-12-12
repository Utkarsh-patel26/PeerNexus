package com.example.jtorrent.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.example.jtorrent.config.Config;
import com.example.jtorrent.logging.Logger;
import com.example.jtorrent.storage.InsufficientDiskSpaceException;
import com.example.jtorrent.support.ManualPeriodic;
import com.example.jtorrent.support.RunningSession;
import com.example.jtorrent.support.TorrentFixture;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** A download that cannot fit says so before it writes anything. */
@Timeout(120)
class TorrentSessionDiskSpaceTest {

    @TempDir
    Path tempDir;

    private Config config() throws Exception {
        Config config = new Config();
        config.setPort(TorrentFixture.freePort());
        config.setListenAddress("127.0.0.1");
        config.setDhtEnabled(false);
        config.setStateDirectory(Files.createDirectories(tempDir.resolve("state")).toString());
        return config;
    }

    private TorrentFixture fixture() throws Exception {
        return TorrentFixture.createMultiFile(Files.createDirectories(tempDir.resolve("src")),
                new long[] {40_000, 25_001}, 16384, "http://127.0.0.1:1/announce");
    }

    @Test
    void notEnoughRoomFailsBeforeAnyFileOrFolderIsCreated() throws Exception {
        TorrentFixture fixture = fixture();
        Path out = tempDir.resolve("out");
        TorrentSession session = new TorrentSession(fixture.torrentPath.toUri(), out, config(),
                Logger.getLogger("space"), new ManualPeriodic());
        session.setDiskSpace(directory -> 10_000L);

        try (RunningSession running = new RunningSession(session)) {
            await().atMost(Duration.ofSeconds(30)).until(() -> running.failure() != null);

            assertThat(running.failure()).isInstanceOf(InsufficientDiskSpaceException.class)
                    .hasMessageContaining("65,001 bytes").hasMessageContaining("10,000 bytes");
        }
        try (var entries = Files.list(out)) {
            assertThat(entries.toList()).as("nothing was written into the download folder").isEmpty();
        }
    }

    @Test
    void exactlyEnoughRoomIsEnough() throws Exception {
        TorrentFixture fixture = fixture();
        Path out = tempDir.resolve("out");
        TorrentSession session = new TorrentSession(fixture.torrentPath.toUri(), out, config(),
                Logger.getLogger("space"), new ManualPeriodic());
        session.setDiskSpace(directory -> 65_001L);

        try (RunningSession running = new RunningSession(session)) {
            await().atMost(Duration.ofSeconds(30)).until(() -> Files.isDirectory(out.resolve("album")));

            assertThat(running.failure()).isNull();
        }
    }
}
