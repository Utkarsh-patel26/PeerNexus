package com.example.jtorrent.web;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.jtorrent.watchparty.MovieService;
import com.sun.net.httpserver.HttpServer;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** The links that play a shared movie: the file with Range requests, or what FFmpeg makes of it. No password: the link is the key. */
@Timeout(60)
class MovieHandlerTest {

    private static final String BODY = "0123456789abcdefghijklmnopqrstuvwxyz";

    @TempDir
    Path tempDir;

    private HttpServer server;
    private MovieService movies;
    private MovieService.Shared shared;
    private final HttpClient http = HttpClient.newHttpClient();

    private static List<String> fake() {
        return List.of(Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-cp",
                System.getProperty("java.class.path"), "com.example.jtorrent.watchparty.FakeFfmpeg");
    }

    @BeforeEach
    void start() throws Exception {
        movies = new MovieService(() -> List.of(tempDir), () -> fake());
        Path file = Files.writeString(tempDir.resolve("Film.mp4"), BODY);
        shared = movies.share("room", file.toString());
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/movie/", new MovieHandler(movies));
        server.setExecutor(java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor());
        server.start();
    }

    @AfterEach
    void stop() {
        server.stop(0);
        movies.close();
    }

    private HttpResponse<String> get(String path, String... headers) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.getAddress().getPort() + path));
        for (int i = 0; i < headers.length; i += 2) {
            request.header(headers[i], headers[i + 1]);
        }
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    @Test
    void theWholeFileIsServedWithItsTypeAndTheAbilityToSeek() throws Exception {
        HttpResponse<String> response = get("/movie/" + shared.token());

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).isEqualTo(BODY);
        assertThat(response.headers().firstValue("Content-Type")).contains("video/mp4");
        assertThat(response.headers().firstValue("Accept-Ranges")).contains("bytes");
        assertThat(response.headers().firstValue("Cache-Control")).contains("no-store");
    }

    @Test
    void aRangeGetsJustThoseBytes() throws Exception {
        HttpResponse<String> response = get("/movie/" + shared.token(), "Range", "bytes=10-15");

        assertThat(response.statusCode()).isEqualTo(206);
        assertThat(response.body()).isEqualTo("abcdef");
        assertThat(response.headers().firstValue("Content-Range")).contains("bytes 10-15/" + BODY.length());
    }

    @Test
    void openEndedAndSuffixRangesWork() throws Exception {
        assertThat(get("/movie/" + shared.token(), "Range", "bytes=30-").body()).isEqualTo("uvwxyz");
        assertThat(get("/movie/" + shared.token(), "Range", "bytes=-4").body()).isEqualTo("wxyz");
        assertThat(get("/movie/" + shared.token(), "Range", "bytes=0-0").body()).isEqualTo("0");
    }

    @Test
    void aRangeBeyondTheEndIsRefusedAndNonsenseIsIgnored() throws Exception {
        HttpResponse<String> beyond = get("/movie/" + shared.token(), "Range", "bytes=99-120");
        assertThat(beyond.statusCode()).isEqualTo(416);
        assertThat(beyond.headers().firstValue("Content-Range")).contains("bytes */" + BODY.length());
        assertThat(get("/movie/" + shared.token(), "Range", "bytes=abc").statusCode()).isEqualTo(416);
    }

    @Test
    void headSaysTheSizeWithoutTheBody() throws Exception {
        HttpResponse<String> response = http.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:"
                + server.getAddress().getPort() + "/movie/" + shared.token()))
                .method("HEAD", HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.ofString());

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.headers().firstValue("Content-Length")).contains(String.valueOf(BODY.length()));
        assertThat(response.body()).isEmpty();
    }

    @Test
    void anUnknownEndedOrMadeUpLinkIsNotFound() throws Exception {
        assertThat(get("/movie/nope").statusCode()).isEqualTo(404);
        assertThat(get("/movie/").statusCode()).isEqualTo(404);
        assertThat(get("/movie/" + shared.token() + "/../x").statusCode()).isEqualTo(404);
        movies.stop("room");
        assertThat(get("/movie/" + shared.token()).statusCode()).isEqualTo(404);
    }

    @Test
    void onlyGetAndHeadAreAnswered() throws Exception {
        HttpResponse<String> response = http.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:"
                + server.getAddress().getPort() + "/movie/" + shared.token()))
                .POST(HttpRequest.BodyPublishers.ofString("x")).build(), HttpResponse.BodyHandlers.ofString());

        assertThat(response.statusCode()).isEqualTo(405);
    }

    @Test
    void theMp4RouteStreamsWhatFfmpegMakesFromTheRequestedPlace() throws Exception {
        HttpResponse<String> response = get("/movie/" + shared.token() + "/mp4?start=12.5");

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.headers().firstValue("Content-Type")).contains("video/mp4");
        assertThat(response.body()).startsWith("FAKEMP4 ").contains("-ss 12.5").contains("-i ");
    }

    @Test
    void aStartThatIsNotANumberIsRefused() throws Exception {
        assertThat(get("/movie/" + shared.token() + "/mp4?start=abc").statusCode()).isEqualTo(400);
        assertThat(get("/movie/" + shared.token() + "/mp4?start=-5").statusCode()).isEqualTo(400);
    }

    @Test
    void withoutFfmpegTheMp4RouteSaysSoPlainly() throws Exception {
        MovieService none = new MovieService(() -> List.of(tempDir), () -> null);
        MovieService.Shared s = none.share("room", tempDir.resolve("Film.mp4").toString());
        HttpServer other = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        other.createContext("/movie/", new MovieHandler(none));
        other.start();
        try {
            HttpResponse<String> response = http.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:"
                    + other.getAddress().getPort() + "/movie/" + s.token() + "/mp4")).build(),
                    HttpResponse.BodyHandlers.ofString());

            assertThat(response.statusCode()).isEqualTo(501);
            assertThat(response.body()).contains("FFmpeg is not installed");
        } finally {
            other.stop(0);
        }
    }

    @Test
    void theChosenSubtitlesAreServedAsWebVttAndWithoutThemItIsNotFound() throws Exception {
        assertThat(get("/movie/" + shared.token() + "/subs.vtt").statusCode()).isEqualTo(404);
        Path srt = Files.writeString(tempDir.resolve("Film.srt"), "1\n00:00:01,000 --> 00:00:02,000\nHi\n");
        movies.shareSubtitles("room", srt.toString());

        HttpResponse<String> response = get("/movie/" + shared.token() + "/subs.vtt");

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.headers().firstValue("Content-Type").orElse("")).startsWith("text/vtt");
        assertThat(response.body()).startsWith("WEBVTT").contains("00:00:01.000 --> 00:00:02.000");
        assertThat(get("/movie/nope/subs.vtt").statusCode()).isEqualTo(404);
    }
}
