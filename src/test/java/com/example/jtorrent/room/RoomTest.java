package com.example.jtorrent.room;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import com.example.jtorrent.room.RoomHarness.Events;
import com.example.jtorrent.room.RoomHarness.Node;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** Rooms of three to five nodes that reach each other through a relay on the loopback address. */
@Timeout(value = 90, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class RoomTest {

    @TempDir
    Path tempDir;

    private RoomHarness harness;

    @BeforeEach
    void start() throws Exception {
        harness = new RoomHarness(tempDir);
    }

    @AfterEach
    void stop() {
        harness.close();
    }

    private static List<String> names(Room room) {
        return room.members().stream().map(RoomMember::name).toList();
    }

    private static List<String> presentNames(Room room) {
        return room.members().stream().filter(RoomMember::present).map(RoomMember::name).toList();
    }

    /** A host and the given members, joined in that order by the link of the host. */
    private List<Room> room(String... joiners) throws Exception {
        Node hostNode = harness.node("Host");
        Room host = hostNode.create();
        List<Room> rooms = new ArrayList<>(List.of(host));
        for (String name : joiners) {
            Room joined = harness.node(name).join(RoomLink.parse(host.link().peerNexus()));
            rooms.add(joined);
            await().atMost(RoomHarness.WAIT).until(() -> host.members().size() == rooms.size());
        }
        for (Room room : rooms) {
            await().atMost(RoomHarness.WAIT).until(() -> room.members().size() == rooms.size());
        }
        return rooms;
    }

    @Test
    void concurrentRetriesBroadcastOnceAndFailedValidationDoesNotConsumeTheId() throws Exception {
        List<Room> rooms = room("Alice");
        Room alice = rooms.get(1);
        Events remote = new Events();
        Events local = new Events();
        rooms.get(0).addListener(remote);
        alice.addListener(local);
        assertThatThrownBy(() -> alice.say("", "attempt")).isInstanceOf(RoomException.class);
        try (var pool = java.util.concurrent.Executors.newFixedThreadPool(4)) {
            var ready = new java.util.concurrent.CyclicBarrier(4);
            var jobs = new ArrayList<java.util.concurrent.Future<Void>>();
            for (int i = 0; i < 4; i++) {
                jobs.add(pool.submit(() -> {
                    ready.await();
                    alice.say("one", "attempt");
                    return null;
                }));
            }
            for (var job : jobs) {
                job.get();
            }
        }
        assertThatThrownBy(() -> alice.say("different", "attempt")).isInstanceOf(RoomException.class);
        assertThatThrownBy(() -> alice.say("different", "x".repeat(65))).isInstanceOf(RoomException.class);
        alice.say("one", "intentional-repeat");
        alice.say("end");
        remote.await(RoomEvent.Chat.class, event -> event.text().equals("end"));
        local.await(RoomEvent.Chat.class, event -> event.text().equals("end"));
        for (Events events : List.of(remote, local)) {
            assertThat(events.of(RoomEvent.Chat.class)).extracting(RoomEvent.Chat::text)
                    .containsExactly("one", "one", "end");
        }
    }

    @Test
    void threeMembersSeeEachOtherAndChatAndReactToOneAnother() throws Exception {
        Node hostNode = harness.node("Host");
        Room host = hostNode.create();
        Events hostEvents = new Events();
        host.addListener(hostEvents);
        Room alice = harness.node("Alice").join(RoomLink.parse(host.link().peerNexus()));
        Events aliceEvents = new Events();
        alice.addListener(aliceEvents);
        Room bob = harness.node("Bob").join(RoomLink.parse(host.link().https()));
        Events bobEvents = new Events();
        bob.addListener(bobEvents);
        for (Room room : List.of(host, alice, bob)) {
            await().atMost(RoomHarness.WAIT).until(() -> presentNames(room).size() == 3);
            assertThat(names(room)).as("longest-present first").containsExactly("Host", "Alice", "Bob");
        }
        assertThat(host.members().get(0).host()).isTrue();
        assertThat(bob.members().get(0).host()).as("bob knows who the host is").isTrue();

        alice.say("hello everyone");
        bob.react("🎉");
        host.say("welcome");

        hostEvents.await(RoomEvent.Chat.class, chat -> chat.text().equals("hello everyone")
                && chat.from().name().equals("Alice"));
        bobEvents.await(RoomEvent.Chat.class, chat -> chat.text().equals("hello everyone")
                && chat.from().name().equals("Alice"));
        aliceEvents.await(RoomEvent.Reaction.class, reaction -> reaction.emoji().equals("🎉")
                && reaction.from().name().equals("Bob"));
        hostEvents.await(RoomEvent.Reaction.class, reaction -> reaction.emoji().equals("🎉"));
        aliceEvents.await(RoomEvent.Chat.class, chat -> chat.text().equals("welcome")
                && chat.from().name().equals("Host"));
        bobEvents.await(RoomEvent.Chat.class, chat -> chat.text().equals("welcome"));
        assertThat(aliceEvents.of(RoomEvent.Chat.class).stream().filter(c -> c.text().equals("hello everyone")))
                .as("a member also sees what it said itself, once").hasSize(1);
    }

    @Test
    void anInvitationWithTheWrongKeyIsRefused() throws Exception {
        Room host = harness.node("Host").create();
        RoomLink real = host.link();
        byte[] wrong = real.key();
        wrong[0] ^= 1;
        RoomLink forged = RoomLink.of(real.roomId(), real.hostNodeId(), real.relays(), wrong, "x");

        assertThatThrownBy(() -> harness.node("Mallory").join(forged)).isInstanceOf(RoomException.class);

        assertThat(host.members()).as("nobody was let in").hasSize(1);
    }

    @Test
    void aFullRoomRefusesAnotherMember() throws Exception {
        Room host = harness.node("Host").create();
        RoomLink link = host.link();
        List<Room> joined = new ArrayList<>();
        for (int i = 1; i < 8; i++) {
            joined.add(harness.node("M" + i).join(link));
        }
        await().atMost(RoomHarness.WAIT).until(() -> host.members().size() == 8);

        assertThatThrownBy(() -> harness.node("Late").join(link)).isInstanceOf(RoomException.class)
                .hasMessageContaining("full");
    }

    @Test
    void messagesAreBoundedInSizeAndInContent() throws Exception {
        List<Room> rooms = room("Alice");
        Room alice = rooms.get(1);

        assertThatThrownBy(() -> alice.say("")).isInstanceOf(RoomException.class);
        assertThatThrownBy(() -> alice.say("   ")).isInstanceOf(RoomException.class);
        assertThatThrownBy(() -> alice.say("x".repeat(Room.MAX_CHAT_BYTES + 1))).isInstanceOf(RoomException.class)
                .hasMessageContaining("too long");
        assertThatThrownBy(() -> alice.say("bell\u0007")).isInstanceOf(RoomException.class);
        assertThatThrownBy(() -> alice.react("x".repeat(Room.MAX_REACTION_BYTES + 1))).isInstanceOf(RoomException.class);
        assertThatThrownBy(() -> alice.react("")).isInstanceOf(RoomException.class);
        assertThatThrownBy(() -> alice.sendToAll(10, new byte[0])).isInstanceOf(RoomException.class);
        assertThatThrownBy(() -> alice.sendToAll(100, new byte[Room.MAX_BODY_BYTES + 1]))
                .isInstanceOf(RoomException.class);
        alice.say("x".repeat(Room.MAX_CHAT_BYTES));
        alice.say("line one\nline two");
    }

    @Test
    void aMemberThatSendsTooFastIsHeldBackAtTheSenderAndByTheHost() throws Exception {
        Node hostNode = harness.node("Host");
        Room host = hostNode.create();
        Events hostEvents = new Events();
        host.addListener(hostEvents);
        // the member's own limit is high, so only the host's limit can stop it
        Node aliceNode = harness.node("Alice");
        Room alice = Room.join(RoomLink.parse(host.link().peerNexus()), aliceNode.identity, "Alice",
                aliceNode.transport, RoomHarness.options().rate(1000, 1000));
        Node bobNode = harness.node("Bob");
        Room bob = bobNode.join(RoomLink.parse(host.link().peerNexus()));
        Events bobEvents = new Events();
        bob.addListener(bobEvents);
        Events aliceEvents = new Events();
        alice.addListener(aliceEvents);
        await().atMost(RoomHarness.WAIT).until(() -> bob.members().size() == 3);

        for (int i = 0; i < 60; i++) {
            alice.say("spam " + i);
        }

        aliceEvents.await(RoomEvent.Notice.class, notice -> notice.text().contains("too fast"));
        await().atMost(RoomHarness.WAIT).until(() -> hostEvents.of(RoomEvent.Chat.class).size() >= 5);
        assertThat(hostEvents.of(RoomEvent.Chat.class).size()).as("the host let a burst through, not 60")
                .isLessThan(30);
        assertThatThrownBy(() -> {
            for (int i = 0; i < 100; i++) {
                bob.say("fast " + i);
            }
        }).isInstanceOf(RoomException.class).hasMessageContaining("too fast");
    }

    @Test
    void aMemberWhoLeavesIsGoneForEveryone() throws Exception {
        List<Room> rooms = room("Alice", "Bob");
        Room host = rooms.get(0);
        Room alice = rooms.get(1);
        Room bob = rooms.get(2);
        Events hostEvents = new Events();
        host.addListener(hostEvents);
        Events bobEvents = new Events();
        bob.addListener(bobEvents);

        alice.leave();

        hostEvents.await(RoomEvent.MemberLeft.class, left -> left.member().name().equals("Alice"));
        bobEvents.await(RoomEvent.MemberLeft.class, left -> left.member().name().equals("Alice"));
        assertThat(names(host)).containsExactly("Host", "Bob");
        assertThat(names(bob)).containsExactly("Host", "Bob");
        assertThat(alice.isClosed()).isTrue();
        assertThatThrownBy(() -> alice.say("still here?")).isInstanceOf(RoomException.class);
    }

    @Test
    void aMemberWhoseConnectionDropsIsAwayAndThenBackInTheSamePlace() throws Exception {
        Node hostNode = harness.node("Host");
        Room host = hostNode.create();
        Events hostEvents = new Events();
        host.addListener(hostEvents);
        Node aliceNode = harness.node("Alice");
        Room alice = aliceNode.join(RoomLink.parse(host.link().peerNexus()));
        Room bob = harness.node("Bob").join(RoomLink.parse(host.link().peerNexus()));
        Events bobEvents = new Events();
        bob.addListener(bobEvents);
        await().atMost(RoomHarness.WAIT).until(() -> presentNames(bob).size() == 3);

        aliceNode.transport.dropLinks();

        bobEvents.await(RoomEvent.PresenceChanged.class, change -> change.member().name().equals("Alice")
                && !change.member().present());
        bobEvents.await(RoomEvent.PresenceChanged.class, change -> change.member().name().equals("Alice")
                && change.member().present());
        await().atMost(RoomHarness.WAIT).until(() -> presentNames(host).size() == 3);
        assertThat(names(host)).as("alice kept her place").containsExactly("Host", "Alice", "Bob");
        alice.say("I am back");
        bobEvents.await(RoomEvent.Chat.class, chat -> chat.text().equals("I am back"));
        assertThat(hostEvents.of(RoomEvent.MemberLeft.class)).isEmpty();
    }

    @Test
    void aJoinMessageThatIsRecordedAndSentAgainIsNotAnswered() throws Exception {
        Node hostNode = harness.node("Host");
        Room host = hostNode.create();
        Node eve = harness.node("Eve");
        RoomLink link = host.link();
        RoomCodec codec = new RoomCodec(link.roomId(), link.key());
        byte[] name = "Eve".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        byte[] body = new byte[1 + name.length];
        body[0] = 1;
        System.arraycopy(name, 0, body, 1, name.length);
        byte[] hello = codec.seal(eve.identity, 5_000_000_000_000L, Room.T_HELLO, body);

        int[] answers = new int[2];
        for (int attempt = 0; attempt < 2; attempt++) {
            RoomTransport.Link wire = eve.transport.dial(link.hostNodeId(), RoomTransport.tagFor(link.roomId()),
                    java.time.Duration.ofSeconds(5));
            java.io.DataOutputStream out = new java.io.DataOutputStream(wire.out());
            out.writeInt(1 + hello.length);
            out.writeByte(1);
            out.write(hello);
            out.flush();
            java.io.DataInputStream in = new java.io.DataInputStream(wire.in());
            try {
                answers[attempt] = in.readInt();
            } catch (java.io.IOException closed) {
                answers[attempt] = -1;
            }
        }

        assertThat(answers[0]).as("the first join is answered with the member list").isPositive();
        assertThat(answers[1]).as("the same bytes sent again are not answered").isEqualTo(-1);
    }

    @Test
    void aMemberWhoStaysAwayTooLongIsForgotten() throws Exception {
        Node hostNode = harness.node("Host");
        Room host = hostNode.create();
        Events hostEvents = new Events();
        host.addListener(hostEvents);
        Node aliceNode = harness.node("Alice");
        aliceNode.join(RoomLink.parse(host.link().peerNexus()));
        await().atMost(RoomHarness.WAIT).until(() -> presentNames(host).size() == 2);

        aliceNode.crash();

        hostEvents.await(RoomEvent.MemberLeft.class, left -> left.member().name().equals("Alice")
                && left.reason().contains("away"));
        assertThat(names(host)).containsExactly("Host");
    }

    @Test
    void theHostRemovesAMemberWhoIsToldSoAndCannotComeBack() throws Exception {
        Room host = harness.node("Host").create();
        RoomLink link = RoomLink.parse(host.link().peerNexus());
        Room alice = harness.node("Alice").join(link);
        Node bobNode = harness.node("Bob");
        Room bob = bobNode.join(link);
        await().atMost(RoomHarness.WAIT).until(() -> host.members().size() == 3);
        Events bobEvents = new Events();
        bob.addListener(bobEvents);
        Events aliceEvents = new Events();
        alice.addListener(aliceEvents);

        host.remove(bob.myNodeId());

        bobEvents.await(RoomEvent.Closed.class, closed -> closed.reason().contains("removed"));
        assertThat(bob.isClosed()).isTrue();
        assertThat(bob.isHost()).as("a removed member does not take the room over").isFalse();
        aliceEvents.await(RoomEvent.MemberLeft.class, left -> left.member().name().equals("Bob"));
        await().atMost(RoomHarness.WAIT).until(() -> names(alice).equals(List.of("Host", "Alice")));
        assertThat(names(host)).containsExactly("Host", "Alice");
        assertThatThrownBy(() -> bobNode.join(link)).isInstanceOf(RoomException.class).hasMessageContaining("removed");
    }

    /** The relay lets anybody into a call whose name they know, so the name must change for those who may not be in it. */
    @Test
    void afterARemovalTheCallHasANameThatOnlyTheMembersKnow() throws Exception {
        Room host = harness.node("Host").create();
        RoomLink link = RoomLink.parse(host.link().peerNexus());
        Node aliceNode = harness.node("Alice");
        Room alice = aliceNode.join(link);
        Room bob = harness.node("Bob").join(link);
        await().atMost(RoomHarness.WAIT).until(() -> host.members().size() == 3);
        assertThat(List.of(host.callName(), alice.callName(), bob.callName())).containsOnly(host.id());
        Events aliceEvents = new Events();
        alice.addListener(aliceEvents);

        host.remove(bob.myNodeId());

        aliceEvents.await(RoomEvent.CallMoved.class, moved -> true);
        await().atMost(RoomHarness.WAIT).until(bob::isClosed);
        String name = host.callName();
        assertThat(name).isNotEqualTo(host.id()).matches("[0-9a-f]{32}");
        assertThat(alice.callName()).isEqualTo(name);
        assertThat(bob.callName()).as("the one who was removed is not told").isEqualTo(host.id());

        Room late = harness.node("Late").join(link);
        await().atMost(RoomHarness.WAIT).until(() -> late.callName().equals(name));
    }

    @Test
    void lockingGivesTheCallANewNameAndSomeoneWhoWasAwayGetsItOnComingBack() throws Exception {
        List<Room> rooms = room("Alice");
        Room host = rooms.get(0);
        Room alice = rooms.get(1);
        host.setLocked(true);
        String locked = host.callName();
        assertThat(locked).as("who has the invitation knows the room's id").isNotEqualTo(host.id());
        await().atMost(RoomHarness.WAIT).until(() -> alice.callName().equals(locked));
        host.setLocked(false);
        assertThat(host.callName()).isEqualTo(locked);
        host.setLocked(true);
        assertThat(host.callName()).as("whoever came in while it was open and left again").isNotEqualTo(locked);
        await().atMost(RoomHarness.WAIT).until(() -> alice.callName().equals(host.callName()));
    }

    @Test
    void onlyTheHostCanRemoveAndNotItself() throws Exception {
        List<Room> rooms = room("Alice", "Bob");
        Room host = rooms.get(0);
        Room alice = rooms.get(1);
        Room bob = rooms.get(2);

        assertThatThrownBy(() -> alice.remove(bob.myNodeId())).isInstanceOf(RoomException.class)
                .hasMessageContaining("host");
        assertThatThrownBy(() -> host.remove(host.myNodeId())).isInstanceOf(RoomException.class)
                .hasMessageContaining("yourself");
        assertThatThrownBy(() -> host.remove(new byte[32])).isInstanceOf(RoomException.class)
                .hasMessageContaining("not in");
        assertThat(names(host)).containsExactly("Host", "Alice", "Bob");
    }

    @Test
    void aLockedRoomRefusesNewMembersButNotOnesWhoWereAlreadyIn() throws Exception {
        Room host = harness.node("Host").create();
        Node aliceNode = harness.node("Alice");
        aliceNode.join(RoomLink.parse(host.link().peerNexus()));
        await().atMost(RoomHarness.WAIT).until(() -> host.members().size() == 2);
        host.setLocked(true);
        assertThat(host.isLocked()).isTrue();

        assertThatThrownBy(() -> harness.node("Late").join(RoomLink.parse(host.link().peerNexus())))
                .isInstanceOf(RoomException.class).hasMessageContaining("locked");
        assertThat(names(host)).containsExactly("Host", "Alice");

        aliceNode.transport.dropLinks(); // the connection breaks, and Alice, who was in, comes back by herself
        await().atMost(RoomHarness.WAIT).until(() -> presentNames(host).equals(List.of("Host", "Alice")));
        assertThat(aliceNode.room.isClosed()).isFalse();

        host.setLocked(false);
        Room late = harness.node("Late2").join(RoomLink.parse(host.link().peerNexus()));
        await().atMost(RoomHarness.WAIT).until(() -> names(host).contains("Late2"));
        assertThat(late.isClosed()).isFalse();
    }

    @Test
    void aGuestCannotLockTheRoom() throws Exception {
        List<Room> rooms = room("Alice");

        assertThatThrownBy(() -> rooms.get(1).setLocked(true)).isInstanceOf(RoomException.class)
                .hasMessageContaining("host");
    }

    @Test
    void theHostLeavingHandsTheRoomToTheLongestPresentMember() throws Exception {
        List<Room> rooms = room("Alice", "Bob", "Carol");
        Room host = rooms.get(0);
        Room alice = rooms.get(1);
        Room bob = rooms.get(2);
        Room carol = rooms.get(3);
        Events bobEvents = new Events();
        bob.addListener(bobEvents);
        Events carolEvents = new Events();
        carol.addListener(carolEvents);

        host.leave();

        await().atMost(RoomHarness.WAIT).until(alice::isHost);
        bobEvents.await(RoomEvent.HostChanged.class, change -> change.host().name().equals("Alice"));
        carolEvents.await(RoomEvent.HostChanged.class, change -> change.host().name().equals("Alice"));
        for (Room room : List.of(alice, bob, carol)) {
            await().atMost(RoomHarness.WAIT).until(() -> presentNames(room).equals(List.of("Alice", "Bob", "Carol")));
            assertThat(room.epoch()).isEqualTo(2);
        }
        assertThat(bob.isHost()).isFalse();
        carol.say("still talking");
        bobEvents.await(RoomEvent.Chat.class, chat -> chat.text().equals("still talking"));
        assertThat(alice.link().hostNodeId()).as("the new invitation names the new host").isEqualTo(alice.myNodeId());
    }

    @Test
    void aHostThatVanishesIsReplacedByTheLongestPresentMemberAndNobodyIsLost() throws Exception {
        Node hostNode = harness.node("Host");
        Room host = hostNode.create();
        Room alice = harness.node("Alice").join(RoomLink.parse(host.link().peerNexus()));
        Room bob = harness.node("Bob").join(RoomLink.parse(host.link().peerNexus()));
        Room carol = harness.node("Carol").join(RoomLink.parse(host.link().peerNexus()));
        await().atMost(RoomHarness.WAIT).until(() -> presentNames(carol).size() == 4);
        Events bobEvents = new Events();
        bob.addListener(bobEvents);

        hostNode.crash();

        await().atMost(RoomHarness.WAIT).until(alice::isHost);
        for (Room room : List.of(alice, bob, carol)) {
            await().atMost(RoomHarness.WAIT).until(() -> presentNames(room).equals(List.of("Alice", "Bob", "Carol")));
            assertThat(room.epoch()).isEqualTo(2);
        }
        bobEvents.await(RoomEvent.HostChanged.class, change -> change.host().name().equals("Alice"));
        carol.say("we are still here");
        bobEvents.await(RoomEvent.Chat.class, chat -> chat.text().equals("we are still here"));
        assertThat(bob.isHost()).isFalse();
        assertThat(carol.isHost()).isFalse();
    }

    @Test
    void whenTheNextInLineIsGoneTooTheOneAfterThatTakesOver() throws Exception {
        Node hostNode = harness.node("Host");
        Room host = hostNode.create();
        Node aliceNode = harness.node("Alice");
        aliceNode.join(RoomLink.parse(host.link().peerNexus()));
        Room bob = harness.node("Bob").join(RoomLink.parse(host.link().peerNexus()));
        Room carol = harness.node("Carol").join(RoomLink.parse(host.link().peerNexus()));
        Room dave = harness.node("Dave").join(RoomLink.parse(host.link().peerNexus()));
        await().atMost(RoomHarness.WAIT).until(() -> presentNames(dave).size() == 5);

        hostNode.crash();
        aliceNode.crash();

        // two hosts in a row are given up: two timeouts of the failure detector one after the other, on a slow runner
        await().atMost(RoomHarness.WAIT.multipliedBy(3)).until(bob::isHost);
        for (Room room : List.of(bob, carol, dave)) {
            await().atMost(RoomHarness.WAIT.multipliedBy(3)).until(() -> presentNames(room).equals(List.of("Bob", "Carol", "Dave")));
        }
        dave.say("bob has the room");
        Events carolEvents = new Events();
        carol.addListener(carolEvents);
        dave.say("and again");
        carolEvents.await(RoomEvent.Chat.class, chat -> chat.text().equals("and again"));
        assertThat(carol.isHost()).isFalse();
        assertThat(dave.isHost()).isFalse();
    }

    @Test
    void featuresCanSendTheirOwnMessagesToEveryoneToTheHostAndToOneMember() throws Exception {
        List<Room> rooms = room("Alice", "Bob");
        Room host = rooms.get(0);
        Room alice = rooms.get(1);
        Room bob = rooms.get(2);
        Events hostEvents = new Events();
        host.addListener(hostEvents);
        Events bobEvents = new Events();
        bob.addListener(bobEvents);
        Events aliceEvents = new Events();
        alice.addListener(aliceEvents);

        alice.sendToAll(100, "to all".getBytes(StandardCharsets.UTF_8));
        alice.sendToHost(101, "to host".getBytes(StandardCharsets.UTF_8));
        host.sendTo(bob.myNodeId(), 102, "to bob".getBytes(StandardCharsets.UTF_8));

        bobEvents.await(RoomEvent.Message.class, m -> m.type() == 100 && !m.direct()
                && new String(m.body(), StandardCharsets.UTF_8).equals("to all") && m.from().name().equals("Alice"));
        hostEvents.await(RoomEvent.Message.class, m -> m.type() == 100 && !m.direct());
        hostEvents.await(RoomEvent.Message.class, m -> m.type() == 101 && m.direct()
                && new String(m.body(), StandardCharsets.UTF_8).equals("to host"));
        bobEvents.await(RoomEvent.Message.class, m -> m.type() == 102 && m.direct()
                && m.from().name().equals("Host"));
        assertThat(aliceEvents.of(RoomEvent.Message.class).stream().filter(m -> m.type() == 101 || m.type() == 102))
                .as("a message to the host or to bob does not reach alice").isEmpty();
        assertThatThrownBy(() -> alice.sendTo(bob.myNodeId(), 103, new byte[0])).isInstanceOf(RoomException.class)
                .hasMessageContaining("host");
    }

    @Test
    void fiveMembersAllHearEveryMessageOnceAndInTheOrderTheyWereSent() throws Exception {
        List<Room> rooms = room("Alice", "Bob", "Carol", "Dave");
        List<Events> events = new ArrayList<>();
        for (Room room : rooms) {
            Events collected = new Events();
            room.addListener(collected);
            events.add(collected);
        }

        for (int i = 0; i < 5; i++) {
            rooms.get(1 + i % 4).say("message " + i);
            int expected = i + 1;
            for (int member = 0; member < rooms.size(); member++) {
                int self = member;
                await().atMost(RoomHarness.WAIT).until(() -> events.get(self).of(RoomEvent.Chat.class).size() == expected);
            }
        }

        for (Events collected : events) {
            assertThat(collected.of(RoomEvent.Chat.class).stream().map(RoomEvent.Chat::text))
                    .containsExactly("message 0", "message 1", "message 2", "message 3", "message 4");
        }
    }
}
