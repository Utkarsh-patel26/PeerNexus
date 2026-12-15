package com.example.jtorrent.meta;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.example.jtorrent.web.ManagementController;
import com.example.jtorrent.web.ObservabilityController;
import com.example.jtorrent.web.PeerController;
import com.example.jtorrent.web.RestRouter;
import com.example.jtorrent.web.SettingsController;
import com.example.jtorrent.web.StatsController;
import com.example.jtorrent.web.TorrentController;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The README documents every endpoint the server serves, and nothing it does not serve. */
class ReadmeEndpointsTest {

    private static final List<String> OUTSIDE_THE_ROUTER = List.of("GET /health",
            "GET /api/torrents/{hash}/files/{index}/stream");

    private RestRouter router() {
        RestRouter router = new RestRouter(mock(TorrentController.class), mock(PeerController.class),
                mock(StatsController.class), mock(SettingsController.class));
        router.setObservability(mock(ObservabilityController.class));
        router.setManagement(mock(ManagementController.class));
        router.setShares(mock(com.example.jtorrent.web.ShareController.class));
        router.setPlayer(mock(com.example.jtorrent.web.PlayerController.class));
        router.setRooms(mock(com.example.jtorrent.web.RoomController.class));
        return router;
    }

    private List<String> documented() throws Exception {
        List<String> rows = new ArrayList<>();
        for (String line : Files.readAllLines(Path.of("README.md"))) {
            if (line.startsWith("| `")) {
                String[] cells = line.split("[|]");
                if (cells.length > 2 && cells[1].trim().matches("`[A-Z]+`") && cells[2].trim().startsWith("`/")) {
                    rows.add(cells[1].trim().replace("`", "") + " " + cells[2].trim().replace("`", ""));
                }
            }
        }
        return rows;
    }

    @Test
    void everyRouteTheRouterServesIsInTheReadmeTable() throws Exception {
        List<String> expected = new ArrayList<>(router().endpoints());
        expected.addAll(OUTSIDE_THE_ROUTER);

        assertThat(documented()).as("endpoints in the README table").containsAll(expected);
    }

    @Test
    void theReadmeTableListsNoEndpointThatDoesNotExist() throws Exception {
        List<String> served = new ArrayList<>(router().endpoints());
        served.addAll(OUTSIDE_THE_ROUTER);

        assertThat(served).as("endpoints served").containsAll(documented());
    }
}
