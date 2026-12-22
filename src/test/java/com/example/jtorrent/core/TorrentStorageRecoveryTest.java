package com.example.jtorrent.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.example.jtorrent.config.Config;
import com.example.jtorrent.persistence.DownloadState;
import com.example.jtorrent.support.FakeHttpTracker;
import com.example.jtorrent.support.FakeSeeder;
import com.example.jtorrent.support.TorrentFixture;
import com.example.jtorrent.web.TorrentController;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

@Timeout(45)
class TorrentStorageRecoveryTest {

    @TempDir
    Path temporary;

    @Test
    void conflictingBatchLeavesNoPartialClaimAndCoversOriginalNames() throws Exception {
        var owners = new PayloadReservations();
        var first = owners.new Claim();
        var legacy = new com.example.jtorrent.parser.FileEntry(java.util.List.of("safe"), java.util.List.of(),
                10, java.util.List.of("original"));
        first.reserve(temporary, java.util.List.of(legacy));
        var other = owners.new Claim();
        var free = new com.example.jtorrent.parser.FileEntry("free", 10);
        for (String name : java.util.List.of("safe", "original")) {
            var taken = new com.example.jtorrent.parser.FileEntry(name, 10);
            org.assertj.core.api.Assertions.assertThatThrownBy(
                    () -> other.reserve(temporary, java.util.List.of(free, taken)))
                    .isInstanceOf(java.io.IOException.class).hasMessageContaining("Another torrent owns");
        }
        owners.new Claim().reserve(temporary, java.util.List.of(free));
        other.reserve(temporary.resolve("different"), java.util.List.of(legacy));
        first.release();
        other.reserve(temporary, java.util.List.of(legacy));
    }

    @Test
    void competingTorrentCannotExtendActiveOrPausedPayloadAndRetriesAfterRemoval() throws Exception {
        Path output = Files.createDirectory(temporary.resolve("out"));
        Path payload = output.resolve("payload.bin");
        Path sentinel = Files.writeString(output.resolve("unrelated"), "keep");
        Config config = new Config();
        config.setPort(TorrentFixture.freePort());
        config.setListenAddress("127.0.0.1");
        config.setTransport("tcp");
        config.setStateDirectory(Files.createDirectory(temporary.resolve("state")).toString());
        config.setDhtEnabled(false);
        config.setLsdEnabled(false);
        config.setUpnpEnabled(false);
        config.setMaxActiveDownloads(3);
        config.setMaxActiveTorrents(3);
        config.setSeedAfterComplete(false);
        TorrentSessionManager manager = new TorrentSessionManager(config);
        try (FakeHttpTracker tracker = new FakeHttpTracker()) {
            TorrentFixture first = TorrentFixture.create(Files.createDirectory(temporary.resolve("first")),
                    2, 16384, tracker.announceUrl());
            TorrentFixture second = TorrentFixture.create(Files.createDirectory(temporary.resolve("second")),
                    4, 16384, tracker.announceUrl(), 77);
            try (FakeSeeder owner = new FakeSeeder(first.torrent.infoHash(), first.content, 16384).gated();
                    FakeSeeder replacement = new FakeSeeder(second.torrent.infoHash(), second.content, 16384)) {
                tracker.returningPeers(owner.address());
                String a = manager.addTorrent(first.torrentPath.toString(), output.toString());
                String b = manager.addTorrent(second.torrentPath.toString(), output.resolve(".").toString());
                TorrentSession contender = manager.getSession(b);
                manager.startTorrent(a);
                await().atMost(Duration.ofSeconds(10)).until(() -> !owner.requestedBlocks().isEmpty());
                byte[] before = Files.readAllBytes(payload);
                for (boolean paused : new boolean[] {false, true}) {
                    if (paused) {
                        manager.stopTorrent(a);
                        assertThat(manager.getSession(a).awaitStartFinished(5, java.util.concurrent.TimeUnit.SECONDS))
                                .isTrue();
                    }
                    manager.startTorrent(b);
                    await().atMost(Duration.ofSeconds(10)).until(() -> !contender.isRunning()
                            && contender.getStorageError() != null);
                    assertThat(new TorrentController(manager).list()).contains("Another torrent owns payload.bin",
                            "different download folder");
                    assertThat(Files.readAllBytes(payload)).isEqualTo(before);
                }
                manager.removeTorrent(a);
                owner.release();
                tracker.returningPeers(replacement.address());
                manager.startTorrent(b);
                await().atMost(Duration.ofSeconds(15)).until(() -> contender.isComplete() && !contender.isRunning());
                assertThat(contender.getStorageError()).isNull();
                assertThat(Files.readAllBytes(payload)).isEqualTo(second.content);
                assertThat(Files.readString(sentinel)).isEqualTo("keep");
            }
        } finally {
            manager.shutdown();
        }
    }

