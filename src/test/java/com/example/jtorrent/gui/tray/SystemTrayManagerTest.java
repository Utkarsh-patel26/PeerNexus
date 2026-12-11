package com.example.jtorrent.gui.tray;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.example.jtorrent.core.TorrentSession;
import com.example.jtorrent.core.TorrentSessionManager;
import com.example.jtorrent.gui.SystemTrayManager;
import com.example.jtorrent.support.ManualPeriodic;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class SystemTrayManagerTest {

    private final FakeTray tray = new FakeTray();
    private final TorrentSessionManager manager = mock(TorrentSessionManager.class);
    private final ManualPeriodic timer = new ManualPeriodic();
    private final List<Path> opened = new ArrayList<>();
    private final AtomicInteger shown = new AtomicInteger();
    private final AtomicInteger adds = new AtomicInteger();
    private final AtomicInteger exits = new AtomicInteger();
    private SystemTrayManager trayManager;

    @BeforeEach
    void create() {
        trayManager = new SystemTrayManager(tray, manager, () -> Path.of("D:/Downloads/torrents"), opened::add,
                timer, shown::incrementAndGet, adds::incrementAndGet, exits::incrementAndGet);
    }

    private static TorrentSession session(boolean running, boolean complete, long down, long up, int peers) {
        TorrentSession session = mock(TorrentSession.class);
        when(session.isRunning()).thenReturn(running);
        when(session.isComplete()).thenReturn(complete);
        when(session.getDownloadRateBytesPerSec()).thenReturn(down);
        when(session.getUploadRateBytesPerSec()).thenReturn(up);
        when(session.getConnectedPeerCount()).thenReturn(peers);
        return session;
    }

    @Test
    void theManagerReportsWhetherTheIconIsInTheTray() {
        assertThat(trayManager.isInstalled()).isFalse();

        trayManager.start();
        assertThat(trayManager.isInstalled()).isTrue();

        trayManager.stop();
        assertThat(trayManager.isInstalled()).isFalse();
    }

    @Test
    void pauseAllCallsTheManagerAndSaysSo() {
        when(manager.pauseAll()).thenReturn(3);
        trayManager.start();

        tray.choose(TrayPort.Command.PAUSE_ALL);

        verify(manager).pauseAll();
        verify(manager, never()).resumeAll();
        assertThat(tray.notifications).containsExactly("PeerNexus: Paused 3 downloads");
    }

    @Test
    void resumeAllCallsTheManagerAndSaysSo() {
        when(manager.resumeAll()).thenReturn(1);
        trayManager.start();

        tray.choose(TrayPort.Command.RESUME_ALL);

        verify(manager).resumeAll();
        verify(manager, never()).pauseAll();
        assertThat(tray.notifications).containsExactly("PeerNexus: Resumed 1 download");
    }

    @Test
    void addTorrentBringsTheWindowBackAndOpensTheAddDialog() {
        trayManager.start();

        tray.choose(TrayPort.Command.ADD_TORRENT);

        assertThat(adds).hasValue(1);
        assertThat(exits).hasValue(0);
    }

    @Test
    void openFolderOpensTheConfiguredDownloadFolder() {
        trayManager.start();

        tray.choose(TrayPort.Command.OPEN_FOLDER);

        assertThat(opened).containsExactly(Path.of("D:/Downloads/torrents"));
    }

    @Test
    void aFolderThatCannotBeOpenedIsReportedInsteadOfIgnored() {
        trayManager = new SystemTrayManager(tray, manager, () -> Path.of("D:/Downloads/torrents"), folder -> {
            throw new java.io.IOException("no file manager");
        }, timer, shown::incrementAndGet, adds::incrementAndGet, exits::incrementAndGet);
        trayManager.start();

        tray.choose(TrayPort.Command.OPEN_FOLDER);

        assertThat(tray.notifications).containsExactly("PeerNexus: Could not open D:\\Downloads\\torrents: no file manager"
                .replace('\\', java.io.File.separatorChar));
    }

    @Test
    void showAndDoubleClickShowTheWindow() {
        trayManager.start();

        tray.choose(TrayPort.Command.SHOW);
        tray.doubleClick();

        assertThat(shown).hasValue(2);
    }

    @Test
    void exitRemovesTheIconAndExits() {
        trayManager.start();

        tray.choose(TrayPort.Command.EXIT);

        assertThat(tray.removed).isTrue();
        assertThat(exits).hasValue(1);
    }

    @Test
    void theTooltipShowsTheRealSpeedsDownloadsAndPeers() {
        List<TorrentSession> sessions = List.of(
                session(true, false, 1_572_864, 2_048, 5),
                session(true, false, 512, 0, 2),
                session(true, true, 0, 10_240, 4),
                session(false, false, 99_999, 99_999, 9));
        when(manager.getAllSessions()).thenReturn(sessions);
        trayManager.start();

        assertThat(tray.tooltip).isEqualTo("PeerNexus\nDownloading: 2 | Seeding: 1 | Peers: 11\n"
                + "Down 1.50 MB/s | Up 12.0 KB/s");
        assertThat(tray.icon).isEqualTo(TrayPort.Icon.DOWNLOADING);
    }

    @Test
    void theTooltipFollowsTheSpeedsAsTheyChange() {
        TorrentSession session = session(true, false, 1024, 0, 1);
        when(manager.getAllSessions()).thenReturn(List.of(session));
        trayManager.start();
        assertThat(tray.tooltip).contains("Down 1.0 KB/s | Up 0 KB/s");

        when(session.getDownloadRateBytesPerSec()).thenReturn(4096L);
        when(session.getUploadRateBytesPerSec()).thenReturn(2048L);
        timer.fire();

        assertThat(tray.tooltip).contains("Down 4.0 KB/s | Up 2.0 KB/s");
    }

    @Test
    void theIconShowsSeedingWhenOnlySeedingAndIdleWhenNothingRuns() {
        TorrentSession seeding = session(true, true, 0, 100, 1);
        when(manager.getAllSessions()).thenReturn(List.of(seeding));
        trayManager.start();
        assertThat(tray.icon).isEqualTo(TrayPort.Icon.SEEDING);

        when(manager.getAllSessions()).thenReturn(List.of());
        timer.fire();

        assertThat(tray.icon).isEqualTo(TrayPort.Icon.IDLE);
        assertThat(tray.tooltip).isEqualTo("PeerNexus\nDownloading: 0 | Seeding: 0 | Peers: 0\nDown 0 KB/s | Up 0 KB/s");
    }

    @Test
    void whenTheTrayCannotBeUsedNothingIsScheduled() {
        tray.installable = false;

        assertThat(trayManager.start()).isFalse();
        assertThat(timer.scheduledCount()).isZero();
    }

    @Test
    void stoppingCancelsTheRefreshAndRemovesTheIcon() {
        trayManager.start();
        assertThat(timer.scheduledCount()).isEqualTo(1);

        trayManager.stop();

        assertThat(tray.removed).isTrue();
    }
}
