package com.example.jtorrent.watchparty;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.jtorrent.player.PlayerState;
import com.example.jtorrent.room.RoomException;
import com.example.jtorrent.watchparty.SimWorld.Node;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * A watch party on a world with no real time in it: clocks that are seconds apart, players that run fast or slow, and a
 * network that delays each message by 50 to 200 ms (a fixed seed, so every run is the same).
 */
class WatchPartySimTest {

    private static final String MOVIE = "magnet:?xt=urn:btih:0123456789abcdef0123456789abcdef01234567";

    private static final class Party {
        final SimWorld world = new SimWorld(42, 50, 200);
        final Node host = world.new Node("host", 1, 0, 0.01, true);
        final Node ann = world.new Node("ann", 2, 5_000, 0.015, false);
        final Node ben = world.new Node("ben", 3, -3_000, -0.012, false);

        Party() {
            WatchParty.Options options = new WatchParty.Options();
            host.start(options);
            ann.start(options);
            ben.start(options);
        }

        /** Everybody has measured the host's clock and opened the movie, paused at the start. */
        Party ready() {
            world.run(4_000);
            host.party.attach(MOVIE, 0, "A movie");
            world.run(1_500);
            return this;
        }

        long expected() {
            return host.party.expectedPositionMillis();
        }

        long worst() {
            long worst = world.spreadMillis();
            for (Node node : world.nodes) {
                worst = Math.max(worst, Math.abs(node.player.positionMillis() - host.party.timeline()
                        .positionAt(world.now())));
            }
            return worst;
        }
    }

    @Test
    void membersWhoseClocksAreSecondsApartFindTheHostsClockWithinAFewMilliseconds() {
        Party party = new Party();

        party.world.run(6_000);

        assertThat(party.ann.party.isSynced()).isTrue();
        assertThat(party.ann.party.clockOffsetMillis()).as("the host is 5 s behind ann").isBetween(-5_040L, -4_960L);
        assertThat(party.ben.party.clockOffsetMillis()).as("the host is 3 s ahead of ben").isBetween(2_960L, 3_040L);
        assertThat(party.host.party.clockOffsetMillis()).isZero();
    }

    @Test
    void whatTheHostAttachesIsOpenedByEveryoneAtTheStart() {
        Party party = new Party().ready();

        for (Node node : party.world.nodes) {
            assertThat(node.opened).as(node.name).containsExactly(MOVIE + "#0");
            assertThat(node.player.state()).isEqualTo(PlayerState.PAUSED);
            assertThat(node.player.positionMillis()).isZero();
        }
    }

    @Test
    void afterEveryCommandThePlayersAreWithin150MillisecondsOfTheHost() {
        Party party = new Party().ready();

        party.host.party.play();
        party.world.run(600 + 2_000);
        long afterPlay = party.worst();
        for (Node node : party.world.nodes) {
            assertThat(node.player.state()).as(node.name).isEqualTo(PlayerState.PLAYING);
        }
        party.world.run(30_000);
        long whilePlaying = party.worst();

        party.host.party.pause();
        party.world.run(600 + 2_000);
        long afterPause = party.worst();
        for (Node node : party.world.nodes) {
            assertThat(node.player.state()).as(node.name).isEqualTo(PlayerState.PAUSED);
        }

        party.host.party.seek(1_800_000);
        party.world.run(600 + 2_000);
        long afterSeek = party.worst();
        assertThat(party.ann.player.positionMillis()).isBetween(1_799_900L, 1_800_100L);

        party.host.party.play();
        party.world.run(600 + 1_000);
        party.host.party.speed(1.5);
        party.world.run(600 + 6_000);
        long afterSpeed = party.worst();

        System.out.printf("SPREAD sim after play=%d, while playing 30 s=%d, after pause=%d, after seek=%d, "
                + "after speed=%d ms%n", afterPlay, whilePlaying, afterPause, afterSeek, afterSpeed);
        assertThat(afterPlay).isLessThan(150);
        assertThat(whilePlaying).isLessThan(150);
        assertThat(afterPause).isLessThan(150);
        assertThat(afterSeek).isLessThan(150);
        assertThat(afterSpeed).isLessThan(150);
        assertThat(party.ben.player.speed()).as("playing at 1.5 times, within the correction").isBetween(1.5 * 0.95,
                1.5 * 1.05);
    }

