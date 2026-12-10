package com.example.jtorrent.gui;

import com.example.jtorrent.config.Config;
import com.example.jtorrent.config.ConfigStore;
import com.example.jtorrent.core.PeerControl;
import com.example.jtorrent.core.TorrentSession;
import com.example.jtorrent.core.TorrentSessionManager;
import java.io.IOException;
import java.nio.file.Path;

/**
 * What the desktop app shares between all its windows and downloads: the one {@link Config} (loaded once, from the file
 * the settings dialog saves to), the one {@link TorrentSessionManager} (with the global bandwidth limiter, connection
 * budget and ban list) that owns every session. It holds no JavaFX types so it can be tested without a scene.
 */
public final class GuiServices {

  private final ConfigStore store;
  private final Config config;
  private final TorrentSessionManager sessions;

  private GuiServices(ConfigStore store, Config config) {
    this.store = store;
    this.config = config;
    this.sessions = new TorrentSessionManager(config);
  }

  /**
   * Load the settings and create the shared session manager.
   *
   * @param configFile settings file; defaults are used only if it does not exist
   * @return services
   * @throws IOException if the file exists but cannot be read or parsed
   */
  public static GuiServices open(Path configFile) throws IOException {
    ConfigStore store = new ConfigStore(configFile);
    return new GuiServices(store, store.load());
  }

  public ConfigStore store() {
    return store;
  }

  /**
   * The one configuration instance every GUI component and session uses.
   *
   * @return config
   */
  public Config config() {
    return config;
  }

  public TorrentSessionManager sessions() {
    return sessions;
  }

  /**
   * Add a torrent file or magnet link to the shared manager and start it.
   *
   * @param input path of a .torrent file or a magnet link
   * @param outputDir where the files are saved
   * @return the running session
   * @throws Exception if the input is invalid or the torrent is already in the list
   */
  public TorrentSession addDownload(String input, String outputDir) throws Exception {
    String hash = sessions.addTorrent(input, outputDir);
    sessions.startTorrent(hash);
    return sessions.getSession(hash);
  }

  /**
   * Stop a download and take it out of the manager (so it can be added again).
   *
   * @param session a session created by {@link #addDownload}
   * @throws Exception if the session cannot be stopped
   */
  public void removeDownload(TorrentSession session) throws Exception {
    String hash = sessions.hashOf(session);
    if (hash != null) {
      sessions.removeTorrent(hash);
    } else if (session.isRunning()) {
      session.stop();
    }
  }

  /**
   * Peer actions for the peer list of one torrent: disconnect acts on that torrent, ban acts on all of them.
   *
   * @param session the torrent whose peers are shown
   * @return control for {@code PeerActionsPresenter}
   */
  public PeerControl peerControl(TorrentSession session) {
    return sessions.peerControl(session);
  }

  public void shutdown() {
    sessions.shutdown();
  }
}
