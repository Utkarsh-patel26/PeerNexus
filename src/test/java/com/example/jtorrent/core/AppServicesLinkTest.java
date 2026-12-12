package com.example.jtorrent.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.jtorrent.config.Config;
import com.example.jtorrent.config.ConfigStore;
import com.example.jtorrent.share.ShareLink;
import com.example.jtorrent.support.TorrentFixture;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** The GUI's add box, drag and drop and the OS hand-off all end in {@code addDownload}: a share link works there. */
@Timeout(60)
class AppServicesLinkTest {

    @TempDir
    Path tempDir;

    private AppServices services;

    @BeforeEach
    void setUp() throws Exception {
        Config config = new Config();
        config.setPort(TorrentFixture.freePort());
        config.setListenAddress("127.0.0.1");
        config.setDhtEnabled(false);
        config.setStateDirectory(Files.createDirectories(tempDir.resolve("state")).toString());
        services = AppServices.create(new ConfigStore(tempDir.resolve("config.json")), config);
    }

    @AfterEach
    void tearDown() {
        services.shutdown();
    }

    @Test
    void aShareLinkStartsAReceivingSessionForItsInfoHash() throws Exception {
        byte[] hash = new byte[20];
        hash[0] = 7;
        String link = ShareLink.of(hash, new byte[32], List.<URI>of(), List.of("127.0.0.1:1"), "movie.mp4", 1000,
                null).toPeerNexusUri();

        TorrentSession session = services.addDownload(link, tempDir.resolve("out").toString());

        assertThat(session).isNotNull();
        assertThat(services.sessions().getSession("07" + "00".repeat(19))).isSameAs(session);
    }

    @Test
    void aBrokenShareLinkSaysWhatIsWrongAndAddsNothing() {
        assertThatThrownBy(() -> services.addDownload("peernexus://s/short?n=x", tempDir.toString()))
                .hasMessageContaining("info hash");
        assertThat(services.sessions().getAllSessions()).isEmpty();
    }
}
