package com.example.jtorrent.dht;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.InetSocketAddress;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** BEP 5 announce_peer tokens: SHA-1(requester IP + secret), secret rotated every 5 minutes. */
@Timeout(30)
class DhtTokenTest {

    private static final long MINUTE = 60_000;
    private static final byte[] INFO_HASH = "0123456789abcdefghij".getBytes();

    private final AtomicLong now = new AtomicLong(1_000_000);
    private DhtNode node;
    private KrpcTestClient client;

    @BeforeEach
    void setUp() throws Exception {
        node = new DhtNode(DhtSettings.loopback().clock(now::get).random(new Random(7)));
        client = new KrpcTestClient();
    }

    @AfterEach
    void tearDown() {
        client.close();
        node.close();
    }

    private byte[] token() throws Exception {
        Map<String, Object> reply = client.call(node, "get_peers", Map.of("info_hash", INFO_HASH));
        return (byte[]) KrpcTestClient.reply(reply).get("token");
    }

    private Map<String, Object> announce(byte[] token, long port, Long impliedPort) throws Exception {
        Map<String, Object> args = new HashMap<>();
        args.put("info_hash", INFO_HASH);
        args.put("port", port);
        args.put("token", token);
        if (impliedPort != null) {
            args.put("implied_port", impliedPort);
        }
        return client.call(node, "announce_peer", args);
    }

    private List<String> storedPeers() throws Exception {
        return KrpcTestClient.peers(client.call(node, "get_peers", Map.of("info_hash", INFO_HASH)));
    }

    @Test
    void validTokenIsStored() throws Exception {
        byte[] token = token();

        Map<String, Object> reply = announce(token, 6881, null);

        assertThat(KrpcTestClient.type(reply)).isEqualTo("r");
        assertThat(storedPeers()).containsExactly("127.0.0.1:6881");
    }

    @Test
    void tokenIsTwentyBytesOfSha1() throws Exception {
        assertThat(token()).hasSize(20);
    }

    @Test
    void wrongTokenGetsError203AndIsNotStored() throws Exception {
        Map<String, Object> reply = announce("not-the-token".getBytes(), 6881, null);

        assertThat(KrpcTestClient.type(reply)).isEqualTo("e");
        assertThat(KrpcTestClient.errorCode(reply)).isEqualTo(203);
        assertThat(storedPeers()).isEmpty();
    }

    @Test
    void tokenIssuedSixMinutesAgoIsStillAccepted() throws Exception {
        byte[] token = token();
        now.addAndGet(6 * MINUTE);

        Map<String, Object> reply = announce(token, 6881, null);

        assertThat(KrpcTestClient.type(reply)).isEqualTo("r");
        assertThat(storedPeers()).containsExactly("127.0.0.1:6881");
    }

    @Test
    void tokenIssuedElevenMinutesAgoIsRejected() throws Exception {
        byte[] token = token();
        now.addAndGet(11 * MINUTE);

        Map<String, Object> reply = announce(token, 6881, null);

        assertThat(KrpcTestClient.type(reply)).isEqualTo("e");
        assertThat(KrpcTestClient.errorCode(reply)).isEqualTo(203);
        assertThat(storedPeers()).isEmpty();
    }

    @Test
    void impliedPortUsesTheSendersUdpPort() throws Exception {
        byte[] token = token();

        Map<String, Object> reply = announce(token, 1234, 1L);

        assertThat(KrpcTestClient.type(reply)).isEqualTo("r");
        assertThat(storedPeers()).containsExactly("127.0.0.1:" + client.port());
    }

    @Test
    void announcingTwiceStoresThePeerOnce() throws Exception {
        byte[] token = token();
        announce(token, 6881, null);
        announce(token, 6881, null);

        assertThat(storedPeers()).containsExactly("127.0.0.1:6881");
    }

    @Test
    void aNodeAnnouncesWithTheTokenThatNodeGaveItInGetPeers() throws Exception {
        try (DhtNode announcer = new DhtNode(DhtSettings.loopback().requestTimeoutMillis(1_000)
                .random(new Random(11)))) {
            InetSocketAddress target = KrpcTestClient.addressOf(node);
            assertThat(announcer.ping(target)).isTrue();

            announcer.announcePeer(INFO_HASH, 6999);

            assertThat(storedPeers()).containsExactly("127.0.0.1:6999");
        }
    }
}
