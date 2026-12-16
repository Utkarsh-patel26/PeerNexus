package com.example.jtorrent.room;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.jtorrent.relay.RelayConfig;
import com.example.jtorrent.relay.RelayServer;
import java.net.URI;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** The ICE servers of a call: the TURN credentials the room's relay hands out, and nothing when it has none. */
@Timeout(value = 90, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class RoomServiceIceTest {

    @TempDir
    Path tempDir;

    @Test
    @SuppressWarnings("unchecked")
    void theRoomsRelayGivesCredentialsForThatRoom() throws Exception {
        RelayConfig config = RelayConfig.defaults().bindAddress("127.0.0.1").ports(0, 0, 0).ipRates(0, 0)
                .turn("secret", List.of("turn:turn.example.org:3478"), 600);
        RelayServer relay = new RelayServer(config);
        relay.start();
        try (RoomHarness harness = new RoomHarness(tempDir, relay)) {
            RoomHarness.Node node = harness.node("Ada");
            RoomService service = new RoomService(node.identity, node.transport,
                    () -> List.of(URI.create("http://127.0.0.1:" + relay.httpPort())), RoomHarness.options(), null);
            Room room = service.create("Party", "Ada");

            List<Map<String, Object>> servers = service.iceServers(room.id());

            assertThat(servers).hasSize(1);
            assertThat(servers.get(0).get("username").toString()).endsWith(":" + room.id());
            assertThat((List<String>) servers.get(0).get("urls")).containsExactly("turn:turn.example.org:3478");
        }
    }

    @Test
    void theRoomsRelayGivesATokenForLiveKitInThisNodesName() throws Exception {
        RelayConfig config = RelayConfig.defaults().bindAddress("127.0.0.1").ports(0, 0, 0).webSocket(0, null, null)
                .liveKit("wss://sfu.example.org", "devkey", "devsecret-devsecret-devsecret-123456", 600);
        RelayServer relay = new RelayServer(config);
        relay.start();
        try (RoomHarness harness = new RoomHarness(tempDir, relay)) {
            RoomHarness.Node node = harness.node("Ada");
            RoomService service = new RoomService(node.identity, node.transport,
                    () -> List.of(URI.create("http://127.0.0.1:" + relay.httpPort())), RoomHarness.options(), null);
            Room room = service.create("Party", "Ada");

            Map<String, Object> sfu = service.sfu(room.id());

            assertThat(sfu.get("url")).isEqualTo("wss://sfu.example.org");
            String payload = new String(java.util.Base64.getUrlDecoder().decode(sfu.get("token").toString().split("\\.")[1]),
                    java.nio.charset.StandardCharsets.UTF_8);
            assertThat(payload).contains("\"sub\":\"" + node.identity.nodeIdText() + "\"")
                    .contains("\"room\":\"" + room.id() + "\"");
        }
    }

    @Test
    void aRelayWithoutLiveKitGivesAnEmptyAnswer() throws Exception {
        RoomHarness harness = new RoomHarness(tempDir);
        try {
            RoomHarness.Node node = harness.node("Ada");
            RoomService service = new RoomService(node.identity, node.transport, () -> List.of(harness.relayUri()),
                    RoomHarness.options(), null);
            Room room = service.create("Party", "Ada");

            assertThat(service.sfu(room.id())).isEmpty();
        } finally {
            harness.close();
        }
    }

    @Test
    void aRelayWithoutTurnGivesNoServersAndNothingIsInvented() throws Exception {
        RoomHarness harness = new RoomHarness(tempDir);
        try {
            RoomHarness.Node node = harness.node("Ada");
            RoomService service = new RoomService(node.identity, node.transport, () -> List.of(harness.relayUri()),
                    RoomHarness.options(), null);
            Room room = service.create("Party", "Ada");

            assertThat(service.iceServers(room.id())).isEmpty();
        } finally {
            harness.close();
        }
    }
}
