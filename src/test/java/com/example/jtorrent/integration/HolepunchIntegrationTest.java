package com.example.jtorrent.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.example.jtorrent.config.Config;
import com.example.jtorrent.core.TorrentSession;
import com.example.jtorrent.holepunch.HolepunchMessage;
import com.example.jtorrent.logging.Logger;
import com.example.jtorrent.support.FakeHolepunchPeer;
import com.example.jtorrent.support.FakeHttpTracker;
import com.example.jtorrent.support.ManualPeriodic;
import com.example.jtorrent.support.RunningSession;
import com.example.jtorrent.support.TorrentFixture;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** A session as the middle node of BEP 55, and as a node that is introduced to a peer it cannot reach. */
@Timeout(value = 180, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class HolepunchIntegrationTest {

    @TempDir
    Path tempDir;

    private interface Scenario {
        void run(TorrentSession session, byte[] infoHash, FakeHttpTracker tracker) throws Exception;
    }

    private void withSession(int fakes, boolean[] advertise, Scenario scenario, FakeHolepunchPeer[] peersOut)
            throws Exception {
        try (FakeHttpTracker tracker = new FakeHttpTracker().withInterval(1800)) {
            TorrentFixture fixture = TorrentFixture.create(Files.createDirectories(tempDir.resolve("src")), 4, 16384,
                    tracker.announceUrl());
            for (int i = 0; i < fakes; i++) {
                peersOut[i] = new FakeHolepunchPeer(fixture.torrent.infoHash(), advertise[i]);
            }
            try {
                tracker.returningPeers(java.util.Arrays.stream(peersOut).limit(fakes)
                        .map(FakeHolepunchPeer::address).toArray(InetSocketAddress[]::new));
                Config config = new Config();
                config.setPort(TorrentFixture.freePort());
                config.setDhtEnabled(false);
                config.setPexEnabled(true);
                config.setSeedAfterComplete(false);
                config.setStateDirectory(Files.createDirectories(tempDir.resolve("state")).toString());
                TorrentSession session = new TorrentSession(fixture.torrentPath.toUri(), tempDir.resolve("dl"), config,
                        Logger.getLogger("hp"), new ManualPeriodic());
                try (RunningSession running = new RunningSession(session)) {
                    for (int i = 0; i < fakes; i++) {
                        FakeHolepunchPeer peer = peersOut[i];
                        await().atMost(Duration.ofSeconds(60)).until(peer::clientIsConnected);
                    }
                    scenario.run(session, fixture.torrent.infoHash(), tracker);
                }
            } finally {
                for (int i = 0; i < fakes; i++) {
                    if (peersOut[i] != null) {
                        peersOut[i].close();
                    }
                }
            }
        }
    }

    @Test
    void asTheMiddleNodeItIntroducesTwoPeersAndTellsTheAskerWhyItCannot() throws Exception {
        FakeHolepunchPeer[] peers = new FakeHolepunchPeer[3];
        withSession(3, new boolean[] {true, true, false}, (session, hash, tracker) -> {
            FakeHolepunchPeer asker = peers[0];
            FakeHolepunchPeer target = peers[1];
            FakeHolepunchPeer plain = peers[2];
            InetSocketAddress stranger = new InetSocketAddress(InetAddress.getByName("203.0.113.77"), 6881);

            asker.send(new HolepunchMessage(HolepunchMessage.RENDEZVOUS, target.address(), 0));
            await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> {
                assertThat(target.received()).extracting(HolepunchMessage::type).contains(HolepunchMessage.CONNECT);
                assertThat(asker.received()).extracting(HolepunchMessage::type).contains(HolepunchMessage.CONNECT);
            });
            assertThat(target.received().get(0).address()).as("the target is told where the asker is")
                    .isEqualTo(asker.address());
            assertThat(asker.received().get(0).address()).isEqualTo(target.address());

            asker.send(new HolepunchMessage(HolepunchMessage.RENDEZVOUS, stranger, 0));
            asker.send(new HolepunchMessage(HolepunchMessage.RENDEZVOUS, plain.address(), 0));
            asker.send(new HolepunchMessage(HolepunchMessage.RENDEZVOUS, asker.address(), 0));
            await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> assertThat(asker.received())
                    .filteredOn(m -> m.type() == HolepunchMessage.ERROR).extracting(HolepunchMessage::errorCode)
                    .containsExactly(HolepunchMessage.ERR_NO_SUCH_PEER, HolepunchMessage.ERR_NO_SUPPORT,
                            HolepunchMessage.ERR_NO_SELF));
        }, peers);
    }

    @Test
    void aConnectMessageMakesTheSessionDialThatAddressAtOnce() throws Exception {
        FakeHolepunchPeer[] peers = new FakeHolepunchPeer[2];
        withSession(1, new boolean[] {true}, (session, hash, tracker) -> {
            FakeHolepunchPeer introducer = peers[0];
            try (FakeHolepunchPeer other = new FakeHolepunchPeer(hash, true)) {
                introducer.send(new HolepunchMessage(HolepunchMessage.CONNECT, other.address(), 0));

                await().atMost(Duration.ofSeconds(30)).until(() -> other.accepted() > 0);
            }
        }, peers);
    }

    @Test
    void aPeerLearnedByExchangeThatCannotBeReachedIsAskedForThroughTheOneThatToldUs() throws Exception {
        FakeHolepunchPeer[] peers = new FakeHolepunchPeer[1];
        withSession(1, new boolean[] {true}, (session, hash, tracker) -> {
            FakeHolepunchPeer introducer = peers[0];
            InetSocketAddress behindNat;
            try (java.net.ServerSocket closed = new java.net.ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
                behindNat = new InetSocketAddress(InetAddress.getLoopbackAddress(), closed.getLocalPort());
            }
            await().atMost(Duration.ofSeconds(60)).until(() -> {
                introducer.sendPex(java.util.List.of(behindNat));
                return introducer.received().stream().anyMatch(m -> m.type() == HolepunchMessage.RENDEZVOUS);
            });

            assertThat(introducer.received().get(0).address()).isEqualTo(behindNat);
            assertThat(introducer.received().stream().filter(m -> m.type() == HolepunchMessage.RENDEZVOUS))
                    .as("once, not on every retry").hasSize(1);

            // the introduction comes, the dial fails again (nothing listens there): no second request, no loop
            introducer.send(new HolepunchMessage(HolepunchMessage.CONNECT, behindNat, 0));
            await().during(Duration.ofSeconds(8)).atMost(Duration.ofSeconds(20)).untilAsserted(() -> assertThat(
                    introducer.received().stream().filter(m -> m.type() == HolepunchMessage.RENDEZVOUS)).hasSize(1));
        }, peers);
    }

    @Test
    void theSessionAdvertisesUtHolepunchWhenItHasAUdpPort() throws Exception {
        FakeHolepunchPeer[] peers = new FakeHolepunchPeer[1];
        withSession(1, new boolean[] {true}, (session, hash, tracker) -> assertThat(peers[0]
                .clientAdvertises(HolepunchMessage.NAME)).isTrue(), peers);
    }
}
