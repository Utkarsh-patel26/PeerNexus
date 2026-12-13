package com.example.jtorrent.utp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** The uTP state machine against scripted packets: a manual clock, timers run by hand, every sent packet recorded. */
@Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class UtpStateMachineTest {

    private static final InetSocketAddress REMOTE = new InetSocketAddress("127.0.0.1", 40000);
    private static final InetSocketAddress REMOTE6 = new InetSocketAddress("::1", 40000);

    private record Sent(UtpPacket packet, InetSocketAddress to) {
    }

    private final List<Sent> sent = new CopyOnWriteArrayList<>();
    private final AtomicLong micros = new AtomicLong(5_000_000_000L);
    private final UtpMultiplexer mux = new UtpMultiplexer((data, to) -> sent.add(
            new Sent(UtpPacket.parse(data, data.length).orElseThrow(), to)), micros::get, (ms, task) -> () -> { },
            new Random(7));

    @AfterEach
    void close() {
        mux.close();
    }

    private UtpPacket last() {
        return sent.get(sent.size() - 1).packet();
    }

    private void offer(UtpPacket packet, InetSocketAddress from) {
        byte[] data = packet.encode();
        assertThat(mux.offer(data, data.length, from)).isTrue();
    }

    private static UtpPacket packet(int type, int id, int seq, int ack, byte[] sack, String payload) {
        return new UtpPacket(type, id, 0, 0, 1 << 20, seq, ack, sack,
                payload == null ? null : payload.getBytes(StandardCharsets.US_ASCII));
    }

    private static UtpPacket ackWithDelay(int id, int seq, int ack, long timestampDiff) {
        return new UtpPacket(UtpPacket.ST_STATE, id, 0, timestampDiff, 1 << 20, seq, ack, null, null);
    }

    /** Dial REMOTE and answer the SYN; returns the socket and the SYN. */
    private Object[] connected(InetSocketAddress remote) throws Exception {
        UtpSocket socket = mux.newSocket();
        CompletableFuture<Void> dial = CompletableFuture.runAsync(() -> {
            try {
                socket.connect(remote, 10_000);
            } catch (IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        });
        await().atMost(Duration.ofSeconds(10)).until(() -> !sent.isEmpty());
        UtpPacket syn = sent.get(0).packet();
        offer(packet(UtpPacket.ST_STATE, syn.connectionId(), 500, syn.seqNr(), null, null), remote);
        dial.get(10, TimeUnit.SECONDS);
        return new Object[] {socket, syn};
    }

    private static String read(InputStream in, int n) throws IOException {
        return new String(in.readNBytes(n), StandardCharsets.US_ASCII);
    }

    @Test
    void theInitiatorSendsASynThenDataOnTheNextSequenceNumberAndTheIdAboveItsOwn() throws Exception {
        Object[] c = connected(REMOTE);
        UtpSocket socket = (UtpSocket) c[0];
        UtpPacket syn = (UtpPacket) c[1];

        assertThat(syn.type()).isEqualTo(UtpPacket.ST_SYN);
        assertThat(syn.payload()).isEmpty();
        assertThat(socket.isConnected()).isTrue();
        socket.getOutputStream().write("hello".getBytes(StandardCharsets.US_ASCII));
        socket.getOutputStream().flush();

        UtpPacket data = last();
        assertThat(data.type()).isEqualTo(UtpPacket.ST_DATA);
        assertThat(data.connectionId()).as("send id = receive id + 1").isEqualTo((syn.connectionId() + 1) & 0xffff);
        assertThat(data.seqNr()).isEqualTo((syn.seqNr() + 1) & 0xffff);
        assertThat(data.ackNr()).as("the answer's sequence number minus one").isEqualTo(499);
        assertThat(new String(data.payload(), StandardCharsets.US_ASCII)).isEqualTo("hello");
    }

    @Test
    void theAcceptorAnswersASynAndDeliversDataInOrderWithSelectiveAcksForTheGaps() throws Exception {
        List<UtpSocket> accepted = new CopyOnWriteArrayList<>();
        mux.onAccept(accepted::add);
        offer(packet(UtpPacket.ST_SYN, 100, 7, 0, null, null), REMOTE);

        assertThat(accepted).hasSize(1);
        UtpPacket answer = last();
        assertThat(answer.type()).isEqualTo(UtpPacket.ST_STATE);
        assertThat(answer.connectionId()).as("the SYN's id").isEqualTo(100);
        assertThat(answer.ackNr()).isEqualTo(7);
        int theirFirst = answer.seqNr();
        InputStream in = accepted.get(0).getInputStream();

        offer(packet(UtpPacket.ST_DATA, 101, 8, theirFirst - 1, null, "ab"), REMOTE);
        assertThat(read(in, 2)).isEqualTo("ab");
        assertThat(last().ackNr()).isEqualTo(8);

        offer(packet(UtpPacket.ST_DATA, 101, 10, theirFirst - 1, null, "ef"), REMOTE);
        UtpPacket sack = last();
        assertThat(sack.ackNr()).as("9 is missing").isEqualTo(8);
        assertThat(sack.selectiveAck()).as("bit 0 is 10").isNotNull();
        assertThat(sack.selectiveAck()[0]).isEqualTo((byte) 1);
        assertThat(in.available()).isZero();

        offer(packet(UtpPacket.ST_DATA, 101, 9, theirFirst - 1, null, "cd"), REMOTE);
        assertThat(last().ackNr()).isEqualTo(10);
        assertThat(last().selectiveAck()).isNull();
        assertThat(read(in, 4)).isEqualTo("cdef");

        int before = sent.size();
        offer(packet(UtpPacket.ST_DATA, 101, 9, theirFirst - 1, null, "cd"), REMOTE);
        assertThat(sent.size()).as("a duplicate is acknowledged again").isEqualTo(before + 1);
        assertThat(last().ackNr()).isEqualTo(10);
        assertThat(in.available()).as("and not delivered twice").isZero();

        offer(packet(UtpPacket.ST_FIN, 101, 11, theirFirst - 1, null, null), REMOTE);
        assertThat(in.read()).as("end of stream after the FIN").isEqualTo(-1);
        assertThat(last().ackNr()).isEqualTo(11);
    }

    @Test
    void aSynArrivingAgainIsAnsweredAgainWithoutASecondConnection() {
        List<UtpSocket> accepted = new CopyOnWriteArrayList<>();
        mux.onAccept(accepted::add);
        offer(packet(UtpPacket.ST_SYN, 300, 1, 0, null, null), REMOTE);
        offer(packet(UtpPacket.ST_SYN, 300, 1, 0, null, null), REMOTE);

        assertThat(accepted).hasSize(1);
        assertThat(sent).hasSize(2);
        assertThat(sent.get(1).packet().type()).isEqualTo(UtpPacket.ST_STATE);
        assertThat(sent.get(1).packet().ackNr()).isEqualTo(1);
    }

    @Test
    void closingSendsAFinAfterTheDataAndTheConnectionIsForgottenOnceItIsAcknowledged() throws Exception {
        Object[] c = connected(REMOTE);
        UtpSocket socket = (UtpSocket) c[0];
        UtpPacket syn = (UtpPacket) c[1];
        int id = syn.connectionId();
        socket.getOutputStream().write("bye".getBytes(StandardCharsets.US_ASCII));
        socket.close();

        UtpPacket data = sent.get(sent.size() - 2).packet();
        UtpPacket fin = last();
        assertThat(data.type()).isEqualTo(UtpPacket.ST_DATA);
        assertThat(fin.type()).isEqualTo(UtpPacket.ST_FIN);
        assertThat(fin.seqNr()).isEqualTo((data.seqNr() + 1) & 0xffff);
        assertThat(mux.connectionCount()).isEqualTo(1);

        offer(packet(UtpPacket.ST_STATE, id, 500, fin.seqNr(), null, null), REMOTE);
        assertThat(mux.connectionCount()).isZero();
        assertThatThrownBy(() -> socket.getInputStream()).isInstanceOf(SocketException.class);
    }

    @Test
    void aResetEndsTheConnectionAndStrayPacketsAreAnsweredWithAReset() throws Exception {
        Object[] c = connected(REMOTE);
        UtpSocket socket = (UtpSocket) c[0];
        UtpPacket syn = (UtpPacket) c[1];

        offer(packet(UtpPacket.ST_RESET, (syn.connectionId() + 1) & 0xffff, 1, 0, null, null), REMOTE);
        assertThatThrownBy(() -> socket.getInputStream().read()).isInstanceOf(SocketException.class)
                .hasMessageContaining("reset");

        offer(packet(UtpPacket.ST_DATA, 4242, 1, 0, null, "x"), REMOTE);
        assertThat(last().type()).isEqualTo(UtpPacket.ST_RESET);
        assertThat(last().connectionId()).isEqualTo(4242);

        offer(packet(UtpPacket.ST_SYN, 77, 1, 0, null, null), REMOTE);
        assertThat(last().type()).as("nobody accepts: the SYN is refused").isEqualTo(UtpPacket.ST_RESET);
        assertThat(last().connectionId()).isEqualTo(77);
        assertThat(mux.connectionCount()).isZero();
    }

    @Test
    void aDialThatIsResetIsRefusedAndOneNobodyAnswersTimesOutAfterThreeRetries() throws Exception {
        UtpSocket refused = mux.newSocket();
        CompletableFuture<Void> dial = CompletableFuture.runAsync(() -> {
            try {
                refused.connect(REMOTE, 10_000);
            } catch (IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        });
        await().atMost(Duration.ofSeconds(10)).until(() -> sent.size() == 1);
        offer(packet(UtpPacket.ST_RESET, sent.get(0).packet().connectionId(), 1, 0, null, null), REMOTE);
        assertThat(dial).failsWithin(Duration.ofSeconds(10)).withThrowableThat()
                .withRootCauseInstanceOf(java.net.ConnectException.class);

        sent.clear();
        UtpSocket silent = mux.newSocket();
        CompletableFuture<Void> second = CompletableFuture.runAsync(() -> {
            try {
                silent.connect(REMOTE6, 60_000);
            } catch (IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        });
        await().atMost(Duration.ofSeconds(10)).until(() -> sent.size() == 1);
        long[] waits = {1_000_000, 2_000_000, 4_000_000, 8_000_000};
        for (int i = 0; i < waits.length; i++) {
            micros.addAndGet(waits[i] - 1);
            mux.tick();
            assertThat(sent).as("not before the timeout").hasSize(1 + i);
            micros.incrementAndGet();
            mux.tick();
            if (i < 3) {
                assertThat(sent).as("SYN resent after %d us", waits[i]).hasSize(2 + i);
                assertThat(last().type()).isEqualTo(UtpPacket.ST_SYN);
            }
        }
        assertThat(second).failsWithin(Duration.ofSeconds(10)).withThrowableThat()
                .withRootCauseInstanceOf(SocketTimeoutException.class);
    }

    @Test
    void lostDataIsResentAfterTheTimeoutWhichDoublesAndTheConnectionIsGivenUpInTheEnd() throws Exception {
        Object[] c = connected(REMOTE);
        UtpSocket socket = (UtpSocket) c[0];
        socket.getOutputStream().write(new byte[100]);
        socket.getOutputStream().flush();
        UtpPacket data = last();
        int count = sent.size();

        long rto = UtpConnection.MIN_RTO_MICROS; // the SYN's answer was an RTT sample of 0: the floor
        for (int timeout = 1; timeout <= UtpConnection.MAX_TIMEOUTS; timeout++) {
            micros.addAndGet(rto - 1);
            mux.tick();
            assertThat(sent).as("timeout %d not yet", timeout).hasSize(count);
            micros.incrementAndGet();
            mux.tick();
            assertThat(sent).hasSize(++count);
            assertThat(last().seqNr()).as("the same packet").isEqualTo(data.seqNr());
            assertThat(last().payload()).hasSize(100);
            rto = Math.min(rto * 2, UtpConnection.MAX_RTO_MICROS);
        }
        micros.addAndGet(rto);
        mux.tick();
        assertThatThrownBy(() -> socket.getInputStream().read()).isInstanceOf(SocketTimeoutException.class)
                .hasMessageContaining("stopped answering");
    }

    @Test
    void theRoundTripSetsTheTimeoutWhichNeverDropsBelowHalfASecond() throws Exception {
        Object[] c = connected(REMOTE);
        UtpSocket socket = (UtpSocket) c[0];
        int id = ((UtpPacket) c[1]).connectionId();
        socket.getOutputStream().write(new byte[10]);
        socket.getOutputStream().flush();
        micros.addAndGet(80_000);
        offer(packet(UtpPacket.ST_STATE, id, 500, last().seqNr(), null, null), REMOTE);
        assertThat(socket.roundTripMicros()).isEqualTo(80_000);

        socket.getOutputStream().write(new byte[10]);
        socket.getOutputStream().flush();
        int count = sent.size();
        micros.addAndGet(UtpConnection.MIN_RTO_MICROS - 1);
        mux.tick();
        assertThat(sent).as("80 ms + 4 x 40 ms is under the 500 ms floor").hasSize(count);
        micros.incrementAndGet();
        mux.tick();
        assertThat(sent).hasSize(count + 1);
    }

    @Test
    void threeLaterPacketsSelectivelyAckedResendTheMissingOneAtOnce() throws Exception {
        Object[] c = connected(REMOTE);
        UtpSocket socket = (UtpSocket) c[0];
        int id = ((UtpPacket) c[1]).connectionId();
        int size = 1400 - 20 - 8 - UtpPacket.HEADER_SIZE;
        socket.getOutputStream().write(new byte[size * 8]);
        int first = sent.get(1).packet().seqNr();
        assertThat(sent).as("SYN and the first window of two packets").hasSize(3);

        offer(ackWithDelay(id, 500, (first + 1) & 0xffff, 1000), REMOTE);
        assertThat(sent).as("slow start doubled the window").hasSize(7);
        int missing = (first + 2) & 0xffff;

        byte[] sack = {0b0111, 0, 0, 0}; // missing + 1, + 2, + 3 arrived
        offer(new UtpPacket(UtpPacket.ST_STATE, id, 0, 1000, 1 << 20, 500, (first + 1) & 0xffff, sack, null), REMOTE);
        long resent = sent.stream().filter(s -> s.packet().type() == UtpPacket.ST_DATA
                && s.packet().seqNr() == missing).count();
        assertThat(resent).as("sent, then resent without waiting for the timeout").isEqualTo(2);
    }

    @Test
    void packetsSelectivelyAckedAreNeverSentAgainEvenWhenTheOneBeforeThemTimesOut() throws Exception {
        Object[] c = connected(REMOTE);
        UtpSocket socket = (UtpSocket) c[0];
        int id = ((UtpPacket) c[1]).connectionId();
        int size = 1400 - 20 - 8 - UtpPacket.HEADER_SIZE;
        socket.getOutputStream().write(new byte[size * 2]);
        int first = sent.get(1).packet().seqNr();
        int second = (first + 1) & 0xffff;
        assertThat(sent).as("SYN and the two packets of the first window").hasSize(3);

        // the first is lost, the second arrived: bit 0 of the mask is ack_nr + 2 = second
        byte[] sack = {1, 0, 0, 0};
        offer(new UtpPacket(UtpPacket.ST_STATE, id, 0, 1000, 1 << 20, 500, (first - 1) & 0xffff, sack, null),
                REMOTE);
        micros.addAndGet(UtpConnection.INITIAL_RTO_MICROS);
        mux.tick();
        // the resent first packet arrives: the window opens, and anything still outstanding would go out now
        offer(ackWithDelay(id, 500, first, 1000), REMOTE);

        long resentSecond = sent.stream().filter(s -> s.packet().type() == UtpPacket.ST_DATA
                && s.packet().seqNr() == second).count();
        assertThat(resentSecond).as("the second packet was acknowledged by the mask: sent once").isEqualTo(1);
        long resentFirst = sent.stream().filter(s -> s.packet().type() == UtpPacket.ST_DATA
                && s.packet().seqNr() == first).count();
        assertThat(resentFirst).as("the first one is resent after the timeout").isEqualTo(2);
    }

    @Test
    void anIdleConnectionSendsAKeepAliveEvery29Seconds() throws Exception {
        connected(REMOTE);
        int count = sent.size();
        micros.addAndGet(UtpConnection.KEEPALIVE_MICROS - 1);
        mux.tick();
        assertThat(sent).hasSize(count);
        micros.incrementAndGet();
        mux.tick();
        assertThat(sent).hasSize(count + 1);
        assertThat(last().type()).isEqualTo(UtpPacket.ST_STATE);
    }

    @Test
    void theLedbatWindowGrowsWhileTheDelayIsLowAndShrinksWhenItRisesPastTheTarget() throws Exception {
        Object[] c = connected(REMOTE);
        UtpSocket socket = (UtpSocket) c[0];
        int id = ((UtpPacket) c[1]).connectionId();
        long base = 40_000;
        for (int i = 0; i < 20; i++) {
            socket.getOutputStream().write(new byte[1000]);
            socket.getOutputStream().flush();
            offer(ackWithDelay(id, 500, last().seqNr(), base), REMOTE);
        }
        long grown = socket.congestionWindow();
        assertThat(grown).isGreaterThan(2L * (1400 - 48));

        long previous = grown;
        for (int i = 0; i < 10; i++) {
            socket.getOutputStream().write(new byte[1000]);
            socket.getOutputStream().flush();
            offer(ackWithDelay(id, 500, last().seqNr(), base + 250_000), REMOTE);
            long now = socket.congestionWindow();
            assertThat(now).as("ack %d with 250 ms of queuing delay", i).isLessThan(previous);
            previous = now;
        }
    }

    @Test
    void packetsAreSizedForThePathIpv4AndIpv6() throws Exception {
        Object[] v4 = connected(REMOTE);
        ((UtpSocket) v4[0]).getOutputStream().write(new byte[3000]);
        assertThat(last().payload()).hasSize(1400 - 20 - 8 - 20);
        sent.clear();
        Object[] v6 = connected(REMOTE6);
        ((UtpSocket) v6[0]).getOutputStream().write(new byte[3000]);
        assertThat(last().payload()).hasSize(1280 - 40 - 8 - 20);
    }

    @Test
    void synsBeyondTheConnectionLimitAreRefused() {
        mux.onAccept(s -> { });
        for (int i = 0; i < UtpMultiplexer.MAX_CONNECTIONS; i++) {
            offer(packet(UtpPacket.ST_SYN, i * 2, 1, 0, null, null), REMOTE);
        }
        assertThat(mux.connectionCount()).isEqualTo(UtpMultiplexer.MAX_CONNECTIONS);
        offer(packet(UtpPacket.ST_SYN, 60_001, 1, 0, null, null), REMOTE);
        assertThat(last().type()).isEqualTo(UtpPacket.ST_RESET);
        assertThat(mux.connectionCount()).isEqualTo(UtpMultiplexer.MAX_CONNECTIONS);
    }

    @Test
    void aReadWaitsNoLongerThanTheSocketTimeout() throws Exception {
        Object[] c = connected(REMOTE);
        UtpSocket socket = (UtpSocket) c[0];
        socket.setSoTimeout(200);
        assertThatThrownBy(() -> socket.getInputStream().read()).isInstanceOf(SocketTimeoutException.class);
    }
}
