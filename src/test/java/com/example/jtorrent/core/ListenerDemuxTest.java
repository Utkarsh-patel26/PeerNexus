package com.example.jtorrent.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import com.example.jtorrent.config.Config;
import com.example.jtorrent.encryption.EncryptionMode;
import com.example.jtorrent.identity.IdentityStore;
import com.example.jtorrent.identity.NodeIdentity;
import com.example.jtorrent.support.FakeHttpTracker;
import com.example.jtorrent.support.FakeLeecher;
import com.example.jtorrent.support.FakeSeeder;
import com.example.jtorrent.support.TorrentFixture;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** One listening port tells Noise (PeerNexus nodes), MSE and plaintext BitTorrent apart and serves all three. */
@Timeout(value = 120, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class ListenerDemuxTest {

    private static final int PIECE = 16384;

    @TempDir
    Path tempDir;

    private TorrentSessionManager manager;

    @AfterEach
    void stop() {
        if (manager != null) {
            manager.shutdown();
        }
    }

    private static void fetchOnePiece(FakeLeecher leecher) throws IOException {
        leecher.sendInterested();
        await().atMost(Duration.ofSeconds(60)).until(leecher::isUnchoked);
        leecher.request(1, 0, PIECE);
        await().atMost(Duration.ofSeconds(30)).until(() -> leecher.bytesReceived() >= PIECE);
    }

    @Test
    void noiseMseAndPlaintextPeersAreAllServedOnTheSamePort() throws Exception {
        try (FakeHttpTracker tracker = new FakeHttpTracker().withInterval(1800)) {
            TorrentFixture fixture = TorrentFixture.create(Files.createDirectories(tempDir.resolve("src")), 3, PIECE,
                    tracker.announceUrl());
            Config config = new Config();
            config.setPort(TorrentFixture.freePort());
            config.setDhtEnabled(false);
            config.setLsdEnabled(false);
            config.setEncryption(EncryptionMode.ENABLED);
            config.setStateDirectory(Files.createDirectories(tempDir.resolve("state")).toString());
            manager = new TorrentSessionManager(config);
            NodeIdentity listenerNode = new IdentityStore(Path.of(config.getStateDirectory())).loadOrCreate();
            NodeIdentity recipient = new IdentityStore(tempDir.resolve("recipient")).loadOrCreate();
            try (FakeSeeder seeder = new FakeSeeder(fixture.torrent.infoHash(), fixture.content, PIECE)) {
                tracker.returningPeers(seeder.address());
                String hash = manager.addTorrent(fixture.torrentPath.toString(), tempDir.resolve("dl").toString());
                manager.startTorrent(hash);
                await().atMost(Duration.ofSeconds(60)).until(() -> manager.getSession(hash).isComplete());
                await().atMost(Duration.ofSeconds(30)).until(() -> manager.getListenPort() > 0);

                try (FakeLeecher noise = new FakeLeecher(fixture.torrent.infoHash(), config.getPort(), recipient,
                        listenerNode.nodeId())) {
                    assertThat(noise.isNoise()).isTrue();
                    assertThat(noise.remoteNodeId()).isEqualTo(listenerNode.nodeId());
                    fetchOnePiece(noise);
                }
                try (FakeLeecher mse = new FakeLeecher(fixture.torrent.infoHash(), config.getPort(),
                        EncryptionMode.FORCED)) {
                    assertThat(mse.isEncrypted()).isTrue();
                    assertThat(mse.isNoise()).isFalse();
                    fetchOnePiece(mse);
                }
                try (FakeLeecher plain = new FakeLeecher(fixture.torrent.infoHash(), config.getPort(),
                        EncryptionMode.DISABLED)) {
                    assertThat(plain.isEncrypted()).isFalse();
                    fetchOnePiece(plain);
                }
                NodeIdentity stranger = new IdentityStore(tempDir.resolve("stranger")).loadOrCreate();
                assertThatThrownBy(() -> new FakeLeecher(fixture.torrent.infoHash(), config.getPort(), recipient,
                        stranger.nodeId())).as("a recipient expecting another node is not fooled by this one")
                        .isInstanceOf(IOException.class);
            }
        }
    }
}