    @Test
    void aPlayerThatRunsFastIsSlowedDownAndNotSoughtBack() {
        Party party = new Party().ready();
        party.host.party.play();
        party.world.run(3_000);
        int seeksBefore = party.ann.player.seeks();

        long worstOfMinute = 0;
        for (int i = 0; i < 24; i++) {
            party.world.run(2_500);
            worstOfMinute = Math.max(worstOfMinute, party.worst());
            assertThat(party.ann.player.speed()).as("ann runs 1.5% fast, so she is slowed").isBetween(0.95, 1.0);
            assertThat(party.ben.player.speed()).as("ben runs 1.2% slow, so he is sped up").isBetween(1.0, 1.05);
        }

        System.out.printf("SPREAD sim worst of one minute with players 1.5%% fast and 1.2%% slow=%d ms%n",
                worstOfMinute);
        assertThat(worstOfMinute).isLessThan(150);
        assertThat(party.ann.player.seeks()).as("small gaps are not closed by seeking").isEqualTo(seeksBefore);
    }

    @Test
    void aBigGapIsClosedWithASeek() {
        Party party = new Party().ready();
        party.host.party.play();
        party.world.run(3_000);
        int seeksBefore = party.ben.player.seeks();

        party.ben.player.seek(party.ben.player.positionMillis() + 8_000); // somebody dragged the slider
        party.world.run(1_000);

        assertThat(party.ben.player.seeks()).isGreaterThan(seeksBefore);
        assertThat(party.worst()).isLessThan(150);
    }

    @Test
    void aSlightlyWrongPlayerIsMovedByTheDriftControllerAlone() {
        Party party = new Party().ready();
        party.host.party.play();
        party.world.run(3_000);

        int seeksBefore = party.ann.player.seeks();
        party.ann.player.seek(party.ann.player.positionMillis() + 400);
        int seeksAfterTheDrag = party.ann.player.seeks();
        party.world.run(12_000); // at most 5% of speed: 400 ms take 8 s to close, and the gap is allowed up to 150 ms

        assertThat(party.ann.player.seeks()).as("the party did not seek, it only changed the speed")
                .isEqualTo(seeksAfterTheDrag).isEqualTo(seeksBefore + 1);
        assertThat(party.worst()).isLessThan(150);
    }

    @Test
    void whenSomebodyWaitsForDataTheRoomWaitsToo() {
        Party party = new Party().ready();
        party.host.party.play();
        party.world.run(3_000);

        party.ben.player.setBuffering(true);
        party.world.run(3_000);

        for (Node node : party.world.nodes) {
            assertThat(node.player.state()).as(node.name + " waits with ben").isEqualTo(PlayerState.PAUSED);
        }
        long paused = party.ann.player.positionMillis();
        party.world.run(2_000);
        assertThat(party.ann.player.positionMillis()).as("nobody moves while the room waits").isEqualTo(paused);
        assertThat(party.worst()).isLessThan(150);

        party.ben.player.setBuffering(false);
        party.world.run(600 + 3_000);

        for (Node node : party.world.nodes) {
            assertThat(node.player.state()).as(node.name).isEqualTo(PlayerState.PLAYING);
        }
        assertThat(party.worst()).isLessThan(150);
        assertThat(party.ann.player.positionMillis()).isGreaterThan(paused + 1_500);
    }

    @Test
    void underTheOtherPolicyTheRoomPlaysOnAndTheLaggardCatchesUp() {
        Party party = new Party().ready();
        party.host.party.policy(BufferingPolicy.LAGGARD_CATCHES_UP);
        party.host.party.play();
        party.world.run(3_000);

        party.ben.player.setBuffering(true);
        party.world.run(4_000);

        assertThat(party.host.player.state()).isEqualTo(PlayerState.PLAYING);
        assertThat(party.ann.player.state()).isEqualTo(PlayerState.PLAYING);
        assertThat(party.host.player.positionMillis() - party.ben.player.positionMillis()).as("ben fell behind")
                .isGreaterThan(3_000);

        party.ben.player.setBuffering(false);
        party.world.run(1_500);

        assertThat(party.worst()).as("ben has caught up").isLessThan(150);
        assertThat(party.host.player.state()).isEqualTo(PlayerState.PLAYING);
    }

    @Test
    void aMemberWhoJoinsLateIsToldWhatIsWatchedAndWhereTheRoomIs() {
        Party party = new Party().ready();
        party.host.party.play();
        party.world.run(20_000);
        Node late = party.world.new Node("late", 4, 777, -0.004, false);
        late.start(new WatchParty.Options());

        party.host.announceMember(late);
        party.world.run(5_000);

        assertThat(late.opened).containsExactly(MOVIE + "#0");
        assertThat(late.player.state()).isEqualTo(PlayerState.PLAYING);
        assertThat(party.worst()).isLessThan(150);
        assertThat(late.player.positionMillis()).isGreaterThan(20_000);
    }

