package com.example.jtorrent.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.example.jtorrent.config.Config;
import com.example.jtorrent.core.TorrentSession;
import com.example.jtorrent.logging.Logger;
import com.example.jtorrent.persistence.DownloadState;
import com.example.jtorrent.support.FakeHttpTracker;
import com.example.jtorrent.support.ManualPeriodic;
import com.example.jtorrent.support.RunningSession;
import com.example.jtorrent.support.TorrentFixture;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** A multi-file torrent lives in a folder named after the torrent; torrents already on disk keep their layout. */
class RootFolderLayoutIntegrationTest {

    private static final int PIECE = 16384;
    private static final long[] LENGTHS = {40_000, 25_001};

    @TempDir
    Path tempDir;

    private Config config(String name, String address) throws Exception {
        Config config = new Config();
        config.setPort(TorrentFixture.freePort());
        config.setListenAddress(address);
        config.setDhtEnabled(false);
        config.setSeedAfterComplete(true);
        config.setStateDirectory(Files.createDirectories(tempDir.resolve(name + "-state")).toString());
        return config;
    }

    @Test
    @Timeout(120)
    void receivedFolderIsWrittenUnderTheTorrentNameAndTheSeederSeedsItInPlace() throws Exception {
        try (FakeHttpTracker tracker = new FakeHttpTracker().withInterval(1800)) {
            Path src = Files.createDirectories(tempDir.resolve("src"));
            TorrentFixture fixture = TorrentFixture.createMultiFile(src, LENGTHS, PIECE, tracker.announceUrl());
            Config seedConfig = config("seed", "127.0.0.2");
            Config leechConfig = config("leech", "127.0.0.3");
            tracker.returningPeers(new InetSocketAddress("127.0.0.2", seedConfig.getPort()),
                    new InetSocketAddress("127.0.0.3", leechConfig.getPort()));
            ManualPeriodic seedChoke = new ManualPeriodic();
            ManualPeriodic leechChoke = new ManualPeriodic();
            // The seeder is given the PARENT of the shared folder, exactly as a client does for a folder it has
            TorrentSession seeder = new TorrentSession(fixture.torrentPath.toUri(), src, seedConfig,
                    Logger.getLogger("seeder"), seedChoke);
            Path out = tempDir.resolve("out");
            TorrentSession leecher = new TorrentSession(fixture.torrentPath.toUri(), out, leechConfig,
                    Logger.getLogger("leecher"), leechChoke);
            try (RunningSession a = new RunningSession(seeder)) {
                await().atMost(Duration.ofSeconds(30)).until(seeder::isComplete);
                try (RunningSession b = new RunningSession(leecher)) {
                    await().atMost(Duration.ofSeconds(60)).until(() -> {
                        seedChoke.fire();
                        leechChoke.fire();
                        return leecher.isComplete();
                    });
                    for (int i = 0; i < LENGTHS.length; i++) {
                        String name = (char) ('a' + i) + ".bin";
                        assertThat(Files.readAllBytes(out.resolve("album").resolve(name)))
                                .as("album/" + name)
                                .isEqualTo(Files.readAllBytes(src.resolve("album").resolve(name)));
                        assertThat(out.resolve(name)).as("no loose copy of " + name).doesNotExist();
                    }
                }
            }
        }
    }

    private DownloadState completedLegacyState(TorrentFixture fixture, Config config) throws Exception {
        DownloadState state = new DownloadState(fixture.torrent.infoHash(), fixture.torrent.name(),
                fixture.torrent.totalLength(), fixture.torrent.pieces().size());
        for (int i = 0; i < fixture.torrent.pieces().size(); i++) {
            state.markPieceComplete(i);
        }
        state.setDownloadedBytes(fixture.torrent.totalLength());
        state.save(Path.of(config.getStateDirectory(), fixture.torrent.infoHashHex() + ".state"));
        return state;
    }

    private void writeLoose(TorrentFixture fixture, Path dir) throws Exception {
        Files.createDirectories(dir);
        int offset = 0;
        for (int i = 0; i < LENGTHS.length; i++) {
            byte[] part = java.util.Arrays.copyOfRange(fixture.content, offset, offset + (int) LENGTHS[i]);
            Files.write(dir.resolve((char) ('a' + i) + ".bin"), part);
            offset += (int) LENGTHS[i];
        }
    }

    @Test
    @Timeout(120)
    void aTorrentWithSavedProgressInTheOldLayoutKeepsItsFilesWhereTheyAre() throws Exception {
        Path src = Files.createDirectories(tempDir.resolve("src"));
        TorrentFixture fixture = TorrentFixture.createMultiFile(src, LENGTHS, PIECE, "http://127.0.0.1:1/announce");
        Config config = config("old", "127.0.0.2");
        completedLegacyState(fixture, config);
        Path out = tempDir.resolve("out");
        writeLoose(fixture, out);
        TorrentSession session = new TorrentSession(fixture.torrentPath.toUri(), out, config,
                Logger.getLogger("old"), new ManualPeriodic());
        try (RunningSession running = new RunningSession(session)) {
            await().atMost(Duration.ofSeconds(60)).until(session::isComplete);
            assertThat(out.resolve("album")).as("no new root folder for a torrent already downloading").doesNotExist();
            assertThat(Files.readAllBytes(out.resolve("a.bin"))).hasSize((int) LENGTHS[0]);
            assertThat(running.failure()).isNull();
        }
    }

    @Test
    @Timeout(120)
    void looseFilesWithoutAnyStateAreAdoptedInPlace() throws Exception {
        Path src = Files.createDirectories(tempDir.resolve("src"));
        TorrentFixture fixture = TorrentFixture.createMultiFile(src, LENGTHS, PIECE, "http://127.0.0.1:1/announce");
        Config config = config("adopt", "127.0.0.2");
        Path out = tempDir.resolve("out");
        writeLoose(fixture, out);
        TorrentSession session = new TorrentSession(fixture.torrentPath.toUri(), out, config,
                Logger.getLogger("adopt"), new ManualPeriodic());
        try (RunningSession running = new RunningSession(session)) {
            await().atMost(Duration.ofSeconds(60)).until(session::isComplete);
            assertThat(out.resolve("album")).doesNotExist();
            assertThat(running.failure()).isNull();
        }
    }
}