    @Test
    void stopDuringVerificationKeepsThePreviousCheckpointUntilRealRestart() throws Exception {
        Path source = Files.createDirectory(temporary.resolve("source"));
        Path state = Files.createDirectory(temporary.resolve("state"));
        Path output = Files.createDirectory(temporary.resolve("output"));
        Config config = new Config();
        config.setPort(TorrentFixture.freePort());
        config.setStateDirectory(state.toString());
        config.setDhtEnabled(false);
        config.setLsdEnabled(false);
        config.setUpnpEnabled(false);
        config.setSeedAfterComplete(false);
        try (FakeHttpTracker tracker = new FakeHttpTracker()) {
            TorrentFixture fixture = TorrentFixture.create(source, 2, 16384, tracker.announceUrl());
            Path payload = Files.write(output.resolve("payload.bin"), fixture.content);
            TorrentSession session = new TorrentSession(fixture.torrentPath.toUri(), output, config,
                    com.example.jtorrent.logging.Logger.getLogger("recovery"),
                    new com.example.jtorrent.support.ManualPeriodic());
            session.start();
            assertThat(session.isComplete()).isTrue();
            Path snapshot = state.resolve(session.getDownloadState().getStateFileName());
            byte[] saved = Files.readAllBytes(snapshot);
            java.util.concurrent.atomic.AtomicBoolean interrupted = new java.util.concurrent.atomic.AtomicBoolean();
            try (var verification = org.mockito.Mockito.mockConstruction(
                    com.example.jtorrent.storage.PieceVerifier.class, (verifier, context) -> {
                        org.mockito.Mockito.when(verifier.verifyAndMarkComplete(0)).thenAnswer(call -> {
                            interrupted.set(true);
                            session.stop();
                            return false;
                        });
                    })) {
                session.start();
                assertThat(verification.constructed()).hasSize(1);
                assertThat(interrupted).isTrue();
                assertThat(Files.readAllBytes(snapshot)).isEqualTo(saved);
            }
            session.start();
            assertThat(session.isComplete()).isTrue();
            assertThat(DownloadState.load(snapshot).getDownloadedBytes()).isEqualTo(fixture.content.length);
            assertThat(Files.readAllBytes(payload)).isEqualTo(fixture.content);
        }
    }

