package com.example.jtorrent.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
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
    void heldSelectionRechecksAccountLimitAndIncludesSharedBoundaryBeforeStarting() throws Exception {
        TorrentFixture fixture = fixture();
        Path out = tempDir.resolve("custom");
        TorrentSession session = new TorrentSession(fixture.torrentPath.toUri(), out, config(),
                Logger.getLogger("space"), new ManualPeriodic());
        session.holdForFileSelection(true);
        try (RunningSession running = new RunningSession(session)) {
            await().atMost(Duration.ofSeconds(10)).until(session::isAwaitingFileSelection);
            session.setFilePriority(1, com.example.jtorrent.storage.FilePriority.SKIP);
            session.setDiskSpace(directory -> -1);
            assertThatThrownBy(session::checkSelectionCapacity).hasMessageContaining("unknown");
            session.setDiskSpace(directory -> { throw new java.io.IOException("Drive unavailable"); });
            assertThatThrownBy(session::checkSelectionCapacity).hasMessageContaining("Drive unavailable");
            session.setDiskSpace(directory -> 49_151L);
            assertThatThrownBy(session::checkSelectionCapacity)
                    .isInstanceOf(InsufficientDiskSpaceException.class).hasMessageContaining("49,152 bytes");
            assertThat(session.isAwaitingFileSelection()).isTrue();
            session.setDiskSpace(directory -> 49_152L);
            session.checkSelectionCapacity();
            session.setDiskSpace(directory -> 10L);
            session.confirmFileSelection();
            await().atMost(Duration.ofSeconds(10)).until(() -> running.failure() != null);
            assertThat(running.failure()).isInstanceOf(InsufficientDiskSpaceException.class)
                    .hasMessageContaining("49,152 bytes").hasMessageContaining("10 bytes");
            assertThat(out.resolve("album")).doesNotExist();
        }
    }

    @Test
    void fullLengthSparseFileOnlyGetsCreditForVerifiedPieces() throws Exception {
        TorrentFixture fixture = TorrentFixture.create(Files.createDirectory(tempDir.resolve("source")),
                3, 16384, "http://127.0.0.1:1/announce");
        Path out = Files.createDirectory(tempDir.resolve("partial"));
        Path payload = out.resolve("payload.bin");
        try (var file = Files.newByteChannel(payload, java.nio.file.StandardOpenOption.CREATE_NEW,
                java.nio.file.StandardOpenOption.WRITE, java.nio.file.StandardOpenOption.SPARSE)) {
            file.write(java.nio.ByteBuffer.wrap(fixture.content, 0, 16384));
            file.position(fixture.content.length - 1);
            file.write(java.nio.ByteBuffer.wrap(new byte[] {0}));
        }
        byte[] original = Files.readAllBytes(payload);
        TorrentSession session = new TorrentSession(fixture.torrentPath.toUri(), out, config(),
                Logger.getLogger("space"), new ManualPeriodic());
        session.setDiskSpace(directory -> 32767L);
        assertThatThrownBy(session::start).isInstanceOf(InsufficientDiskSpaceException.class)
                .hasMessageContaining("32,768 bytes");
        assertThat(session.getDownloadState().getDownloadedBytes()).isEqualTo(16384);
        assertThat(Files.readAllBytes(payload)).isEqualTo(original);
    }

    @Test
    void missingChildrenUseTheNearestDirectoryButAFileIsNeverADestination() throws Exception {
        var space = com.example.jtorrent.storage.DiskSpace.SYSTEM;
        assertThat(space.usableBytes(tempDir.resolve("not/yet/created"))).isPositive();
        assertThat(tempDir.resolve("not")).doesNotExist();
        Path file = Files.writeString(tempDir.resolve("file"), "preserve");
        assertThatThrownBy(() -> space.usableBytes(file)).hasMessageContaining("not a directory");
        assertThat(Files.readString(file)).isEqualTo("preserve");
    }

    @Test
    void selectionIsAtomicOnConflictOrStorageFailureAndRetrySurvivesRestart() throws Exception {
        TorrentFixture fixture = fixture();
        Config config = config();
        config.setSeedAfterComplete(false);
        Path out = tempDir.resolve("src");
        Path checkpoint = Path.of(config.getStateDirectory(), fixture.torrent.infoHashHex() + ".state");
        TorrentSession session = new TorrentSession(fixture.torrentPath.toUri(), out, config,
                Logger.getLogger("selection"), new ManualPeriodic());
        session.holdForFileSelection(true);
        try (RunningSession running = new RunningSession(session)) {
            await().atMost(Duration.ofSeconds(10)).until(session::isAwaitingFileSelection);
            for (String invalid : java.util.List.of("", "3", "300", "00", "2x")) {
                assertThatThrownBy(() -> session.commitSelection("22", invalid)).isInstanceOf(java.io.IOException.class);
            }
            session.setFilePriority(0, com.example.jtorrent.storage.FilePriority.LOW);
            assertThatThrownBy(() -> session.commitSelection("22", "30"))
                    .isInstanceOf(java.util.ConcurrentModificationException.class);
            Files.writeString(checkpoint, "partial");
            assertThatThrownBy(() -> session.commitSelection("12", "30")).isInstanceOf(java.io.IOException.class);
            assertThat(Files.readString(checkpoint)).isEqualTo("partial");
            assertThat(session.isAwaitingFileSelection()).isTrue();
            assertThat(session.getFilePriority(0)).isEqualTo(com.example.jtorrent.storage.FilePriority.LOW);
            assertThat(session.getFilePriority(1)).isEqualTo(com.example.jtorrent.storage.FilePriority.NORMAL);
            Files.delete(checkpoint);
            session.commitSelection("12", "30");
            session.commitSelection("12", "30"); // retry after a lost reply
            assertThatThrownBy(() -> session.commitSelection("12", "03")).isInstanceOf(java.io.IOException.class);
            await().atMost(Duration.ofSeconds(15)).until(() -> !session.isRunning());
            assertThat(running.failure()).isNull();
        }
        var state = com.example.jtorrent.persistence.DownloadState.load(checkpoint);
        assertThat(state.getFilePriorities()).containsExactly(3, 0);
        assertThat(state.isAdoptionPending()).isFalse();
        assertThat(state.getDownloadedBytes()).isEqualTo(fixture.content.length);
        TorrentSession restarted = new TorrentSession(fixture.torrentPath.toUri(), out, config,
                Logger.getLogger("selection"), new ManualPeriodic());
        restarted.start();
        assertThat(restarted.isComplete()).isTrue();
        assertThat(restarted.getFilePriority(0)).isEqualTo(com.example.jtorrent.storage.FilePriority.HIGH);
        assertThat(restarted.getFilePriority(1)).isEqualTo(com.example.jtorrent.storage.FilePriority.SKIP);
    }

    @Test
    void stoppedChooserRejectsLateConfirmation() throws Exception {
        TorrentFixture fixture = fixture();
        Config config = config();
        TorrentSession session = new TorrentSession(fixture.torrentPath.toUri(), tempDir.resolve("out"), config,
                Logger.getLogger("selection"), new ManualPeriodic());
        session.holdForFileSelection(true);
        try (RunningSession running = new RunningSession(session)) {
            await().atMost(Duration.ofSeconds(10)).until(session::isAwaitingFileSelection);
            session.stop();
            assertThatThrownBy(() -> session.commitSelection("22", "30")).hasMessageContaining("not waiting");
            assertThat(running.failure()).isNull();
            assertThat(Path.of(config.getStateDirectory(), fixture.torrent.infoHashHex() + ".state")).doesNotExist();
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
