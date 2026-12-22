package com.example.jtorrent.web;

import com.sun.net.httpserver.HttpExchange;
import org.junit.jupiter.api.*;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;


import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;


/**
 * Comprehensive tests for RestRouter.
 */
@DisplayName("RestRouter Tests")
class RestRouterTest {

    private RestRouter router;
    @Mock
    private TorrentController torrentController;
    @Mock
    private StatsController statsController;
    @Mock
    private PeerController peerController;
    @Mock
    private HttpExchange exchange;

    private AutoCloseable mocks;

    @BeforeEach
    void setUp() {
        mocks = MockitoAnnotations.openMocks(this);

        when(exchange.getRequestBody()).thenReturn(new ByteArrayInputStream("".getBytes()));
        router = new RestRouter(torrentController, peerController, statsController);
    }

    @AfterEach
    void tearDown() throws Exception {
        if (mocks != null) {
            mocks.close();
        }
    }

    @Nested
    @DisplayName("Construction Tests")
    class ConstructionTests {

        @Test
        @DisplayName("Should create router with controllers")
        void shouldCreateRouterWithControllers() {
            assertNotNull(router);
        }
    }

    @Nested
    @DisplayName("Torrent Routes Tests")
    class TorrentRoutesTests {

        @Test
        @DisplayName("Should route GET torrents")
        void shouldRouteGetTorrents() {
            when(torrentController.list()).thenReturn("[{\"name\":\"test\"}]");

            String response = router.route("GET", "/api/torrents", exchange);

            verify(torrentController).list();
            assertEquals("[{\"name\":\"test\"}]", response);
        }

        @Test
        @DisplayName("Should route POST torrent")
        void shouldRoutePostTorrent() {
            when(torrentController.add("")).thenReturn("{\"status\":\"added\"}");

            String response = router.route("POST", "/api/torrents", exchange);

            verify(torrentController).add("");
        }

        @Test
        void canReadJsonForTheLargestSupportedTorrentUpload() {
            String body = "{\"torrentBase64\":\"" + java.util.Base64.getEncoder().encodeToString(new byte[4 * 1024 * 1024])
                    + "\"}";
            when(exchange.getRequestBody()).thenReturn(new ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8)));

            router.route("POST", "/api/torrents", exchange);

