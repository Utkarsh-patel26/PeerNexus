package com.example.jtorrent.player;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.example.jtorrent.core.TorrentSession;
import com.example.jtorrent.parser.FileEntry;
import com.example.jtorrent.parser.TorrentFile;
import com.example.jtorrent.streaming.StreamingManager;
import com.example.jtorrent.streaming.StreamingManager.StreamingSession;
import com.example.jtorrent.support.ScriptedBackend;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

@Timeout(value = 20, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class PlayerServiceTest {

  @TempDir
  Path tempDir;

  private final ScriptedBackend backend = new ScriptedBackend();
  private final List<String> created = new ArrayList<>();

  private PlayerService service(TorrentSession session, StreamingManager streaming) {
    return new PlayerService(() -> streaming, hash -> session, (name, window) -> {
      created.add(name + " " + window);
      return new PlayerFactory.Created(backend, "a note");
    });
  }

  private Path file(String name) throws Exception {
    Path path = tempDir.resolve(name);
    Files.write(path, new byte[100]);
    return path;
  }

  @Test
  void aLocalFileIsLoadedAndPlayedAndItsSubtitlesAreOfferedNotSelected() throws Exception {
    Path movie = file("Movie.mkv");
    file("Movie.en.srt");
    file("notes.txt");
    PlayerService player = service(null, null);

    player.playFile(movie, 0);

    assertThat(backend.calls.get(0)).startsWith("load file:");
    assertThat(backend.calls).anyMatch(c -> c.startsWith("offerSubtitle ") && c.endsWith("Movie.en.srt Movie.en.srt"));
    assertThat(backend.calls).doesNotContain("addSubtitle");
    assertThat(backend.calls).contains("play");
    assertThat(created).containsExactly("Movie.mkv 0");
    Map<String, Object> snapshot = player.snapshot();
    assertThat(snapshot).containsEntry("state", "playing").containsEntry("file", "Movie.mkv")
        .containsEntry("backend", "scripted").containsEntry("note", "a note");
  }

  @Test
  void aFileThatIsNotMediaIsRefusedAndTheErrorIsInTheSnapshot() throws Exception {
    PlayerService player = service(null, null);

    assertThatThrownBy(() -> player.playFile(file("notes.txt"), 0)).isInstanceOf(PlayerException.class)
        .hasMessageContaining("notes.txt is not a video or audio file");

    assertThat(player.snapshot()).containsEntry("state", "idle");
    assertThat(player.snapshot().get("error").toString()).contains("not a video or audio file");
    assertThat(created).isEmpty();
  }

  @Test
  void aMissingFileIsRefused() {
    PlayerService player = service(null, null);

    assertThatThrownBy(() -> player.playFile(tempDir.resolve("gone.mkv"), 0)).isInstanceOf(PlayerException.class)
        .hasMessageContaining("There is no file");
  }

  @Test
  void theControlsReachThePlayerAndNeedSomethingToPlay() throws Exception {
    PlayerService player = service(null, null);
    assertThatThrownBy(player::pause).isInstanceOf(PlayerException.class).hasMessage("Nothing is playing");
    assertThatThrownBy(() -> player.seek(1, false)).isInstanceOf(PlayerException.class);
    player.playFile(file("a.mp3"), 0);

    player.pause();
    player.resume();
    player.setSpeed(1.5);
    player.setVolume(70);
    player.selectAudio(2);
    player.selectSubtitle(-1);

    assertThat(backend.calls).contains("pause", "speed 1.5", "volume 70", "audio 2", "subtitle -1");
    assertThat(backend.calls.stream().filter("play"::equals).count()).as("start plus resume").isEqualTo(2);
  }

  @Test
  void aSeekMovesThePlayerAndPlaysOnlyWhenAsked() throws Exception {
    PlayerService player = service(null, null);
    player.playFile(file("a.mp3"), 0);

    player.seek(5_000, false);
    player.seek(9_000, true);

    assertThat(backend.calls).contains("seek 5000", "seekAndPlay 9000");
  }

  @Test
  void playingAnotherFileClosesTheFirstAndStopMakesTheServiceIdle() throws Exception {
    PlayerService player = service(null, null);
    player.playFile(file("a.mp3"), 0);

    player.playFile(file("b.mp3"), 0);

    assertThat(backend.calls).contains("close");
    player.stop();
    assertThat(player.current()).isNull();
    assertThat(player.snapshot()).containsEntry("state", "idle");
  }

  /** A player whose film does not open until it is closed, as on a download whose first pieces nobody sends. */
  private static final class StuckBackend extends ScriptedBackend {
    private final CountDownLatch loading = new CountDownLatch(1);
    private final CountDownLatch closed = new CountDownLatch(1);

    @Override
    public void load(String url, long startMillis) throws PlayerException {
      loading.countDown();
      try {
        if (!closed.await(15, TimeUnit.SECONDS)) {
          throw new PlayerException("never closed");
        }
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      }
      throw new PlayerException("The player was closed");
    }

    @Override
    public void close() {
      super.close();
      closed.countDown();
    }
  }

  @Test
  void aFilmThatIsStillOpeningCanBeStoppedAndTheStateCanBeReadMeanwhile() throws Exception {
    StuckBackend stuck = new StuckBackend();
    PlayerService player = new PlayerService(() -> null, hash -> null, (n, w) -> new PlayerFactory.Created(stuck, ""));
    Path movie = file("slow.mkv");
    CompletableFuture<Throwable> opening = CompletableFuture.supplyAsync(
        () -> catchThrowable(() -> player.playFile(movie, 0)));
    assertThat(stuck.loading.await(5, TimeUnit.SECONDS)).isTrue();

    Map<String, Object> meanwhile = CompletableFuture.supplyAsync(player::snapshot).get(2, TimeUnit.SECONDS);
    CompletableFuture.runAsync(player::stop).get(2, TimeUnit.SECONDS);

    assertThat(meanwhile).containsEntry("state", "loading").containsEntry("file", "slow.mkv");
    assertThat(opening.get(2, TimeUnit.SECONDS)).isInstanceOf(PlayerException.class);
    assertThat(player.snapshot()).as("stopping is not a failure").containsEntry("state", "idle").containsEntry("error", "");
  }

  @Test
  void anotherFilmTakesOverFromOneThatIsStillOpening() throws Exception {
    StuckBackend stuck = new StuckBackend();
    PlayerService player = new PlayerService(() -> null, hash -> null,
        (name, w) -> new PlayerFactory.Created(name.startsWith("slow") ? stuck : backend, ""));
    Path slow = file("slow.mkv");
    Path quick = file("quick.mkv");
    CompletableFuture<Throwable> opening = CompletableFuture.supplyAsync(
        () -> catchThrowable(() -> player.playFile(slow, 0)));
    assertThat(stuck.loading.await(5, TimeUnit.SECONDS)).isTrue();

    player.playFile(quick, 0);

    assertThat(opening.get(2, TimeUnit.SECONDS)).isInstanceOf(PlayerException.class);
    assertThat(player.snapshot()).containsEntry("file", "quick.mkv").containsEntry("state", "playing")
        .containsEntry("error", "");
    assertThat(backend.calls).doesNotContain("close");
  }

  @Test
  void aDownloadThatIsNotThereOrHasNoMetadataYetIsReportedPlainly() {
    PlayerService missing = new PlayerService(() -> null, hash -> null, (n, w) -> null);
    assertThatThrownBy(() -> missing.play("aa", 0, 0)).isInstanceOf(PlayerException.class)
        .hasMessage("No download with this hash");

    TorrentSession bare = mock(TorrentSession.class);
    assertThatThrownBy(() -> service(bare, null).play("aa", 0, 0)).isInstanceOf(PlayerException.class)
        .hasMessageContaining("metadata");
  }

  private TorrentSession torrent(boolean share, int files) {
    TorrentSession session = mock(TorrentSession.class);
    TorrentFile torrent = mock(TorrentFile.class);
    when(torrent.infoHashHex()).thenReturn("ab".repeat(20));
    List<FileEntry> entries = new ArrayList<>();
    for (int i = 0; i < files; i++) {
      entries.add(new FileEntry("Movie.mkv", 1000));
    }
    when(torrent.files()).thenReturn(entries);
    when(session.getTorrentFile()).thenReturn(torrent);
    when(session.shareKey()).thenReturn(share ? new byte[32] : null);
    return session;
  }

  private StreamingManager streamOf(TorrentSession session, StreamingSession stream) throws Exception {
    StreamingManager streaming = mock(StreamingManager.class);
    when(streaming.getPort()).thenReturn(4321);
    when(streaming.startStreaming(org.mockito.ArgumentMatchers.eq(session), anyInt())).thenReturn(stream);
    return streaming;
  }

  private StreamingSession streamWith(String name, List<String> siblings) throws Exception {
    StreamingSession stream = mock(StreamingSession.class);
    when(stream.getFileName()).thenReturn(name);
    when(stream.getFileSize()).thenReturn(1000L);
    when(stream.readData(org.mockito.ArgumentMatchers.anyLong(), anyInt())).thenReturn(new byte[1000]);
    when(stream.siblingPaths()).thenReturn(siblings);
    when(stream.siblingStreamIndex(anyInt())).thenAnswer(call -> ((Integer) call.getArgument(0)) + 1);
    return stream;
  }

  @Test
  void aDownloadsFileIsPlayedFromTheStreamServerWithItsSubtitlesOnTheirOwnUrls() throws Exception {
    TorrentSession session = torrent(false, 3);
    StreamingSession stream = streamWith("Movie.mkv", List.of("Movie.mkv", "x.bin", "Movie.en.srt"));
    StreamingManager streaming = streamOf(session, stream);
    PlayerService player = service(session, streaming);

    player.play("AB".repeat(20), 0, 0);

    String base = "http://127.0.0.1:4321/stream/" + "ab".repeat(20) + "/";
    assertThat(backend.calls.get(0)).isEqualTo("load " + base + "0 0");
    assertThat(backend.calls).contains("offerSubtitle " + base + "3 Movie.en.srt");
    verify(streaming).startStreaming(session, 3);
    assertThat(player.snapshot()).containsEntry("hash", "ab".repeat(20)).containsEntry("fileIndex", 0);
  }

  @Test
  void aPrivateSharesFilesAreNumberedFromOne() throws Exception {
    TorrentSession session = torrent(true, 2);
    StreamingSession stream = streamWith("Movie.mkv", List.of("Movie.mkv", "Movie.srt"));
    StreamingManager streaming = streamOf(session, stream);
    PlayerService player = service(session, streaming);

    player.play("ab".repeat(20), 1, 0);

    String base = "http://127.0.0.1:4321/stream/" + "ab".repeat(20) + "/";
    assertThat(backend.calls.get(0)).isEqualTo("load " + base + "1 0");
    assertThat(backend.calls).anyMatch(c -> c.startsWith("offerSubtitle ") && c.endsWith("Movie.srt"));
  }

  @Test
  void rejectsSkippedFilesAndArchivesBeforeOpeningAnyStream() throws Exception {
    TorrentSession session = torrent(false, 3);
    when(session.getTorrentFile().files()).thenReturn(List.of(new FileEntry("season.zip", 9999),
        new FileEntry("skip.mp4", 8000), new FileEntry("episode.mkv", 1000)));
    when(session.getFilePriority(1)).thenReturn(com.example.jtorrent.storage.FilePriority.SKIP);
    StreamingManager streaming = mock(StreamingManager.class);
    PlayerService player = service(session, streaming);
    var api = new com.example.jtorrent.web.PlayerController(player);
    for (int index : List.of(0, 1)) {
      String body = "{\"hash\":\"ab\",\"file\":" + index + "}";
      assertThatThrownBy(() -> api.play(body)).isInstanceOf(com.example.jtorrent.web.HttpStatusException.class)
          .hasMessageContaining(index == 0 ? "video or audio" : "skipped");
      assertThatThrownBy(() -> player.play("ab", index, 0)).isInstanceOf(PlayerException.class);
    }
    when(session.isAwaitingFileSelection()).thenReturn(true);
    assertThatThrownBy(() -> player.play("ab", 2, 0)).hasMessageContaining("choosing files");
    org.mockito.Mockito.verifyNoInteractions(streaming);
  }

  @Test
  void aFileNumberOutsideTheDownloadAndANonMediaFileAreRefused() throws Exception {
    TorrentSession session = torrent(false, 1);
    when(session.getTorrentFile().files()).thenReturn(List.of(new FileEntry("readme.txt", 10)));
    StreamingSession stream = streamWith("readme.txt", List.of("readme.txt"));
    PlayerService player = service(session, streamOf(session, stream));

    assertThatThrownBy(() -> player.play("ab".repeat(20), 5, 0)).isInstanceOf(PlayerException.class)
        .hasMessage("No such file in the download");
    assertThatThrownBy(() -> player.play("ab".repeat(20), 0, 0)).isInstanceOf(PlayerException.class)
        .hasMessage("readme.txt is not a video or audio file");
    assertThat(player.snapshot().get("error")).isEqualTo("readme.txt is not a video or audio file");
  }
}
