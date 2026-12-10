package com.example.jtorrent.gui.presenter;

import com.example.jtorrent.parser.FileEntry;
import com.example.jtorrent.parser.TorrentFile;
import java.util.List;

/** The file table's Stream action: picks the file to play and builds the URL a media player opens. */
public final class StreamActionPresenter {

  /** Result of the action: a status message and, when it worked, the URL. */
  public record Outcome(boolean ok, String message, String url) {
  }

  private StreamActionPresenter() {
  }

  private static int fileCount(TorrentFile torrent) {
    List<FileEntry> files = torrent.files();
    return files == null || files.isEmpty() ? 1 : files.size();
  }

  /**
   * The index of the biggest file, which is what people mean when they stream a torrent without choosing one.
   *
   * @param torrent torrent with metadata
   * @return file index
   */
  public static int largestFile(TorrentFile torrent) {
    List<FileEntry> files = torrent.files();
    int best = 0;
    if (files != null) {
      for (int i = 1; i < files.size(); i++) {
        if (files.get(i).length() > files.get(best).length()) {
          best = i;
        }
      }
    }
    return best;
  }

  /**
   * URL of a file on the local stream server.
   *
   * @param port stream server port
   * @param infoHash info hash (hex)
   * @param fileIndex file index
   * @return URL
   */
  public static String urlFor(int port, String infoHash, int fileIndex) {
    return "http://127.0.0.1:" + port + "/stream/" + infoHash + "/" + fileIndex;
  }

  /**
   * Describe the stream of one file.
   *
   * @param torrent the torrent, or null while its metadata is still loading
   * @param fileIndex file to stream
   * @param streamPort port of the running stream server, or a negative number if it is not running
   * @return outcome with the URL when the file can be streamed
   */
  public static Outcome describe(TorrentFile torrent, int fileIndex, int streamPort) {
    if (torrent == null) {
      return new Outcome(false, "Torrent metadata is not loaded yet", null);
    }
    if (streamPort < 0) {
      return new Outcome(false, "The stream server is not running", null);
    }
    if (fileIndex < 0 || fileIndex >= fileCount(torrent)) {
      return new Outcome(false, "No such file in the torrent", null);
    }
    String url = urlFor(streamPort, torrent.infoHashHex(), fileIndex);
    return new Outcome(true, "Open in a media player: " + url, url);
  }
}
