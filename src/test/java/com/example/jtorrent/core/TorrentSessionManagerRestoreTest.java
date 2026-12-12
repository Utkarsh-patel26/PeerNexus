package com.example.jtorrent.core;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.jtorrent.config.Config;
import com.example.jtorrent.persistence.DownloadList;
import com.example.jtorrent.share.ShareLink;
import com.example.jtorrent.share.ShareReceiver;
import com.example.jtorrent.support.TorrentFixture;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** What was added comes back after a restart, as it was added. */
@Timeout(120)
class TorrentSessionManagerRestoreTest {

    @TempDir
    Path tempDir;

    private TorrentSessionManager first;
    private TorrentSessionManager second;

    private Config config() throws Exception {
        Config config = new Config();
        config.setPort(TorrentFixture.freePort());
        config.setListenAddress("127.0.0.1");
        config.setDhtEnabled(false);
        config.setAutoStart(false);
        config.setStateDirectory(Files.createDirectories(tempDir.resolve("state")).toString());
        return config;
    }

    private TorrentSessionManager manager() throws Exception {
        TorrentSessionManager manager = new TorrentSessionManager(config());
        manager.setDownloadList(new DownloadList(tempDir.resolve("state").resolve("downloads.json")));
        return manager;
    }

    @AfterEach
    void tearDown() {
        if (first != null) {
            first.shutdown();
        }
        if (second != null) {
            second.shutdown();
        }
    }

    @Test
    void aTorrentFileAddedBeforeTheRestartIsInTheListAfterIt() throws Exception {
        TorrentFixture fixture = TorrentFixture.create(Files.createDirectories(tempDir.resolve("src")), 4, 16384,
                "http://127.0.0.1:1/announce");
        first = manager();
        String hash = first.addTorrent(fixture.torrentPath.toString(), tempDir.resolve("out").toString());
        first.shutdown();

        second = manager();
        int restored = second.restoreDownloads();

        assertThat(restored).isEqualTo(1);
        assertThat(second.getSession(hash)).isNotNull();
    }

    @Test
    void aRemovedTorrentDoesNotComeBack() throws Exception {
        TorrentFixture fixture = TorrentFixture.create(Files.createDirectories(tempDir.resolve("src")), 4, 16384,
                "http://127.0.0.1:1/announce");
        first = manager();
        String hash = first.addTorrent(fixture.torrentPath.toString(), tempDir.resolve("out").toString());
        first.removeTorrent(hash);
        first.shutdown();

        second = manager();

        assertThat(second.restoreDownloads()).isZero();
        assertThat(second.getAllSessions()).isEmpty();
    }

    @Test
    void aLinkComesBackWithItsSenderAndWaitsAgainForTheChoiceOfFiles() throws Exception {
        String link = ShareLink.of(new byte[20], new byte[32], List.<URI>of(), List.of("127.0.0.1:4242"), "movie.mp4",
                1000, null).toPeerNexusUri();
        first = manager();
        String hash = new ShareReceiver(first).add(link, tempDir.resolve("out"), true);
        first.shutdown();

        second = manager();
        second.restoreDownloads();

        TorrentSession session = second.getSession(hash);
        assertThat(session).isNotNull();
        assertThat(session.getInitialPeers()).containsExactly(new InetSocketAddress("127.0.0.1", 4242));
        assertThat(session.isFallbackTrackersEnabled()).as("a link never uses public trackers").isFalse();
    }

    @Test
    void aTorrentFileThatIsGoneIsDroppedFromTheListNotRetriedForever() throws Exception {
        TorrentFixture fixture = TorrentFixture.create(Files.createDirectories(tempDir.resolve("src")), 4, 16384,
                "http://127.0.0.1:1/announce");
        first = manager();
        first.addTorrent(fixture.torrentPath.toString(), tempDir.resolve("out").toString());
        first.shutdown();
        Files.delete(fixture.torrentPath);

        second = manager();

        assertThat(second.restoreDownloads()).isZero();
        assertThat(new DownloadList(tempDir.resolve("state").resolve("downloads.json")).load()).isEmpty();
    }

    @Test
    void withoutAListNothingIsWrittenAnywhere() throws Exception {
        TorrentFixture fixture = TorrentFixture.create(Files.createDirectories(tempDir.resolve("src")), 4, 16384,
                "http://127.0.0.1:1/announce");
        first = new TorrentSessionManager(config());

        first.addTorrent(fixture.torrentPath.toString(), tempDir.resolve("out").toString());

        assertThat(tempDir.resolve("state").resolve("downloads.json")).doesNotExist();
    }
}
