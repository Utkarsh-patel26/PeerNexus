package com.example.jtorrent.watchparty;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.example.jtorrent.player.PlayerBackend;
import com.example.jtorrent.player.PlayerState;
import com.example.jtorrent.room.Room;
import com.example.jtorrent.room.RoomHarness;
import com.example.jtorrent.room.RoomHarness.Node;
import com.example.jtorrent.room.RoomLink;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/**
 * Three members of a room, on the real clock and through a real relay: the clocks of two of them are seconds off, their
 * players run fast and slow, and every message that arrives is held back by 50 to 200 ms (a fixed seed). After each
 * command of the host the three players must be within 150 ms of one another.
 */
@Timeout(value = 120, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class WatchPartyRoomTest {

    private static final String MOVIE = "magnet:?xt=urn:btih:0123456789abcdef0123456789abcdef01234567";

    private static final long MIN_DELAY = 50;
    private static final long MAX_DELAY = 200;
    /**
     * An exchange measures the clock wrong by at most half the difference between its two delays, 75 ms here, however good
     * the code is. The rest is for a busy computer that runs a timer late.
     */
    private static final long CLOCK_ERROR = (MAX_DELAY - MIN_DELAY) / 2 + 25;

    @TempDir
    Path tempDir;

    private RoomHarness harness;
    private final List<AutoCloseable> closers = new ArrayList<>();

    /** One member: a clock of its own, a player of its own, and a party in the room. */
    private final class Member {
        final String name;
        final FakePlayer player;
        final WatchParty party;
        final AtomicBoolean opened = new AtomicBoolean();

        Member(String name, Room room, long skew, double rateError, long seed) {
            this.name = name;
            this.player = new FakePlayer(System::currentTimeMillis, rateError);
            SystemScheduler scheduler = new SystemScheduler(() -> System.currentTimeMillis() + skew);
            JitterChannel channel = new JitterChannel(new RoomChannel(room), seed, MIN_DELAY, MAX_DELAY);
            this.party = new WatchParty(channel, () -> opened.get() ? player : null, (locator, file) -> opened.set(true),
                    scheduler, new WatchParty.Options().stateMillis(1_000).syncMillis(1_000));
            closers.add(party);
            closers.add(scheduler);
            closers.add(channel);
        }
    }

    @BeforeEach
    void start() throws Exception {
        harness = new RoomHarness(tempDir);
    }

    @AfterEach
    void stop() throws Exception {
        for (AutoCloseable closer : closers) {
            closer.close();
        }
        harness.close();
    }

    private static long spread(Member... members) {
        long min = Long.MAX_VALUE;
        long max = Long.MIN_VALUE;
        for (Member member : members) {
            long position = member.player.positionMillis();
            min = Math.min(min, position);
            max = Math.max(max, position);
        }
        return max - min;
    }

    /** Wait until this many milliseconds have passed since the command started (on the real clock). */
    private static void settle(Timeline command, long afterStartMillis) {
        await().atMost(Duration.ofSeconds(30)).pollInterval(Duration.ofMillis(20))
                .until(() -> System.currentTimeMillis() >= command.atHostMillis() + afterStartMillis);
    }

    @Test
    void threeMembersStayWithin150MillisecondsAfterEveryCommandDespiteSkewedClocksDriftingPlayersAndJitter()
            throws Exception {
        Node hostNode = harness.node("Host");
        Room hostRoom = hostNode.create();
        Room annRoom = harness.node("Ann").join(RoomLink.parse(hostRoom.link().peerNexus()));
        Room benRoom = harness.node("Ben").join(RoomLink.parse(hostRoom.link().https()));
        Member host = new Member("host", hostRoom, 0, 0.01, 1);
        Member ann = new Member("ann", annRoom, 4_000, 0.015, 2);
        Member ben = new Member("ben", benRoom, -2_500, -0.012, 3);
        await().atMost(RoomHarness.WAIT).until(() -> hostRoom.members().size() == 3 && benRoom.members().size() == 3);
        await().atMost(RoomHarness.WAIT).until(() -> ann.party.isSynced() && ben.party.isSynced());
        assertThat(ann.party.clockOffsetMillis()).as("the host is 4 s behind ann")
                .isBetween(-4_000 - CLOCK_ERROR, -4_000 + CLOCK_ERROR);
        assertThat(ben.party.clockOffsetMillis()).as("the host is 2.5 s ahead of ben")
                .isBetween(2_500 - CLOCK_ERROR, 2_500 + CLOCK_ERROR);

        host.party.attach(MOVIE, 0, "A movie");
        await().atMost(RoomHarness.WAIT).until(() -> host.opened.get() && ann.opened.get() && ben.opened.get());

        host.party.play();
        await().atMost(RoomHarness.WAIT).until(() -> host.party.timeline().playing());
        Timeline play = host.party.timeline();
        settle(play, 3_000);
        long afterPlay = spread(host, ann, ben);
        assertThat(ann.player.state()).isEqualTo(PlayerState.PLAYING);
        assertThat(ben.player.state()).isEqualTo(PlayerState.PLAYING);

        settle(play, 12_000);
        long whilePlaying = spread(host, ann, ben);

        host.party.pause();
        await().atMost(RoomHarness.WAIT).until(() -> !host.party.timeline().playing());
        Timeline pause = host.party.timeline();
        settle(pause, 2_000);
        long afterPause = spread(host, ann, ben);
        assertThat(ann.player.state()).isEqualTo(PlayerState.PAUSED);
        assertThat(ben.player.state()).isEqualTo(PlayerState.PAUSED);

        host.party.seek(1_800_000);
        await().atMost(RoomHarness.WAIT).until(() -> host.party.timeline().positionMillis() == 1_800_000);
        Timeline seek = host.party.timeline();
        settle(seek, 2_000);
        long afterSeek = spread(host, ann, ben);

        host.party.play();
        await().atMost(RoomHarness.WAIT).until(() -> host.party.timeline().playing()
                && host.party.timeline().seq() > seek.seq());
        Timeline playAgain = host.party.timeline();
        settle(playAgain, 1_500);
        host.party.speed(1.25);
        await().atMost(RoomHarness.WAIT).until(() -> host.party.timeline().speed() == 1.25);
        Timeline speed = host.party.timeline();
        settle(speed, 5_000);
        long afterSpeed = spread(host, ann, ben);

        System.out.printf("SPREAD loopback (3 members, clocks 4 s and 2.5 s off, players 1.0%%/1.5%%/1.2%% off, 50-200 ms "
                + "jitter) after play=%d, while playing=%d, after pause=%d, after seek=%d, after speed=%d ms%n",
                afterPlay, whilePlaying, afterPause, afterSeek, afterSpeed);
        assertThat(afterPlay).isLessThan(150);
        assertThat(whilePlaying).isLessThan(150);
        assertThat(afterPause).isLessThan(150);
        assertThat(afterSeek).isLessThan(150);
        assertThat(afterSpeed).isLessThan(150);
        assertThat(ann.player.speed()).isBetween(1.25 * 0.95, 1.25 * 1.05);
    }

    @Test
    void whenTheHostLeavesTheRoomTheNextHostKeepsEveryoneInStep() throws Exception {
        Node hostNode = harness.node("Host");
        Room hostRoom = hostNode.create();
        Room annRoom = harness.node("Ann").join(RoomLink.parse(hostRoom.link().peerNexus()));
        Room benRoom = harness.node("Ben").join(RoomLink.parse(hostRoom.link().peerNexus()));
        Member host = new Member("host", hostRoom, 0, 0.0, 1);
        Member ann = new Member("ann", annRoom, 3_000, 0.01, 2);
        Member ben = new Member("ben", benRoom, -1_000, -0.01, 3);
        await().atMost(RoomHarness.WAIT).until(() -> ann.party.isSynced() && ben.party.isSynced());
        host.party.attach(MOVIE, 0, "A movie");
        await().atMost(RoomHarness.WAIT).until(() -> ann.opened.get() && ben.opened.get());
        host.party.play();
        await().atMost(RoomHarness.WAIT).until(() -> host.party.timeline().playing());
        settle(host.party.timeline(), 3_000);

        hostRoom.leave();

        await().atMost(RoomHarness.WAIT).until(annRoom::isHost);
        await().atMost(RoomHarness.WAIT).until(() -> ben.party.isSynced() && ann.party.timeline().seq() > 1
                && ben.party.timeline().seq() == ann.party.timeline().seq());
        Timeline carried = ann.party.timeline();
        settle(carried, 4_000);
        long afterChange = spread(ann, ben);
        assertThat(ann.player.state()).isEqualTo(PlayerState.PLAYING);
        assertThat(ben.player.state()).isEqualTo(PlayerState.PLAYING);
        assertThat(ben.player.positionMillis()).as("the film went on through the change").isGreaterThan(6_000);

        ann.party.pause();
        await().atMost(RoomHarness.WAIT).until(() -> !ann.party.timeline().playing());
        settle(ann.party.timeline(), 2_000);
        long afterPause = spread(ann, ben);
        assertThat(ben.player.state()).isEqualTo(PlayerState.PAUSED);

        System.out.printf("SPREAD loopback after the host left: %d ms while playing, %d ms after the new host paused%n",
                afterChange, afterPause);
        assertThat(afterChange).isLessThan(150);
        assertThat(afterPause).isLessThan(150);
        PlayerBackend unused = ben.player;
        assertThat(unused).isNotNull();
    }

    @Test
    void aVideoThatCannotBeOpenedSaysWhyAndCanBeTriedAgain() throws Exception {
        Room room = harness.node("Host").create();
        java.util.concurrent.atomic.AtomicReference<String> problem =
                new java.util.concurrent.atomic.AtomicReference<>("mpv was not found");
        java.util.concurrent.atomic.AtomicInteger tries = new java.util.concurrent.atomic.AtomicInteger();
        SystemScheduler scheduler = new SystemScheduler(System::currentTimeMillis);
        RoomChannel channel = new RoomChannel(room);
        WatchParty party = new WatchParty(channel, () -> null, (locator, file) -> {
            tries.incrementAndGet();
            if (problem.get() != null) {
                throw new java.io.IOException(problem.get());
            }
        }, scheduler, new WatchParty.Options());
        closers.add(party);
        closers.add(scheduler);

        party.attach(MOVIE, 0, "A movie");
        await().atMost(RoomHarness.WAIT).until(() -> "mpv was not found".equals(party.openError()));

        problem.set(null);
        party.retryOpen();
        await().atMost(RoomHarness.WAIT).until(() -> tries.get() == 2 && party.openError() == null);
    }
}
