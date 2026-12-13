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
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** Session A shares, session B receives from the link alone: nothing but the link is handed over. */
class ShareReceiveIntegrationTest {

    @TempDir
    Path tempDir;

    private TorrentSessionManager senderSessions;
    private TorrentSessionManager receiverSessions;
    private Config senderConfig;
    private ShareService shares;
    private ExecutorService executor;
    private NodeIdentity identity;

    private Config config(String name, String address) throws Exception {
        Config config = new Config();
        config.setPort(TorrentFixture.freePort());
        config.setListenAddress(address);
        config.setDhtEnabled(false);
        config.setSeedAfterComplete(true);
        config.setStateDirectory(Files.createDirectories(tempDir.resolve(name + "-state")).toString());
        return config;
    }

    @BeforeEach
    void setUp() throws Exception {
        senderConfig = config("sender", "127.0.0.2");
        senderSessions = new TorrentSessionManager(senderConfig);
        receiverSessions = new TorrentSessionManager(config("receiver", "127.0.0.3"));
        executor = Executors.newSingleThreadExecutor();
        shares = new ShareService(senderSessions, senderConfig, new ManualPeriodic(), Clock.systemUTC(), executor);
        // the link names the sender's own node, whose key its listener proves in the Noise handshake
        identity = new IdentityStore(Path.of(senderConfig.getStateDirectory())).loadOrCreate();
    }

    @AfterEach
    void tearDown() {
        senderSessions.shutdown();
        receiverSessions.shutdown();
        executor.shutdownNow();
    }

    private static void fillRandom(Path file, long length, long seed) throws Exception {
        Random random = new Random(seed);
        byte[] block = new byte[1 << 20];
        try (var out = Files.newOutputStream(file)) {
            for (long done = 0; done < length; done += block.length) {
                random.nextBytes(block);
                out.write(block, 0, (int) Math.min(block.length, length - done));
            }
        }
    }

    private String linkTo(Share share) {
        return ShareLink.forShare(share, identity, List.of(),
                List.of("127.0.0.2:" + senderConfig.getPort())).toPeerNexusUri();
    }

    @Test
    @Timeout(300)
    void aSixtyFourMegabyteFileSharedBySessionAArrivesAtSessionBFromTheLinkAlone() throws Exception {
        Path file = tempDir.resolve("movie.bin");
        fillRandom(file, 64L * 1024 * 1024, 7);
        Share share = shares.createShare(file, ShareOptions.defaults(), null).result().get(60, TimeUnit.SECONDS);
        String link = linkTo(share);
        Path out = Files.createDirectories(tempDir.resolve("downloads"));

        String hash = new ShareReceiver(receiverSessions).receive(link, out);

        assertThat(hash).isEqualTo(share.infoHash());
        TorrentSession session = receiverSessions.getSession(hash);
        await().atMost(Duration.ofSeconds(240)).until(session::isComplete);
        assertThat(Files.mismatch(file, out.resolve("movie.bin"))).as("first differing byte, -1 if identical")
                .isEqualTo(-1L);
        assertThat(session.noiseConnectionCount()).as("the sender was reached over the Noise channel")
                .isPositive();
    }

    @Test
    @Timeout(300)
    void aSharedFolderArrivesAsAFolderWithNestedUnicodeAndEmptyFilesIntact() throws Exception {
        Path folder = Files.createDirectories(tempDir.resolve("holiday photos"));
        Files.createDirectories(folder.resolve("day 1").resolve("raw"));
        fillRandom(folder.resolve("day 1").resolve("raw").resolve("img.bin"), 3L * 1024 * 1024 + 17, 1);
        fillRandom(folder.resolve("day 1").resolve("caf\u00e9 \u65e5\u672c.bin"), 700_000, 2);
        Files.write(folder.resolve("empty.txt"), new byte[0]);
        fillRandom(folder.resolve("notes.bin"), 5_000, 3);
        Share share = shares.createShare(folder, ShareOptions.defaults(), null).result().get(60, TimeUnit.SECONDS);
        Path out = Files.createDirectories(tempDir.resolve("downloads"));

        String hash = new ShareReceiver(receiverSessions).receive(linkTo(share), out);

        TorrentSession session = receiverSessions.getSession(hash);
        await().atMost(Duration.ofSeconds(240)).until(session::isComplete);
        Path received = out.resolve("holiday photos");
        try (var walk = Files.walk(folder)) {
            for (Path source : (Iterable<Path>) walk.filter(Files::isRegularFile)::iterator) {
                Path copy = received.resolve(folder.relativize(source));
                assertThat(Files.exists(copy)).as("received " + folder.relativize(source)).isTrue();
                assertThat(Files.mismatch(source, copy)).as(folder.relativize(source).toString()).isEqualTo(-1L);
            }
        }
    }
}
