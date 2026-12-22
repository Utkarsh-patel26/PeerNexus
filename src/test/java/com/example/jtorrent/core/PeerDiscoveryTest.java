package com.example.jtorrent.core;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** Peers are handed on as each source answers, and a slow or failing source does not hold the others back. */
@Timeout(30)
class PeerDiscoveryTest {

    private static InetSocketAddress peer(int n) {
        return new InetSocketAddress("10.0.0." + n, 6881);
    }

    private static PeerDiscovery.Source source(String name, CountDownLatch gate, List<InetSocketAddress> peers) {
        return new PeerDiscovery.Source() {
            @Override
            public String name() {
                return name;
            }

            @Override
            public Collection<InetSocketAddress> find() throws Exception {
                if (gate != null) {
                    gate.await();
                }
                return peers;
            }
        };
    }

    @Test
    void thePeersOfAFastSourceArriveWhileASlowOneIsStillWaiting() throws Exception {
        CountDownLatch slowMayAnswer = new CountDownLatch(1);
        CountDownLatch fastArrived = new CountDownLatch(1);
        List<InetSocketAddress> arrived = new ArrayList<>();
        // the slow source is listed first: asked one after the other, the fast one would never be reached
        List<PeerDiscovery.Source> sources = List.of(source("slow-tracker", slowMayAnswer, List.of(peer(9))),
                source("fast-tracker", null, List.of(peer(1), peer(2))));

        Thread run = Thread.ofVirtual().start(() -> PeerDiscovery.run(sources, batch -> {
            arrived.addAll(batch);
            fastArrived.countDown();
        }, null, 20_000));

        assertThat(fastArrived.await(10, TimeUnit.SECONDS)).as("the fast source's peers arrive").isTrue();
        synchronized (arrived) {
            assertThat(arrived).containsExactly(peer(1), peer(2));
        }
        slowMayAnswer.countDown();
        run.join();
        assertThat(arrived).containsExactly(peer(1), peer(2), peer(9));
    }

    @Test
    void aSourceThatFindsPeersOverTimeHandsThemOnBeforeItHasFinished() throws Exception {
        CountDownLatch mayFinish = new CountDownLatch(1);
        CountDownLatch earlyArrived = new CountDownLatch(1);
        PeerDiscovery.Source lookup = new PeerDiscovery.Source() {
            @Override
            public String name() {
                return "dht";
            }

            @Override
            public Collection<InetSocketAddress> find() throws Exception {
                return find(early -> {
                });
            }

            @Override
            public Collection<InetSocketAddress> find(java.util.function.Consumer<Collection<InetSocketAddress>> early)
                    throws Exception {
                early.accept(List.of(peer(5)));
                mayFinish.await();
                return List.of(peer(5), peer(6));
            }
        };

        Thread run = Thread.ofVirtual().start(() -> PeerDiscovery.run(List.of(lookup), batch -> {
            if (batch.contains(peer(5))) {
                earlyArrived.countDown();
            }
        }, null, 20_000));

        assertThat(earlyArrived.await(10, TimeUnit.SECONDS)).as("arrives while the source is still working").isTrue();
        mayFinish.countDown();
        run.join();
    }

    @Test
    void aSourceThatFailsIsReportedAndTheOthersStillAnswer() {
        PeerDiscovery.Source failing = new PeerDiscovery.Source() {
            @Override
            public String name() {
                return "broken";
            }

            @Override
            public Collection<InetSocketAddress> find() throws Exception {
                throw new java.io.IOException("unreachable");
            }
        };
        List<String> failures = new ArrayList<>();
        List<String> answers = new ArrayList<>();
        PeerDiscovery.Observer observer = new PeerDiscovery.Observer() {
            @Override
            public void asked(String source) {
            }

            @Override
            public void answered(String source, int peers) {
                synchronized (answers) {
                    answers.add(source + "=" + peers);
                }
            }

            @Override
            public void failed(String source, Exception reason) {
                synchronized (failures) {
                    failures.add(source + ": " + reason.getMessage());
                }
            }
        };

        var found = PeerDiscovery.run(List.of(failing, source("good", null, List.of(peer(3)))), batch -> {
        }, observer, 20_000);

        assertThat(found).containsExactly(peer(3));
        assertThat(failures).containsExactly("broken: unreachable");
        assertThat(answers).containsExactly("good=1");
    }

    @Test
    void aSourceThatNeverAnswersIsLeftBehindWhenTheTimeIsUp() {
        CountDownLatch never = new CountDownLatch(1);
        try {
            var found = PeerDiscovery.run(List.of(source("hung", never, List.of(peer(8))),
                    source("quick", null, List.of(peer(4)))), batch -> {
                    }, null, 300);

            assertThat(found).containsExactly(peer(4));
        } finally {
            never.countDown();
        }
    }

    @Test
    void repeatsAreDeduplicatedAndLateSourcesCannotPublishToTheNextRound() throws Exception {
        CountDownLatch finished = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        var received = new java.util.concurrent.CopyOnWriteArrayList<InetSocketAddress>();
        PeerDiscovery.Source slow = new PeerDiscovery.Source() {
            public String name() {
                return "delayed";
            }

            public Collection<InetSocketAddress> find() {
                try {
                    release.await();
                } catch (InterruptedException stopped) {
                    Thread.currentThread().interrupt();
                } finally {
                    finished.countDown();
                }
                return List.of(peer(9));
            }
        };
        try {
            var found = PeerDiscovery.run(List.of(slow, source("fast", null, List.of(peer(1), peer(1)))),
                    received::addAll, null, 500);
            assertThat(found).containsExactly(peer(1));
            assertThat(finished.await(3, TimeUnit.SECONDS)).isTrue();
            assertThat(received).containsExactly(peer(1));
        } finally {
            release.countDown();
        }
    }

    @Test
    void aLargeResultSetHasABoundedWorkingSet() {
        List<InetSocketAddress> batch = new ArrayList<>();
        for (int i = 1; i <= PeerDiscovery.MAX_RESULTS + 20; i++) {
            batch.add(new InetSocketAddress("127.0.0.1", i));
        }
        var received = new ArrayList<InetSocketAddress>();
        var results = PeerDiscovery.run(List.of(source("local", null, batch)), received::addAll, null, 5000);
        assertThat(results).hasSize(PeerDiscovery.MAX_RESULTS);
        assertThat(received).containsExactlyElementsOf(results);
    }

    @Test
    void noSourcesAndEmptyAnswersGiveNothing() {
        List<Object> calls = new ArrayList<>();

        var found = PeerDiscovery.run(List.of(source("empty", null, List.of())), calls::add, null, 20_000);

        assertThat(found).isEmpty();
        assertThat(calls).as("no call with an empty list").isEmpty();
        assertThat(PeerDiscovery.run(List.of(), calls::add, null, 1000)).isEmpty();
    }
}
