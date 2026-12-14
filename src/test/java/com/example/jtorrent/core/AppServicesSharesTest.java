package com.example.jtorrent.core;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.jtorrent.config.Config;
import com.example.jtorrent.config.ConfigStore;
import com.example.jtorrent.share.Share;
import com.example.jtorrent.share.ShareOptions;
import com.example.jtorrent.support.TorrentFixture;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

@Timeout(60)
class AppServicesSharesTest {

    @TempDir
    Path tempDir;

    @Test
    void theApplicationsShareServiceServesThroughTheApplicationsSessionManager() throws Exception {
        Config config = new Config();
        config.setPort(TorrentFixture.freePort());
        config.setListenAddress("127.0.0.1");
        config.setDhtEnabled(false);
        config.setStateDirectory(Files.createDirectories(tempDir.resolve("state")).toString());
        AppServices services = AppServices.create(new ConfigStore(tempDir.resolve("config.json")), config);
        try {
            assertThat(services.shares()).isNotNull().isSameAs(services.shares());
            Path file = Files.write(tempDir.resolve("a.bin"), new byte[100_000]);

            Share share = services.shares().createShare(file, ShareOptions.defaults(), null).result().get(30,
                    TimeUnit.SECONDS);

            assertThat(services.sessions().getSession(share.infoHash())).isNotNull();
        } finally {
            services.shutdown();
        }
    }
}
