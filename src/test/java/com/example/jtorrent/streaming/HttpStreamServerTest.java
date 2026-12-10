package com.example.jtorrent.streaming;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.jtorrent.support.DiskStreamSource;
import com.example.jtorrent.support.TorrentFixture;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** HTTP Range semantics of the stream server, over loopback, for file 1 (25000 bytes) of a multi-file torrent. */
@Timeout(60)
class HttpStreamServerTest {

    private static final int PIECE = 16384;
    private static final long[] FILES = {40_000, 25_000, 10_000};
    private static final long SIZE = 25_000;

    @TempDir
    Path tempDir;

    private TorrentFixture fixture;
    private DiskStreamSource source;
    private StreamingManager manager;
    private final HttpClient client = HttpClient.newHttpClient();

    @BeforeEach
    void setUp() throws Exception {
        fixture = TorrentFixture.createMultiFile(Files.createDirectories(tempDir.resolve("src")), FILES, PIECE,
                "http://127.0.0.1:9/announce");
        source = new DiskStreamSource(fixture, tempDir.resolve("downloads"));
        source.completeAll();
        manager = new StreamingManager(0);
        manager.start();
        manager.startStreaming("abcdef", source, 1);
    }

    @AfterEach
    void tearDown() throws Exception {
        manager.stop();
        source.close();
    }

    private byte[] file1(long from, long toInclusive) {
        return Arrays.copyOfRange(fixture.content, (int) (40_000 + from), (int) (40_000 + toInclusive + 1));
    }

