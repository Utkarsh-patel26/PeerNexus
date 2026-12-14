package com.example.jtorrent.player;

import com.example.jtorrent.streaming.StreamingManager.StreamingSession;

/**
 * Gets a file ready to start playing while it is still downloading: it fetches what a player needs before it can show
 * the first frame. For an MP4 whose index is at the end that is the end of the file, which would otherwise only be
 * asked for after the player had given up waiting at the start.
 */
public final class PlaybackPlanner {

  /** How much of the start of the file is fetched before playback starts. */
  static final int HEAD_BYTES = 1024 * 1024;
  /** The largest index that is fetched in advance. */
  static final int MAX_INDEX_BYTES = 32 * 1024 * 1024;

  private PlaybackPlanner() {
  }

  /**
   * What was found and done.
   *
   * @param mp4 whether the file is an MP4 or QuickTime file
   * @param indexAtEnd whether its index follows the media data
   * @param indexOffset where the index is, or -1
   * @param indexLength how long the index is
   */
  public record Plan(boolean mp4, boolean indexAtEnd, long indexOffset, long indexLength) {
  }

  /**
   * Fetch what is needed to start. Returns when it is on disk.
   *
   * @param stream the file's stream
   * @param fileName the file's name
   * @return what was found
   * @throws Exception if the data does not arrive in time
   */
  public static Plan prepare(StreamingSession stream, String fileName) throws Exception {
    long size = stream.getFileSize();
    if (size <= 0) {
      return new Plan(false, false, -1, 0);
    }
    Plan plan = new Plan(false, false, -1, 0);
    if (isMp4Name(fileName)) {
      Mp4Layout layout = Mp4Layout.inspect(stream::readData, size);
      plan = new Plan(layout.mp4(), layout.moovAfterMedia(), layout.moovOffset(), layout.moovLength());
      if (layout.moovAfterMedia()) {
        // the index is at the end: fetch all of it now, before the start, which is asked for last
        stream.readData(layout.moovOffset(), (int) Math.min(layout.moovLength(), MAX_INDEX_BYTES));
      }
    }
    stream.readData(0, (int) Math.min(size, HEAD_BYTES));
    return plan;
  }

  private static boolean isMp4Name(String fileName) {
    return switch (PlayableFiles.extension(fileName)) {
      case "mp4", "m4v", "m4a", "mov", "3gp" -> true;
      default -> false;
    };
  }
}
