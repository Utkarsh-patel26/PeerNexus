package com.example.jtorrent.player;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Finds the subtitle files of a torrent that belong to the video being played. */
public final class SubtitleFinder {

  /**
   * A subtitle file in the torrent.
   *
   * @param fileIndex the file's index in the torrent
   * @param path the file's path in the torrent
   * @param title the name to show in a menu
   * @param language a language code from the file's name, or an empty text
   */
  public record Offer(int fileIndex, String path, String title, String language) {
  }

  private static final Map<String, String> LANGUAGES = Map.ofEntries(Map.entry("en", "eng"), Map.entry("eng", "eng"),
      Map.entry("english", "eng"), Map.entry("fr", "fra"), Map.entry("fre", "fra"), Map.entry("fra", "fra"),
      Map.entry("french", "fra"), Map.entry("es", "spa"), Map.entry("spa", "spa"), Map.entry("spanish", "spa"),
      Map.entry("de", "deu"), Map.entry("ger", "deu"), Map.entry("deu", "deu"), Map.entry("german", "deu"),
      Map.entry("it", "ita"), Map.entry("ita", "ita"), Map.entry("italian", "ita"), Map.entry("pt", "por"),
      Map.entry("por", "por"), Map.entry("portuguese", "por"), Map.entry("ru", "rus"), Map.entry("rus", "rus"),
      Map.entry("russian", "rus"), Map.entry("ja", "jpn"), Map.entry("jpn", "jpn"), Map.entry("japanese", "jpn"),
      Map.entry("ko", "kor"), Map.entry("kor", "kor"), Map.entry("korean", "kor"), Map.entry("zh", "zho"),
      Map.entry("chi", "zho"), Map.entry("zho", "zho"), Map.entry("chinese", "zho"), Map.entry("ar", "ara"),
      Map.entry("ara", "ara"), Map.entry("arabic", "ara"), Map.entry("hi", "hin"), Map.entry("hin", "hin"),
      Map.entry("hindi", "hin"), Map.entry("nl", "nld"), Map.entry("dut", "nld"), Map.entry("dutch", "nld"),
      Map.entry("sv", "swe"), Map.entry("swe", "swe"), Map.entry("swedish", "swe"), Map.entry("pl", "pol"),
      Map.entry("pol", "pol"), Map.entry("polish", "pol"), Map.entry("tr", "tur"), Map.entry("tur", "tur"),
      Map.entry("turkish", "tur"));
  private static final Set<String> SUBTITLE_FOLDERS = Set.of("subs", "sub", "subtitles", "subtitle");

  private SubtitleFinder() {
  }

  /**
   * Find the subtitle files that go with a video: the ones in its folder or in a {@code Subs} folder inside it. When
   * the torrent holds a single video, every subtitle file in the torrent goes with it.
   *
   * @param paths the paths of all the files of the torrent, in the torrent's order
   * @param videoIndex the index of the video being played
   * @return the files, those named like the video first
   */
  public static List<Offer> find(List<String> paths, int videoIndex) {
    String video = normalise(paths.get(videoIndex));
    String folder = folderOf(video);
    String base = baseName(video);
    long videos = paths.stream().filter(PlayableFiles::isPlayable).count();
    // an episode folder: other videos sit next to this one, so a subtitle must carry this video's name
    boolean sharesFolder = paths.stream().map(SubtitleFinder::normalise)
        .anyMatch(p -> !p.equals(video) && PlayableFiles.isPlayable(p) && folderOf(p).equals(folder));
    List<Offer> found = new ArrayList<>();
    for (int i = 0; i < paths.size(); i++) {
      String path = normalise(paths.get(i));
      if (!PlayableFiles.isSubtitle(path) || i == videoIndex) {
        continue;
      }
      if (PlayableFiles.extension(path).equals("sub") && paths.contains(replaceExtension(paths.get(i), "idx"))) {
        continue; // the .sub is the data of a VobSub whose .idx is offered instead
      }
      String subFolder = folderOf(path);
      boolean here = subFolder.equals(folder) || (subFolder.startsWith(folder) && isSubtitleFolder(
          subFolder.substring(folder.length()).replaceAll("^/", "")));
      boolean named = baseName(path).toLowerCase(Locale.ROOT).startsWith(base.toLowerCase(Locale.ROOT));
      if ((here && (named || !sharesFolder || !subFolder.equals(folder))) || (videos <= 1)) {
        String file = path.substring(path.lastIndexOf('/') + 1);
        found.add(new Offer(i, paths.get(i), file, languageOf(file, base)));
      }
    }
    found.sort(Comparator.comparing((Offer o) -> !baseName(normalise(o.path())).startsWith(base))
        .thenComparing(o -> o.path().toLowerCase(Locale.ROOT)));
    return found;
  }

  private static boolean isSubtitleFolder(String relative) {
    return SUBTITLE_FOLDERS.contains(relative.toLowerCase(Locale.ROOT));
  }

  private static String normalise(String path) {
    return path.replace('\\', '/');
  }

  private static String folderOf(String path) {
    int slash = path.lastIndexOf('/');
    return slash < 0 ? "" : path.substring(0, slash);
  }

  private static String baseName(String path) {
    String file = path.substring(path.lastIndexOf('/') + 1);
    int dot = file.lastIndexOf('.');
    return dot < 0 ? file : file.substring(0, dot);
  }

  private static String replaceExtension(String path, String extension) {
    int dot = path.lastIndexOf('.');
    return (dot < 0 ? path : path.substring(0, dot)) + "." + extension;
  }

  /** The language a subtitle file's name states: {@code Movie.en.srt}, {@code English.srt}, {@code 2_French.srt}. */
  private static String languageOf(String file, String videoBase) {
    String name = baseName(file);
    if (name.startsWith(videoBase)) {
      name = name.substring(videoBase.length());
    }
    for (String token : name.toLowerCase(Locale.ROOT).split("[^a-z]+")) {
      String language = LANGUAGES.get(token);
      if (language != null) {
        return language;
      }
    }
    return "";
  }
}
