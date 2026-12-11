package com.example.jtorrent.gui.presenter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import com.example.jtorrent.config.Config;
import com.example.jtorrent.core.TorrentSession;
import com.example.jtorrent.core.TorrentSessionManager;
import com.example.jtorrent.support.FakeHttpTracker;
import com.example.jtorrent.support.TorrentFixture;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** The download list's status text and queue actions, with one active download allowed. */
@Timeout(90)
class QueuePresenterTest {

    @TempDir
    Path tempDir;

    private FakeHttpTracker tracker;
    private TorrentSessionManager manager;
    private QueuePresenter presenter;
    private TorrentSession first;
    private TorrentSession second;
    private String firstHash;
    private String secondHash;

    private String add(int n) throws Exception {
        Path dir = Files.createDirectories(tempDir.resolve("t" + n));
        TorrentFixture fixture = TorrentFixture.create(dir, 2, 32768, tracker.announceUrl(), 200 + n);
        return manager.addTorrent(fixture.torrentPath.toString(), tempDir.resolve("out" + n).toString());
    }

    @BeforeEach
    void setUp() throws Exception {
        tracker = new FakeHttpTracker().withInterval(1800);
        Config config = new Config();
        config.setPort(TorrentFixture.freePort());
        config.setDhtEnabled(false);
        config.setMaxActiveDownloads(1);
        config.setStateDirectory(tempDir.resolve("state").toString());
        manager = new TorrentSessionManager(config);
        presenter = new QueuePresenter(manager);
        firstHash = add(1);
        secondHash = add(2);
        first = manager.getSession(firstHash);
        second = manager.getSession(secondHash);
        manager.startTorrent(firstHash);
        manager.startTorrent(secondHash);
    }

    @AfterEach
    void tearDown() {
        manager.shutdown();
        await().atMost(Duration.ofSeconds(30)).until(() -> !first.isRunning() && !second.isRunning());
        tracker.close();
    }

    @Test
    void theSecondTorrentShowsQueuedAndTheFirstDownloading() {
        await().atMost(Duration.ofSeconds(30)).until(() -> first.isRunning());

        assertThat(presenter.status(first)).isEqualTo("Downloading");
        assertThat(presenter.status(second)).isEqualTo("Queued");
    }

    @Test
    void movingTheQueuedTorrentToTheTopThenPausingTheRunningOneStartsIt() throws Exception {
        await().atMost(Duration.ofSeconds(30)).until(() -> first.isRunning());

        presenter.move(second, "top");
        assertThat(manager.queueOrder()).containsExactly(secondHash, firstHash);
        presenter.pause(first);

        await().atMost(Duration.ofSeconds(30)).until(() -> second.isRunning());
        assertThat(presenter.status(first)).isEqualTo("Paused");
        assertThat(presenter.status(second)).isEqualTo("Downloading");

        presenter.resume(first);
        assertThat(presenter.status(first)).as("resumed but the only slot is taken").isEqualTo("Queued");
    }

    @Test
    void anUnknownMoveOrTorrentIsRefused() {
        assertThatThrownBy(() -> presenter.move(first, "sideways")).hasMessageContaining("Unknown move");
        assertThatThrownBy(() -> presenter.pause(null)).isInstanceOf(RuntimeException.class);
    }
}
