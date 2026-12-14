package com.example.jtorrent.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.example.jtorrent.config.Config;
import com.example.jtorrent.core.TorrentSession;
import com.example.jtorrent.core.TorrentSessionManager;
import com.example.jtorrent.identity.IdentityStore;
import com.example.jtorrent.identity.NodeIdentity;
import com.example.jtorrent.share.Share;
import com.example.jtorrent.share.ShareLink;
import com.example.jtorrent.share.ShareOptions;
import com.example.jtorrent.share.ShareReceiver;
import com.example.jtorrent.share.ShareService;
import com.example.jtorrent.support.ManualPeriodic;
import com.example.jtorrent.support.TorrentFixture;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Random;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** A whole download with {@code transport = utp}: every connection runs over uTP, Noise on top, bytes identical. */
@Timeout(value = 300, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class UtpDownloadIntegrationTest {

    @TempDir
    Path tempDir;

    private TorrentSessionManager sender;
    private TorrentSessionManager receiver;
    private ExecutorService executor;

    @AfterEach
    void tearDown() {
        if (sender != null) {
            sender.shutdown();
        }
        if (receiver != null) {
            receiver.shutdown();
        }
        if (executor != null) {
            executor.shutdownNow();
        }
    }

    private Config config(String name, String transport) throws Exception {
        Config config = new Config();
        config.setPort(TorrentFixture.freePort());
        config.setDhtEnabled(false);
        config.setLsdEnabled(false);
        config.setSeedAfterComplete(true);
        config.setTransport(transport);
        config.setStateDirectory(Files.createDirectories(tempDir.resolve(name + "-state")).toString());
        return config;
    }

    @Test
    void aShareIsReceivedEntirelyOverUtp() throws Exception {
        Config senderConfig = config("sender", "auto");
        sender = new TorrentSessionManager(senderConfig);
        receiver = new TorrentSessionManager(config("receiver", "utp"));
        executor = Executors.newSingleThreadExecutor();
        ShareService shares = new ShareService(sender, senderConfig, new ManualPeriodic(), Clock.systemUTC(),
                executor);
        Path file = tempDir.resolve("clip.bin");
        byte[] bytes = new byte[12 * 1024 * 1024 + 5];
        new Random(29).nextBytes(bytes);
        Files.write(file, bytes);
        Share share = shares.createShare(file, ShareOptions.defaults(), null).result().get(60, TimeUnit.SECONDS);
        await().atMost(Duration.ofSeconds(30)).until(() -> sender.udpPort() != null);
        NodeIdentity identity = new IdentityStore(Path.of(senderConfig.getStateDirectory())).loadOrCreate();
        String link = ShareLink.forShare(share, identity, List.<URI>of(),
                List.of("127.0.0.1:" + senderConfig.getPort())).toPeerNexusUri();
        Path out = Files.createDirectories(tempDir.resolve("downloads"));

        String hash = new ShareReceiver(receiver).receive(link, out);

        TorrentSession session = receiver.getSession(hash);
        await().atMost(Duration.ofSeconds(240)).until(session::isComplete);
        assertThat(Files.mismatch(file, out.resolve("clip.bin"))).as("first differing byte, -1 if identical")
                .isEqualTo(-1L);
        assertThat(session.utpConnectionCount()).as("connections over uTP").isPositive();
        assertThat(session.noiseConnectionCount()).as("Noise ran over them unchanged").isPositive();
        assertThat(receiver.udpPort().localPort()).isEqualTo(receiver.getListenPort());
    }
}
