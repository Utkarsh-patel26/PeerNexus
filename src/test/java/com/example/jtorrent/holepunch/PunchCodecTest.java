package com.example.jtorrent.holepunch;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

class PunchCodecTest {

    private static Candidate c(String ip, int port, Candidate.Kind kind) throws Exception {
        return new Candidate(new InetSocketAddress(InetAddress.getByName(ip), port), kind);
    }

    @Test
    void candidatesOfBothFamiliesSurviveTheRoundTripInOrder() throws Exception {
        List<Candidate> in = List.of(c("203.0.113.9", 4000, Candidate.Kind.MAPPED), c("2001:db8::7", 6881,
                Candidate.Kind.HOST), c("10.0.0.2", 6881, Candidate.Kind.HOST));
        assertThat(Candidate.decode(ByteBuffer.wrap(Candidate.encode(in)))).isEqualTo(in);
    }

    @Test
    void ipv6IsTriedFirstThenMappedReflexiveAndHostAddresses() throws Exception {
        Candidate host = c("10.0.0.2", 1, Candidate.Kind.HOST);
        Candidate mapped = c("203.0.113.9", 1, Candidate.Kind.MAPPED);
        Candidate reflexive = c("203.0.113.10", 1, Candidate.Kind.REFLEXIVE);
        Candidate v6 = c("2001:db8::7", 1, Candidate.Kind.HOST);
        assertThat(Candidate.inOrderToTry(List.of(host, reflexive, mapped, v6)))
                .containsExactly(v6, mapped, reflexive, host);
    }

    @Test
    void hostileCandidateListsAreRejectedWholeAndNeverCrash() throws Exception {
        byte[] good = Candidate.encode(List.of(c("203.0.113.9", 4000, Candidate.Kind.MAPPED)));
        for (int cut = 0; cut < good.length; cut++) {
            byte[] truncated = java.util.Arrays.copyOf(good, cut);
            assertThatThrownBy(() -> Candidate.decode(ByteBuffer.wrap(truncated)))
                    .isInstanceOf(IllegalArgumentException.class);
        }
        byte[] zeroPort = good.clone();
        zeroPort[zeroPort.length - 1] = 0;
        zeroPort[zeroPort.length - 2] = 0;
        assertThatThrownBy(() -> Candidate.decode(ByteBuffer.wrap(zeroPort)))
                .isInstanceOf(IllegalArgumentException.class);
        byte[] tooMany = {(byte) (Candidate.MAX + 1)};
        assertThatThrownBy(() -> Candidate.decode(ByteBuffer.wrap(tooMany)))
                .isInstanceOf(IllegalArgumentException.class);
        byte[] multicast = Candidate.encode(List.of(c("224.0.0.1", 99, Candidate.Kind.HOST)));
        assertThatThrownBy(() -> Candidate.decode(ByteBuffer.wrap(multicast)))
                .isInstanceOf(IllegalArgumentException.class);
        Random random = new Random(7);
        for (int i = 0; i < 2000; i++) {
            byte[] noise = new byte[random.nextInt(80)];
            random.nextBytes(noise);
            assertThat(PunchMessage.decode(noise)).isNotNull();
            assertThat(HolepunchMessage.decode(noise)).isNotNull();
        }
    }

    @Test
    void punchMessagesRoundTripAndTrailingBytesAreRefused() throws Exception {
        byte[] nonce = {1, 2, 3, 4, 5, 6, 7, 8};
        PunchMessage hello = new PunchMessage(PunchMessage.HELLO, nonce,
                List.of(c("203.0.113.9", 4000, Candidate.Kind.REFLEXIVE)));
        PunchMessage back = PunchMessage.decode(hello.encode()).orElseThrow();
        assertThat(back.type()).isEqualTo(PunchMessage.HELLO);
        assertThat(back.nonce()).isEqualTo(nonce);
        assertThat(back.candidates()).isEqualTo(hello.candidates());
        assertThat(PunchMessage.decode(new PunchMessage(PunchMessage.SYNC, nonce, List.of()).encode()).orElseThrow()
                .type()).isEqualTo(PunchMessage.SYNC);
        byte[] longer = java.util.Arrays.copyOf(hello.encode(), hello.encode().length + 1);
        assertThat(PunchMessage.decode(longer)).isEmpty();
        assertThat(PunchMessage.decode(new byte[] {9, 1, 2, 3, 4, 5, 6, 7, 8})).isEmpty();
    }

    @Test
    void bep55MessagesRoundTripForBothFamilies() throws Exception {
        for (String ip : new String[] {"203.0.113.9", "2001:db8::7"}) {
            HolepunchMessage m = new HolepunchMessage(HolepunchMessage.ERROR,
                    new InetSocketAddress(InetAddress.getByName(ip), 6881), HolepunchMessage.ERR_NO_SUPPORT);
            HolepunchMessage back = HolepunchMessage.decode(m.encode()).orElseThrow();
            assertThat(back).isEqualTo(m);
        }
        HolepunchMessage v4 = new HolepunchMessage(HolepunchMessage.RENDEZVOUS,
                new InetSocketAddress(InetAddress.getByName("203.0.113.9"), 258), 0);
        assertThat(v4.encode()).containsExactly(0, 0, (byte) 203, 0, 113, 9, 1, 2, 0, 0, 0, 0);
        assertThat(HolepunchMessage.decode(new byte[] {0, 7, 1, 2, 3, 4, 0, 1, 0, 0, 0, 0})).isEmpty();
    }
}
