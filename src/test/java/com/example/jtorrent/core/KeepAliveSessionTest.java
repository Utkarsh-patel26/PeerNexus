package com.example.jtorrent.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.example.jtorrent.config.Config;
import com.example.jtorrent.logging.Logger;
import com.example.jtorrent.support.FakeHttpTracker;
import com.example.jtorrent.support.FakeSeeder;
import com.example.jtorrent.support.ManualPeriodic;
import com.example.jtorrent.support.TorrentFixture;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** A live session on an injected clock: keep-alives go out after two quiet minutes and silent peers are dropped. */
class KeepAliveSessionTest {

    private static final int PIECE = 32768;
    private static final long MINUTE = 60_000;

    @TempDir
    Path tempDir;

    private Config config(int timeoutSeconds, boolean seed) throws Exception {
        Config config = new Config();
        config.setPort(TorrentFixture.freePort());
        config.setDhtEnabled(false);
        config.setSeedAfterComplete(seed);
        config.setPeerTimeoutSeconds(timeoutSeconds);
        config.setStateDirectory(Files.createDirectories(tempDir.resolve("state")).toString());
        return config;
    }

    private Thread run(TorrentSession session) {
        Thread runner = new Thread(() -> {
            try {
                session.start();
            } catch (Exception ignored) {
                // asserted through the outcome
            }
        }, "session-runner");
        runner.setDaemon(true);
        runner.start();
        return runner;
    }

    @Test
    @Timeout(120)
    void aQuietConnectionGetsAKeepAliveAfterTwoMinutesAndASilentOneIsDroppedAndItsBlocksAskedOfAnotherPeer()
            throws Exception {
        try (FakeHttpTracker tracker = new FakeHttpTracker().withInterval(1800)) {
            TorrentFixture fixture = TorrentFixture.create(Files.createDirectories(tempDir.resolve("src")), 2, PIECE,
                    tracker.announceUrl());
            try (FakeSeeder silent = new FakeSeeder(fixture.torrent.infoHash(), fixture.content, PIECE).stalling();
                    FakeSeeder other = new FakeSeeder(fixture.torrent.infoHash(), fixture.content, PIECE, "127.0.0.7")
                            .gated()) {
                tracker.returningPeers(silent.address(), other.address());
                AtomicLong clock = new AtomicLong(1_000_000);
                ManualPeriodic periodic = new ManualPeriodic();
                TorrentSession session = new TorrentSession(fixture.torrentPath.toUri(), tempDir.resolve("dl"),
                        config(180, true), Logger.getLogger("keepalive-session"), periodic);
                session.useClock(clock::get);
                Thread runner = run(session);

                await().atMost(Duration.ofSeconds(60)).until(() -> !silent.requestedBlocks().isEmpty()
                        && !other.requestedBlocks().isEmpty());

                clock.addAndGet(2 * MINUTE);
                periodic.fire();
                await().atMost(Duration.ofSeconds(30)).until(() -> silent.keepAlivesReceived() == 1
                        && other.keepAlivesReceived() == 1);
                assertThat(silent.awaitDisconnect(1, TimeUnit.SECONDS)).as("nobody dropped after two minutes").isFalse();

                clock.addAndGet(MINUTE + 1);
                other.release(); // its blocks arrive now, so it is the one that has just talked
                await().atMost(Duration.ofSeconds(60)).until(() -> session.isComplete());
                periodic.fire();

                assertThat(silent.awaitDisconnect(30, TimeUnit.SECONDS)).as("silent peer dropped").isTrue();
                assertThat(Files.readAllBytes(tempDir.resolve("dl").resolve("payload.bin"))).isEqualTo(fixture.content);
                session.stop();
                runner.join(60_000);
            }
        }
    }

    @Test
    @Timeout(120)
    void theSilenceTimeoutComesFromTheConfig() throws Exception {
        try (FakeHttpTracker tracker = new FakeHttpTracker().withInterval(1800)) {
            TorrentFixture fixture = TorrentFixture.create(Files.createDirectories(tempDir.resolve("src")), 2, PIECE,
                    tracker.announceUrl());
            try (FakeSeeder silent = new FakeSeeder(fixture.torrent.infoHash(), fixture.content, PIECE).stalling()) {
                tracker.returningPeers(silent.address());
                AtomicLong clock = new AtomicLong(1_000_000);
                ManualPeriodic periodic = new ManualPeriodic();
                TorrentSession session = new TorrentSession(fixture.torrentPath.toUri(), tempDir.resolve("dl"),
                        config(30, false), Logger.getLogger("keepalive-config"), periodic);
                session.useClock(clock::get);
                run(session);
                await().atMost(Duration.ofSeconds(60)).until(() -> !silent.requestedBlocks().isEmpty());

                assertThat(silent.awaitDisconnect(2, TimeUnit.SECONDS)).as("still connected before the clock moves")
                        .isFalse();

                clock.addAndGet(31_000);
                periodic.fire();

                assertThat(silent.awaitDisconnect(5, TimeUnit.SECONDS)).as("dropped by the keep-alive round, not by"
                        + " the 15 s piece timeout").isTrue();
                session.stop();
            }
        }
    }
}