    @Test
    void onlyTheHostSteersAndAMemberCannotSpeakForTheHost() {
        Party party = new Party().ready();
        party.host.party.play();
        party.world.run(3_000);

        assertThatThrownBy(() -> party.ann.party.play()).isInstanceOf(RoomException.class);
        assertThatThrownBy(() -> party.ann.party.seek(5)).isInstanceOf(RoomException.class);
        assertThatThrownBy(() -> party.ann.party.attach("magnet:?xt=urn:btih:x", 0, "x"))
                .isInstanceOf(RoomException.class);
        // ann broadcasts a "pause" as if she were the host, and a source of her own
        party.ann.toAll(PartyMessages.TIMELINE, PartyMessages.state(new Timeline(99, false, 5, party.world.now(), 1.0),
                BufferingPolicy.PAUSE_ROOM));
        party.ann.toAll(PartyMessages.SOURCE, PartyMessages.source(new PartyMessages.Source("evil", 0, "")));
        party.world.run(3_000);

        assertThat(party.ben.player.state()).isEqualTo(PlayerState.PLAYING);
        assertThat(party.ben.party.timeline().seq()).isEqualTo(party.host.party.timeline().seq());
        assertThat(party.ben.opened).containsExactly(MOVIE + "#0");
        assertThat(party.worst()).isLessThan(150);
    }

    @Test
    void messagesThatAreNotWellFormedAreIgnored() {
        Party party = new Party().ready();
        party.host.party.play();
        party.world.run(3_000);

        party.ann.toAll(PartyMessages.TIMELINE, new byte[3]);
        party.ann.toAll(PartyMessages.SOURCE, new byte[] {0, 0, 0, 1, 0, 9, 1});
        party.ann.toAll(PartyMessages.PONG, new byte[5]);
        party.ann.toHost(PartyMessages.PING, new byte[2]);
        party.ann.toHost(PartyMessages.BUFFERING, new byte[0]);
        party.ann.toAll(250, new byte[10]);
        party.world.run(3_000);

        assertThat(party.worst()).isLessThan(150);
    }

    @Test
    void whenTheHostChangesTheNewHostGoesOnFromWhereTheRoomWas() {
        Party party = new Party().ready();
        party.host.party.play();
        party.world.run(20_000);

        party.ann.makeHost();
        for (Node node : party.world.nodes) {
            node.announceHost();
        }
        party.world.run(8_000);

        assertThat(party.ann.party.isSynced()).isTrue();
        assertThat(party.ben.party.clockOffsetMillis()).as("ben measures ann's clock now").isBetween(7_960L, 8_040L);
        long expectedNow = party.ann.party.expectedPositionMillis();
        assertThat(Math.abs(party.ann.player.positionMillis() - expectedNow)).isLessThan(150);
        assertThat(party.world.spreadMillis()).isLessThan(150);
        assertThat(party.ann.player.positionMillis()).as("it kept playing through the change").isGreaterThan(26_000);

        party.ann.party.pause();
        party.world.run(600 + 2_500);

        for (Node node : party.world.nodes) {
            assertThat(node.player.state()).as(node.name).isEqualTo(PlayerState.PAUSED);
        }
        assertThat(party.world.spreadMillis()).isLessThan(150);
    }

    @Test
    void theSameSeedGivesTheSameWorldEveryTime() {
        long[] first = run();
        long[] second = run();

        assertThat(second).isEqualTo(first);
    }

    private static long[] run() {
        Party party = new Party().ready();
        party.host.party.play();
        party.world.run(15_000);
        return new long[] {party.host.player.positionMillis(), party.ann.player.positionMillis(),
            party.ben.player.positionMillis(), party.ann.party.clockOffsetMillis()};
    }

    @Test
    void aMemberTheHostAllowedCanPauseAndSeekForEveryoneAndAnotherMemberStillCannot() {
        Party party = new Party().ready();
        party.host.party.play();
        party.world.run(3_000);
        assertThat(party.ann.party.canControl()).isFalse();

        party.host.party.allowControl(party.ann.id, true);
        party.world.run(1_000);
        assertThat(party.ann.party.canControl()).isTrue();
        party.ann.party.pause();
        party.world.run(2_000);
        party.ann.party.seek(60_000);
        party.world.run(2_000);

        for (Node node : party.world.nodes) {
            assertThat(node.player.state()).as(node.name).isEqualTo(PlayerState.PAUSED);
            assertThat(node.player.positionMillis()).as(node.name).isBetween(59_850L, 60_150L);
        }
        assertThat(party.ben.party.canControl()).isFalse();
        assertThatThrownBy(() -> party.ben.party.pause()).isInstanceOf(RoomException.class);
    }

