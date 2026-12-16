package com.example.jtorrent.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.example.jtorrent.core.AppServices;
import com.example.jtorrent.room.Room;
import com.example.jtorrent.room.RoomService;
import com.example.jtorrent.watchparty.MovieService;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Sharing a movie with a room over REST: only the host, only videos in the allowed folders. */
class RoomControllerMovieTest {

    @TempDir
    Path tempDir;

    private RoomController controller;
    private Room hostRoom;
    private Room guestRoom;
    private MovieService movies;

    @BeforeEach
    void setUp() {
        AppServices services = mock(AppServices.class);
        RoomService rooms = mock(RoomService.class);
        hostRoom = mock(Room.class);
        guestRoom = mock(Room.class);
        when(hostRoom.isHost()).thenReturn(true);
        when(guestRoom.isHost()).thenReturn(false);
        when(rooms.room("mine")).thenReturn(Optional.of(hostRoom));
        when(rooms.room("theirs")).thenReturn(Optional.of(guestRoom));
        when(rooms.room("none")).thenReturn(Optional.empty());
        movies = new MovieService(() -> List.of(tempDir), () -> null);
        when(services.rooms()).thenReturn(rooms);
        when(services.movies()).thenReturn(movies);
        controller = new RoomController(services);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> data(String json) {
        return (Map<String, Object>) JsonResponse.parse(json).get("data");
    }

    @Test
    void theHostSharesAVideoAndGetsTheLinksToPlayIt() throws Exception {
        Path file = Files.writeString(tempDir.resolve("Film.mkv"), "x");

        Map<String, Object> reply = data(controller.shareMovie("mine", "{\"path\": " + JsonResponse.toJson(file.toString()) + "}"));

        @SuppressWarnings("unchecked")
        Map<String, Object> movie = (Map<String, Object>) reply.get("movie");
        assertThat(movie.get("name")).isEqualTo("Film.mkv");
        assertThat(movie.get("url").toString()).startsWith("/movie/");
        assertThat(movie.get("mp4").toString()).isEqualTo(movie.get("url") + "/mp4");
        assertThat(movie.get("ffmpeg")).isEqualTo(false);
        assertThat(data(controller.movie("mine")).get("movie")).isEqualTo(movie);
    }

    @Test
    void aGuestCannotShareOrStopAndDoesNotGetTheLinks() throws Exception {
        Path file = Files.writeString(tempDir.resolve("Film.mp4"), "x");
        movies.share("theirs", file.toString());

        assertThatThrownBy(() -> controller.shareMovie("theirs", "{\"path\": " + JsonResponse.toJson(file.toString()) + "}"))
                .isInstanceOf(HttpStatusException.class).hasMessageContaining("host");
        assertThatThrownBy(() -> controller.stopMovie("theirs")).isInstanceOf(HttpStatusException.class);
        assertThat(data(controller.movie("theirs")).get("movie")).isNull();
    }

    @Test
    void aVideoOutsideTheAllowedFoldersIsAnError() throws Exception {
        Path outside = Files.writeString(Files.createTempFile("outside", ".mp4"), "x");
        try {
            assertThatThrownBy(() -> controller.shareMovie("mine", "{\"path\": " + JsonResponse.toJson(outside.toString()) + "}"))
                    .isInstanceOf(HttpStatusException.class).hasMessageContaining("downloads or shared");
        } finally {
            Files.deleteIfExists(outside);
        }
        assertThatThrownBy(() -> controller.shareMovie("mine", "{}")).hasMessageContaining("path");
        assertThatThrownBy(() -> controller.shareMovie("none", "{\"path\": \"x\"}")).isInstanceOf(HttpStatusException.class);
    }

    @Test
    void theHostStopsSharingAndTheLinkEnds() throws Exception {
        Path file = Files.writeString(tempDir.resolve("Film.mp4"), "x");
        movies.share("mine", file.toString());

        assertThat(data(controller.stopMovie("mine")).get("stopped")).isEqualTo(true);

        assertThat(movies.byRoom("mine")).isEmpty();
        assertThat(data(controller.movie("mine")).get("movie")).isNull();
    }

    @Test
    void theHostChoosesSubtitlesAndAGuestOrAMissingMovieIsRefused() throws Exception {
        Path srt = Files.writeString(tempDir.resolve("Film.srt"), "1\n00:00:01,000 --> 00:00:02,000\nHi\n");
        String body = "{\"path\": " + JsonResponse.toJson(srt.toString()) + "}";

        assertThatThrownBy(() -> controller.shareSubtitles("mine", body)).isInstanceOf(HttpStatusException.class)
                .hasMessageContaining("Share a movie first");
        movies.share("mine", Files.writeString(tempDir.resolve("Film.mp4"), "x").toString());
        Map<String, Object> reply = data(controller.shareSubtitles("mine", body));

        assertThat(reply.get("url").toString()).endsWith("/subs.vtt").startsWith("/movie/");
        assertThatThrownBy(() -> controller.shareSubtitles("theirs", body)).hasMessageContaining("host");
        assertThatThrownBy(() -> controller.shareSubtitles("mine", "{}")).hasMessageContaining("path");
    }
}
