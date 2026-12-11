package com.example.jtorrent.gui.presenter;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.jtorrent.support.TorrentFixture;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The GUI's Stream action: which file to play and where its URL is. */
class StreamActionPresenterTest {

    @TempDir
    Path tempDir;

    private TorrentFixture multi() throws Exception {
        return TorrentFixture.createMultiFile(Files.createDirectories(tempDir.resolve("m")),
                new long[] {1_000, 50_000, 3_000}, 16384, "http://127.0.0.1:9/announce");
    }

    @Test
    void theLargestFileIsChosenWhenNoneIsSelected() throws Exception {
        assertThat(StreamActionPresenter.largestFile(multi().torrent)).isEqualTo(1);
    }

    @Test
    void aSingleFileTorrentStreamsFileZero() throws Exception {
        TorrentFixture single = TorrentFixture.create(Files.createDirectories(tempDir.resolve("s")), 3, 16384,
                "http://127.0.0.1:9/announce");

        assertThat(StreamActionPresenter.largestFile(single.torrent)).isZero();
    }

    @Test
    void theUrlPointsAtTheLoopbackStreamServer() {
        assertThat(StreamActionPresenter.urlFor(8082, "abcd", 3)).isEqualTo("http://127.0.0.1:8082/stream/abcd/3");
    }

    @Test
    void describingAFileGivesItsUrlAndAMessage() throws Exception {
        TorrentFixture fixture = multi();

        StreamActionPresenter.Outcome outcome = StreamActionPresenter.describe(fixture.torrent, 1, 9000);

        assertThat(outcome.ok()).isTrue();
        assertThat(outcome.url()).isEqualTo("http://127.0.0.1:9000/stream/" + fixture.torrent.infoHashHex() + "/1");
        assertThat(outcome.message()).contains(outcome.url());
    }

    @Test
    void anUnknownFileOrMissingMetadataIsRefusedWithAReason() throws Exception {
        TorrentFixture fixture = multi();

        assertThat(StreamActionPresenter.describe(fixture.torrent, 9, 9000).ok()).isFalse();
        assertThat(StreamActionPresenter.describe(null, 0, 9000).message()).contains("metadata");
        assertThat(StreamActionPresenter.describe(fixture.torrent, 0, -1).message()).contains("not running");
    }
}
