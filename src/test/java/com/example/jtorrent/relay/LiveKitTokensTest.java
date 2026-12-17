package com.example.jtorrent.relay;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.jtorrent.util.Json;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Map;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** Access tokens for the self-hosted LiveKit server (a JWT signed with the key's secret) that the relay makes. */
@Timeout(60)
class LiveKitTokensTest {

    private static String sign(String secret, String signingInput) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return Base64.getUrlEncoder().withoutPadding().encodeToString(mac.doFinal(signingInput.getBytes(StandardCharsets.UTF_8)));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> part(String jwt, int index) {
        return (Map<String, Object>) Json.parse(new String(Base64.getUrlDecoder().decode(jwt.split("\\.")[index]),
                StandardCharsets.UTF_8));
    }

    @Test
    @SuppressWarnings("unchecked")
    void theTokenIsAnHs256JwtWithTheGrantForOneRoomAndOneIdentity() throws Exception {
        String jwt = LiveKitTokens.mint("devkey", "devsecret-devsecret-devsecret-123456", "ROOM1", "NODE1", 1_000, 600);

        String[] pieces = jwt.split("\\.");
        assertThat(pieces).hasSize(3);
        assertThat(part(jwt, 0)).containsEntry("alg", "HS256").containsEntry("typ", "JWT");
        Map<String, Object> claims = part(jwt, 1);
        assertThat(claims).containsEntry("iss", "devkey").containsEntry("sub", "NODE1");
        assertThat(((Number) claims.get("exp")).longValue()).isEqualTo(1_600);
        assertThat(((Number) claims.get("nbf")).longValue()).isLessThanOrEqualTo(1_000);
        Map<String, Object> video = (Map<String, Object>) claims.get("video");
        assertThat(video).containsEntry("room", "ROOM1").containsEntry("roomJoin", true)
                .containsEntry("canPublish", true).containsEntry("canSubscribe", true);
        assertThat(video).doesNotContainKey("roomAdmin").doesNotContainKey("roomCreate");
        assertThat(pieces[2]).isEqualTo(sign("devsecret-devsecret-devsecret-123456", pieces[0] + "." + pieces[1]));
    }

    @Test
    void anotherSecretGivesAnotherSignature() {
        String a = LiveKitTokens.mint("k", "secret-one-secret-one-secret-one-1", "R", "N", 5, 60);
        String b = LiveKitTokens.mint("k", "secret-two-secret-two-secret-two-2", "R", "N", 5, 60);

        assertThat(a.split("\\.")[2]).isNotEqualTo(b.split("\\.")[2]);
    }

    @Test
    void roomsAndIdentitiesThatCouldBreakTheTokenAreRefused() {
        assertThatThrownBy(() -> LiveKitTokens.mint("k", "s".repeat(32), "bad room", "N", 1, 60))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> LiveKitTokens.mint("k", "s".repeat(32), "R", "", 1, 60))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> LiveKitTokens.mint("k", "s".repeat(32), "R", "a\"b", 1, 60))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private static HttpResponse<String> get(int port, String path) throws Exception {
        return HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    @Test
    @SuppressWarnings("unchecked")
    void aRelayWithLiveKitHandsOutAnAddressAndATokenOnBothPorts() throws Exception {
        RelayConfig config = RelayConfig.defaults().bindAddress("127.0.0.1").ports(0, 0, 0).webSocket(0, null, null)
                .liveKit("wss://sfu.example.org", "devkey", "devsecret-devsecret-devsecret-123456", 600);
        try (RelayServer relay = new RelayServer(config)) {
            relay.start();

            for (int port : new int[] {relay.httpPort(), relay.webSocketPort()}) {
                HttpResponse<String> response = get(port, "/livekit/ROOM1/NODE1");
                assertThat(response.statusCode()).isEqualTo(200);
                Map<String, Object> body = (Map<String, Object>) Json.parse(response.body());
                assertThat(body).containsEntry("url", "wss://sfu.example.org");
                String jwt = body.get("token").toString();
                assertThat(part(jwt, 1)).containsEntry("sub", "NODE1");
                assertThat(((Map<String, Object>) part(jwt, 1).get("video"))).containsEntry("room", "ROOM1");
                assertThat(get(port, "/livekit/ROOM1").statusCode()).isEqualTo(400);
                assertThat(get(port, "/livekit/bad%20room/N").statusCode()).isEqualTo(400);
            }
        }
    }

    @Test
    void aRelayWithoutLiveKitSaysSoAndTheSecretIsNeverInTheMetrics() throws Exception {
        try (RelayServer plain = new RelayServer(RelayConfig.defaults().bindAddress("127.0.0.1").ports(0, 0, 0))) {
            plain.start();
            assertThat(get(plain.httpPort(), "/livekit/R/N").statusCode()).isEqualTo(404);
        }
        RelayConfig config = RelayConfig.defaults().bindAddress("127.0.0.1").ports(0, 0, 0)
                .liveKit("wss://sfu.example.org", "devkey", "never-show-this-secret-in-metrics-1234", 600);
        try (RelayServer relay = new RelayServer(config)) {
            relay.start();
            assertThat(get(relay.httpPort(), "/metrics").body()).doesNotContain("never-show-this-secret");
        }
    }
}
