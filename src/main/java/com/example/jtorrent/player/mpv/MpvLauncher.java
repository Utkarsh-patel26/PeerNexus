package com.example.jtorrent.player.mpv;

import com.example.jtorrent.player.PlayerException;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.function.Predicate;

/** Finds mpv and starts it as a separate program that PeerNexus then drives over its IPC. */
public final class MpvLauncher {

  /** The environment variable that names the mpv program to use. */
  public static final String ENVIRONMENT_VARIABLE = "PEERNEXUS_MPV";

  private MpvLauncher() {
  }

  /**
   * How mpv is started.
   *
   * @param executable the mpv program
   * @param windowId the native window to draw in ({@code --wid}), or 0 for a window of mpv's own
   * @param title the window title when mpv has its own window
   * @param withControls whether mpv draws its own on-screen controls (on when mpv has its own window)
   * @param extraArguments more mpv options, for example {@code --vo=null} to run without a screen
   */
  public record Options(Path executable, long windowId, String title, boolean withControls,
      List<String> extraArguments) {

    /**
     * Options without extra arguments.
     *
     * @param executable the mpv program
     * @param windowId the native window to draw in, or 0
     * @param title the window title
     * @param withControls whether mpv draws its own controls
     */
    public Options(Path executable, long windowId, String title, boolean withControls) {
      this(executable, windowId, title, withControls, List.of());
    }
  }

  /**
   * Find the mpv program: the one named in the settings, the one in {@code PEERNEXUS_MPV}, a copy installed with
   * PeerNexus, then the ones the system knows.
   *
   * @param configured the path from the settings, or an empty text
   * @param environment the environment variables
   * @param osName the operating system name
   * @param launcherPath the path of PeerNexus's launcher ({@code jpackage.app-path}), or null when run from a jar
   * @param pathVariable the {@code PATH} value
   * @param usable tells whether a path is a program that can be run
   * @return the program, if there is one
   */
  public static Optional<Path> find(String configured, Map<String, String> environment, String osName,
      Path launcherPath, String pathVariable, Predicate<Path> usable) {
    String lower = osName.toLowerCase(Locale.ROOT);
    boolean windows = lower.contains("win");
    boolean mac = lower.contains("mac");
    String program = windows ? "mpv.exe" : "mpv";
    List<Path> candidates = new ArrayList<>();
    if (configured != null && !configured.isBlank()) {
      candidates.add(Path.of(configured.strip()));
    }
    String fromEnvironment = environment.get(ENVIRONMENT_VARIABLE);
    if (fromEnvironment != null && !fromEnvironment.isBlank()) {
      candidates.add(Path.of(fromEnvironment.strip()));
    }
    if (launcherPath != null && launcherPath.getParent() != null) {
      Path beside = launcherPath.getParent();
      candidates.add(beside.resolve("mpv").resolve(program));
      if (beside.getParent() != null) {
        candidates.add(beside.getParent().resolve("mpv").resolve(program));
        candidates.add(beside.getParent().resolve("Resources").resolve("mpv").resolve(program));
        candidates.add(beside.getParent().resolve("app").resolve("mpv").resolve(program));
        if (mac) {
          // the macOS installer ships mpv as its own application bundle inside the PeerNexus one
          candidates.add(beside.getParent().resolve("mpv").resolve("mpv.app").resolve("Contents").resolve("MacOS")
              .resolve("mpv"));
        }
      }
    }
    if (pathVariable != null) {
      for (String directory : pathVariable.split(windows ? ";" : ":")) {
        if (!directory.isBlank()) {
          candidates.add(Path.of(directory.strip()).resolve(program));
        }
      }
    }
    if (mac) {
      candidates.add(Path.of("/opt/homebrew/bin/mpv"));
      candidates.add(Path.of("/usr/local/bin/mpv"));
      candidates.add(Path.of("/Applications/mpv.app/Contents/MacOS/mpv"));
    }
    return candidates.stream().filter(usable).findFirst();
  }

