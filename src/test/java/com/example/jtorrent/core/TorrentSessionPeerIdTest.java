package com.example.jtorrent.core;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.jtorrent.config.Config;
import com.example.jtorrent.logging.Logger;
import com.example.jtorrent.support.FakeHttpTracker;
import com.example.jtorrent.support.FakeSeeder;
import com.example.jtorrent.support.TorrentFixture;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

class TorrentSessionPeerIdTest {

    @TempDir
    Path tempDir;

    private TorrentSession sessionFor(URI input, Config config) {
        return new TorrentSession(input, tempDir, config, Logger.getLogger("peer-id-test"));
    }

    @Test
    void peerIdHasClientPrefixAndTwelveRandomNonZeroTrailingBytes() {
        byte[] id = sessionFor(URI.create("file:///none.torrent"), new Config()).getPeerId();

        assertThat(id).hasSize(20);
        assertThat(new String(id, 0, 8, StandardCharsets.US_ASCII)).isEqualTo(com.example.jtorrent.util.FormatUtils.peerIdPrefix(com.example.jtorrent.util.BuildInfo.version()));
        assertThat(Arrays.copyOfRange(id, 8, 20)).isNotEqualTo(new byte[12]);
        for (int i = 8; i < 20; i++) {
            assertThat(id[i]).as("byte %d is printable", i).isBetween((byte) 0x21, (byte) 0x7e);
        }
    }

    @Test
    void peerIdIsStableForTheLifetimeOfASession() {
        TorrentSession session = sessionFor(URI.create("file:///none.torrent"), new Config());

        assertThat(session.getPeerId()).isEqualTo(session.getPeerId());
    }

    @Test
    void differentSessionsGetDifferentPeerIds() {
        byte[] first = sessionFor(URI.create("file:///a.torrent"), new Config()).getPeerId();
        byte[] second = sessionFor(URI.create("file:///b.torrent"), new Config()).getPeerId();

        assertThat(first).isNotEqualTo(second);
    }

    @Test
    @Timeout(60)
    void trackerAnnouncesAndPeerHandshakeCarryTheSameRandomPeerId() throws Exception {
        try (FakeHttpTracker tracker = new FakeHttpTracker()) {
            TorrentFixture fixture = TorrentFixture.create(tempDir, 3, 16384, tracker.announceUrl());
            try (FakeSeeder seeder = new FakeSeeder(fixture.torrent.infoHash(), fixture.content, 16384)) {
                tracker.returningPeers(seeder.address());

                Config config = new Config();
                config.setPort(TorrentFixture.freePort());
                config.setDhtEnabled(false);
                config.setStateDirectory(tempDir.resolve("state").toString());
                TorrentSession session = new TorrentSession(fixture.torrentPath.toUri(),
                        tempDir.resolve("downloads"), config, Logger.getLogger("peer-id-e2e"));
                Thread runner = new Thread(() -> {
                    try {
                        session.start();
                    } catch (Exception ignored) {
                        // the session is stopped by the test
                    }
                }, "session-runner");
                runner.setDaemon(true);
                runner.start();

                try {
                    assertThat(seeder.awaitHandshake(30, TimeUnit.SECONDS)).as("peer handshake").isTrue();
                } finally {
                    session.stop();
                    runner.join(10_000);
                }

                byte[] expected = session.getPeerId();
                assertThat(Arrays.copyOfRange(expected, 8, 20)).isNotEqualTo(new byte[12]);
                assertThat(tracker.announces()).isNotEmpty();
                for (FakeHttpTracker.Announce announce : tracker.announces()) {
                    assertThat(announce.peerId()).isEqualTo(expected);
                }
                assertThat(seeder.remotePeerIds().get(0)).isEqualTo(expected);
            }
        }
    }
}
