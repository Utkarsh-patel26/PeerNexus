package com.example.jtorrent.relay;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.jtorrent.util.Json;
import java.net.InetAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** Time-limited TURN credentials of the shared-secret kind that coturn checks, made per room by the relay. */
@Timeout(60)
class TurnCredentialsTest {

    private static String hmac(String secret, String text) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA1");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA1"));
        return Base64.getEncoder().encodeToString(mac.doFinal(text.getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void theUsernameCarriesTheExpiryAndTheRoomAndThePasswordIsTheKeyedHashOfIt() throws Exception {
        TurnCredentials.Minted minted = TurnCredentials.mint("s3cret", "ROOMID", 1_000_000L, 3600);

        assertThat(minted.username()).isEqualTo("1003600:ROOMID");
        assertThat(minted.credential()).isEqualTo(hmac("s3cret", "1003600:ROOMID"));
    }

    @Test
    void anotherSecretOrRoomGivesAnotherCredential() {
        String a = TurnCredentials.mint("one", "R", 5, 60).credential();

        assertThat(TurnCredentials.mint("two", "R", 5, 60).credential()).isNotEqualTo(a);
        assertThat(TurnCredentials.mint("one", "Q", 5, 60).credential()).isNotEqualTo(a);
    }

    @Test
    void aRoomIdThatCouldBreakTheUsernameIsRefused() {
        assertThatThrownBy(() -> TurnCredentials.mint("s", "bad:id", 1, 60)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> TurnCredentials.mint("s", "", 1, 60)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> TurnCredentials.mint("s", "x".repeat(200), 1, 60))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private static HttpResponse<String> get(int port, String path) throws Exception {
        return HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test
    @SuppressWarnings("unchecked")
    void aRelayWithATurnServerHandsOutCredentialsForARoom() throws Exception {
        RelayConfig config = RelayConfig.defaults().bindAddress("127.0.0.1").ports(0, 0, 0)
                .turn("shared secret", List.of("turn:turn.example.org:3478", "turns:turn.example.org:5349"), 600);
        try (RelayServer relay = new RelayServer(config)) {
            relay.start();

            HttpResponse<String> response = get(relay.httpPort(), "/turn/GCXSD2BDWWQZ");

            assertThat(response.statusCode()).isEqualTo(200);
            Map<String, Object> body = (Map<String, Object>) Json.parse(response.body());
            List<Map<String, Object>> servers = (List<Map<String, Object>>) body.get("iceServers");
            assertThat(servers).hasSize(1);
            assertThat((List<String>) servers.get(0).get("urls")).containsExactly("turn:turn.example.org:3478",
                    "turns:turn.example.org:5349");
            String username = (String) servers.get(0).get("username");
            assertThat(username).endsWith(":GCXSD2BDWWQZ");
            assertThat(servers.get(0).get("credential")).isEqualTo(hmac("shared secret", username));
            long expiry = Long.parseLong(username.substring(0, username.indexOf(':')));
            assertThat(expiry).isBetween(System.currentTimeMillis() / 1000 + 500, System.currentTimeMillis() / 1000 + 700);
            assertThat(((Number) body.get("ttl")).intValue()).isEqualTo(600);
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void theWebSocketPortAnswersTheSameRequestForPeopleWhoOnlyKnowThatAddress() throws Exception {
        RelayConfig config = RelayConfig.defaults().bindAddress("127.0.0.1").ports(0, 0, 0).webSocket(0, null, null)
                .turn("shared secret", List.of("turn:turn.example.org:3478"), 600);
        try (RelayServer relay = new RelayServer(config)) {
            relay.start();

            HttpResponse<String> response = get(relay.webSocketPort(), "/turn/ROOM1");

            assertThat(response.statusCode()).isEqualTo(200);
            Map<String, Object> body = (Map<String, Object>) Json.parse(response.body());
            assertThat(((List<Map<String, Object>>) body.get("iceServers")).get(0).get("username").toString())
                    .endsWith(":ROOM1");
            assertThat(get(relay.webSocketPort(), "/turn/bad%3Aid").statusCode()).isEqualTo(400);
            assertThat(get(relay.webSocketPort(), "/other").statusCode()).isEqualTo(400);
        }
    }

    @Test
    void aRelayWithoutATurnServerSaysSoAndNeverInventsOne() throws Exception {
        RelayConfig config = RelayConfig.defaults().bindAddress("127.0.0.1").ports(0, 0, 0);
        try (RelayServer relay = new RelayServer(config)) {
            relay.start();

            assertThat(get(relay.httpPort(), "/turn/ROOM").statusCode()).isEqualTo(404);
        }
    }

    @Test
    void aBadRoomIdIsRefused() throws Exception {
        RelayConfig config = RelayConfig.defaults().bindAddress("127.0.0.1").ports(0, 0, 0)
                .turn("s", List.of("turn:t.example.org:3478"), 600);
        try (RelayServer relay = new RelayServer(config)) {
            relay.start();

            assertThat(get(relay.httpPort(), "/turn/").statusCode()).isEqualTo(400);
            assertThat(get(relay.httpPort(), "/turn/a%3Ab").statusCode()).isEqualTo(400);
        }
    }

    @Test
    void theSecretIsNeverShownInTheRelayMetrics() throws Exception {
        RelayConfig config = RelayConfig.defaults().bindAddress("127.0.0.1").ports(0, 0, 0)
                .turn("do-not-leak", List.of("turn:t.example.org:3478"), 600);
        try (RelayServer relay = new RelayServer(config)) {
            relay.start();

            assertThat(get(relay.httpPort(), "/metrics").body()).doesNotContain("do-not-leak");
            assertThat(InetAddress.getLoopbackAddress()).isNotNull();
        }
    }
}