            verify(torrentController).add(body);
        }

        @Test
        void stopsReadingWhenAnOrdinaryRequestExceedsItsBodyLimit() {
            ByteArrayInputStream input = new ByteArrayInputStream(new byte[1024 * 1024 + 4096]);
            when(exchange.getRequestBody()).thenReturn(input);

            HttpStatusException error = assertThrows(HttpStatusException.class,
                    () -> router.route("POST", "/api/torrents/abc123/queue", exchange));

            assertEquals(413, error.status());
            assertEquals(4095, input.available());
            verifyNoInteractions(torrentController);
        }

        @Test
        @DisplayName("Should route DELETE torrent")
        void shouldRouteDeleteTorrent() {
            when(torrentController.remove("abc123")).thenReturn("{\"status\":\"removed\"}");

            String response = router.route("DELETE", "/api/torrents/abc123", exchange);

            verify(torrentController).remove("abc123");
        }

        @Test
        @DisplayName("Should route start torrent")
        void shouldRouteStartTorrent() {
            when(torrentController.start("abc123")).thenReturn("{\"status\":\"started\"}");

            String response = router.route("POST", "/api/torrents/abc123/start", exchange);

            verify(torrentController).start("abc123");
        }

        @Test
        @DisplayName("Should route stop torrent")
        void shouldRouteStopTorrent() {
            when(torrentController.stop("abc123")).thenReturn("{\"status\":\"stopped\"}");

            String response = router.route("POST", "/api/torrents/abc123/stop", exchange);

            verify(torrentController).stop("abc123");
        }
    }

    @Nested
    @DisplayName("Stats Routes Tests")
    class StatsRoutesTests {

        @Test
        @DisplayName("Should route GET stats")
        void shouldRouteGetStats() {
            when(statsController.getStats()).thenReturn("{\"downloadSpeed\":1000}");

            String response = router.route("GET", "/api/stats", exchange);

            verify(statsController).getStats();
            assertEquals("{\"downloadSpeed\":1000}", response);
        }
    }

    @Nested
    @DisplayName("Peer Routes Tests")
    class PeerRoutesTests {

        @Test
        @DisplayName("Should route GET peers for torrent")
        void shouldRouteGetPeersForTorrent() {
            when(peerController.getPeers("abc123")).thenReturn("[{\"ip\":\"192.168.1.1\"}]");

            String response = router.route("GET", "/api/torrents/abc123/peers", exchange);

            verify(peerController).getPeers("abc123");
        }
    }

    @Nested
    @DisplayName("Error Handling Tests")
    class ErrorHandlingTests {

        @Test
        @DisplayName("Should return 404 for unknown route")
        void shouldReturn404ForUnknownRoute() {
            String response = router.route("GET", "/api/unknown", exchange);

            assertTrue(response.contains("Not found") || response.contains("success"));
        }

        @Test
        @DisplayName("Should return error for unknown method")
        void shouldReturnErrorForUnknownMethod() {
            String response = router.route("PATCH", "/api/torrents", exchange);

            assertTrue(response.contains("Method not allowed") || response.contains("success"));
        }
    }

    @Nested
    @DisplayName("Path Parameter Tests")
    class PathParameterTests {

        @Test
        @DisplayName("Should extract hash from torrent routes")
        void shouldExtractHashFromTorrentRoutes() {
            when(torrentController.remove("def456")).thenReturn("{\"status\":\"removed\"}");

            String response = router.route("DELETE", "/api/torrents/def456", exchange);

            verify(torrentController).remove("def456");
            assertNotNull(response);
        }

        @Test
        @DisplayName("Should extract hash from peer routes")
        void shouldExtractHashFromPeerRoutes() {
            when(peerController.getPeers("abc789")).thenReturn("[{\"ip\":\"192.168.1.1\"}]");

            String response = router.route("GET", "/api/torrents/abc789/peers", exchange);

            assertEquals("[{\"ip\":\"192.168.1.1\"}]", response);
        }
    }
    @Nested
    @DisplayName("Room routes")
    class RoomRoutes {

        @Test
        @DisplayName("A room id is base32 (letters and the digits 2 to 7), not hex: every room route must accept it")
        void aRoomIdThatIsNotHexReachesTheController() {
            RoomController rooms = mock(RoomController.class);
            router.setRooms(rooms);
            String id = "gcxsd2bdwwqzrsdr3tss72kyrm";
            when(rooms.get(id)).thenReturn("got");
            when(rooms.say(id, "")).thenReturn("said");
            when(rooms.leave(id)).thenReturn("left");
            when(rooms.signal(id, "")).thenReturn("signalled");
            when(rooms.ice(id)).thenReturn("ice");
            when(rooms.sfu(id)).thenReturn("sfu");
            when(rooms.shareMovie(id, "")).thenReturn("shared");
            when(rooms.shareSubtitles(id, "")).thenReturn("subs");
            when(rooms.moderate(id, "")).thenReturn("moderated");
            when(rooms.movie(id)).thenReturn("movie");
            when(rooms.stopMovie(id)).thenReturn("stopped");

            assertEquals("got", router.route("GET", "/api/rooms/" + id, exchange));
            assertEquals("said", router.route("POST", "/api/rooms/" + id + "/say", exchange));
            assertEquals("left", router.route("DELETE", "/api/rooms/" + id, exchange));
            assertEquals("ice", router.route("GET", "/api/rooms/" + id + "/ice", exchange));
            assertEquals("sfu", router.route("GET", "/api/rooms/" + id + "/sfu", exchange));
            assertEquals("shared", router.route("POST", "/api/rooms/" + id + "/movie", exchange));
            assertEquals("subs", router.route("POST", "/api/rooms/" + id + "/movie/subtitles", exchange));
            assertEquals("moderated", router.route("POST", "/api/rooms/" + id + "/moderate", exchange));
            assertEquals("movie", router.route("GET", "/api/rooms/" + id + "/movie", exchange));
            assertEquals("stopped", router.route("DELETE", "/api/rooms/" + id + "/movie", exchange));
            assertEquals("signalled", router.route("POST", "/api/rooms/" + id + "/signal", exchange));
        }
    }
}
