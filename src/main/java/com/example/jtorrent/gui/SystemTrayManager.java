package com.example.jtorrent.gui;

import com.example.jtorrent.core.PeriodicRunner;
import com.example.jtorrent.core.TorrentSession;
import com.example.jtorrent.core.TorrentSessionManager;
import com.example.jtorrent.gui.presenter.TransferSummaryPresenter;
import com.example.jtorrent.gui.tray.TrayPort;
import com.example.jtorrent.logging.Logger;
import java.nio.file.Path;
import java.util.function.Supplier;

/**
 * The tray icon of the application: its menu acts on the session manager and the dialogs, and its tooltip shows the
 * real transfer speeds. Nothing here depends on AWT or JavaFX; the operating system sits behind {@link TrayPort}.
 */
public class SystemTrayManager {

  private static final Logger logger = Logger.getLogger(SystemTrayManager.class);
  private static final long REFRESH_MILLIS = 2000;

  /** Opens a folder in the file manager. */
  public interface FolderOpener {
    void open(Path folder) throws Exception;
  }

  private final TrayPort port;
  private final TorrentSessionManager sessions;
  private final Supplier<Path> downloadFolder;
  private final FolderOpener opener;
  private final PeriodicRunner timer;
  private final Runnable showWindow;
  private final Runnable addTorrent;
  private final Runnable exit;
  private volatile Runnable cancelRefresh = () -> { };
  private volatile boolean installed;

  /**
   * Create the manager.
   *
   * @param port the tray
   * @param sessions the sessions the menu acts on and the tooltip describes
   * @param downloadFolder the folder "Open Downloads Folder" shows
   * @param opener opens a folder
   * @param timer drives the tooltip refresh
   * @param showWindow brings the main window back
   * @param addTorrent opens the add-torrent dialog (and shows the window)
   * @param exit quits the application
   */
  public SystemTrayManager(TrayPort port, TorrentSessionManager sessions, Supplier<Path> downloadFolder,
      FolderOpener opener, PeriodicRunner timer, Runnable showWindow, Runnable addTorrent, Runnable exit) {
    this.port = port;
    this.sessions = sessions;
    this.downloadFolder = downloadFolder;
    this.opener = opener;
    this.timer = timer;
    this.showWindow = showWindow;
    this.addTorrent = addTorrent;
    this.exit = exit;
  }

  /**
   * Put the icon in the tray and start refreshing its tooltip.
   *
   * @return false if the tray could not be used
   */
  public boolean start() {
    if (!port.install(this::onCommand, showWindow)) {
      return false;
    }
    installed = true;
    refresh();
    cancelRefresh = timer.schedule(REFRESH_MILLIS, this::refresh);
    return true;
  }

  /**
   * Whether the icon is in the tray.
   *
   * @return true after a successful {@link #start()} and before {@link #stop()}
   */
  public boolean isInstalled() {
    return installed;
  }

  /** Recompute the tooltip and icon from the live sessions. */
  public void refresh() {
    int downloading = 0;
    int seeding = 0;
    int peers = 0;
    long down = 0;
    long up = 0;
    for (TorrentSession session : sessions.getAllSessions()) {
      if (!session.isRunning()) {
        continue;
      }
      if (session.isComplete()) {
        seeding++;
      } else {
        downloading++;
      }
      peers += session.getConnectedPeerCount();
      down += session.getDownloadRateBytesPerSec();
      up += session.getUploadRateBytesPerSec();
    }
    String tooltip = "PeerNexus\nDownloading: " + downloading + " | Seeding: " + seeding + " | Peers: " + peers
        + "\nDown " + rate(down) + " | Up " + rate(up);
    TrayPort.Icon icon = downloading > 0 ? TrayPort.Icon.DOWNLOADING
        : seeding > 0 ? TrayPort.Icon.SEEDING : TrayPort.Icon.IDLE;
    port.update(tooltip, icon);
  }

  private static String rate(long bytesPerSec) {
    return TransferSummaryPresenter.formatSpeed(bytesPerSec);
  }

  private void onCommand(TrayPort.Command command) {
    switch (command) {
      case SHOW -> showWindow.run();
      case PAUSE_ALL -> {
        int count = sessions.pauseAll();
        port.notify("PeerNexus", count == 0 ? "Nothing to pause"
            : "Paused " + count + (count == 1 ? " download" : " downloads"));
        refresh();
      }
      case RESUME_ALL -> {
        int count = sessions.resumeAll();
        port.notify("PeerNexus", count == 0 ? "Nothing to resume"
            : "Resumed " + count + (count == 1 ? " download" : " downloads"));
        refresh();
      }
      case ADD_TORRENT -> addTorrent.run();
      case OPEN_FOLDER -> openFolder();
      case EXIT -> {
        stop();
        exit.run();
      }
      default -> throw new IllegalStateException("Unhandled tray command " + command);
    }
  }

  private void openFolder() {
    Path folder = downloadFolder.get();
    try {
      opener.open(folder);
    } catch (Exception e) {
      logger.error("Could not open %s: %s", folder, e.getMessage());
      port.notify("PeerNexus", "Could not open " + folder + ": " + e.getMessage());
    }
  }

  /** Stop refreshing and take the icon out of the tray. */
  public void stop() {
    cancelRefresh.run();
    cancelRefresh = () -> { };
    installed = false;
    port.remove();
  }
}
