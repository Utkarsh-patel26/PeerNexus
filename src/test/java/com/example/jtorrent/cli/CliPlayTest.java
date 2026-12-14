package com.example.jtorrent.cli;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.example.jtorrent.core.TorrentSession;
import com.example.jtorrent.parser.FileEntry;
import com.example.jtorrent.parser.TorrentFile;
import com.example.jtorrent.player.PlayerFactory;
import com.example.jtorrent.player.PlayerService;
import com.example.jtorrent.player.PlayerState;
import com.example.jtorrent.support.ScriptedBackend;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** {@code peernexus play}: the command line, the choice of the file, and what it prints while the file plays. */
@Timeout(value = 30, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class CliPlayTest {

    @TempDir
    Path tempDir;

    private final ByteArrayOutputStream outBytes = new ByteArrayOutputStream();
    private final ByteArrayOutputStream errBytes = new ByteArrayOutputStream();
    private final Cli cli = new Cli(new PrintStream(outBytes, true, StandardCharsets.UTF_8),
            new PrintStream(errBytes, true, StandardCharsets.UTF_8), a -> { }, a -> { });
    private final ScriptedBackend backend = new ScriptedBackend();

    private String out() {
        return outBytes.toString(StandardCharsets.UTF_8);
    }

    private String err() {
        return errBytes.toString(StandardCharsets.UTF_8);
    }

    @Test
    void playNeedsExactlyOneThingToPlayAndTakesAFileNumber() {
        assertThat(cli.check(new String[] {"play", "peernexus://s/x"})).isEmpty();
        assertThat(cli.check(new String[] {"play", "peernexus://s/x", "--file", "2"})).isEmpty();
        assertThat(cli.check(new String[] {"play"})).hasValueSatisfying(m -> assertThat(m).contains("play <link"));
        assertThat(cli.check(new String[] {"play", "a", "b"})).isPresent();
        assertThat(cli.check(new String[] {"play", "a", "--file"})).hasValue("--file requires a value");
        assertThat(cli.check(new String[] {"play", "a", "--file", "two"})).isPresent();
        assertThat(cli.check(new String[] {"get", "a", "--file", "2"})).as("--file belongs to play").isPresent();
    }

    @Test
    void fileZeroIsRefusedBecauseTheCountStartsAtOne() {
        assertThat(cli.run(new String[] {"play", "x.mkv", "--file", "0"})).isEqualTo(2);
        assertThat(err()).contains("--file counts from 1");
    }

    private TorrentSession torrentOf(String... files) {
        TorrentFile torrent = mock(TorrentFile.class);
        when(torrent.files()).thenReturn(java.util.stream.IntStream.range(0, files.length)
                .mapToObj(i -> new FileEntry(files[i], 100L * (i + 1))).toList());
        TorrentSession session = mock(TorrentSession.class);
        when(session.getTorrentFile()).thenReturn(torrent);
        return session;
    }

    @Test
    void withoutAFileNumberTheBiggestMediaFileIsPlayedNotTheBiggestFile() {
        // sizes 100, 200, 300, 400: the biggest media file is the video at 300; the 400-byte one is a disk image
        TorrentSession session = torrentOf("a.nfo", "b.mkv", "c.mp4", "d.iso");

        assertThat(cli.playIndex(session, 0)).isEqualTo(2);
    }

    @Test
    void aFileNumberCountsFromOneAndMustExist() {
        TorrentSession session = torrentOf("a.mkv", "b.mkv");

        assertThat(cli.playIndex(session, 2)).isEqualTo(1);
        assertThat(cli.playIndex(session, 3)).isEqualTo(-1);
        assertThat(err()).contains("this download has 2 files");
    }

    @Test
    void aDownloadWithNoMediaListsItsFilesInsteadOfGuessing() {
        TorrentSession session = torrentOf("a.nfo", "b.txt");

        assertThat(cli.playIndex(session, 0)).isEqualTo(-1);
        assertThat(err()).contains("no video or audio file").contains("1  a.nfo").contains("2  b.txt");
    }

    @Test
    void aPrivateSharesFilesAreNumberedFromOne() {
        TorrentSession session = torrentOf("a.mkv", "b.mkv");
        when(session.shareKey()).thenReturn(new byte[32]);

        assertThat(cli.playIndex(session, 0)).isEqualTo(1);
        assertThat(cli.playIndex(session, 2)).isEqualTo(2);
    }

    private PlayerService playing() throws Exception {
        PlayerService player = new PlayerService(() -> null, h -> null,
                (name, window) -> new PlayerFactory.Created(backend, ""));
        Path file = tempDir.resolve("a.mkv");
        Files.write(file, new byte[10]);
        player.playFile(file, 0);
        return player;
    }

    @Test
    void theEndOfTheFileEndsTheCommandSuccessfully() throws Exception {
        PlayerService player = playing();
        backend.state = PlayerState.ENDED;

        assertThat(cli.watchPlayback(player)).isZero();
        assertThat(out()).contains("The end of the file.");
    }

    @Test
    void anErrorOfThePlayerEndsTheCommandWithItsMessage() throws Exception {
        PlayerService player = new PlayerService(() -> null, h -> null, (n, w) -> new PlayerFactory.Created(backend, ""));
        try {
            player.playFile(tempDir.resolve("gone.mkv"), 0);
        } catch (com.example.jtorrent.player.PlayerException expected) {
            // the message is in the state
        }
        backend.state = PlayerState.FAILED;

        assertThat(cli.watchPlayback(player)).isEqualTo(1);
        assertThat(err()).contains("Error: There is no file");
    }

    @Test
    void bufferingIsAnnouncedOnceAndPlayingAgainWhenItEnds() throws Exception {
        PlayerService player = playing();
        backend.state = PlayerState.PLAYING;
        backend.buffering = true;
        CompletableFuture<Integer> watching = CompletableFuture.supplyAsync(() -> {
            try {
                return cli.watchPlayback(player);
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
        });

        await().atMost(Duration.ofSeconds(10)).until(() -> out().contains("Buffering"));
        backend.buffering = false;
        await().atMost(Duration.ofSeconds(10)).until(() -> out().contains("Playing again"));
        backend.state = PlayerState.ENDED;

        assertThat(watching.get()).isZero();
        assertThat(out().split("Buffering", -1)).as("announced once").hasSize(2);
    }
}
