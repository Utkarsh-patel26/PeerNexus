package com.example.jtorrent.player.mpv;

import com.example.jtorrent.logging.Logger;
import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Optional;
import java.util.function.Predicate;

/**
 * Closes players whose engine was killed. mpv runs as a process of its own and would stay on the screen with a film that
 * nobody sends any more. Each engine writes down the mpv it starts; the next one looks which of them lost their engine.
 * A process is only ended when its number, its start time and its program all fit, because numbers are used again.
 */
public final class MpvOrphans {

  /** System property with the folder of the notes. */
  public static final String DIRECTORY = "peernexus.players.dir";
  private static final Logger LOGGER = Logger.getLogger(MpvOrphans.class);

  private MpvOrphans() {
  }

  private static Path directory() {
    String chosen = System.getProperty(DIRECTORY);
    return chosen != null ? Path.of(chosen) : Path.of(System.getProperty("user.home"), ".peernexus", "players");
  }

  /** Remember a player of this engine until it ends. */
  static void remember(ProcessHandle player) {
    Path note = directory().resolve(player.pid() + ".player");
    try {
      Files.createDirectories(note.getParent());
      Files.writeString(note, describe(player) + "\n" + describe(ProcessHandle.current()));
    } catch (IOException | RuntimeException e) {
      LOGGER.warn("A player could not be written down; it stays open if PeerNexus crashes: %s", e.getMessage());
      return;
    }
    player.onExit().thenRun(() -> forget(note));
  }

  private static void forget(Path note) {
    try {
      Files.deleteIfExists(note);
    } catch (IOException e) {
      LOGGER.debug("A note about a player stays until the next start: %s", e.getMessage());
    }
  }

  /**
   * Close the players whose engine is gone.
   *
   * @return how many were closed
   */
  public static int close() {
    return close(MpvOrphans::isMpv);
  }

  static int close(Predicate<ProcessHandle> isPlayer) {
    Path folder = directory();
    if (!Files.isDirectory(folder)) {
      return 0;
    }
    int closed = 0;
    try (DirectoryStream<Path> notes = Files.newDirectoryStream(folder, "*.player")) {
      for (Path note : notes) {
        String[] lines = Files.readString(note).split("\n");
        if (lines.length == 2 && running(lines[1]).isPresent()) {
          continue; // its engine lives and looks after it
        }
        Optional<ProcessHandle> player = lines.length == 2 ? running(lines[0]).filter(isPlayer) : Optional.empty();
        if (player.isPresent() && player.get().destroyForcibly()) {
          closed++;
        }
        forget(note);
      }
    } catch (IOException | RuntimeException e) {
      LOGGER.warn("Players left by a crash could not be looked for: %s", e.getMessage());
    }
    if (closed > 0) {
      LOGGER.info("Closed %d player(s) left open by an engine that ended unexpectedly", closed);
    }
    return closed;
  }

  static String describe(ProcessHandle process) {
    return process.pid() + " " + process.info().startInstant().map(start -> start.toEpochMilli()).orElse(-1L);
  }

  /** The process of a note, if it is still that process and its start time can be told. */
  private static Optional<ProcessHandle> running(String described) {
    String text = described.strip();
    if (text.endsWith(" -1")) {
      return Optional.empty();
    }
    return ProcessHandle.of(Long.parseLong(text.substring(0, text.indexOf(' '))))
        .filter(process -> process.isAlive() && describe(process).equals(text));
  }

  private static boolean isMpv(ProcessHandle process) {
    return process.info().command().map(command -> Path.of(command).getFileName().toString().toLowerCase(Locale.ROOT))
        .filter(name -> name.startsWith("mpv")).isPresent();
  }
}