    @Test
    void whenTheHostTakesTheControlsBackTheMemberCannotUseThemAndAFakedCommandIsIgnored() {
        Party party = new Party().ready();
        party.host.party.allowControl(party.ann.id, true);
        party.world.run(1_000);
        assertThat(party.host.party.controllerIds()).containsExactly(com.example.jtorrent.util.Base32.encode(party.ann.id));
        party.host.party.allowControl(party.ann.id, false);
        party.world.run(1_000);

        assertThat(party.host.party.controllerIds()).isEmpty();
        assertThat(party.ann.party.canControl()).isFalse();
        assertThatThrownBy(() -> party.ann.party.play()).isInstanceOf(RoomException.class);
        // ann sends a play on her own anyway: the host no longer lists her
        party.ann.toHost(PartyMessages.CONTROL, PartyMessages.control(PartyMessages.ACTION_PLAY, 0));
        party.world.run(3_000);
        for (Node node : party.world.nodes) {
            assertThat(node.player.state()).as(node.name).isEqualTo(PlayerState.PAUSED);
        }
    }

    private static long idOf(Node node, String title) {
        return node.party.queueView().stream().filter(line -> title.equals(line.get("title")))
            .map(line -> ((Number) line.get("id")).longValue()).findFirst().orElseThrow();
    }

    private static final String FIRST = "magnet:?xt=urn:btih:1111111111111111111111111111111111111111";
    private static final String SECOND = "magnet:?xt=urn:btih:2222222222222222222222222222222222222222";

    @Test
    void aSuggestionFromAMemberReachesEveryoneWithItsSuggestersVote() {
        Party party = new Party().ready();

        party.ann.party.queueAdd(FIRST, 0, "Film one");
        party.world.run(1_000);

        for (Node node : party.world.nodes) {
            List<java.util.Map<String, Object>> queue = node.party.queueView();
            assertThat(queue).as(node.name).hasSize(1);
            assertThat(queue.get(0)).containsEntry("title", "Film one").containsEntry("votes", 1);
        }
        assertThat(party.ann.party.queueView().get(0)).containsEntry("voted", true);
        assertThat(party.ben.party.queueView().get(0)).containsEntry("voted", false);
    }

    @Test
    void theTopVoteIsAttachedToEveryoneWhenTheHostPlaysNextAndLeavesTheQueue() {
        Party party = new Party().ready();
        party.ann.party.queueAdd(FIRST, 0, "Film one");
        party.ben.party.queueAdd(SECOND, 0, "Film two");
        party.world.run(1_000);
        long second = idOf(party.host, "Film two");
        party.host.party.queueVote(second, true);
        party.ann.party.queueVote(second, true);
        party.world.run(1_000);
        assertThat(party.ben.party.queueView()).anySatisfy(
            line -> assertThat(line).containsEntry("title", "Film two").containsEntry("votes", 3));

        assertThat(party.host.party.playNext()).isTrue();
        party.world.run(2_000);

        for (Node node : party.world.nodes) {
            assertThat(node.opened).as(node.name).endsWith(SECOND + "#0");
            assertThat(node.party.queueView()).as(node.name).hasSize(1).first().satisfies(
                line -> assertThat(line).containsEntry("title", "Film one"));
        }
    }

    @Test
    void aVoteTakenBackAndADoubleVoteCountOnce() {
        Party party = new Party().ready();
        party.ann.party.queueAdd(FIRST, 0, "Film one");
        party.world.run(1_000);
        long id = idOf(party.host, "Film one");

        party.ben.party.queueVote(id, true);
        party.ben.party.queueVote(id, true);
        party.world.run(1_000);
        assertThat(party.host.party.queueView().get(0)).containsEntry("votes", 2);

        party.ben.party.queueVote(id, false);
        party.world.run(1_000);
        assertThat(party.host.party.queueView().get(0)).containsEntry("votes", 1);
    }

