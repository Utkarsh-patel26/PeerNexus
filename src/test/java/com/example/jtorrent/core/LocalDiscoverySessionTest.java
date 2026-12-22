package com.example.jtorrent.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.example.jtorrent.config.Config;
import com.example.jtorrent.discovery.LoopbackLsdNetwork;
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
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** Two computers on one network, no internet: the link names no address and no relay, LSD finds the sender. */
@Timeout(value = 120, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class LocalDiscoverySessionTest {

    @TempDir
    Path tempDir;

    private final LoopbackLsdNetwork network = new LoopbackLsdNetwork();
    private TorrentSessionManager sender;
    private TorrentSessionManager receiver;
    private ExecutorService executor;

    private Config config(String name, boolean lsd) throws Exception {
        Config config = new Config();
        config.setPort(TorrentFixture.freePort());
        config.setDhtEnabled(false);
        config.setLsdEnabled(lsd);
        config.setSeedAfterComplete(true);
        config.setStateDirectory(Files.createDirectories(tempDir.resolve(name + "-state")).toString());
        return config;
    }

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

    private Share share(Config senderConfig, Path file) throws Exception {
        executor = Executors.newSingleThreadExecutor();
        ShareService shares = new ShareService(sender, senderConfig, new ManualPeriodic(), Clock.systemUTC(), executor);
        return shares.createShare(file, ShareOptions.defaults(), null).result().get(60, TimeUnit.SECONDS);
    }

    private Path file() throws Exception {
        Path file = tempDir.resolve("holiday.bin");
        byte[] bytes = new byte[3 * 1024 * 1024 + 11];
        new Random(5).nextBytes(bytes);
        Files.write(file, bytes);
        return file;
    }

    @Test
    void aLinkWithNoAddressAndNoRelayIsReceivedFromTheSenderOnTheSameNetwork() throws Exception {
        Config senderConfig = config("sender", true);
        sender = new TorrentSessionManager(senderConfig);
        sender.useLocalDiscovery(List.of(network.join()));
        receiver = new TorrentSessionManager(config("receiver", true));
        receiver.useLocalDiscovery(List.of(network.join()));
        Path file = file();
        Share share = share(senderConfig, file);
        NodeIdentity identity = new IdentityStore(Files.createDirectories(tempDir.resolve("id"))).loadOrCreate();
        String link = ShareLink.forShare(share, identity, List.of(), List.of()).toPeerNexusUri();
        Path out = Files.createDirectories(tempDir.resolve("downloads"));

        String hash = new ShareReceiver(receiver).receive(link, out);

        TorrentSession session = receiver.getSession(hash);
        await().atMost(Duration.ofSeconds(90)).until(session::isComplete);
        assertThat(Files.mismatch(file, out.resolve("holiday.bin"))).isEqualTo(-1L);
        assertThat(session.getLocalPeers()).as("the sender was found on the local network")
                .anyMatch(peer -> peer.getPort() == senderConfig.getPort());
    }

    @Test
    void privateTorrentFileStaysOffTheLocalDiscoveryTransportEvenOnFirstStart() throws Exception {
        sender = new TorrentSessionManager(config("sender", true));
        LoopbackLsdNetwork.Member transport = network.join();
        sender.useLocalDiscovery(List.of(transport));
        try (var tracker = new com.example.jtorrent.support.FakeHttpTracker()) {
            Path torrent = tempDir.resolve("private.torrent");
            new com.example.jtorrent.metadata.TorrentCreator.Builder()
                    .addTracker(tracker.announceUrl()).setPrivate(true).build().createTorrent(file(), torrent, null);
            String hash = sender.addTorrent(torrent.toString(), tempDir.toString());
            var registered = sender.torrentFileOf(hash);
            Files.move(torrent, tempDir.resolve("renamed.torrent"));
            sender.startTorrent(hash);
            await().atMost(Duration.ofSeconds(30)).until(() -> sender.getSession(hash).isComplete());
            assertThat(sender.getSession(hash).getTorrentFile()).isSameAs(registered);
            assertThat(transport.sentCount()).isZero();
        }
    }

    @Test
    void withLocalDiscoverySwitchedOffNothingIsAnnounced() throws Exception {
        Config senderConfig = config("sender", false);
        sender = new TorrentSessionManager(senderConfig);
        LoopbackLsdNetwork.Member transport = network.join();
        sender.useLocalDiscovery(List.of(transport));

        Share share = share(senderConfig, file());

        await().atMost(Duration.ofSeconds(30)).until(() -> sender.getSession(share.infoHash()).isRunning());
        await().pollDelay(Duration.ofMillis(500)).atMost(Duration.ofSeconds(5)).until(() -> true);
        assertThat(transport.sentCount()).isZero();
    }
}
