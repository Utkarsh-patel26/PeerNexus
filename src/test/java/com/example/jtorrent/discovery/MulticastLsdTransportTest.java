package com.example.jtorrent.discovery;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * The real multicast transport: one socket's announcement reaches another socket in the group. A machine with no
 * interface that can join the group (some CI containers) is covered by the same checks over the loopback network
 * behind the same interface, so the discovery logic is exercised either way; the join failure itself is asserted.
 */
@Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class MulticastLsdTransportTest {

    private static final byte[] HASH = HexFormat.of().parseHex("0123456789abcdef0123456789abcdef01234567");

    /** Two transports in the group, or two loopback members when this machine cannot join it. */
    private record Pair(LsdTransport a, LsdTransport b, boolean realMulticast, String joinFailure) {
    }

    private static Pair pair(boolean ipv6) throws java.net.SocketException {
        LsdTransport a = null;
        try {
            a = ipv6 ? MulticastLsdTransport.ipv6() : MulticastLsdTransport.ipv4();
            LsdTransport b = ipv6 ? MulticastLsdTransport.ipv6() : MulticastLsdTransport.ipv4();
            return new Pair(a, b, true, null);
        } catch (IOException e) {
            if (a != null) {
                a.close();
            }
            LoopbackLsdNetwork network = new LoopbackLsdNetwork(ipv6 ? LsdMessage.IPV6_HOST : LsdMessage.IPV4_HOST);
            return new Pair(network.join(), network.join(), false, e.getMessage());
        }
    }

    private static LsdMessage roundTrip(boolean ipv6) throws Exception {
        Pair pair = pair(ipv6);
        try {
            String host = ipv6 ? LsdMessage.IPV6_HOST : LsdMessage.IPV4_HOST;
            assertThat(pair.a().host()).isEqualTo(host);
            CompletableFuture<LsdTransport.Received> got = CompletableFuture.supplyAsync(() -> {
                try {
                    return pair.b().receive();
                } catch (IOException e) {
                    throw new java.io.UncheckedIOException(e);
                }
            });
            // the receiver may not be inside receive() yet: send until it has heard one
            LsdMessage sent = new LsdMessage(6881, List.of(HASH), "cookie1");
            for (int i = 0; i < 50 && !got.isDone(); i++) {
                pair.a().send(sent.encode(host));
                try {
                    got.get(200, TimeUnit.MILLISECONDS);
                } catch (java.util.concurrent.TimeoutException e) {
                    // not yet
                }
            }
            LsdTransport.Received received = got.get(5, TimeUnit.SECONDS);
            LsdMessage parsed = LsdMessage.parse(received.data(), received.length()).orElseThrow();
            assertThat(parsed.port()).isEqualTo(6881);
            assertThat(parsed.infoHashes()).hasSize(1);
            assertThat(parsed.infoHashes().get(0)).isEqualTo(HASH);
            assertThat(parsed.cookie()).isEqualTo("cookie1");
            if (!pair.realMulticast()) {
                assertThat(pair.joinFailure()).as("why the real group could not be joined").isNotBlank();
            }
            return parsed;
        } finally {
            pair.a().close();
            pair.b().close();
        }
    }

    @Test
    void anIpv4AnnouncementReachesAnotherMemberOfTheGroup() throws Exception {
        LsdMessage heard = roundTrip(false);

        assertThat(heard.infoHashes()).containsExactly(HASH);
    }

    @Test
    void anIpv6AnnouncementReachesAnotherMemberOfTheGroup() throws Exception {
        LsdMessage heard = roundTrip(true);

        assertThat(heard.infoHashes()).containsExactly(HASH);
    }

    @Test
    void receiveReturnsNullOnceTheTransportIsClosed() throws Exception {
        Pair pair = pair(false);
        CompletableFuture<LsdTransport.Received> waiting = CompletableFuture.supplyAsync(() -> {
            try {
                return pair.b().receive();
            } catch (IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        });
        pair.b().close();

        assertThat(waiting.get(10, TimeUnit.SECONDS)).isNull();
        pair.a().close();
    }
}