    @Test
    void theSameVideoTwiceAndAFullQueueAreRefusedAndOnlyTheHostPlaysOrRemoves() {
        Party party = new Party().ready();
        party.ann.party.queueAdd(FIRST, 0, "Film one");
        party.ben.party.queueAdd(FIRST, 0, "Film one again");
        party.world.run(1_000);
        assertThat(party.host.party.queueView()).hasSize(1);

        for (int i = 0; i < WatchQueue.MAX_ITEMS + 2; i++) {
            party.host.party.queueAdd("magnet:?xt=urn:btih:" + String.format("%040d", i + 10), 0, "Film " + i);
        }
        party.world.run(2_000);
        assertThat(party.ben.party.queueView()).hasSize(WatchQueue.MAX_ITEMS);

        assertThatThrownBy(() -> party.ann.party.playNext()).isInstanceOf(RoomException.class);
        assertThatThrownBy(() -> party.ann.party.queueRemove(1)).isInstanceOf(RoomException.class);
        party.host.party.queueRemove(((Number) party.host.party.queueView().get(0).get("id")).longValue());
        party.world.run(1_000);
        assertThat(party.ann.party.queueView()).hasSize(WatchQueue.MAX_ITEMS - 1);
    }

    @Test
    void aMemberWhoJoinsLateGetsTheQueueAndAHostThatPlaysNextWithNothingQueuedSaysNo() {
        Party party = new Party().ready();
        assertThat(party.host.party.playNext()).isFalse();
        party.host.party.queueAdd(FIRST, 0, "Film one");
        party.world.run(1_000);

        Node late = party.world.new Node("late", 4, 777, -0.004, false);
        late.start(new WatchParty.Options());
        party.host.announceMember(late);
        party.world.run(5_000);

        assertThat(late.party.queueView()).hasSize(1);
    }

    @Test
    void aReactionIsKeptAtItsMomentOfTheVideoByEveryoneAndShownToALateMember() {
        Party party = new Party().ready();
        party.host.party.play();
        party.world.run(10_000);

        party.ann.party.react("\uD83D\uDE02");
        party.world.run(2_000);

        for (Node node : party.world.nodes) {
            List<java.util.Map<String, Object>> reactions = node.party.reactionView();
            assertThat(reactions).as(node.name).hasSize(1);
            assertThat(reactions.get(0)).containsEntry("emoji", "\uD83D\uDE02");
            assertThat(((Number) reactions.get(0).get("positionMs")).longValue()).as(node.name).isBetween(9_000L, 13_000L);
        }
        Node late = party.world.new Node("late", 4, 777, -0.004, false);
        late.start(new WatchParty.Options());
        party.host.announceMember(late);
        party.world.run(5_000);

        assertThat(late.party.reactionView()).hasSize(1);
    }

    @Test
    void reactionsToAnotherVideoStayWithThatVideo() {
        Party party = new Party().ready();
        party.world.run(1_000);
        party.host.party.react("A");
        party.world.run(1_000);

        party.host.party.attach(SECOND, 0, "Other");
        party.world.run(2_000);
        assertThat(party.ben.party.reactionView()).isEmpty();

        party.host.party.attach(MOVIE, 0, "A movie");
        party.world.run(2_000);
        assertThat(party.ben.party.reactionView()).hasSize(1);
    }

    @Test
    void aReactionNeedsAVideoAnEmojiOfSaneSizeAndFloodingIsHeldBack() {
        Party party = new Party().ready();
        assertThatThrownBy(() -> party.ann.party.react("")).isInstanceOf(RoomException.class);
        assertThatThrownBy(() -> party.ann.party.react("x".repeat(PartyMessages.MAX_EMOJI_BYTES + 1)))
            .isInstanceOf(RoomException.class);

        for (int i = 0; i < 40; i++) {
            party.ann.party.react("A");
        }
        party.world.run(3_000);
        assertThat(party.host.party.reactionView().size()).isLessThan(10).isGreaterThan(0);
    }

    @Test
    void aMemberWhoWasNeverAllowedCannotSendACommandByHand() {
        Party party = new Party().ready();

        party.ben.toHost(PartyMessages.CONTROL, PartyMessages.control(PartyMessages.ACTION_PLAY, 0));
        party.world.run(3_000);

        assertThat(party.host.player.state()).isEqualTo(PlayerState.PAUSED);
    }

    @Test
    void theControlsAreGivenAgainToAMemberWhoComesBackAndEndWhenTheHostChanges() {
        Party party = new Party().ready();
        party.host.party.allowControl(party.ann.id, true);
        party.world.run(1_000);

        party.host.announceMember(party.ann);
        party.world.run(1_000);
        assertThat(party.ann.party.canControl()).isTrue();

        party.ben.makeHost();
        party.world.nodes.forEach(Node::announceHost);
        party.world.run(2_000);

        assertThat(party.ann.party.canControl()).as("the new host starts with nobody allowed").isFalse();
        assertThat(party.ben.party.canControl()).isTrue();
    }
}
