package com.example.jtorrent.holepunch;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(value = 30, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class PunchCoordinatorTest {

    /** Two ends of a pipe; each end's receive reads what the other sent. */
    private static final class Pipe implements PunchCoordinator.Channel {
        final BlockingQueue<byte[]> in = new ArrayBlockingQueue<>(16);
        Pipe other;
        final AtomicLong clock;
        final long latencyNanos;

        Pipe(AtomicLong clock, long latencyNanos) {
            this.clock = clock;
            this.latencyNanos = latencyNanos;
        }

        @Override
        public void send(byte[] data) {
            other.in.add(data);
        }

        @Override
        public byte[] receive(Duration timeout) throws IOException {
            try {
                byte[] data = in.poll(timeout.toMillis(), TimeUnit.MILLISECONDS);
                if (data != null) {
                    clock.addAndGet(latencyNanos); // a message takes this long to arrive
                }
                return data;
            } catch (InterruptedException e) {
                throw new IOException(e);
            }
        }
    }

    private static List<Candidate> addresses(String ip) throws Exception {
        return List.of(new Candidate(new InetSocketAddress(InetAddress.getByName(ip), 6881),
                Candidate.Kind.REFLEXIVE));
    }

    @Test
    void theInitiatorStartsHalfAMeasuredRoundTripAfterSendingSyncAndTheResponderWhenItArrives() throws Exception {
        AtomicLong clock = new AtomicLong();
        Pipe a = new Pipe(clock, 40_000_000); // 40 ms on the return leg, zero on the outbound leg
        Pipe b = new Pipe(clock, 0);
        a.other = b;
        b.other = a;
        List<long[]> delays = new ArrayList<>();
        PunchCoordinator initiator = new PunchCoordinator(a, clock::get, (millis, task) -> {
            delays.add(new long[] {millis});
            task.run();
        }, () -> {
            try {
                clock.addAndGet(TimeUnit.SECONDS.toNanos(3)); // gathering is outside the timed exchange
                return addresses("203.0.113.1");
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }, new Random(1));
        PunchCoordinator responder = new PunchCoordinator(b, clock::get, (m, t) -> t.run(), () -> {
            try {
                return addresses("203.0.113.2");
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }, new Random(2));
        CompletableFuture<PunchCoordinator.Go> responderGo = new CompletableFuture<>();
        CompletableFuture<PunchCoordinator.Go> initiatorGo = new CompletableFuture<>();
        CompletableFuture<Void> responding = CompletableFuture.runAsync(() -> {
            try {
                responder.respond(Duration.ofSeconds(5), responderGo::complete);
            } catch (IOException e) {
                responderGo.completeExceptionally(e);
            }
        });

        initiator.initiate(Duration.ofSeconds(5), initiatorGo::complete);
        responding.get(5, TimeUnit.SECONDS);

        PunchCoordinator.Go mine = initiatorGo.get(1, TimeUnit.SECONDS);
        PunchCoordinator.Go theirs = responderGo.get(1, TimeUnit.SECONDS);
        assertThat(mine.roundTripMillis()).as("ignore three seconds spent gathering candidates").isEqualTo(40);
        assertThat(delays).hasSize(1);
        assertThat(delays.get(0)[0]).as("half of the measured round trip").isEqualTo(mine.roundTripMillis() / 2)
                .isGreaterThanOrEqualTo(20);
        assertThat(mine.initiator()).isTrue();
        assertThat(theirs.initiator()).isFalse();
        assertThat(mine.nonce()).isEqualTo(theirs.nonce());
        assertThat(mine.remote().get(0).address().getAddress().getHostAddress()).isEqualTo("203.0.113.2");
        assertThat(theirs.remote().get(0).address().getAddress().getHostAddress()).isEqualTo("203.0.113.1");
    }

    @Test
    void anAnswerWithAnotherNonceOrNoAnswerAtAllIsAnError() {
        AtomicLong clock = new AtomicLong();
        Pipe a = new Pipe(clock, 0);
        Pipe b = new Pipe(clock, 0);
        a.other = b;
        b.other = a;
        PunchCoordinator initiator = new PunchCoordinator(a, clock::get, (m, t) -> t.run(), List::of, new Random(1));
        assertThatThrownBy(() -> initiator.initiate(Duration.ofMillis(100), g -> { }))
                .isInstanceOf(IOException.class).hasMessageContaining("did not answer");

        b.in.clear();
        a.in.add(new PunchMessage(PunchMessage.HELLO, new byte[8], List.of()).encode());
        assertThatThrownBy(() -> initiator.initiate(Duration.ofMillis(100), g -> { }))
                .isInstanceOf(IOException.class).hasMessageContaining("does not match");
    }

    @Test
    void aResponderThatNeverGetsSyncGivesUp() {
        AtomicLong clock = new AtomicLong();
        Pipe a = new Pipe(clock, 0);
        Pipe b = new Pipe(clock, 0);
        a.other = b;
        b.other = a;
        b.in.add(new PunchMessage(PunchMessage.HELLO, new byte[8], List.of()).encode());
        PunchCoordinator responder = new PunchCoordinator(b, clock::get, (m, t) -> t.run(), List::of, new Random(1));
        assertThatThrownBy(() -> responder.respond(Duration.ofMillis(100), g -> { }))
                .isInstanceOf(IOException.class).hasMessageContaining("signal to start");
    }
}
