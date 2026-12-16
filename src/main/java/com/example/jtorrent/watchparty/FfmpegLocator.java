package com.example.jtorrent.watchparty;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Finds the FFmpeg program: the variable PEERNEXUS_FFMPEG, then the folder of the program (the installer puts it there), then the PATH. */
public final class FfmpegLocator {

  private FfmpegLocator() {
  }

  /**
   * The name of the program on this system.
   *
   * @return {@code ffmpeg} or {@code ffmpeg.exe}
   */
  public static String programName() {
    return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win") ? "ffmpeg.exe" : "ffmpeg";
  }

  /**
   * Look for FFmpeg.
   *
   * @param env the environment
   * @param programDirectory the folder the program is installed in, or null
   * @return the command that starts it, or null when it is not found
   */
  public static List<String> find(Map<String, String> env, Path programDirectory) {
    String chosen = env.get("PEERNEXUS_FFMPEG");
    if (chosen != null && !chosen.isBlank() && Files.isRegularFile(Path.of(chosen.trim()))) {
      return List.of(Path.of(chosen.trim()).toString());
    }
    if (programDirectory != null) {
      Path beside = programDirectory.resolve(programName());
      if (Files.isRegularFile(beside)) {
        return List.of(beside.toString());
      }
    }
    String path = env.get("PATH");
    if (path == null) {
      path = env.get("Path");
    }
    if (path != null) {
      for (String directory : path.split(File.pathSeparator)) {
        if (directory.isBlank()) {
          continue;
        }
        try {
          Path candidate = Path.of(directory.trim()).resolve(programName());
          if (Files.isRegularFile(candidate)) {
            return List.of(candidate.toString());
          }
        } catch (java.nio.file.InvalidPathException e) {
          continue; // not a usable folder name
        }
      }
    }
    return null;
  }
}
