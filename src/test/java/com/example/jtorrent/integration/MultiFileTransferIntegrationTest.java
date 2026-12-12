package com.example.jtorrent.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.example.jtorrent.config.Config;
import com.example.jtorrent.core.TorrentSession;
import com.example.jtorrent.logging.Logger;
import com.example.jtorrent.support.FakeHttpTracker;
import com.example.jtorrent.support.ManualPeriodic;
import com.example.jtorrent.support.RunningSession;
import com.example.jtorrent.support.TorrentFixture;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** One seeder and two leechers, three files whose boundaries fall inside pieces: everything arrives byte for byte. */
class MultiFileTransferIntegrationTest {

    private static final int PIECE = 16384;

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
    @Timeout(180)
    void twoLeechersGetAllFilesIdenticalAndEveryReceivedByteWasUploadedBySomeone() throws Exception {
        try (FakeHttpTracker tracker = new FakeHttpTracker().withInterval(1800)) {
            long[] lengths = {40_000, 25_001, 70_003};
            TorrentFixture fixture = TorrentFixture.createMultiFile(Files.createDirectories(tempDir.resolve("src")),
                    lengths, PIECE, tracker.announceUrl());
            Config seedConfig = config("seed", "127.0.0.2");
            Config firstConfig = config("first", "127.0.0.3");
            Config secondConfig = config("second", "127.0.0.4");
            tracker.returningPeers(new InetSocketAddress("127.0.0.2", seedConfig.getPort()),
                    new InetSocketAddress("127.0.0.3", firstConfig.getPort()),
                    new InetSocketAddress("127.0.0.4", secondConfig.getPort()));

            Path seedDir = tempDir.resolve("src").resolve("album");
            ManualPeriodic seedChoke = new ManualPeriodic();
            ManualPeriodic firstChoke = new ManualPeriodic();
            ManualPeriodic secondChoke = new ManualPeriodic();
            TorrentSession seeder = new TorrentSession(fixture.torrentPath.toUri(), seedDir, seedConfig,
                    Logger.getLogger("seeder"), seedChoke);
            TorrentSession first = new TorrentSession(fixture.torrentPath.toUri(), tempDir.resolve("first"),
                    firstConfig, Logger.getLogger("first"), firstChoke);
            TorrentSession second = new TorrentSession(fixture.torrentPath.toUri(), tempDir.resolve("second"),
                    secondConfig, Logger.getLogger("second"), secondChoke);
            try (RunningSession a = new RunningSession(seeder)) {
                await().atMost(Duration.ofSeconds(30)).until(seeder::isComplete);
                try (RunningSession b = new RunningSession(first); RunningSession c = new RunningSession(second)) {
                    await().atMost(Duration.ofSeconds(120)).until(() -> {
                        seedChoke.fire();
                        firstChoke.fire();
                        secondChoke.fire();
                        return first.isComplete() && second.isComplete();
                    });

                    for (String leecher : List.of("first", "second")) {
                        for (int i = 0; i < lengths.length; i++) {
                            String name = (char) ('a' + i) + ".bin";
                            assertThat(Files.readAllBytes(tempDir.resolve(leecher).resolve("album").resolve(name)))
                                    .as(leecher + "/" + name)
                                    .isEqualTo(Files.readAllBytes(seedDir.resolve(name)));
                        }
                    }
                    long received = first.getTotalDownloadedBytes() + second.getTotalDownloadedBytes();
                    // The count is what the connections carried, so an end-game duplicate makes it larger; fewer is impossible
                    assertThat(received).as("bytes received by the two leechers")
                            .isGreaterThanOrEqualTo(2L * fixture.content.length);
                    // Uploads can exceed what was received: in the end game a block is sent to a peer that already
                    // got it from another one, and the receiver does not count a duplicate. Never the other way round.
                    await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> assertThat(
                            seeder.getTotalUploadedBytes() + first.getTotalUploadedBytes()
                                    + second.getTotalUploadedBytes())
                                    .as("bytes uploaded by all three").isGreaterThanOrEqualTo(received));
                    assertThat(a.failure()).isNull();
                }
            }
        }
    }
}
