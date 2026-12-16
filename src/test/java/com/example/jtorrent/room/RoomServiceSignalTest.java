package com.example.jtorrent.room;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.jtorrent.events.EventBus;
import com.example.jtorrent.events.RoomActivityEvent;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** Call signals travel between the members of a room through a real relay, to one member or to all. */
@Timeout(value = 90, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class RoomServiceSignalTest {

    @TempDir
    Path tempDir;

    private RoomHarness harness;
    private final List<Map<String, Object>> signals = new CopyOnWriteArrayList<>();
    private final Consumer<RoomActivityEvent> listener = event -> {
        if ("signal".equals(event.getMessage().get("event"))) {
            signals.add(event.getMessage());
        }
    };

    @BeforeEach
    void start() throws Exception {
        harness = new RoomHarness(tempDir);
        EventBus.getInstance().subscribe(RoomActivityEvent.class, listener);
    }

    @AfterEach
    void stop() {
        EventBus.getInstance().unsubscribe(RoomActivityEvent.class, listener);
        harness.close();
    }

    private RoomService service(RoomHarness.Node node) {
        return new RoomService(node.identity, node.transport, () -> List.of(harness.relayUri()), RoomHarness.options(),
                null);
    }

    private String nodeId(RoomHarness.Node node) {
        return com.example.jtorrent.util.Base32.encode(node.identity.nodeId());
    }

    @Test
    void aSignalToOneMemberReachesThatMemberAndNoOtherAndCarriesWhoSentIt() throws Exception {
        RoomHarness.Node a = harness.node("Ada");
        RoomHarness.Node b = harness.node("Bea");
        RoomHarness.Node c = harness.node("Cy");
        RoomService sa = service(a);
        RoomService sb = service(b);
        RoomService sc = service(c);
        Room room = sa.create("Party", "Ada");
        sb.join(room.link().https(), "Bea");
        sc.join(room.link().https(), "Cy");
        Awaitility.await().atMost(RoomHarness.WAIT).until(() -> room.members().size() == 3);
        String big = "v=0 ".repeat(2_000);

        sb.signal(room.id(), nodeId(c), big);
        sb.signal(room.id(), nodeId(a), "to the host");

        Awaitility.await().atMost(RoomHarness.WAIT).until(() -> signals.size() >= 2);
        assertThat(signals).anySatisfy(signal -> {
            assertThat(signal.get("to")).isEqualTo(nodeId(c));
            assertThat(signal.get("from")).isEqualTo(nodeId(b));
            assertThat(signal.get("data")).isEqualTo(big);
            assertThat(signal.get("receiver")).isEqualTo(nodeId(c));
        });
        assertThat(signals).anySatisfy(signal -> {
            assertThat(signal.get("data")).isEqualTo("to the host");
            assertThat(signal.get("receiver")).isEqualTo(nodeId(a));
        });
        assertThat(signals).as("nobody else was told").noneMatch(signal ->
                signal.get("data").equals(big) && !signal.get("receiver").equals(nodeId(c)));
    }

    @Test
    void aSignalToEveryoneReachesEveryoneButTheSender() throws Exception {
        RoomHarness.Node a = harness.node("Ada");
        RoomHarness.Node b = harness.node("Bea");
        RoomService sa = service(a);
        RoomService sb = service(b);
        Room room = sa.create("Party", "Ada");
        sb.join(room.link().https(), "Bea");
        Awaitility.await().atMost(RoomHarness.WAIT).until(() -> room.members().size() == 2);

        sa.signal(room.id(), "*", "hello all");

        Awaitility.await().atMost(RoomHarness.WAIT).until(() -> !signals.isEmpty());
        assertThat(signals).hasSize(1);
        assertThat(signals.get(0).get("receiver")).isEqualTo(nodeId(b));
        assertThat(signals.get(0).get("from")).isEqualTo(nodeId(a));
    }

    @Test
    void aBurstOfSignalsDoesNotUseUpWhatChatMaySend() throws Exception {
        RoomHarness.Node a = harness.node("Ada");
        RoomHarness.Node b = harness.node("Bea");
        RoomService sa = service(a);
        RoomService sb = service(b);
        Room room = sa.create("Party", "Ada");
        sb.join(room.link().https(), "Bea");
        Awaitility.await().atMost(RoomHarness.WAIT).until(() -> room.members().size() == 2);

        for (int i = 0; i < 60; i++) {
            sb.signal(room.id(), nodeId(a), "burst " + i);
        }

        sb.room(room.id()).orElseThrow().say("still able to talk");
    }

    @Test
    void aSignalForARoomThatIsNotJoinedIsAnError() throws Exception {
        RoomService sa = service(harness.node("Ada"));

        assertThatThrownBy(() -> sa.signal("nosuchroom", "*", "x")).isInstanceOf(RoomException.class)
                .hasMessageContaining("not in that room");
    }
}
