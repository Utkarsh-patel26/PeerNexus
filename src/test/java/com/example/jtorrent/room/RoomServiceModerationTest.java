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

/** The host can ask somebody to mute, remove them, and lock the room; nobody else can, and guests cannot fake it. */
@Timeout(value = 90, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class RoomServiceModerationTest {

    @TempDir
    Path tempDir;

    private RoomHarness harness;
    private final List<Map<String, Object>> events = new CopyOnWriteArrayList<>();
    private final Consumer<RoomActivityEvent> listener = event -> events.add(event.getMessage());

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

    private static String id(RoomHarness.Node node) {
        return com.example.jtorrent.util.Base32.encode(node.identity.nodeId());
    }

    private List<Map<String, Object>> of(String event) {
        return events.stream().filter(e -> event.equals(e.get("event"))).toList();
    }

    @Test
    void theHostAsksSomeoneToMuteAndOnlyThatPersonHearsIt() throws Exception {
        RoomHarness.Node a = harness.node("Ada");
        RoomHarness.Node b = harness.node("Bea");
        RoomHarness.Node c = harness.node("Cy");
        RoomService sa = service(a);
        Room room = sa.create("Party", "Ada");
        service(b).join(room.link().https(), "Bea");
        service(c).join(room.link().https(), "Cy");
        Awaitility.await().atMost(RoomHarness.WAIT).until(() -> room.members().size() == 3);

        sa.askToMute(room.id(), id(b));

        Awaitility.await().atMost(RoomHarness.WAIT).until(() -> !of("moderation").isEmpty());
        assertThat(of("moderation")).singleElement().satisfies(e -> {
            assertThat(e.get("action")).isEqualTo("mute");
            assertThat(e.get("receiver")).isEqualTo(id(b));
            assertThat(e.get("from")).isEqualTo(id(a));
        });
    }

    @Test
    void aGuestCannotAskForAMuteAndAFakedMuteFromAGuestIsIgnored() throws Exception {
        RoomHarness.Node a = harness.node("Ada");
        RoomHarness.Node b = harness.node("Bea");
        RoomHarness.Node c = harness.node("Cy");
        RoomService sa = service(a);
        RoomService sb = service(b);
        Room room = sa.create("Party", "Ada");
        sb.join(room.link().https(), "Bea");
        service(c).join(room.link().https(), "Cy");
        Awaitility.await().atMost(RoomHarness.WAIT).until(() -> room.members().size() == 3);

        assertThatThrownBy(() -> sb.askToMute(room.id(), id(c))).isInstanceOf(RoomException.class)
                .hasMessageContaining("host");
        sb.room(room.id()).orElseThrow().sendToAll(RoomService.MODERATION_TYPE,
                "mute".getBytes(java.nio.charset.StandardCharsets.UTF_8)); // a guest writing the message by hand
        room.say("marker");

        Awaitility.await().atMost(RoomHarness.WAIT).until(() -> of("chat").stream()
                .anyMatch(e -> "marker".equals(e.get("text"))));
        assertThat(of("moderation")).isEmpty();
    }

    @Test
    void removingSomeoneEndsTheirRoomAndLockingShowsInTheSnapshot() throws Exception {
        RoomHarness.Node a = harness.node("Ada");
        RoomHarness.Node b = harness.node("Bea");
        RoomService sa = service(a);
        RoomService sb = service(b);
        Room room = sa.create("Party", "Ada");
        sb.join(room.link().https(), "Bea");
        Awaitility.await().atMost(RoomHarness.WAIT).until(() -> room.members().size() == 2);
        assertThat(sa.snapshot(room).get("locked")).isEqualTo(false);

        sa.setLocked(room.id(), true);
        assertThat(sa.snapshot(room).get("locked")).isEqualTo(true);
        sa.remove(room.id(), id(b));

        Awaitility.await().atMost(RoomHarness.WAIT).until(() -> sb.room(room.id()).isEmpty());
        assertThat(of("closed")).anySatisfy(e -> assertThat(e.get("reason").toString()).contains("removed"));
        assertThat(room.members()).extracting(RoomMember::name).containsExactly("Ada");
        assertThatThrownBy(() -> sa.remove(room.id(), "NOTAREALNODEID")).isInstanceOf(RoomException.class);
        assertThatThrownBy(() -> sa.remove("nope", id(b))).hasMessageContaining("not in that room");
    }
}
