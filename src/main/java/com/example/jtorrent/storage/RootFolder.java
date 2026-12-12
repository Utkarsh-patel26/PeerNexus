package com.example.jtorrent.storage;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.Normalizer;
import java.util.List;
import java.util.stream.Stream;

/** Finds the folder a multi-file download lives in, whatever Unicode form the file system lists its name in. */
public final class RootFolder {

  /** Lists the names inside a folder; replaceable so the behaviour can be tested without a file system. */
  @FunctionalInterface
  public interface Lister {
    /**
     * The names of the folders inside a directory.
     *
     * @param directory the folder to look in
     * @return their names, empty if it does not exist
     */
    List<String> folderNames(Path directory);
  }

  private RootFolder() {
  }

  /**
   * The folder for a download: the one that already exists under a name that is the same text in another Unicode form
   * (macOS lists names decomposed, the sender's name is composed), otherwise the sender's own name.
   *
   * @param outputDir the folder the download is saved in
   * @param safeName the sender's name after sanitising for this system
   * @param lister how to list the folders in the output directory
   * @return the folder to use
   */
  public static Path resolve(Path outputDir, String safeName, Lister lister) {
    List<String> names = lister.folderNames(outputDir);
    if (names.contains(safeName)) {
      return outputDir.resolve(safeName);
    }
    String wanted = Normalizer.normalize(safeName, Normalizer.Form.NFC);
    for (String name : names) {
      if (Normalizer.normalize(name, Normalizer.Form.NFC).equals(wanted)) {
        return outputDir.resolve(name);
      }
    }
    return outputDir.resolve(safeName);
  }

  /**
   * The system lister: the real folder names.
   *
   * @return a lister that reads the file system
   */
  public static Lister system() {
    return directory -> {
      if (!Files.isDirectory(directory)) {
        return List.of();
      }
      try (Stream<Path> children = Files.list(directory)) {
        return children.filter(Files::isDirectory).map(child -> child.getFileName().toString()).toList();
      } catch (IOException e) {
        return List.of();
      }
    };
  }
}
