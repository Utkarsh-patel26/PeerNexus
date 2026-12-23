package com.example.jtorrent.room;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.jtorrent.identity.IdentityStore;
import com.example.jtorrent.identity.NodeIdentity;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** What a room service does with a relay that is not connected yet. */
@Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class RoomServiceTest {

    @TempDir
    Path tempDir;

    /** A transport whose relay connects when the test says so; nothing else is needed to make a room. */
    private static final class SlowRelay implements RoomTransport {
        final AtomicInteger checks = new AtomicInteger();
        final int readyAfterChecks;

        SlowRelay(int readyAfterChecks) {
            this.readyAfterChecks = readyAfterChecks;
        }

        @Override
        public Link dial(byte[] nodeId, byte[] roomTag, Duration timeout) throws IOException {
            throw new IOException("no network in this test");
        }

        @Override
        public void listen(byte[] roomTag, Acceptor acceptor) {
            // nobody dials in this test
        }

        @Override
        public void unlisten(byte[] roomTag) {
            // nothing was registered
        }

        @Override
        public boolean isReady() {
            return checks.incrementAndGet() > readyAfterChecks;
        }

        @Override
        public void close() {
            // nothing to close
        }
    }

    private RoomService service(SlowRelay transport, long waitMillis) throws Exception {
        NodeIdentity me = new IdentityStore(tempDir).loadOrCreate();
        RoomService service = new RoomService(me, transport, () -> List.of(URI.create("https://relay.example.org")),
                RoomOptions.defaults(), null);
        service.waitForRelay(waitMillis);
        return service;
    }

    @Test
    void aRoomMadeWhileTheRelayIsStillConnectingWaitsForItInsteadOfFailing() throws Exception {
        SlowRelay transport = new SlowRelay(5); // not ready for the first five looks
        RoomService service = service(transport, 20_000);

        Room room = service.create("Movie night", "Ada");

        assertThat(room.isHost()).isTrue();
        assertThat(transport.checks.get()).as("it looked more than once").isGreaterThan(5);
        room.leave();
    }

    @Test
    void aRelayThatNeverConnectsGivesAClearErrorAfterTheWait() throws Exception {
        RoomService service = service(new SlowRelay(Integer.MAX_VALUE), 300);

        assertThatThrownBy(() -> service.create("Movie night", "Ada")).isInstanceOf(RoomException.class)
                .hasMessageContaining("not connected to its relay");
    }

    @Test
    void anInvitationOverThisNodesOwnRelayWaitsForThatConnectionInsteadOfMakingASecondOne() throws Exception {
        for (String relay : List.of("https://relay.example.org", "https://other.example.org")) {
            AtomicInteger connections = new AtomicInteger();
            SlowRelay transport = new SlowRelay(5);
            NodeIdentity me = new IdentityStore(tempDir.resolve("me")).loadOrCreate();
            NodeIdentity host = new IdentityStore(tempDir.resolve("host")).loadOrCreate();
            RoomService service = new RoomService(me, transport, () -> List.of(URI.create("https://relay.example.org")),
                    RoomOptions.defaults(), asked -> connections.incrementAndGet());
            Room hosted = Room.create(host, "Ada", "Movie night", List.of(URI.create(relay)), new SlowRelay(0),
                    RoomOptions.defaults());

            // nobody answers in this test: only how the relay was reached counts
            assertThatThrownBy(() -> service.join(hosted.link().peerNexus(), "Ben")).isInstanceOf(RoomException.class);

            assertThat(connections.get()).as(relay).isEqualTo(relay.contains("other") ? 1 : 0);
            hosted.leave();
        }
    }
}
