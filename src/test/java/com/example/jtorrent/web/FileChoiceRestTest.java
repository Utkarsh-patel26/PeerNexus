package com.example.jtorrent.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.example.jtorrent.core.AppServices;
import com.example.jtorrent.core.TorrentSession;
import com.example.jtorrent.core.TorrentSessionManager;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** A torrent received from a link can wait for the choice of files; the REST API shows that and takes the choice. */
class FileChoiceRestTest {

    private static final String HASH = "ab".repeat(20);

    private final TorrentSessionManager manager = mock(TorrentSessionManager.class);
    private final TorrentSession session = mock(TorrentSession.class);
    private final AppServices services = mock(AppServices.class);

    FileChoiceRestTest() {
        when(services.sessions()).thenReturn(manager);
        when(manager.getSession(HASH)).thenReturn(session);
        when(manager.getAllSessions()).thenReturn(List.of(session));
        when(manager.hashOf(session)).thenReturn(HASH);
        when(manager.queueOrder()).thenReturn(List.of(HASH));
        when(session.isRunning()).thenReturn(true);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> data(String json, boolean success) {
        Map<String, Object> envelope = JsonResponse.parse(json);
        assertThat(envelope.get("success")).as(json).isEqualTo(success);
        return (Map<String, Object>) envelope.get(success ? "data" : "error");
    }

    @Test
    @SuppressWarnings("unchecked")
    void aTorrentWaitingForTheChoiceOfFilesIsListedAsAwaitingFiles() {
        when(session.isAwaitingFileSelection()).thenReturn(true);
        when(session.getName()).thenReturn("album");

        Map<String, Object> envelope = JsonResponse.parse(new TorrentController(manager).list());

        Map<String, Object> row = (Map<String, Object>) ((List<?>) envelope.get("data")).get(0);
        assertThat(row.get("state")).isEqualTo("AWAITING_FILES");
    }

    @Test
    void confirmingTheChoiceLetsTheSessionCarryOn() {
        when(session.isAwaitingFileSelection()).thenReturn(true);

        Map<String, Object> data = data(new ManagementController(services).confirmFiles(HASH), true);

        assertThat(data.get("status")).isEqualTo("confirmed");
        verify(session).confirmFileSelection();
    }

    @Test
    void insufficientSpaceKeepsTheChooserOpenForRetry() throws Exception {
        when(session.isAwaitingFileSelection()).thenReturn(true);
        org.mockito.Mockito.doThrow(new java.io.IOException("Not enough free space"))
                .doNothing().when(session).checkSelectionCapacity();
        ManagementController api = new ManagementController(services);
        assertThat(api.confirmFiles(HASH)).contains("Not enough free space");
        verify(session, never()).confirmFileSelection();
        assertThat(data(api.confirmFiles(HASH), true)).containsEntry("status", "confirmed");
        verify(session).confirmFileSelection();
    }

    @Test
    void confirmingATorrentThatIsNotWaitingIsAnErrorAndChangesNothing() {
        when(session.isAwaitingFileSelection()).thenReturn(false);

        String json = new ManagementController(services).confirmFiles(HASH);

        assertThat(JsonResponse.parse(json).get("success")).isEqualTo(false);
        assertThat(String.valueOf(JsonResponse.parse(json).get("error"))).contains("not waiting");
        verify(session, never()).confirmFileSelection();
    }

    @Test
    void confirmingAnUnknownTorrentIsAnError() {
        String json = new ManagementController(services).confirmFiles("cd".repeat(20));

        assertThat(String.valueOf(JsonResponse.parse(json).get("error"))).contains("not found");
    }

    @Test
    void theRouteExists() {
        RestRouter router = new RestRouter(mock(TorrentController.class), mock(PeerController.class),
                mock(StatsController.class));
        router.setManagement(mock(ManagementController.class));

        assertThat(router.endpoints()).contains("POST /api/torrents/{hash}/files/confirm");
    }
}
