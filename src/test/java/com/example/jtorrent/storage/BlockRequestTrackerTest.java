package com.example.jtorrent.storage;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.DisplayName;
import java.net.InetSocketAddress;
import static org.junit.jupiter.api.Assertions.*;

@DisplayName("BlockRequestTracker Tests")
class BlockRequestTrackerTest {

    @Test
    void emptyTickDoesNotConsumeTheNextTimeoutScan() {
        var tracker = new BlockRequestTracker(100);
        tracker.setClock(() -> 2000);
        assertTrue(tracker.getStaleRequests().isEmpty());
        var delayed = new BlockRequest(1, 0, 16384, PEER1, 1500);
        assertTrue(tracker.addRequest(delayed));
        assertEquals(java.util.List.of(delayed), tracker.getStaleRequests());
        assertTrue(tracker.cancelRequest(delayed));
        assertTrue(tracker.getStaleRequests().isEmpty());
    }

    private static final InetSocketAddress PEER1 = new InetSocketAddress("127.0.0.1", 6881);
    private static final InetSocketAddress PEER2 = new InetSocketAddress("127.0.0.1", 6882);

    @Test
    void deliveryRetiresEveryDuplicateWithoutReleasingOrRemovingTheNextBlock() {
        var tracker = new BlockRequestTracker();
        tracker.setReleaseListener(piece -> fail("successful delivery released a piece"));
        var first = new BlockRequest(8, 0, 16384, PEER1);
        var second = new BlockRequest(8, 0, 16384, PEER2);
        var retry = new BlockRequest(8, 0, 16384, PEER1);
        var next = new BlockRequest(8, 16384, 16384, PEER1);
        for (var request : java.util.List.of(first, second, retry, next)) {
            assertTrue(tracker.addRequest(request));
        }
        assertEquals(java.util.List.of(PEER1), tracker.fulfillBlock(8, 0, PEER2));
        assertTrue(first.isFulfilled() && second.isFulfilled() && retry.isFulfilled());
        assertFalse(tracker.cancelRequest(retry));
        assertTrue(tracker.fulfillBlock(8, 0, PEER1).isEmpty());
        assertEquals(0, tracker.getRequestCount(PEER2));
        assertEquals(1, tracker.getRequestCount(PEER1));
        assertEquals(1, tracker.getTotalRequestCount());
        assertSame(next, tracker.findRequest(8, 16384, PEER1));
        assertTrue(tracker.fulfillBlock(8, 16384, PEER1).isEmpty());
        assertEquals(0, tracker.getTotalRequestCount());
    }

    @Test
    @DisplayName("Create block request tracker")
    void testCreateTracker() {
        BlockRequestTracker tracker = new BlockRequestTracker();
        assertNotNull(tracker);
    }

    @Test
    @DisplayName("Add block request")
    void testAddRequest() {
        BlockRequestTracker tracker = new BlockRequestTracker();
        BlockRequest request = new BlockRequest(5, 16384, 8192, PEER1);

        assertDoesNotThrow(() -> tracker.addRequest(request));
    }

    @Test
    @DisplayName("Check if block requested")
    void testIsRequested() {
        BlockRequestTracker tracker = new BlockRequestTracker();
        BlockRequest request = new BlockRequest(5, 16384, 8192, PEER1);

        tracker.addRequest(request);
        assertTrue(tracker.isRequested(5, 16384));
    }

    @Test
    @DisplayName("Fulfill block request")
    void testFulfillRequest() {
        BlockRequestTracker tracker = new BlockRequestTracker();
        BlockRequest request = new BlockRequest(5, 16384, 8192, PEER1);

        tracker.addRequest(request);
        tracker.fulfillRequest(5, 16384);
        assertFalse(tracker.isRequested(5, 16384));
    }

    @Test
    @DisplayName("Get all requests")
    void testGetAllRequests() {
        BlockRequestTracker tracker = new BlockRequestTracker();
        BlockRequest request = new BlockRequest(5, 16384, 8192, PEER1);

        tracker.addRequest(request);
        var all = tracker.getAllRequests();
        assertNotNull(all);
        assertEquals(1, all.size());
    }

    @Test
    @DisplayName("Clear all requests")
    void testClear() {
        BlockRequestTracker tracker = new BlockRequestTracker();
        tracker.addRequest(new BlockRequest(5, 16384, 8192, PEER1));
        tracker.addRequest(new BlockRequest(6, 0, 8192, PEER2));

        tracker.clear();
        assertEquals(0, tracker.getTotalRequestCount());
    }

    @Test
    @DisplayName("Get request count")
    void testGetRequestCount() {
        BlockRequestTracker tracker = new BlockRequestTracker();
        tracker.addRequest(new BlockRequest(5, 16384, 8192, PEER1));
        tracker.addRequest(new BlockRequest(6, 0, 8192, PEER1));

        assertEquals(2, tracker.getRequestCount(PEER1));
    }

    @Test
    @DisplayName("Check stale requests")
    void testCheckStaleRequests() {
        BlockRequestTracker tracker = new BlockRequestTracker();
        BlockRequest request = new BlockRequest(5, 16384, 8192, PEER1);
        tracker.addRequest(request);

        var stale = tracker.getStaleRequests();
        assertNotNull(stale);
    }

    @Test
    @DisplayName("Initially empty")
    void testInitiallyEmpty() {
        BlockRequestTracker tracker = new BlockRequestTracker();
        assertEquals(0, tracker.getTotalRequestCount());
        assertTrue(tracker.getAllRequests().isEmpty());
    }

    @Test
    @DisplayName("Stale requests are looked for a few times a second, not on every tick")
    void staleRequestsAreScannedAtMostEveryQuarterSecond() {
        long[] now = {0};
        BlockRequestTracker tracker = new BlockRequestTracker(1000);
        tracker.setClock(() -> now[0]);
        now[0] = 0;
        tracker.addRequest(new BlockRequest(1, 0, 16384, PEER1, 0));
        now[0] = 100;
        tracker.addRequest(new BlockRequest(2, 0, 16384, PEER1, 100));

        now[0] = 1050;
        assertEquals(1, tracker.getStaleRequests().size(), "the first request is a second old");
        now[0] = 1110;
        assertTrue(tracker.getStaleRequests().isEmpty(), "the second is stale now, but the last look was 60 ms ago");
        now[0] = 1300;
        assertEquals(2, tracker.getStaleRequests().size(), "the next look finds both (the first was not cancelled)");
    }

    @Test
    @DisplayName("A clock that goes back does not stop the looking")
    void aClockThatGoesBackStillScans() {
        long[] now = {5000};
        BlockRequestTracker tracker = new BlockRequestTracker(1000);
        tracker.setClock(() -> now[0]);
        tracker.addRequest(new BlockRequest(1, 0, 16384, PEER1, 0));
        assertEquals(1, tracker.getStaleRequests().size());

        now[0] = 100; // the computer's clock was set back
        tracker.addRequest(new BlockRequest(2, 0, 16384, PEER1, 100));
        now[0] = 1500;
        assertEquals(2, tracker.getStaleRequests().size());
    }
}
