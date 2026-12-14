package com.example.jtorrent.player.mpv;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.example.jtorrent.player.PlayerState;
import com.example.jtorrent.watchparty.PartyChannel;
import com.example.jtorrent.watchparty.SystemScheduler;
import com.example.jtorrent.watchparty.Timeline;
import com.example.jtorrent.watchparty.WatchParty;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.Random;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/**
 * Two real mpv players kept in step by a watch party: the host's, and a member's whose computer clock is 3 s off, with
 * every message held back by 50 to 200 ms. Like {@link RealMpvPlaybackIT} it needs mpv (CI installs it; locally it is found
 * through {@code PEERNEXUS_MPV} or the PATH) and fails without it.
 */
@Timeout(value = 240, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class WatchPartyRealMpvIT {

    private static final List<String> HEADLESS = List.of("--vo=null", "--ao=null", "--no-config");

    @TempDir
    Path tempDir;

    /** A channel between two nodes in this process, delaying what arrives by 50 to 200 ms. */
    private static final class Link implements PartyChannel {
        private final byte[] id;
        private final boolean host;
        private final ScheduledExecutorService wire;
        private final Random random;
        private Link other;
        private Receiver receiver;
        private long lastDelivery;

        Link(int number, boolean host, ScheduledExecutorService wire, long seed) {
            this.id = new byte[32];
            this.id[0] = (byte) number;
            this.host = host;
            this.wire = wire;
            this.random = new Random(seed);
        }

        private synchronized long delay() {
            long now = System.nanoTime() / 1_000_000;
            long at = Math.max(now + 50 + random.nextInt(151), lastDelivery);
            lastDelivery = at;
            return at - now;
        }

        private void send(int type, byte[] body, boolean direct) {
            Link to = other;
            wire.schedule(() -> to.receiver.message(id, type, body, direct), to.delay(), TimeUnit.MILLISECONDS);
        }

        @Override
        public boolean isHost() {
            return host;
        }

        @Override
        public byte[] myNodeId() {
            return id;
        }

        @Override
        public byte[] hostNodeId() {
            return host ? id : other.id;
        }

        @Override
        public void toAll(int type, byte[] body) {
            send(type, body, false);
        }

        @Override
        public void toHost(int type, byte[] body) {
            send(type, body, true);
        }

        @Override
        public boolean toMember(byte[] nodeId, int type, byte[] body) {
            send(type, body, true);
            return true;
        }

        @Override
        public void setReceiver(Receiver receiver) {
            this.receiver = receiver;
        }
    }

    private static void settle(Timeline command, long afterStartMillis) {
        await().atMost(Duration.ofSeconds(60)).pollInterval(Duration.ofMillis(20))
                .until(() -> System.currentTimeMillis() >= command.atHostMillis() + afterStartMillis);
    }

    @Test
    void aMemberWhosePlayerIsARealMpvFollowsTheHostWithin150Milliseconds() throws Exception {
        Optional<Path> found = MpvLauncher.find("");
        assertThat(found).as("mpv must be installed (CI installs it) or named by PEERNEXUS_MPV").isPresent();
        Path mpv = found.get();
        Path video = tempDir.resolve("test.mkv");
        Process encode = new ProcessBuilder(mpv.toString(), "av://lavfi:testsrc=duration=90:size=160x120:rate=25",
                "--no-config", "--o=" + video, "--of=matroska", "--ovc=mpeg4", "--ovcopts=b=100k", "--really-quiet")
                .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
        assertThat(encode.waitFor(120, TimeUnit.SECONDS)).as("mpv encodes the test video").isTrue();
        assertThat(Files.size(video)).isGreaterThan(20_000);

        ScheduledExecutorService wire = Executors.newScheduledThreadPool(1);
        MpvBackend hostPlayer = MpvLauncher.launch(new MpvLauncher.Options(mpv, 0, "host", false, HEADLESS),
                MpvBackend.Timeouts.normal());
        MpvBackend memberPlayer = MpvLauncher.launch(new MpvLauncher.Options(mpv, 0, "member", false, HEADLESS),
                MpvBackend.Timeouts.normal());
        Link hostLink = new Link(1, true, wire, 11);
        Link memberLink = new Link(2, false, wire, 12);
        hostLink.other = memberLink;
        memberLink.other = hostLink;
        SystemScheduler hostClock = new SystemScheduler();
        SystemScheduler memberClock = new SystemScheduler(() -> System.currentTimeMillis() + 3_000);
        WatchParty.Options options = new WatchParty.Options().stateMillis(1_000).syncMillis(1_000);
        WatchParty host = null;
        WatchParty member = null;
        try {
            hostPlayer.load(video.toString(), 0);
            memberPlayer.load(video.toString(), 0);
            await().atMost(Duration.ofSeconds(30)).until(() -> hostPlayer.durationMillis() > 80_000
                    && memberPlayer.durationMillis() > 80_000);
            host = new WatchParty(hostLink, () -> hostPlayer, (locator, file) -> { }, hostClock, options);
            member = new WatchParty(memberLink, () -> memberPlayer, (locator, file) -> { }, memberClock, options);
            WatchParty memberParty = member;
            WatchParty hostParty = host;
            await().atMost(Duration.ofSeconds(30)).until(memberParty::isSynced);
            assertThat(memberParty.clockOffsetMillis()).as("the host is 3 s behind the member").isBetween(-3_060L,
                    -2_940L);

            host.play();
            await().atMost(Duration.ofSeconds(30)).until(() -> memberPlayer.state() == PlayerState.PLAYING
                    && hostPlayer.state() == PlayerState.PLAYING);
            settle(hostParty.timeline(), 4_000);
            long afterPlay = Math.abs(hostPlayer.positionMillis() - memberPlayer.positionMillis());
            System.out.printf("POSITIONS after play: host=%d member=%d%n", hostPlayer.positionMillis(),
                    memberPlayer.positionMillis());

            host.pause();
            await().atMost(Duration.ofSeconds(30)).until(() -> !hostParty.timeline().playing());
            settle(hostParty.timeline(), 2_500);
            await().atMost(Duration.ofSeconds(30)).until(() -> memberPlayer.state() == PlayerState.PAUSED
                    && hostPlayer.state() == PlayerState.PAUSED);
            long afterPause = Math.abs(hostPlayer.positionMillis() - memberPlayer.positionMillis());

            host.seek(40_000);
            await().atMost(Duration.ofSeconds(30)).until(() -> hostParty.timeline().positionMillis() == 40_000);
            settle(hostParty.timeline(), 2_500);
            long afterSeek = Math.abs(hostPlayer.positionMillis() - memberPlayer.positionMillis());
            assertThat(memberPlayer.positionMillis()).isBetween(39_800L, 40_300L);

            host.play();
            await().atMost(Duration.ofSeconds(30)).until(() -> hostParty.timeline().playing());
            settle(hostParty.timeline(), 5_000);
            long afterPlayAgain = Math.abs(hostPlayer.positionMillis() - memberPlayer.positionMillis());

            System.out.printf("SPREAD real mpv, member clock 3 s off, 50-200 ms jitter: after play=%d, after pause=%d, "
                    + "after seek=%d, after play again=%d ms%n", afterPlay, afterPause, afterSeek, afterPlayAgain);
            assertThat(afterPlay).isLessThan(150);
            assertThat(afterPause).isLessThan(150);
            assertThat(afterSeek).isLessThan(150);
            assertThat(afterPlayAgain).isLessThan(150);
            assertThat(memberPlayer.positionMillis()).as("the member went on playing").isGreaterThan(44_000);
        } finally {
            if (host != null) {
                host.close();
            }
            if (member != null) {
                member.close();
            }
            hostClock.close();
            memberClock.close();
            hostPlayer.close();
            memberPlayer.close();
            wire.shutdownNow();
        }
    }
}