    @Test
    void failedRestartCannotOverwriteTheUnreadableCheckpointWithThePreviousSession() throws Exception {
        Path source = Files.createDirectory(temporary.resolve("source"));
        Path state = Files.createDirectory(temporary.resolve("state"));
        Path output = Files.createDirectory(temporary.resolve("output"));
        Config config = new Config();
        config.setPort(TorrentFixture.freePort());
        config.setStateDirectory(state.toString());
        config.setDhtEnabled(false);
        config.setLsdEnabled(false);
        config.setUpnpEnabled(false);
        config.setSeedAfterComplete(false);
        try (FakeHttpTracker tracker = new FakeHttpTracker()) {
            TorrentFixture fixture = TorrentFixture.create(source, 2, 16384, tracker.announceUrl());
            Path payload = Files.write(output.resolve("payload.bin"), fixture.content);
            TorrentSession session = new TorrentSession(fixture.torrentPath.toUri(), output, config,
                    com.example.jtorrent.logging.Logger.getLogger("recovery"),
                    new com.example.jtorrent.support.ManualPeriodic());
            session.start();
            assertThat(session.isComplete()).isTrue();
            Path snapshot = state.resolve(session.getDownloadState().getStateFileName());
            byte[] saved = Files.readAllBytes(snapshot);
            Files.writeString(snapshot, "partial snapshot");
            org.assertj.core.api.Assertions.assertThatThrownBy(session::start)
                    .isInstanceOf(java.io.IOException.class).hasMessageContaining("decode state");
            assertThat(session.getStorageError()).contains("reading resume checkpoint", "decode state");
            assertThat(session.forceRecheck()).isEqualTo(-1);
            session.setFilePriority(0, com.example.jtorrent.storage.FilePriority.HIGH);
            assertThat(Files.readString(snapshot)).isEqualTo("partial snapshot");
            Files.write(snapshot, saved);
            session.start();
            assertThat(session.getStorageError()).isNull();
            assertThat(session.isComplete()).isTrue();
            assertThat(Files.readAllBytes(payload)).isEqualTo(fixture.content);
            assertThat(DownloadState.load(snapshot).isComplete()).isTrue();
        }
    }

    @Test
    void writesStopAfterAStorageErrorAndResumeAfterTheDestinationIsRestored() throws Exception {
        Path source = Files.createDirectory(temporary.resolve("source"));
        Path state = Files.createDirectory(temporary.resolve("state"));
        Path output = Files.createDirectory(temporary.resolve("output"));
        Config config = new Config();
        config.setPort(TorrentFixture.freePort());
        config.setTransport("tcp");
        config.setStateDirectory(state.toString());
        config.setDhtEnabled(false);
        config.setLsdEnabled(false);
        config.setUpnpEnabled(false);
        config.setSeedAfterComplete(false);
        TorrentSessionManager manager = new TorrentSessionManager(config);
        try (FakeHttpTracker tracker = new FakeHttpTracker()) {
            TorrentFixture fixture = TorrentFixture.create(source, 4, 16384, tracker.announceUrl());
            try (FakeSeeder seeder = new FakeSeeder(fixture.torrent.infoHash(), fixture.content, 16384).gated()) {
                tracker.returningPeers(seeder.address());
                String hash = manager.addTorrent(fixture.torrentPath.toString(), output.toString());
                TorrentSession session = manager.getSession(hash);
                manager.startTorrent(hash);
                await().atMost(Duration.ofSeconds(10)).until(() -> !seeder.requestedBlocks().isEmpty());

                Path payload = output.resolve("payload.bin");
                Path saved = temporary.resolve("payload.before-failure");
                Files.move(payload, saved);
                Files.createDirectory(payload);
                Files.writeString(payload.resolve("unrelated"), "keep");
                seeder.release();

                await().atMost(Duration.ofSeconds(10)).until(() -> !session.isRunning()
                    && session.getStorageError() != null);
                assertThat(session.getDownloadState().getStatus()).isEqualTo(DownloadState.DownloadStatus.ERROR);
                assertThat(session.getDownloadState().getDownloadedBytes()).isZero();
                assertThat(new TorrentController(manager).list()).contains("\"state\":\"ERROR\"", "Storage error");

                assertThat(session.getStorageError()).contains("writing block", "regular file");
                Path unrelated = Files.move(payload, temporary.resolve("unrelated-folder")).resolve("unrelated");
                Files.move(saved, payload);
                manager.startTorrent(hash);
                await().atMost(Duration.ofSeconds(10)).until(() -> session.isComplete() && !session.isRunning());
                assertThat(session.getStorageError()).isNull();
                assertThat(Files.readAllBytes(payload)).isEqualTo(fixture.content);
                assertThat(Files.readString(unrelated)).isEqualTo("keep");
                assertThat(tracker.events()).containsSubsequence("started", "stopped", "started", "completed");
            }
        } finally {
            manager.shutdown();
        }
    }
}
