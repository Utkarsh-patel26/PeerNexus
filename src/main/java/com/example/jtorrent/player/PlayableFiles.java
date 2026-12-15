package com.example.jtorrent.player;

import java.util.Locale;
import java.util.Set;

/** Which files the player offers to play. */
public final class PlayableFiles {

  private static final Set<String> VIDEO = Set.of("mkv", "mp4", "m4v", "webm", "avi", "mov", "wmv", "flv", "ts",
      "m2ts", "mts", "mpg", "mpeg", "ogv", "3gp", "hevc", "h265", "h264", "vob", "divx", "asf", "rm", "rmvb");
  private static final Set<String> AUDIO = Set.of("mp3", "flac", "ogg", "oga", "opus", "m4a", "aac", "wav", "wma",
      "aiff", "aif", "alac", "ape", "mka", "wv", "mp2", "ac3", "dts");
  private static final Set<String> SUBTITLES = Set.of("srt", "ass", "ssa", "vtt", "sub", "idx", "sup");

  private PlayableFiles() {
  }

  /**
   * Whether the built-in player (the fallback when mpv is missing) plays a file of this name.
   *
   * @param fileName the name or path
   * @return true for MP4, M4V and the audio formats it handles
   */
  public static boolean builtInPlayerSupports(String fileName) {
    return BUILT_IN.contains(extension(fileName));
  }

  private static final java.util.Set<String> BUILT_IN =
      java.util.Set.of("mp4", "m4v", "mp3", "wav", "aac", "m4a", "aif", "aiff");

  /**
   * The lower-case extension of a file name.
   *
   * @param name the name or path
   * @return the extension without the dot, or an empty text
   */
  public static String extension(String name) {
    String file = name.substring(Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\')) + 1);
    int dot = file.lastIndexOf('.');
    return dot < 0 || dot == file.length() - 1 ? "" : file.substring(dot + 1).toLowerCase(Locale.ROOT);
  }

  /**
   * Whether the player can be asked to play a file: a video or an audio file.
   *
   * @param name the file name or path
   * @return true for a playable file
   */
  public static boolean isPlayable(String name) {
    String extension = extension(name);
    return VIDEO.contains(extension) || AUDIO.contains(extension);
  }

  /**
   * Whether a file is audio only.
   *
   * @param name the file name or path
   * @return true for an audio file
   */
  public static boolean isAudio(String name) {
    return AUDIO.contains(extension(name));
  }

  /**
   * Whether a file is a subtitle file.
   *
   * @param name the file name or path
   * @return true for a subtitle file
   */
  public static boolean isSubtitle(String name) {
    return SUBTITLES.contains(extension(name));
  }
}
