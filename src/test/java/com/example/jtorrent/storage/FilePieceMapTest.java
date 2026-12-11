package com.example.jtorrent.storage;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.jtorrent.support.TorrentFixture;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Layout: files a=[0,40000) b=[40000,140000) c=[140000,170000), pieces of 16384, 11 pieces:
 * p0,p1 only a; p2 a+b; p3..p7 only b; p8 b+c; p9,p10 only c.
 */
class FilePieceMapTest {

    @TempDir
    Path tempDir;

    private com.example.jtorrent.parser.TorrentFile torrent(long... lengths) throws Exception {
        return TorrentFixture.createMultiFile(Files.createDirectories(tempDir.resolve("t" + lengths.length)), lengths,
                16384, "http://127.0.0.1:9/announce").torrent;
    }

    private static FilePriority[] all(FilePriority priority, int count) {
        FilePriority[] priorities = new FilePriority[count];
        java.util.Arrays.fill(priorities, priority);
        return priorities;
    }

    @Test
    void aPieceIsSkippedOnlyWhenEveryFileInsideItIsSkipped() throws Exception {
        var torrent = torrent(40_000, 100_000, 30_000);
        FilePriority[] priorities = all(FilePriority.NORMAL, 3);
        priorities[1] = FilePriority.SKIP;

        int[] levels = FilePieceMap.pieceLevels(torrent, priorities);

        assertThat(levels).hasSize(11);
        assertThat(levels).containsExactly(2, 2, 2, 0, 0, 0, 0, 0, 2, 2, 2);
    }

    @Test
    void aSharedPieceTakesTheHighestPriorityOfTheFilesInIt() throws Exception {
        var torrent = torrent(40_000, 100_000, 30_000);

        int[] levels = FilePieceMap.pieceLevels(torrent,
                new FilePriority[] {FilePriority.LOW, FilePriority.HIGH, FilePriority.SKIP});

        assertThat(levels).containsExactly(1, 1, 3, 3, 3, 3, 3, 3, 3, 0, 0);
    }

    @Test
    void skippingEverythingSkipsEveryPiece() throws Exception {
        var torrent = torrent(40_000, 100_000, 30_000);

        assertThat(FilePieceMap.pieceLevels(torrent, all(FilePriority.SKIP, 3))).containsOnly(0);
    }

    @Test
    void anEmptyFileDoesNotKeepAPieceAlive() throws Exception {
        var torrent = torrent(20_000, 0, 20_000);
        FilePriority[] priorities = {FilePriority.SKIP, FilePriority.HIGH, FilePriority.SKIP};

        int[] levels = FilePieceMap.pieceLevels(torrent, priorities);

        assertThat(levels).as("the empty file owns no byte, so nothing is wanted").containsOnly(0);
    }

    @Test
    void aSingleFileTorrentHasOneFile() throws Exception {
        var torrent = TorrentFixture.create(Files.createDirectories(tempDir.resolve("single")), 3, 16384,
                "http://127.0.0.1:9/announce").torrent;

        assertThat(FilePieceMap.pieceLevels(torrent, new FilePriority[] {FilePriority.SKIP})).containsOnly(0);
        assertThat(FilePieceMap.pieceLevels(torrent, new FilePriority[] {FilePriority.HIGH})).containsOnly(3);
    }

    @Test
    void theNumberOfPrioritiesMustMatchTheNumberOfFiles() throws Exception {
        var torrent = torrent(40_000, 100_000, 30_000);

        org.assertj.core.api.Assertions.assertThatThrownBy(
                () -> FilePieceMap.pieceLevels(torrent, all(FilePriority.NORMAL, 2)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("The torrent has 3 files but 2 priorities were given");
    }
}