  /**
   * Find mpv on this computer.
   *
   * @param configured the path from the settings, or an empty text
   * @return the program, if there is one
   */
  public static Optional<Path> find(String configured) {
    String launcher = System.getProperty("jpackage.app-path");
    return find(configured, System.getenv(), System.getProperty("os.name"),
        launcher == null ? null : Path.of(launcher), System.getenv("PATH"), Files::isExecutable);
  }

  /**
   * The command line that starts mpv for PeerNexus.
   *
   * @param options how to start it
   * @param ipcAddress the pipe name or socket path mpv listens on
   * @return the program and its arguments
   */
  static List<String> command(Options options, String ipcAddress) {
    List<String> command = new ArrayList<>();
    command.add(options.executable().toString());
    command.add("--idle=yes");
    command.add("--pause=yes");
    command.add("--keep-open=yes");
    command.add("--no-terminal");
    command.add("--input-ipc-server=" + ipcAddress);
    command.add("--title=" + options.title());
    if (options.windowId() == 0 && options.withControls()
        && System.getProperty("os.name").startsWith("Windows")) {
      command.add("--force-window=immediate");
      command.add("--focus-on=all");
      command.add("--ontop=yes");
    }
    if (options.windowId() != 0) {
      command.add("--wid=" + options.windowId());
    }
    if (!options.withControls()) {
      command.add("--osc=no");
    }
    command.addAll(options.extraArguments());
    return command;
  }

  /**
   * Start mpv and connect to it.
   *
   * @param options how to start it
   * @param timeouts the waits of the backend
   * @return the backend, connected and idle
   * @throws PlayerException if mpv cannot be started or reached
   */
  public static MpvBackend launch(Options options, MpvBackend.Timeouts timeouts) throws PlayerException {
    boolean windows = System.getProperty("os.name").toLowerCase(Locale.ROOT).contains("win");
    String id = UUID.randomUUID().toString().substring(0, 8);
    String address = windows ? "\\\\.\\pipe\\peernexus-mpv-" + id : "/tmp/peernexus-mpv-" + id + ".sock";
    ProcessBuilder builder = new ProcessBuilder(command(options, address));
    builder.redirectErrorStream(true);
    Process started;
    try {
      started = builder.start();
    } catch (IOException e) {
      throw new PlayerException("mpv could not be started (" + options.executable() + "): " + e.getMessage(), e);
    }
    MpvOrphans.remember(started.toHandle());
    ConcurrentLinkedDeque<String> lastLines = new ConcurrentLinkedDeque<>();
    Thread drain = new Thread(() -> {
      try (BufferedReader reader = new BufferedReader(
          new InputStreamReader(started.getInputStream(), StandardCharsets.UTF_8))) {
        String line;
        while ((line = reader.readLine()) != null) {
          lastLines.addLast(line);
          while (lastLines.size() > 12) {
            lastLines.pollFirst();
          }
        }
      } catch (IOException e) {
        // the process ended
      }
    }, "mpv-output");
    drain.setDaemon(true);
    drain.start();
    MpvProcess process = new MpvProcess() {
      @Override
      public boolean isAlive() {
        return started.isAlive();
      }

      @Override
      public void kill() {
        started.destroyForcibly();
        if (!windows) {
          try {
            Files.deleteIfExists(Path.of(address));
          } catch (IOException e) {
            // a leftover socket file in the temporary folder
          }
        }
      }

      @Override
      public String lastOutput() {
        return String.join("\n", lastLines);
      }
    };
    IpcTransport transport = windows ? new NamedPipeTransport(address) : new UnixSocketTransport(Path.of(address));
    MpvBackend backend = new MpvBackend(new RetryingTransport(transport, process, Duration.ofSeconds(15)), process, timeouts);
    if (windows && options.windowId() == 0 && options.withControls()) {
      backend.releaseInitialTopmost();
    }
    return backend;
  }
}
