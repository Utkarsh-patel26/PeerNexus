package com.example.jtorrent.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.example.jtorrent.config.Config;
import com.example.jtorrent.identity.IdentityStore;
import com.example.jtorrent.identity.NodeIdentity;
import com.example.jtorrent.logging.Logger;
import com.example.jtorrent.metadata.MetadataFetcher;
import com.example.jtorrent.support.FakeHttpTracker;
import com.example.jtorrent.support.FakeSeeder;
import com.example.jtorrent.support.TorrentFixture;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** A node that asks another PeerNexus node for a torrent's metadata (a magnet link) does it over Noise. */
@Timeout(value = 120, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class MetadataOverNoiseTest {

    private static final int PIECE = 16384;

    @TempDir
    Path tempDir;

    private TorrentSessionManager manager;

    @AfterEach
    void tearDown() {
        if (manager != null) {
            manager.shutdown();
        }
    }

    private byte[] fetch(TorrentFixture fixture, int port, NodeIdentity me) throws Exception {
        Config client = new Config();
        MetadataFetcher fetcher = new MetadataFetcher(fixture.torrent.infoHash(), new byte[20], client,
                Logger.getLogger("metadata-noise"));
        if (me != null) {
            fetcher.useIdentity(me);
        }
        byte[] metadata = fetcher.fetchMetadata(List.of(new InetSocketAddress(InetAddress.getLoopbackAddress(), port)));
        assertThat(MessageDigest.getInstance("SHA-1").digest(metadata)).isEqualTo(fixture.torrent.infoHash());
        lastNoise = fetcher.noiseFetches();
        return metadata;
    }

    private int lastNoise;

    @Test
    void theMetadataComesOverNoiseWhenThePeerNamesItselfAsAPeerNexusNode() throws Exception {
        try (FakeHttpTracker tracker = new FakeHttpTracker().withInterval(1800)) {
            TorrentFixture fixture = TorrentFixture.create(Files.createDirectories(tempDir.resolve("src")), 3, PIECE,
                    tracker.announceUrl());
            Config config = new Config();
            config.setPort(TorrentFixture.freePort());
            config.setDhtEnabled(false);
            config.setLsdEnabled(false);
            config.setStateDirectory(Files.createDirectories(tempDir.resolve("state")).toString());
            manager = new TorrentSessionManager(config);
            NodeIdentity recipient = new IdentityStore(tempDir.resolve("recipient")).loadOrCreate();
            try (FakeSeeder seeder = new FakeSeeder(fixture.torrent.infoHash(), fixture.content, PIECE)) {
                tracker.returningPeers(seeder.address());
                String hash = manager.addTorrent(fixture.torrentPath.toString(), tempDir.resolve("dl").toString());
                manager.startTorrent(hash);
                await().atMost(Duration.ofSeconds(60)).until(() -> manager.getSession(hash).isComplete());
                await().atMost(Duration.ofSeconds(30)).until(() -> manager.getListenPort() > 0);

                fetch(fixture, config.getPort(), recipient);

                assertThat(lastNoise).as("the metadata came over a Noise connection").isEqualTo(1);
            }
        }
    }

    private int plaintextConnectionsWhenTheSeederNames(NodeIdentity named, NodeIdentity me) throws Exception {
        try (FakeHttpTracker tracker = new FakeHttpTracker().withInterval(1800)) {
            TorrentFixture fixture = TorrentFixture.create(Files.createDirectories(tempDir.resolve("src")), 3, PIECE,
                    tracker.announceUrl());
            try (FakeSeeder seeder = new FakeSeeder(fixture.torrent.infoHash(), fixture.content, PIECE)
                    .withMetadata(fixture.torrent.infoBytes()).namingItselfAs(named)) {
                fetch(fixture, seeder.address().getPort(), me);
                return seeder.plaintextConnections();
            }
        }
    }

    @Test
    void aPeerThatNamesANodeButCannotSpeakNoiseIsAskedAgainInTheClear() throws Exception {
        NodeIdentity me = new IdentityStore(tempDir.resolve("me")).loadOrCreate();
        NodeIdentity other = new IdentityStore(tempDir.resolve("other")).loadOrCreate();

        int plaintext = plaintextConnectionsWhenTheSeederNames(other, me);

        assertThat(lastNoise).as("nothing came over Noise").isZero();
        assertThat(plaintext).as("the first try that named it, then the answer in the clear").isEqualTo(2);
    }

    @Test
    void aPeerThatNamesOurOwnNodeIsNotDialledOverNoise() throws Exception {
        NodeIdentity me = new IdentityStore(tempDir.resolve("me")).loadOrCreate();

        int plaintext = plaintextConnectionsWhenTheSeederNames(me, me);

        assertThat(plaintext).as("one connection: no redial to ourselves").isEqualTo(1);
    }

    @Test
    void withoutAnIdentityTheMetadataStillComesButInTheClear() throws Exception {
        try (FakeHttpTracker tracker = new FakeHttpTracker().withInterval(1800)) {
            TorrentFixture fixture = TorrentFixture.create(Files.createDirectories(tempDir.resolve("src")), 3, PIECE,
                    tracker.announceUrl());
            Config config = new Config();
            config.setPort(TorrentFixture.freePort());
            config.setDhtEnabled(false);
            config.setLsdEnabled(false);
            config.setStateDirectory(Files.createDirectories(tempDir.resolve("state")).toString());
            manager = new TorrentSessionManager(config);
            try (FakeSeeder seeder = new FakeSeeder(fixture.torrent.infoHash(), fixture.content, PIECE)) {
                tracker.returningPeers(seeder.address());
                String hash = manager.addTorrent(fixture.torrentPath.toString(), tempDir.resolve("dl").toString());
                manager.startTorrent(hash);
                await().atMost(Duration.ofSeconds(60)).until(() -> manager.getSession(hash).isComplete());
                await().atMost(Duration.ofSeconds(30)).until(() -> manager.getListenPort() > 0);

                fetch(fixture, config.getPort(), null);

                assertThat(lastNoise).isZero();
            }
        }
    }
}
