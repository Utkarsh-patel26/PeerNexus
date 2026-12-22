package com.example.jtorrent.platform;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Shows downloaded content in the system's file manager. It only ever opens a folder or highlights a file: nothing that
 * came from a torrent is opened with its own handler, so nothing downloaded can run.
 */
public final class FileManager {

  /** A folder named like this is a shell object to Windows, not a folder: opening it could start something. */
  private static final Pattern SHELL_OBJECT = Pattern.compile(".*\\.\\{[0-9a-fA-F-]{36}\\}$");

  /** Starts a command; replaced in tests so that no window opens. */
  @FunctionalInterface
  public interface Launcher {
    void launch(List<String> command) throws IOException;
  }

  private final String os;
  private final boolean display;
  private final String systemRoot;
  private final Launcher launcher;

  public FileManager() {
    this(System.getProperty("os.name", ""),
        System.getenv("DISPLAY") != null || System.getenv("WAYLAND_DISPLAY") != null, System.getenv("SystemRoot"),
        command -> new ProcessBuilder(command).redirectOutput(ProcessBuilder.Redirect.DISCARD)
            .redirectError(ProcessBuilder.Redirect.DISCARD).start());
  }

  public FileManager(String os, boolean display, String systemRoot, Launcher launcher) {
    this.os = os.toLowerCase(Locale.ROOT);
    this.display = display;
    this.systemRoot = systemRoot;
    this.launcher = launcher;
  }

  /**
   * Open a folder, or highlight a file in the folder that holds it.
   *
   * @param path an existing file or folder that the caller has checked
   * @throws IOException when it is missing, or this system has no file manager to show it in
   */
  public void show(Path path) throws IOException {
    Path target = path.toAbsolutePath().normalize();
    if (!Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
      throw new IOException("Not found on disk: " + target);
    }
    launcher.launch(command(target, Files.isDirectory(target, LinkOption.NOFOLLOW_LINKS)));
  }

  private List<String> command(Path target, boolean directory) throws IOException {
    String name = String.valueOf(target.getFileName());
    if (os.startsWith("windows")) {
      String explorer = systemRoot == null ? "explorer.exe" : systemRoot + "\\explorer.exe";
      // quoted here because a comma separates arguments for Explorer, and Java only quotes for spaces
      String quoted = "\"" + target + "\"";
      return directory && !SHELL_OBJECT.matcher(name).matches() ? List.of(explorer, quoted)
          : List.of(explorer, "/select,", quoted);
    }
    if (os.startsWith("mac")) {
      // always reveal: "open" on a folder such as Something.app would launch it
      return List.of("/usr/bin/open", "-R", target.toString());
    }
    if (os.startsWith("linux") && display) {
      Path folder = directory ? target : target.getParent();
      return List.of("xdg-open", folder.toString());
    }
    throw new IOException("This system has no file manager to open. The files are in " + target);
  }
}
