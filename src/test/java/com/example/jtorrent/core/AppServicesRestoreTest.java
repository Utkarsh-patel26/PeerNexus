package com.example.jtorrent.core;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.jtorrent.support.TorrentFixture;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** Opening the application brings back what was added before it was closed. */
@Timeout(120)
class AppServicesRestoreTest {

    @TempDir
    Path tempDir;

    private Path config() throws Exception {
        Path file = tempDir.resolve("config.json");
        Files.writeString(file, "{\"port\": " + TorrentFixture.freePort() + ", \"dhtEnabled\": false, "
                + "\"autoStart\": false, \"stateDirectory\": \""
                + tempDir.resolve("state").toString().replace("\\", "\\\\") + "\"}", StandardCharsets.UTF_8);
        return file;
    }

    @Test
    void aDownloadAddedInOneRunIsThereInTheNextAndARemovedOneIsNot() throws Exception {
        TorrentFixture kept = TorrentFixture.create(Files.createDirectories(tempDir.resolve("a")), 4, 16384,
                "http://127.0.0.1:1/announce");
        TorrentFixture removed = TorrentFixture.create(Files.createDirectories(tempDir.resolve("b")), 5, 16384,
                "http://127.0.0.1:1/announce");
        AppServices run1 = AppServices.open(config());
        try {
            run1.addDownload(kept.torrentPath.toString(), tempDir.resolve("out").toString());
            TorrentSession gone = run1.addDownload(removed.torrentPath.toString(), tempDir.resolve("out").toString());
            run1.removeDownload(gone);
        } finally {
            run1.shutdown();
        }

        AppServices run2 = AppServices.open(config());
        try {
            assertThat(run2.sessions().getSession(kept.torrent.infoHashHex())).isNotNull();
            assertThat(run2.sessions().getSession(removed.torrent.infoHashHex())).isNull();
            assertThat(run2.sessions().getAllSessions()).hasSize(1);
        } finally {
            run2.shutdown();
        }
    }

    @Test
    void servicesMadeForATestDoNotKeepAListBetweenRuns() throws Exception {
        TorrentFixture fixture = TorrentFixture.create(Files.createDirectories(tempDir.resolve("a")), 4, 16384,
                "http://127.0.0.1:1/announce");
        com.example.jtorrent.config.ConfigStore store = new com.example.jtorrent.config.ConfigStore(config());
        AppServices services = AppServices.create(store, store.load());
        try {
            services.addDownload(fixture.torrentPath.toString(), tempDir.resolve("out").toString());
        } finally {
            services.shutdown();
        }

        assertThat(tempDir.resolve("state").resolve("downloads.json")).doesNotExist();
    }
}