    private HttpResponse<byte[]> get(String path, String range, String method) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(
                URI.create("http://127.0.0.1:" + manager.getPort() + path));
        if (range != null) {
            request.header("Range", range);
        }
        request.method(method, HttpRequest.BodyPublishers.noBody());
        return client.send(request.build(), HttpResponse.BodyHandlers.ofByteArray());
    }

    private HttpResponse<byte[]> get(String range) throws Exception {
        return get("/stream/abcdef/1", range, "GET");
    }

    @Test
    void withoutARangeTheWholeFileIsReturnedWith200AndAdvertisesRangeSupport() throws Exception {
        HttpResponse<byte[]> response = get(null);

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.headers().firstValue("Accept-Ranges")).hasValue("bytes");
        assertThat(response.headers().firstValue("Content-Length")).hasValue("25000");
        assertThat(response.headers().firstValue("Content-Range")).as("not a partial response").isEmpty();
        assertThat(response.body()).isEqualTo(file1(0, SIZE - 1));
    }

    @Test
    void aClosedRangeGives206WithContentRange() throws Exception {
        HttpResponse<byte[]> response = get("bytes=100-299");

        assertThat(response.statusCode()).isEqualTo(206);
        assertThat(response.headers().firstValue("Content-Range")).hasValue("bytes 100-299/25000");
        assertThat(response.headers().firstValue("Content-Length")).hasValue("200");
        assertThat(response.headers().firstValue("Accept-Ranges")).hasValue("bytes");
        assertThat(response.body()).isEqualTo(file1(100, 299));
    }

    @Test
    void aRangeAcrossAPieceBoundaryIsByteIdentical() throws Exception {
        HttpResponse<byte[]> response = get("bytes=9000-9300");

        assertThat(response.statusCode()).isEqualTo(206);
        assertThat(response.body()).isEqualTo(file1(9_000, 9_300));
    }

    @Test
    void anOpenEndedRangeRunsToTheEndOfTheFile() throws Exception {
        HttpResponse<byte[]> response = get("bytes=24000-");

        assertThat(response.statusCode()).isEqualTo(206);
        assertThat(response.headers().firstValue("Content-Range")).hasValue("bytes 24000-24999/25000");
        assertThat(response.body()).isEqualTo(file1(24_000, SIZE - 1));
    }

    @Test
    void aSuffixRangeIsTheLastBytes() throws Exception {
        HttpResponse<byte[]> response = get("bytes=-500");

        assertThat(response.statusCode()).isEqualTo(206);
        assertThat(response.headers().firstValue("Content-Range")).hasValue("bytes 24500-24999/25000");
        assertThat(response.body()).isEqualTo(file1(24_500, SIZE - 1));
    }

    @Test
    void aSuffixLongerThanTheFileIsTheWholeFile() throws Exception {
        HttpResponse<byte[]> response = get("bytes=-99999");

        assertThat(response.statusCode()).isEqualTo(206);
        assertThat(response.headers().firstValue("Content-Range")).hasValue("bytes 0-24999/25000");
        assertThat(response.body()).isEqualTo(file1(0, SIZE - 1));
    }

    @Test
    void anEndPastTheFileIsClampedNotRejected() throws Exception {
        HttpResponse<byte[]> response = get("bytes=24900-99999");

        assertThat(response.statusCode()).isEqualTo(206);
        assertThat(response.headers().firstValue("Content-Range")).hasValue("bytes 24900-24999/25000");
        assertThat(response.body()).isEqualTo(file1(24_900, SIZE - 1));
    }

    @Test
    void aStartPastTheFileIs416WithTheSizeInContentRange() throws Exception {
        HttpResponse<byte[]> response = get("bytes=30000-");

        assertThat(response.statusCode()).isEqualTo(416);
        assertThat(response.headers().firstValue("Content-Range")).hasValue("bytes */25000");
    }

    @Test
    void aReversedRangeIsIgnoredAndTheWholeFileIsSent() throws Exception {
        HttpResponse<byte[]> response = get("bytes=500-100");

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).hasSize(25_000);
    }

    @Test
    void multipleRangesAndMalformedHeadersAreIgnoredAndTheWholeFileIsSent() throws Exception {
        for (String range : new String[] {"bytes=0-9,20-29", "bytes=abc", "items=0-5", "bytes=", "bytes=--5"}) {
            HttpResponse<byte[]> response = get(range);

            assertThat(response.statusCode()).as(range).isEqualTo(200);
            assertThat(response.body()).as(range).hasSize(25_000);
        }
    }

    @Test
    void headReturnsTheHeadersWithoutABody() throws Exception {
        HttpResponse<byte[]> response = get("/stream/abcdef/1", "bytes=0-99", "HEAD");

        assertThat(response.statusCode()).isEqualTo(206);
        assertThat(response.headers().firstValue("Content-Length")).hasValue("100");
        assertThat(response.headers().firstValue("Content-Range")).hasValue("bytes 0-99/25000");
        assertThat(response.body()).isEmpty();
    }

    @Test
    void unknownStreamsAndBadPathsAre404Or400() throws Exception {
        assertThat(get("/stream/nothere/1", null, "GET").statusCode()).isEqualTo(404);
        assertThat(get("/stream/abcdef/7", null, "GET").statusCode()).isEqualTo(404);
        assertThat(get("/stream/abcdef/x", null, "GET").statusCode()).isEqualTo(400);
        assertThat(get("/stream/abcdef", null, "GET").statusCode()).isEqualTo(400);
        assertThat(get("/stream/abcdef/1", null, "POST").statusCode()).isEqualTo(405);
    }

    @Test
    void theContentTypeFollowsTheFileExtension() {
        assertThat(MimeTypes.forFileName("movie.mp4")).isEqualTo("video/mp4");
        assertThat(MimeTypes.forFileName("Movie.MKV")).isEqualTo("video/x-matroska");
        assertThat(MimeTypes.forFileName("song.mp3")).isEqualTo("audio/mpeg");
        assertThat(MimeTypes.forFileName("clip.webm")).isEqualTo("video/webm");
        assertThat(MimeTypes.forFileName("a.bin")).isEqualTo("application/octet-stream");
        assertThat(MimeTypes.forFileName("noextension")).isEqualTo("application/octet-stream");
        assertThat(MimeTypes.forFileName(null)).isEqualTo("application/octet-stream");
    }
}
