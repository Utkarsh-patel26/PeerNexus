package com.example.jtorrent.room;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import com.example.jtorrent.room.RoomHarness.Events;
import com.example.jtorrent.room.RoomHarness.Node;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** Handing a room to a member who agrees, over a relay that belongs to neither. */
@Timeout(value = 90, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class RoomHandoverTest {

    @TempDir
    Path tempDir;

    private RoomHarness harness;
    private Node adaNode;
    private Node benNode;
    private Node cleoNode;
    private Room ada;
    private Room ben;
    private Room cleo;
    private final Events atAda = new Events();
    private final Events atBen = new Events();

    @BeforeEach
    void start() throws Exception {
        harness = new RoomHarness(tempDir);
        adaNode = harness.node("Ada");
        ada = adaNode.create();
        ada.addListener(atAda);
        RoomLink link = RoomLink.parse(ada.link().peerNexus());
        benNode = harness.node("Ben");
        ben = benNode.join(link);
        ben.addListener(atBen);
        cleoNode = harness.node("Cleo");
        cleo = cleoNode.join(link);
        await().atMost(RoomHarness.WAIT).until(() -> List.of(ada, ben, cleo).stream()
                .allMatch(room -> room.members().size() == 3));
    }

    @AfterEach
    void stop() {
        harness.close();
    }

    private void offerTo(Node node, Events events) {
        ada.offerHost(node.identity.nodeId());
        events.await(RoomEvent.HostOffer.class, offer -> offer.state().equals("offered"));
    }

    private static boolean here(Room room) {
        return room.members().stream().filter(RoomMember::present).count() == 3;
    }

    @Test
    void whoAgreesBecomesTheHostAndTheLastHostStaysAsAMember() throws Exception {
        offerTo(benNode, atBen);
        assertThat(ada.isHost()).as("nothing changes before the answer").isTrue();
        ben.answerOffer(true);

        await().atMost(RoomHarness.WAIT).until(() -> ben.isHost() && !ada.isHost() && here(ada) && here(ben) && here(cleo));
        atAda.await(RoomEvent.HostOffer.class, offer -> offer.state().equals("accepted"));
        assertThat(ada.epoch()).isEqualTo(2);
        for (Room room : List.of(ada, ben, cleo)) {
            assertThat(room.link().hostNodeId()).isEqualTo(benNode.identity.nodeId());
            assertThat(room.members()).filteredOn(RoomMember::host).extracting(RoomMember::name).containsExactly("Ben");
        }
        // the room goes on: a message, a newcomer by the fresh invitation, and the first host hosting again
        Events atCleo = new Events();
        cleo.addListener(atCleo);
        ada.say("still here");
        atCleo.await(RoomEvent.Chat.class, chat -> chat.text().equals("still here"));
        Room dora = harness.node("Dora").join(RoomLink.parse(ada.link().peerNexus()));
        await().atMost(RoomHarness.WAIT).until(() -> dora.members().size() == 4);
        assertThat(dora.members()).extracting(RoomMember::order).doesNotHaveDuplicates();
        ben.offerHost(adaNode.identity.nodeId());
        atAda.await(RoomEvent.HostOffer.class, offer -> offer.state().equals("offered"));
        ada.answerOffer(true);
        await().atMost(RoomHarness.WAIT).until(() -> ada.isHost() && !ben.isHost() && ben.isConnected());
    }

    @Test
    void whoDeclinesChangesNothing() {
        offerTo(benNode, atBen);
        ben.answerOffer(false);
        atAda.await(RoomEvent.HostOffer.class, offer -> offer.state().equals("declined"));
        assertThat(ada.isHost()).isTrue();
        assertThat(ada.epoch()).isEqualTo(1);
        assertThat(ada.offeredTo()).isNull();
        assertThatThrownBy(() -> ben.answerOffer(true)).isInstanceOf(RoomException.class);
    }

    @Test
    void anOfferThatIsTakenBackCannotBeAccepted() {
        offerTo(benNode, atBen);
        ada.cancelOffer();
        atBen.await(RoomEvent.HostOffer.class, offer -> offer.state().equals("cancelled"));
        assertThatThrownBy(() -> ben.answerOffer(true)).isInstanceOf(RoomException.class);
        assertThat(ada.isHost()).isTrue();
    }

    @Test
    void onlyTheHostOffersAndOnlyToSomebodyElseWhoIsHere() {
        assertThatThrownBy(() -> ben.offerHost(cleoNode.identity.nodeId())).hasMessageContaining("Only the host");
        assertThatThrownBy(() -> ada.offerHost(adaNode.identity.nodeId())).hasMessageContaining("already");
        assertThatThrownBy(() -> ada.offerHost(new byte[32])).hasMessageContaining("not connected");
        assertThatThrownBy(() -> ben.answerOffer(true)).hasMessageContaining("no offer");
    }

    @Test
    void theLockAndTheRemovedStayWhenTheHostChanges() throws Exception {
        Node dora = harness.node("Dora");
        ada.remove(cleoNode.identity.nodeId());
        await().atMost(RoomHarness.WAIT).until(cleo::isClosed);
        ada.setLocked(true);
        await().atMost(RoomHarness.WAIT).until(ben::isLocked);
        offerTo(benNode, atBen);
        ben.answerOffer(true);
        await().atMost(RoomHarness.WAIT).until(() -> ben.isHost() && ada.isConnected());
        assertThat(ben.callName()).as("the call keeps its secret name").isNotEqualTo(ben.id()).isEqualTo(ada.callName());

        RoomLink fresh = RoomLink.parse(ben.link().peerNexus());
        assertThatThrownBy(() -> dora.join(fresh)).hasMessageContaining("locked");
        ben.setLocked(false);
        assertThatThrownBy(() -> cleoNode.join(fresh)).hasMessageContaining("removed");
    }

    @Test
    void theLockOutlivesAHostThatVanishes() throws Exception {
        ada.setLocked(true);
        await().atMost(RoomHarness.WAIT).until(() -> ben.isLocked() && cleo.isLocked());
        adaNode.crash();
        await().atMost(RoomHarness.WAIT).until(() -> ben.isHost() && cleo.isConnected()
                && cleo.members().size() == 2);
        Node dora = harness.node("Dora");
        assertThatThrownBy(() -> dora.join(RoomLink.parse(ben.link().peerNexus()))).hasMessageContaining("locked");
    }

    @Test
    void whenTheNextHostVanishesRightAfterAgreeingTheRoomStillHasOneHost() {
        offerTo(benNode, atBen);
        ben.answerOffer(true);
        atAda.await(RoomEvent.HostOffer.class, offer -> offer.state().equals("accepted"));
        benNode.crash();
        await().atMost(RoomHarness.WAIT).until(() -> ada.isHost() != cleo.isHost()
                && ada.isConnected() && cleo.isConnected()
                && List.of(ada, cleo).stream().allMatch(room -> room.members().stream()
                        .filter(RoomMember::present).count() == 2));
    }
}
